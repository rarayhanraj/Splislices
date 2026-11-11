"""
Skrip Pembuat Notebook Eksperimen Sensitivitas Akord BTC (Splislices Tahap 1)
Membangun worker/experiments/tahap1_experiments.ipynb untuk Kaggle GPU Tesla T4.
Fokus:
- Menguji tuas sensitivitas model BTC (Opsi 1): Probabilistic Voting (prob), Overlap Ratio (0.50 vs native 0.0), Guitar Stem Boosting (+25%), dan Full Mix.
- Mengeliminasi total Opsi 2 (Spotify Basic Pitch), whisper-base, faster-whisper, dan lv-chordia.
- Menjaga notasi enharmonik flat (b) untuk Green Day (Db) dan Simple Plan (Eb).
"""

import os
import nbformat as nbf

nb = nbf.v4.new_notebook()

# CELL 1: SETUP & DEPENDENCIES
c1 = r'''# SEL 1: DEPENDENSI & LINGKUNGAN GPU TESLA T4
import os
import sys
import subprocess
import time
import json
import re

print("=" * 70)
print("SPLISLICES TAHAP 1 — BENCHMARK SENSITIVITAS AKORD BTC (OPSI 1 REFINED)")
print("=" * 70)

# Cek GPU
try:
    smi = subprocess.check_output(['nvidia-smi', '--query-gpu=name,memory.total', '--format=csv,noheader'], text=True)
    print(f"GPU terdeteksi: {smi.strip()}")
except Exception as e:
    print(f"nvidia-smi check: {e}")

# Pasang pustaka audio & Demucs
print("\n1. Memasang pustaka audio & Demucs...")
subprocess.run([sys.executable, '-m', 'pip', 'install', '-q', 'demucs', 'soundfile', 'librosa', 'scipy'], check=True)

print("2. Memasang mir_eval (ChordMini helper)...")
subprocess.run([sys.executable, '-m', 'pip', 'install', '-q', '--no-deps', 'mir_eval'], check=True)

import torch
import soundfile as sf
import librosa
import numpy as np

print(f"PyTorch Version: {torch.__version__}, CUDA: {torch.cuda.is_available()}")
print("Lingkungan dependensi siap!")
'''

# CELL 2: AUDIO PREPARATION & HARMONIC STEM ISOLATION
c2 = r'''# SEL 2: PREPARASI AUDIO, PISAHKAN STEM DEMUCS, & BUAT HARMONIC STEM
WORKDIR = "/kaggle/working/workspace"
EXP_OUT = "/kaggle/working/experiments_output"
os.makedirs(WORKDIR, exist_ok=True)
os.makedirs(EXP_OUT, exist_ok=True)

# Cari file lagu uji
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
        "excerpt_start_sec": 45.0,
        "duration": 45.0,
        "ref_key": "C",
        "use_flat": False
    },
    {
        "slug": "perfect",
        "title": "Simple Plan — Perfect",
        "excerpt_start_sec": 50.0,
        "duration": 45.0,
        "ref_key": "Eb",
        "use_flat": True
    },
    {
        "slug": "one_of_my_lies",
        "title": "Green Day — One Of My Lies",
        "excerpt_start_sec": 60.0,
        "duration": 45.0,
        "ref_key": "Db",
        "use_flat": True
    }
]

demucs_out = os.path.join(WORKDIR, "demucs_stems")
os.makedirs(demucs_out, exist_ok=True)

full_mix_45s = {}
harmonic_std_45s = {}
harmonic_boosted_45s = {}
harmonic_full_wavs = {}

for sm in songs_meta:
    slug = sm["slug"]
    src_path = test_songs[slug]
    in_wav = os.path.join(WORKDIR, f"{slug}_full.wav")
    
    # 1. Decode full mix ke WAV 44.1kHz
    cmd_dec = ['ffmpeg', '-y', '-i', src_path, '-vn', '-ar', '44100', '-ac', '2', '-c:a', 'pcm_s16le', in_wav]
    subprocess.run(cmd_dec, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, check=True)
    
    # 2. Potong full mix 45s
    cut_mix = os.path.join(WORKDIR, f"{slug}_mix_45s.wav")
    cmd_cm = ['ffmpeg', '-y', '-ss', str(sm['excerpt_start_sec']), '-t', str(sm['duration']), '-i', in_wav, '-vn', '-ar', '44100', '-ac', '2', cut_mix]
    subprocess.run(cmd_cm, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, check=True)
    full_mix_45s[slug] = cut_mix
    
    # 3. Pisahkan stem via Demucs
    print(f"\nMemisahkan stem Demucs untuk {slug}...")
    t0 = time.time()
    cmd_demucs = [sys.executable, '-m', 'demucs.separate', '-n', 'htdemucs', '-d', 'cuda' if torch.cuda.is_available() else 'cpu', '-o', demucs_out, in_wav]
    subprocess.run(cmd_demucs, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, check=True)
    print(f"Demucs {slug} selesai dalam {time.time() - t0:.2f} s")
    
    base_name = os.path.splitext(os.path.basename(in_wav))[0]
    stems_dir = os.path.join(demucs_out, "htdemucs", base_name)
    bass_path = os.path.join(stems_dir, "bass.wav")
    other_path = os.path.join(stems_dir, "other.wav")  # Di Demucs 4s, gitar berada di 'other'
    
    s_bass, sr = sf.read(bass_path)
    s_other, _ = sf.read(other_path)
    
    # A. Harmonic Stem Standar: Bass + Guitar (1:1)
    s_harm_std = s_bass + s_other
    mx = np.max(np.abs(s_harm_std))
    if mx > 0.99:
        s_harm_std = s_harm_std / mx * 0.95
        
    harm_full = os.path.join(WORKDIR, f"{slug}_harm_std_full.wav")
    sf.write(harm_full, s_harm_std, sr)
    harmonic_full_wavs[slug] = harm_full
    
    # Potong 45s harmonic standar
    start_samp = int(sm['excerpt_start_sec'] * sr)
    end_samp = min(len(s_harm_std), int((sm['excerpt_start_sec'] + sm['duration']) * sr))
    harm_std_cut = os.path.join(WORKDIR, f"{slug}_harm_std_45s.wav")
    sf.write(harm_std_cut, s_harm_std[start_samp:end_samp], sr)
    harmonic_std_45s[slug] = harm_std_cut
    
    # B. Harmonic Stem Guitar Boosted: Bass + 1.25 * Guitar
    s_harm_boost = s_bass + (1.25 * s_other)
    mx_b = np.max(np.abs(s_harm_boost))
    if mx_b > 0.99:
        s_harm_boost = s_harm_boost / mx_b * 0.95
    harm_boost_cut = os.path.join(WORKDIR, f"{slug}_harm_boost_45s.wav")
    sf.write(harm_boost_cut, s_harm_boost[start_samp:end_samp], sr)
    harmonic_boosted_45s[slug] = harm_boost_cut
    
    print(f"Audio siap untuk {slug}: mix={cut_mix}, harm_std={harm_std_cut}, harm_boost={harm_boost_cut}")

print("\nSeluruh audio input siap diproses!")
'''

# CELL 3: RUN BTC SENSITIVITY EXPERIMENTS
c3 = r'''# SEL 3: RUN BTC SENSITIVITY EXPERIMENTS (PROBABILISTIC, NATIVE, BOOSTED, FULL MIX)
print("=" * 70)
print("MENJALANKAN EKSPERIMEN SENSITIVITAS AKORD BTC (OPSI 1 REFINED)")
print("=" * 70)

cm_dir = os.path.join(WORKDIR, "ChordMini")
if not os.path.exists(cm_dir):
    print("Mengkloning ChordMini repo...")
    subprocess.run(['git', 'clone', '--depth', '1', 'https://github.com/ptnghia-j/ChordMini.git', cm_dir], check=True)

test_script = os.path.join(cm_dir, "src", "evaluation", "test.py")
cm_yaml = os.path.join(cm_dir, "config", "ChordMini.yaml")
btc_teacher_ckpt = os.path.join(cm_dir, "checkpoints", "btc_model_large_voca.pt")
assert os.path.exists(btc_teacher_ckpt), f"Checkpoint tidak ditemukan: {btc_teacher_ckpt}"

def to_flat_notation(chord_str):
    if not chord_str or chord_str == "N":
        return chord_str
    flat_map = {'C#': 'Db', 'D#': 'Eb', 'F#': 'Gb', 'G#': 'Ab', 'A#': 'Bb'}
    return re.sub(r'[A-G]#', lambda m: flat_map.get(m.group(0), m.group(0)), chord_str)

def run_btc(audio_path, out_dir, is_flat=False, vote_aggregation='prob', overlap_ratio=0.50, use_overlap=True, kernel_size=1):
    os.makedirs(out_dir, exist_ok=True)
    cmd = [
        sys.executable, test_script,
        '--model_type', 'BTC',
        '--checkpoint', btc_teacher_ckpt,
        '--config', cm_yaml,
        '--audio_dir', audio_path,
        '--save_dir', out_dir,
        '--vote_aggregation', vote_aggregation,
        '--kernel_size', str(kernel_size),
        '--min_segment_duration', '0.0'
    ]
    if use_overlap and overlap_ratio > 0.0:
        cmd.extend(['--use_overlap', '--overlap_ratio', str(overlap_ratio)])
    else:
        cmd.extend(['--overlap_ratio', '0.0'])
        
    t0 = time.time()
    r = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True, cwd=cm_dir)
    dur = time.time() - t0
    
    base_name = os.path.splitext(os.path.basename(audio_path))[0]
    lab_file = os.path.join(out_dir, f"{base_name}.lab")
    segments = []
    if os.path.exists(lab_file):
        with open(lab_file, 'r', encoding='utf-8') as f:
            for line in f:
                parts = line.strip().split()
                if len(parts) >= 3:
                    try:
                        st = float(parts[0])
                        en = float(parts[1])
                        ch = parts[2]
                        if is_flat:
                            ch = to_flat_notation(ch)
                        segments.append({"start_time": round(st, 2), "end_time": round(en, 2), "chord": ch})
                    except Exception:
                        pass
    return {
        "infer_time_sec": round(dur, 2),
        "returncode": r.returncode,
        "segment_count": len(segments),
        "segments": segments
    }

experiment_results = {}

for sm in songs_meta:
    slug = sm["slug"]
    title = sm["title"]
    offset = sm["excerpt_start_sec"]
    is_flat = sm.get("use_flat", False)
    
    print(f"\n=======================================================")
    print(f"BENCHMARK SENSITIVITAS UNTUK: {title}")
    print(f"=======================================================")
    
    harm_std = harmonic_std_45s[slug]
    harm_boost = harmonic_boosted_45s[slug]
    mix_45 = full_mix_45s[slug]
    
    # Skenario 1: Probabilistic Voting + Overlap 0.50 (Solusi Utama Dilusi Logit)
    out1 = os.path.join(EXP_OUT, f"btc_prob50_{slug}")
    res1 = run_btc(harm_std, out1, is_flat=is_flat, vote_aggregation='prob', overlap_ratio=0.50, use_overlap=True, kernel_size=1)
    
    # Skenario 2: Native Chunking (Tanpa Overlap, Stride = 108 frames / 10s, Max Transient Sensitivity)
    out2 = os.path.join(EXP_OUT, f"btc_native_{slug}")
    res2 = run_btc(harm_std, out2, is_flat=is_flat, vote_aggregation='hard', overlap_ratio=0.0, use_overlap=False, kernel_size=1)
    
    # Skenario 3: Probabilistic Voting + Guitar Stem Boosted (+25%)
    out3 = os.path.join(EXP_OUT, f"btc_boosted_{slug}")
    res3 = run_btc(harm_boost, out3, is_flat=is_flat, vote_aggregation='prob', overlap_ratio=0.50, use_overlap=True, kernel_size=1)
    
    # Skenario 4: Full Mix + Probabilistic Voting (0.50)
    out4 = os.path.join(EXP_OUT, f"btc_fullmix_{slug}")
    res4 = run_btc(mix_45, out4, is_flat=is_flat, vote_aggregation='prob', overlap_ratio=0.50, use_overlap=True, kernel_size=1)
    
    def add_dual(res):
        segs = []
        for s in res["segments"]:
            st = s["start_time"]
            en = s["end_time"]
            segs.append({
                "start_rel": st,
                "end_rel": en,
                "start_abs": round(st + offset, 2),
                "end_abs": round(en + offset, 2),
                "chord": s["chord"]
            })
        res["segments_dual"] = segs
        return res

    res1 = add_dual(res1)
    res2 = add_dual(res2)
    res3 = add_dual(res3)
    res4 = add_dual(res4)
    
    experiment_results[slug] = {
        "scenario_1_prob_50": res1,
        "scenario_2_native": res2,
        "scenario_3_guitar_boosted": res3,
        "scenario_4_full_mix": res4
    }
    
    print(f"\nHASIL EVALUASI {slug}:")
    print(f"  Skenario 1 (Prob 50% Overlap): {res1['segment_count']} segmen, {res1['infer_time_sec']}s")
    print(f"  Skenario 2 (Native Chunking):  {res2['segment_count']} segmen, {res2['infer_time_sec']}s")
    print(f"  Skenario 3 (Guitar Boosted):   {res3['segment_count']} segmen, {res3['infer_time_sec']}s")
    print(f"  Skenario 4 (Full Mix Prob):    {res4['segment_count']} segmen, {res4['infer_time_sec']}s")
    
    # Periksa kemunculan Bb:min di Green Day sekitar detik 24-26
    if slug == "one_of_my_lies":
        for sc_name, r_obj in [("Skenario 1 (Prob 50)", res1), ("Skenario 2 (Native)", res2), ("Skenario 3 (Guitar Boost)", res3), ("Skenario 4 (Full Mix)", res4)]:
            found = [s for s in r_obj["segments_dual"] if 24.0 <= s["start_rel"] <= 26.5]
            print(f"    [{sc_name}] Segmen detik 24-26.5s: {[(s['start_rel'], s['chord']) for s in found]}")

print("\nSeluruh pengujian sensitivitas akord BTC selesai!")
'''

# CELL 4: FINALIZE, EXPORT JSON & SUMMARY
c4 = r'''# SEL 4: SIMPAN HASIL & RINGKASAN DATASET
final_payload = {
    "timestamp": time.time(),
    "model": "BTC Large Vocabulary (btc_model_large_voca.pt)",
    "songs_meta": songs_meta,
    "experiments": experiment_results
}

out_json = os.path.join(EXP_OUT, "btc_sensitivity_results.json")
with open(out_json, "w", encoding="utf-8") as f:
    json.dump(final_payload, f, indent=2)

print(f"\nFile hasil sensitivitas berhasil disimpan ke: {out_json}")
print(f"Ukuran file: {os.path.getsize(out_json)} bytes")
print("EKSPERIMEN SENSITIVITAS BTC SUKSES LENGKAP 100%!")
'''

nb.cells = [
    nbf.v4.new_code_cell(c1),
    nbf.v4.new_code_cell(c2),
    nbf.v4.new_code_cell(c3),
    nbf.v4.new_code_cell(c4)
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

out_ipynb = "worker/experiments/tahap1_experiments.ipynb"
with open(out_ipynb, "w", encoding="utf-8") as f:
    nbf.write(nb, f)

print(f"Notebook {out_ipynb} berhasil dibuat dengan 4 sel bersih!")
