package com.splislices.app.package_loader

import android.content.Context
import android.net.Uri
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.util.zip.ZipInputStream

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
    val rootDir: File
)

object StemPackageLoader {
    private const val TAG = "StemPackageLoader"

    /**
     * Unpack a .stempack.zip from an InputStream (such as SAF Uri or local file)
     * into context.filesDir/packages/<songId>/
     */
    fun unpackZip(context: Context, inputStream: InputStream): StemPackage {
        val tempDir = File(context.cacheDir, "temp_unpack_${System.currentTimeMillis()}")
        tempDir.mkdirs()

        try {
            val zis = ZipInputStream(inputStream)
            var entry = zis.nextEntry
            val buffer = ByteArray(65536)

            while (entry != null) {
                val outFile = File(tempDir, entry.name)
                if (entry.isDirectory) {
                    outFile.mkdirs()
                } else {
                    outFile.parentFile?.mkdirs()
                    FileOutputStream(outFile).use { fos ->
                        var len: Int
                        while (zis.read(buffer).also { len = it } > 0) {
                            fos.write(buffer, 0, len)
                        }
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
            zis.close()

            val metaFile = File(tempDir, "meta.json")
            if (!metaFile.exists()) {
                throw IllegalArgumentException("Invalid stempack: meta.json not found!")
            }

            val metaJson = JSONObject(metaFile.readText(Charsets.UTF_8))
            val songId = metaJson.getString("song_id")

            // Destination directory
            val targetDir = File(File(context.filesDir, "packages"), songId)
            if (targetDir.exists()) {
                targetDir.deleteRecursively()
            }
            targetDir.mkdirs()

            tempDir.copyRecursively(targetDir, overwrite = true)
            tempDir.deleteRecursively()

            return parsePackage(targetDir)
        } catch (e: Exception) {
            tempDir.deleteRecursively()
            throw e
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
        val schemaVer = json.optString("schema_version", "1.0.0")
        val songId = json.getString("song_id")
        val title = json.optString("title", "Unknown Title")
        val artist = json.optString("artist", "Unknown Artist")
        val sourceFilename = json.optString("source_filename", "")
        val durationSec = json.optDouble("duration_sec", 0.0)
        val sampleRate = json.optInt("sample_rate", 44100)
        val bpm = if (json.has("bpm") && !json.isNull("bpm")) json.getDouble("bpm") else null
        val key = if (json.has("key") && !json.isNull("key")) json.getString("key") else null

        val modelObj = json.optJSONObject("model")
        val modelId = modelObj?.optString("id", "bs_roformer_sw") ?: "bs_roformer_sw"
        val modelName = modelObj?.optString("name", "BS-RoFormer") ?: "BS-RoFormer"
        val opusBitrate = json.optInt("opus_bitrate_kbps", 160)

        val stemsArray = json.getJSONArray("stems")
        val stemsList = mutableListOf<StemInfo>()

        for (i in 0 until stemsArray.length()) {
            val sObj = stemsArray.getJSONObject(i)
            val stemId = sObj.getString("id")
            val stemRelFile = sObj.getString("file")
            val stemLabel = sObj.optString("label", stemId.replaceFirstChar { it.uppercase() })

            val stemOpus = File(packageDir, stemRelFile)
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
            rootDir = packageDir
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
            if (dir.isDirectory && File(dir, "meta.json").exists()) {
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
