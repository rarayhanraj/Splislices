# Catatan Perubahan (Changelog) — Splislices

Semua perubahan penting pada proyek Splislices akan dicatat dalam berkas ini.
Format berkas mengacu pada panduan penulisan catatan perubahan standar dalam Bahasa Indonesia.

## [Belum dirilis]

### Ditambah
- Paket Python mandiri `pipeline/` tanpa dependensi Kaggle/Supabase:
  - `pipeline.decode`: Dekode multi-format audio/video (MP3, M4A, WAV, FLAC, OGG) via FFmpeg.
  - `pipeline.separate`: Registry terpadu 3 model pemisah stem (`bs_roformer_sw` default, `htdemucs_6s`, `htdemucs_ft`), kalkulasi residu $other_{sisa}$, dan normalisasi *Single Joint Common Gain* anti-clipping.
  - `pipeline.analyze`: Ekstraksi BPM, beats, dan tangga nada (key) via Librosa; ekstraksi akord presisi tinggi via BTC Large Vocabulary (Softmax Probabilistic Voting 50% overlap, notasi flat **b**, masukan guitar-boosted).
  - `pipeline.lyrics`: Transkripsi vokal tersinkronisasi per baris via Whisper Large-v3-Turbo FP16 dengan proteksi anti-halusinasi.
  - `pipeline.encode`: Pengkodean stem ke Opus VBR dengan proteksi penurunan bitrate adaptif jika estimasi paket > 45 MB.
  - `pipeline.package`: Pengemasan berkas ke `<song_id>.stempack.zip` (`meta.json`, `chords.json`, `lyrics.json`, `stems/*.opus`).
  - `pipeline.validator`: Validasi kepatuhan paket terhadap kontrak `schema_version: "1.0.0"`.
- Pembekuan kontrak paket lagu `schema_version: "1.0.0"` dan 15 enum kualitas akord resmi BTC (ADR 0004).
- Skrip generator data sintetis `testdata/synthetic/generate_synthetic_stempack.py`.
- Rangkaian pengujian unit kontrak paket lagu `tests/test_package_contract.py` (5 pengujian lulus).
- Rangkaian pengujian unit baru `tests/test_joint_gain.py` (kalkulasi Single Joint Common Gain, mitigasi clipping, preservasi rasio stem), `tests/test_adaptive_bitrate.py` (simulasi penurunan bitrate adaptif pada lagu 8-10 menit), dan `tests/test_worker_logic.py` (antrean FIFO Compare-and-Set, requeue job basi > 30 menit, dan toleransi kegagalan via Supabase tiruan). Total 18 tes unit lulus penuh.
- Konfigurasi pengujian `tests/conftest.py` untuk penemuan modul paket mandiri secara otomatis.
- Worker produksi Kaggle `worker/worker_loop.py` dan notebook `worker/splislices_worker.ipynb` (detak 30s, cek job 10s, idle timeout 30m, pemulihan job basi >30m, klaim atomik FIFO, penanganan file korup).
- Alat CLI pengunggah mandiri `tools/upload_job.py` dan skrip verifikasi otomatis `tools/run_tahap2_verification.py`.
- Verifikasi end-to-end Tahap 2 sukses penuh (5 dari 5 job lulus: 3 lagu uji model default, 1 model 4-stem htdemucs_ft, 1 toleransi berkas korup, dan 100% pembersihan penyimpanan Supabase).

### Diubah
- Penetapan `BS-RoFormer-SW` (safetensors hasil audit VL-013) sebagai model pemisahan stem default, dengan `htdemucs_6s` dan `htdemucs_ft` tetap didukung.
- Penetapan `openai/whisper-large-v3-turbo` FP16 di GPU sebagai mesin lirik produksi (ADR 0002).
- Penetapan `BTC Large Vocabulary` dengan Softmax Probabilistic Voting 50% dan notasi flat enharmonik (**b**) sebagai mesin ekstraksi akord produksi (ADR 0003).

### Tahap 0 (Inisialisasi)
- Inisialisasi kerangka repositori dan struktur direktori proyek (`android/`, `pipeline/`, `worker/`, `supabase/`, `testdata/synthetic/`).
- Konfigurasi `.gitignore` umum dan `.gitattributes` normalisasi line ending LF.
- Konfigurasi pengecualian berkas kerja lokal di `.git/info/exclude`.
- Dokumentasi awal `README.md` dan `.env.example`.
- Dokumen pelacakan internal lokal di `docs/` (`PRD.md`, `STATUS.md`, `verification-log.md`, `backlog.md`).
