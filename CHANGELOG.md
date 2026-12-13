# Changelog

Notable changes to Splislices are recorded here under Added, Changed, Fixed, Removed, and Security as applicable. App, worker, pipeline, and package-schema versions are tracked separately.

## [Unreleased]

These entries cover development work through Gate 5.1, including the R3 background-import changes. The project owner confirmed the remaining startup and device checks passed and approved integration into main on December 14, 2026. The Android build remains `0.1.0` (`versionCode` 100); worker `1.3.0` uses pipeline `1.2.1` and produces schema `1.1.0` packages. This section does not announce a release. Outstanding issues and later validation work are listed in [README.md](README.md#current-limitations).

### Added

#### Android library and player

- Offline library with title/artist search, persisted sorting, and atomic import of schema `1.0.0` and `1.1.0` song packages.
- Native C++17 multi-stem engine using Oboe and SoundTouch, with a separate DSP producer thread, SPSC ring buffer, gain control, soft limiting, and A–B loop crossfading.
- Playback controls for individual stem volume/mute, 50–150% tempo, −6 to +6 semitone transpose, seeking, and ten-second skips.
- Synthetic metronome with volume, subdivision, beat-timestamp scheduling, and tempo controls; song-level persistence for mixer, tempo, transpose, capo, and loops.
- Four-slot chord grids with active-beat highlighting, rest symbols, animated group transitions, and repeated labels when a chord continues into a new group.
- Per-song Grid start selection, including an experimental Auto phase estimate that leaves beat and metronome timestamps unchanged.
- Simple/Detail chord display, sharp/flat notation, display-only capo adjustment, and chord/lyric editors with edits stored per version.
- Per-cell chord Reset, manual `add9` and slash-chord entry, lyric-line insertion into valid gaps, editable start/end times, and time Reset.
- Three-line synchronized lyric display and lyric-panel seeking; editor scrolling remains separate from audio seeking.
- File Info with title/artist renaming, version selection/deletion, package-path copying, source/stem metadata, and original-audio sharing when a local source exists.
- Splislices branding, launch artwork, stem menus with Export disabled, and 80% initial stem/metronome volume for new songs.
- Private crash reports, process-exit history, persisted decode statistics, and Copy log diagnostics for memory, audio buffers, XRuns, timing, and cache size.

#### Backend and queue

- Persistent Room pending-job storage with a version 3 → 4 migration, device identity in DataStore, and backend configuration through `local.properties`/BuildConfig.
- Real processing queue with upload/download progress, worker status, and Cancel, Retry, and Remove actions. Demo queue data remains debug-only.
- Private source copies for retries and Android validation of supported audio formats, the 45 MiB upload limit, and the 15-minute duration limit.
- WorkManager-owned queue synchronization, foreground synchronization support, periodic recovery, and retention of completed downloads until import is acknowledged.
- Supabase Edge Function for worker startup, private result links, delivery acknowledgement, result removal, and cancellation cleanup.
- Cooperative worker cancellation after separation, chord analysis, lyric transcription, and encoding, with guarded result publication to handle cancellation races.
- Worker startup leases, a minimum retry interval, a two-attempt limit per startup cycle, and short error codes for authentication, quota, API, and network failures.
- Worker cleanup of orphaned storage objects and old terminal job records.

#### Pipeline and development tools

- Standalone `pipeline/` modules for decoding, separation, analysis, lyrics, encoding, packaging, and validation, without a Supabase or Kaggle dependency in the processing interface.
- Three-model separation registry: default `bs_roformer_sw`, `htdemucs_6s`, and four-stem `htdemucs_ft`.
- Residual `other` stem calculation and Single Joint Common Gain normalization to preserve relative stem levels before encoding.
- FFmpeg audio/video decoding, Opus VBR encoding, and estimated-size bitrate selection using 160/128/96/64 kbps tiers.
- BPM, beat, and key analysis with Librosa, plus guitar-boosted BTC Large Vocabulary chord inference with 50% overlap and probabilistic voting.
- Whisper Large-v3-Turbo vocal transcription with repetition/silence filtering and optional word timestamps in schema `1.1.0`; schema `1.0.0` remains supported.
- Song packages containing `meta.json`, `chords.json`, `lyrics.json`, and Opus stems, with a frozen chord vocabulary of 14 qualities plus `none`.
- Production Kaggle worker with atomic FIFO claims, ten-second polling, 30-second heartbeats, stale-job recovery, error isolation, and shutdown after 30 idle minutes.
- Production notebook generation that embeds pipeline/worker sources and generates the matching Edge notebook asset.
- Administrative job uploader, synthetic package generator, review utilities, and tests for package contracts, word timestamps, gain, bitrate selection, worker logic, Android state/math, Room migration, and Edge startup behavior.
- Repository setup assets, environment templates, LF line-ending configuration, and exclusions for local data, credentials, and build outputs.

### Changed

- Selected BS-RoFormer-SW as the default separation model, with HTDemucs alternatives retained.
- Selected Whisper Large-v3-Turbo for production lyrics and BTC Large Vocabulary through ChordMini for production chords.
- Let Whisper's word-timestamp transcription determine lyric-line boundaries while retaining optional word timing and legacy-package compatibility.
- Pipeline `1.2.1` reads embedded title and artist tags when explicit metadata is absent.
- Worker `1.3.0` uses pipeline `1.2.1` and adds cooperative cancellation and backend cleanup behavior.
- Moved transfer and import ownership from the Library screen lifecycle to WorkManager so queue work can continue independently of the screen.
- Reorganized the root README and translated it and this changelog into English, with setup instructions, component versions, verification commands, and current limitations.

### Fixed

- Retained completed downloads across interrupted preparation so an import can restart from the local ZIP instead of downloading it again.
- Allowed File Info to open and close while another song is being prepared by separating metadata reads from package-write locking.
- Made failed local imports report more specific causes; Retry reuses the same remote result for an import failure.
- Displayed **Preparing audio** and decode progress after transfer completion instead of leaving the row labeled **Downloading**.
- Aligned Play/Pause icon size and positioning, and reopened the audio stream after output disconnection using the already loaded stems.
- Refined Library/Add song/File Info layouts, touch targets, language-selection transitions, mixer icons/sliders, shared editor grids, and lyric transitions.
- Preserved relative playback speed when switching between versions with different source BPM, while restricting legacy absolute-BPM restoration to the original version.
- Added decode progress, PCM cache validation, free-space checks, and decoder-stall reporting during import/cache preparation.
- Serialized native-engine access during player teardown/loading and coordinated seek-buffer flushing with the audio callback.
- Moved mixing and SoundTouch work off the output callback, coalesced/rate-limited rapid control updates, and improved producer priority, buffer prefill, and memory prefetching.
- Matched Opus decoding and output to 48 kHz to correct the earlier pitch and playback-speed mismatch.
- Issued seek commands when dragging ends, cleared queued audio/SoundTouch state, and applied short fades and intentional rebuffering during seek.
- Kept intentional seek rebuffering separate from underrun reporting, and expanded diagnostics with version ID, beat/grid details, metronome state, and crash history.
- Added metronome mixing headroom and improved chord-grid contrast and group boundaries.
- Persisted import decode timing and reported active/total PCM-cache sizes; updated deprecated Compose divider usage.

### Security

- Restricted job access and input-upload paths by device UUID using Row Level Security and private Storage buckets.
- Disabled direct anonymous reads of private Storage objects after cache behavior showed that header-based ownership alone was insufficient for downloads.
- Required Edge ownership checks before generating 60-second signed result URLs; result deletion requires delivery acknowledgement.
- Kept Supabase service-role credentials and the Kaggle startup token on the server, with only the publishable client key configured in Android.
- Added archive-entry allowlisting, duplicate-entry checks, extracted-size limits, CRC checks, and temporary-directory cleanup to Android package import.
- Added model-checkpoint scanning and conversion to Safetensors in worker model preparation.
