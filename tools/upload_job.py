"""
Splislices CLI Job Uploader and Monitor Tool.
Uploads audio files, creates processing jobs in Supabase, monitors live worker progress,
downloads completed .stempack.zip packages, and validates package integrity.
Refs: PRD Section 4, 6, 15 (Tahap 2).
"""

import argparse
import datetime
import os
import sys
import time
import uuid
from pathlib import Path
from typing import Optional

# Ensure root workspace directory is in sys.path
sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from dotenv import load_dotenv
from supabase import Client, create_client

from pipeline.validator import validate_stempack

load_dotenv()

SUPABASE_URL = os.environ.get("SUPABASE_URL")
SUPABASE_KEY = os.environ.get("SUPABASE_SERVICE_ROLE_KEY")


def get_supabase_client() -> Client:
    if not SUPABASE_URL or not SUPABASE_KEY:
        raise ValueError("Missing SUPABASE_URL or SUPABASE_SERVICE_ROLE_KEY in environment or .env")
    return create_client(SUPABASE_URL, SUPABASE_KEY)


def upload_and_process(
    file_path: Path,
    model: str = "default",
    language: str = "auto",
    device_id: Optional[str] = None,
    download_dir: Path = Path("testdata/local/downloads"),
    poll_interval: float = 5.0,
    timeout_sec: float = 900.0,
    cleanup_remote: bool = True,
) -> bool:
    """Upload a single file, wait for worker completion, download and validate."""
    client = get_supabase_client()
    file_path = Path(file_path).resolve()
    if not file_path.exists():
        print(f"[ERROR] Audio file not found: {file_path}")
        return False

    job_id = str(uuid.uuid4())
    device_id = device_id or str(uuid.uuid4())
    download_dir = Path(download_dir).resolve()
    download_dir.mkdir(parents=True, exist_ok=True)

    ext = file_path.suffix.lower().lstrip(".")
    mime = {"mp3":"audio/mpeg", "m4a":"audio/mp4", "wav":"audio/wav", "flac":"audio/flac",
            "aiff":"audio/aiff", "aif":"audio/aiff", "ogg":"audio/ogg", "oga":"audio/ogg", "opus":"audio/ogg"}.get(ext)
    if not mime or file_path.stat().st_size > 45 * 1024 * 1024:
        print("[ERROR] Unsupported audio format or file larger than 45 MB.")
        return False
    remote_input_path = f"{device_id}/{job_id}/source.{ext}"
    print(f"\n=======================================================")
    print(f"[JOB] Creating job {job_id}")
    print(f"[FILE] {file_path.name} ({file_path.stat().st_size / (1024*1024):.2f} MB)")
    print(f"[MODEL] {model} | [LANG] {language} | [DEVICE] {device_id[:8]}...")

    # 1. Upload to Supabase Storage 'inputs'
    print(f"[UPLOAD] Uploading to Supabase 'inputs/{remote_input_path}'...")
    with open(file_path, "rb") as f:
        file_bytes = f.read()

    res = client.storage.from_("inputs").upload(
        path=remote_input_path,
        file=file_bytes,
        file_options={"content-type": mime},
    )
    print(f"[UPLOAD] Upload complete.")

    # 2. Insert row into 'jobs' table
    job_row = {
        "id": job_id,
        "device_id": device_id,
        "status": "queued",
        "model": model,
        "language": language,
        "original_filename": file_path.name,
        "input_path": remote_input_path,
        "stage": "queued",
        "progress": 0,
    }
    client.table("jobs").insert(job_row).execute()
    print(f"[QUEUE] Job registered with status 'queued'.")

    # 3. Poll for progress and completion
    start_time = time.time()
    last_stage = ""
    last_prog = -1

    while time.time() - start_time < timeout_sec:
        time.sleep(poll_interval)
        elapsed = time.time() - start_time

        job_query = client.table("jobs").select("*").eq("id", job_id).execute()
        if not job_query.data:
            print(f"[WARN] Job not found in database.")
            continue

        job_data = job_query.data[0]
        status = job_data.get("status")
        stage = job_data.get("stage", "unknown")
        progress = job_data.get("progress", 0)

        # Worker status check
        ws_query = client.table("worker_status").select("*").eq("id", 1).execute()
        ws_info = ""
        if ws_query.data:
            ws = ws_query.data[0]
            ws_state = ws.get("state")
            ws_hb = ws.get("last_heartbeat")
            ws_info = f" | Worker: {ws_state}"

        if stage != last_stage or progress != last_prog:
            print(f"[{elapsed:5.1f}s] Status: {status.upper()} | Stage: {stage} ({progress}%){ws_info}")
            last_stage = stage
            last_prog = progress

        if status == "done":
            output_remote = job_data.get("output_path")
            print(f"\n[DONE] Job completed successfully in {elapsed:.1f}s! Remote output: {output_remote}")

            # 4. Download package from 'outputs'
            local_pkg_path = download_dir / f"{job_id}.stempack.zip"
            print(f"[DOWNLOAD] Downloading package to {local_pkg_path}...")
            pkg_bytes = client.storage.from_("outputs").download(output_remote)
            with open(local_pkg_path, "wb") as f:
                f.write(pkg_bytes)

            pkg_size_mb = local_pkg_path.stat().st_size / (1024 * 1024)
            print(f"[DOWNLOAD] Downloaded {pkg_size_mb:.2f} MB.")

            # Update downloaded_at
            now_iso = datetime.datetime.now(datetime.timezone.utc).isoformat()
            client.table("jobs").update({"downloaded_at": now_iso}).eq("id", job_id).execute()

            # 5. Validate downloaded package
            print("[VALIDATE] Validating the downloaded package...")
            val = validate_stempack(local_pkg_path)
            print(f"[VALIDATE] Result: {val.summary()}")
            if not val.valid:
                print(f"[ERROR] Package failed contract validation: {val.errors}")
                return False

            # 6. Cleanup remote output if requested
            if cleanup_remote:
                print(f"[CLEANUP] Removing remote output file from Supabase storage...")
                try:
                    client.storage.from_("outputs").remove([output_remote])
                    print(f"[CLEANUP] Remote output removed.")
                except Exception as e:
                    print(f"[WARN] Failed to delete remote output: {e}")

            return True

        elif status == "failed":
            error_msg = job_data.get("error", "Unknown error")
            print(f"\n[FAILED] Job failed after {elapsed:.1f}s: {error_msg}")
            return False

        elif status == "cancelled":
            print(f"\n[CANCELLED] Job was cancelled.")
            return False

    print(f"\n[TIMEOUT] Job exceeded timeout of {timeout_sec}s.")
    return False


def main():
    parser = argparse.ArgumentParser(description="Splislices CLI Job Uploader and Monitor")
    parser.add_argument("files", nargs="+", help="Audio file path(s) to process")
    parser.add_argument("--model", default="default", choices=["default", "bs_roformer_sw", "htdemucs_6s", "htdemucs_ft"])
    parser.add_argument("--language", default="auto", help="Lyric language (auto, en, id)")
    parser.add_argument("--device-id", default=None, help="Custom device ID")
    parser.add_argument("--download-dir", default="testdata/local/downloads", help="Directory for downloaded packages")
    parser.add_argument("--no-cleanup", action="store_true", help="Do not delete remote output file after download")
    parser.add_argument("--timeout", type=float, default=900.0, help="Max wait seconds per job")

    args = parser.parse_args()

    results = []
    for f in args.files:
        ok = upload_and_process(
            file_path=Path(f),
            model=args.model,
            language=args.language,
            device_id=args.device_id,
            download_dir=Path(args.download_dir),
            cleanup_remote=not args.no_cleanup,
            timeout_sec=args.timeout,
        )
        results.append((f, ok))

    print("\n================== SUMMARY ==================")
    for f, ok in results:
        status_str = "SUCCESS" if ok else "FAILED"
        print(f"[{status_str}] {f}")

    if all(ok for _, ok in results):
        sys.exit(0)
    else:
        sys.exit(1)


if __name__ == "__main__":
    main()
