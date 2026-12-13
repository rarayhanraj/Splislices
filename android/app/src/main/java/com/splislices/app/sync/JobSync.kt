package com.splislices.app.sync

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaCodec
import androidx.work.ForegroundInfo
import androidx.work.OutOfQuotaPolicy
import com.splislices.app.MainActivity
import com.splislices.app.R
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import java.util.zip.ZipException
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Update
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.splislices.app.BuildConfig
import com.splislices.app.library.LibraryDatabase
import com.splislices.app.library.installPackage
import com.splislices.app.library.packageWrites
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.util.UUID
import java.util.concurrent.TimeUnit

@Entity(tableName = "pending_jobs")
internal data class PendingJob(
    @PrimaryKey val id: String,
    val remoteId: String,
    val kind: String,
    val songId: String?,
    val model: String,
    val language: String,
    val originalPath: String,
    val fileName: String,
    val bytes: Long,
    val status: String,
    val error: String?,
    val createdAt: Long,
    val updatedAt: Long,
) {
    val importFailed get() = status == "failed" &&
        (error?.startsWith("Import: ") == true || error == "Could not import the downloaded package")
    val title get() = fileName.substringBeforeLast('.')
    val ext get() = File(originalPath).extension
    fun path(device: String) = "$device/$remoteId/source.$ext"
    fun state(status: String, error: String? = null) =
        copy(status = status, error = error, updatedAt = System.currentTimeMillis())
}

@Dao
internal interface PendingDao {
    @Query("SELECT * FROM pending_jobs ORDER BY createdAt DESC")
    fun observe(): Flow<List<PendingJob>>
    @Query("SELECT * FROM pending_jobs ORDER BY createdAt")
    suspend fun all(): List<PendingJob>
    @Query("SELECT * FROM pending_jobs WHERE id = :id")
    suspend fun find(id: String): PendingJob?
    @Insert suspend fun add(job: PendingJob)
    @Update suspend fun update(job: PendingJob)
    @Query("UPDATE pending_jobs SET status = :next, updatedAt = :now, error = :error WHERE id = :id AND status = :prior")
    suspend fun transition(id: String, prior: String, next: String, now: Long, error: String? = null): Int
    @Query("DELETE FROM pending_jobs WHERE id = :id")
    suspend fun delete(id: String)
}

internal fun displayedStatus(remote: String, local: String) = when (remote) {
    "queued", "processing", "failed", "cancelled" -> remote
    "done" -> if (local == "imported") local else "downloading"
    else -> local
}

internal suspend fun startIfNeeded(snapshot: WorkerSnapshot, launcher: WorkerLauncher): Boolean {
    if (!snapshot.mayStart()) return false
    launcher.start()
    return true
}

internal fun retryJob(job: PendingJob, id: String = UUID.randomUUID().toString()) =
    job.copy(remoteId = id).state("retrying")

private val Context.syncPrefs by preferencesDataStore("sync")
private val deviceKey = stringPreferencesKey("device_id")

internal class JobSync private constructor(private val context: Context) {
    private val db = LibraryDatabase.get(context)
    private val queue = db.pending()
    private val lock = Mutex()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val _worker = MutableStateFlow(WorkerSnapshot())
    val worker = _worker.asStateFlow()
    private val _progress = MutableStateFlow<Map<String, Int>>(emptyMap())
    val progress = _progress.asStateFlow()
    private val _device = MutableStateFlow("")
    val device = _device.asStateFlow()

    suspend fun id(): String {
        if (_device.value.isNotBlank()) return _device.value
        return context.syncPrefs.edit { if (it[deviceKey] == null) it[deviceKey] = UUID.randomUUID().toString() }
            .get(deviceKey)!!.also { _device.value = it }
    }

    private suspend fun api() = Backend(BuildConfig.SUPABASE_URL, BuildConfig.SUPABASE_ANON_KEY, id())

    suspend fun add(source: SourceAudio, model: String, language: String) {
        val file = requireNotNull(source.local)
        val now = System.currentTimeMillis()
        val id = file.parentFile!!.name
        queue.add(PendingJob(id, id, "new", null, model, language,
            file.absolutePath, source.name.take(255), file.length(), "uploading", null, now, now))
        schedule()
    }

    suspend fun cancel(job: PendingJob) {
        val current = queue.find(job.id) ?: return
        if (current.status !in setOf("uploading", "queued", "processing", "retrying")) return
        queue.transition(current.id, current.status, "cancelling", System.currentTimeMillis())
        schedule()
    }

    suspend fun remove(job: PendingJob) {
        lock.withLock {
            val current = queue.find(job.id) ?: return
            if (current.status == "failed") queue.update(current.state("removing"))
        }
        schedule()
    }

    suspend fun retry(job: PendingJob) {
        lock.withLock {
            val current = queue.find(job.id) ?: return
            if (current.status == "failed") {
                if (current.importFailed) queue.update(current.state("preparing"))
                else queue.update(retryJob(current).copy(error = current.remoteId))
            }
        }
        schedule()
    }

    private fun archive(job: PendingJob) = File(File(context.filesDir, "pending-packages"), job.remoteId + ".zip")

    fun schedule() {
        val wm = WorkManager.getInstance(context)
        // Durable safety net for process death and a queue insertion racing a finishing sync.
        val periodic = PeriodicWorkRequestBuilder<QueueRecoveryWorker>(15, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
        wm.enqueueUniquePeriodicWork("processing-queue-recovery", ExistingPeriodicWorkPolicy.UPDATE, periodic)
        enqueue()
    }

    internal fun enqueue() {
        wake.trySend(Unit)
        val wm = WorkManager.getInstance(context)
        val work = OneTimeWorkRequestBuilder<QueueSyncWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.SECONDS).build()
        wm.enqueueUniqueWork("processing-queue", ExistingWorkPolicy.KEEP, work)
    }

    suspend fun waitForNextCheck() {
        withTimeoutOrNull(300_000) { wake.receive() }
    }

    suspend fun hasActiveJobs() = queue.all().any { it.status != "failed" }

    suspend fun check(tryStart: Boolean = true, transfer: Boolean = true): Boolean = withContext(Dispatchers.IO) {
        if (!transfer) {
            observe(tryStart)
            return@withContext false
        }
        lock.withLock {
            val backend = api()
            try {
                val remote = backend.jobs()
                _worker.value = backend.worker()
                var hasQueue = false
                // Register all uploads before decoding downloads, so jobs can run on Kaggle while
                // this phone prepares an earlier result.
                for (item in queue.all().sortedBy { it.status !in setOf("uploading", "retrying") }) {
                    val job = queue.find(item.id) ?: continue
                    val server = remote[job.remoteId]
                    if (tryStart && hasQueue && job.status !in setOf("uploading", "retrying")) {
                        tryStart(backend)
                        hasQueue = false
                    }
                    try {
                        when (job.status) {
                            "cancelling" -> {
                                try { backend.action("cancel", job.remoteId, job.path(backend.device)) }
                                catch (e: BackendException) {
                                    if (e.status != 409) throw e
                                    queue.update(job.state("downloading"))
                                    continue
                                }
                                discard(job)
                            }
                            "removing" -> {
                                backend.action("remove", job.remoteId)
                                discard(job)
                            }
                            "retrying" -> {
                                job.error?.let { backend.action("remove", it) }
                                queue.update(job.state("uploading"))
                                hasQueue = upload(backend, job.state("uploading")) || hasQueue
                            }
                            "imported" -> complete(backend, job, server?.output)
                            "failed" -> Unit
                            else -> {
                                val state = server?.let { displayedStatus(it.status, job.status) } ?: job.status
                                when (state) {
                                    "uploading" -> hasQueue = upload(backend, job) || hasQueue
                                    "queued", "processing" -> {
                                        if (job.status != state) queue.transition(job.id, job.status, state, System.currentTimeMillis())
                                        if (state == "queued" && server != null) hasQueue = true
                                        if (server == null) queue.transition(job.id, state, "failed", System.currentTimeMillis(), "Job is no longer on the server")
                                    }
                                    "failed" -> queue.transition(job.id, job.status, "failed", System.currentTimeMillis(), server?.message ?: "Audio processing failed")
                                    "cancelled" -> discard(job)
                                    "downloading" -> if (server?.output != null) download(backend, job, server.output)
                                        else queue.update(job.state("failed", "Package is no longer on the server"))
                                }
                            }
                        }
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (failure: BackendException) {
                        if (failure.status in setOf(400, 403, 413, 415) && job.status == "uploading")
                            queue.transition(job.id, job.status, "failed", System.currentTimeMillis(), failure.message)
                        else if (failure.status in setOf(404, 410) && job.status in setOf("downloading", "preparing"))
                            queue.update(job.state("failed", "Package is no longer on the server"))
                        else _worker.value = _worker.value.copy(unreachable = true)
                    } catch (_: IOException) {
                        _worker.value = _worker.value.copy(unreachable = true)
                    }
                }
                if (tryStart && hasQueue) tryStart(backend)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                _worker.value = _worker.value.copy(unreachable = true)
            }
            queue.all().any { it.status != "failed" }
        }
    }

    private suspend fun observe(tryStart: Boolean) {
        val backend = api()
        try {
            _worker.value = backend.worker()
            if (tryStart && backend.jobs().values.any { it.status == "queued" }) tryStart(backend)
        } catch (c: CancellationException) { throw c }
        catch (_: Exception) { _worker.value = _worker.value.copy(unreachable = true) }
    }

    private suspend fun tryStart(backend: Backend) {
        try { if (!startIfNeeded(_worker.value, backend.launcher)) return }
        catch (c: CancellationException) { throw c }
        catch (e: IOException) {
            _worker.value = _worker.value.copy(state = "offline", reason = (e as? BackendException)?.code ?: "network")
            return
        }
        _worker.value = backend.worker()
    }

    private suspend fun upload(backend: Backend, job: PendingJob): Boolean {
        val source = File(job.originalPath)
        if (!source.isFile) {
            queue.transition(job.id, "uploading", "failed", System.currentTimeMillis(), "Original audio is missing")
            return false
        }
        val path = job.path(backend.device)
        try {
            backend.upload(path, source, audioTypes.getValue(job.ext),
                progress = { percent -> _progress.update { it + (job.id to percent) } },
                shouldCancel = { queue.find(job.id)?.status == "cancelling" })
        } catch (e: UploadCancelled) { return false }
        if (queue.find(job.id)?.status == "cancelling") return false
        backend.create(job, path)
        queue.transition(job.id, "uploading", "queued", System.currentTimeMillis())
        _progress.update { it - job.id }
        return true
    }

    private suspend fun download(backend: Backend, job: PendingJob, path: String) {
        require(path == backend.device + "/" + job.remoteId + "/result.stempack.zip") { "Unexpected storage path" }
        val ready = archive(job)
        val scope = currentCoroutineContext()
        try {
            if (!db.songs().containsVersion(job.remoteId)) {
                keepCompletedArchive(ready) { partial ->
                    if (job.status != "downloading" &&
                        queue.transition(job.id, job.status, "downloading", System.currentTimeMillis()) == 0)
                        return@keepCompletedArchive false
                    backend.download(job.remoteId, partial) { percent -> _progress.update { it + (job.id to percent) } }
                    true
                }
                if (!ready.isFile) return
            }
            _progress.update { it - job.id }
            queue.update(job.state("preparing"))
            packageWrites.withLock {
                if (!db.songs().containsVersion(job.remoteId)) {
                    try {
                        ready.inputStream().use {
                            installPackage(context, db, it, job.songId, job.songId?.let { job.remoteId },
                                checkCancelled = { scope.ensureActive() },
                                onProgress = { percent -> _progress.update { it + (job.id to percent) } },
                                expectedSongId = job.remoteId)
                        }
                    } catch (c: CancellationException) { throw c }
                    catch (failure: Exception) {
                        if (failure is ZipException) ready.delete()
                        queue.update(job.state("failed", "Import: " + importFailure(failure)))
                        return
                    }
                }
                val original = File(job.originalPath)
                if (job.kind == "new" && original.isFile) {
                    val target = File(File(context.filesDir, "originals"), job.remoteId)
                    if (original.parentFile != target && !target.exists()) Files.move(original.parentFile!!.toPath(), target.toPath(), ATOMIC_MOVE)
                }
                queue.update(job.state("imported"))
            }
            complete(backend, job, path)
        } finally {
            _progress.update { it - job.id }
        }
    }

    private suspend fun complete(backend: Backend, job: PendingJob, path: String?) {
        backend.action("ack", job.remoteId)
        if (path != null) backend.action("delete_output", job.remoteId)
        archive(job).delete()
        queue.delete(job.id)
    }

    private suspend fun discard(job: PendingJob) {
        archive(job).delete()
        if (job.kind == "new") File(job.originalPath).parentFile?.deleteRecursively()
        _progress.update { it - job.id }
        queue.delete(job.id)
    }

    companion object {
        @Volatile private var instance: JobSync? = null
        fun get(context: Context): JobSync = instance ?: synchronized(this) {
            instance ?: JobSync(context.applicationContext).also { instance = it }
        }
    }
}

internal suspend fun keepCompletedArchive(ready: File, download: suspend (File) -> Boolean) {
    if (ready.isFile) return
    val directory = requireNotNull(ready.parentFile)
    if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Cannot create download folder")
    val partial = File(directory, ready.name + ".partial")
    try {
        if (download(partial)) Files.move(partial.toPath(), ready.toPath(), ATOMIC_MOVE)
    } finally {
        partial.delete()
    }
}

private fun importFailure(error: Exception): String {
    val message = error.message.orEmpty()
    return when {
        message.startsWith("Not enough free storage for audio.") -> message
        message.contains("ENOSPC") -> "Not enough free storage to prepare audio."
        error is ZipException -> "The downloaded package is damaged. Tap Retry to download it again."
        error is MediaCodec.CodecException -> "Android could not decode an audio track (" + error.errorCode + ")."
        message.contains("duration", ignoreCase = true) -> "An audio track duration does not match the package."
        message.contains("decoder", ignoreCase = true) || message.contains("PCM") ->
            "The audio decoder could not finish preparing a track."
        error is IllegalArgumentException || error is org.json.JSONException ->
            "The package contains invalid or unsupported data."
        error is IOException -> "Could not read or write the package on this device."
        else -> "Could not install the downloaded package (" + error.javaClass.simpleName + ")."
    }
}

class QueueRecoveryWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val sync = JobSync.get(applicationContext)
        if (sync.hasActiveJobs()) sync.enqueue()
        return Result.success()
    }
}

class QueueSyncWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun getForegroundInfo(): ForegroundInfo {
        val context = applicationContext
        val manager = context.getSystemService(NotificationManager::class.java)
        val channel = "processing_sync"
        manager.createNotificationChannel(NotificationChannel(channel,
            context.getString(R.string.queue_sync_channel), NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = Notification.Builder(context, channel)
            .setSmallIcon(R.drawable.fig_download)
            .setContentTitle(context.getString(R.string.queue_sync_title))
            .setContentText(context.getString(R.string.queue_sync_message))
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
        return ForegroundInfo(51, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    override suspend fun doWork(): Result {
        val sync = JobSync.get(applicationContext)
        if (!sync.hasActiveJobs()) return Result.success()
        val foreground = try {
            setForeground(getForegroundInfo())
            true
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: IllegalStateException) { false }
        // If Android declines a background service start, persist and retry through WorkManager.
        val stopAt = android.os.SystemClock.elapsedRealtime() + TimeUnit.MINUTES.toMillis(25)
        do {
            if (!sync.check()) return Result.success()
            if (!foreground || android.os.SystemClock.elapsedRealtime() >= stopAt) break
            sync.waitForNextCheck()
        } while (android.os.SystemClock.elapsedRealtime() < stopAt)
        return Result.retry()
    }
}
