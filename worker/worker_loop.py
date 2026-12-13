"""
Production Kaggle Worker Loop for Splislices.
Refs: PRD Section 8, 9, 15 (Tahap 2).
Monitors Supabase jobs queue with atomic FIFO claims, reports live heartbeats and stage progress,
executes the standalone pipeline, handles failures gracefully, and auto-shuts down after 30m idle.
"""

import datetime
import json
import logging
import os
import signal
import tempfile
import time
from threading import Event, Thread
from pathlib import Path
from typing import Optional

from dotenv import load_dotenv

# Try importing Supabase
try:
    from supabase import Client, create_client
except ImportError:
    raise ImportError("supabase python client is required. Run 'pip install supabase'.")

# Import standalone pipeline
from pipeline import process as pipeline_process

load_dotenv()

# Configure logging
logging.basicConfig(
    level=logging.INFO,
    format="[%(asctime)s] [%(levelname)s] [%(name)s]: %(message)s",
    datefmt="%Y-%m-%d %H:%M:%S",
)
logger = logging.getLogger("splislices.worker")
WORKER_VERSION = "1.3.0"

# Worker Timing Constants (PRD Section 8)
HEARTBEAT_INTERVAL_SEC = 30.0
POLL_INTERVAL_SEC = 10.0
IDLE_TIMEOUT_SEC = 30 * 60.0  # 30 minutes
STALE_JOB_TIMEOUT_SEC = 30 * 60.0  # 30 minutes


def get_credentials() -> dict:
    """
    Resolve Supabase credentials according to priority:
    1. Dataset privat /kaggle/input/splislices-config/config.json
    2. Kaggle Secrets (fallback)
    3. Local .env or environment variables
    """
    # 1. Dataset config
    dataset_config = Path("/kaggle/input/splislices-config/config.json")
    if dataset_config.exists():
        try:
            with open(dataset_config, "r", encoding="utf-8") as f:
                cfg = json.load(f)
            url = cfg.get("SUPABASE_URL")
            key = cfg.get("SUPABASE_SERVICE_KEY") or cfg.get("SUPABASE_SERVICE_ROLE_KEY")
            if url and key:
                logger.info("Loaded Supabase credentials from /kaggle/input/splislices-config/config.json")
                return {"url": url, "key": key}
        except Exception as e:
            logger.warning(f"Failed reading dataset config: {e}")

    # 2. Kaggle Secrets
    try:
        from kaggle_secrets import UserSecretsClient
        secrets = UserSecretsClient()
        url = secrets.get_secret("SUPABASE_URL")
        key = secrets.get_secret("SUPABASE_SERVICE_KEY")
        if url and key:
            logger.info("Loaded Supabase credentials from Kaggle Secrets.")
            return {"url": url, "key": key}
    except Exception:
        pass

    # 3. Environment or .env
    url = os.environ.get("SUPABASE_URL")
    key = os.environ.get("SUPABASE_SERVICE_ROLE_KEY") or os.environ.get("SUPABASE_SERVICE_KEY")
    if url and key:
        logger.info("Loaded Supabase credentials from environment/.env")
        return {"url": url, "key": key}

    raise ValueError("No Supabase credentials found! Checked dataset, Secrets, and environment.")


class JobCancelled(Exception):
    pass


class SplislicesWorker:
    def __init__(self):
        creds = get_credentials()
        self.client: Client = create_client(creds["url"], creds["key"])
        self.running = True
        self.last_heartbeat_time = 0.0
        self.current_job_id: Optional[str] = None
        self.idle_start_time = time.time()

        # Signal handlers for graceful exit
        signal.signal(signal.SIGINT, self._handle_signal)
        signal.signal(signal.SIGTERM, self._handle_signal)

    def _handle_signal(self, signum, frame):
        logger.warning(f"Received shutdown signal ({signum}). Initiating graceful offline shutdown...")
        self.running = False

    def send_heartbeat(self, state: Optional[str] = None):
        """Update worker_status row with current heartbeat and state."""
        now_time = time.time()
        now_iso = datetime.datetime.now(datetime.timezone.utc).isoformat()
        update_data = {"last_heartbeat": now_iso}

        if state is not None:
            update_data["state"] = state
            update_data["state_changed_at"] = now_iso
            if state in ("online", "busy"):
                update_data.update(start_attempts=0, last_start_error=None, worker_version=WORKER_VERSION)

        update_data["current_job"] = self.current_job_id

        try:
            self.client.table("worker_status").update(update_data).eq("id", 1).execute()
            self.last_heartbeat_time = now_time
        except Exception as e:
            logger.warning(f"Failed to send worker heartbeat: {e}")

    def requeue_stale_jobs(self):
        """Requeue jobs stuck in 'processing' without activity > 30 minutes."""
        try:
            cutoff = (
                datetime.datetime.now(datetime.timezone.utc) - datetime.timedelta(seconds=STALE_JOB_TIMEOUT_SEC)
            ).isoformat()
            # Select processing jobs with started_at < cutoff
            res = (
                self.client.table("jobs")
                .select("id, original_filename, started_at")
                .eq("status", "processing")
                .lt("started_at", cutoff)
                .execute()
            )
            for j in res.data or []:
                jid = j["id"]
                logger.warning(f"Requeueing stale job {jid} (started_at={j.get('started_at')}).")
                self.client.table("jobs").update({
                    "status": "queued",
                    "started_at": None,
                    "stage": "requeued",
                    "progress": 0,
                }).eq("id", jid).eq("status", "processing").execute()
        except Exception as e:
            logger.warning(f"Error checking stale jobs: {e}")

    def claim_next_job(self) -> Optional[dict]:
        """Atomically claim the oldest queued job (FIFO)."""
        try:
            # Query oldest queued job
            res = (
                self.client.table("jobs")
                .select("*")
                .eq("status", "queued")
                .order("created_at", desc=False)
                .limit(1)
                .execute()
            )
            if not res.data:
                return None

            candidate = res.data[0]
            job_id = candidate["id"]

            # Atomic compare-and-set: update only if status is still 'queued'
            now_iso = datetime.datetime.now(datetime.timezone.utc).isoformat()
            claim_res = (
                self.client.table("jobs")
                .update({
                    "status": "processing",
                    "started_at": now_iso,
                    "stage": "starting",
                    "progress": 5,
                })
                .eq("id", job_id)
                .eq("status", "queued")
                .execute()
            )

            if claim_res.data:
                logger.info("Claimed job %s", job_id)
                return candidate
            else:
                logger.info(f"Job {job_id} was claimed by another worker concurrently.")
                return None

        except Exception as e:
            logger.warning(f"Error querying/claiming next job: {e}")
            return None

    def clean_objects(self, bucket: str, paths: list[str]):
        if not paths:
            return
        try:
            self.client.storage.from_(bucket).remove(paths)
        except Exception as err:
            logger.warning("Storage cleanup failed (%s): %s", bucket, type(err).__name__)

    def clean_cancelled_inputs(self):
        try:
            rows = self.client.rpc("worker_cleanup_candidates", {}).execute().data or []
            for bucket in ("inputs", "outputs"):
                self.clean_objects(bucket, [x["path"] for x in rows if x["bucket"] == bucket])
        except Exception as err:
            logger.warning("Storage inventory failed: %s", type(err).__name__)

    def cleanup(self):
        self.clean_cancelled_inputs()
        cutoff = (datetime.datetime.now(datetime.timezone.utc) - datetime.timedelta(days=30)).isoformat()
        try:
            self.client.table("jobs").delete().in_("status", ["done", "failed", "cancelled"]).lt(
                "finished_at", cutoff
            ).execute()
        except Exception as err:
            logger.warning("Terminal job cleanup failed: %s", type(err).__name__)

    def process_job(self, job: dict):
        """Abort at safe checkpoints and never overwrite a concurrent cancellation."""
        job_id = job["id"]
        remote_input = job["input_path"]
        remote_output = f'{job["device_id"]}/{job_id}/result.stempack.zip'
        reported_name = job.get("original_filename") or "audio.wav"
        filename = Path(reported_name.replace(chr(92), "/")).name
        if filename in ("", ".", ".."):
            filename = "audio" + Path(remote_input).suffix
        self.current_job_id = job_id
        self.send_heartbeat(state="busy")

        def patch(values):
            return self.client.table("jobs").update(values).eq("id", job_id).eq("status", "processing").execute().data

        def check(_stage):
            rows = self.client.table("jobs").select("status").eq("id", job_id).limit(1).execute().data
            if not rows or rows[0]["status"] != "processing":
                raise JobCancelled()

        def heartbeat():
            while not ended.wait(HEARTBEAT_INTERVAL_SEC):
                self.send_heartbeat()

        ended = Event()
        pulse = Thread(target=heartbeat, daemon=True)
        pulse.start()
        uploaded = False
        finished = False
        try:
            check("download")
            with tempfile.TemporaryDirectory(prefix=f"worker_job_{job_id[:8]}_") as tmpdir:
                work_path = Path(tmpdir)
                local_input = work_path / filename
                patch({"stage": "downloading", "progress": 10})
                local_input.write_bytes(self.client.storage.from_("inputs").download(remote_input))
                check("decode")

                def progress(stage, pct):
                    patch({"stage": stage, "progress": min(94, pct)})

                stempack = pipeline_process(
                    local_input,
                    {"song_id": job_id, "model": job.get("model", "default"),
                     "language": job.get("language", "auto"), "output_dir": work_path, "device": "cuda"},
                    progress_callback=progress,
                    checkpoint=check,
                )
                check("publish")
                patch({"stage": "uploading", "progress": 95})
                uploaded = True
                self.client.storage.from_("outputs").upload(
                    path=remote_output, file=stempack.read_bytes(),
                    file_options={"content-type": "application/zip"},
                )
                finished = bool(patch({
                    "status": "done", "output_path": remote_output, "stage": "done", "progress": 100,
                    "finished_at": datetime.datetime.now(datetime.timezone.utc).isoformat(), "error": None,
                }))
                if not finished:
                    raise JobCancelled()
                logger.info("Job %s completed", job_id)
        except JobCancelled:
            logger.info("Job %s cancelled at a checkpoint", job_id)
        except Exception as err:
            logger.error("Job %s processing failed (%s)", job_id, type(err).__name__)
            try:
                patch({
                    "status": "failed", "stage": "failed", "error": "Audio processing failed",
                    "finished_at": datetime.datetime.now(datetime.timezone.utc).isoformat(),
                })
            except Exception as mark_err:
                logger.warning("Failed recording job error: %s", type(mark_err).__name__)
        finally:
            if uploaded and not finished:
                # A lost PATCH response could hide an already published result; preserve it.
                try:
                    rows = self.client.table("jobs").select("status").eq("id", job_id).limit(1).execute().data
                    if not rows or rows[0]["status"] in ("cancelled", "failed"):
                        self.clean_objects("outputs", [remote_output])
                except Exception:
                    pass
            try:
                rows = self.client.table("jobs").select("status").eq("id", job_id).limit(1).execute().data
                if not rows or rows[0]["status"] in ("done", "failed", "cancelled"):
                    self.clean_objects("inputs", [remote_input])
            except Exception:
                pass
            ended.set()
            pulse.join()
            self.current_job_id = None
            self.idle_start_time = time.time()
            self.send_heartbeat(state="online")

    def run(self):
        """Main worker execution loop."""
        logger.info("Initializing Splislices Worker %s...", WORKER_VERSION)
        self.send_heartbeat(state="online")
        self.cleanup()
        next_cleanup = time.monotonic() + 60
        logger.info(f"Worker is ONLINE. Listening for jobs (poll={POLL_INTERVAL_SEC}s, idle_timeout={IDLE_TIMEOUT_SEC/60:.0f}m)...")

        try:
            while self.running:
                # 1. Heartbeat check
                if time.time() - self.last_heartbeat_time >= HEARTBEAT_INTERVAL_SEC:
                    self.send_heartbeat()

                if time.monotonic() >= next_cleanup:
                    self.clean_cancelled_inputs()
                    next_cleanup = time.monotonic() + 60

                # 2. Stale job recovery
                self.requeue_stale_jobs()

                # 3. Check and claim job
                job = self.claim_next_job()
                if job:
                    self.process_job(job)
                else:
                    # Check idle timeout
                    idle_sec = time.time() - self.idle_start_time
                    if idle_sec >= IDLE_TIMEOUT_SEC:
                        logger.info(f"Worker idle for {idle_sec/60:.1f} minutes (>= {IDLE_TIMEOUT_SEC/60:.0f}m). Shutting down automatically.")
                        break

                time.sleep(POLL_INTERVAL_SEC)

        finally:
            logger.info("Setting worker state to OFFLINE...")
            self.current_job_id = None
            self.send_heartbeat(state="offline")
            logger.info("Splislices Worker gracefully exited.")


if __name__ == "__main__":
    worker = SplislicesWorker()
    worker.run()
