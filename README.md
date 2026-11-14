# Splislices

Aplikasi Android untuk belajar lagu dengan pemisahan stem multi-track (vokal, drum, bass, gitar, piano, lainnya), sinkronisasi chord, dan lirik interaktif. Pemisahan stem dijalankan secara asinkron pada worker Kaggle GPU gratis, menggunakan Supabase sebagai kotak surat (antrean dan penyimpanan sementara), serta seluruh pemutaran berjalan offline di perangkat Android.

## Komponen

- **`android/`**: Aplikasi Android (Kotlin, Jetpack Compose, Room, WorkManager, Oboe C++ native audio engine).
- **`pipeline/`**: Modul mandiri Python pemisahan stem audio, analisis chord/tempo/key, dan ekstraksi lirik.
- **`worker/`**: Pembungkus worker Kaggle untuk memproses antrean job dari Supabase secara berkala.
- **`supabase/`**: Skrip migrasi skema database (`migrations/`), skema acuan (`schema.sql`), dan pengujian storage.
- **`testdata/synthetic/`**: Skrip dan data uji sintesis untuk validasi kontrak paket tanpa audio riil berhak cipta.

## Matriks Kompatibilitas Versi

| Versi App | Versi Worker | Schema Version (`schema_version`) | Pipeline Version | Catatan |
| :--- | :--- | :--- | :--- | :--- |
| `0.0.1` (Tahap 3) | `1.0.0` | `1.0.0` | `1.0.0` | Pemutar uji |
| `0.1.0` (debug Tahap 4) | `1.0.0–1.2.1` | `1.0.0`, `1.1.0` | `1.0.0–1.2.1` | Pemutar offline dengan editor dan versi lagu |

Pipeline dan worker 1.2.1 menghasilkan paket 1.1.0 dengan metadata judul dan artis dari tag sumber jika tersedia, serta timestamp kata opsional. Validator Python menerima paket 1.0.0 dan 1.1.0.

Di Player, geser panel lirik untuk menuju awal baris. Gulir di editor untuk menelusuri tanpa seek dan ketuk nomor grup chord untuk seek. File Info menampilkan spesifikasi stem saat paket ZIP diimpor tanpa audio asli.

## Menjalankan Pipeline & Worker

### Menjalankan Pipeline Mandiri (Lokal / Script)
```bash
python -c "from pipeline import process; process('path/to/song.mp3', options={'model': 'default'})"
```

### Mengunggah Job lewat CLI (Tanpa App)
```bash
python tools/upload_job.py path/to/song.mp3 --model default --language auto
```

### Memvalidasi Paket Lagu
```bash
python -c "from pipeline import validate_stempack; print(validate_stempack('path/to/song.stempack.zip').summary())"
```

## Panduan Setup Singkat

### Prasyarat
- Git, Python 3.11+, JDK 17 LTS, Android SDK Platform-Tools & NDK.
- Akun Kaggle (terverifikasi nomor HP) & akun Supabase (Free tier).

### Konfigurasi Lingkungan
Salin file `.env.example` menjadi `.env` di root proyek:
```bash
cp .env.example .env
```
Isi nilai-nilai konfigurasi yang diperlukan. Berkas `.env` bersifat lokal dan tidak pernah di-commit ke repositori.
