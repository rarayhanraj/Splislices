"""
Test roundtrip for Supabase jobs table and storage buckets (inputs and outputs).
Tests:
1. Job creation via REST API (anon key)
2. Upload to inputs bucket (anon key)
3. Download from inputs bucket (service_role key)
4. Upload to outputs bucket (service_role key)
5. Download from outputs bucket (anon key)
6. Cleanup test files & test job
"""

import os
import sys
import uuid
import requests

def load_env():
    env_vars = {}
    env_path = os.path.join(os.path.dirname(__file__), "..", ".env")
    if not os.path.exists(env_path):
        print("ERROR: .env file not found")
        sys.exit(1)
    with open(env_path, "r", encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if line and not line.startswith("#") and "=" in line:
                k, v = line.split("=", 1)
                env_vars[k.strip()] = v.strip().strip("'\"")
    return env_vars

def main():
    env = load_env()
    url = env.get("SUPABASE_URL")
    anon_key = env.get("SUPABASE_ANON_KEY")
    service_key = env.get("SUPABASE_SERVICE_ROLE_KEY")

    if not url or not anon_key or not service_key:
        print("ERROR: Missing SUPABASE_URL, SUPABASE_ANON_KEY, or SUPABASE_SERVICE_ROLE_KEY in .env")
        sys.exit(1)

    print(f"Testing against Supabase URL: {url}")
    device_id = f"test-device-{uuid.uuid4()}"
    test_job_id = None
    input_file_name = f"test_input_{uuid.uuid4().hex[:8]}.txt"
    output_file_name = f"test_output_{uuid.uuid4().hex[:8]}.txt"
    test_content = b"Splislices synthetic audio test payload."

    # 1. Insert Job (Anon key)
    print("\n[1/6] Inserting test job with anon key...")
    headers_anon = {
        "apikey": anon_key,
        "Authorization": f"Bearer {anon_key}",
        "Content-Type": "application/json",
        "Prefer": "return=representation"
    }
    job_payload = {
        "device_id": device_id,
        "status": "queued",
        "model": "default",
        "language": "auto",
        "original_filename": "test.mp3",
        "input_path": f"inputs/{input_file_name}"
    }
    r = requests.post(f"{url}/rest/v1/jobs", headers=headers_anon, json=job_payload)
    if r.status_code not in (200, 201):
        print(f"FAILED to insert job: HTTP {r.status_code} - {r.text}")
        sys.exit(1)
    created_job = r.json()[0]
    test_job_id = created_job["id"]
    print(f"SUCCESS: Created job ID {test_job_id}")

    # 2. Upload to 'inputs' bucket (Anon key)
    print("\n[2/6] Uploading test file to 'inputs' bucket with anon key...")
    storage_headers_anon = {
        "apikey": anon_key,
        "Authorization": f"Bearer {anon_key}",
        "Content-Type": "text/plain"
    }
    r = requests.post(
        f"{url}/storage/v1/object/inputs/{input_file_name}",
        headers=storage_headers_anon,
        data=test_content
    )
    if r.status_code not in (200, 201):
        print(f"FAILED to upload to inputs: HTTP {r.status_code} - {r.text}")
        sys.exit(1)
    print(f"SUCCESS: Uploaded inputs/{input_file_name}")

    # 3. Download from 'inputs' bucket (Service Role key - Worker simulation)
    print("\n[3/6] Downloading test file from 'inputs' with service_role key...")
    storage_headers_service = {
        "apikey": service_key,
        "Authorization": f"Bearer {service_key}"
    }
    r = requests.get(
        f"{url}/storage/v1/object/inputs/{input_file_name}",
        headers=storage_headers_service
    )
    if r.status_code != 200 or r.content != test_content:
        print(f"FAILED to download from inputs: HTTP {r.status_code}")
        sys.exit(1)
    print("SUCCESS: Downloaded and verified content matches!")

    # 4. Upload to 'outputs' bucket (Service Role key - Worker simulation)
    print("\n[4/6] Uploading test package to 'outputs' bucket with service_role key...")
    r = requests.post(
        f"{url}/storage/v1/object/outputs/{output_file_name}",
        headers={**storage_headers_service, "Content-Type": "text/plain"},
        data=test_content
    )
    if r.status_code not in (200, 201):
        print(f"FAILED to upload to outputs: HTTP {r.status_code} - {r.text}")
        sys.exit(1)
    print(f"SUCCESS: Uploaded outputs/{output_file_name}")

    # 5. Download from 'outputs' bucket (Anon key - Mobile app simulation)
    print("\n[5/6] Downloading test package from 'outputs' with anon key...")
    r = requests.get(
        f"{url}/storage/v1/object/outputs/{output_file_name}",
        headers=storage_headers_anon
    )
    if r.status_code != 200 or r.content != test_content:
        print(f"FAILED to download from outputs: HTTP {r.status_code} - {r.text}")
        sys.exit(1)
    print("SUCCESS: Downloaded and verified content matches!")

    # 6. Cleanup (Delete objects and job)
    print("\n[6/6] Cleaning up test objects and test job...")
    r_del_in = requests.delete(
        f"{url}/storage/v1/object/inputs",
        headers={**storage_headers_service, "Content-Type": "application/json"},
        json={"prefixes": [input_file_name, "test_input_57637e8b.txt"]}
    )
    r_del_out = requests.delete(
        f"{url}/storage/v1/object/outputs",
        headers={**storage_headers_service, "Content-Type": "application/json"},
        json={"prefixes": [output_file_name, "21195be1-6163-4165-82fc-006072889d0c/test_output.zip"]}
    )
    headers_service = {
        "apikey": service_key,
        "Authorization": f"Bearer {service_key}"
    }
    r_del_job = requests.delete(
        f"{url}/rest/v1/jobs?id=eq.{test_job_id}",
        headers=headers_service
    )
    print(f"Cleanup results: inputs delete: {r_del_in.status_code}, outputs delete: {r_del_out.status_code}, job delete: {r_del_job.status_code}")
    print("\n>>> ALL SUPABASE TESTS PASSED SUCCESSFULLY! <<<")

if __name__ == "__main__":
    main()
