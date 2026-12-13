"""
Splislices Standalone Audio Processing Pipeline.
Processes input audio files into frozen .stempack.zip packages without any Kaggle or Supabase dependencies.
"""

import logging
import os
import shutil
import tempfile
import uuid
from pathlib import Path
from typing import Callable, Dict, Optional, Union

from pipeline.analyze import analyze_audio
from pipeline.constants import (
    DEFAULT_OPUS_BITRATE_KBPS,
    MODEL_REGISTRY,
    PIPELINE_VERSION,
    SCHEMA_VERSION,
)
from pipeline.decode import decode_to_wav, read_audio_tags
from pipeline.encode import encode_stems_to_opus
from pipeline.lyrics import transcribe_lyrics
from pipeline.package import create_stempack
from pipeline.separate import separate_stems
from pipeline.validator import ValidationResult, validate_stempack

__all__ = [
    "process",
    "validate_stempack",
    "ValidationResult",
    "SCHEMA_VERSION",
    "PIPELINE_VERSION",
    "MODEL_REGISTRY",
]

logger = logging.getLogger("splislices.pipeline")


def process(
    audio_path: Union[str, Path],
    options: Optional[dict] = None,
    progress_callback: Optional[Callable[[str, int], None]] = None,
    checkpoint: Optional[Callable[[str], None]] = None,
) -> Path:
    """
    Main pipeline entry point:
    process(audio_path, options) -> path to .stempack.zip

    options:
        song_id: str (UUID, optional)
        title: str (optional)
        artist: str (optional)
        model: 'default' | 'bs_roformer_sw' | 'htdemucs_6s' | 'htdemucs_ft'
        language: 'auto' | 'en' | 'id'
        bitrate_kbps: int (default 160)
        output_dir: Path (optional)
        device: 'cuda' | 'cpu'
        models_dir: Path (optional)
        keep_workdir: bool (default False)
    """
    options = options or {}
    audio_path = Path(audio_path).resolve()
    if not audio_path.exists():
        raise FileNotFoundError(f"Source audio file not found: {audio_path}")

    # Generate metadata
    song_id = options.get("song_id") or str(uuid.uuid4())
    tags = read_audio_tags(audio_path)
    title = (options.get("title") or "").strip() or tags.get("title") or audio_path.stem.replace("_", " ")
    artist = (options.get("artist") or "").strip() or tags.get("artist") or "Unknown Artist"
    model_id = options.get("model", "default")
    language = options.get("language", "auto")
    base_bitrate = int(options.get("bitrate_kbps", DEFAULT_OPUS_BITRATE_KBPS))
    device = options.get("device", "cuda")
    models_dir = Path(options["models_dir"]) if "models_dir" in options else None

    # Working and output directory
    final_out_dir = Path(options.get("output_dir", audio_path.parent)).resolve()
    final_out_dir.mkdir(parents=True, exist_ok=True)
    stempack_zip_path = final_out_dir / f"{song_id}.stempack.zip"

    work_dir = Path(tempfile.mkdtemp(prefix=f"splislices_{song_id[:8]}_"))
    logger.info(f"Pipeline processing started for '{audio_path.name}' (song_id={song_id}) in {work_dir}")

    def report(stage: str, prog: int):
        logger.info(f"[{prog}%] Stage: {stage}")
        if progress_callback:
            try:
                progress_callback(stage, prog)
            except Exception as e:
                logger.warning(f"Progress callback error: {e}")

    # Unlike best-effort progress, a checkpoint may abort processing.
    check = checkpoint or (lambda _stage: None)
    try:
        # Step 1: Decode to WAV
        report("decoding", 10)
        decoded_wav = work_dir / "input_stereo.wav"
        decoded_wav, audio_info = decode_to_wav(audio_path, decoded_wav)

        # Step 2: Separate Stems
        report("separating", 40)
        stems_dir = work_dir / "stems_wav"
        stems_wav_paths, sep_metrics = separate_stems(
            input_wav=decoded_wav,
            output_dir=stems_dir,
            model_id=model_id,
            device=device,
            models_dir=models_dir,
            use_residual_other=True,
            apply_joint_gain=True,
        )

        check("separation")

        # Step 3: Analyze BPM, Beats, Key, and Chords
        report("chords", 65)
        analysis_dir = work_dir / "analysis"
        analysis = analyze_audio(
            stems_paths=stems_wav_paths,
            original_wav=decoded_wav,
            output_dir=analysis_dir,
            device=device,
        )

        check("chords")

        # Step 4: Transcribe Lyrics
        report("lyrics", 80)
        vocal_wav = stems_wav_paths.get("vocals", decoded_wav)
        lyrics = transcribe_lyrics(
            vocal_wav=vocal_wav,
            language=language,
            device=device,
        )

        check("lyrics")

        # Step 5: Encode Stems to Opus (with adaptive bitrate protection)
        report("encoding", 92)
        opus_dir = work_dir / "stems_opus"
        opus_paths, actual_bitrate = encode_stems_to_opus(
            stems_wav_paths=stems_wav_paths,
            output_stems_dir=opus_dir,
            duration_sec=audio_info.duration_sec,
            requested_bitrate_kbps=base_bitrate,
        )

        check("encoding")

        # Step 6: Assemble Package and Validate
        report("packaging", 98)
        pkg_path = create_stempack(
            output_zip_path=stempack_zip_path,
            song_id=song_id,
            title=title,
            artist=artist,
            source_filename=audio_path.name,
            audio_info=audio_info,
            model_id=model_id,
            opus_paths=opus_paths,
            bitrate_kbps=actual_bitrate,
            analysis=analysis,
            lyrics=lyrics,
            language=language,
        )

        report("done", 100)
        logger.info(f"Pipeline finished successfully -> {pkg_path}")
        return pkg_path

    finally:
        if not options.get("keep_workdir", False):
            shutil.rmtree(work_dir, ignore_errors=True)
