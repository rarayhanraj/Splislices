package com.splislices.app.package_loader

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.zip.ZipFile
import com.splislices.app.audio.OpusStemDecoder

data class StemInfo(
    val id: String,
    val file: String,
    val label: String,
    var localOpusFile: File? = null,
    var localPcmFile: File? = null
)

data class StemPackage(
    val schemaVersion: String,
    val songId: String,
    val title: String,
    val artist: String,
    val sourceFilename: String,
    val durationSec: Double,
    val sampleRate: Int,
    val bpm: Double?,
    val key: String?,
    val modelId: String,
    val modelName: String,
    val opusBitrateKbps: Int,
    val stems: List<StemInfo>,
    val rootDir: File,
    val album: String = "",
    val processedAt: String? = null
)

object StemPackageLoader {
    private const val TAG = "StemPackageLoader"
    private const val MAX_ARCHIVE_BYTES = 60L * 1024 * 1024

    /**
     * Unpack a .stempack.zip from an InputStream (such as SAF Uri or local file)
     * into context.filesDir/packages/<songId>/
     */
    fun unpackZip(
        context: Context, inputStream: InputStream, versionId: String? = null,
        checkCancelled: () -> Unit = {}, onProgress: (Int) -> Unit = {},
    ): StemPackage {
        val packages = File(context.filesDir, "packages")
        check(packages.isDirectory || packages.mkdirs()) { "Cannot create package storage" }
        val stage = Files.createTempDirectory(packages.toPath(), ".import-").toFile()
        try {
            val archive = File(stage, ".package.zip")
            inputStream.use { source ->
                archive.outputStream().use { sink ->
                    val buffer = ByteArray(64 * 1024)
                    var bytes = 0L
                    while (true) {
                        checkCancelled()
                        val count = source.read(buffer)
                        if (count < 0) break
                        bytes += count
                        require(bytes <= MAX_ARCHIVE_BYTES) { "Package is too large" }
                        sink.write(buffer, 0, count)
                    }
                }
            }
            val entries = mutableSetOf<String>()
            var totalBytes = 0L
            ZipFile(archive).use { zip ->
                val buffer = ByteArray(64 * 1024)
                for (entry in zip.entries()) {
                    if (!entry.isDirectory) {
                        require(entry.name in setOf("meta.json", "chords.json", "lyrics.json") ||
                            entry.name.matches(Regex("stems/[a-z0-9_]+[.]opus"))) {
                            "Unsupported package entry: ${entry.name}"
                        }
                        require(entries.add(entry.name)) { "Duplicate package entry: ${entry.name}" }
                        val out = File(stage, entry.name)
                        out.parentFile?.mkdirs()
                        val checksum = java.util.zip.CRC32()
                        zip.getInputStream(entry).use { source ->
                            out.outputStream().use { sink ->
                                while (true) {
                                    checkCancelled()
                                    val count = source.read(buffer)
                                    if (count < 0) break
                                    totalBytes += count
                                    require(totalBytes <= MAX_ARCHIVE_BYTES) { "Package is too large" }
                                    checksum.update(buffer, 0, count)
                                    sink.write(buffer, 0, count)
                                }
                            }
                        }
                        require(checksum.value == entry.crc && out.length() == entry.size) { "Damaged package entry" }
                    }
                }
            }
            check(archive.delete()) { "Cannot remove temporary archive" }
            val pkg = parsePackage(stage)
            for ((name, array) in listOf("chords.json" to "segments", "lyrics.json" to "lines")) {
                val document = JSONObject(File(stage, name).readText())
                require(document.getString("schema_version") == pkg.schemaVersion) { "Incompatible $name" }
                document.getJSONArray(array)
            }
            val destination = File(packages, versionId ?: pkg.songId)
            require(!destination.exists()) { "This package is already in your library" }
            val pcm = File(stage, "stems_pcm")
            check(pcm.mkdir()) { "Cannot create decoded audio storage" }
            OpusStemDecoder.requireCacheSpace(pcm, pkg.durationSec, pkg.stems.size)
            var decodeTime = 0L
            for ((index, stem) in pkg.stems.withIndex()) {
                val result = OpusStemDecoder.decodeToRawPcm(
                    requireNotNull(stem.localOpusFile), requireNotNull(stem.localPcmFile),
                    expectedSeconds = pkg.durationSec, checkCancelled = checkCancelled,
                ) { frames ->
                    val fraction = (frames / (48_000 * pkg.durationSec)).coerceIn(0.0, 1.0)
                    onProgress(((index + fraction) * 100 / pkg.stems.size).toInt().coerceAtMost(99))
                }
                require(result.totalFrames > 0 && result.channels == 2 && result.sampleRate == 48_000) {
                    "Invalid audio in ${stem.file}"
                }
                val decodedSeconds = result.totalFrames.toDouble() / result.sampleRate
                require(kotlin.math.abs(decodedSeconds - pkg.durationSec) <= 1.0) {
                    "Audio duration differs from package metadata"
                }
                decodeTime += result.decodeTimeMs
            }
            checkCancelled()
            File(stage, "decode_stats.json").writeText(JSONObject().put("decode_time_ms", decodeTime).toString())
            // The stage is invisible to Library and sits on the same filesystem as the destination.
            synchronized(this) {
                require(!destination.exists()) { "This package is already in your library" }
                Files.move(stage.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE)
            }
            return parsePackage(destination)
        } finally {
            stage.deleteRecursively()
        }
    }

    /**
     * Parse an already unpacked stempack directory.
     */
    fun parsePackage(packageDir: File): StemPackage {
        val metaFile = File(packageDir, "meta.json")
        if (!metaFile.exists()) {
            throw IllegalArgumentException("meta.json missing in ${packageDir.absolutePath}")
        }

        val json = JSONObject(metaFile.readText(Charsets.UTF_8))
        val schemaVer = json.getString("schema_version").also {
            require(it in setOf("1.0.0", "1.1.0")) { "Unsupported package schema: $it" }
        }
        val songId = json.getString("song_id").also {
            require(UUID.fromString(it).toString().equals(it, ignoreCase = true)) { "Invalid song ID" }
        }
        val title = json.optString("title", "Unknown Title")
        val artist = json.optString("artist", "Unknown Artist")
        val sourceFilename = json.optString("source_filename", "")
        val durationSec = json.optDouble("duration_sec", 0.0)
        require(durationSec.isFinite() && durationSec > 0 && durationSec <= 900) { "Invalid song duration" }
        val sampleRate = json.optInt("sample_rate", 44100)
        val bpm = if (json.has("bpm") && !json.isNull("bpm")) json.getDouble("bpm") else null
        val key = if (json.has("key") && !json.isNull("key")) json.getString("key") else null

        val modelObj = json.optJSONObject("model")
        val modelId = modelObj?.optString("id", "bs_roformer_sw") ?: "bs_roformer_sw"
        val modelName = modelObj?.optString("name", "BS-RoFormer") ?: "BS-RoFormer"
        val opusBitrate = json.optInt("opus_bitrate_kbps", 160)

        val stemsArray = json.getJSONArray("stems")
        require(stemsArray.length() in 1..6) { "Invalid stem count" }
        val stemIds = mutableSetOf<String>()
        val stemsList = mutableListOf<StemInfo>()

        for (i in 0 until stemsArray.length()) {
            val sObj = stemsArray.getJSONObject(i)
            val stemId = sObj.getString("id")
            require(stemId.matches(Regex("[a-z0-9_]+")) && stemIds.add(stemId)) { "Invalid or duplicate stem ID" }
            val stemRelFile = sObj.getString("file")
            require(stemRelFile == "stems/$stemId.opus") { "Invalid path for $stemId" }
            val stemLabel = sObj.optString("label", stemId.replaceFirstChar { it.uppercase() })

            val stemOpus = File(packageDir, stemRelFile)
            require(stemOpus.isFile && stemOpus.length() > 0) { "Missing audio for $stemId" }
            val stemPcm = File(packageDir, "stems_pcm/${stemId}.pcm")

            stemsList.add(
                StemInfo(
                    id = stemId,
                    file = stemRelFile,
                    label = stemLabel,
                    localOpusFile = stemOpus,
                    localPcmFile = stemPcm
                )
            )
        }

        return StemPackage(
            schemaVersion = schemaVer,
            songId = songId,
            title = title,
            artist = artist,
            sourceFilename = sourceFilename,
            durationSec = durationSec,
            sampleRate = sampleRate,
            bpm = bpm,
            key = key,
            modelId = modelId,
            modelName = modelName,
            opusBitrateKbps = opusBitrate,
            stems = stemsList,
            rootDir = packageDir,
            album = json.optString("album", ""),
            processedAt = json.optString("processed_at").takeIf { it.isNotBlank() && it != "null" }
        )
    }

    /**
     * List all unpacked packages available in context.filesDir/packages/
     */
    fun listInstalledPackages(context: Context): List<StemPackage> {
        val packagesDir = File(context.filesDir, "packages")
        if (!packagesDir.exists() || !packagesDir.isDirectory) {
            return emptyList()
        }

        val list = mutableListOf<StemPackage>()
        packagesDir.listFiles()?.forEach { dir ->
            if (dir.isDirectory && !dir.name.startsWith(".") && File(dir, "meta.json").exists()) {
                try {
                    list.add(parsePackage(dir))
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to parse package in ${dir.name}: ${e.message}")
                }
            }
        }
        return list
    }
}
