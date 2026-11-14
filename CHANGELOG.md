# Catatan Perubahan (Changelog) — Splislices

Semua perubahan penting pada proyek Splislices akan dicatat dalam berkas ini.
Format berkas mengacu pada panduan penulisan catatan perubahan standar dalam Bahasa Indonesia.

## [Belum dirilis]

- Chord Timeline di Player menampilkan grup empat beat, slot aktif putih, dan simbol istirahat untuk bagian tanpa chord. Strip bergeser saat berganti grup, dan chord yang masih berlangsung ditampilkan lagi di slot pertama grup berikutnya.

### Ditambah
- Reset per kotak di editor chord untuk menghapus edit manual.
- Ikon dan splash SpliSliceS, seek melalui panel lirik, penambahan baris lirik dalam celah, dan editor waktu mulai/selesai dengan Reset.
- Menu per stem dengan Export nonaktif. Volume awal lagu baru dan metronom 80%.
- Pengaturan Grid start di Song options untuk menggeser awal grup per lagu dengan tetap memakai timestamp beat yang sama.
- Editor chord dan lirik dengan edit per versi, serta File Info untuk rename, memilih atau menghapus versi, menyalin path, dan berbagi audio asli jika tersedia.
- Player offline dengan jalur chord, tiga baris lirik, mixer, Song options, metronome sintetis, dan Loop A-B. Pengaturan mixer, tempo, transpose, capo, dan loop disimpan per lagu.
- Library Android dengan pencarian, pengurutan tersimpan, Add song, status worker demo, dan impor atomik paket 1.0.0 serta 1.1.0.
- Paket lagu skema 1.1.0 menyimpan timestamp kata opsional dari Whisper Large-v3-Turbo. Whisper menentukan batas baris dan waktu kata dalam proses yang sama. Validator menerima paket 1.0.0 dan 1.1.0.
- Aplikasi Android pemutar multi-stem (`android/`):
  - Antarmuka Jetpack Compose Material 3 dengan kontrol volume per stem, mute, tempo (BPM), transpose (-6 s.d. +6 semitone), A-B loop bebas klik, dan pemilih paket via Storage Access Framework (SAF).
  - Engine audio native C++17 (`splislices-audio`) menggunakan Oboe 1.9.3 dan SoundTouch.
  - Arsitektur lock-free Single-Producer Single-Consumer (SPSC) Ring Buffer (`AudioRingBuffer.h`) yang memisahkan thread callback audio Oboe dari thread komputasi DSP.
  - Pemisahan modul DSP mandiri (`DspCore.h`, `DspCore.cpp`) yang mengelola mixing multi-stem, gain, soft-limiter, micro-crossfade A-B loop (256 sampel), dan SoundTouch.
  - Penyelarasan sample rate dinamis 48.000 Hz antara decoder Opus platform (`MediaCodec`) dan stream output Oboe.
  - Pelacak crash global (`UncaughtExceptionHandler`) yang mencatat stacktrace ke berkas lokal privat `crash_dump.txt`.
  - Pembacaan riwayat penghentian proses via `ActivityManager.getHistoricalProcessExitReasons` (API 31+).
  - Metrik diagnostik komprehensif pada tombol "Copy Log": RAM Java Heap, Native Heap, Total PSS (`Debug.getMemoryInfo`), VmRSS (`/proc/self/status`), sample rate decoded vs stream vs meta.json, durasi dimainkan vs asli, XRuns total dan sejak play, XRuns/detik, latency output Oboe, waktu rata-rata/maksimum callback, dan drift antar-stem.
  - Rangkaian pengujian unit Android di laptop: `AudioMathTest.kt` dan `DspCoreSimulationTest.kt`.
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

### Diperbaiki
- Ikon Play/Pause memakai ukuran dan pusat yang sama pada Player dan editor. Setelah output audio terputus, Play membuka stream baru dengan stem yang sudah dimuat.
- Koreksi audit UI R8: ukuran ikon Library, area sentuh menu lagu, animasi pilihan bahasa dan halaman, ikon mute, slider, grid bersama, transisi lirik, serta spesifikasi kanal stem.
- Pipeline 1.2.1 membaca tag judul dan artis dari audio asli. File Info paket offline menampilkan durasi dan spesifikasi stem.
- Penyesuaian Library, Add Song, File Info, kontrol Player, ikon mixer, dan transisi. Chord Editor mengikuti grup Player, kedua editor mengikuti posisi setelah seek, dan metronom lebih terdengar dengan penggaris tempo yang bisa digeser.
- Impor paket dan pembuatan ulang cache menampilkan progres dekode. Player memeriksa ruang penyimpanan dan melaporkan jika decoder berhenti menghasilkan audio.
- Versi lagu dengan BPM sumber berbeda memakai kecepatan relatif yang tersimpan. BPM absolut lama hanya dipulihkan pada versi awal lagu.
- Akses ke engine audio diserialkan saat Player dibuka atau ditutup. Copy log memuat ID versi, jumlah beat, fase grid, status metronom, dan riwayat crash sebelum penghentian biasa.
- Grid start menyediakan opsi Auto uji coba berdasarkan perubahan chord dan menyimpan pilihan manual per lagu.
- Player memeriksa cache PCM sebelum dipakai dan mencegah callback audio membaca buffer bersamaan dengan pengosongan buffer saat seek.
- Klik metronom dicampur dengan ruang level yang cukup agar penjumlahan dengan audio keras tidak terpotong.
- Kontras kotak Chord Timeline ditingkatkan dan garis abu abu di awal grup dibuat lebih tebal.
- Perbaikan audio kresek dan buffer underrun (XRuns 746) melalui pengalihan seluruh pemrosesan mixing dan SoundTouch ke thread produsen independen dengan SPSC ring buffer (REV-005, ADR 0005).
- Perbaikan lag dan force close pada kontrol cepat via penggabungan (coalescing) parameter tempo/transpose dan penghapusan race condition pada SoundTouch (REV-006).
- Perbaikan nada drop ~1,47 semitone dan tempo lambat 8,8% melalui penyelarasan sample rate dekode Opus (48 kHz) dengan sample rate stream Oboe (48 kHz) (REV-007, ADR 0005).
- Perbaikan buffer underrun saat penekanan kontrol beruntun/stres UI melalui prioritas audio real-time thread produsen (`nice -16`), peningkatan buffer hardware Oboe ke 4x burst (~8 ms), pre-filling ring buffer saat start dan seek, pembatasan laju (rate-limiting) parameter SoundTouch, dan prefetching memori mmap (`MADV_WILLNEED`) (REV-008, ADR 0006).
- Penghapusan efek reverse audio saat seek mundur melalui isolasi drag UI dari eksekusi seek (seek hanya dikirim saat jari diangkat), micro fade-out (~8 ms) saat drag mulai, micro fade-in (~8 ms) setelah seek, dan pembersihan ring buffer serta SoundTouch seketika (REV-009, ADR 0006).
- Penanganan jeda priming WSOLA SoundTouch pada operasi seek melalui keheningan terencana (*intentional silence*) hingga buffer terisi ambang aman, mengeliminasi pencatatan underrun/XRun palsu pada seek (REV-009, ADR 0006).
- Pengaturan target pengisian ring buffer produsen ke 3584 frame (~74,6 ms) untuk memastikan latensi respons akustik slider volume tetap di bawah 100 ms (~89,2 ms total) (PLY-1, PLY-3).
- Penambahan persistensi metrik dekode saat impor (`decode_stats.json`) dan pelaporan ukuran cache paket aktif serta total cache PCM pada bar diagnostik UI dan salinan log clipboard (ADR 0006).
- Pembaruan komponen usang Compose `Divider` menjadi `HorizontalDivider`.

### Tahap 0 (Inisialisasi)
- Inisialisasi kerangka repositori dan struktur direktori proyek (`android/`, `pipeline/`, `worker/`, `supabase/`, `testdata/synthetic/`).
- Konfigurasi `.gitignore` umum dan `.gitattributes` normalisasi line ending LF.
- Konfigurasi pengecualian berkas kerja lokal di `.git/info/exclude`.
- Dokumentasi awal `README.md` dan `.env.example`.
- Dokumen pelacakan internal lokal di `docs/` (`PRD.md`, `STATUS.md`, `verification-log.md`, `backlog.md`).
