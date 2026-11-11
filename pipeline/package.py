"""
Package Assembler Module.
Builds meta.json, chords.json, lyrics.json, packages with Opus stems into .stempack.zip,
and validates the final package against schema_version "1.0.0".
"""

import datetime
import json
import logging
import uuid
import zipfile
from pathlib import Path
from typing import Dict, List, Optional

from pipeline.analyze import AnalysisResult
from pipeline.constants import (
    MODEL_REGISTRY,
    PIPELINE_VERSION,
    SCHEMA_VERSION,
    STEM_LABELS,
)
from pipeline.decode import AudioInfo
from pipeline.lyrics import LyricLine
from pipeline.validator import validate_stempack

logger = logging.getLogger(__name__)


def create_stempack(
    output_zip_path: Path,
    song_id: str,
    title: str,
    artist: str,
    source_filename: str,
    audio_info: AudioInfo,
    model_id: str,
    opus_paths: Dict[str, Path],
    bitrate_kbps: int,
    analysis: AnalysisResult,
    lyrics: List[LyricLine],
    language: str = "auto",
) -> Path:
    """
    Assemble the complete .stempack.zip archive.
    """
    output_zip_path = Path(output_zip_path).resolve()
    output_zip_path.parent.mkdir(parents=True, exist_ok=True)

    if model_id == "default":
        model_id = MODEL_REGISTRY["default"]
    model_spec = MODEL_REGISTRY[model_id]

    # 1. Build meta.json
    stems_meta = []
    for s_id in model_spec["stems"]:
        if s_id in opus_paths:
            stems_meta.append({
                "id": s_id,
                "file": f"stems/{s_id}.opus",
                "label": STEM_LABELS.get(s_id, s_id.capitalize()),
            })

    meta_dict = {
        "schema_version": SCHEMA_VERSION,
        "song_id": str(song_id),
        "title": title,
        "artist": artist,
        "source_filename": source_filename,
        "duration_sec": round(audio_info.duration_sec, 2),
        "sample_rate": audio_info.sample_rate,
        "bpm": analysis.bpm,
        "bpm_confidence": analysis.bpm_confidence,
        "key": analysis.key,
        "model": {
            "id": model_spec["id"],
            "name": model_spec["name"],
            "version": model_spec["version"],
        },
        "pipeline_version": PIPELINE_VERSION,
        "processed_at": datetime.datetime.now(datetime.timezone.utc).isoformat(),
        "language": language,
        "opus_bitrate_kbps": bitrate_kbps,
        "stems": stems_meta,
        "has_chords": len(analysis.chords) > 0,
        "has_lyrics": len(lyrics) > 0,
    }

    # 2. Build chords.json
    chords_dict = {
        "schema_version": SCHEMA_VERSION,
        "model": "btc_large_voca",
        "beats": analysis.beats,
        "segments": [seg.to_dict() for seg in analysis.chords],
    }

    # 3. Build lyrics.json
    lyrics_dict = {
        "schema_version": SCHEMA_VERSION,
        "language": language,
        "source": "openai/whisper-large-v3-turbo",
        "edited": False,
        "lines": [line.to_dict() for line in lyrics],
    }

    # 4. Write to zip archive
    logger.info(f"Writing package to {output_zip_path.name}...")
    with zipfile.ZipFile(output_zip_path, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        zf.writestr("meta.json", json.dumps(meta_dict, indent=2))
        zf.writestr("chords.json", json.dumps(chords_dict, indent=2))
        zf.writestr("lyrics.json", json.dumps(lyrics_dict, indent=2))

        for s_id, op_path in opus_paths.items():
            zf.write(str(op_path), arcname=f"stems/{s_id}.opus")

    # 5. Validate package contract
    val_res = validate_stempack(output_zip_path)
    if not val_res.valid:
        raise ValueError(f"Generated package failed validation: {val_res.summary()}")

    pkg_size_mb = output_zip_path.stat().st_size / (1024 * 1024)
    logger.info(f"Package successfully created: {output_zip_path.name} ({pkg_size_mb:.2f} MB, {val_res.summary()})")
    return output_zip_path
