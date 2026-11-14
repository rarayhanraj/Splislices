# Splislices Pipeline

Paket Python mandiri untuk memproses rekaman lagu menjadi paket multitrack terkompresi `.stempack.zip` tanpa dependensi ke Kaggle atau Supabase.
Pipeline versi 1.2.1. Judul dan artis diambil dari tag audio sumber ketika opsi eksplisit kosong. Whisper menentukan batas baris lirik dan timestamp kata melalui mode word timestamps. Keluaran baru memakai skema 1.1.0. Validator menerima 1.0.0 dan 1.1.0.

## Antarmuka Utama

```python
from pathlib import Path
from pipeline import process, validate_stempack

# Memproses file audio menjadi .stempack.zip
output_zip = process(
    audio_path="lagu.mp3",
    options={
        "song_id": "a3b4c5d6-e7f8-4a1b-9c2d-3e4f5a6b7c8d",  # Opsional UUID
        "title": "Judul Lagu",                                 # Opsional
        "artist": "Nama Artis",                                # Opsional
        "model": "default",                                    # 'default' | 'bs_roformer_sw' | 'htdemucs_6s' | 'htdemucs_ft'
        "language": "auto",                                    # 'auto' | 'en' | 'id'
        "bitrate_kbps": 160,                                   # Default 160 kbps Opus
        "device": "cuda",                                      # 'cuda' | 'cpu'
        "output_dir": Path("output"),                          # Direktori target
    },
    progress_callback=lambda stage, pct: print(f"[{pct}%] {stage}"),
)

# Memvalidasi paket skema 1.0.0 atau 1.1.0
result = validate_stempack(output_zip)
print(result.summary())  # 'VALID' atau rincian error
```

---

## Modul-Modul Pipeline

1. **`pipeline.decode` (`decode.py`)**:
   - Mendekode berbagai format input audio/video (`MP3`, `MP4/M4A`, `WAV`, `FLAC`, `AIFF`, `OGG`) menjadi WAV stereo standar 44.1 kHz via FFmpeg.
   - Mengambil metadata durasi, sample rate, dan jumlah saluran via `ffprobe`.

2. **`pipeline.separate` (`separate.py`)**:
   - Registry model pemisahan stem terpadu:
     - `bs_roformer_sw`: 6 stem (`vocals`, `drums`, `bass`, `guitar`, `piano`, `other`), model default berkualitas tinggi (SNR 31–33 dB).
     - `htdemucs_6s`: 6 stem (`vocals`, `drums`, `bass`, `guitar`, `piano`, `other`), eksekusi cepat (~0.12x RT).
     - `htdemucs_ft`: 4 stem (`vocals`, `drums`, `bass`, `other`), model fine-tuned.
   - **Residu Stem**: Menghitung $other_{sisa} = asli - \sum(stems)$ sehingga SNR rekonstruksi > 180 dB.
   - **Anti-Clipping**: Menerapkan *Single Joint Common Gain* ($g = 0.994 / \max(1.0, \text{peak}(x_{sum}), \max_i \text{peak}(s_i))$) menjaga level seimbang dan 0 clipping pada stem maupun jumlahan stem.

3. **`pipeline.analyze` (`analyze.py`)**:
   - Ekstraksi BPM, ketukan beat, dan tangga nada (key) via Librosa.
   - Membentuk *guitar-boosted harmonic mix* (+25% gain gitar vs bass) sebagai input ekstraksi akord.
   - Inferensi model **BTC Large Vocabulary** (`btc_model_large_voca.pt`) dengan *Softmax Probabilistic Voting 50% Overlap*, zero filter lag, dan format flat enharmonik (**b**) untuk tangga nada setengah nada / flat key (`Db`, `Eb`, `Gb`, `Ab`, `Bb`).

4. **`pipeline.lyrics` (`lyrics.py`)**:
   - Transkripsi lirik pada stem vokal terisolasi menggunakan model **Whisper Large-v3-Turbo FP16**.
   - Dilengkapi pencegahan halusinasi: `condition_on_previous_text=False`, `temperature=0.0`, dan *energy gating* pada bagian vokal hening.
   - Mempertahankan teks dan waktu transkripsi standar. Jika penyelarasan kata awal gagal validasi, coba lagi dengan audio di dalam batas baris. `words` opsional disimpan jika seluruh kata lolos, dengan waktu absolut lagu.

5. **`pipeline.encode` (`encode.py`)**:
   - Meng-encode seluruh stem WAV ternormalisasi menjadi berkas Opus VBR via FFmpeg `libopus`.
   - **Proteksi Ukuran Adaptif**: Jika estimasi ukuran paket $> 45\text{ MB}$ (batas Supabase Storage 50 MB), bitrate otomatis diturunkan bertahap ($160 \to 128 \to 96 \to 64\text{ kbps}$).

6. **`pipeline.package` (`package.py`)**:
   - Mengemas berkas `meta.json`, `chords.json`, `lyrics.json`, dan folder `stems/*.opus` ke dalam `<song_id>.stempack.zip`.
   - Memanggil `pipeline.validator` sebelum menyelesaikan paket untuk menjamin 100% kepatuhan kontrak.

7. **`pipeline.validator` (`validator.py`)**:
   - Validator independen memeriksa skema 1.0.0 dan 1.1.0, 15 nilai enum akord BTC, dan integritas timestamp kata bila tersedia.

---

## Kontrak Paket Lagu

Pada skema 1.1.0, baris `lyrics.json` dapat memiliki `words` yang berisi objek `{text, start_sec, end_sec}`. Waktu kata dalam detik absolut, berurutan, berdurasi positif, dan tanpa tumpang tindih. Batas baris memakai toleransi 0,01 detik. Gabungkan `text` dari semua entri dalam urutan dan trim tepinya untuk memperoleh teks baris. Spasi awal antar kata merupakan bagian dari data. Paket 1.0.0 tetap memakai waktu per baris.

Format berkas di dalam zip:
```
<song_id>.stempack.zip
├── meta.json
├── chords.json
├── lyrics.json
└── stems/
    ├── vocals.opus
    ├── drums.opus
    ├── bass.opus
    ├── guitar.opus   (model 6-stem)
    ├── piano.opus    (model 6-stem)
    └── other.opus
```

Daftar 15 kualitas akord yang dibekukan (ADR 0004):
`maj`, `min`, `dim`, `aug`, `maj6`, `min6`, `7`, `maj7`, `min7`, `minmaj7`, `dim7`, `hdim7`, `sus2`, `sus4`, `none`.
*(Catatan: Checkpoint BTC asli tidak menghasilkan `add9` atau slash chord `/bass`; field `bass` diset `null`).*
