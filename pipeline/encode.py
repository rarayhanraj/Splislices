"""
Audio Encoding Module with Adaptive Bitrate Protection.
Encodes normalized WAV stems to Opus via FFmpeg.
Automatically steps down bitrate if package size estimate exceeds 45 MB (Supabase 50 MB limit).
"""

import logging
import subprocess
from pathlib import Path
from typing import Dict, List, Tuple

from pipeline.constants import (
    ADAPTIVE_BITRATE_TIERS,
    DEFAULT_OPUS_BITRATE_KBPS,
    MAX_PACKAGE_SIZE_BYTES,
)

logger = logging.getLogger(__name__)


def calculate_adaptive_bitrate(
    duration_sec: float,
    num_stems: int,
    base_bitrate_kbps: int = DEFAULT_OPUS_BITRATE_KBPS,
    max_package_bytes: int = MAX_PACKAGE_SIZE_BYTES,
) -> Tuple[int, int]:
    """
    Calculate the optimal Opus bitrate so the total package remains under max_package_bytes.
    Returns:
        (selected_bitrate_kbps, estimated_package_bytes)
    """
    overhead_bytes = 500 * 1024  # 500 KB for JSON metadata and zip headers

    # Start with base_bitrate, check tiers
    tiers = [t for t in ADAPTIVE_BITRATE_TIERS if t <= base_bitrate_kbps]
    if not tiers or base_bitrate_kbps not in tiers:
        tiers = [base_bitrate_kbps] + tiers

    for br in tiers:
        # est_bytes = (num_stems * bitrate_kbps * 1000 / 8) * duration_sec + overhead
        est_audio_bytes = (num_stems * br * 1000 / 8) * duration_sec
        total_est = int(est_audio_bytes + overhead_bytes)
        if total_est <= max_package_bytes:
            if br < base_bitrate_kbps:
                logger.warning(
                    f"Adaptive bitrate triggered: estimated package size at {base_bitrate_kbps} kbps "
                    f"exceeds 45 MB. Stepped down to {br} kbps (est. {total_est / (1024*1024):.2f} MB)."
                )
            else:
                logger.info(
                    f"Bitrate {br} kbps selected (estimated package: {total_est / (1024*1024):.2f} MB <= 45 MB)."
                )
            return br, total_est

    # Fallback to lowest tier
    lowest = ADAPTIVE_BITRATE_TIERS[-1]
    fallback_est = int((num_stems * lowest * 1000 / 8) * duration_sec + overhead_bytes)
    logger.warning(f"Audio duration is very long ({duration_sec:.1f}s). Using lowest tier {lowest} kbps.")
    return lowest, fallback_est


def encode_stems_to_opus(
    stems_wav_paths: Dict[str, Path],
    output_stems_dir: Path,
    duration_sec: float,
    requested_bitrate_kbps: int = DEFAULT_OPUS_BITRATE_KBPS,
) -> Tuple[Dict[str, Path], int]:
    """
    Encode all normalized WAV stems into Opus files.
    Returns:
        (dict of stem_id -> opus_file_path, actual_bitrate_kbps)
    """
    output_stems_dir = Path(output_stems_dir).resolve()
    output_stems_dir.mkdir(parents=True, exist_ok=True)

    num_stems = len(stems_wav_paths)
    bitrate_kbps, _ = calculate_adaptive_bitrate(duration_sec, num_stems, requested_bitrate_kbps)

    opus_paths: Dict[str, Path] = {}
    logger.info(f"Encoding {num_stems} stems to Opus at {bitrate_kbps} kbps VBR...")

    for stem_id, wav_path in stems_wav_paths.items():
        out_opus = output_stems_dir / f"{stem_id}.opus"
        cmd = [
            "ffmpeg",
            "-y",
            "-i", str(wav_path),
            "-c:a", "libopus",
            "-b:a", f"{bitrate_kbps}k",
            "-vbr", "on",
            str(out_opus),
        ]
        res = subprocess.run(cmd, capture_output=True, text=True)
        if res.returncode != 0:
            raise RuntimeError(f"FFmpeg opus encoding failed for stem '{stem_id}': {res.stderr}")

        if not out_opus.exists() or out_opus.stat().st_size == 0:
            raise RuntimeError(f"Encoded Opus file is empty or missing: {out_opus}")

        opus_paths[stem_id] = out_opus

    total_opus_size = sum(p.stat().st_size for p in opus_paths.values())
    logger.info(f"Opus encoding complete. Total audio size: {total_opus_size / (1024*1024):.2f} MB.")
    return opus_paths, bitrate_kbps
