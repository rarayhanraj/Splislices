# Splislices Android App

Modul aplikasi Android Splislices: Pemutar multi-stem mandiri dengan kontrol volume independen per stem, penyesuaian tempo, transpose pitch real-time, dan A-B loop bebas klik.

Buka Library → + → Choose file untuk mengimpor paket 1.0.0 atau 1.1.0. Paket masuk Library setelah berkas tervalidasi dan stem berhasil didekode. Paket yang sudah tersimpan ditolak saat diimpor ulang. Tekan lama judul Library pada build debug untuk menampilkan antrean demo.

Ketuk lagu untuk membuka Player. Tombol bawah membuka metronome, mengatur Loop A-B, dan menampilkan atau menyembunyikan lirik. Song options berisi editor chord/lirik, format dan mode chord, capo, transpose, dan reset. Ketuk lama judul lagu pada build debug untuk membuka diagnostik dan menyalin log.

Di File Info, ketuk judul atau artis untuk rename. Gunakan **Import version** untuk memasang paket lain sebagai versi lagu yang sama. Ketuk versi untuk mengaktifkannya. Edit chord dan lirik mengikuti versi aktif. Audio asli hanya bisa dibagikan jika sudah tersimpan secara lokal.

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
Jalankan perintah berikut di direktori `android/`:
```bash
# Unit test Kotlin / DSP
./gradlew testDebugUnitTest

# Build APK Debug
./gradlew assembleDebug
```
Output APK berada di `android/app/build/outputs/apk/debug/app-debug.apk`.
