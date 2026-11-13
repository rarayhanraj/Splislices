"""
Splislices Pipeline Constants and Package Contract Specifications.
schema_version: "1.1.0"
pipeline_version: "1.2.0"
"""

SCHEMA_VERSION = "1.1.0"
SUPPORTED_SCHEMA_VERSIONS = ("1.0.0", SCHEMA_VERSION)
PIPELINE_VERSION = "1.2.0"
LYRIC_WORD_BOUNDARY_TOLERANCE_SEC = 0.01

# 15 frozen chord qualities from BTC Large Vocabulary checkpoint (ADR 0004)
FROZEN_CHORD_QUALITIES = [
    "maj",       # Triad mayor (e.g. C, Db, Eb)
    "min",       # Triad minor (e.g. Am, Bbm)
    "dim",       # Diminished triad
    "aug",       # Augmented triad
    "maj6",      # Major 6th
    "min6",      # Minor 6th
    "7",         # Dominant 7th
    "maj7",      # Major 7th
    "min7",      # Minor 7th
    "minmaj7",   # Minor-major 7th
    "dim7",      # Diminished 7th
    "hdim7",     # Half-diminished 7th (m7b5)
    "sus2",      # Suspended 2nd
    "sus4",      # Suspended 4th
    "none",      # Ketiadaan akord / hening / unknown (N, X)
]

VALID_ROOTS = [
    "C", "Db", "D", "Eb", "E", "F", "Gb", "G", "Ab", "A", "Bb", "B"
]

ENHARMONIC_FLAT_MAP = {
    "C#": "Db",
    "D#": "Eb",
    "F#": "Gb",
    "G#": "Ab",
    "A#": "Bb",
    "B#": "C",
    "Cb": "B",
    "E#": "F",
    "Fb": "E",
}

# Registry model pemisahan stem
MODEL_REGISTRY = {
    "default": "bs_roformer_sw",
    "bs_roformer_sw": {
        "id": "bs_roformer_sw",
        "name": "BS-RoFormer 6-Stem",
        "version": "1.0.0",
        "stems": ["vocals", "drums", "bass", "guitar", "piano", "other"],
        "num_stems": 6,
    },
    "htdemucs_6s": {
        "id": "htdemucs_6s",
        "name": "HTDemucs 6-Stem",
        "version": "4.0.1",
        "stems": ["vocals", "drums", "bass", "guitar", "piano", "other"],
        "num_stems": 6,
    },
    "htdemucs_ft": {
        "id": "htdemucs_ft",
        "name": "HTDemucs Fine-Tuned 4-Stem",
        "version": "4.0.1",
        "stems": ["vocals", "drums", "bass", "other"],
        "num_stems": 4,
    },
}

STEM_LABELS = {
    "vocals": "Vocals",
    "drums": "Drums",
    "bass": "Bass",
    "guitar": "Guitar",
    "piano": "Piano",
    "other": "Other",
}

DEFAULT_OPUS_BITRATE_KBPS = 160
MAX_PACKAGE_SIZE_BYTES = 45 * 1024 * 1024  # 45 MB (Supabase file limit is 50 MB)
ADAPTIVE_BITRATE_TIERS = [160, 128, 96, 64]
TARGET_PEAK_NORM = 0.994  # Single Joint Common Gain target peak
