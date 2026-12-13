package com.splislices.app.sync

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.RandomAccessFile
import java.util.Locale
import java.util.UUID

internal const val MAX_AUDIO_BYTES = 45L * 1024 * 1024
internal const val MAX_AUDIO_MILLIS = 15L * 60 * 1000
internal val audioTypes = mapOf(
    "mp3" to "audio/mpeg", "m4a" to "audio/mp4", "wav" to "audio/wav",
    "flac" to "audio/flac", "aiff" to "audio/aiff", "aif" to "audio/aiff",
    "ogg" to "audio/ogg", "oga" to "audio/ogg", "opus" to "audio/ogg",
)

internal data class SourceAudio(
    val name: String, val format: String, val millis: Long?, val bytes: Long?,
    val local: File? = null, val error: String? = null,
)

internal fun sourceError(ext: String, size: Long?, duration: Long?): String? = when {
    ext !in audioTypes -> "Unsupported audio format. Choose MP3, M4A, WAV, FLAC, AIFF or OGG."
    size != null && size > MAX_AUDIO_BYTES -> "File is larger than 45 MB. Convert to MP3 or M4A and try again."
    duration != null && duration > MAX_AUDIO_MILLIS -> "Audio is longer than 15 minutes."
    size == null || size <= 0 || duration == null || duration <= 0 -> "This audio file cannot be read."
    else -> null
}

internal fun inspectName(context: Context, uri: Uri): Pair<String, Long?> =
    runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
            null, null, null)?.use {
            if (it.moveToFirst()) (it.getString(0) ?: uri.lastPathSegment.orEmpty()) to
                (if (it.isNull(1)) null else it.getLong(1)) else null
        }
    }.getOrNull() ?: (uri.lastPathSegment.orEmpty() to null)

internal suspend fun prepareAudio(context: Context, uri: Uri, name: String, hintBytes: Long?): SourceAudio {
    val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
    val initial = SourceAudio(name, ext.uppercase(Locale.ROOT), null, hintBytes)
    if (ext !in audioTypes || (hintBytes ?: 0) > MAX_AUDIO_BYTES)
        return initial.copy(error = sourceError(ext, hintBytes, null))
    val dir = File(File(context.filesDir, "originals"), UUID.randomUUID().toString())
    val output = File(dir, "source.$ext")
    var keep = false
    val ctx = currentCoroutineContext()
    try {
        check(dir.mkdirs())
        var count = 0L
        requireNotNull(context.contentResolver.openInputStream(uri)).use { input ->
            output.outputStream().use { sink ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    ctx.ensureActive()
                    val read = input.read(buffer)
                    if (read < 0) break
                    count += read
                    if (count > MAX_AUDIO_BYTES) return initial.copy(bytes = count, error = sourceError(ext, count, null))
                    sink.write(buffer, 0, read)
                }
            }
        }
        val duration = if (ext == "aiff" || ext == "aif") aiffDuration(output) else runCatching {
            MediaMetadataRetriever().use {
                it.setDataSource(output.absolutePath)
                it.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
            }
        }.getOrNull()
        val error = sourceError(ext, count, duration)
        keep = error == null
        return initial.copy(millis = duration, bytes = count, local = output.takeIf { keep }, error = error)
    } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
    catch (_: Exception) {
        return initial.copy(error = "This audio file cannot be read.")
    } finally {
        if (!keep) dir.deleteRecursively()
    }
}

// Android's metadata parser need not recognize AIFF. Read its standard COMM chunk.
internal fun aiffDuration(file: File): Long? = runCatching {
    RandomAccessFile(file, "r").use { input ->
        if (input.readInt() != 0x464f524d) return null // FORM
        val end = (8 + Integer.toUnsignedLong(input.readInt())).coerceAtMost(input.length())
        if (input.readInt() !in listOf(0x41494646, 0x41494643)) return null // AIFF/AIFC
        while (input.filePointer + 8 <= end) {
            val type = input.readInt()
            val length = Integer.toUnsignedLong(input.readInt())
            val offset = input.filePointer
            if (offset + length > end) return null
            if (type == 0x434f4d4d && length >= 18) { // COMM
                val channels = input.readUnsignedShort()
                val frames = Integer.toUnsignedLong(input.readInt())
                val bits = input.readUnsignedShort()
                val exponent = input.readUnsignedShort()
                val mantissa = input.readLong().toULong().toDouble()
                val rate = Math.scalb(mantissa, exponent - 16383 - 63)
                if (channels == 0 || bits == 0 || rate !in 1.0..768000.0) return null
                return (frames * 1000.0 / rate).toLong()
            }
            input.seek(offset + length + (length % 2))
        }
        null
    }
}.getOrNull()

