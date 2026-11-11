"""
Unit tests for Adaptive Opus Bitrate Calculation and Protection.
Verifies automatic step-down (160 -> 128 -> 96 -> 64 kbps) when package
size estimate exceeds 45 MB to comply with Supabase 50 MB upload limits.
Refs: PRD Section 5, 7; VL-019.
"""

import pytest

from pipeline.constants import MAX_PACKAGE_SIZE_BYTES
from pipeline.encode import calculate_adaptive_bitrate


def test_standard_length_song_keeps_160kbps():
    # 3.5 minutes (210s) 6-stem song -> ~25.7 MB <= 45 MB -> 160 kbps
    bitrate, est_bytes = calculate_adaptive_bitrate(duration_sec=210.0, num_stems=6)
    assert bitrate == 160
    assert est_bytes <= MAX_PACKAGE_SIZE_BYTES
    assert est_bytes < 30 * 1024 * 1024


def test_four_minutes_song_keeps_160kbps():
    # 4.6 minutes (277s, like Simple Plan) 6-stem -> ~33.7 MB <= 45 MB -> 160 kbps
    bitrate, est_bytes = calculate_adaptive_bitrate(duration_sec=277.0, num_stems=6)
    assert bitrate == 160
    assert est_bytes <= MAX_PACKAGE_SIZE_BYTES


def test_eight_minutes_song_steps_down_to_128kbps():
    # 8.0 minutes (480s) 6-stem:
    # At 160 kbps: 6 * 160k / 8 * 480 + 512KB = 58.1 MB > 45 MB (rejected)
    # At 128 kbps: 6 * 128k / 8 * 480 + 512KB = 46.59 MB <= 45 MB (~44.4 MB) -> accepted!
    bitrate, est_bytes = calculate_adaptive_bitrate(duration_sec=480.0, num_stems=6)
    assert bitrate == 128
    assert est_bytes <= MAX_PACKAGE_SIZE_BYTES


def test_ten_minutes_song_steps_down_to_96kbps():
    # 10.0 minutes (600s) 6-stem:
    # At 128 kbps: 6 * 128k / 8 * 600 + 512KB = 58.1 MB > 45 MB (rejected)
    # At 96 kbps: 6 * 96k / 8 * 600 + 512KB = 43.7 MB <= 45 MB -> accepted!
    bitrate, est_bytes = calculate_adaptive_bitrate(duration_sec=600.0, num_stems=6)
    assert bitrate == 96
    assert est_bytes <= MAX_PACKAGE_SIZE_BYTES


def test_four_stem_model_keeps_higher_bitrate_longer():
    # For htdemucs_ft (4 stems), an 8-minute song has only 4 audio streams:
    # At 160 kbps: 4 * 160k / 8 * 480 + 512KB = 38.9 MB <= 45 MB -> keeps 160 kbps!
    bitrate, est_bytes = calculate_adaptive_bitrate(duration_sec=480.0, num_stems=4)
    assert bitrate == 160
    assert est_bytes <= MAX_PACKAGE_SIZE_BYTES


def test_extreme_length_falls_back_to_lowest_tier():
    # 20 minutes (1200s) 6-stem: even 64 kbps is ~58 MB
    # Function safely returns lowest tier (64 kbps) without crashing
    bitrate, est_bytes = calculate_adaptive_bitrate(duration_sec=1200.0, num_stems=6)
    assert bitrate == 64
