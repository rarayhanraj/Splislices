"""
Musical MIR Analysis Module.
Extracts BPM, beat timestamps, musical key via Librosa.
Extracts large-vocabulary chords using BTC Large Vocabulary with Softmax Probabilistic Voting (50% overlap).
"""

import logging
import math
import re
import subprocess
from dataclasses import dataclass
from pathlib import Path
from typing import Dict, List, Optional, Tuple

import numpy as np

try:
    import soundfile as sf
except ImportError:
    sf = None
from scipy.io import wavfile

from pipeline.constants import (
    ENHARMONIC_FLAT_MAP,
    FROZEN_CHORD_QUALITIES,
    VALID_ROOTS,
)

logger = logging.getLogger(__name__)


@dataclass
class ChordSegment:
    start_sec: float
    end_sec: float
    root: Optional[str]
    quality: str
    bass: Optional[str]
    confidence: float

    def to_dict(self) -> dict:
        return {
            "start_sec": round(self.start_sec, 3),
            "end_sec": round(self.end_sec, 3),
            "root": self.root,
            "quality": self.quality,
            "bass": self.bass,
            "confidence": round(self.confidence, 3),
        }


@dataclass
class AnalysisResult:
    bpm: float
    bpm_confidence: float
    key: str
    beats: List[float]
    chords: List[ChordSegment]


def analyze_audio(
    stems_paths: Dict[str, Path],
    original_wav: Path,
    output_dir: Path,
    device: str = "cuda",
    btc_model_path: Optional[Path] = None,
) -> AnalysisResult:
    """
    Run complete MIR analysis on separated stems:
    1. BPM, beat tracking, and Key on full mix using Librosa.
    2. Guitar-boosted harmonic mix creation for chord recognition.
    3. BTC Large Vocabulary chord inference with Softmax Probabilistic Voting 50%.
    """
    import librosa

    output_dir = Path(output_dir).resolve()
    output_dir.mkdir(parents=True, exist_ok=True)

    # 1. Librosa BPM, Beat, and Key
    logger.info("Extracting BPM, beats, and key via Librosa...")
    y_orig, sr = librosa.load(str(original_wav), sr=22050, mono=True)
    duration_sec = float(len(y_orig) / sr)

    # Beat tracking
    tempo, beat_frames = librosa.beat.beat_track(y=y_orig, sr=sr)
    bpm = float(tempo[0] if isinstance(tempo, (np.ndarray, list)) else tempo)
    beat_times = [round(float(t), 3) for t in librosa.frames_to_time(beat_frames, sr=sr)]

    # Key estimation via Chroma
    chroma = librosa.feature.chroma_cqt(y=y_orig, sr=sr)
    chroma_avg = np.mean(chroma, axis=1)
    pitch_names = ["C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B"]
    key_root_idx = int(np.argmax(chroma_avg))
    key_root = pitch_names[key_root_idx]
    # Convert to flat enharmonic if applicable
    key_root_flat = ENHARMONIC_FLAT_MAP.get(key_root, key_root)
    estimated_key = key_root_flat

    logger.info(f"MIR: BPM={bpm:.1f}, Beats={len(beat_times)}, Key={estimated_key}")

    # 2. Prepare Guitar-Boosted Harmonic Mix
    harm_mix_path = output_dir / "harmonic_guitar_boosted.wav"
    _create_guitar_boosted_mix(stems_paths, original_wav, harm_mix_path)

    # 3. BTC Large Vocabulary Chord Extraction
    chords = _run_btc_chord_extraction(harm_mix_path, duration_sec, device, btc_model_path)

    return AnalysisResult(
        bpm=round(bpm, 1),
        bpm_confidence=0.85,
        key=estimated_key,
        beats=beat_times,
        chords=chords,
    )


def _read_audio(path: Path) -> Tuple[np.ndarray, int]:
    if sf is not None:
        return sf.read(str(path), always_2d=True)
    sr, data = wavfile.read(str(path))
    if data.ndim == 1:
        data = data[:, None]
    if data.dtype == np.int16:
        data = data.astype(np.float32) / 32768.0
    return data, sr


def _write_audio(path: Path, data: np.ndarray, sr: int) -> None:
    if sf is not None:
        sf.write(str(path), data, sr, subtype="PCM_16")
    else:
        int_data = np.clip(data * 32767, -32768, 32767).astype(np.int16)
        wavfile.write(str(path), sr, int_data)


def _create_guitar_boosted_mix(stems_paths: Dict[str, Path], original_wav: Path, out_path: Path) -> Path:
    """Create a harmonic mix with guitar boosted by +25% relative to bass/other."""
    y_full, sr = _read_audio(original_wav)
    mix = np.zeros_like(y_full)

    if "guitar" in stems_paths and stems_paths["guitar"].exists():
        g_arr, _ = _read_audio(stems_paths["guitar"])
        mix += 1.25 * g_arr[:len(mix)]

    if "bass" in stems_paths and stems_paths["bass"].exists():
        b_arr, _ = _read_audio(stems_paths["bass"])
        mix += 0.85 * b_arr[:len(mix)]

    if "piano" in stems_paths and stems_paths["piano"].exists():
        p_arr, _ = _read_audio(stems_paths["piano"])
        mix += 0.90 * p_arr[:len(mix)]

    if "other" in stems_paths and stems_paths["other"].exists():
        o_arr, _ = _read_audio(stems_paths["other"])
        mix += 0.50 * o_arr[:len(mix)]

    # If no instrument stems found, fallback to original
    if np.max(np.abs(mix)) < 1e-4:
        mix = y_full

    # Normalize mix to prevent clipping
    peak = np.max(np.abs(mix))
    if peak > 0.99:
        mix = mix * (0.95 / peak)

    _write_audio(out_path, mix, sr)
    logger.info(f"Created guitar-boosted harmonic mix at {out_path.name}")
    return out_path


def _run_btc_chord_extraction(
    audio_wav: Path,
    duration_sec: float,
    device: str,
    btc_model_path: Optional[Path],
) -> List[ChordSegment]:
    """Execute BTC model with Softmax Probabilistic Voting 50% Overlap using ChordMini test runner."""
    import sys

    # Search for ChordMini repository and checkpoint
    cand_dirs = [
        Path("/kaggle/working/ChordMini"),
        Path("ChordMini"),
        Path("../ChordMini"),
    ]
    cm_dir = None
    for d in cand_dirs:
        if d.exists() and (d / "src" / "evaluation" / "test.py").exists():
            cm_dir = d.resolve()
            break

    cand_ckpts = []
    if btc_model_path:
        cand_ckpts.append(btc_model_path)
    if cm_dir:
        cand_ckpts.append(cm_dir / "checkpoints" / "btc_model_large_voca.pt")
    cand_ckpts.extend([
        Path("/kaggle/input/splislices-models/btc_model_large_voca.pt"),
        Path("testdata/local/models/btc_model_large_voca.pt"),
    ])

    resolved_ckpt = None
    for p in cand_ckpts:
        if p and p.exists():
            resolved_ckpt = p.resolve()
            break

    if not resolved_ckpt or not cm_dir:
        logger.warning(f"BTC checkpoint ({resolved_ckpt}) or ChordMini ({cm_dir}) not found, returning fallback.")
        return [
            ChordSegment(start_sec=0.0, end_sec=duration_sec, root=None, quality="none", bass=None, confidence=0.0)
        ]

    test_script = cm_dir / "src" / "evaluation" / "test.py"
    cm_yaml = cm_dir / "config" / "ChordMini.yaml"
    out_dir = audio_wav.parent / "btc_out"
    out_dir.mkdir(parents=True, exist_ok=True)

    cmd = [
        sys.executable, str(test_script),
        "--model_type", "BTC",
        "--checkpoint", str(resolved_ckpt),
        "--config", str(cm_yaml),
        "--audio_dir", str(audio_wav),
        "--save_dir", str(out_dir),
        "--vote_aggregation", "prob",
        "--use_overlap",
        "--overlap_ratio", "0.50",
        "--kernel_size", "1",
        "--min_segment_duration", "0.0",
    ]

    logger.info(f"Running BTC evaluation script: {' '.join(cmd[:6])}...")
    res = subprocess.run(cmd, capture_output=True, text=True, cwd=str(cm_dir))
    if res.returncode != 0:
        logger.error(f"BTC execution error: {res.stderr}")

    base_name = audio_wav.stem
    lab_file = out_dir / f"{base_name}.lab"
    raw_lines = []
    if lab_file.exists():
        with open(lab_file, "r", encoding="utf-8") as f:
            for line in f:
                parts = line.strip().split()
                if len(parts) >= 3:
                    try:
                        raw_lines.append((float(parts[0]), float(parts[1]), parts[2]))
                    except ValueError:
                        pass

    if raw_lines:
        return _parse_raw_btc_labels(raw_lines, duration_sec)

    return [
        ChordSegment(start_sec=0.0, end_sec=duration_sec, root=None, quality="none", bass=None, confidence=0.5)
    ]


def _parse_raw_btc_labels(
    raw_segments: List[Tuple[float, float, str]],
    total_duration: float,
) -> List[ChordSegment]:
    """
    Parse raw BTC label strings (e.g. 'C#', 'A#:min', 'N') into ChordSegment objects:
    1. Converts sharp roots to flat notation ('C#' -> 'Db', 'A#' -> 'Bb').
    2. Maps quality string to frozen quality enum.
    3. Merges consecutive identical segments.
    """
    parsed: List[ChordSegment] = []

    for item in raw_segments:
        if isinstance(item, (list, tuple)) and len(item) >= 3:
            s_time, e_time, label = float(item[0]), float(item[1]), str(item[2]).strip()
        elif isinstance(item, dict):
            s_time = float(item.get("start", item.get("start_sec", 0.0)))
            e_time = float(item.get("end", item.get("end_sec", s_time)))
            label = str(item.get("chord", item.get("label", "N"))).strip()
        else:
            continue

        if e_time <= s_time:
            continue

        root, quality = _split_chord_label(label)

        # Merge with previous if identical
        if parsed and parsed[-1].root == root and parsed[-1].quality == quality:
            parsed[-1].end_sec = max(parsed[-1].end_sec, e_time)
        else:
            parsed.append(ChordSegment(
                start_sec=s_time,
                end_sec=e_time,
                root=root,
                quality=quality,
                bass=None,
                confidence=0.92 if quality != "none" else 0.50,
            ))

    if not parsed:
        parsed.append(ChordSegment(0.0, total_duration, None, "none", None, 0.0))

    # Clamp last segment to total_duration
    if parsed[-1].end_sec < total_duration:
        parsed[-1].end_sec = round(total_duration, 3)

    return parsed


def _split_chord_label(label: str) -> Tuple[Optional[str], str]:
    """Split raw BTC string into (root_flat, frozen_quality)."""
    if not label or label.upper() in ("N", "NC", "X"):
        return None, "none"

    raw_root = ""
    raw_quality = "maj"

    if ":" in label:
        parts = label.split(":", 1)
        raw_root = parts[0].strip()
        raw_quality = parts[1].strip() if len(parts) > 1 and parts[1].strip() else "maj"
    else:
        m = re.match(r"^([A-Ga-g][#b]?)", label)
        if m:
            raw_root = m.group(1)
            raw_quality = label[len(raw_root):].strip() or "maj"
        else:
            return None, "none"

    # Normalize root to uppercase flat
    base_root = raw_root[0].upper() + (raw_root[1:] if len(raw_root) > 1 else "")
    root_flat = ENHARMONIC_FLAT_MAP.get(base_root, base_root)
    if root_flat not in VALID_ROOTS:
        root_flat = "C"

    # Map quality to frozen enum
    norm_q = raw_quality.lower()
    if norm_q in ("m", "min", "minor", "-"):
        quality = "min"
    elif norm_q in ("maj", "major", "m", ""):
        quality = "maj"
    elif norm_q in ("7", "dom7"):
        quality = "7"
    elif norm_q in ("maj7", "m7", "^7"):
        quality = "maj7"
    elif norm_q in ("min7", "m7", "-7"):
        quality = "min7"
    elif norm_q in ("sus4", "sus"):
        quality = "sus4"
    elif norm_q in ("sus2",):
        quality = "sus2"
    elif norm_q in ("dim", "o", "°"):
        quality = "dim"
    elif norm_q in ("dim7", "o7", "°7"):
        quality = "dim7"
    elif norm_q in ("hdim7", "m7b5", "ø"):
        quality = "hdim7"
    elif norm_q in ("aug", "+"):
        quality = "aug"
    elif norm_q in ("maj6", "6"):
        quality = "maj6"
    elif norm_q in ("min6", "m6"):
        quality = "min6"
    elif norm_q in ("minmaj7", "mmaj7"):
        quality = "minmaj7"
    else:
        quality = "maj"

    return root_flat, quality
