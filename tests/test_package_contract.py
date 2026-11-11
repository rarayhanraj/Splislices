"""
Unit Tests for Splislices Package Contract and Validator.
Verifies schema_version 1.0.0 compliance, frozen chord qualities, and adaptive bitrate.
Refs: PRD Section 5, ADR 0004.
"""

import json
import zipfile
from pathlib import Path
import pytest

from pipeline.constants import (
    ADAPTIVE_BITRATE_TIERS,
    FROZEN_CHORD_QUALITIES,
    SCHEMA_VERSION,
    VALID_ROOTS,
)
from pipeline.encode import calculate_adaptive_bitrate
from pipeline.validator import validate_stempack


def test_synthetic_6stem_package_validity():
    """Verify that a standard 6-stem synthetic package passes validation."""
    pkg_path = Path("testdata/synthetic/synthetic_6stem.stempack.zip")
    assert pkg_path.exists(), "synthetic_6stem.stempack.zip not found"

    res = validate_stempack(pkg_path)
    assert res.valid is True, f"Validation failed: {res.errors}"
    assert len(res.errors) == 0


def test_synthetic_4stem_package_validity():
    """Verify that a 4-stem model (htdemucs_ft) synthetic package passes validation."""
    pkg_path = Path("testdata/synthetic/synthetic_4stem.stempack.zip")
    assert pkg_path.exists(), "synthetic_4stem.stempack.zip not found"

    res = validate_stempack(pkg_path)
    assert res.valid is True, f"Validation failed: {res.errors}"
    assert len(res.errors) == 0


def test_synthetic_corrupt_package_rejection():
    """Verify that a corrupted package (wrong schema_version) is rejected."""
    pkg_path = Path("testdata/synthetic/synthetic_corrupt.stempack.zip")
    assert pkg_path.exists(), "synthetic_corrupt.stempack.zip not found"

    res = validate_stempack(pkg_path)
    assert res.valid is False, "Corrupt package unexpectedly passed validation"
    assert any("schema_version" in err for err in res.errors)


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
