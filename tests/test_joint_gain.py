"""
Unit tests for Single Joint Common Gain calculation.
Verifies distortion-free normalisation, preservation of relative level balance,
and 0 clipping on both individual stems and combined sum x_sum.
Refs: PRD Section 5, 7; VL-014.
"""

import numpy as np
import pytest

from pipeline.constants import TARGET_PEAK_NORM
from pipeline.separate import calculate_joint_gain


def test_joint_gain_attenuates_when_stem_clips():
    # Individual guitar stem exceeds 1.0 (peak = 1.40)
    stems = {
        "vocals": np.array([[0.2], [-0.2]], dtype=np.float32),
        "guitar": np.array([[1.40], [-1.40]], dtype=np.float32),
        "bass": np.array([[0.3], [-0.3]], dtype=np.float32),
    }
    g = calculate_joint_gain(stems, TARGET_PEAK_NORM)
    expected_g = TARGET_PEAK_NORM / 1.90  # sum peak = 0.2 + 1.4 + 0.3 = 1.90
    assert pytest.approx(g, rel=1e-4) == expected_g
    assert g < 1.0

    # Test that applying g results in 0 clipping
    sum_audio = sum(stems.values()) * g
    assert np.max(np.abs(sum_audio)) <= TARGET_PEAK_NORM + 1e-5
    for arr in stems.values():
        assert np.max(np.abs(arr * g)) <= TARGET_PEAK_NORM + 1e-5


def test_joint_gain_attenuates_when_sum_clips():
    # Individual stems all < 1.0 (peak = 0.60), but sum = 1.80 > 1.0
    stems = {
        "vocals": np.array([[0.60], [0.10]], dtype=np.float32),
        "drums": np.array([[0.60], [0.10]], dtype=np.float32),
        "bass": np.array([[0.60], [0.10]], dtype=np.float32),
    }
    g = calculate_joint_gain(stems, TARGET_PEAK_NORM)
    expected_g = TARGET_PEAK_NORM / 1.80
    assert pytest.approx(g, rel=1e-4) == expected_g

    # Verify no sample exceeds TARGET_PEAK_NORM
    sum_norm = sum(stems.values()) * g
    assert np.max(np.abs(sum_norm)) <= TARGET_PEAK_NORM
    assert int(np.sum(np.abs(sum_norm) > 1.0)) == 0


def test_joint_gain_leaves_quiet_audio_with_target_headroom():
    # Quiet audio: max stem = 0.40, sum = 0.70 < 1.0
    stems = {
        "vocals": np.array([[0.30], [-0.30]], dtype=np.float32),
        "drums": np.array([[0.40], [-0.40]], dtype=np.float32),
    }
    g = calculate_joint_gain(stems, TARGET_PEAK_NORM)
    # When all peaks are < 1.0, max_any = 1.0, so g = TARGET_PEAK_NORM / 1.0 = 0.994
    assert pytest.approx(g, rel=1e-4) == TARGET_PEAK_NORM


def test_joint_gain_preserves_exact_stem_ratios():
    # Relative ratio between guitar (0.8) and vocals (0.4) must be exactly 2.0 before and after
    stems = {
        "vocals": np.array([[0.4], [-0.4]], dtype=np.float32),
        "guitar": np.array([[0.8], [-0.8]], dtype=np.float32),
        "bass": np.array([[0.5], [-0.5]], dtype=np.float32),
    }
    g = calculate_joint_gain(stems, TARGET_PEAK_NORM)
    norm_vocals = stems["vocals"] * g
    norm_guitar = stems["guitar"] * g

    ratio_before = np.max(stems["guitar"]) / np.max(stems["vocals"])
    ratio_after = np.max(norm_guitar) / np.max(norm_vocals)
    assert pytest.approx(ratio_before, rel=1e-5) == ratio_after
