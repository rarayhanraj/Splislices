"""
Audio Decoding Module using FFmpeg.
Decodes arbitrary audio/video formats to standard 44.1kHz stereo WAV.
"""

import json
import logging
import subprocess
from dataclasses import dataclass
from pathlib import Path
from typing import Optional, Tuple

logger = logging.getLogger(__name__)


@dataclass
class AudioInfo:
    duration_sec: float
    sample_rate: int
    channels: int
    format_name: str


def read_audio_tags(file_path: Path) -> dict[str, str]:
    """Read embedded title and artist before converting the source to WAV."""
    try:
        result = subprocess.run(
            ["ffprobe", "-v", "error", "-select_streams", "a:0", "-show_entries",
             "format_tags:stream_tags", "-of", "json", str(file_path)],
            capture_output=True, text=True, check=True, timeout=15,
        )
        metadata = json.loads(result.stdout)
        tags = {}
        for container in [*metadata.get("streams", []), metadata.get("format", {})]:
            for key, value in container.get("tags", {}).items():
                name = key.casefold()
                if name in ("title", "artist") and isinstance(value, str) and value.strip():
                    parts = [part.strip() for part in value.split(",")]
                    tags[name] = parts[0] if all(part == parts[0] for part in parts) else value.strip()
        return tags
    except (OSError, subprocess.SubprocessError, ValueError) as error:
        logger.warning("Could not read source tags: %s", error)
        return {}


def get_audio_info(file_path: Path) -> AudioInfo:
    """Retrieve audio metadata using ffprobe."""
    cmd = [
        "ffprobe",
        "-v", "error",
        "-show_entries", "format=duration,format_name:stream=sample_rate,channels",
        "-of", "json",
        str(file_path),
    ]
    try:
        res = subprocess.run(cmd, capture_output=True, text=True, check=True)
        data = json.loads(res.stdout)
        fmt = data.get("format", {})
        streams = data.get("streams", [{}])
        stream = streams[0] if streams else {}

        duration = float(fmt.get("duration", 0.0))
        sample_rate = int(stream.get("sample_rate", 44100))
        channels = int(stream.get("channels", 2))
        format_name = fmt.get("format_name", "unknown")

        return AudioInfo(
            duration_sec=duration,
            sample_rate=sample_rate,
            channels=channels,
            format_name=format_name,
        )
    except Exception as e:
        logger.warning(f"ffprobe failed for {file_path}, falling back to default info: {e}")
        return AudioInfo(
            duration_sec=0.0,
            sample_rate=44100,
            channels=2,
            format_name="unknown",
        )


def decode_to_wav(
    input_path: Path,
    output_wav_path: Path,
    target_sr: int = 44100,
) -> Tuple[Path, AudioInfo]:
    """
    Decode input file to a 16-bit or 32-bit float stereo WAV at target_sr.
    Works for MP3, MP4/M4A, WAV, FLAC, AIFF, OGG.
    """
    input_path = Path(input_path).resolve()
    output_wav_path = Path(output_wav_path).resolve()
    output_wav_path.parent.mkdir(parents=True, exist_ok=True)

    if not input_path.exists():
        raise FileNotFoundError(f"Input audio file not found: {input_path}")

    logger.info(f"Decoding {input_path.name} to {output_wav_path.name} (sr={target_sr}, stereo)...")

    cmd = [
        "ffmpeg",
        "-y",
        "-i", str(input_path),
        "-vn",  # Discard video if input is MP4
        "-ar", str(target_sr),
        "-ac", "2",
        "-c:a", "pcm_s16le",
        str(output_wav_path),
    ]

    res = subprocess.run(cmd, capture_output=True, text=True)
    if res.returncode != 0:
        raise RuntimeError(f"FFmpeg decode failed with exit code {res.returncode}: {res.stderr}")

    info = get_audio_info(output_wav_path)
    logger.info(f"Decoded: duration={info.duration_sec:.2f}s, sr={info.sample_rate}, channels={info.channels}")
    return output_wav_path, info
