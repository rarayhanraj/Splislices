package com.splislices.app.sync

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant

internal data class RemoteJob(val status: String, val output: String?, val message: String?)
internal enum class WorkerLight { OFFLINE, STARTING, READY, BUSY, ATTENTION }

internal data class WorkerSnapshot(
    val state: String = "offline",
    val heartbeat: Instant? = null,
    val changedAt: Instant? = null,
    val attempts: Int = 0,
    val reason: String? = null,
    val unreachable: Boolean = false,
) {
    fun light(now: Instant = Instant.now()): WorkerLight = when {
        unreachable -> WorkerLight.ATTENTION
        state == "starting" && !staleStart(now) -> WorkerLight.STARTING
        (state == "online" || state == "busy") && heartbeat?.isAfter(now.minusSeconds(90)) == true ->
            if (state == "busy") WorkerLight.BUSY else WorkerLight.READY
        reason != null || attempts >= 2 -> WorkerLight.ATTENTION
        else -> WorkerLight.OFFLINE
    }

    fun staleStart(now: Instant = Instant.now()) =
        state == "starting" && changedAt?.isBefore(now.minusSeconds(900)) == true &&
            (heartbeat == null || heartbeat.isBefore(changedAt))

    fun mayStart(now: Instant = Instant.now()) =
        !unreachable && attempts < 2 && (light(now) == WorkerLight.OFFLINE || (state == "offline" && reason != null) || staleStart(now))
}

internal fun workerError(code: String?) = when (code) {
    "quota_exhausted" -> "Kaggle GPU quota exhausted"
    "auth_failed" -> "Kaggle authentication failed"
    "api_error" -> "Kaggle API request failed"
    "network" -> "Kaggle unreachable"
    "not_configured" -> "Automatic worker startup is not configured"
    else -> null
}

internal class UploadCancelled : IOException()

internal class BackendException(val status: Int, val code: String?, message: String) : IOException(message)

internal fun interface WorkerLauncher { suspend fun start() }

internal class Backend(url: String, private val key: String, val device: String) {
    private val root = url.trimEnd('/')
    private val workerFields = "state,last_heartbeat,state_changed_at,start_attempts,last_start_error"

    private suspend fun <T> request(
        method: String, path: String, body: JSONObject? = null, header: Pair<String, String>? = null,
        upload: File? = null, progress: (Int) -> Unit = {}, shouldCancel: suspend () -> Boolean = { false }, result: (HttpURLConnection) -> T,
    ): T {
        val ctx = currentCoroutineContext()
        repeat(3) { attempt ->
            ctx.ensureActive()
            try {
                val conn = (URL(root + path).openConnection() as HttpURLConnection).apply {
                    requestMethod = method
                    instanceFollowRedirects = false
                    connectTimeout = 15_000
                    readTimeout = 45_000
                    if (!path.startsWith("/storage/v1/object/sign/")) {
                        setRequestProperty("apikey", key)
                        if (!key.startsWith("sb_publishable_")) setRequestProperty("Authorization", "Bearer $key")
                        setRequestProperty("x-device-id", device)
                    }
                    setRequestProperty("Cache-Control", if (upload != null) "max-age=0" else "no-cache")
                    setRequestProperty("Prefer", "return=representation")
                    header?.let { setRequestProperty(it.first, it.second) }
                }
                try {
                    if (upload != null) {
                        conn.doOutput = true
                        conn.setFixedLengthStreamingMode(upload.length())
                        conn.outputStream.use { out ->
                            upload.inputStream().use { input ->
                                val buffer = ByteArray(64 * 1024)
                                var bytes = 0L
                                while (true) {
                                    ctx.ensureActive()
                                    if (bytes % (1024 * 1024) == 0L && shouldCancel()) throw UploadCancelled()
                                    val count = input.read(buffer)
                                    if (count < 0) break
                                    out.write(buffer, 0, count)
                                    bytes += count
                                    progress((bytes * 100 / upload.length()).toInt())
                                }
                            }
                        }
                    } else if (body != null) {
                        val bytes = body.toString().toByteArray(Charsets.UTF_8)
                        conn.doOutput = true
                        conn.setRequestProperty("Content-Type", "application/json")
                        conn.setFixedLengthStreamingMode(bytes.size)
                        conn.outputStream.use { it.write(bytes) }
                    }
                    val status = conn.responseCode
                    if (status !in 200..299) {
                        val error = conn.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                        val code = runCatching { JSONObject(error).optString("error").ifBlank { null } }.getOrNull()
                        throw BackendException(status, code, when (status) {
                            401, 403 -> "Server denied access"
                            413 -> "File is larger than 45 MB"
                            429 -> "Server busy. Try again later"
                            409 -> "File or job already exists"
                            else -> "Server request failed ($status)"
                        })
                    }
                    return result(conn)
                } finally { conn.disconnect() }
            } catch (failure: IOException) {
                val shouldRetry = failure !is BackendException || failure.status == 429 || failure.status >= 500
                // The startup call already has a server lease; one invocation is enough.
                if (failure is UploadCancelled || !shouldRetry || attempt == 2 || path.startsWith("/functions/")) throw failure
                delay(1_000L shl attempt)
            } catch (cancelled: CancellationException) { throw cancelled }
        }
        error("Unreachable")
    }

    private suspend fun get(path: String) = request("GET", path) {
        JSONArray(it.inputStream.bufferedReader().use { stream -> stream.readText() })
    }

    private suspend fun function(body: JSONObject = JSONObject()) =
        request("POST", "/functions/v1/start-worker", body) {
            JSONObject(it.inputStream.bufferedReader().use { stream -> stream.readText() })
        }

    val launcher = WorkerLauncher { function(); Unit }

    suspend fun worker(): WorkerSnapshot {
        val row = get("/rest/v1/worker_status?id=eq.1&select=$workerFields").getJSONObject(0)
        return WorkerSnapshot(row.getString("state"), row.text("last_heartbeat")?.let(Instant::parse),
            row.text("state_changed_at")?.let(Instant::parse), row.optInt("start_attempts"), row.text("last_start_error"))
    }

    suspend fun jobs(): Map<String, RemoteJob> {
        val rows = get("/rest/v1/jobs?select=id,status,output_path,error")
        return (0 until rows.length()).associate { index ->
            val row = rows.getJSONObject(index)
            row.getString("id") to RemoteJob(row.getString("status"), row.text("output_path"), row.text("error"))
        }
    }

    suspend fun upload(path: String, file: File, mime: String, progress: (Int) -> Unit,
        shouldCancel: suspend () -> Boolean = { false }) {
        try {
            request("POST", "/storage/v1/object/inputs/$path", header = "Content-Type" to mime,
                upload = file, progress = progress, shouldCancel = shouldCancel) { it.inputStream.close() }
        } catch (failure: BackendException) {
            // Same UUID + immutable private path: the first upload may have succeeded before a disconnect.
            if (failure.status != 409 && failure.code !in setOf("Duplicate", "ResourceAlreadyExists")) throw failure
        }
    }

    suspend fun create(job: PendingJob, path: String) {
        val body = JSONObject().put("id", job.remoteId).put("device_id", device).put("status", "queued")
            .put("model", job.model).put("language", job.language).put("original_filename", job.fileName).put("input_path", path)
        try { request("POST", "/rest/v1/jobs", body) { it.inputStream.close() } }
        catch (failure: BackendException) { if (failure.status != 409) throw failure }
    }

    suspend fun download(jobId: String, file: File, progress: (Int) -> Unit) {
        val context = currentCoroutineContext()
        val signedPath = action("download", jobId).getString("path")
        require(signedPath.startsWith("/storage/v1/object/sign/outputs/")) { "Invalid download link" }
        request("GET", signedPath, header = "Accept-Encoding" to "identity") { conn ->
            val total = conn.contentLengthLong
            file.outputStream().use { out ->
                conn.inputStream.use { input ->
                    val buffer = ByteArray(64 * 1024)
                    var bytes = 0L
                    while (true) {
                        context.ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        bytes += count
                        require(bytes <= MAX_AUDIO_BYTES) { "Package is too large" }
                        out.write(buffer, 0, count)
                        if (total > 0) progress((bytes * 100 / total).toInt())
                    }
                    if (total > 0 && bytes != total) throw IOException("Download interrupted")
                }
            }
        }

    }

    suspend fun action(action: String, id: String, path: String? = null) =
        function(JSONObject().put("action", action).put("job", id).apply { path?.let { put("path", it) } })

    private fun JSONObject.text(name: String) = if (isNull(name)) null else optString(name).ifBlank { null }
}

