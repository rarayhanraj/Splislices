"""
Splislices Package Validator.
Validates .stempack.zip packages against schema versions 1.0.0 and 1.1.0.
"""

import json
import math
import uuid
import zipfile
from dataclasses import dataclass, field
from pathlib import Path
from typing import List, Union

from pipeline.constants import (
    ADAPTIVE_BITRATE_TIERS,
    FROZEN_CHORD_QUALITIES,
    LYRIC_WORD_BOUNDARY_TOLERANCE_SEC,
    MODEL_REGISTRY,
    SCHEMA_VERSION,
    SUPPORTED_SCHEMA_VERSIONS,
    VALID_ROOTS,
)


@dataclass
class ValidationResult:
    valid: bool
    errors: List[str] = field(default_factory=list)
    warnings: List[str] = field(default_factory=list)

    def __bool__(self) -> bool:
        return self.valid

    def summary(self) -> str:
        if self.valid:
            warn_str = f" ({len(self.warnings)} warnings)" if self.warnings else ""
            return f"VALID{warn_str}"
        return f"INVALID: {len(self.errors)} errors: " + "; ".join(self.errors)


def validate_stempack(package_path: Union[str, Path]) -> ValidationResult:
    """Validate a .stempack.zip file or an unzipped directory against the frozen schema."""
    path = Path(package_path)
    if not path.exists():
        return ValidationResult(valid=False, errors=[f"Package path does not exist: {path}"])

    if path.is_file():
        if not zipfile.is_zipfile(path):
            return ValidationResult(valid=False, errors=[f"File is not a valid zip archive: {path}"])
        return _validate_zip(path)
    elif path.is_dir():
        return _validate_directory(path)
    else:
        return ValidationResult(valid=False, errors=[f"Unknown path type: {path}"])


def _validate_schema_versions(documents: dict, errors: List[str]) -> None:
    expected = documents.get("meta.json", {}).get("schema_version")
    for filename, document in documents.items():
        version = document.get("schema_version")
        if version not in SUPPORTED_SCHEMA_VERSIONS:
            errors.append(f"{filename} schema_version {version!r} is unsupported")
        elif "meta.json" in documents and version != expected:
            errors.append(f"{filename} schema_version {version!r} does not match meta.json ({expected!r})")


def _validate_zip(zip_path: Path) -> ValidationResult:
    errors: List[str] = []
    warnings: List[str] = []
    documents = {}

    try:
        with zipfile.ZipFile(zip_path, "r") as zf:
            file_names = set(zf.namelist())

            # 1. Required files
            for req in ["meta.json", "chords.json", "lyrics.json"]:
                if req not in file_names:
                    errors.append(f"Missing required file: {req}")

            if "meta.json" in file_names:
                try:
                    meta = json.loads(zf.read("meta.json").decode("utf-8"))
                    if isinstance(meta, dict):
                        documents["meta.json"] = meta
                    _validate_meta(meta, file_names, errors, warnings)
                except Exception as e:
                    errors.append(f"Failed to parse meta.json: {e}")

            if "chords.json" in file_names:
                try:
                    chords = json.loads(zf.read("chords.json").decode("utf-8"))
                    if isinstance(chords, dict):
                        documents["chords.json"] = chords
                    _validate_chords(chords, errors, warnings)
                except Exception as e:
                    errors.append(f"Failed to parse chords.json: {e}")

            if "lyrics.json" in file_names:
                try:
                    lyrics = json.loads(zf.read("lyrics.json").decode("utf-8"))
                    if isinstance(lyrics, dict):
                        documents["lyrics.json"] = lyrics
                    _validate_lyrics(lyrics, errors, warnings)
                except Exception as e:
                    errors.append(f"Failed to parse lyrics.json: {e}")

    except Exception as e:
        errors.append(f"Error inspecting zip file: {e}")

    _validate_schema_versions(documents, errors)
    return ValidationResult(valid=(len(errors) == 0), errors=errors, warnings=warnings)


def _validate_directory(dir_path: Path) -> ValidationResult:
    errors: List[str] = []
    warnings: List[str] = []
    documents = {}

    file_names = set(
        p.relative_to(dir_path).as_posix()
        for p in dir_path.rglob("*")
        if p.is_file()
    )

    for req in ["meta.json", "chords.json", "lyrics.json"]:
        if req not in file_names:
            errors.append(f"Missing required file: {req}")

    if "meta.json" in file_names:
        try:
            with open(dir_path / "meta.json", "r", encoding="utf-8") as f:
                meta = json.load(f)
            if isinstance(meta, dict):
                documents["meta.json"] = meta
            _validate_meta(meta, file_names, errors, warnings)
        except Exception as e:
            errors.append(f"Failed to parse meta.json: {e}")

    if "chords.json" in file_names:
        try:
            with open(dir_path / "chords.json", "r", encoding="utf-8") as f:
                chords = json.load(f)
            if isinstance(chords, dict):
                documents["chords.json"] = chords
            _validate_chords(chords, errors, warnings)
        except Exception as e:
            errors.append(f"Failed to parse chords.json: {e}")

    if "lyrics.json" in file_names:
        try:
            with open(dir_path / "lyrics.json", "r", encoding="utf-8") as f:
                lyrics = json.load(f)
            if isinstance(lyrics, dict):
                documents["lyrics.json"] = lyrics
            _validate_lyrics(lyrics, errors, warnings)
        except Exception as e:
            errors.append(f"Failed to parse lyrics.json: {e}")

    _validate_schema_versions(documents, errors)
    return ValidationResult(valid=(len(errors) == 0), errors=errors, warnings=warnings)


def _validate_meta(meta: dict, file_names: set, errors: List[str], warnings: List[str]) -> None:
    # UUID
    song_id = meta.get("song_id")
    try:
        uuid.UUID(str(song_id))
    except (ValueError, TypeError):
        errors.append(f"meta.json song_id is not a valid UUID: {song_id}")

    # Mandatory string fields
    for s_field in ["title", "artist", "source_filename", "pipeline_version", "processed_at", "language"]:
        if not meta.get(s_field) or not isinstance(meta.get(s_field), str):
            errors.append(f"meta.json missing or invalid string field: {s_field}")

    # Numeric fields
    duration = meta.get("duration_sec")
    if duration is None or not isinstance(duration, (int, float)) or duration <= 0:
        errors.append(f"meta.json duration_sec must be positive float/int, got: {duration}")

    sr = meta.get("sample_rate")
    if sr is None or not isinstance(sr, int) or sr <= 0:
        errors.append(f"meta.json sample_rate must be positive int, got: {sr}")

    bpm = meta.get("bpm")
    if bpm is None or not isinstance(bpm, (int, float)) or bpm <= 0:
        errors.append(f"meta.json bpm must be positive float/int, got: {bpm}")

    # Model definition
    model_obj = meta.get("model")
    if not isinstance(model_obj, dict) or "id" not in model_obj:
        errors.append(f"meta.json model must be an object with an 'id' field, got: {model_obj}")
    else:
        model_id = model_obj["id"]
        valid_model_ids = {"bs_roformer_sw", "htdemucs_6s", "htdemucs_ft"}
        if model_id not in valid_model_ids:
            errors.append(f"meta.json model.id '{model_id}' not in supported models: {valid_model_ids}")

        expected_stems = MODEL_REGISTRY[model_id]["stems"]
        stems_list = meta.get("stems", [])
        if not isinstance(stems_list, list):
            errors.append("meta.json stems must be an array of stem objects")
        else:
            found_stem_ids = [s.get("id") for s in stems_list if isinstance(s, dict)]
            if found_stem_ids != expected_stems:
                errors.append(f"meta.json stems ids {found_stem_ids} do not match model '{model_id}' expected {expected_stems}")

            for stem in stems_list:
                file_rel = stem.get("file")
                if not file_rel or file_rel not in file_names:
                    errors.append(f"Stem file '{file_rel}' declared in meta.json not found in package")
                elif not file_rel.endswith(".opus"):
                    errors.append(f"Stem file '{file_rel}' must have .opus extension")

    # Bitrate
    bitrate = meta.get("opus_bitrate_kbps")
    if bitrate not in ADAPTIVE_BITRATE_TIERS:
        warnings.append(f"meta.json opus_bitrate_kbps {bitrate} is outside standard tiers {ADAPTIVE_BITRATE_TIERS}")


def _validate_chords(chords: dict, errors: List[str], warnings: List[str]) -> None:
    if not chords.get("model"):
        errors.append("chords.json missing model name")

    beats = chords.get("beats")
    if not isinstance(beats, list):
        errors.append("chords.json beats must be a list of float timestamps")

    segments = chords.get("segments")
    if not isinstance(segments, list):
        errors.append("chords.json segments must be a list of segment objects")
        return

    frozen_set = set(FROZEN_CHORD_QUALITIES)
    valid_roots_set = set(VALID_ROOTS)

    last_end = 0.0
    for idx, seg in enumerate(segments):
        if not isinstance(seg, dict):
            errors.append(f"chords.json segment [{idx}] is not an object")
            continue

        start = seg.get("start_sec")
        end = seg.get("end_sec")
        root = seg.get("root")
        quality = seg.get("quality")
        bass = seg.get("bass")
        conf = seg.get("confidence")

        if start is None or end is None or start < 0 or end < start:
            errors.append(f"chords.json segment [{idx}] has invalid timing: start={start}, end={end}")

        if quality not in frozen_set:
            errors.append(f"chords.json segment [{idx}] has unknown quality '{quality}'; must be in {FROZEN_CHORD_QUALITIES}")

        if quality != "none":
            if root not in valid_roots_set:
                errors.append(f"chords.json segment [{idx}] has invalid root '{root}'; must be in {VALID_ROOTS}")
        else:
            if root is not None:
                warnings.append(f"chords.json segment [{idx}] has quality 'none' but non-null root: '{root}'")

        if bass is not None:
            warnings.append(f"chords.json segment [{idx}] has non-null bass '{bass}' (BTC does not predict separate slash bass)")

        if conf is None or not (0.0 <= conf <= 1.0):
            errors.append(f"chords.json segment [{idx}] confidence must be in [0.0, 1.0], got {conf}")


def _is_time(value) -> bool:
    return type(value) in (int, float) and math.isfinite(value) and value >= 0


def validate_lyric_words(line: dict) -> List[str]:
    words = line["words"]
    if not isinstance(words, list) or not words:
        return ["words must be a nonempty array"]
    if not _is_time(line["start_sec"]) or not _is_time(line["end_sec"]) or not isinstance(line["text"], str):
        return ["words require valid line timing and text"]

    tolerance = LYRIC_WORD_BOUNDARY_TOLERANCE_SEC
    previous_end = 0.0
    word_texts = []
    errors = []
    for index, word in enumerate(words):
        if not isinstance(word, dict):
            errors.append(f"word [{index}] must be an object")
            continue
        text = word.get("text")
        start, end = word.get("start_sec"), word.get("end_sec")
        if not isinstance(text, str) or not text.strip():
            errors.append(f"word [{index}] must have nonempty text")
        else:
            word_texts.append(text)
        if not _is_time(start) or not _is_time(end) or end <= start:
            errors.append(f"word [{index}] must have finite, positive duration")
            continue
        if start < previous_end:
            errors.append(f"word [{index}] overlaps or is out of order")
        if start < line["start_sec"] - tolerance or end > line["end_sec"] + tolerance:
            errors.append(f"word [{index}] is outside its line")
        previous_end = end
    # Whisper keeps leading spaces on tokens so even punctuation can be rejoined exactly.
    if "".join(word_texts).strip() != line["text"]:
        errors.append("words do not reconstruct line text")
    return errors


def _validate_lyrics(lyrics: dict, errors: List[str], warnings: List[str]) -> None:

    if not lyrics.get("source"):
        errors.append("lyrics.json missing source model name")

    lines = lyrics.get("lines")
    if not isinstance(lines, list):
        errors.append("lyrics.json lines must be an array of line objects")
        return

    for idx, line in enumerate(lines):
        if not isinstance(line, dict):
            errors.append(f"lyrics.json line [{idx}] is not an object")
            continue
        start = line.get("start_sec")
        end = line.get("end_sec")
        text = line.get("text")

        if not _is_time(start) or not _is_time(end) or end < start:
            errors.append(f"lyrics.json line [{idx}] has invalid timing: start={start}, end={end}")
        if not isinstance(text, str):
            errors.append(f"lyrics.json line [{idx}] text must be string")
        if "words" in line:
            if lyrics.get("schema_version") != SCHEMA_VERSION:
                errors.append(f"lyrics.json line [{idx}] words require schema_version {SCHEMA_VERSION}")
            else:
                errors.extend(
                    f"lyrics.json line [{idx}]: {error}"
                    for error in validate_lyric_words({"start_sec": start, "end_sec": end, "text": text, "words": line["words"]})
                )
