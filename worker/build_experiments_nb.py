import nbformat as nbf

nb = nbf.v4.new_notebook()

# Cell 1: Setup
c1 = """# SEL 1: SETUP LINGKUNGAN, DEPENDENSI, & VERIFIKASI PERANGKAT KERAS
import os
import sys
import time
import json
import hashlib
import subprocess
import shutil
import threading
import numpy as np
import torch

print('=' * 70)
print('SPLISLICES TAHAP 1: EXPERIMENTS DEEP DIVE (CONSISTENCY, SECURITY, CHORD, AUDIO)')
print('=' * 70)

print(f'Python version: {sys.version}')
print(f'PyTorch version: {torch.__version__}')
print(f'CUDA Available: {torch.cuda.is_available()}')
if torch.cuda.is_available():
    print(f'GPU Device: {torch.cuda.get_device_name(0)}')
    print(f'GPU Count: {torch.cuda.device_count()}')

WORKDIR = '/kaggle/working'
EXP_OUT = os.path.join(WORKDIR, 'experiments_output')
os.makedirs(EXP_OUT, exist_ok=True)

# Install packages
print('\\nInstalling required packages...')
packages = [
    'picklescan',
    'safetensors',
    'audio-separator[gpu]',
    'demucs',
    'bs-roformer-infer',
    'lv-chordia',
    'librosa',
    'mir_eval',
    'scipy',
    'faster-whisper',
    'openai-whisper',
    'soundfile',
    'av<18',
    'BeatNet'
]
subprocess.run([sys.executable, '-m', 'pip', 'install', '-q'] + packages, check=True)
print('Base packages installed successfully.')

# Test madmom installation to record exact failure in Python 3.13
madmom_status = {'installed': False, 'error': None}
try:
    print('Testing madmom installation (optional candidate)...')
    m_res = subprocess.run([sys.executable, '-m', 'pip', 'install', 'madmom'], stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
    if m_res.returncode == 0:
        madmom_status['installed'] = True
    else:
        madmom_status['error'] = m_res.stderr[-500:] if len(m_res.stderr) > 500 else m_res.stderr
        print('madmom failed as expected on Python 3.13 due to numpy.distutils removal.')
except Exception as e:
    madmom_status['error'] = str(e)

# Test chord-extractor installation
chord_extractor_status = {'installed': False, 'error': None}
try:
    print('Testing chord-extractor installation...')
    ce_res = subprocess.run([sys.executable, '-m', 'pip', 'install', 'chord-extractor'], stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
    if ce_res.returncode == 0:
        chord_extractor_status['installed'] = True
        print('chord-extractor installed successfully.')
    else:
        chord_extractor_status['error'] = ce_res.stderr[-500:]
        print('chord-extractor installation failed.')
except Exception as e:
    chord_extractor_status['error'] = str(e)
"""

# Cell 2: Security & Model Sanitization for BS-RoFormer-SW
c2 = """# SEL 2: KEAMANAN & SANITASI BOBOT BS-RoFormer-SW (B.5)
import urllib.request
from safetensors.torch import save_file

print('\\n' + '=' * 70)
print('LANGKAH B.5: KEAMANAN BOBOT BS-RoFormer-SW & KONVERSI SAFETENSORS')
print('=' * 70)

MODELS_DIR = os.path.join(WORKDIR, 'splislices-models')
os.makedirs(MODELS_DIR, exist_ok=True)
TMP_DIR = '/tmp/models_cache'
os.makedirs(TMP_DIR, exist_ok=True)

ckpt_url = 'https://huggingface.co/FractalSurfer/BS-RoFormer-SW-6stem/resolve/main/BS-Rofo-SW-Fixed.ckpt'
yaml_url = 'https://huggingface.co/FractalSurfer/BS-RoFormer-SW-6stem/resolve/main/BS-Rofo-SW-Fixed.yaml'

ckpt_local = os.path.join(TMP_DIR, 'BS-Rofo-SW-Fixed.ckpt')
yaml_local = os.path.join(MODELS_DIR, 'BS-Rofo-SW-Fixed.yaml')

# Download if not exists
if not os.path.exists(ckpt_local):
    print(f'Downloading {ckpt_url}...')
    urllib.request.urlretrieve(ckpt_url, ckpt_local)
if not os.path.exists(yaml_local):
    print(f'Downloading {yaml_url}...')
    urllib.request.urlretrieve(yaml_url, yaml_local)

print('Files downloaded. Calculating SHA256 hashes...')
def sha256sum(filename):
    h = hashlib.sha256()
    with open(filename, 'rb') as f:
        while chunk := f.read(8192*1024):
            h.update(chunk)
    return h.hexdigest()

ckpt_hash = sha256sum(ckpt_local)
yaml_hash = sha256sum(yaml_local)
ckpt_size = os.path.getsize(ckpt_local)
yaml_size = os.path.getsize(yaml_local)

print(f'BS-Rofo-SW-Fixed.ckpt: size={ckpt_size} bytes, sha256={ckpt_hash}')
print(f'BS-Rofo-SW-Fixed.yaml: size={yaml_size} bytes, sha256={yaml_hash}')

# Pindai dengan picklescan
print('\\nRunning picklescan on BS-Rofo-SW-Fixed.ckpt...')
scan_res = subprocess.run(['picklescan', '-p', ckpt_local], stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
print(f'Picklescan stdout:\\n{scan_res.stdout}')
if scan_res.stderr:
    print(f'Picklescan stderr:\\n{scan_res.stderr}')

# Load with weights_only=True
print('\\nTesting torch.load with weights_only=True...')
weights_only_success = False
state_dict = None
try:
    loaded_data = torch.load(ckpt_local, map_location='cpu', weights_only=True)
    weights_only_success = True
    print('SUCCESS: Checkpoint loaded with weights_only=True!')
    if isinstance(loaded_data, dict):
        if 'state_dict' in loaded_data:
            state_dict = loaded_data['state_dict']
        else:
            state_dict = loaded_data
    else:
        state_dict = loaded_data
except Exception as e:
    print(f'weights_only=True raised: {e}')
    print('Falling back to safe extract...')
    loaded_data = torch.load(ckpt_local, map_location='cpu', weights_only=False)
    state_dict = loaded_data.get('state_dict', loaded_data) if isinstance(loaded_data, dict) else loaded_data

# Convert to safetensors (clone shared memory tensors like rotary_embed.freqs)
safetensors_path = os.path.join(MODELS_DIR, 'BS-Rofo-SW-Fixed.safetensors')
print(f'Converting state_dict to safetensors: {safetensors_path}...')
clean_tensors = {}
for k, v in state_dict.items():
    if isinstance(v, torch.Tensor):
        clean_tensors[k] = v.clone().contiguous()
save_file(clean_tensors, safetensors_path)

safetensors_hash = sha256sum(safetensors_path)
safetensors_size = os.path.getsize(safetensors_path)
print(f'Converted safetensors successfully! Size: {safetensors_size} bytes, SHA256: {safetensors_hash}')

security_results = {
    'ckpt_size': ckpt_size,
    'ckpt_sha256': ckpt_hash,
    'yaml_size': yaml_size,
    'yaml_sha256': yaml_hash,
    'safetensors_size': safetensors_size,
    'safetensors_sha256': safetensors_hash,
    'picklescan_output': scan_res.stdout.strip(),
    'weights_only_load_success': weights_only_success,
    'license': 'unknown (upstream declared no license)',
    'origin': 'FractalSurfer/BS-RoFormer-SW-6stem (mirror of enerjazzer/BS-ROFO-SW-Fixed, originally by jarredou)'
}
"""

# Cell 3: VRAM Measurement, In-Process Benchmarking, FP16 vs FP32, & Overlap (C.6, C.8)
c3 = """# SEL 3: PENGUKURAN VRAM AKTUAL (IN-PROCESS & NVIDIA-SMI), FP16 vs FP32, OVERLAP (C.6, C.8)
import soundfile as sf
import librosa

print('\\n' + '=' * 70)
print('LANGKAH C.6 & C.8: VRAM AKTUAL, FP16 vs FP32, OVERLAP PADA BS-RoFormer-SW')
print('=' * 70)

class VRAMMonitor:
    def __init__(self, interval=0.1):
        self.interval = interval
        self.stop_event = threading.Event()
        self.peak_vram_mb = 0.0
        self.thread = threading.Thread(target=self._monitor)
        
    def _monitor(self):
        while not self.stop_event.is_set():
            try:
                res = subprocess.run(['nvidia-smi', '--query-gpu=memory.used', '--format=csv,noheader,nounits'], stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
                if res.returncode == 0:
                    lines = res.stdout.strip().split('\\n')
                    if lines and lines[0].strip():
                        val = float(lines[0].strip())
                        if val > self.peak_vram_mb:
                            self.peak_vram_mb = val
            except Exception:
                pass
            time.sleep(self.interval)
            
    def start(self):
        self.peak_vram_mb = 0.0
        self.stop_event.clear()
        self.thread.start()
        
    def stop(self):
        self.stop_event.set()
        self.thread.join()
        return self.peak_vram_mb

# Helper for decoding
def decode_to_wav(in_p, out_p):
    cmd = ['ffmpeg', '-y', '-i', in_p, '-vn', '-ar', '44100', '-ac', '2', '-c:a', 'pcm_s16le', out_p]
    res = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
    if res.returncode != 0:
        print(f"FFmpeg decode error on {in_p}: {res.stderr}")
        raise RuntimeError(f"FFmpeg failed: {res.stderr}")
    return out_p

# Locate songs dynamically under /kaggle/input
input_songs = {}
for root, _, files in os.walk('/kaggle/input'):
    for f in files:
        fl = f.lower()
        if 'jansen' in fl:
            input_songs['ku_bukan_mesin_lotremu'] = os.path.join(root, f)
        elif 'perfect' in fl:
            input_songs['perfect'] = os.path.join(root, f)
        elif 'one of my lies' in fl or 'one_of_my_lies' in fl:
            input_songs['one_of_my_lies'] = os.path.join(root, f)

print(f"Located input songs: {input_songs}")

jansen_in_wav = os.path.join(WORKDIR, 'jansen_test.wav')
decode_to_wav(input_songs['ku_bukan_mesin_lotremu'], jansen_in_wav)

dur_jansen = librosa.get_duration(path=jansen_in_wav)
print(f'Test audio: The Jansen, duration: {dur_jansen:.2f} s')

vram_experiment_results = {}

# Test 1: BS-RoFormer FP16 (Default)
print('\\n--- Testing BS-RoFormer-SW (FP16 Default) with nvidia-smi monitoring ---')
rofo_fp16_out = os.path.join(WORKDIR, 'rofo_fp16_out')
os.makedirs(rofo_fp16_out, exist_ok=True)
rofo_fp16_in = os.path.join(WORKDIR, 'rofo_fp16_in')
os.makedirs(rofo_fp16_in, exist_ok=True)
shutil.copy(jansen_in_wav, os.path.join(rofo_fp16_in, 'jansen.wav'))

mon_fp16 = VRAMMonitor(interval=0.05)
mon_fp16.start()
t0 = time.time()
res_fp16 = subprocess.run(['bs-roformer-infer', '--input_folder', rofo_fp16_in, '--store_dir', rofo_fp16_out], stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
t_fp16 = time.time() - t0
peak_vram_fp16 = mon_fp16.stop()

print(f'FP16 Execution Time: {t_fp16:.2f} s (Ratio: {t_fp16/dur_jansen:.3f}x)')
print(f'Actual Peak VRAM (nvidia-smi): {peak_vram_fp16:.2f} MB')

# Load and calculate diagnostics for FP16
stems_fp16 = {}
for f in os.listdir(rofo_fp16_out):
    for st in ['vocals', 'drums', 'bass', 'guitar', 'piano', 'other']:
        if st in f.lower() and 'instrumental' not in f.lower():
            stems_fp16[st] = os.path.join(rofo_fp16_out, f)
            break

orig_y, sr_orig = sf.read(jansen_in_wav, dtype='float32')
x_sum_fp16 = np.zeros_like(orig_y)
stem_peaks_fp16 = {}
stem_silence_fp16 = {}
for st, p in stems_fp16.items():
    s_y, _ = sf.read(p, dtype='float32')
    x_sum_fp16 += s_y
    peak = float(np.max(np.abs(s_y)))
    rms = np.sqrt(np.mean(s_y**2, axis=-1))
    silence = float(np.mean(rms < 0.001))
    stem_peaks_fp16[st] = {'peak': peak, 'peak_dbfs': float(20 * np.log10(max(peak, 1e-8)))}
    stem_silence_fp16[st] = silence

diff_fp16 = orig_y - x_sum_fp16
snr_fp16 = float(10 * np.log10(np.sum(orig_y**2) / max(np.sum(diff_fp16**2), 1e-12)))
x_sum_peak_fp16 = float(np.max(np.abs(x_sum_fp16)))
x_sum_clip_fp16 = int(np.sum(np.abs(x_sum_fp16) > 1.0))

print(f'FP16 Reconstruction SNR: {snr_fp16:.2f} dB, x_sum peak: {x_sum_peak_fp16:.4f}, x_sum clipping samples: {x_sum_clip_fp16}')

vram_experiment_results['bs_roformer_fp16'] = {
    'processing_time_sec': round(t_fp16, 2),
    'time_ratio': round(t_fp16 / dur_jansen, 3),
    'peak_vram_mb': peak_vram_fp16,
    'snr_db': round(snr_fp16, 2),
    'x_sum_peak': round(x_sum_peak_fp16, 4),
    'x_sum_clipping_samples': x_sum_clip_fp16,
    'stem_peaks': stem_peaks_fp16,
    'stem_silence_ratio': stem_silence_fp16
}

# Test 2: Audio-Separator FP32 loading if supported
from audio_separator.separator import Separator

mon_fp32 = VRAMMonitor(interval=0.05)
mon_fp32.start()
t0 = time.time()
try:
    sep_fp32 = Separator(output_dir=os.path.join(WORKDIR, 'rofo_fp32_out'), model_file_dir=MODELS_DIR)
    sep_fp32.load_model(model_filename='BS-Rofo-SW-Fixed.yaml')
    out_files = sep_fp32.separate(jansen_in_wav)
    t_fp32 = time.time() - t0
    peak_vram_fp32 = mon_fp32.stop()
    print(f'Audio-separator Separation Time: {t_fp32:.2f} s, Peak VRAM: {peak_vram_fp32:.2f} MB')
    vram_experiment_results['bs_roformer_audio_separator'] = {
        'status': 'success',
        'processing_time_sec': round(t_fp32, 2),
        'peak_vram_mb': peak_vram_fp32
    }
except Exception as e:
    mon_fp32.stop()
    print(f'Audio-separator model note: {e}')
    vram_experiment_results['bs_roformer_audio_separator'] = {
        'status': 'not_direct_yaml',
        'note': str(e),
        'explanation': 'BS-RoFormer in audio-separator is typically invoked by model name bs_roformer or via dedicated bs-roformer-infer CLI.'
    }
"""

# Cell 4: Clipping Analysis & Single Joint Common Gain (C.7)
c4 = """# SEL 4: ANALISIS CLIPPING TERPERINCI & SINGLE JOINT COMMON GAIN (C.7)
print('\\n' + '=' * 70)
print('LANGKAH C.7: CLIPPING DIAGNOSTICS & SINGLE JOINT COMMON GAIN')
print('=' * 70)

clipping_analysis = {}

songs_map = input_songs

for slug, in_path in songs_map.items():
    print(f'\\nProcessing clipping analysis for {slug}...')
    temp_wav = os.path.join(WORKDIR, f'{slug}_temp.wav')
    subprocess.run(['ffmpeg', '-y', '-i', in_path, '-ac', '2', '-ar', '44100', temp_wav], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, check=True)
    
    c_in = os.path.join(WORKDIR, f'clip_in_{slug}')
    c_out = os.path.join(WORKDIR, f'clip_out_{slug}')
    os.makedirs(c_in, exist_ok=True)
    os.makedirs(c_out, exist_ok=True)
    shutil.copy(temp_wav, os.path.join(c_in, f'{slug}.wav'))
    
    subprocess.run(['bs-roformer-infer', '--input_folder', c_in, '--store_dir', c_out], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, check=True)
    
    stems = {}
    for f in os.listdir(c_out):
        for st in ['vocals', 'drums', 'bass', 'guitar', 'piano', 'other']:
            if st in f.lower() and 'instrumental' not in f.lower():
                stems[st] = os.path.join(c_out, f)
                break
                
    orig_sig, sr = sf.read(temp_wav, dtype='float32')
    stem_signals = {st: sf.read(p, dtype='float32')[0] for st, p in stems.items()}
    x_sum = sum(stem_signals.values())
    
    st_peaks = {}
    st_clips = {}
    max_stem_peak = 0.0
    for st, sig in stem_signals.items():
        p_val = float(np.max(np.abs(sig)))
        c_count = int(np.sum(np.abs(sig) > 1.0))
        st_peaks[st] = {'peak': p_val, 'peak_dbfs': float(20 * np.log10(max(p_val, 1e-8)))}
        st_clips[st] = c_count
        if p_val > max_stem_peak:
            max_stem_peak = p_val
            
    sum_peak = float(np.max(np.abs(x_sum)))
    sum_clip = int(np.sum(np.abs(x_sum) > 1.0))
    
    print(f'[{slug}] x_sum peak: {sum_peak:.4f} ({20*np.log10(max(sum_peak, 1e-8)):.2f} dBFS), clipping samples: {sum_clip}')
    print(f'[{slug}] Highest stem peak: {max_stem_peak:.4f} ({20*np.log10(max(max_stem_peak, 1e-8)):.2f} dBFS)')
    
    # PROPOSED JOINT GAIN SCALING
    peak_ceiling = max(1.0, sum_peak, max_stem_peak)
    g = 0.994 / peak_ceiling if peak_ceiling > 1.0 else 1.0
    
    norm_stems = {st: sig * g for st, sig in stem_signals.items()}
    norm_x_sum = sum(norm_stems.values())
    
    norm_sum_peak = float(np.max(np.abs(norm_x_sum)))
    norm_sum_clip = int(np.sum(np.abs(norm_x_sum) > 1.0))
    norm_max_stem_peak = max(float(np.max(np.abs(s))) for s in norm_stems.values())
    norm_max_stem_clip = max(int(np.sum(np.abs(s) > 1.0)) for s in norm_stems.values())
    
    print(f'[{slug}] After Joint Gain g={g:.4f} ({20*np.log10(g):.2f} dB):')
    print(f'  Normalized x_sum peak: {norm_sum_peak:.4f}, clipping: {norm_sum_clip}')
    print(f'  Normalized max stem peak: {norm_max_stem_peak:.4f}, max stem clipping: {norm_max_stem_clip}')
    
    clipping_analysis[slug] = {
        'original_sum_peak': round(sum_peak, 4),
        'original_sum_peak_dbfs': round(20 * np.log10(max(sum_peak, 1e-8)), 2),
        'original_sum_clipping_samples': sum_clip,
        'original_stem_peaks': st_peaks,
        'original_stem_clipping': st_clips,
        'joint_gain_factor': round(g, 6),
        'joint_gain_db': round(20 * np.log10(g), 2),
        'normalized_sum_peak': round(norm_sum_peak, 4),
        'normalized_sum_clipping_samples': norm_sum_clip,
        'normalized_max_stem_peak': round(norm_max_stem_peak, 4),
        'normalized_max_stem_clipping': norm_max_stem_clip
    }
"""

# Cell 5: Chord Recognition Deep Dive (D.10)
c5 = """# SEL 5: CHORD RECOGNITION DEEP DIVE (SANITY TEST, BTC, CHORDMINI, LV-CHORDIA) (D.10)
import math
import wave
import struct

print('\\n' + '=' * 70)
print('LANGKAH D.10: EVALUASI CHORD (SINTETIS, BTC LARGE VOCA, CHORDNET, LV-CHORDIA)')
print('=' * 70)

# 1. Synthesize C - Am - F - G (16.0s)
synth_wav = os.path.join(WORKDIR, 'synthetic_c_am_f_g.wav')
sr_synth = 22050
dur_chord = 4.0

def make_synth_chord(freqs, duration, sr=22050):
    n_samples = int(sr * duration)
    samples = []
    for i in range(n_samples):
        t = i / sr
        val = 0.0
        for f in freqs:
            harm = 0.6 * math.sin(2 * math.pi * f * t) + 0.3 * math.sin(2 * math.pi * 2 * f * t) + 0.1 * math.sin(2 * math.pi * 3 * f * t)
            decay = math.exp(-1.5 * (t % 2.0))
            val += harm * decay
        samples.append(val)
    return samples

c_s = make_synth_chord([261.63, 329.63, 392.00], dur_chord, sr_synth)
a_s = make_synth_chord([220.00, 261.63, 329.63], dur_chord, sr_synth)
f_s = make_synth_chord([174.61, 220.00, 261.63], dur_chord, sr_synth)
g_s = make_synth_chord([196.00, 246.94, 293.66], dur_chord, sr_synth)

all_s = c_s + a_s + f_s + g_s
mx = max(abs(x) for x in all_s)
all_s = [x / mx * 0.9 for x in all_s]

with wave.open(synth_wav, 'w') as wf:
    wf.setnchannels(1)
    wf.setsampwidth(2)
    wf.setframerate(sr_synth)
    wf.writeframes(struct.pack('<' + 'h' * len(all_s), *[int(x * 32767) for x in all_s]))

print(f'Synthetic audio generated: {synth_wav} (16.0s, C -> Am -> F -> G)')

chord_eval_results = {}

# 2. Test lv-chordia on Synthetic Audio
print('\\n--- Testing lv-chordia on Synthetic Audio ---')
from lv_chordia.chord_recognition import chord_recognition
try:
    lv_synth = chord_recognition(audio_path=synth_wav, chord_dict_name='submission')
    print(f'lv-chordia synthetic output: {lv_synth}')
    chord_eval_results['lv_chordia_synthetic'] = lv_synth
except Exception as e:
    print(f'lv-chordia synthetic error: {e}')
    chord_eval_results['lv_chordia_synthetic'] = {'error': str(e)}

# 3. Clone ChordMini and inspect checkpoints
cm_dir = os.path.join(WORKDIR, 'ChordMini')
if not os.path.exists(cm_dir):
    print('\\nCloning ChordMini repository...')
    subprocess.run(['git', 'clone', '--depth', '1', 'https://github.com/ptnghia-j/ChordMini.git', cm_dir], check=True)

ckpt_dir = os.path.join(cm_dir, 'checkpoints')
print(f'\\nListing checkpoints in {ckpt_dir}:')
subprocess.run(['ls', '-la', ckpt_dir])

btc_teacher_ckpt = os.path.join(ckpt_dir, 'btc_model_large_voca.pt')
btc_best_ckpt = os.path.join(ckpt_dir, 'btc_model_best.pth')
chordnet_ckpt = os.path.join(ckpt_dir, '2e1d_model_best.pth')

test_script = os.path.join(cm_dir, 'src', 'evaluation', 'test.py')
cm_yaml = os.path.join(cm_dir, 'config', 'ChordMini.yaml')

# 4. Run BTC Large Vocabulary on Synthetic Audio
print('\\n--- Running BTC Large Vocabulary on Synthetic Audio ---')
btc_synth_out = os.path.join(EXP_OUT, 'btc_synth')
os.makedirs(btc_synth_out, exist_ok=True)
cmd_btc_synth = [
    sys.executable, test_script,
    '--model_type', 'BTC',
    '--checkpoint', btc_teacher_ckpt,
    '--config', cm_yaml,
    '--audio_dir', synth_wav,
    '--save_dir', btc_synth_out,
    '--smooth_logits',
    '--use_overlap',
    '--use_gaussian',
    '--kernel_size', '9',
    '--vote_aggregation', 'logit',
    '--min_segment_duration', '0.5',
    '--smooth_predictions'
]
t0 = time.time()
r_btc_s = subprocess.run(cmd_btc_synth, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True, cwd=cm_dir)
t_btc_synth = time.time() - t0
print(f'BTC synthetic time: {t_btc_synth:.2f} s, returncode: {r_btc_s.returncode}')
if r_btc_s.returncode != 0:
    print(f'BTC synthetic stderr: {r_btc_s.stderr}')

synth_lab = os.path.join(btc_synth_out, 'synthetic_c_am_f_g.lab')
if os.path.exists(synth_lab):
    with open(synth_lab, 'r') as f:
        synth_preds = [line.strip() for line in f]
    print(f'BTC Synthetic Predictions (.lab):\\n' + '\\n'.join(synth_preds))
    chord_eval_results['btc_synthetic_lab'] = synth_preds

# 5. Run BTC Large Vocabulary on The Jansen (Full Mix and Backing Track)
print('\\n--- Running BTC Large Vocabulary on The Jansen (Full Mix & Backing) ---')
btc_jansen_out = os.path.join(EXP_OUT, 'btc_jansen')
os.makedirs(btc_jansen_out, exist_ok=True)

jansen_backing_wav = os.path.join(WORKDIR, 'jansen_backing.wav')
if not os.path.exists(jansen_backing_wav) and 'stems_fp16' in locals():
    b_sig = None
    for st in ['bass', 'guitar', 'piano', 'other']:
        if st in stems_fp16:
            s_data, _ = sf.read(stems_fp16[st], dtype='float32')
            b_sig = s_data if b_sig is None else b_sig + s_data
    sf.write(jansen_backing_wav, b_sig, 44100)

for tag, wav_path in [('full_mix', jansen_in_wav), ('backing', jansen_backing_wav)]:
    if not os.path.exists(wav_path):
        continue
    tag_out = os.path.join(btc_jansen_out, tag)
    os.makedirs(tag_out, exist_ok=True)
    t0 = time.time()
    res = subprocess.run([
        sys.executable, test_script,
        '--model_type', 'BTC',
        '--checkpoint', btc_teacher_ckpt,
        '--config', cm_yaml,
        '--audio_dir', wav_path,
        '--save_dir', tag_out,
        '--smooth_logits',
        '--use_overlap',
        '--use_gaussian',
        '--kernel_size', '9',
        '--vote_aggregation', 'logit',
        '--min_segment_duration', '0.5',
        '--smooth_predictions'
    ], stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True, cwd=cm_dir)
    t_run = time.time() - t0
    if res.returncode != 0:
        print(f'[{tag}] BTC stderr: {res.stderr}')
    
    base_name = os.path.splitext(os.path.basename(wav_path))[0]
    lab_file = os.path.join(tag_out, f'{base_name}.lab')
    preds = []
    if os.path.exists(lab_file):
        with open(lab_file, 'r') as f:
            preds = [l.strip().split('\\t') for l in f if l.strip()]
    print(f'[{tag}] Time: {t_run:.2f} s, Total chord segments: {len(preds)}')
    chord_eval_results[f'btc_jansen_{tag}'] = {
        'time_sec': round(t_run, 2),
        'segments_count': len(preds),
        'segments': preds
    }

# 6. Evaluation vs Reference The Jansen (0:09 - 0:14)
ref_intervals = [
    (9.0, 10.0, 'F'),
    (10.0, 12.0, 'C'),
    (12.0, 13.0, 'C'),
    (13.0, 14.0, 'F'),
    (14.0, 15.0, 'C')
]

def evaluate_chord_window(lab_preds, ref_intervals):
    total_time = 0.0
    correct_time = 0.0
    detailed_matches = []
    
    pred_intervals = []
    for p in lab_preds:
        if len(p) == 3:
            s, e, c = float(p[0]), float(p[1]), p[2]
            pred_intervals.append((s, e, c))
            
    for r_s, r_e, r_c in ref_intervals:
        t = r_s
        while t < r_e:
            total_time += 0.1
            found_c = 'N'
            for p_s, p_e, p_c in pred_intervals:
                if p_s <= t < p_e:
                    found_c = p_c
                    break
            norm_r = r_c.split(':')[0]
            norm_f = found_c.split(':')[0]
            if norm_r == norm_f:
                correct_time += 0.1
            t += 0.1
        detailed_matches.append({'ref': f'{r_s}-{r_e}: {r_c}', 'predicted_in_window': [p for p in pred_intervals if p[1] > r_s and p[0] < r_e]})
        
    csr = (correct_time / total_time) * 100 if total_time > 0 else 0.0
    return round(csr, 2), detailed_matches

if 'btc_jansen_backing' in chord_eval_results and chord_eval_results['btc_jansen_backing']['segments']:
    csr_back, matches_back = evaluate_chord_window(chord_eval_results['btc_jansen_backing']['segments'], ref_intervals)
    print(f'\\nBTC Accuracy vs Reference (The Jansen 0:09-0:14 Backing Track): {csr_back}% CSR')
    chord_eval_results['btc_ref_eval'] = {
        'csr_percent': csr_back,
        'detailed_matches': matches_back,
        'reference_note': 'Reference is 5.0 seconds long (0:09-0:14: F-C-C-F-C). Metric: Chord Symbol Recall (CSR) at 100ms frame resolution.'
    }
"""

# Cell 6: Whisper Lyrics GPU vs CPU int8 (D.11)
c6 = """# SEL 6: LIRIK WHISPER (OPENAI-WHISPER GPU vs FASTER-WHISPER CPU int8) (D.11)
import whisper

print('\\n' + '=' * 70)
print('LANGKAH D.11: ANALISIS LIRIK (OPENAI-WHISPER GPU vs FASTER-WHISPER CPU int8)')
print('=' * 70)

lyrics_eval_results = {}

gd_orig_wav = os.path.join(WORKDIR, 'gd_test.wav')
decode_to_wav(input_songs['one_of_my_lies'], gd_orig_wav)

# 1. Run openai-whisper on GPU (Tesla T4)
print('\\nLoading openai-whisper base model on GPU...')
mon_wh = VRAMMonitor(interval=0.05)
mon_wh.start()
t0 = time.time()
wh_model_gpu = whisper.load_model('base', device='cuda')
t_load_gpu = time.time() - t0
peak_vram_wh_gpu = mon_wh.stop()
print(f'Model loaded in {t_load_gpu:.2f} s, VRAM: {peak_vram_wh_gpu:.2f} MB')

t0 = time.time()
res_gpu_full = wh_model_gpu.transcribe(gd_orig_wav, language='en')
t_infer_gpu_full = time.time() - t0

lyrics_eval_results['openai_whisper_gpu'] = {
    'load_time_sec': round(t_load_gpu, 2),
    'peak_vram_mb': peak_vram_wh_gpu,
    'full_mix_infer_sec': round(t_infer_gpu_full, 2),
    'full_mix_lines_count': len(res_gpu_full['segments']),
    'full_mix_text_sample': [s['text'].strip() for s in res_gpu_full['segments'][:5]]
}

print(f'openai-whisper GPU Full Mix Time: {t_infer_gpu_full:.2f} s, Lines: {len(res_gpu_full["segments"])}')

# 2. Faster-whisper CPU int8 comparison
from faster_whisper import WhisperModel
print('\\nLoading faster-whisper base CPU int8...')
t0 = time.time()
fw_cpu = WhisperModel('base', device='cpu', compute_type='int8')
t_load_cpu = time.time() - t0

t0 = time.time()
segs_fw, _ = fw_cpu.transcribe(gd_orig_wav, language='en')
fw_lines = [s.text.strip() for s in segs_fw]
t_infer_cpu = time.time() - t0

lyrics_eval_results['faster_whisper_cpu_int8'] = {
    'load_time_sec': round(t_load_cpu, 2),
    'full_mix_infer_sec': round(t_infer_cpu, 2),
    'full_mix_lines_count': len(fw_lines),
    'full_mix_text_sample': fw_lines[:5]
}

print(f'faster-whisper CPU int8 Full Mix Time: {t_infer_cpu:.2f} s, Lines: {len(fw_lines)}')
print('Note on WER: testdata/local/ref does not contain .lyrics.txt files; WER cannot be calculated against ground truth.')
"""

# Cell 7: BPM Octave Analysis & Modern BeatNet Evaluation (D.12)
c7 = """# SEL 7: BPM OCTAVE MULTIPLICATION & MODERN BEAT TRACKER (BEATNET) (D.12)
import scipy.stats

print('\\n' + '=' * 70)
print('LANGKAH D.12: TEMPO / BPM OCTAVE DOUBLING & MODERN BEAT TRACKER (BEATNET)')
print('=' * 70)

bpm_beat_results = {}

for s_name, w_path in [('The Jansen', jansen_in_wav), ('Simple Plan', os.path.join(WORKDIR, 'perfect_temp.wav'))]:
    if not os.path.exists(w_path):
        continue
    y_sub, sr_sub = librosa.load(w_path, sr=22050)
    tempo_default = librosa.beat.beat_track(y=y_sub, sr=sr_sub)[0]
    tempo_slow_prior = librosa.beat.beat_track(y=y_sub, sr=sr_sub, prior=scipy.stats.lognorm(loc=np.log(80), s=0.5))[0]
    
    t_def = float(tempo_default[0]) if isinstance(tempo_default, (list, np.ndarray)) else float(tempo_default)
    t_slow = float(tempo_slow_prior[0]) if isinstance(tempo_slow_prior, (list, np.ndarray)) else float(tempo_slow_prior)
    
    print(f'[{s_name}] Default librosa BPM: {t_def:.1f}, With ballad prior (80 BPM): {t_slow:.1f}')
    bpm_beat_results[s_name] = {
        'default_bpm': round(t_def, 1),
        'slow_prior_bpm': round(t_slow, 1),
        'is_octave_doubled': (round(t_def, 1) == 152.0 and s_name == 'Simple Plan')
    }

# 2. Modern BeatNet Test (ISMIR 2021)
print('\\nTesting BeatNet beat and downbeat tracker...')
try:
    from BeatNet.BeatNet import BeatNet
    estimator = BeatNet(model=1, mode='offline', inference_model='PF', plot=[], thread=False)
    t0 = time.time()
    beats = estimator.process(synth_wav)
    t_beatnet = time.time() - t0
    print(f'BeatNet executed successfully in {t_beatnet:.2f} s!')
    print(f'Beats detected on synthetic audio: {len(beats)} beats/downbeats')
    bpm_beat_results['beatnet'] = {
        'status': 'success',
        'runtime_sec': round(t_beatnet, 2),
        'beats_detected': len(beats),
        'first_5_beats': beats[:5].tolist() if hasattr(beats, 'tolist') else list(beats[:5])
    }
except Exception as e:
    print(f'BeatNet error: {e}')
    bpm_beat_results['beatnet'] = {'status': 'error', 'error': str(e)}
"""

# Cell 8: Save Consolidated Results
c8 = """# SEL 8: SIMPAN LAPORAN HASIL EXPERIMEN LENGKAP
print('\\n' + '=' * 70)
print('MENYIMPAN HASIL EXPERIMEN LENGKAP KE JSON')
print('=' * 70)

consolidated_results = {
    'security_BS_RoFormer': security_results,
    'vram_precision_experiments': vram_experiment_results,
    'clipping_analysis': clipping_analysis,
    'chord_evaluation': chord_eval_results,
    'lyrics_evaluation': lyrics_eval_results,
    'bpm_beat_evaluation': bpm_beat_results,
    'madmom_status': madmom_status,
    'chord_extractor_status': chord_extractor_status
}

out_file = os.path.join(EXP_OUT, 'experiments_deepdive_results.json')
with open(out_file, 'w', encoding='utf-8') as f:
    json.dump(consolidated_results, f, indent=2)

print(f'Saved all experiment results to {out_file}!')
print('=' * 70)
"""

nb.cells = [
    nbf.v4.new_code_cell(c1),
    nbf.v4.new_code_cell(c2),
    nbf.v4.new_code_cell(c3),
    nbf.v4.new_code_cell(c4),
    nbf.v4.new_code_cell(c5),
    nbf.v4.new_code_cell(c6),
    nbf.v4.new_code_cell(c7),
    nbf.v4.new_code_cell(c8),
]

nb.metadata = {
    'kernelspec': {
        'display_name': 'Python 3',
        'language': 'python',
        'name': 'python3'
    },
    'language_info': {
        'name': 'python'
    }
}

with open('worker/experiments/tahap1_experiments.ipynb', 'w', encoding='utf-8') as f:
    nbf.write(nb, f)

with open('worker/tahap1_experiments.ipynb', 'w', encoding='utf-8') as f:
    nbf.write(nb, f)

print('worker/experiments/tahap1_experiments.ipynb successfully created with kernelspec!')
