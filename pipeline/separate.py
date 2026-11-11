"""
Stem Separation Module.
Supports registry of 3 models: BS-RoFormer-SW (default), HTDemucs 6-stem, and HTDemucs FT 4-stem.
Applies residual other calculation and Single Joint Common Gain anti-clipping.
"""

import logging
import os
import shutil
import subprocess
from pathlib import Path
from typing import Dict, List, Optional, Tuple

import numpy as np

try:
    import soundfile as sf
except ImportError:
    sf = None
from scipy.io import wavfile

from pipeline.constants import MODEL_REGISTRY, TARGET_PEAK_NORM

logger = logging.getLogger(__name__)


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


def calculate_joint_gain(stems_data: Dict[str, np.ndarray], target_peak: float = TARGET_PEAK_NORM) -> float:
    """
    Calculate Single Joint Common Gain (g) to guarantee 0 clipping across all stems
    and their combined sum x_sum = sum(s_k), maintaining 100% relative instrument balance.
    g = target_peak / max(1.0, peak(x_sum), max_k(peak(s_k)))
    """
    if not stems_data:
        return 1.0
    peaks_stems = [float(np.max(np.abs(arr))) for arr in stems_data.values() if len(arr) > 0]
    max_peak_stem = max(peaks_stems) if peaks_stems else 1.0

    sum_audio = sum(stems_data.values())
    peak_sum = float(np.max(np.abs(sum_audio))) if len(sum_audio) > 0 else 1.0

    max_any = max(1.0, peak_sum, max_peak_stem)
    return float(target_peak / max_any)


def separate_stems(
    input_wav: Path,
    output_dir: Path,
    model_id: str = "default",
    device: str = "cuda",
    models_dir: Optional[Path] = None,
    use_residual_other: bool = True,
    apply_joint_gain: bool = True,
) -> Tuple[Dict[str, Path], dict]:
    """
    Separate input stereo WAV into stems based on the selected model.
    Returns:
        stem_paths: dict of stem_id -> Path to normalized WAV file
        metrics: dict of diagnostics (peaks, gain factor, clipping counts, SNR)
    """
    input_wav = Path(input_wav).resolve()
    output_dir = Path(output_dir).resolve()
    output_dir.mkdir(parents=True, exist_ok=True)

    # Resolve default model
    if model_id == "default":
        model_id = MODEL_REGISTRY["default"]

    if model_id not in MODEL_REGISTRY or model_id == "default":
        raise ValueError(f"Unsupported model_id '{model_id}'. Supported: {list(MODEL_REGISTRY.keys())}")

    model_spec = MODEL_REGISTRY[model_id]
    logger.info(f"Starting separation using model '{model_id}' ({model_spec['name']}) on {device}...")

    raw_stems_dir = output_dir / "raw_stems"
    raw_stems_dir.mkdir(parents=True, exist_ok=True)

    if model_id == "bs_roformer_sw":
        _run_bs_roformer(input_wav, raw_stems_dir, device, models_dir)
    elif model_id in ("htdemucs_6s", "htdemucs_ft"):
        _run_demucs(input_wav, raw_stems_dir, model_id, device)
    else:
        raise ValueError(f"Unknown model handler for {model_id}")

    # Load original audio
    orig_audio, sr = _read_audio(input_wav)

    # Collect separated stem audio arrays
    expected_stems = model_spec["stems"]
    stems_data: Dict[str, np.ndarray] = {}

    for s_name in expected_stems:
        # Check standard filename conventions
        cand_files = [
            raw_stems_dir / f"{s_name}.wav",
            raw_stems_dir / f"{input_wav.stem}_{s_name}.wav",
            raw_stems_dir / f"{s_name}.flac",
        ]
        found = False
        for cand in cand_files:
            if cand.exists():
                arr, _ = _read_audio(cand)
                # Match length with original
                if len(arr) < len(orig_audio):
                    arr = np.pad(arr, ((0, len(orig_audio) - len(arr)), (0, 0)))
                elif len(arr) > len(orig_audio):
                    arr = arr[:len(orig_audio)]
                stems_data[s_name] = arr
                found = True
                break
        if not found:
            raise FileNotFoundError(f"Separation output missing expected stem '{s_name}' in {raw_stems_dir}")

    # 1. Compute residual stem for 'other' if requested
    if use_residual_other and "other" in stems_data:
        non_other_sum = np.zeros_like(orig_audio)
        for s_name, s_arr in stems_data.items():
            if s_name != "other":
                non_other_sum += s_arr
        other_residual = orig_audio - non_other_sum
        stems_data["other"] = other_residual
        logger.info(f"Applied other_residual = original - sum(stems).")

    # 2. Diagnostics: peaks before normalization
    peaks_before = {s: float(np.max(np.abs(arr))) for s, arr in stems_data.items()}
    sum_audio = sum(stems_data.values())
    peak_sum_before = float(np.max(np.abs(sum_audio)))
    max_peak_stem = max(peaks_before.values()) if peaks_before else 1.0

    # 3. Single Joint Common Gain anti-clipping
    gain_factor = 1.0
    if apply_joint_gain:
        gain_factor = calculate_joint_gain(stems_data, TARGET_PEAK_NORM)
        logger.info(f"Applying Single Joint Common Gain: g={gain_factor:.6f} (max peak before={max(1.0, peak_sum_before, max_peak_stem):.4f})")

    # Write final normalized WAV stems
    norm_stems_dir = output_dir / "normalized_stems"
    norm_stems_dir.mkdir(parents=True, exist_ok=True)
    final_paths: Dict[str, Path] = {}

    clipped_samples = 0
    for s_name, arr in stems_data.items():
        norm_arr = arr * gain_factor
        out_file = norm_stems_dir / f"{s_name}.wav"
        _write_audio(out_file, norm_arr, sr)
        final_paths[s_name] = out_file
        clipped_samples += int(np.sum(np.abs(norm_arr) > 1.0))

    # Calculate reconstruction SNR
    final_sum = sum(_read_audio(p)[0] for p in final_paths.values())
    target_orig = orig_audio * gain_factor
    noise = target_orig - final_sum
    snr_db = float(10 * np.log10(np.sum(target_orig ** 2) / (np.sum(noise ** 2) + 1e-12)))

    metrics = {
        "model_id": model_id,
        "gain_factor": gain_factor,
        "peak_sum_before": peak_sum_before,
        "max_peak_stem_before": max_peak_stem,
        "clipped_samples": clipped_samples,
        "reconstruction_snr_db": snr_db,
    }
    logger.info(f"Separation complete: {len(final_paths)} stems, SNR={snr_db:.2f}dB, clipped={clipped_samples}")
    return final_paths, metrics


def _run_bs_roformer(input_wav: Path, out_dir: Path, device: str, models_dir: Optional[Path]) -> None:
    """Run BS-RoFormer inference."""
    # Prepare single-file input directory for bs-roformer-infer CLI
    temp_in = out_dir / "temp_rofo_in"
    temp_in.mkdir(parents=True, exist_ok=True)
    temp_target_wav = temp_in / input_wav.name
    if not temp_target_wav.exists():
        shutil.copy(str(input_wav), str(temp_target_wav))

    temp_store = out_dir / "temp_rofo_store"
    temp_store.mkdir(parents=True, exist_ok=True)

    cmd = [
        "bs-roformer-infer",
        "--input_folder", str(temp_in),
        "--store_dir", str(temp_store),
    ]

    logger.info(f"Running bs-roformer-infer: {' '.join(cmd)}...")
    res = subprocess.run(cmd, capture_output=True, text=True)
    if res.returncode != 0:
        raise RuntimeError(f"bs-roformer-infer failed: {res.stderr}\nStdout: {res.stdout}")

    # Move generated stems into out_dir with clean canonical stem names (vocals.wav, drums.wav, etc.)
    for f in temp_store.iterdir():
        if f.is_file() and f.suffix.lower() in (".wav", ".flac"):
            fl = f.name.lower()
            for s_name in ["vocals", "drums", "bass", "guitar", "piano", "other"]:
                if s_name in fl and "instrumental" not in fl:
                    dest = out_dir / f"{s_name}.wav"
                    shutil.move(str(f), str(dest))
                    break

    # Clean up temp directories
    shutil.rmtree(temp_in, ignore_errors=True)
    shutil.rmtree(temp_store, ignore_errors=True)


def _run_demucs(input_wav: Path, out_dir: Path, model_name: str, device: str) -> None:
    """Run Demucs inference (htdemucs_6s or htdemucs_ft)."""
    logger.info(f"Running demucs ({model_name}) on {device}...")
    demucs_model = "htdemucs_6s" if model_name == "htdemucs_6s" else "htdemucs_ft"
    cmd = [
        "demucs",
        "-n", demucs_model,
        "-o", str(out_dir),
        "-d", device,
        str(input_wav),
    ]

    res = subprocess.run(cmd, capture_output=True, text=True)
    if res.returncode != 0:
        raise RuntimeError(f"Demucs failed: {res.stderr}\nStdout: {res.stdout}")

    # Demucs puts outputs in <out_dir>/<model>/<track_name>/<stem>.wav
    track_name = input_wav.stem
    sub_dir = out_dir / demucs_model / track_name
    if not sub_dir.exists():
        # Check without track name
        candidates = list(out_dir.glob(f"**/{track_name}"))
        if candidates:
            sub_dir = candidates[0]

    # Move stems to flat out_dir
    for wav_file in sub_dir.glob("*.wav"):
        target_path = out_dir / wav_file.name
        shutil.move(str(wav_file), str(target_path))
