"""
Skrip pembuat notebook eksperimen Whisper Large-v3-Turbo
Membangun worker/experiments/tahap1_experiments.ipynb untuk Kaggle GPU Tesla T4.
Menguji model openai/whisper-large-v3-turbo:
1. Benchmark VRAM, waktu load, dan inferensi GPU Tesla T4 (FP16).
2. Transkripsi potongan 45 detik (vocal stem & full mix) untuk ketiga lagu uji:
   - The Jansen (offset 45s - 90s, Bahasa Indonesia)
   - Simple Plan (offset 50s - 95s, Bahasa Inggris)
   - Green Day (offset 60s - 105s, Bahasa Inggris)
3. Transkripsi durasi penuh (vocal stem & full mix) untuk mengukur RTF dan halusinasi.
4. Komparasi langsung side-by-side vs model whisper 'base' pada potongan yang sama.
5. Menghasilkan artefak JSON lirik sinkron yang presisi untuk dashboard review.
"""

import os
import nbformat as nbf

nb = nbf.v4.new_notebook()

# CELL 1: SETUP & DEPENDENCIES
c1 = r"""# SEL 1: DEPENDENSI & LINGKUNGAN GPU TESLA T4
import os
import sys
import subprocess
import time
import json
import threading

print("=" * 70)
print("SPLISLICES TAHAP 1 — BENCHMARK OPENAI WHISPER LARGE-V3-TURBO")
print("=" * 70)

# 1. Cek GPU via nvidia-smi
try:
    smi = subprocess.check_output(['nvidia-smi'], text=True)
    print("NVIDIA-SMI Output:\n" + smi[:500] + "...")
except Exception as e:
    print(f"Error nvidia-smi: {e}")

# 2. Pasang pustaka yang dibutuhkan
print("\nMemasang pustaka audio & model...")
pkgs = [
    'openai-whisper',
    'faster-whisper',
    'demucs',
    'soundfile',
    'librosa'
]
cmd_pip = [sys.executable, '-m', 'pip', 'install', '-q'] + pkgs
subprocess.run(cmd_pip, check=True)
print("Pustaka berhasil dipasang!")

import torch
import soundfile as sf
import librosa
import whisper

print(f"PyTorch Version: {torch.__version__}, CUDA available: {torch.cuda.is_available()}")
if torch.cuda.is_available():
    print(f"GPU Device: {torch.cuda.get_device_name(0)}")

avail_models = whisper.available_models()
print(f"OpenAI Whisper Available Models: {avail_models}")
assert "turbo" in avail_models, "'turbo' model tidak ditemukan di whisper.available_models()!"
print("Model 'turbo' terkonfirmasi tersedia!")
"""

# CELL 2: AUDIO PREPARATION & FAST DEMUCS VOCAL EXTRACTION
c2 = r"""# SEL 2: PREPARASI AUDIO & EKSTRAKSI VOKAL 45 DETIK
WORKDIR = "/kaggle/working/workspace"
EXP_OUT = "/kaggle/working/experiments_output"
os.makedirs(WORKDIR, exist_ok=True)
os.makedirs(EXP_OUT, exist_ok=True)

# VRAM Monitor class
class VRAMMonitor:
    def __init__(self, interval=0.05):
        self.interval = interval
        self.max_vram = 0.0
        self.running = False
        self.thread = None

    def _monitor(self):
        while self.running:
            try:
                res = subprocess.check_output(
                    ['nvidia-smi', '--query-gpu=memory.used', '--format=csv,nounits,noheader'],
                    text=True
                )
                val = float(res.strip().split('\n')[0])
                if val > self.max_vram:
                    self.max_vram = val
            except Exception:
                pass
            time.sleep(self.interval)

    def start(self):
        self.max_vram = 0.0
        self.running = True
        self.thread = threading.Thread(target=self._monitor)
        self.thread.daemon = True
        self.thread.start()

    def stop(self):
        self.running = False
        if self.thread:
            self.thread.join(timeout=1.0)
        return self.max_vram

# Cari lagu uji
test_songs = {}
for root, dirs, files in os.walk("/kaggle/input"):
    for f in files:
        low = f.lower()
        if "jansen" in low and (low.endswith(".m4a") or low.endswith(".mp3")):
            test_songs["ku_bukan_mesin_lotremu"] = os.path.join(root, f)
        elif "perfect" in low and (low.endswith(".m4a") or low.endswith(".mp3")):
            test_songs["perfect"] = os.path.join(root, f)
        elif ("green day" in low or "lies" in low) and (low.endswith(".m4a") or low.endswith(".mp3")):
            test_songs["one_of_my_lies"] = os.path.join(root, f)

print(f"Lagu uji ditemukan: {test_songs}")

songs_meta = [
    {
        "slug": "ku_bukan_mesin_lotremu",
        "title": "The Jansen — Ku Bukan Mesin Lotremu",
        "lang": "id",
        "excerpt_start_sec": 45.0,
        "duration": 45.0
    },
    {
        "slug": "perfect",
        "title": "Simple Plan — Perfect",
        "lang": "en",
        "excerpt_start_sec": 50.0,
        "duration": 45.0
    },
    {
        "slug": "one_of_my_lies",
        "title": "Green Day — One Of My Lies",
        "lang": "en",
        "excerpt_start_sec": 60.0,
        "duration": 45.0
    }
]

# Decode ke WAV 44.1kHz stereo
song_wavs = {}
for sm in songs_meta:
    slug = sm["slug"]
    src_path = test_songs[slug]
    out_wav = os.path.join(WORKDIR, f"{slug}_full.wav")
    cmd = ['ffmpeg', '-y', '-i', src_path, '-vn', '-ar', '44100', '-ac', '2', '-c:a', 'pcm_s16le', out_wav]
    subprocess.run(cmd, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, check=True)
    song_wavs[slug] = out_wav
    print(f"Decoded {slug}: {out_wav}")

# Ekstraksi vokal cepat via demucs (htdemucs)
print("\nMenjalankan Demucs untuk memisahkan vokal ketiga lagu...")
demucs_out = os.path.join(WORKDIR, "demucs_stems")
os.makedirs(demucs_out, exist_ok=True)

vocal_wavs_full = {}
vocal_wavs_45s = {}
full_wavs_45s = {}

for sm in songs_meta:
    slug = sm["slug"]
    in_wav = song_wavs[slug]
    print(f"Demucs pemisahan: {slug}...")
    t0 = time.time()
    cmd = [sys.executable, '-m', 'demucs.separate', '-n', 'htdemucs', '-o', demucs_out, in_wav]
    subprocess.run(cmd, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, check=True)
    t_sep = time.time() - t0
    print(f"Demucs {slug} selesai dalam {t_sep:.2f}s")
    
    # Path vokal demucs
    base_name = os.path.splitext(os.path.basename(in_wav))[0]
    voc_path = os.path.join(demucs_out, "htdemucs", base_name, "vocals.wav")
    assert os.path.exists(voc_path), f"Vocals not found: {voc_path}"
    vocal_wavs_full[slug] = voc_path
    
    # Potong 45 detik untuk full mix dan vocal stem
    start_s = sm["excerpt_start_sec"]
    dur_s = sm["duration"]
    
    # 45s Full Mix Cut
    cut_full = os.path.join(WORKDIR, f"{slug}_45s_full.wav")
    cmd_cf = ['ffmpeg', '-y', '-ss', str(start_s), '-t', str(dur_s), '-i', in_wav, '-vn', '-ar', '16000', '-ac', '1', cut_full]
    subprocess.run(cmd_cf, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, check=True)
    full_wavs_45s[slug] = cut_full
    
    # 45s Vocal Stem Cut
    cut_voc = os.path.join(WORKDIR, f"{slug}_45s_vocals.wav")
    cmd_cv = ['ffmpeg', '-y', '-ss', str(start_s), '-t', str(dur_s), '-i', voc_path, '-vn', '-ar', '16000', '-ac', '1', cut_voc]
    subprocess.run(cmd_cv, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, check=True)
    vocal_wavs_45s[slug] = cut_voc
    
    print(f"Prepared cuts for {slug}: 45s full & 45s vocals (16kHz mono)")

print("\nSeluruh audio input & potongan 45 detik siap!")
"""

# CELL 3: BENCHMARK WHISPER LARGE-V3-TURBO ON TESLA T4 GPU
c3 = r"""# SEL 3: BENCHMARK OPENAI/WHISPER-LARGE-V3-TURBO DI GPU TESLA T4
print("=" * 70)
print("BENCHMARK OPENAI WHISPER LARGE-V3-TURBO (PYTORCH CUDA FP16)")
print("=" * 70)

turbo_results = {
    "model_name": "openai/whisper-large-v3-turbo",
    "parameters": "809M (4 decoder layers vs 32)",
    "songs": {}
}

# 1. Measure Loading Time & Peak VRAM
mon_load = VRAMMonitor(interval=0.02)
mon_load.start()
t0 = time.time()
torch.cuda.empty_cache()
torch.cuda.reset_peak_memory_stats()

model_turbo = whisper.load_model("turbo", device="cuda")
t_load_turbo = time.time() - t0
peak_vram_load = mon_load.stop()
alloc_vram_load = torch.cuda.max_memory_allocated() / (1024 * 1024)

turbo_results["load_time_sec"] = round(t_load_turbo, 2)
turbo_results["peak_vram_load_mb"] = round(peak_vram_load, 1)
turbo_results["allocated_vram_load_mb"] = round(alloc_vram_load, 1)

print(f"Model loaded in {t_load_turbo:.2f} s")
print(f"VRAM Peak during load: {peak_vram_load:.1f} MB (Allocated: {alloc_vram_load:.1f} MB)")

# 2. Transcribe for each song
for sm in songs_meta:
    slug = sm["slug"]
    title = sm["title"]
    lang = sm["lang"]
    offset = sm["excerpt_start_sec"]
    
    print(f"\n--- Menguji {title} (Language: {lang.upper()}) ---")
    song_res = {
        "title": title,
        "language": lang,
        "excerpt_start_sec": offset
    }
    
    # A. 45s VOCAL STEM CUT (The primary track for review dashboard)
    cut_voc_path = vocal_wavs_45s[slug]
    mon_voc = VRAMMonitor(interval=0.02)
    mon_voc.start()
    t0 = time.time()
    
    res_voc_45s = model_turbo.transcribe(
        cut_voc_path,
        language=lang,
        temperature=0.0,
        word_timestamps=True
    )
    t_infer_voc = time.time() - t0
    peak_vram_voc = mon_voc.stop()
    
    # Parse segments (both relative 0-45s and absolute offset)
    voc_45s_segments = []
    for seg in res_voc_45s.get("segments", []):
        st_rel = round(seg["start"], 2)
        en_rel = round(seg["end"], 2)
        txt = seg["text"].strip()
        if txt:
            voc_45s_segments.append({
                "start_rel": st_rel,
                "end_rel": en_rel,
                "start_abs": round(st_rel + offset, 2),
                "end_abs": round(en_rel + offset, 2),
                "text": txt
            })
            
    rtf_voc = round(t_infer_voc / 45.0, 3)
    speed_x_voc = round(45.0 / t_infer_voc, 1)
    
    song_res["vocal_cut_45s"] = {
        "infer_time_sec": round(t_infer_voc, 2),
        "rtf": rtf_voc,
        "speed_factor": f"{speed_x_voc}x real-time",
        "peak_vram_mb": round(peak_vram_voc, 1),
        "segment_count": len(voc_45s_segments),
        "segments": voc_45s_segments,
        "full_text": res_voc_45s.get("text", "").strip()
    }
    print(f"Vocal 45s Cut: {t_infer_voc:.2f} s ({speed_x_voc}x real-time), Segments: {len(voc_45s_segments)}")
    for s in voc_45s_segments:
        print(f"  [{s['start_rel']}s - {s['end_rel']}s | Abs: {s['start_abs']}s] {s['text']}")
        
    # B. 45s FULL MIX CUT
    cut_full_path = full_wavs_45s[slug]
    t0 = time.time()
    res_full_45s = model_turbo.transcribe(
        cut_full_path,
        language=lang,
        temperature=0.0
    )
    t_infer_full = time.time() - t0
    full_45s_segments = []
    for seg in res_full_45s.get("segments", []):
        st_rel = round(seg["start"], 2)
        en_rel = round(seg["end"], 2)
        txt = seg["text"].strip()
        if txt:
            full_45s_segments.append({
                "start_rel": st_rel,
                "end_rel": en_rel,
                "start_abs": round(st_rel + offset, 2),
                "end_abs": round(en_rel + offset, 2),
                "text": txt
            })
    song_res["full_mix_cut_45s"] = {
        "infer_time_sec": round(t_infer_full, 2),
        "rtf": round(t_infer_full / 45.0, 3),
        "segment_count": len(full_45s_segments),
        "segments": full_45s_segments,
        "full_text": res_full_45s.get("text", "").strip()
    }
    print(f"Full Mix 45s Cut: {t_infer_full:.2f} s, Segments: {len(full_45s_segments)}")
    
    # C. FULL SONG VOCAL STEM
    full_voc_path = vocal_wavs_full[slug]
    y_full, sr_full = sf.read(full_voc_path)
    dur_full_sec = len(y_full) / sr_full
    t0 = time.time()
    res_voc_full = model_turbo.transcribe(
        full_voc_path,
        language=lang,
        temperature=0.0
    )
    t_infer_voc_full = time.time() - t0
    rtf_voc_full = round(t_infer_voc_full / dur_full_sec, 3)
    speed_voc_full = round(dur_full_sec / t_infer_voc_full, 1)
    
    song_res["vocal_full_song"] = {
        "duration_sec": round(dur_full_sec, 2),
        "infer_time_sec": round(t_infer_voc_full, 2),
        "rtf": rtf_voc_full,
        "speed_factor": f"{speed_voc_full}x real-time",
        "segment_count": len(res_voc_full.get("segments", [])),
        "full_text": res_voc_full.get("text", "").strip()
    }
    print(f"Full Vocal Song ({dur_full_sec:.1f}s): {t_infer_voc_full:.2f} s ({speed_voc_full}x real-time)")
    
    turbo_results["songs"][slug] = song_res

print("\nBenchmark Whisper Large-v3-Turbo selesai dengan sukses!")
"""

# CELL 4: DIRECT COMPARISON VS WHISPER BASE ON THE SAME 45s CUTS
c4 = r"""# SEL 4: KOMPARASI LANGSUNG VS WHISPER BASE PADA POTONGAN 45 DETIK
print("=" * 70)
print("KOMPARASI SIDE-BY-SIDE: WHISPER BASE VS LARGE-V3-TURBO")
print("=" * 70)

del model_turbo
torch.cuda.empty_cache()

# Load whisper base di GPU
mon_b = VRAMMonitor(interval=0.02)
mon_b.start()
t0 = time.time()
model_base = whisper.load_model("base", device="cuda")
t_load_base = time.time() - t0
peak_vram_base = mon_b.stop()

base_comparison = {
    "model_name": "openai/whisper-base",
    "load_time_sec": round(t_load_base, 2),
    "peak_vram_load_mb": round(peak_vram_base, 1),
    "songs": {}
}

for sm in songs_meta:
    slug = sm["slug"]
    lang = sm["lang"]
    offset = sm["excerpt_start_sec"]
    cut_voc_path = vocal_wavs_45s[slug]
    
    t0 = time.time()
    res_b = model_base.transcribe(cut_voc_path, language=lang, temperature=0.0)
    t_infer_b = time.time() - t0
    
    b_segments = []
    for seg in res_b.get("segments", []):
        txt = seg["text"].strip()
        if txt:
            b_segments.append({
                "start_rel": round(seg["start"], 2),
                "end_rel": round(seg["end"], 2),
                "text": txt
            })
            
    base_comparison["songs"][slug] = {
        "infer_time_sec": round(t_infer_b, 2),
        "rtf": round(t_infer_b / 45.0, 3),
        "segment_count": len(b_segments),
        "segments": b_segments,
        "full_text": res_b.get("text", "").strip()
    }
    print(f"Base {slug}: {t_infer_b:.2f} s | Text: {res_b.get('text', '').strip()[:80]}...")

del model_base
torch.cuda.empty_cache()
"""

# CELL 5: TEST FASTER-WHISPER LARGE-V3-TURBO ON CPU INT8
c5 = r"""# SEL 5: PENGUJIAN FASTER-WHISPER LARGE-V3-TURBO PADA CPU INT8
print("=" * 70)
print("PENGUJIAN FASTER-WHISPER LARGE-V3-TURBO (CPU INT8)")
print("=" * 70)

from faster_whisper import WhisperModel

faster_turbo_results = {
    "model_id": "deepdml/faster-whisper-large-v3-turbo-ct2",
    "compute_type": "int8",
    "device": "cpu",
    "songs": {}
}

try:
    print("Mencoba memuat model CT2 large-v3-turbo di CPU int8...")
    t0 = time.time()
    fw_turbo = WhisperModel("deepdml/faster-whisper-large-v3-turbo-ct2", device="cpu", compute_type="int8")
    t_load_fw = time.time() - t0
    faster_turbo_results["load_time_sec"] = round(t_load_fw, 2)
    print(f"faster-whisper large-v3-turbo loaded in {t_load_fw:.2f} s")
    
    for sm in songs_meta:
        slug = sm["slug"]
        lang = sm["lang"]
        cut_voc_path = vocal_wavs_45s[slug]
        
        t0 = time.time()
        segs, info = fw_turbo.transcribe(cut_voc_path, language=lang, vad_filter=True)
        fw_segs = [{"start": round(s.start, 2), "end": round(s.end, 2), "text": s.text.strip()} for s in segs]
        t_infer_fw = time.time() - t0
        
        faster_turbo_results["songs"][slug] = {
            "infer_time_sec": round(t_infer_fw, 2),
            "rtf": round(t_infer_fw / 45.0, 3),
            "segment_count": len(fw_segs),
            "segments": fw_segs,
            "full_text": " ".join([s["text"] for s in fw_segs])
        }
        print(f"faster-whisper CPU int8 {slug}: {t_infer_fw:.2f} s | Segments: {len(fw_segs)}")
except Exception as e:
    print(f"faster-whisper large-v3-turbo CPU test warning: {e}")
    faster_turbo_results["error"] = str(e)
"""

# CELL 6: KONSOLIDASI & SIMPAN ARTEFAK HASIL UJI
c6 = r"""# SEL 6: KONSOLIDASI & SIMPAN ARTEFAK HASIL UJI
print("=" * 70)
print("MENYIMPAN ARTEFAK KONSOLIDASI HASIL BENCHMARK")
print("=" * 70)

final_payload = {
    "whisper_large_v3_turbo_gpu": turbo_results,
    "whisper_base_gpu_comparison": base_comparison,
    "faster_whisper_turbo_cpu": faster_turbo_results,
    "songs_meta": songs_meta
}

out_file = os.path.join(EXP_OUT, "whisper_turbo_benchmark_results.json")
with open(out_file, "w", encoding="utf-8") as f:
    json.dump(final_payload, f, indent=2, ensure_ascii=False)

print(f"Hasil lengkap tersimpan di: {out_file}")
print("Ukuran file:", os.path.getsize(out_file), "bytes")
print("Eksperimen Whisper Large-v3-Turbo Selesai Penuh!")
"""

nb.cells = [
    nbf.v4.new_code_cell(c1),
    nbf.v4.new_code_cell(c2),
    nbf.v4.new_code_cell(c3),
    nbf.v4.new_code_cell(c4),
    nbf.v4.new_code_cell(c5),
    nbf.v4.new_code_cell(c6)
]

nb.metadata = {
    "kernelspec": {
        "display_name": "Python 3",
        "language": "python",
        "name": "python3"
    },
    "language_info": {
        "name": "python"
    }
}

out_nb_path = "worker/experiments/tahap1_experiments.ipynb"
with open(out_nb_path, "w", encoding="utf-8") as f:
    nbf.write(nb, f)

# Salin juga ke worker/tahap1_experiments.ipynb untuk backup
with open("worker/tahap1_experiments.ipynb", "w", encoding="utf-8") as f:
    nbf.write(nb, f)

print(f"Generated notebook at {out_nb_path} successfully!")
