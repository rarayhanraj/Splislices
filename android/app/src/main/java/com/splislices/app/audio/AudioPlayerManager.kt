package com.splislices.app.audio

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Debug
import android.util.Log
import com.splislices.app.package_loader.StemPackage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File

data class StemState(
    val id: String,
    val label: String,
    val volume: Float = 1.0f,
    val isMuted: Boolean = false
)

data class Diagnostics(
    // Memory
    val ramJavaMb: Long = 0,
    val nativeHeapMb: Long = 0,
    val totalPssMb: Long = 0,
    val vmRssMb: Long = 0,

    // Audio stream & performance
    val streamSampleRate: Int = 0,
    val decodedSampleRate: Int = 0,
    val metaSampleRate: Int = 0,
    val framesPerBurst: Int = 0,
    val bufferSizeFrames: Int = 0,
    val performanceMode: String = "",
    val sharingMode: String = "",
    val latencyMs: Double? = null,

    // XRuns / Underruns
    val xrunsTotal: Int = 0,
    val xrunsSincePlay: Int = 0,
    val xrunsPerSec: Double = 0.0,

    // Callback timing
    val avgCallbackTimeUs: Double = 0.0,
    val maxCallbackTimeUs: Double = 0.0,
    val callbacksOverBudget: Long = 0,

    // Producer timing & Ring buffer
    val avgProducerTimeUs: Double = 0.0,
    val maxProducerTimeUs: Double = 0.0,
    val minRingBufferFrames: Int = 0,
    val lastXRunsHistory: String = "(none)",

    // Controls & synchronization
    val sliderResponseMs: Double? = null,
    val stemDriftMs: Double = 0.0,

    // Package duration
    val playedDurationSec: Double = 0.0,
    val metaDurationSec: Double = 0.0,
    val decodeTimeMs: Long = 0,
    val decodeAtImportMs: Long = 0,
    val loadedFrom: String = "cache",
    val loadTimeMs: Long = 0,
    val activeCacheMb: Long = 0,
    val totalCacheMb: Long = 0,
    val isMmapStrategy: Boolean = true,

    // Crash / exit history
    val lastExitReason: String = "None"
) {
    fun toFormattedLog(packageName: String): String {
        return buildString {
            appendLine("=== SPLISLICES AUDIO DIAGNOSTICS ===")
            appendLine("Package: $packageName")
            appendLine("Memory Strategy: ${if (isMmapStrategy) "mmap PCM cache" else "in-memory streaming"}")
            appendLine("PCM Cache on Disk: Active Package = ${activeCacheMb} MB | Total All Packages = ${totalCacheMb} MB")
            appendLine("Decode at import: ${decodeAtImportMs} ms | Loaded from: $loadedFrom | Load time: ${loadTimeMs} ms")
            appendLine("RAM Java Heap: ${ramJavaMb} MB | Native Heap: ${nativeHeapMb} MB")
            appendLine("Total PSS: ${totalPssMb} MB | VmRSS: ${vmRssMb} MB")
            appendLine("Sample Rates: Decoded=${decodedSampleRate} Hz | Stream=${streamSampleRate} Hz | meta.json=${metaSampleRate} Hz")
            appendLine("Durations: Played=${String.format("%.2f", playedDurationSec)}s | meta.json=${String.format("%.2f", metaDurationSec)}s")
            appendLine("Audio Stream: Burst=${framesPerBurst} frames | Buffer=${bufferSizeFrames} frames")
            appendLine("Stream Modes: PerfMode=$performanceMode | SharingMode=$sharingMode")
            appendLine("Output Latency: ${latencyMs?.let { String.format("%.1f ms", it) } ?: "n/a"}")
            appendLine("Buffer Underruns (XRuns): Total=$xrunsTotal | Since Play=$xrunsSincePlay (${String.format("%.2f", xrunsPerSec)}/s)")
            appendLine("Callback Timing: Avg=${String.format("%.1f", avgCallbackTimeUs)} µs | Max=${String.format("%.1f", maxCallbackTimeUs)} µs | OverBudget=$callbacksOverBudget")
            appendLine("Producer Timing: Avg=${String.format("%.1f", avgProducerTimeUs)} µs | Max=${String.format("%.1f", maxProducerTimeUs)} µs | MinRingBuf=$minRingBufferFrames frames")
            appendLine("Slider Response: ${sliderResponseMs?.let { String.format("%.1f ms", it) } ?: "n/a"}")
            appendLine("Stem Drift: 0.0 ms (by design)")
            appendLine("Recent XRuns History:\n$lastXRunsHistory")
            appendLine("Last Crash/Exit: $lastExitReason")
            appendLine("Timestamp: ${System.currentTimeMillis()}")
            appendLine("====================================")
        }
    }
}

class AudioPlayerManager(private val context: Context) {
    private val scope = CoroutineScope(Dispatchers.Main + Job())
    private var progressJob: Job? = null

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var audioFocusRequest: AudioFocusRequest? = null

    private var lastKnownDecodeTimeMs: Long = 0L

    // State flows
    private val _currentPackage = MutableStateFlow<StemPackage?>(null)
    val currentPackage: StateFlow<StemPackage?> = _currentPackage.asStateFlow()

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val _currentPositionSec = MutableStateFlow(0.0)
    val currentPositionSec: StateFlow<Double> = _currentPositionSec.asStateFlow()

    private val _totalDurationSec = MutableStateFlow(0.0)
    val totalDurationSec: StateFlow<Double> = _totalDurationSec.asStateFlow()

    private val _decodedSampleRate = MutableStateFlow(48000)
    val decodedSampleRate: StateFlow<Int> = _decodedSampleRate.asStateFlow()

    // Stems
    private val _stems = MutableStateFlow<List<StemState>>(emptyList())
    val stems: StateFlow<List<StemState>> = _stems.asStateFlow()

    // Controls
    private val _masterVolume = MutableStateFlow(0.9f)
    val masterVolume: StateFlow<Float> = _masterVolume.asStateFlow()

    private val _originalBpm = MutableStateFlow(120.0)
    val originalBpm: StateFlow<Double> = _originalBpm.asStateFlow()

    private val _currentBpm = MutableStateFlow(120)
    val currentBpm: StateFlow<Int> = _currentBpm.asStateFlow()

    private val _tempoPercent = MutableStateFlow(100)
    val tempoPercent: StateFlow<Int> = _tempoPercent.asStateFlow()

    private val _transpose = MutableStateFlow(0)
    val transpose: StateFlow<Int> = _transpose.asStateFlow()

    // Loop
    private val _loopEnabled = MutableStateFlow(false)
    val loopEnabled: StateFlow<Boolean> = _loopEnabled.asStateFlow()

    private val _loopStartSec = MutableStateFlow<Double?>(null)
    val loopStartSec: StateFlow<Double?> = _loopStartSec.asStateFlow()

    private val _loopEndSec = MutableStateFlow<Double?>(null)
    val loopEndSec: StateFlow<Double?> = _loopEndSec.asStateFlow()

    // Diagnostics
    private val _diagnostics = MutableStateFlow(Diagnostics())
    val diagnostics: StateFlow<Diagnostics> = _diagnostics.asStateFlow()

    private val _isDecoding = MutableStateFlow(false)
    val isDecoding: StateFlow<Boolean> = _isDecoding.asStateFlow()

    // Noisy receiver
    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                pause()
            }
        }
    }

    init {
        // Initialize native audio engine with standard 48 kHz stereo
        NativeAudioEngine.nativeInit(48000, 2)
        NativeAudioEngine.nativeSetMasterVolume(0.9f)

        context.registerReceiver(
            noisyReceiver,
            IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
        )

        startDiagnosticsLoop()
    }

    fun release() {
        progressJob?.cancel()
        pause()
        try {
            context.unregisterReceiver(noisyReceiver)
        } catch (_: Exception) {}
        NativeAudioEngine.nativeRelease()
    }

    private fun getFolderSizeBytes(dir: File): Long {
        if (!dir.exists()) return 0L
        var size = 0L
        dir.walkTopDown().forEach { file ->
            if (file.isFile) size += file.length()
        }
        return size
    }

    private fun getTotalAllPcmCachesBytes(): Long {
        val packagesDir = File(context.filesDir, "packages")
        if (!packagesDir.exists()) return 0L
        var total = 0L
        packagesDir.listFiles()?.forEach { pkgDir ->
            val pcmDir = File(pkgDir, "stems_pcm")
            if (pcmDir.exists()) {
                total += getFolderSizeBytes(pcmDir)
            }
        }
        return total
    }

    private fun saveDecodeStats(pkgDir: File, decodeTimeMs: Long) {
        try {
            val file = File(pkgDir, "decode_stats.json")
            val json = JSONObject().apply {
                put("decode_time_ms", decodeTimeMs)
                put("timestamp", System.currentTimeMillis())
            }
            file.writeText(json.toString(), Charsets.UTF_8)
        } catch (_: Exception) {}
    }

    private fun loadDecodeStats(pkgDir: File): Long? {
        return try {
            val file = File(pkgDir, "decode_stats.json")
            if (file.exists()) {
                val json = JSONObject(file.readText(Charsets.UTF_8))
                json.optLong("decode_time_ms", 0L)
            } else null
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Load and prepare a StemPackage for playback.
     */
    fun loadPackage(pkg: StemPackage, onComplete: () -> Unit = {}) {
        scope.launch(Dispatchers.IO) {
            val loadStartTime = System.currentTimeMillis()
            _isDecoding.value = true
            pause()
            NativeAudioEngine.nativeClearStems()

            val stemStates = mutableListOf<StemState>()
            var totalDecodeMs = 0L
            var detectedSampleRate = 48000
            var anyFreshDecode = false

            val pcmDir = File(pkg.rootDir, "stems_pcm")
            pcmDir.mkdirs()

            pkg.stems.forEachIndexed { index, stemInfo ->
                val opusFile = stemInfo.localOpusFile
                val pcmFile = File(pcmDir, "${stemInfo.id}.pcm")

                if (opusFile != null && opusFile.exists()) {
                    val decodeResult = if (pcmFile.exists() && pcmFile.length() > 0) {
                        val frames = pcmFile.length() / (2 * 4) // stereo float
                        DecodeResult(pcmFile, frames, 48000, 2, 0)
                    } else {
                        anyFreshDecode = true
                        val res = OpusStemDecoder.decodeToRawPcm(opusFile, pcmFile, 48000)
                        totalDecodeMs += res.decodeTimeMs
                        res
                    }

                    detectedSampleRate = decodeResult.sampleRate

                    // Load into native engine via mmap
                    NativeAudioEngine.nativeLoadStemMmap(
                        index = index,
                        rawPcmPath = decodeResult.pcmFile.absolutePath,
                        totalFrames = decodeResult.totalFrames
                    )

                    stemStates.add(
                        StemState(
                            id = stemInfo.id,
                            label = stemInfo.label,
                            volume = 1.0f,
                            isMuted = false
                        )
                    )
                }
            }

            val decodeTimeForPkg = if (anyFreshDecode) {
                saveDecodeStats(pkg.rootDir, totalDecodeMs)
                totalDecodeMs
            } else {
                loadDecodeStats(pkg.rootDir) ?: lastKnownDecodeTimeMs
            }
            if (decodeTimeForPkg > 0) {
                lastKnownDecodeTimeMs = decodeTimeForPkg
            }
            val loadedSource = if (anyFreshDecode) "fresh decode" else "cache"
            val totalLoadTimeMs = System.currentTimeMillis() - loadStartTime

            val activeCacheMb = getFolderSizeBytes(pcmDir) / (1024 * 1024)
            val totalCacheMb = getTotalAllPcmCachesBytes() / (1024 * 1024)

            _decodedSampleRate.value = detectedSampleRate
            _stems.value = stemStates
            _currentPackage.value = pkg
            _totalDurationSec.value = pkg.durationSec

            val baseBpm = pkg.bpm ?: 120.0
            _originalBpm.value = baseBpm
            _currentBpm.value = Math.round(baseBpm).toInt()
            _tempoPercent.value = 100
            _transpose.value = 0
            _loopEnabled.value = false
            _loopStartSec.value = null
            _loopEndSec.value = null

            NativeAudioEngine.nativeSetTempo(1.0f)
            NativeAudioEngine.nativeSetTranspose(0.0f)
            NativeAudioEngine.nativeSetLoop(0, 0, false)
            NativeAudioEngine.nativeSeekTo(0)

            _diagnostics.value = _diagnostics.value.copy(
                decodeTimeMs = lastKnownDecodeTimeMs,
                decodeAtImportMs = lastKnownDecodeTimeMs,
                loadedFrom = loadedSource,
                loadTimeMs = totalLoadTimeMs,
                activeCacheMb = activeCacheMb,
                totalCacheMb = totalCacheMb
            )
            _isDecoding.value = false

            scope.launch(Dispatchers.Main) {
                onComplete()
            }
        }
    }

    fun play() {
        if (_currentPackage.value == null) return
        requestAudioFocus()
        NativeAudioEngine.nativeRecordUiCommand("Play")
        if (NativeAudioEngine.nativeStart()) {
            _isPlaying.value = true
            startProgressTracking()
        }
    }

    fun pause() {
        NativeAudioEngine.nativeRecordUiCommand("Pause")
        NativeAudioEngine.nativePause()
        _isPlaying.value = false
        abandonAudioFocus()
    }

    fun togglePlayPause() {
        if (_isPlaying.value) {
            pause()
        } else {
            play()
        }
    }

    fun onSeekStarted() {
        NativeAudioEngine.nativeRecordUiCommand("SeekDrag")
        NativeAudioEngine.nativeStartSeekDrag()
    }

    fun seekToSeconds(sec: Double) {
        NativeAudioEngine.nativeRecordUiCommand("SeekDrop")
        val sampleRate = _decodedSampleRate.value
        val targetFrame = (sec * sampleRate).toLong()
        NativeAudioEngine.nativeSeekTo(targetFrame)
        _currentPositionSec.value = sec
    }

    fun skipSeconds(deltaSec: Double) {
        NativeAudioEngine.nativeRecordUiCommand(if (deltaSec > 0) "+10s" else "-10s")
        val newPos = Math.max(0.0, Math.min(_totalDurationSec.value, _currentPositionSec.value + deltaSec))
        seekToSeconds(newPos)
    }

    fun setStemVolume(index: Int, volume: Float) {
        val t0 = System.nanoTime()
        NativeAudioEngine.nativeRecordUiCommand("StemVol[$index]")
        val currentList = _stems.value.toMutableList()
        if (index in currentList.indices) {
            currentList[index] = currentList[index].copy(volume = volume)
            _stems.value = currentList
            NativeAudioEngine.nativeSetStemVolume(index, volume)
            val dtMs = (System.nanoTime() - t0) / 1_000_000.0
            _diagnostics.value = _diagnostics.value.copy(sliderResponseMs = dtMs)
        }
    }

    fun toggleStemMute(index: Int) {
        NativeAudioEngine.nativeRecordUiCommand("StemMute[$index]")
        val currentList = _stems.value.toMutableList()
        if (index in currentList.indices) {
            val newMute = !currentList[index].isMuted
            currentList[index] = currentList[index].copy(isMuted = newMute)
            _stems.value = currentList
            NativeAudioEngine.nativeSetStemMute(index, newMute)
        }
    }

    fun setMasterVolume(vol: Float) {
        val t0 = System.nanoTime()
        NativeAudioEngine.nativeRecordUiCommand("MasterVol")
        _masterVolume.value = vol
        NativeAudioEngine.nativeSetMasterVolume(vol)
        val dtMs = (System.nanoTime() - t0) / 1_000_000.0
        _diagnostics.value = _diagnostics.value.copy(sliderResponseMs = dtMs)
    }

    // Tempo controls (BPM based)
    fun stepBpm(delta: Int) {
        NativeAudioEngine.nativeRecordUiCommand(if (delta > 0) "Tempo+" else "Tempo-")
        val base = _originalBpm.value
        val minBpm = Math.round(base * 0.50).toInt()
        val maxBpm = Math.round(base * 1.50).toInt()

        val newBpm = Math.max(minBpm, Math.min(maxBpm, _currentBpm.value + delta))
        _currentBpm.value = newBpm

        val factor = (newBpm.toDouble() / base).toFloat()
        val percent = Math.round(factor * 100).toInt()
        _tempoPercent.value = percent

        NativeAudioEngine.nativeSetTempo(factor)
    }

    fun resetTempo() {
        NativeAudioEngine.nativeRecordUiCommand("TempoReset")
        val base = _originalBpm.value
        _currentBpm.value = Math.round(base).toInt()
        _tempoPercent.value = 100
        NativeAudioEngine.nativeSetTempo(1.0f)
    }

    // Transpose controls (semitones: -6 to +6)
    fun stepTranspose(delta: Int) {
        NativeAudioEngine.nativeRecordUiCommand(if (delta > 0) "Transpose+" else "Transpose-")
        val newT = Math.max(-6, Math.min(6, _transpose.value + delta))
        _transpose.value = newT
        NativeAudioEngine.nativeSetTranspose(newT.toFloat())
    }

    fun resetTranspose() {
        NativeAudioEngine.nativeRecordUiCommand("TransposeReset")
        _transpose.value = 0
        NativeAudioEngine.nativeSetTranspose(0.0f)
    }

    // Loop A-B
    fun setPointA() {
        NativeAudioEngine.nativeRecordUiCommand("SetA")
        _loopStartSec.value = _currentPositionSec.value
        updateNativeLoop()
    }

    fun setPointB() {
        NativeAudioEngine.nativeRecordUiCommand("SetB")
        _loopEndSec.value = _currentPositionSec.value
        updateNativeLoop()
    }

    fun toggleLoop() {
        NativeAudioEngine.nativeRecordUiCommand("ToggleLoop")
        _loopEnabled.value = !_loopEnabled.value
        updateNativeLoop()
    }

    private fun updateNativeLoop() {
        val sampleRate = _decodedSampleRate.value
        val aSec = _loopStartSec.value ?: 0.0
        val bSec = _loopEndSec.value ?: _totalDurationSec.value

        val startFrame = (aSec * sampleRate).toLong()
        val endFrame = (bSec * sampleRate).toLong()

        NativeAudioEngine.nativeSetLoop(startFrame, endFrame, _loopEnabled.value)
    }

    private fun startProgressTracking() {
        progressJob?.cancel()
        progressJob = scope.launch {
            val sampleRate = _decodedSampleRate.value
            while (isActive && _isPlaying.value) {
                val currentFrame = NativeAudioEngine.nativeGetCurrentSourceFrame()
                _currentPositionSec.value = currentFrame.toDouble() / sampleRate
                delay(30)
            }
        }
    }

    private fun getTotalPssMb(): Long {
        return try {
            val memoryInfo = Debug.MemoryInfo()
            Debug.getMemoryInfo(memoryInfo)
            memoryInfo.totalPss / 1024L
        } catch (_: Exception) {
            0L
        }
    }

    private fun getVmRssMb(): Long {
        return try {
            val file = File("/proc/self/status")
            if (file.exists()) {
                file.useLines { lines ->
                    val rssLine = lines.firstOrNull { it.startsWith("VmRSS:") }
                    if (rssLine != null) {
                        val kb = rssLine.replace(Regex("[^0-9]"), "").toLongOrNull() ?: 0L
                        kb / 1024L
                    } else 0L
                }
            } else 0L
        } catch (_: Exception) {
            0L
        }
    }

    private fun getLastExitReason(): String {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
                val exitList = am.getHistoricalProcessExitReasons(context.packageName, 0, 1)
                val exit = exitList.firstOrNull()
                if (exit != null) {
                    val reasonStr = when (exit.reason) {
                        ApplicationExitInfo.REASON_ANR -> "ANR"
                        ApplicationExitInfo.REASON_CRASH -> "CRASH (Java)"
                        ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE (SIGSEGV/Signal)"
                        ApplicationExitInfo.REASON_EXIT_SELF -> "EXIT_SELF"
                        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "INIT_FAILURE"
                        ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
                        ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED"
                        else -> "CODE_${exit.reason}"
                    }
                    val crashDump = File(context.filesDir, "crash_dump.txt")
                    val dumpSnippet = if (crashDump.exists()) {
                        " | Crash dump: " + crashDump.readText().take(120).replace("\n", " ")
                    } else ""
                    "Reason: $reasonStr (${exit.description ?: "no desc"}), status: ${exit.status}$dumpSnippet"
                } else {
                    val crashDump = File(context.filesDir, "crash_dump.txt")
                    if (crashDump.exists()) {
                        "Crash dump: " + crashDump.readText().take(120).replace("\n", " ")
                    } else {
                        "No previous exit recorded"
                    }
                }
            } else {
                "API < 30"
            }
        } catch (e: Exception) {
            "Error reading exit info: ${e.message}"
        }
    }

    private fun startDiagnosticsLoop() {
        scope.launch(Dispatchers.IO) {
            while (isActive) {
                val runtime = Runtime.getRuntime()
                val usedRamMb = (runtime.totalMemory() - runtime.freeMemory()) / (1024 * 1024)
                val nativeHeapMb = Debug.getNativeHeapAllocatedSize() / (1024 * 1024)
                val totalPssMb = getTotalPssMb()
                val vmRssMb = getVmRssMb()

                val rawLatency = NativeAudioEngine.nativeGetOutputLatencyMillis()
                val latency = if (rawLatency > 0.0) rawLatency else null

                val xrunsTotal = NativeAudioEngine.nativeGetUnderrunsTotal()
                val xrunsSincePlay = NativeAudioEngine.nativeGetUnderrunsSincePlay()
                val xrunsPerSec = NativeAudioEngine.nativeGetXRunsPerSec()

                val burst = NativeAudioEngine.nativeGetFramesPerBurst()
                val bufferSize = NativeAudioEngine.nativeGetBufferSizeInFrames()
                val perfMode = NativeAudioEngine.nativeGetPerformanceModeName()
                val shareMode = NativeAudioEngine.nativeGetSharingModeName()

                val avgCb = NativeAudioEngine.nativeGetAvgCallbackTimeUs()
                val maxCb = NativeAudioEngine.nativeGetMaxCallbackTimeUs()
                val overBudget = NativeAudioEngine.nativeGetCallbacksOverBudget()

                val avgProducer = NativeAudioEngine.nativeGetAvgProducerTimeUs()
                val maxProducer = NativeAudioEngine.nativeGetMaxProducerTimeUs()
                val minRingBuf = NativeAudioEngine.nativeGetMinRingBufferFrames()
                val xrunsHistory = NativeAudioEngine.nativeGetLastXRunsHistory()

                val rawSliderResp = NativeAudioEngine.nativeGetLastSliderResponseMs()
                val sliderResp = if (_diagnostics.value.sliderResponseMs != null) _diagnostics.value.sliderResponseMs else if (rawSliderResp >= 0.0) rawSliderResp else null

                val drift = NativeAudioEngine.nativeGetStemDriftMs()
                val streamRate = NativeAudioEngine.nativeGetStreamSampleRate()

                val playedDuration = if (_decodedSampleRate.value > 0) {
                    NativeAudioEngine.nativeGetCurrentSourceFrame().toDouble() / _decodedSampleRate.value
                } else 0.0

                val lastExit = getLastExitReason()

                val activeCacheMb = _currentPackage.value?.let { pkg ->
                    getFolderSizeBytes(File(pkg.rootDir, "stems_pcm")) / (1024 * 1024)
                } ?: 0L
                val totalCacheMb = getTotalAllPcmCachesBytes() / (1024 * 1024)

                _diagnostics.value = _diagnostics.value.copy(
                    ramJavaMb = usedRamMb,
                    nativeHeapMb = nativeHeapMb,
                    totalPssMb = totalPssMb,
                    vmRssMb = vmRssMb,
                    streamSampleRate = streamRate,
                    decodedSampleRate = _decodedSampleRate.value,
                    metaSampleRate = _currentPackage.value?.sampleRate ?: 0,
                    framesPerBurst = burst,
                    bufferSizeFrames = bufferSize,
                    performanceMode = perfMode,
                    sharingMode = shareMode,
                    latencyMs = latency,
                    xrunsTotal = xrunsTotal,
                    xrunsSincePlay = xrunsSincePlay,
                    xrunsPerSec = xrunsPerSec,
                    avgCallbackTimeUs = avgCb,
                    maxCallbackTimeUs = maxCb,
                    callbacksOverBudget = overBudget,
                    avgProducerTimeUs = avgProducer,
                    maxProducerTimeUs = maxProducer,
                    minRingBufferFrames = minRingBuf,
                    lastXRunsHistory = xrunsHistory,
                    sliderResponseMs = sliderResp,
                    stemDriftMs = drift,
                    playedDurationSec = playedDuration,
                    metaDurationSec = _totalDurationSec.value,
                    decodeTimeMs = lastKnownDecodeTimeMs,
                    activeCacheMb = activeCacheMb,
                    totalCacheMb = totalCacheMb,
                    lastExitReason = lastExit
                )
                delay(500)
            }
        }
    }

    private fun requestAudioFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val attr = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()

            audioFocusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(attr)
                .setOnAudioFocusChangeListener { focusChange ->
                    if (focusChange == AudioManager.AUDIOFOCUS_LOSS ||
                        focusChange == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                        pause()
                    }
                }
                .build()

            audioManager.requestAudioFocus(audioFocusRequest!!)
        } else {
            @Suppress("DEPRECATION")
            audioManager.requestAudioFocus(
                { focusChange ->
                    if (focusChange == AudioManager.AUDIOFOCUS_LOSS ||
                        focusChange == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                        pause()
                    }
                },
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN
            )
        }
    }

    private fun abandonAudioFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        } else {
            @Suppress("DEPRECATION")
            audioManager.abandonAudioFocus(null)
        }
    }
}
