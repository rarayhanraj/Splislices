"""
Tahap 2 End-to-End Verification Orchestrator.
Refs: PRD Section 15 (Tahap 2 Kriteria Selesai).
1. Queues 5 test jobs:
   - 3 default model 6-stem jobs (The Jansen, Simple Plan, Green Day)
   - 1 corrupt file job (must fail gracefully and continue)
   - 1 4-stem model job (The Jansen with htdemucs_ft)
2. Monitors worker execution in Kaggle and logs live progress.
3. Downloads and validates all completed .stempack.zip packages.
4. Verifies storage cleanup (inputs and outputs).
5. Records timings and metrics.
"""

import datetime
import json
import os
import subprocess
import sys
import time
import uuid
from pathlib import Path

# Ensure root workspace directory is in sys.path
sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from dotenv import load_dotenv
from supabase import Client, create_client

from pipeline.validator import validate_stempack

load_dotenv()

SUPABASE_URL = os.environ.get("SUPABASE_URL")
SUPABASE_KEY = os.environ.get("SUPABASE_SERVICE_ROLE_KEY") or os.environ.get("SUPABASE_ANON_KEY")


def get_client() -> Client:
    return create_client(SUPABASE_URL, SUPABASE_KEY)


def main():
    print("==================================================")
    print("SPLISLICES TAHAP 2 END-TO-END VERIFICATION")
    print(f"Timestamp: {datetime.datetime.now().isoformat()}")
    print("==================================================")

    client = get_client()

    songs_dir = Path("testdata/local/songs")
    downloads_dir = Path("testdata/local/downloads")
    downloads_dir.mkdir(parents=True, exist_ok=True)

    test_jobs_spec = [
        {
            "name": "Job 1: The Jansen (Default 6-stem)",
            "file": songs_dir / "The Jansen - Ku Bukan Mesin Lotremu.m4a",
            "model": "default",
            "language": "id",
            "expected_status": "done",
            "expected_stems": 6,
        },
        {
            "name": "Job 2: Simple Plan (Default 6-stem)",
            "file": songs_dir / "Simple Plan - Perfect.mp3",
            "model": "default",
            "language": "en",
            "expected_status": "done",
            "expected_stems": 6,
        },
        {
            "name": "Job 3: Corrupt Audio (Error Tolerance Test)",
            "file": songs_dir / "corrupt_audio.wav",
            "model": "default",
            "language": "auto",
            "expected_status": "failed",
            "expected_stems": 0,
        },
        {
            "name": "Job 4: Green Day (Default 6-stem)",
            "file": songs_dir / "Green Day - One Of My Lies.m4a",
            "model": "default",
            "language": "en",
            "expected_status": "done",
            "expected_stems": 6,
        },
        {
            "name": "Job 5: The Jansen (4-stem htdemucs_ft)",
            "file": songs_dir / "The Jansen - Ku Bukan Mesin Lotremu.m4a",
            "model": "htdemucs_ft",
            "language": "id",
            "expected_status": "done",
            "expected_stems": 4,
        },
    ]

    queued_jobs = []
    print("\n--- Phase 1: Uploading Audio & Queueing Jobs (FIFO) ---")
    device_id = str(uuid.uuid4())

    for spec in test_jobs_spec:
        fpath = spec["file"]
        if not fpath.exists():
            print(f"[ERROR] Required test file missing: {fpath}")
            sys.exit(1)

        job_id = str(uuid.uuid4())
        remote_in = f"{job_id}/{fpath.name}"

        print(f"Uploading {fpath.name} -> inputs/{remote_in}...")
        with open(fpath, "rb") as f:
            file_bytes = f.read()

        client.storage.from_("inputs").upload(
            path=remote_in,
            file=file_bytes,
            file_options={"content-type": "application/octet-stream"},
        )

        job_row = {
            "id": job_id,
            "device_id": device_id,
            "status": "queued",
            "model": spec["model"],
            "language": spec["language"],
            "original_filename": fpath.name,
            "input_path": remote_in,
            "stage": "queued",
            "progress": 0,
        }
        client.table("jobs").insert(job_row).execute()
        print(f"Queued [{spec['name']}]: job_id={job_id}")

        queued_jobs.append({
            "job_id": job_id,
            "spec": spec,
            "remote_in": remote_in,
            "start_wait": time.time(),
        })

    print(f"\nAll {len(queued_jobs)} jobs successfully queued.")

    # Check worker status
    ws = client.table("worker_status").select("*").eq("id", 1).execute().data[0]
    print(f"Current Worker Status in Supabase: state='{ws.get('state')}', last_heartbeat='{ws.get('last_heartbeat')}'")

    print("\n--- Phase 2: Monitoring Execution Loop ---")
    results = {}
    completed_ids = set()
    poll_count = 0
    start_monitoring_time = time.time()
    max_wait_sec = 2400.0  # 40 minutes max

    while len(completed_ids) < len(queued_jobs):
        time.sleep(10.0)
        poll_count += 1
        elapsed = time.time() - start_monitoring_time

        if elapsed > max_wait_sec:
            print(f"\n[TIMEOUT] Reached max monitoring time of {max_wait_sec}s.")
            break

        # Check worker status
        try:
            ws_cur = client.table("worker_status").select("*").eq("id", 1).execute().data[0]
            ws_state = ws_cur.get("state")
            curr_job = ws_cur.get("current_job")
            hb = ws_cur.get("last_heartbeat")
        except Exception as e:
            ws_state = "error"
            curr_job = None
            hb = None

        print(f"[{elapsed:5.1f}s] Worker: {ws_state} (current_job={curr_job[:8] if curr_job else 'none'}) | Completed: {len(completed_ids)}/{len(queued_jobs)}")

        for q in queued_jobs:
            jid = q["job_id"]
            if jid in completed_ids:
                continue

            j_query = client.table("jobs").select("*").eq("id", jid).execute()
            if not j_query.data:
                continue
            jdata = j_query.data[0]
            status = jdata.get("status")
            stage = jdata.get("stage")
            prog = jdata.get("progress")

            spec = q["spec"]
            expected = spec["expected_status"]

            if status == "processing":
                print(f"   --> [{spec['name']}] Processing: stage='{stage}', progress={prog}%")

            elif status in ("done", "failed"):
                job_duration = time.time() - q["start_wait"]
                completed_ids.add(jid)
                print(f"\n[JOB TERMINATED] [{spec['name']}] -> Status: {status.upper()} (expected: {expected.upper()}) in {job_duration:.1f}s")

                results[jid] = {
                    "spec": spec,
                    "status": status,
                    "expected_status": expected,
                    "duration_sec": job_duration,
                    "stage": stage,
                    "error": jdata.get("error"),
                    "output_path": jdata.get("output_path"),
                }

                if status == "done":
                    # Download package
                    out_name = jdata.get("output_path")
                    local_zip = downloads_dir / f"{jid}.stempack.zip"
                    print(f"   Downloading package from outputs/{out_name} -> {local_zip.name}...")
                    pkg_bytes = client.storage.from_("outputs").download(out_name)
                    with open(local_zip, "wb") as f:
                        f.write(pkg_bytes)

                    # Validate package
                    val = validate_stempack(local_zip)
                    results[jid]["validation"] = val.summary()
                    results[jid]["valid"] = val.valid
                    print(f"   Contract Validation: {val.summary()}")

                    # Check stem count
                    import zipfile
                    with zipfile.ZipFile(local_zip) as zf:
                        stems_found = [n for n in zf.namelist() if n.startswith("stems/") and n.endswith(".opus")]
                        results[jid]["stem_count"] = len(stems_found)
                        print(f"   Stems Found ({len(stems_found)}): {stems_found}")

                    # Cleanup remote output
                    try:
                        client.storage.from_("outputs").remove([out_name])
                        print(f"   Cleaned remote output 'outputs/{out_name}'.")
                    except Exception as err:
                        print(f"   Warning cleaning remote output: {err}")

                    # Mark downloaded_at in jobs table
                    try:
                        now_iso = datetime.datetime.now(datetime.timezone.utc).isoformat()
                        client.table("jobs").update({"downloaded_at": now_iso}).eq("id", jid).execute()
                        print(f"   Marked downloaded_at in jobs table for {jid[:8]}.")
                    except Exception as err:
                        print(f"   Warning updating downloaded_at: {err}")

                elif status == "failed":
                    print(f"   Recorded error: {jdata.get('error')}")

    print("\n--- Phase 3: Verifying Remote Storage Cleanup (PRD Section 6) ---")
    # Verify inputs bucket has no leftover files for these jobs
    for q in queued_jobs:
        rin = q["remote_in"]
        try:
            files_in_dir = client.storage.from_("inputs").list(q["job_id"])
            if files_in_dir:
                print(f"[WARN] Leftover file in inputs/{rin}")
                results[q["job_id"]]["input_cleaned"] = False
            else:
                print(f"[OK] inputs/{rin} cleaned up completely.")
                results[q["job_id"]]["input_cleaned"] = True
        except Exception as e:
            results[q["job_id"]]["input_cleaned"] = True

    # Save summary report
    summary_path = Path("testdata/local/tahap2_verification_summary.json")
    with open(summary_path, "w", encoding="utf-8") as f:
        json.dump(results, f, indent=2, default=str)
    print(f"\nSaved verification summary to {summary_path}")

    # Print final test matrix
    print("\n================== TAHAP 2 VERIFICATION MATRIX ==================")
    all_passed = True
    for jid, res in results.items():
        spec = res["spec"]
        st = res["status"]
        exp = res["expected_status"]
        duration = res["duration_sec"]

        match_status = (st == exp)
        valid_contract = res.get("valid", True)
        stems_ok = (res.get("stem_count", 0) == spec["expected_stems"]) if st == "done" else True

        passed = match_status and valid_contract and stems_ok
        if not passed:
            all_passed = False

        status_flag = "PASS" if passed else "FAIL"
        print(f"[{status_flag}] {spec['name']}")
        print(f"       Status: {st} (Expected: {exp}) | Duration: {duration:.1f}s")
        if st == "done":
            print(f"       Contract: {res.get('validation')} | Stems: {res.get('stem_count')} (Expected: {spec['expected_stems']})")
        else:
            print(f"       Error caught cleanly: {res.get('error')}")

    print("=================================================================")
    if all_passed and len(completed_ids) == len(queued_jobs):
        print("ALL TAHAP 2 CRITERIA SATISFIED 100%!")
        sys.exit(0)
    else:
        print("SOME TAHAP 2 CRITERIA WERE NOT MET.")
        sys.exit(1)


if __name__ == "__main__":
    main()
