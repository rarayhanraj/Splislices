"""
Skrip Pembuat Notebook Eksperimen Ekstraksi Akord (Tahap 1 — Opsi 1 Ultra-Precise & Opsi 2 Spotify Basic Pitch)
Membangun worker/experiments/tahap1_experiments.ipynb untuk Kaggle GPU Tesla T4.
Fitur:
- Opsi 1: BTC Large Vocabulary Ultra-Precise (Zero Smoothing Lag, Overlap 85%, min_duration=0.0s, kernel=1).
- Opsi 2: Spotify Basic Pitch (AMT audio-to-note polifonik via mock resampy/numba di Python 3.13) + Chord Template Matching.
- Enharmonic Flat Notation (b) otomatis untuk lagu Green Day (Db) dan Simple Plan (Eb).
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
import unittest.mock

print("=" * 70)
print("SPLISLICES TAHAP 1 — BENCHMARK CHORD RECOGNITION (OPSI 1 & OPSI 2)")
print("=" * 70)

# Cek GPU
try:
    smi = subprocess.check_output(['nvidia-smi', '--query-gpu=name,memory.total', '--format=csv,noheader'], text=True)
    print(f"GPU terdeteksi: {smi.strip()}")
except Exception as e:
    print(f"nvidia-smi check: {e}")

# Pasang dependensi secara terpisah dan bertahap
print("\n1. Memasang pustaka audio & Demucs...")
subprocess.run([sys.executable, '-m', 'pip', 'install', '-q', 'demucs', 'soundfile', 'librosa', 'scipy'], check=True)

print("2. Memasang mir_eval (ChordMini helper)...")
subprocess.run([sys.executable, '-m', 'pip', 'install', '-q', '--no-deps', 'mir_eval'], check=True)

print("3. Memasang Spotify Basic Pitch & ONNX...")
subprocess.run([sys.executable, '-m', 'pip', 'install', '-q', 'onnxruntime', 'pretty_midi'], check=True)
subprocess.run([sys.executable, '-m', 'pip', 'install', '-q', '--no-deps', 'basic-pitch'], check=True)

print("Pustaka berhasil dipasang!")

# MOCK resampy dan numba di sys.modules agar basic_pitch dapat diimpor di Python 3.13!
# resampy hanya dipakai oleh sonify_pitch_contour (visualisasi), bukan fungsi inferensi predict()
sys.modules['resampy'] = unittest.mock.MagicMock()
sys.modules['numba'] = unittest.mock.MagicMock()

import torch
import soundfile as sf
import librosa
import mir_eval
import numpy as np

print(f"PyTorch Version: {torch.__version__}, CUDA: {torch.cuda.is_available()}")
print(f"mir_eval Version: {mir_eval.__version__}")

# Cek basic-pitch
try:
    from basic_pitch.inference import predict
    print("Spotify Basic Pitch BERHASIL DIIMPOR DENGAN MOCK RESAMPY!")
    basic_pitch_available = True
except Exception as e:
    print(f"Basic Pitch import warning: {e}")
    basic_pitch_available = False
'''

# CELL 2: AUDIO PREPARATION & STEM EXTRACTION (GUITAR + BASS)
c2 = r'''# SEL 2: PREPARASI AUDIO & EKSTRAKSI STEM HARMONIK (GITAR + BASS)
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

harmonic_stems = {}
harmonic_cuts_45s = {}
full_mix_wavs = {}
full_mix_cuts_45s = {}

for sm in songs_meta:
    slug = sm["slug"]
    src_path = test_songs[slug]
    in_wav = os.path.join(WORKDIR, f"{slug}_full.wav")
    
    # 1. Decode full mix ke WAV 44.1kHz
    cmd_dec = ['ffmpeg', '-y', '-i', src_path, '-vn', '-ar', '44100', '-ac', '2', '-c:a', 'pcm_s16le', in_wav]
    subprocess.run(cmd_dec, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, check=True)
    full_mix_wavs[slug] = in_wav
    
    # 2. Potong full mix 45s
    cut_mix = os.path.join(WORKDIR, f"{slug}_mix_45s.wav")
    cmd_cm = ['ffmpeg', '-y', '-ss', str(sm['excerpt_start_sec']), '-t', str(sm['duration']), '-i', in_wav, '-vn', '-ar', '44100', '-ac', '2', cut_mix]
    subprocess.run(cmd_cm, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, check=True)
    full_mix_cuts_45s[slug] = cut_mix
    
    # 3. Pisahkan stem via Demucs
    print(f"\nMemisahkan stem Demucs untuk {slug}...")
    t0 = time.time()
    cmd_demucs = [sys.executable, '-m', 'demucs.separate', '-n', 'htdemucs', '-d', 'cuda' if torch.cuda.is_available() else 'cpu', '-o', demucs_out, in_wav]
    r_dem = subprocess.run(cmd_demucs, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
    if r_dem.returncode != 0:
        print(f"Demucs stderr on {slug}:\n{r_dem.stderr}")
        raise RuntimeError(f"Demucs failed on {slug}: {r_dem.stderr}")
    print(f"Demucs {slug} selesai dalam {time.time() - t0:.2f} s")
    
    base_name = os.path.splitext(os.path.basename(in_wav))[0]
    stems_dir = os.path.join(demucs_out, "htdemucs", base_name)
    
    bass_path = os.path.join(stems_dir, "bass.wav")
    other_path = os.path.join(stems_dir, "other.wav")  # Di Demucs 4s, gitar berada di 'other'
    
    # Gabungkan stem harmonik (bass + other/gitar)
    s_bass, sr = sf.read(bass_path)
    s_other, _ = sf.read(other_path)
    s_harmonic = s_bass + s_other
    # Normalisasi agar tidak clipping
    mx = np.max(np.abs(s_harmonic))
    if mx > 0.99:
        s_harmonic = s_harmonic / mx * 0.95
        
    harm_full = os.path.join(WORKDIR, f"{slug}_harmonic_full.wav")
    sf.write(harm_full, s_harmonic, sr)
    harmonic_stems[slug] = harm_full
    
    # Potong 45s stem harmonik
    harm_45s = os.path.join(WORKDIR, f"{slug}_harmonic_45s.wav")
    start_sample = int(sm['excerpt_start_sec'] * sr)
    end_sample = min(len(s_harmonic), int((sm['excerpt_start_sec'] + sm['duration']) * sr))
    sf.write(harm_45s, s_harmonic[start_sample:end_sample], sr)
    harmonic_cuts_45s[slug] = harm_45s
    
    print(f"Harmonic stem siap untuk {slug}: {harm_full} & 45s cut: {harm_45s}")

print("\nSeluruh audio stem harmonik & potongan 45 detik siap!")
'''

# CELL 3: OPTION 1 — BTC LARGE VOCABULARY ULTRA-PRECISE (ZERO LAG)
c3 = r'''# SEL 3: OPSI 1 — BTC LARGE VOCABULARY ULTRA-PRECISE (ZERO SMOOTHING LAG)
print("=" * 70)
print("OPSI 1: EKSTRAKSI AKORD BTC LARGE VOCABULARY ULTRA-PRECISE (GTR + BASS)")
print("=" * 70)

import re

def to_flat_notation(chord_str):
    if not chord_str or chord_str == "N":
        return chord_str
    flat_map = {'C#': 'Db', 'D#': 'Eb', 'F#': 'Gb', 'G#': 'Ab', 'A#': 'Bb'}
    return re.sub(r'[A-G]#', lambda m: flat_map.get(m.group(0), m.group(0)), chord_str)

# 1. Kloning ChordMini
cm_dir = os.path.join(WORKDIR, "ChordMini")
if not os.path.exists(cm_dir):
    print("Mengkloning ChordMini repo...")
    subprocess.run(['git', 'clone', '--depth', '1', 'https://github.com/ptnghia-j/ChordMini.git', cm_dir], check=True)

test_script = os.path.join(cm_dir, "src", "evaluation", "test.py")
cm_yaml = os.path.join(cm_dir, "config", "ChordMini.yaml")
btc_teacher_ckpt = os.path.join(cm_dir, "checkpoints", "btc_model_large_voca.pt")
assert os.path.exists(btc_teacher_ckpt), f"Checkpoint tidak ditemukan: {btc_teacher_ckpt}"

def run_btc_inference(audio_path, out_dir, is_flat=False, overlap_ratio=0.85):
    os.makedirs(out_dir, exist_ok=True)
    # ULTRA-PRECISE SETTING:
    # - overlap_ratio = 0.85 (jendela sliding rapat tiap ~1.5s, ensemble 6-7 context windows)
    # - smooth_logits = True, use_gaussian = True (ensemble probabilitas halus)
    # - kernel_size = 1, TANPA smooth_predictions (ZERO majority-filter lag!)
    # - min_segment_duration = 0.0 (tidak ada perpindahan akord cepat yang dibuang!)
    cmd = [
        sys.executable, test_script,
        '--model_type', 'BTC',
        '--checkpoint', btc_teacher_ckpt,
        '--config', cm_yaml,
        '--audio_dir', audio_path,
        '--save_dir', out_dir,
        '--smooth_logits',
        '--use_overlap',
        '--overlap_ratio', str(overlap_ratio),
        '--use_gaussian',
        '--vote_aggregation', 'logit',
        '--kernel_size', '1',
        '--min_segment_duration', '0.0'
    ]
    t0 = time.time()
    r = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True, cwd=cm_dir)
    dur = time.time() - t0
    
    if r.returncode != 0:
        print(f"BTC error ({r.returncode}) on {audio_path}:")
        print("STDOUT:", r.stdout[-300:] if r.stdout else "")
        print("STDERR:", r.stderr[-300:] if r.stderr else "")
        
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

btc_results = {}

for sm in songs_meta:
    slug = sm["slug"]
    title = sm["title"]
    offset = sm["excerpt_start_sec"]
    is_flat = sm.get("use_flat", False)
    
    print(f"\n--- Menjalankan BTC Ultra-Precise untuk {title} (Flat notation: {is_flat}) ---")
    harm_full = harmonic_stems[slug]
    harm_45s = harmonic_cuts_45s[slug]
    mix_45s = full_mix_cuts_45s[slug]
    
    # A. BTC pada Harmonic Stem Potongan 45s (Target Review Dashboard)
    out_dir_45s = os.path.join(EXP_OUT, f"btc_harm_45s_{slug}")
    res_45s = run_btc_inference(harm_45s, out_dir_45s, is_flat=is_flat, overlap_ratio=0.85)
    
    dual_segments_45s = []
    for s in res_45s["segments"]:
        st_rel = s["start_time"]
        en_rel = s["end_time"]
        dual_segments_45s.append({
            "start_rel": st_rel,
            "end_rel": en_rel,
            "start_abs": round(st_rel + offset, 2),
            "end_abs": round(en_rel + offset, 2),
            "chord": s["chord"]
        })
    res_45s["segments_dual"] = dual_segments_45s
    
    # B. BTC pada Full Mix 45s
    out_dir_mix_45s = os.path.join(EXP_OUT, f"btc_mix_45s_{slug}")
    res_mix_45s = run_btc_inference(mix_45s, out_dir_mix_45s, is_flat=is_flat, overlap_ratio=0.85)
    
    # C. BTC pada Harmonic Stem Lagu Penuh
    out_dir_full = os.path.join(EXP_OUT, f"btc_harm_full_{slug}")
    res_full = run_btc_inference(harm_full, out_dir_full, is_flat=is_flat, overlap_ratio=0.75)
    
    btc_results[slug] = {
        "harmonic_45s": res_45s,
        "full_mix_45s": res_mix_45s,
        "harmonic_full_song": res_full
    }
    
    print(f"BTC {slug} Harmonic 45s Ultra-Precise: {res_45s['infer_time_sec']}s, Segments: {len(dual_segments_45s)}")
    print("Contoh 8 segmen pertama:")
    for s in dual_segments_45s[:8]:
        print(f"  [+{s['start_rel']}s - {s['end_rel']}s | Abs {s['start_abs']}s]: {s['chord']}")

print("\nOpsi 1 (BTC Ultra-Precise pada Harmonic Stem) selesai!")
'''

# CELL 4: OPTION 2 — SPOTIFY BASIC PITCH + POLYPHONIC CHORD PARSER
c4 = r'''# SEL 4: OPSI 2 — SPOTIFY BASIC PITCH (AMT) + TEMPLATE MATCHING CHORD PARSER
print("=" * 70)
print("OPSI 2: SPOTIFY BASIC PITCH (AUDIO-TO-NOTE) + CHORD TEMPLATE MATCHING")
print("=" * 70)

basic_pitch_results = {}

# Fungsi pembuat template akord (Mayor, Minor, Power Chord / 5, Sus4)
def build_chord_templates(is_flat=False):
    NOTE_NAMES_SHARP = ['C', 'C#', 'D', 'D#', 'E', 'F', 'F#', 'G', 'G#', 'A', 'A#', 'B']
    NOTE_NAMES_FLAT  = ['C', 'Db', 'D', 'Eb', 'E', 'F', 'Gb', 'G', 'Ab', 'A', 'Bb', 'B']
    names = NOTE_NAMES_FLAT if is_flat else NOTE_NAMES_SHARP
    
    templates = {}
    for root_idx, root_name in enumerate(names):
        # 1. Triad Mayor: Root, M3 (+4), P5 (+7)
        maj_v = np.zeros(12)
        maj_v[root_idx] = 1.0
        maj_v[(root_idx + 4) % 12] = 1.0
        maj_v[(root_idx + 7) % 12] = 1.0
        templates[root_name] = maj_v / np.linalg.norm(maj_v)
        
        # 2. Triad Minor: Root, m3 (+3), P5 (+7)
        min_v = np.zeros(12)
        min_v[root_idx] = 1.0
        min_v[(root_idx + 3) % 12] = 1.0
        min_v[(root_idx + 7) % 12] = 1.0
        templates[f"{root_name}:min"] = min_v / np.linalg.norm(min_v)
        
        # 3. Power Chord (Punk Rock 5th): Root, P5 (+7)
        p5_v = np.zeros(12)
        p5_v[root_idx] = 1.2
        p5_v[(root_idx + 7) % 12] = 1.0
        templates[f"{root_name}:5"] = p5_v / np.linalg.norm(p5_v)
        
        # 4. Sus4: Root, P4 (+5), P5 (+7)
        sus_v = np.zeros(12)
        sus_v[root_idx] = 1.0
        sus_v[(root_idx + 5) % 12] = 1.0
        sus_v[(root_idx + 7) % 12] = 1.0
        templates[f"{root_name}:sus4"] = sus_v / np.linalg.norm(sus_v)
        
    return templates

def parse_notes_to_chords(note_events, duration_sec=45.0, hop_sec=0.10, is_flat=False):
    # Resolusi frame rapat 100 ms (10 fps) agar akurat menangkap perpindahan cepat
    n_frames = int(np.ceil(duration_sec / hop_sec))
    templates = build_chord_templates(is_flat)
    frame_chords = []
    
    for i in range(n_frames):
        t_start = i * hop_sec
        t_end = min(duration_sec, (i + 1) * hop_sec)
        
        chroma = np.zeros(12)
        total_energy = 0.0
        
        for ne in note_events:
            n_st, n_en, n_pitch = ne[0], ne[1], int(ne[2])
            n_amp = ne[3] if len(ne) > 3 else 1.0
            
            overlap = max(0.0, min(t_end, n_en) - max(t_start, n_st))
            if overlap > 0:
                p_class = n_pitch % 12
                energy = overlap * n_amp
                chroma[p_class] += energy
                total_energy += energy
                
        if total_energy < 0.03:
            frame_chords.append("N")
        else:
            chroma_norm = chroma / np.linalg.norm(chroma)
            best_ch = "N"
            best_sc = -1.0
            for ch_name, tmpl_vec in templates.items():
                sc = float(np.dot(chroma_norm, tmpl_vec))
                if sc > best_sc:
                    best_sc = sc
                    best_ch = ch_name
            frame_chords.append(best_ch if best_sc >= 0.45 else "N")
            
    segments = []
    if not frame_chords:
        return segments
        
    cur_ch = frame_chords[0]
    cur_st = 0.0
    
    for i in range(1, len(frame_chords)):
        ch = frame_chords[i]
        if ch != cur_ch:
            segments.append({
                "start_time": round(cur_st, 2),
                "end_time": round(i * hop_sec, 2),
                "chord": cur_ch
            })
            cur_ch = ch
            cur_st = i * hop_sec
            
    segments.append({
        "start_time": round(cur_st, 2),
        "end_time": round(n_frames * hop_sec, 2),
        "chord": cur_ch
    })
    
    return segments

if basic_pitch_available:
    for sm in songs_meta:
        slug = sm["slug"]
        title = sm["title"]
        offset = sm["excerpt_start_sec"]
        harm_45s = harmonic_cuts_45s[slug]
        is_flat = sm.get("use_flat", False)
        
        print(f"\n--- Menjalankan Spotify Basic Pitch pada {title} (45s Cut, Flat: {is_flat}) ---")
        t0 = time.time()
        try:
            model_output, midi_data, note_events = predict(harm_45s)
            dur_bp = time.time() - t0
            print(f"Basic Pitch inferensi: {dur_bp:.2f} s, Not terdeteksi: {len(note_events)}")
            
            chord_segs = parse_notes_to_chords(note_events, duration_sec=45.0, hop_sec=0.10, is_flat=is_flat)
            
            dual_bp_segs = []
            for s in chord_segs:
                st_rel = s["start_time"]
                en_rel = s["end_time"]
                dual_bp_segs.append({
                    "start_rel": st_rel,
                    "end_rel": en_rel,
                    "start_abs": round(st_rel + offset, 2),
                    "end_abs": round(en_rel + offset, 2),
                    "chord": s["chord"]
                })
                
            basic_pitch_results[slug] = {
                "status": "success",
                "infer_time_sec": round(dur_bp, 2),
                "note_events_count": len(note_events),
                "segment_count": len(dual_bp_segs),
                "segments_dual": dual_bp_segs
            }
            print(f"Basic Pitch {slug} Segments: {len(dual_bp_segs)}")
            print("Contoh 8 segmen pertama:")
            for s in dual_bp_segs[:8]:
                print(f"  [+{s['start_rel']}s - {s['end_rel']}s | Abs {s['start_abs']}s]: {s['chord']}")
        except Exception as e:
            print(f"Basic Pitch error on {slug}: {e}")
            basic_pitch_results[slug] = {
                "status": "error",
                "error": str(e)
            }
else:
    print("Basic Pitch tidak tersedia di lingkungan saat ini.")
    basic_pitch_results["error"] = "Basic pitch import failed"
'''

# CELL 5: KONSOLIDASI & SIMPAN HASIL EXPERIMEN AKORD
c5 = r'''# SEL 5: KONSOLIDASI & SIMPAN HASIL EXPERIMEN AKORD
print("=" * 70)
print("MENYIMPAN ARTEFAK KONSOLIDASI HASIL EXPERIMEN AKORD")
print("=" * 70)

final_chord_payload = {
    "option_1_btc_stems": btc_results,
    "option_2_basic_pitch": basic_pitch_results,
    "songs_meta": songs_meta
}

out_file = os.path.join(EXP_OUT, "chord_deepdive_results.json")
with open(out_file, "w", encoding="utf-8") as f:
    json.dump(final_chord_payload, f, indent=2, ensure_ascii=False)

print(f"Artefak hasil chord tersimpan di: {out_file}")
print("Ukuran file:", os.path.getsize(out_file), "bytes")
print("Eksperimen Akord Opsi 1 & Opsi 2 Selesai Penuh!")
'''

nb.cells = [
    nbf.v4.new_code_cell(c1),
    nbf.v4.new_code_cell(c2),
    nbf.v4.new_code_cell(c3),
    nbf.v4.new_code_cell(c4),
    nbf.v4.new_code_cell(c5)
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

with open("worker/tahap1_experiments.ipynb", "w", encoding="utf-8") as f:
    nbf.write(nb, f)

print(f"Generated notebook at {out_nb_path} successfully!")
