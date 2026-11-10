"""
Skrip pengujian integrasi Supabase (REST & Storage)
Menggunakan standar library Python (urllib) tanpa dependensi eksternal.
Menguji:
1. Pembuatan dan pembacaan job oleh anon role
2. Unggah ke bucket inputs oleh anon role
3. Pembacaan dan penghapusan bucket inputs oleh service_role
4. Unggah ke bucket outputs oleh service_role
5. Pembacaan dan penghapusan bucket outputs oleh anon role
6. Pembersihan data uji
"""

import json
import os
import sys
import urllib.error
import urllib.request
import uuid

def load_env(env_path=".env"):
    env_vars = {}
    if not os.path.exists(env_path):
        print(f"Error: {env_path} tidak ditemukan.")
        sys.exit(1)
    with open(env_path, "r", encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if line and not line.startswith("#") and "=" in line:
                key, val = line.split("=", 1)
                env_vars[key.strip()] = val.strip()
    return env_vars

def http_request(url, method="GET", headers=None, data=None):
    if headers is None:
        headers = {}
    req = urllib.request.Request(url, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(req) as response:
            return response.status, response.read()
    except urllib.error.HTTPError as e:
        return e.code, e.read()

def main():
    env = load_env()
    supabase_url = env.get("SUPABASE_URL", "").rstrip("/")
    anon_key = env.get("SUPABASE_ANON_KEY", "")
    service_key = env.get("SUPABASE_SERVICE_ROLE_KEY", "")

    if not supabase_url or not anon_key:
        print("[FAIL] SUPABASE_URL atau SUPABASE_ANON_KEY tidak ditemukan di .env")
        sys.exit(1)

    if not service_key:
        print("[PENDING] SUPABASE_SERVICE_ROLE_KEY belum diisi di .env. Mohon isi terlebih dahulu.")
        sys.exit(2)

    test_device_id = str(uuid.uuid4())
    test_content = b"Splislices test payload content for Tahap 0 verification."
    print("--- Memulai Pengujian Supabase REST & Storage ---")

    # 1. Anon: Buat job
    job_payload = json.dumps({
        "device_id": test_device_id,
        "status": "queued",
        "model": "default",
        "language": "auto",
        "original_filename": "test_song.mp3",
        "input_path": f"{test_device_id}/test_song.mp3"
    }).encode("utf-8")

    headers_anon = {
        "apikey": anon_key,
        "Authorization": f"Bearer {anon_key}",
        "Content-Type": "application/json",
        "Prefer": "return=representation"
    }

    status, resp = http_request(f"{supabase_url}/rest/v1/jobs", method="POST", headers=headers_anon, data=job_payload)
    if status in (200, 201):
        job_data = json.loads(resp.decode("utf-8"))[0]
        job_id = job_data["id"]
        print(f"[PASS] 1. Anon insert job sukses (status {status})")
    else:
        print(f"[FAIL] 1. Anon insert job gagal (status {status}): {resp.decode('utf-8')}")
        sys.exit(1)

    # 2. Anon: Baca job
    status, resp = http_request(f"{supabase_url}/rest/v1/jobs?device_id=eq.{test_device_id}", method="GET", headers=headers_anon)
    if status == 200:
        jobs = json.loads(resp.decode("utf-8"))
        assert len(jobs) == 1 and jobs[0]["id"] == job_id
        print(f"[PASS] 2. Anon select job sukses (status {status})")
    else:
        print(f"[FAIL] 2. Anon select job gagal (status {status}): {resp.decode('utf-8')}")
        sys.exit(1)

    # 3. Anon: Upload file ke inputs bucket
    headers_upload_anon = {
        "apikey": anon_key,
        "Authorization": f"Bearer {anon_key}",
        "Content-Type": "application/octet-stream"
    }
    input_file_path = f"{test_device_id}/test_input.bin"
    status, resp = http_request(f"{supabase_url}/storage/v1/object/inputs/{input_file_path}", method="POST", headers=headers_upload_anon, data=test_content)
    if status in (200, 201):
        print(f"[PASS] 3. Anon upload ke bucket 'inputs' sukses (status {status})")
    else:
        print(f"[FAIL] 3. Anon upload ke bucket 'inputs' gagal (status {status}): {resp.decode('utf-8')}")
        sys.exit(1)

    # 4. Service Role: Unduh dari inputs bucket
    headers_service = {
        "apikey": service_key,
        "Authorization": f"Bearer {service_key}"
    }
    status, resp = http_request(f"{supabase_url}/storage/v1/object/inputs/{input_file_path}", method="GET", headers=headers_service)
    if status == 200 and resp == test_content:
        print(f"[PASS] 4. Service Role unduh dari 'inputs' sukses (status {status})")
    else:
        print(f"[FAIL] 4. Service Role unduh dari 'inputs' gagal (status {status}): {resp}")
        sys.exit(1)

    # 5. Service Role: Hapus file dari inputs bucket
    status, resp = http_request(f"{supabase_url}/storage/v1/object/inputs/{input_file_path}", method="DELETE", headers=headers_service)
    if status in (200, 204):
        print(f"[PASS] 5. Service Role hapus file 'inputs' sukses (status {status})")
    else:
        print(f"[FAIL] 5. Service Role hapus file 'inputs' gagal (status {status}): {resp.decode('utf-8')}")
        sys.exit(1)

    # 6. Service Role: Upload file ke outputs bucket
    output_file_path = f"{test_device_id}/test_output.zip"
    headers_upload_service = {
        "apikey": service_key,
        "Authorization": f"Bearer {service_key}",
        "Content-Type": "application/octet-stream"
    }
    status, resp = http_request(f"{supabase_url}/storage/v1/object/outputs/{output_file_path}", method="POST", headers=headers_upload_service, data=test_content)
    if status in (200, 201):
        print(f"[PASS] 6. Service Role upload ke 'outputs' sukses (status {status})")
    else:
        print(f"[FAIL] 6. Service Role upload ke 'outputs' gagal (status {status}): {resp.decode('utf-8')}")
        sys.exit(1)

    # 7. Anon: Unduh file dari outputs bucket
    status, resp = http_request(f"{supabase_url}/storage/v1/object/outputs/{output_file_path}", method="GET", headers=headers_anon)
    if status == 200 and resp == test_content:
        print(f"[PASS] 7. Anon unduh dari 'outputs' sukses (status {status})")
    else:
        print(f"[FAIL] 7. Anon unduh dari 'outputs' gagal (status {status}): {resp}")
        sys.exit(1)

    # 8. Anon: Hapus file dari outputs bucket
    headers_delete_anon = {
        "apikey": anon_key,
        "Authorization": f"Bearer {anon_key}"
    }
    status, resp = http_request(f"{supabase_url}/storage/v1/object/outputs/{output_file_path}", method="DELETE", headers=headers_delete_anon)
    if status in (200, 204):
        print(f"[PASS] 8. Anon hapus file 'outputs' sukses (status {status})")
    else:
        print(f"[FAIL] 8. Anon hapus file 'outputs' gagal (status {status}): {resp.decode('utf-8')}")
        sys.exit(1)

    # 9. Service Role: Bersihkan row test job
    status, resp = http_request(f"{supabase_url}/rest/v1/jobs?id=eq.{job_id}", method="DELETE", headers=headers_service)
    if status in (200, 204):
        print(f"[PASS] 9. Service Role bersihkan test job sukses (status {status})")
    else:
        print(f"[FAIL] 9. Service Role bersihkan test job gagal (status {status}): {resp.decode('utf-8')}")

    print("\n--- Seluruh Pengujian Supabase REST & Storage LULUS 100% ---")

if __name__ == "__main__":
    main()
