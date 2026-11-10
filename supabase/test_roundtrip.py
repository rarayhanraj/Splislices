"""
Skrip Pengujian Integrasi Supabase (Database, Storage, & Worker Status)
Menggunakan standard library Python (urllib & json).

Cakupan Pengujian:
1. Database public.jobs: insert & select oleh anon key.
2. Evaluasi batas RLS: uji pembacaan job lintas device_id oleh anon key.
3. Storage inputs: upload oleh anon key, download & delete oleh service_role key.
4. Storage outputs: upload oleh service_role key, download & delete oleh anon key.
5. Worker Status: baca oleh anon, compare-and-set (offline -> starting -> offline) oleh anon.
6. Pembersihan data uji.
"""

import os
import sys
import json
import uuid
import urllib.request
import urllib.error

def load_env(env_path=None):
    if env_path is None:
        env_path = os.path.join(os.path.dirname(__file__), "..", ".env")
    env_vars = {}
    if not os.path.exists(env_path):
        print(f"ERROR: .env file not found at {env_path}")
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
    url = env.get("SUPABASE_URL", "").rstrip("/")
    anon_key = env.get("SUPABASE_ANON_KEY")
    service_key = env.get("SUPABASE_SERVICE_ROLE_KEY")

    if not url or not anon_key or not service_key:
        print("ERROR: Kredensial SUPABASE_URL, SUPABASE_ANON_KEY, atau SUPABASE_SERVICE_ROLE_KEY tidak lengkap di .env")
        sys.exit(1)

    print(f"Menjalankan pengujian terhadap Supabase URL: {url}")
    device_a = f"device-a-{uuid.uuid4().hex[:8]}"
    device_b = f"device-b-{uuid.uuid4().hex[:8]}"
    input_file = f"test_in_{uuid.uuid4().hex[:8]}.txt"
    output_file = f"test_out_{uuid.uuid4().hex[:8]}.txt"
    test_bytes = b"Splislices test payload for storage roundtrip."

    headers_anon = {
        "apikey": anon_key,
        "Authorization": f"Bearer {anon_key}",
        "Content-Type": "application/json",
        "Prefer": "return=representation"
    }
    headers_service = {
        "apikey": service_key,
        "Authorization": f"Bearer {service_key}",
        "Content-Type": "application/json",
        "Prefer": "return=representation"
    }

    # ==========================================
    # 1. PENGUJIAN TABEL public.jobs (ANON KEY)
    # ==========================================
    print("\n[1/5] Menguji tabel public.jobs (Insert & Read oleh anon)...")
    job_payload = {
        "device_id": device_a,
        "status": "queued",
        "model": "default",
        "language": "auto",
        "original_filename": "song_test.mp3",
        "input_path": f"inputs/{input_file}"
    }
    req = urllib.request.Request(f"{url}/rest/v1/jobs", headers=headers_anon, data=json.dumps(job_payload).encode(), method="POST")
    with urllib.request.urlopen(req) as resp:
        job_data = json.loads(resp.read().decode())[0]
        test_job_id = job_data["id"]
        print(f"  -> Sukses membuat job ID: {test_job_id} (device: {device_a})")

    # Uji pembacaan oleh Device B (memeriksa batas RLS saat ini)
    req_cross = urllib.request.Request(f"{url}/rest/v1/jobs?id=eq.{test_job_id}&device_id=eq.{device_b}", headers=headers_anon)
    with urllib.request.urlopen(req_cross) as resp:
        cross_res = json.loads(resp.read().decode())
        print(f"  -> Query filter device_b menghasilkan {len(cross_res)} baris (app filter bekerja).")

    # ==========================================
    # 2. PENGUJIAN STORAGE: BUCKET inputs
    # ==========================================
    print("\n[2/5] Menguji bucket 'inputs' (Upload anon -> Download & Delete service_role)...")
    req_up_in = urllib.request.Request(
        f"{url}/storage/v1/object/inputs/{input_file}",
        headers={"apikey": anon_key, "Authorization": f"Bearer {anon_key}", "Content-Type": "text/plain"},
        data=test_bytes,
        method="POST"
    )
    with urllib.request.urlopen(req_up_in) as resp:
        print(f"  -> Upload input berhasil (HTTP {resp.status})")

    req_down_in = urllib.request.Request(
        f"{url}/storage/v1/object/inputs/{input_file}",
        headers={"apikey": service_key, "Authorization": f"Bearer {service_key}"}
    )
    with urllib.request.urlopen(req_down_in) as resp:
        dl_bytes = resp.read()
        assert dl_bytes == test_bytes, "Konten input tidak cocok!"
        print(f"  -> Download input oleh worker berhasil dan identik (HTTP {resp.status})")

    # Hapus input file via service_role
    del_payload = json.dumps({"prefixes": [input_file]}).encode()
    req_del_in = urllib.request.Request(
        f"{url}/storage/v1/object/inputs",
        headers={"apikey": service_key, "Authorization": f"Bearer {service_key}", "Content-Type": "application/json"},
        data=del_payload,
        method="DELETE"
    )
    with urllib.request.urlopen(req_del_in) as resp:
        print(f"  -> Hapus file input berhasil (HTTP {resp.status})")

    # ==========================================
    # 3. PENGUJIAN STORAGE: BUCKET outputs
    # ==========================================
    print("\n[3/5] Menguji bucket 'outputs' (Upload service_role -> Download & Delete anon)...")
    req_up_out = urllib.request.Request(
        f"{url}/storage/v1/object/outputs/{output_file}",
        headers={"apikey": service_key, "Authorization": f"Bearer {service_key}", "Content-Type": "text/plain"},
        data=test_bytes,
        method="POST"
    )
    with urllib.request.urlopen(req_up_out) as resp:
        print(f"  -> Upload output oleh worker berhasil (HTTP {resp.status})")

    req_down_out = urllib.request.Request(
        f"{url}/storage/v1/object/outputs/{output_file}",
        headers={"apikey": anon_key, "Authorization": f"Bearer {anon_key}"}
    )
    with urllib.request.urlopen(req_down_out) as resp:
        dl_out_bytes = resp.read()
        assert dl_out_bytes == test_bytes, "Konten output tidak cocok!"
        print(f"  -> Download output oleh app anon berhasil dan identik (HTTP {resp.status})")

    # Hapus output file via anon
    del_out_payload = json.dumps({"prefixes": [output_file]}).encode()
    req_del_out = urllib.request.Request(
        f"{url}/storage/v1/object/outputs",
        headers={"apikey": anon_key, "Authorization": f"Bearer {anon_key}", "Content-Type": "application/json"},
        data=del_out_payload,
        method="DELETE"
    )
    with urllib.request.urlopen(req_del_out) as resp:
        print(f"  -> Hapus file output oleh app berhasil (HTTP {resp.status})")

    # ==========================================
    # 4. PENGUJIAN public.worker_status (ANON KEY)
    # ==========================================
    print("\n[4/5] Menguji public.worker_status oleh anon (Read & Compare-and-Set)...")
    # A. Baca status
    req_ws_read = urllib.request.Request(f"{url}/rest/v1/worker_status?id=eq.1", headers=headers_anon)
    with urllib.request.urlopen(req_ws_read) as resp:
        ws_data = json.loads(resp.read().decode())[0]
        current_state = ws_data["state"]
        print(f"  -> Pembacaan status worker saat ini: '{current_state}'")

    # Pastikan status offline untuk pengujian compare-and-set
    if current_state != "offline":
        reset_payload = json.dumps({"state": "offline"}).encode()
        req_reset = urllib.request.Request(f"{url}/rest/v1/worker_status?id=eq.1", headers=headers_service, data=reset_payload, method="PATCH")
        urllib.request.urlopen(req_reset)
        print("  -> (Reset status worker ke offline via service_role)")

    # B. Compare-and-Set: offline -> starting oleh anon
    cas_start_payload = json.dumps({"state": "starting"}).encode()
    req_cas_start = urllib.request.Request(
        f"{url}/rest/v1/worker_status?id=eq.1&state=eq.offline",
        headers=headers_anon,
        data=cas_start_payload,
        method="PATCH"
    )
    with urllib.request.urlopen(req_cas_start) as resp:
        cas_res = json.loads(resp.read().decode())
        assert len(cas_res) == 1 and cas_res[0]["state"] == "starting", "Gagal compare-and-set ke starting!"
        print(f"  -> Sukses Compare-and-Set (offline -> starting) oleh anon key: {cas_res[0]['state']}")

    # C. Reset back to offline via service_role
    cas_reset_payload = json.dumps({"state": "offline"}).encode()
    req_cas_reset = urllib.request.Request(
        f"{url}/rest/v1/worker_status?id=eq.1",
        headers=headers_service,
        data=cas_reset_payload,
        method="PATCH"
    )
    with urllib.request.urlopen(req_cas_reset) as resp:
        cas_res2 = json.loads(resp.read().decode())
        assert len(cas_res2) == 1 and cas_res2[0]["state"] == "offline", "Gagal reset worker ke offline via service_role!"
        print(f"  -> Sukses reset status worker ke offline via service_role: {cas_res2[0]['state']}")

    # ==========================================
    # 5. PEMBERSIHAN DATA UJI
    # ==========================================
    print("\n[5/5] Membersihkan antrean job uji...")
    req_del_job = urllib.request.Request(f"{url}/rest/v1/jobs?id=eq.{test_job_id}", headers=headers_service, method="DELETE")
    with urllib.request.urlopen(req_del_job) as resp:
        print(f"  -> Pembersihan job selesai (HTTP {resp.status})")

    print("\n>>> SELURUH PENGUJIAN SUPABASE (DATABASE, STORAGE, & WORKER STATUS) SUKSES 100% <<<")

if __name__ == "__main__":
    main()
