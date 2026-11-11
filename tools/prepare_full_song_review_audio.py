"""
Prepare full-song audio stems (WAV 16-bit PCM & Opus) from Tahap 2 production packages
for the local review dashboard so all 3 songs can be played in full length.
"""

import json
import zipfile
from pathlib import Path
import numpy as np
import soundfile as sf

DOWNLOADS_DIR = Path("testdata/local/downloads")
SAMPLES_DIR = Path("testdata/local/samples")

SONGS = {
    "ku_bukan_mesin_lotremu": {
        "zip_file": DOWNLOADS_DIR / "72cb527f-5ff5-4480-b8c2-684bc57f5d37.stempack.zip",
        "has_piano": True,
        "has_guitar": True,
    },
    "perfect": {
        "zip_file": DOWNLOADS_DIR / "98401119-43db-453a-9bf6-e19aa389971e.stempack.zip",
        "has_piano": True,
        "has_guitar": True,
    },
    "one_of_my_lies": {
        "zip_file": DOWNLOADS_DIR / "a45db0e1-d37f-403a-a4d7-8a18cec6f1b6.stempack.zip",
        "has_piano": True,
        "has_guitar": True,
    },
}

def process_song(slug: str, cfg: dict):
    zip_path = cfg["zip_file"]
    if not zip_path.exists():
        print(f"Skipping {slug}, {zip_path} not found.")
        return

    print(f"\nProcessing full-song audio for {slug} from {zip_path.name}...")
    full_wav_dir = SAMPLES_DIR / slug / "full_song"
    opus_dir = SAMPLES_DIR / slug / "opus_160k"
    full_wav_dir.mkdir(parents=True, exist_ok=True)
    opus_dir.mkdir(parents=True, exist_ok=True)

    stems_audio = {}
    sample_rate = 48000

    with zipfile.ZipFile(zip_path, "r") as zf:
        meta = json.loads(zf.read("meta.json"))
        for s in meta.get("stems", []):
            stem_id = s["id"]
            stem_file = s["file"]
            raw_opus = zf.read(stem_file)
            
            # Save raw opus to opus_160k directory
            dest_opus = opus_dir / f"{stem_id}.opus"
            with open(dest_opus, "wb") as f:
                f.write(raw_opus)
            
            # Read audio via soundfile
            # Temporary write to read
            tmp_opus = full_wav_dir / f"_temp_{stem_id}.opus"
            with open(tmp_opus, "wb") as f:
                f.write(raw_opus)
            
            arr, sr = sf.read(str(tmp_opus), always_2d=True)
            stems_audio[stem_id] = arr
            sample_rate = sr
            tmp_opus.unlink(missing_ok=True)

    # Compute combinations
    min_len = min(len(a) for a in stems_audio.values())
    trimmed = {k: v[:min_len] for k, v in stems_audio.items()}
    
    full_mix = sum(trimmed.values())
    
    # Save Full Mix
    sf.write(str(full_wav_dir / "asli.wav"), full_mix, sample_rate, subtype="PCM_16")
    
    # Save stems
    if "vocals" in trimmed:
        sf.write(str(full_wav_dir / "vokal_saja.wav"), trimmed["vocals"], sample_rate, subtype="PCM_16")
        sf.write(str(full_wav_dir / "vocals.wav"), trimmed["vocals"], sample_rate, subtype="PCM_16")
        backing = full_mix - trimmed["vocals"]
        sf.write(str(full_wav_dir / "tanpa_vokal.wav"), backing, sample_rate, subtype="PCM_16")
    
    if "guitar" in trimmed:
        sf.write(str(full_wav_dir / "gitar_saja.wav"), trimmed["guitar"], sample_rate, subtype="PCM_16")
        sf.write(str(full_wav_dir / "guitar.wav"), trimmed["guitar"], sample_rate, subtype="PCM_16")
        no_git = full_mix - trimmed["guitar"]
        sf.write(str(full_wav_dir / "tanpa_gitar.wav"), no_git, sample_rate, subtype="PCM_16")
        
    for sid in ["bass", "drums", "piano", "other"]:
        if sid in trimmed:
            sf.write(str(full_wav_dir / f"{sid}.wav"), trimmed[sid], sample_rate, subtype="PCM_16")
            if sid == "other":
                sf.write(str(full_wav_dir / "other_sisa.wav"), trimmed[sid], sample_rate, subtype="PCM_16")

    # Also generate full mix opus in opus_160k
    # We can write asli.opus as a copy of vocals or if needed
    print(f"Successfully generated {len(list(full_wav_dir.glob('*.wav')))} full-song WAV stems in {full_wav_dir}!")
    print(f"Duration: {min_len / sample_rate:.1f}s (~{min_len / sample_rate / 60:.1f} min).")

def main():
    for slug, cfg in SONGS.items():
        process_song(slug, cfg)
    print("\nAll full-song audio stems successfully prepared!")

if __name__ == "__main__":
    main()
