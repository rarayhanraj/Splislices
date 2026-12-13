"""
Unit tests for Worker Antrean, Atomic FIFO Claim, Stale Job Requeue, and Error Tolerance.
Uses an in-memory mock Supabase client to test worker loop mechanics deterministically.
Refs: PRD Section 6, 8; AGENTS.md Section 9; VL-012, VL-020.
"""

import datetime
from typing import Any, Dict, List, Optional
import pytest


class MockSupabaseQuery:
    def __init__(self, table: "MockSupabaseTable"):
        self.table = table
        self.filters: List[tuple] = []
        self.order_field: Optional[str] = None
        self.order_desc: bool = False
        self.limit_val: Optional[int] = None
        self.update_payload: Optional[Dict[str, Any]] = None

    def select(self, fields: str = "*"):
        return self

    def eq(self, field: str, value: Any):
        self.filters.append(("eq", field, value))
        return self

    def lt(self, field: str, value: Any):
        self.filters.append(("lt", field, value))
        return self

    def order(self, field: str, desc: bool = False):
        self.order_field = field
        self.order_desc = desc
        return self

    def limit(self, count: int):
        self.limit_val = count
        return self

    def update(self, payload: Dict[str, Any]):
        self.update_payload = payload
        return self

    def execute(self):
        # Filter rows
        matched = []
        for row in self.table.rows:
            keep = True
            for ftype, field, val in self.filters:
                row_val = row.get(field)
                if ftype == "eq" and row_val != val:
                    keep = False
                    break
                elif ftype == "lt":
                    # Lexicographical comparison works for ISO timestamps
                    if row_val is None or str(row_val) >= str(val):
                        keep = False
                        break
            if keep:
                matched.append(row)

        # Sort if requested
        if self.order_field:
            matched.sort(
                key=lambda r: str(r.get(self.order_field, "")),
                reverse=self.order_desc,
            )

        # Apply limit
        if self.limit_val is not None:
            matched = matched[: self.limit_val]

        # Apply update if this is an update query
        if self.update_payload is not None:
            updated_data = []
            for m in matched:
                m.update(self.update_payload)
                updated_data.append(dict(m))
            return MockResponse(updated_data)

        return MockResponse([dict(r) for r in matched])


class MockResponse:
    def __init__(self, data: List[Dict[str, Any]]):
        self.data = data


class MockSupabaseTable:
    def __init__(self):
        self.rows: List[Dict[str, Any]] = []

    def select(self, fields: str = "*"):
        q = MockSupabaseQuery(self)
        return q.select(fields)

    def update(self, payload: Dict[str, Any]):
        q = MockSupabaseQuery(self)
        return q.update(payload)

    def insert(self, row_or_rows: Any):
        if isinstance(row_or_rows, list):
            self.rows.extend([dict(r) for r in row_or_rows])
        else:
            self.rows.append(dict(row_or_rows))
        return MockResponse([row_or_rows] if isinstance(row_or_rows, dict) else row_or_rows)


class MockSupabaseClient:
    def __init__(self):
        self.tables: Dict[str, MockSupabaseTable] = {
            "jobs": MockSupabaseTable(),
            "worker_status": MockSupabaseTable(),
        }

    def table(self, name: str) -> MockSupabaseTable:
        if name not in self.tables:
            self.tables[name] = MockSupabaseTable()
        return self.tables[name]


# --- Worker Logic Test Functions ---

def test_atomic_fifo_job_claiming():
    client = MockSupabaseClient()
    jobs = client.table("jobs")

    # Seed 3 queued jobs with different timestamps
    jobs.insert([
        {"id": "job-1", "status": "queued", "created_at": "2026-11-12T01:00:00Z", "original_filename": "song1.mp3"},
        {"id": "job-2", "status": "queued", "created_at": "2026-11-12T01:05:00Z", "original_filename": "song2.mp3"},
        {"id": "job-3", "status": "queued", "created_at": "2026-11-12T01:10:00Z", "original_filename": "song3.mp3"},
    ])

    # Worker 1 queries the oldest job
    res = jobs.select("*").eq("status", "queued").order("created_at", desc=False).limit(1).execute()
    candidate = res.data[0]
    assert candidate["id"] == "job-1"

    # Worker 1 atomically claims job-1
    claim_res = (
        jobs.update({"status": "processing", "started_at": "2026-11-12T01:15:00Z"})
        .eq("id", "job-1")
        .eq("status", "queued")
        .execute()
    )
    assert len(claim_res.data) == 1
    assert claim_res.data[0]["status"] == "processing"

    # Worker 2 attempts concurrent claim on job-1 (which is now 'processing') -> CAS fails
    conflict_claim = (
        jobs.update({"status": "processing"})
        .eq("id", "job-1")
        .eq("status", "queued")
        .execute()
    )
    assert len(conflict_claim.data) == 0  # 0 rows updated, CAS prevents duplicate execution!

    # Next claim picks job-2 (FIFO)
    next_candidate = (
        jobs.select("*").eq("status", "queued").order("created_at", desc=False).limit(1).execute()
    )
    assert next_candidate.data[0]["id"] == "job-2"


def test_requeue_stale_jobs_exceeding_30_minutes():
    client = MockSupabaseClient()
    jobs = client.table("jobs")

    now = datetime.datetime.now(datetime.timezone.utc)
    started_fresh = (now - datetime.timedelta(minutes=10)).isoformat()
    started_stale = (now - datetime.timedelta(minutes=35)).isoformat()
    cutoff = (now - datetime.timedelta(minutes=30)).isoformat()

    jobs.insert([
        {"id": "job-active", "status": "processing", "started_at": started_fresh, "stage": "separating", "progress": 40},
        {"id": "job-stuck", "status": "processing", "started_at": started_stale, "stage": "separating", "progress": 20},
    ])

    # Requeue logic: find processing jobs with started_at < cutoff
    stale_query = jobs.select("*").eq("status", "processing").lt("started_at", cutoff).execute()
    assert len(stale_query.data) == 1
    assert stale_query.data[0]["id"] == "job-stuck"

    # Requeue the stuck job
    for s in stale_query.data:
        jobs.update({
            "status": "queued",
            "started_at": None,
            "stage": "requeued",
            "progress": 0,
        }).eq("id", s["id"]).execute()

    # Verify state after requeue
    stuck_job = jobs.select("*").eq("id", "job-stuck").execute().data[0]
    assert stuck_job["status"] == "queued"
    assert stuck_job["started_at"] is None
    assert stuck_job["stage"] == "requeued"

    # Active job must remain untouched
    active_job = jobs.select("*").eq("id", "job-active").execute().data[0]
    assert active_job["status"] == "processing"
    assert active_job["progress"] == 40


def test_job_failure_updates_error_and_does_not_crash_worker():
    client = MockSupabaseClient()
    jobs = client.table("jobs")

    jobs.insert([
        {"id": "job-bad", "status": "processing", "stage": "starting", "progress": 5},
        {"id": "job-good", "status": "queued", "created_at": "2026-11-12T01:20:00Z"},
    ])

    # Simulate simulated error in job-bad
    error_message = "Worker pipeline error: FFmpeg decode error exit code 183"
    jobs.update({
        "status": "failed",
        "error": error_message,
        "finished_at": datetime.datetime.now(datetime.timezone.utc).isoformat(),
    }).eq("id", "job-bad").execute()

    bad_job = jobs.select("*").eq("id", "job-bad").execute().data[0]
    assert bad_job["status"] == "failed"
    assert "exit code 183" in bad_job["error"]

    # Worker loop simply proceeds to pick up the next available job
    next_res = jobs.select("*").eq("status", "queued").order("created_at", desc=False).limit(1).execute()
    assert len(next_res.data) == 1
    assert next_res.data[0]["id"] == "job-good"

class MockStorage:
    def __init__(self):
        self.files = {"inputs": {"device/job/source.wav": b"audio"}, "outputs": {}}
        self.on_upload = lambda: None

    def from_(self, name):
        storage = self

        class Bucket:
            def download(self, path):
                return storage.files[name][path]

            def upload(self, path, file, file_options):
                storage.files[name][path] = file
                storage.on_upload()

            def remove(self, paths):
                for path in paths:
                    storage.files[name].pop(path, None)
        return Bucket()


@pytest.mark.parametrize("cut", ["separation", "chords", "lyrics", "encoding", "upload", None])
def test_worker_cancellation_at_boundaries(monkeypatch, cut):
    import pipeline
    from worker import worker_loop
    from types import SimpleNamespace

    job = {"id": "job", "device_id": "device", "input_path": "device/job/source.wav",
           "original_filename": "sample.wav", "status": "processing"}
    client = MockSupabaseClient()
    client.storage = MockStorage()
    jobs = client.table("jobs")
    jobs.insert(job)
    worker = worker_loop.SplislicesWorker.__new__(worker_loop.SplislicesWorker)
    worker.client = client
    monkeypatch.setattr(worker, "send_heartbeat", lambda **_: None)

    visited = []
    def stage(name, result):
        def run(**_):
            visited.append(name)
            if name == cut:
                jobs.update({"status": "cancelled"}).eq("id", "job").execute()
            return result
        return run

    monkeypatch.setattr(pipeline, "read_audio_tags", lambda _: {})
    monkeypatch.setattr(pipeline, "decode_to_wav", lambda _, wav: (wav, SimpleNamespace(duration_sec=10)))
    monkeypatch.setattr(pipeline, "separate_stems", stage("separation", ({}, {})))
    monkeypatch.setattr(pipeline, "analyze_audio", stage("chords", {}))
    monkeypatch.setattr(pipeline, "transcribe_lyrics", stage("lyrics", []))
    monkeypatch.setattr(pipeline, "encode_stems_to_opus", stage("encoding", ([], 64)))

    def pack(output_zip_path, **_):
        visited.append("packaging")
        output_zip_path.write_bytes(b"result")
        return output_zip_path

    monkeypatch.setattr(pipeline, "create_stempack", pack)
    if cut == "upload":
        client.storage.on_upload = lambda: jobs.update({"status": "cancelled"}).eq("id", "job").execute()

    worker.process_job(job)
    assert not client.storage.files["inputs"]
    assert bool(client.storage.files["outputs"]) is (cut is None)
    assert jobs.rows[0]["status"] == ("done" if cut is None else "cancelled")
    if cut in visited:
        assert visited[-1] == cut
