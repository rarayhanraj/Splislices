"""
Script to generate valid synthetic test packages in testdata/synthetic/.
Generates synthetic Opus stems, meta.json, chords.json, and lyrics.json.
Used for contract testing without requiring real copyrighted songs.
"""

import datetime
import json
import os
import shutil
import subprocess
import tempfile
import uuid
import sys
import zipfile
from pathlib import Path
import numpy as np

# Ensure root workspace directory is in sys.path
sys.path.insert(0, str(Path(__file__).resolve().parent.parent.parent))

try:
    import soundfile as sf
except ImportError:
    sf = None
from scipy.io import wavfile

from pipeline.constants import PIPELINE_VERSION, SCHEMA_VERSION


def generate_synthetic_audio(duration_sec: float = 4.0, sr: int = 44100) -> dict:
    """Generate synthetic audio arrays for stems."""
    t = np.linspace(0, duration_sec, int(sr * duration_sec), endpoint=False)
    stems = {
        "vocals": 0.3 * np.sin(2 * np.pi * 440 * t)[:, None] * np.ones((1, 2)),
        "drums": 0.4 * (np.random.rand(len(t), 2) * 2 - 1) * np.exp(-10 * (t % 0.5))[:, None],
        "bass": 0.5 * np.sin(2 * np.pi * 110 * t)[:, None] * np.ones((1, 2)),
        "guitar": 0.3 * np.sin(2 * np.pi * 330 * t)[:, None] * np.ones((1, 2)),
        "piano": 0.25 * np.sin(2 * np.pi * 523 * t)[:, None] * np.ones((1, 2)),
        "other": 0.1 * np.sin(2 * np.pi * 880 * t)[:, None] * np.ones((1, 2)),
    }
    return stems, sr


def create_synthetic_package(
    output_zip_path: Path,
    model_id: str = "bs_roformer_sw",
    duration_sec: float = 4.0,
    corrupt: bool = False,
    schema_version: str = SCHEMA_VERSION,
) -> Path:
    """Create a synthetic .stempack.zip."""
    from pipeline.encode import calculate_adaptive_bitrate

    output_zip_path = Path(output_zip_path).resolve()
    output_zip_path.parent.mkdir(parents=True, exist_ok=True)

    stems_dict, sr = generate_synthetic_audio(duration_sec, 44100)
    song_id = str(uuid.uuid4())

    is_4stem = (model_id == "htdemucs_ft")
    active_stems = ["vocals", "drums", "bass", "other"] if is_4stem else [
        "vocals", "drums", "bass", "guitar", "piano", "other"
    ]
    num_stems = len(active_stems)
    actual_bitrate, _ = calculate_adaptive_bitrate(duration_sec, num_stems)

    with tempfile.TemporaryDirectory() as tmp_dir:
        tmp_path = Path(tmp_dir)
        opus_dir = tmp_path / "stems"
        opus_dir.mkdir()

        # Check if ffmpeg is available
        has_ffmpeg = shutil.which("ffmpeg") is not None

        # Encode stems to Opus (via ffmpeg if available, or synthetic Ogg Opus packets)
        for s_name in active_stems:
            wav_file = tmp_path / f"{s_name}.wav"
            opus_file = opus_dir / f"{s_name}.opus"
            audio_data = stems_dict[s_name]

            if has_ffmpeg:
                if sf is not None:
                    sf.write(str(wav_file), audio_data, sr, subtype="PCM_16")
                else:
                    int16_data = np.clip(audio_data * 32767, -32768, 32767).astype(np.int16)
                    wavfile.write(str(wav_file), sr, int16_data)

                cmd = [
                    "ffmpeg", "-y",
                    "-i", str(wav_file),
                    "-c:a", "libopus",
                    "-b:a", "160k",
                    str(opus_file),
                ]
                subprocess.run(cmd, capture_output=True, check=True)
            else:
                # Minimal mock Opus container for contract testing without ffmpeg
                mock_opus = b"OggS\x00\x02\x00\x00\x00\x00\x00\x00\x00\x00\x01\x00\x00\x00\x00\x00\x00\x00\x00\x00\x01\x13OpusHead\x01\x02\x00\x00\x80\xbb\x00\x00\x00\x00\x00" + (b"\x00" * 1024)
                with open(opus_file, "wb") as f:
                    f.write(mock_opus)

        # Build meta.json
        meta = {
            "schema_version": schema_version if not corrupt else "0.9.0",
            "song_id": song_id,
            "title": "Synthetic Test Song",
            "artist": "Synthesizer Bot",
            "source_filename": "synthetic_test.wav",
            "duration_sec": duration_sec,
            "sample_rate": sr,
            "bpm": 120.0,
            "bpm_confidence": 0.95,
            "key": "C",
            "model": {
                "id": model_id,
                "name": "BS-RoFormer 6-Stem" if not is_4stem else "HTDemucs Fine-Tuned 4-Stem",
                "version": "1.0.0",
            },
            "pipeline_version": "1.0.0" if schema_version == "1.0.0" else PIPELINE_VERSION,
            "processed_at": datetime.datetime.now(datetime.timezone.utc).isoformat(),
            "language": "en",
            "opus_bitrate_kbps": actual_bitrate,
            "stems": [
                {"id": s, "file": f"stems/{s}.opus", "label": s.capitalize()}
                for s in active_stems
            ],
            "has_chords": True,
            "has_lyrics": True,
        }

        # Build chords.json
        chords = {
            "schema_version": schema_version,
            "model": "btc_large_voca",
            "beats": [0.0, 0.5, 1.0, 1.5, 2.0, 2.5, 3.0, 3.5],
            "segments": [
                {
                    "start_sec": 0.0,
                    "end_sec": 2.0,
                    "root": "C",
                    "quality": "maj",
                    "bass": None,
                    "confidence": 0.95,
                },
                {
                    "start_sec": 2.0,
                    "end_sec": duration_sec,
                    "root": "A",
                    "quality": "min",
                    "bass": None,
                    "confidence": 0.92,
                },
            ],
        }

        # Build lyrics.json
        lyrics = {
            "schema_version": schema_version,
            "language": "en",
            "source": "openai/whisper-large-v3-turbo",
            "edited": False,
            "lines": [
                {"start_sec": 0.5, "end_sec": 2.0, "text": "This is a synthetic song line one."},
                {"start_sec": 2.2, "end_sec": 3.8, "text": "This is a synthetic song line two."},
            ],
        }
        if schema_version == SCHEMA_VERSION:
            for line in lyrics["lines"]:
                words = line["text"].split()
                start, end = line["start_sec"], line["end_sec"]
                edges = [round(start + (end - start) * i / len(words), 2) for i in range(len(words) + 1)]
                line["words"] = [
                    {"text": (" " if i else "") + word, "start_sec": edges[i], "end_sec": edges[i + 1]}
                    for i, word in enumerate(words)
                ]

        with zipfile.ZipFile(output_zip_path, "w", compression=zipfile.ZIP_DEFLATED) as zf:
            zf.writestr("meta.json", json.dumps(meta, indent=2))
            zf.writestr("chords.json", json.dumps(chords, indent=2))
            zf.writestr("lyrics.json", json.dumps(lyrics, indent=2))
            for op in opus_dir.glob("*.opus"):
                zf.write(str(op), arcname=f"stems/{op.name}")

    print(f"Created synthetic package at: {output_zip_path}")
    return output_zip_path


if __name__ == "__main__":
    out_dir = Path("testdata/synthetic")
    create_synthetic_package(out_dir / "synthetic_6stem.stempack.zip", model_id="bs_roformer_sw")
    create_synthetic_package(out_dir / "synthetic_4stem.stempack.zip", model_id="htdemucs_ft", schema_version="1.0.0")
    create_synthetic_package(out_dir / "synthetic_corrupt.stempack.zip", corrupt=True)
