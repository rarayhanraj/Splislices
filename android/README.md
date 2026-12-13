# Splislices Android App

Modul aplikasi Android Splislices: Pemutar multi-stem mandiri dengan kontrol volume independen per stem, penyesuaian tempo, transpose pitch real-time, dan A-B loop bebas klik.

Buka Library → + → Choose file untuk mengimpor paket 1.0.0 atau 1.1.0. Paket masuk Library setelah berkas tervalidasi dan stem berhasil didekode. Paket yang sudah tersimpan ditolak saat diimpor ulang. Tekan lama judul Library pada build debug untuk menampilkan antrean demo.

Ketuk lagu untuk membuka Player. Tombol bawah membuka metronome, mengatur Loop A-B, dan menampilkan atau menyembunyikan lirik. Song options berisi editor chord/lirik, format dan mode chord, capo, transpose, dan reset. Ketuk lama judul lagu pada build debug untuk membuka diagnostik dan menyalin log.

Di File Info, ketuk judul atau artis untuk rename. Gunakan **Import version** untuk memasang paket lain sebagai versi lagu yang sama. Ketuk versi untuk mengaktifkannya. Edit chord dan lirik mengikuti versi aktif. Audio asli hanya bisa dibagikan jika sudah tersimpan secara lokal.

Untuk memproses audio baru, pilih MP3, M4A, WAV, FLAC, AIFF, atau OGG (termasuk Opus), pilih
model dan bahasa, lalu tekan **Proceed**. Maksimum 45 MiB dan 15 menit. Salinan asli disimpan lokal
untuk Retry. Worker → Check now memeriksa server dan meminta penyalaan jika ada job queued.
WorkManager AndroidX 2.10.0 mengelola seluruh antrean tanpa bergantung pada layar Library. Saat
pekerjaan berjalan, layanan sinkronisasi mengecek hasil tiap lima menit di latar belakang dan
Library meminta cek lebih sering saat terlihat. Unduhan lengkap disimpan sampai impor selesai.
Jika proses Android berhenti saat dekode, penyiapan dimulai lagi dari paket yang sudah tersimpan.
Jika HP benar-benar mati, hanya job yang sudah terkirim bisa dilanjutkan di Kaggle. Android akan
menjadwalkan pekerjaan lokal setelah HP hidup, perangkat dibuka kuncinya, dan jaringan tersedia.
Paksa berhenti dan pembatasan vendor dapat menunda pekerjaan hingga aplikasi dibuka lagi.

Backend memakai `HttpURLConnection` bawaan Android, JSON platform, dan retry terbatas. Detail
notifikasi dan pemutaran di latar belakang masuk gerbang 5.2.

## Arsitektur

- **Bahasa & UI**: Kotlin, Jetpack Compose, Material Design 3.
- **Engine Audio Native**: C++17 (`splislices-audio`) menggunakan:
  - **Oboe (1.9.3)**: Low-latency audio stream via AAudio (fallback OpenSL ES).
  - **SoundTouch**: Time-stretching (tempo 0.5x–1.5x) dan pitch-shifting (transpose -6 s.d. +6 semitone).
  - **SPSC Lock-Free Ring Buffer**: Pemisahan tegas antara thread konsumen audio Oboe (`onAudioReady`) dan thread produsen DSP (`mProducerThread`).
  - **Memory-Mapped PCM Cache**: Berkas stem didekode sekali via Android `MediaCodec` ke PCM Float32 pada penyimpanan privat (`filesDir/packages/<id>/stems_pcm/`), kemudian dimuat ke memori virtual menggunakan `mmap` dan `madvise(MADV_SEQUENTIAL)` untuk menjaga footprint RAM fisik tetap rendah.
- **Penyelarasan Sample Rate**: Standard 48.000 Hz stereo untuk menyelaraskan keluaran Opus decoder dan native audio rate hardware (menghilangkan pitch shift dan drift).

## Konfigurasi Kebutuhan Sistem
- Android minSdk: 31 (Android 12)
- Target / Compile SDK: 35
- NDK: r28b (28.2.13676358)
- CMake: 3.22.1+
- JDK: 17 LTS

## Cara Membangun APK
Isi `SUPABASE_URL` dan `SUPABASE_ANON_KEY` di `local.properties` sesuai
`local.properties.example`. Gunakan kunci **publishable** Supabase (berperan sebagai anon).
Gradle memerlukan kedua nilai dan tidak mencetaknya. Service role dan token Kaggle tidak dipasang di APK.

Jalankan perintah berikut di direktori `android/`:
```bash
# Unit test Kotlin / DSP
./gradlew testDebugUnitTest

# Build APK Debug
./gradlew assembleDebug
```
Output APK berada di `android/app/build/outputs/apk/debug/app-debug.apk`.
