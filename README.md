# Splislices

Splislices helps musicians practice with backing tracks they can adapt to their needs. It separates a recording into four or six instrument stems, provides individual volume and mute controls, and displays automatically detected chords and transcribed lyrics alongside playback.

Audio processing runs on a Kaggle GPU worker. Once a song package has been downloaded and imported, playback, tempo and pitch adjustments, looping, and editing work offline on Android.

## Project status

Splislices is a personal Android project in active development. The offline player, editors, and Gate 5.1 backend/queue integration are implemented. The project owner confirmed the remaining automatic-worker-startup and R3 background-import checks passed and approved integration into main on December 14, 2026. This remains a development build, not a completed v1 release; later gates cover background playback, cache optimization, and additional import workflows.

| App build | Worker | Pipeline | Supported package schemas | Scope |
| --- | --- | --- | --- | --- |
| `0.0.1` | `1.0.0` | `1.0.0` | `1.0.0` | Initial audio-engine test app |
| `0.1.0` offline debug | `1.0.0`–`1.2.1` | `1.0.0`–`1.2.1` | `1.0.0`, `1.1.0` | Offline library, player, and editors |
| `0.1.0` Gate 5.1 debug | `1.3.0` | `1.2.1` | `1.0.0`, `1.1.0` | Queue, private downloads, cooperative cancellation, and background synchronization |

App, worker, pipeline, and package-schema versions are independent. New packages use schema `1.1.0`; schema `1.0.0` remains readable. See [CHANGELOG.md](CHANGELOG.md) for implemented changes.

## Features

- **Configurable backing tracks:** four or six stems, individual volume and mute controls, tempo from 50% to 150%, and transpose from −6 to +6 semitones.
- **Practice tools:** A–B loops, a synthetic metronome, synchronized chord grids, Simple/Detail chord display, sharp/flat notation, and display-only capo adjustment.
- **Automatic analysis:** BPM, beat timestamps, estimated key, chord detection, and lyrics in English or Indonesian, with optional word timestamps.
- **Offline library:** search, saved sorting, direct song-package import, multiple versions, editable chords and lyrics, and playback settings saved per song.
- **Song information:** rename title or artist, select or delete versions, inspect metadata, and share the original audio when stored locally.
- **Processing queue:** upload, progress tracking, worker status, Cancel/Retry/Remove, automatic result import, and recovery using completed local downloads.

Android accepts MP3, M4A, WAV, FLAC, AIFF, and OGG, including Opus. Source uploads are limited to **45 MiB and 15 minutes**. Existing `.stempack.zip` files can be imported directly.

## Architecture

1. Android saves a private source copy, uploads it to Supabase Storage, and creates a queued job.
2. The app requests the `start-worker` Edge Function when the Kaggle worker needs to start. Manual startup remains available.
3. The worker polls Supabase, claims the oldest queued job atomically, and runs the standalone Python pipeline.
4. The pipeline separates stems, analyzes the recording, transcribes vocals, and creates a song package.
5. Android downloads the result through a short-lived signed URL, extracts and decodes it in temporary storage, then publishes the import atomically.
6. After import, the app acknowledges delivery and removes the remote result. Playback uses local files.

Supabase holds temporary processing data. The imported library, original recordings, edits, and playback settings live on the device.

### Technology stack

| Layer | Technologies |
| --- | --- |
| Android UI and state | Kotlin `2.0.21`, Compose BOM `2024.10.01`, Material 3, ViewModel, Coroutines/Flow `1.9.0` |
| Local persistence and jobs | SQLite through Room `2.7.2`, DataStore `1.1.1`, WorkManager `2.10.0` |
| Audio playback | C++17, JNI, Oboe `1.9.3`, SoundTouch `2.4.1`, Android MediaCodec, memory-mapped PCM |
| Android networking | Platform `HttpURLConnection` and `org.json` |
| Processing | Python, PyTorch/CUDA, NumPy, SciPy, Librosa, SoundFile, FFmpeg/FFprobe, libopus |
| Models | BS-RoFormer-SW, HTDemucs, BTC Large Vocabulary through ChordMini, Whisper Large-v3-Turbo |
| Backend | Supabase PostgreSQL, SQL/PL/pgSQL, Row Level Security, private Storage, TypeScript Edge Function using Deno APIs |
| Worker runtime | Private Kaggle notebook configured for NVIDIA Tesla T4 |
| Build and tests | Gradle `8.11.1`, Android Gradle Plugin `8.7.3`, CMake, pytest, JUnit, AndroidX/Compose UI tests, `Deno.test` |

### Repository layout

| Path | Responsibility |
| --- | --- |
| [`android/`](android/) | Android app, local database, synchronization, and native audio engine |
| [`pipeline/`](pipeline/) | Standalone audio processing and package validation |
| [`worker/`](worker/) | Worker loop, production notebook generator, and experiments |
| [`supabase/`](supabase/) | Ordered migrations, current schema, Edge Function, and integration tests |
| [`tests/`](tests/) | Python contract, gain, bitrate, and worker tests |
| [`testdata/synthetic/`](testdata/synthetic/) | Synthetic package generator |
| [`tools/`](tools/) | Administrative uploader and verification/review utilities |

## Development setup

Run root-level Python commands from the repository root. The examples use PowerShell on Windows.

### Prerequisites

- Python **3.11+** for local utilities and tests. The production notebook is prepared for Kaggle's Python 3.13 environment.
- JDK **17**, Android SDK platform **35**, NDK **28.2.13676358**, and CMake **3.22.1** for Android builds. The app requires Android **12 / API 31** or newer.
- FFmpeg and FFprobe on `PATH` for real audio conversion and encoding.
- A Supabase project and a GPU-enabled Kaggle account for the complete processing workflow. The project is designed around free resources; GPU availability affects startup.
- Kaggle CLI for notebook operations, and Supabase MCP or CLI access for backend setup.

### 1. Prepare local Python utilities

~~~powershell
python -m venv .venv
./.venv/Scripts/python.exe -m pip install numpy scipy soundfile pytest python-dotenv supabase nbformat requests
~~~

These dependencies cover local tests and administrative utilities. Full inference also needs the GPU/model setup in [`worker/build_production_worker_nb.py`](worker/build_production_worker_nb.py). Python dependencies are not fully version-locked yet; the notebook currently constrains PyAV to `av<18`.

### 2. Configure the backend and worker

~~~powershell
Copy-Item .env.example .env
~~~

Fill in only the values needed for the operation you are running:

| Location | Configuration |
| --- | --- |
| Local `.env` | Supabase URL and server credentials for administrative tools; management credentials only when needed |
| Private Kaggle dataset `splislices-config` | `config.json` with `SUPABASE_URL` and `SUPABASE_SERVICE_KEY` or `SUPABASE_SERVICE_ROLE_KEY` |
| Supabase Edge Function secrets | `KAGGLE_API_TOKEN` for server-side notebook startup |
| Android `local.properties` | SDK location, `SUPABASE_URL`, and `SUPABASE_ANON_KEY` containing the publishable client key |

Apply [`supabase/migrations/`](supabase/migrations/) in filename order, once each. [`supabase/schema.sql`](supabase/schema.sql) is the current schema reference; do not apply it again after the migrations. On an existing project, apply only migrations that have not already run.

Generate the production notebook and matching Edge asset from the same sources:

~~~powershell
./.venv/Scripts/python.exe worker/build_production_worker_nb.py
~~~

Confirm `worker/kernel-metadata.json` points to your private notebook and configuration dataset before deployment. Deploy `start-worker` using [`supabase/config.toml`](supabase/config.toml), then set its Kaggle token as a server secret. The function validates the client key and device ID itself.

For manual startup, check the notebook status first and push only when it is neither queued nor running:

~~~powershell
kaggle kernels status your-account/your-notebook
kaggle kernels push -p worker --accelerator NvidiaTeslaT4 -t 3000
~~~

Replace `your-account/your-notebook` with the ID in your kernel metadata. The worker polls every 10 seconds, sends a heartbeat every 30 seconds, and stops after 30 minutes without a job. Cancellation is cooperative at stage boundaries. Edit notebook sources in the repository and regenerate before deployment.

### 3. Build Android

Create `android/local.properties` from [`android/local.properties.example`](android/local.properties.example), or add the backend values to an existing SDK configuration. Both backend values must be present for Gradle configuration to succeed. Service-role keys and Kaggle tokens belong only on the server.

From `android/`:

~~~powershell
./gradlew.bat testDebugUnitTest
./gradlew.bat assembleDebug
./gradlew.bat assembleDebugAndroidTest
~~~

The debug APK is written to `android/app/build/outputs/apk/debug/app-debug.apk`. Install it manually on a physical device for playback and lifecycle checks. `assembleDebugAndroidTest` compiles the test APK; it does not execute device tests. On macOS/Linux, use `./gradlew` instead.

## Using the app

**Process a recording:** open Library → **+** → **Choose file**, select the model and lyric language, then tap **Proceed**. The queue shows upload, server processing, download, and **Preparing audio** stages. A song appears after preparation completes.

**Import an existing package:** choose a `.stempack.zip` file from the same picker. Import validates the archive and prepares local audio before adding the song.

**Practice offline:** open a song, adjust the mixer, and use Song options for transpose, capo, chord display, and editors. The metronome sheet includes tempo controls. Use the Loop sheet to select an A–B range. Edits belong to a song version; playback settings belong to the song.

WorkManager owns background synchronization. Completed downloads survive an interrupted import; interrupted decoding restarts from that local package. Force-stop and device-specific battery restrictions can delay work until the app opens again. Full background playback and notification behavior remain under development.

## Pipeline and command-line tools

| Model ID | Stems |
| --- | --- |
| `default` / `bs_roformer_sw` | Vocals, drums, bass, guitar, piano, other |
| `htdemucs_6s` | Vocals, drums, bass, guitar, piano, other |
| `htdemucs_ft` | Vocals, drums, bass, other |

The pipeline can run independently of Supabase and Kaggle when its inference dependencies, external tools, and model assets are available:

~~~python
from pipeline import process, validate_stempack

package = process(
    "path/to/song.mp3",
    options={"model": "default", "language": "auto", "output_dir": "output"},
)
print(validate_stempack(package).summary())
~~~

For standalone validation:

~~~powershell
./.venv/Scripts/python.exe -c "from pipeline import validate_stempack; print(validate_stempack('path/to/song.stempack.zip').summary())"
~~~

To upload and monitor a job from an administrator's machine, start the worker separately and run:

~~~powershell
./.venv/Scripts/python.exe tools/upload_job.py path/to/song.mp3 --model default --language auto
~~~

The uploader requires server credentials and saves results under `testdata/local/downloads/` by default. It does not use the Android client's restricted access path.

Packages contain `meta.json`, `chords.json`, `lyrics.json`, and `stems/*.opus`. Schema `1.1.0` adds optional word timestamps; packages without them remain supported. Encoding uses Opus bitrate tiers of 160, 128, 96, and 64 kbps based on estimated package size.

## Verification

Run the Python suite from the repository root:

~~~powershell
./.venv/Scripts/python.exe -m pytest tests -q
~~~

For Edge unit tests, with Deno available:

~~~powershell
deno test --allow-env supabase/functions/start-worker/index_test.ts
~~~

Backend integration tests create temporary fixtures and need configured server access. Worker tests need an active worker; Edge tests must start with the production notebook offline and not queued:

~~~powershell
$env:PYTHONPATH = (Get-Location).Path
./.venv/Scripts/python.exe supabase/test_gate51.py rls
./.venv/Scripts/python.exe supabase/test_gate51.py worker
./.venv/Scripts/python.exe supabase/test_gate51.py edge
~~~

Python contract tests can use mock Opus containers when FFmpeg is absent. JVM DSP tests simulate the math. Neither replaces real decoding, native audio, model inference, or physical-device validation.

## Current limitations

- Automatic startup depends on available Kaggle GPU capacity. Manual startup remains available if the server cannot start a session.
- The project owner confirmed the Gate 5.1 device checks passed; other Android devices and vendor-specific background restrictions still need broader regression testing.
- MediaSession/background playback, complete notifications, 16-bit PCM with cache eviction, incoming share intents, and Re-process are planned for later gates.
- The current float32 PCM cache can occupy substantial device storage.
- Review identified an incorrect multi-stem loop-crossfade calculation, gaps between Python and Android package validation, and no final encoded-size enforcement beyond bitrate estimates. These issues remain open.
- Detection may need manual correction. BTC does not generate slash chords or `add9`; these can be entered in the editor.

## Data handling and repository policy

Private Supabase buckets store audio for processing. Access is scoped by device UUID, and Edge checks ownership before issuing short-lived result URLs. Treat the UUID as a credential; it is not an authenticated user account. Worker code removes inputs after terminal processing, and the client removes results after acknowledgement.

Keep credentials, original recordings, model weights, local test data, signing keys, and build outputs out of Git. Commit source code and runtime/setup assets only. Device data and local project documentation need separate backups. APKs are distributed as release attachments or through a private file-sharing location, not as repository files. Check bundled third-party notices, including SoundTouch and Inter, before distributing builds.
