"""Run live Gerbang 5.1 checks using only synthetic data; never print credentials."""
import argparse
from datetime import datetime, timezone
import io
import os
import math
import struct
import time
import uuid
import wave

import requests
from dotenv import load_dotenv

LIMIT = 45 * 1024 * 1024
FORMATS = {"mp3":"audio/mpeg", "m4a":"audio/mp4", "wav":"audio/wav",
           "flac":"audio/flac", "aiff":"audio/aiff", "ogg":"audio/ogg", "opus":"audio/ogg"}

def wave_bytes(seconds):
    output = io.BytesIO()
    with wave.open(output, "wb") as writer:
        writer.setparams((1, 2, 44100, 0, 'NONE', 'not compressed'))
        beat = b"".join(struct.pack("<h", int(6000 * math.sin(2 * math.pi * 220 * i / 44100) *
                                              (.15 + .85 * math.exp(-i / 1900)))) for i in range(22050))
        writer.writeframes(beat * (2 * seconds))
    return output.getvalue()

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=["rls", "worker", "edge"])
    args = parser.parse_args()
    load_dotenv()
    url = os.environ["SUPABASE_URL"].rstrip("/")
    anon = os.getenv("SUPABASE_PUBLISHABLE_KEY") or os.environ["SUPABASE_ANON_KEY"]
    service = os.environ["SUPABASE_SERVICE_ROLE_KEY"]
    device, other = (str(uuid.uuid4()) for _ in range(2))
    fixtures = []
    def call(method, path, who=device, admin=False, **kwargs):
        key = service if admin else anon
        return requests.request(method, url + path, headers={
            "apikey":key, **({} if key.startswith("sb_publishable_") else {"Authorization":"Bearer "+key}), "x-device-id":who,
            "Prefer":"return=representation", **kwargs.pop("headers", {})}, timeout=60, **kwargs)
    def expect(response, codes, label):
        assert response.status_code in codes, (label, response.status_code, response.headers.get("CF-Cache-Status"))
        print(f"{label}: HTTP {response.status_code}", flush=True)
        return response
    def fixture(ext="wav"):
        job = str(uuid.uuid4())
        path = f"{device}/{job}/source.{ext}"
        fixtures.append((job,path,f"{device}/{job}/result.stempack.zip"))
        return job,path
    def upload(path, content, who=device, mime="audio/wav"):
        return call("POST", "/storage/v1/object/inputs/"+path, who, data=content, headers={"Content-Type":mime, "Cache-Control":"max-age=0"})
    def make_job(job,path,who=device,status="queued"):
        return call("POST", "/rest/v1/jobs", who, json={
            "id":job,"device_id":device,"input_path":path,"status":status,
            "model":"htdemucs_ft","original_filename":path.rsplit("/",1)[1]})
    def get_job(job, who=device):
        return call("GET","/rest/v1/jobs?id=eq."+job,who).json()
    try:
        if args.mode == "rls":
            for ext,mime in FORMATS.items():
                job,path = fixture(ext)
                expect(upload(path, b"storage MIME fixture", mime=mime), {200,201}, f"{ext} allowlist")
            job,path = fixture()
            expect(upload(path,b"\0"*(LIMIT+1)), {400,413}, "over 45 MB rejected")
            expect(upload(path,b"test",mime="text/plain"), {400,415}, "non-audio MIME rejected")
            expect(upload(path,b"test",other), {400,403}, "foreign input upload rejected")
            expect(upload(path,wave_bytes(1)), {200,201}, "own WAV upload")
            for who in (device, other):
                expect(call("GET","/storage/v1/object/authenticated/inputs/"+path,who),{400,403,404},"direct private input denied")
            expect(make_job(job,path,other),{401,403},"foreign insert rejected")
            expect(make_job(job,path,status="processing"),{401,403},"non-queued insert rejected")
            expect(make_job(job,path),{200,201},"own queued insert")
            assert len(get_job(job)) == 1 and get_job(job,other) == [] and get_job(job,"") == []
            assert call("PATCH","/rest/v1/jobs?id=eq."+job,other,json={"status":"cancelled"}).json() == []
            expect(call("PATCH","/rest/v1/jobs?id=eq."+job,json={"status":"done"}),{401,403},"illegal status rejected")
            expect(call("PATCH","/rest/v1/jobs?id=eq."+job,json={"status":"cancelled","input_path":"other"}),{401,403},"illegal column rejected")
            expect(call("PATCH","/rest/v1/worker_status?id=eq.1",json={"state":"starting"}),{401,403},"worker write rejected")
            out = fixtures[-1][2]
            expect(call("POST","/storage/v1/object/outputs/"+out,admin=True,data=b"zip",
                        headers={"Content-Type":"application/zip","Cache-Control":"max-age=0"}),{200,201},"fixture output")
            expect(call("PATCH","/rest/v1/jobs?id=eq."+job,admin=True,
                        json={"status":"done","output_path":out}),{200},"publish fixture output")
            def edge(action, who=device):
                return call("POST","/functions/v1/start-worker",who,json={"action":action,"job":job})
            expect(edge("download",other),{404},"foreign signing denied (cold)")
            link=expect(edge("download"),{200},"own signed download").json()["path"]
            expect(requests.get(url+link,timeout=60),{200},"own signed object readable")
            expect(edge("download",other),{404},"foreign signing denied (warm)")
            expect(call("GET","/storage/v1/object/authenticated/outputs/"+out,other),{400,403,404},"direct download denied")
            expect(edge("delete_output",other),{404},"foreign deletion denied")
            expect(edge("delete_output"),{409},"unacknowledged deletion denied")
            expect(edge("ack"),{200},"import acknowledgement")
            assert get_job(job)[0]["downloaded_at"]
            expect(edge("delete_output"),{200},"own output delete")
            expect(call("PATCH","/rest/v1/jobs?id=eq."+job,admin=True,json={"status":"queued"}),{200},"restore queued fixture")
            expect(call("POST","/functions/v1/start-worker",json={"action":"cancel","job":job,"path":path}),{200},"queued cancellation")
            assert get_job(job)[0]["status"] == "cancelled"
            expect(call("GET","/storage/v1/object/authenticated/inputs/"+path,admin=True),{400,403,404},"queued input removed")
        elif args.mode == "edge":
            job,path = fixture()
            expect(upload(path,wave_bytes(12)),{200,201},"edge test input")
            expect(make_job(job,path),{200,201},"edge test queued job")
            from concurrent.futures import ThreadPoolExecutor
            worker_path = "/rest/v1/worker_status?id=eq.1&select=state,worker_version,last_heartbeat"
            worker = call("GET", worker_path).json()[0]
            last_heartbeat = worker["last_heartbeat"]
            stale = not last_heartbeat or (datetime.now(timezone.utc) -
                datetime.fromisoformat(last_heartbeat)).total_seconds() > 90
            assert worker["state"] == "offline" or (worker["state"] in ("online", "busy") and stale), (
                "Edge test requires an offline worker or an expired heartbeat")
            invoke_at = time.monotonic()

            def start():
                response = call("POST", "/functions/v1/start-worker", json={})
                return response.status_code, response.json()

            with ThreadPoolExecutor(max_workers=2) as pool:
                responses = list(pool.map(lambda _: start(), range(2)))
            print("Edge responses:", responses, flush=True)
            starts = [body for status, body in responses if status == 200 and body.get("started") is True]
            assert len(starts) == 1 and responses.count((200, {"started": False})) == 1, responses
            accepted_at = time.monotonic()
            print(f"Edge accepted one push after {accepted_at - invoke_at:.1f}s", flush=True)
            while time.monotonic() - accepted_at < 900:
                row = call("GET", worker_path).json()[0]
                if row["state"] in ("online", "busy"):
                    print(f"Edge push to first observed heartbeat: {time.monotonic()-accepted_at:.1f}s "
                          f"(worker {row['worker_version']}, {row['state']})", flush=True)
                    break
                time.sleep(5)
            else:
                raise TimeoutError("Edge push accepted without a fresh worker heartbeat")
            while time.monotonic() - accepted_at < 1200:
                row = get_job(job)[0]
                if row["status"] in ("done", "failed", "cancelled"):
                    assert row["status"] == "done", row
                    print(f"Edge fixture {job}: done", flush=True)
                    break
                time.sleep(5)
            else:
                raise TimeoutError("The worker did not finish the Edge fixture")

        else:
            for kind, content in [("success",wave_bytes(20)),("failed",b"corrupt"),("cancelled",wave_bytes(90))]:
                job,path=fixture()
                expect(upload(path,content),{200,201},f"{kind} input")
                expect(make_job(job,path),{200,201},f"{kind} job {job}")
                start=time.monotonic()
                cancelled=False
                while time.monotonic()-start < 1200:
                    row=get_job(job)[0]
                    if kind=="cancelled" and row["status"]=="processing" and row["stage"]=="separating" and not cancelled:
                        expect(call("PATCH","/rest/v1/jobs?id=eq."+job,json={"status":"cancelled"}),{200},"cancel during separation")
                        cancelled=True
                    if row["status"] in ("done","failed","cancelled"):
                        assert row["status"] == ("done" if kind=="success" else kind), row
                        if kind=="cancelled":
                            assert cancelled
                        if kind=="success":
                            import tempfile
                            from pathlib import Path
                            from pipeline.validator import validate_stempack
                            response=expect(call("GET","/storage/v1/object/authenticated/outputs/"+row["output_path"],admin=True),{200},"download output")
                            with tempfile.TemporaryDirectory() as tmp:
                                package=Path(tmp)/"test.stempack.zip"
                                package.write_bytes(response.content)
                                report=validate_stempack(package)
                                assert report.valid, report
                        if call("GET","/storage/v1/object/authenticated/inputs/"+path,admin=True).status_code != 200:
                            print(f"{kind} {job}: {row['status']}, input cleaned, {time.monotonic()-start:.1f}s",flush=True)
                            break
                    time.sleep(1 if kind=="cancelled" else 5)
                else:
                    raise TimeoutError(kind)
    finally:
        for job,path,out in fixtures:
            call("PATCH", "/rest/v1/jobs?id=eq."+job+"&status=in.(queued,processing)",
                 json={"status":"cancelled"})
            call("DELETE","/rest/v1/jobs?id=eq."+job,admin=True)
            call("DELETE","/storage/v1/object/inputs/"+path,admin=True)
            call("DELETE","/storage/v1/object/outputs/"+out,admin=True)

if __name__ == "__main__":
    main()


