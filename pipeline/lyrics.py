"""
Lyrics Transcription Module.
Uses openai/whisper-large-v3-turbo on isolated vocal stem with anti-hallucination controls.
"""

import logging
from dataclasses import dataclass
from pathlib import Path
from typing import List, Optional, Tuple

import numpy as np

try:
    import soundfile as sf
except ImportError:
    sf = None
from scipy.io import wavfile

from pipeline.constants import SCHEMA_VERSION

logger = logging.getLogger(__name__)


def _read_vocal_audio(path: Path) -> Tuple[np.ndarray, int]:
    if sf is not None:
        return sf.read(str(path), always_2d=True)
    sr, data = wavfile.read(str(path))
    if data.ndim == 1:
        data = data[:, None]
    if data.dtype == np.int16:
        data = data.astype(np.float32) / 32768.0
    return data, sr


@dataclass
class LyricLine:
    start_sec: float
    end_sec: float
    text: str

    def to_dict(self) -> dict:
        return {
            "start_sec": round(self.start_sec, 2),
            "end_sec": round(self.end_sec, 2),
            "text": self.text.strip(),
        }


def transcribe_lyrics(
    vocal_wav: Path,
    language: str = "auto",
    device: str = "cuda",
) -> List[LyricLine]:
    """
    Transcribe lyrics from the isolated vocal stem using Whisper Large-v3-Turbo FP16.
    Applies anti-hallucination settings:
    - condition_on_previous_text=False (prevents looping text)
    - temperature=0.0 (deterministic decoding)
    - silence/energy gating
    """
    vocal_wav = Path(vocal_wav).resolve()
    if not vocal_wav.exists():
        logger.warning(f"Vocal stem not found at {vocal_wav}, returning empty lyrics.")
        return []

    # Quick energy check on vocal stem
    vocal_audio, sr = _read_vocal_audio(vocal_wav)
    mono_audio = np.mean(vocal_audio, axis=1)
    rms = float(np.sqrt(np.mean(mono_audio ** 2)))
    if rms < 1e-4:
        logger.info("Vocal stem is completely silent; skipping transcription.")
        return []

    logger.info(f"Transcribing lyrics on vocal stem ({vocal_wav.name}, language={language}, device={device})...")

    try:
        import whisper
        import torch

        compute_type = "float16" if (device == "cuda" and torch.cuda.is_available()) else "float32"
        # Try loading large-v3-turbo, fallback to turbo
        model_name = "large-v3-turbo"
        logger.info(f"Loading Whisper {model_name} on {device} ({compute_type})...")
        model = whisper.load_model(model_name, device=device)

        lang_arg = None if language.lower() in ("auto", "") else language.lower()

        # Run transcription with robust anti-hallucination settings
        options = {
            "temperature": 0.0,
            "condition_on_previous_text": False,  # Crucial: prevents infinite hallucination loop
            "compression_ratio_threshold": 2.4,
            "logprob_threshold": -1.0,
            "no_speech_threshold": 0.6,
            "verbose": False,
        }
        if lang_arg:
            options["language"] = lang_arg

        result = model.transcribe(str(vocal_wav), **options)
        raw_segments = result.get("segments", [])
        detected_lang = result.get("language", language)
        logger.info(f"Whisper finished: {len(raw_segments)} segments detected (language={detected_lang}).")

        lines: List[LyricLine] = []
        for seg in raw_segments:
            txt = seg.get("text", "").strip()
            # Filter empty or junk repetitive tokens
            if not txt or len(txt) < 2:
                continue
            # Filter common whisper halluncinations like [Music] or (singing)
            if txt.startswith("[") and txt.endswith("]"):
                continue
            if txt.startswith("(") and txt.endswith(")"):
                continue

            lines.append(LyricLine(
                start_sec=float(seg.get("start", 0.0)),
                end_sec=float(seg.get("end", 0.0)),
                text=txt,
            ))

        return lines

    except Exception as e:
        logger.warning(f"Whisper transcription failed ({e}), returning empty lyrics list.")
        return []
