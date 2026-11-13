"""
Unit Tests for Splislices Package Contract and Validator.
Verifies compatibility, lyric word timing, frozen chord qualities, and adaptive bitrate.
Refs: PRD Section 5, ADR 0004 and ADR 0009.
"""

import json
import zipfile
import pytest

from pipeline.constants import (
    ADAPTIVE_BITRATE_TIERS,
    FROZEN_CHORD_QUALITIES,
    SCHEMA_VERSION,
    VALID_ROOTS,
)
from pipeline.encode import calculate_adaptive_bitrate
from pipeline.validator import validate_lyric_words, validate_stempack


@pytest.fixture(scope="module")
def packages(tmp_path_factory):
    from testdata.synthetic.generate_synthetic_stempack import create_synthetic_package

    directory = tmp_path_factory.mktemp("stempacks")
    return {
        "current": create_synthetic_package(directory / "current.zip"),
        "legacy": create_synthetic_package(directory / "legacy.zip", model_id="htdemucs_ft", schema_version="1.0.0"),
        "corrupt": create_synthetic_package(directory / "corrupt.zip", corrupt=True),
    }


def test_synthetic_6stem_package_validity(packages):
    """Verify that a standard 6-stem synthetic package passes validation."""
    pkg_path = packages["current"]
    with zipfile.ZipFile(pkg_path) as package:
        lyrics = json.loads(package.read("lyrics.json"))
    assert lyrics["schema_version"] == SCHEMA_VERSION == "1.1.0"
    assert all(line["words"] for line in lyrics["lines"])

    res = validate_stempack(pkg_path)
    assert res.valid is True, f"Validation failed: {res.errors}"
    assert len(res.errors) == 0


def test_synthetic_4stem_package_validity(packages):
    """Verify that a 4-stem model (htdemucs_ft) synthetic package passes validation."""
    pkg_path = packages["legacy"]
    with zipfile.ZipFile(pkg_path) as package:
        lyrics = json.loads(package.read("lyrics.json"))
    assert lyrics["schema_version"] == "1.0.0"
    assert all("words" not in line for line in lyrics["lines"])

    res = validate_stempack(pkg_path)
    assert res.valid is True, f"Validation failed: {res.errors}"
    assert len(res.errors) == 0


def test_synthetic_corrupt_package_rejection(packages):
    """Verify that a corrupted package (wrong schema_version) is rejected."""
    pkg_path = packages["corrupt"]

    res = validate_stempack(pkg_path)
    assert res.valid is False, "Corrupt package unexpectedly passed validation"
    assert any("schema_version" in err for err in res.errors)


@pytest.mark.parametrize(("update", "error"), [
    ({}, None),
    ({"start_sec": 0.9}, "overlaps"),
    ({"start_sec": 1.5, "end_sec": 1.5}, "positive duration"),
    ({"end_sec": 2.05}, "outside"),
    ({"end_sec": float("nan")}, "finite"),
    ({"text": " other!"}, "reconstruct"),
])
def test_word_timing_contract(update, error):
    line = {"text": "Hi there!", "start_sec": 0.5, "end_sec": 2.0, "words": [
        {"text": "Hi", "start_sec": 0.49, "end_sec": 1.0},
        {"text": " there!", "start_sec": 1.0, "end_sec": 2.0, **update},
    ]}
    errors = validate_lyric_words(line)
    if error is None:
        assert not errors
    else:
        assert any(error in message for message in errors), errors


def test_words_optional_and_checked_in_package(packages, tmp_path):
    with zipfile.ZipFile(packages["current"]) as package:
        package.extractall(tmp_path)
    path = tmp_path / "lyrics.json"
    lyrics = json.loads(path.read_text(encoding="utf-8"))
    lyrics["lines"][0].pop("words")
    path.write_text(json.dumps(lyrics), encoding="utf-8")
    assert validate_stempack(tmp_path).valid
    lyrics["lines"][1]["words"][0]["end_sec"] = 0
    path.write_text(json.dumps(lyrics), encoding="utf-8")
    assert any("positive duration" in error for error in validate_stempack(tmp_path).errors)
    lyrics["schema_version"] = "1.0.0"
    path.write_text(json.dumps(lyrics), encoding="utf-8")
    assert any("does not match" in error for error in validate_stempack(tmp_path).errors)


@pytest.mark.parametrize("valid_words", [True, False])
def test_whisper_uses_native_word_timestamp_lines(monkeypatch, tmp_path, valid_words):
    import sys
    from types import SimpleNamespace

    import numpy as np
    from pipeline import lyrics

    audio_file = tmp_path / "vocals.wav"
    audio_file.touch()
    monkeypatch.setattr(lyrics, "_read_vocal_audio", lambda _: (np.ones((100, 1)), 16000))
    options = {}

    class Model:
        def transcribe(self, audio, **kwargs):
            options.update(kwargs)
            words = [
                {"word": " Hello", "start": 1.2, "end": 1.5},
                {"word": " again!", "start": 1.5, "end": 3.0 if not valid_words else 1.8},
            ]
            return {"language": "en", "segments": [{
                "id": 1, "text": "Hello again!", "start": 1.1, "end": 1.9, "words": words,
            }]}

    fake_whisper = SimpleNamespace(load_model=lambda *args, **kwargs: Model(), load_audio=lambda _: object())
    monkeypatch.setitem(sys.modules, "whisper", fake_whisper)
    monkeypatch.setitem(sys.modules, "torch", SimpleNamespace(cuda=SimpleNamespace(is_available=lambda: False)))

    lines = lyrics.transcribe_lyrics(audio_file, language="en", device="cpu")

    assert options["word_timestamps"] is True
    assert len(lines) == 1
    assert (lines[0].start_sec, lines[0].end_sec) == (1.1, 1.9)
    assert (lines[0].words is not None) is valid_words


def test_frozen_chord_qualities_completeness():
    """Verify all 15 frozen qualities from BTC Large Vocabulary are present."""
    expected = {
        "maj", "min", "dim", "aug", "maj6", "min6", "7", "maj7",
        "min7", "minmaj7", "dim7", "hdim7", "sus2", "sus4", "none"
    }
    assert set(FROZEN_CHORD_QUALITIES) == expected
    assert "add9" not in FROZEN_CHORD_QUALITIES, "add9 must not be in BTC frozen qualities (ADR 0004)"


def test_adaptive_bitrate_scaling():
    """Verify adaptive bitrate logic steps down when estimated size > 45 MB."""
    # 3-minute song with 6 stems: 6 * 160kbps * 180s / 8 = 21.6 MB -> 160 kbps
    br_short, size_short = calculate_adaptive_bitrate(duration_sec=180.0, num_stems=6)
    assert br_short == 160
    assert size_short <= 45 * 1024 * 1024

    # 8-minute song with 6 stems at 160 kbps: 6 * 160 * 480 / 8 = 57.6 MB (> 45 MB)
    # At 128 kbps: 6 * 128 * 480 / 8 = 46.08 MB (> 45 MB)
    # At 96 kbps: 6 * 96 * 480 / 8 = 34.56 MB (<= 45 MB) -> should step down to 96 or 64
    br_long, size_long = calculate_adaptive_bitrate(duration_sec=480.0, num_stems=6)
    assert br_long <= 128
    assert size_long <= 45 * 1024 * 1024
