package com.splislices.app

import com.splislices.app.sync.*
import java.net.ServerSocket
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class BackendSyncTest {
    private val now = Instant.now()

    @Test fun validationRejectsOversizeDurationAndUnreadable() {
        assertNull(sourceError("m4a", MAX_AUDIO_BYTES, MAX_AUDIO_MILLIS))
        assertTrue(sourceError("wav", MAX_AUDIO_BYTES + 1, 1)!!.contains("45 MB"))
        assertTrue(sourceError("mp3", 8, MAX_AUDIO_MILLIS + 1)!!.contains("15 minutes"))
        assertTrue(sourceError("flac", 8, null)!!.contains("cannot be read"))
        assertTrue(sourceError("exe", 8, 1)!!.contains("Unsupported"))
    }

    @Test fun workerStatesAndAutomaticStart() = runTest {
        assertEquals(WorkerLight.READY, WorkerSnapshot("online", now).light())
        assertEquals(WorkerLight.BUSY, WorkerSnapshot("busy", now).light())
        assertEquals(WorkerLight.STARTING, WorkerSnapshot("starting", changedAt = now).light())
        assertEquals(WorkerLight.ATTENTION, WorkerSnapshot(unreachable = true).light())
        var starts = 0
        val launcher = WorkerLauncher { starts++ }
        assertTrue(startIfNeeded(WorkerSnapshot(), launcher))
        assertFalse(startIfNeeded(WorkerSnapshot("online", now), launcher))
        assertTrue(startIfNeeded(WorkerSnapshot("starting", changedAt = now.minusSeconds(901), attempts = 1), launcher))
        assertFalse(startIfNeeded(WorkerSnapshot("starting", changedAt = now.minusSeconds(901), attempts = 2), launcher))
        assertEquals(2, starts)
    }

    @Test fun remoteStatesAndRetryKeepOriginal() {
        assertEquals("processing", displayedStatus("processing", "queued"))
        assertEquals("downloading", displayedStatus("done", "processing"))
        assertEquals("imported", displayedStatus("done", "imported"))
        assertEquals("cancelled", displayedStatus("cancelled", "processing"))
        val pending = PendingJob("local", "failed", "new", null, "default", "auto",
            "originals/local/source.wav", "Track.wav", 4, "failed", "error", 1, 1)
        val next = retryJob(pending, "new-id")
        assertEquals("new-id", next.remoteId)
        assertEquals("local", next.id)
        assertEquals(pending.originalPath, next.originalPath)
        assertEquals("retrying", next.status)
    }

    @Test fun wireHeadersAndScopedJobActions() = runTest {
        val id = UUID.randomUUID().toString()
        val device = UUID.randomUUID().toString()
        ServerSocket(0).use { server ->
            val requests = FutureTask {
                List(3) {
                    server.accept().use { connection ->
                        val input = connection.getInputStream().bufferedReader()
                        val path = input.readLine().split(' ')[1]
                        val headers = generateSequence { input.readLine().takeIf { !it.isNullOrEmpty() } }
                            .associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
                        val body = CharArray(headers["content-length"]?.toInt() ?: 0).also { chars ->
                            var offset = 0
                            while (offset < chars.size) {
                                val read = input.read(chars, offset, chars.size - offset)
                                check(read > 0)
                                offset += read
                            }
                        }.concatToString()
                        val response = if (path.startsWith("/rest/v1/jobs"))
                            """[{"id":"$id","status":"queued","output_path":null,"error":null}]"""
                            else """{"ok":true}"""
                        connection.getOutputStream().apply {
                            write("HTTP/1.1 200 OK\r\nContent-Length: ${response.length}\r\nConnection: close\r\n\r\n$response".toByteArray())
                            flush()
                        }
                        headers["x-device-id"] to body
                    }
                }
            }
            Thread(requests).apply { isDaemon = true }.start()
            val backend = Backend("http://127.0.0.1:${server.localPort}", "test-key", device)
            assertEquals("queued", backend.jobs().getValue(id).status)
            backend.action("cancel", id, "$device/$id/source.wav")
            backend.action("remove", id)
            val received = requests.get(5, TimeUnit.SECONDS)
            assertEquals(listOf(device, device, device), received.map { it.first })
            assertTrue(received[1].second.contains("\"action\":\"cancel\""))
            assertTrue(received[2].second.contains("\"action\":\"remove\""))
            assertTrue(received[2].second.contains(id))
        }
    }

    @Test fun completedArchiveSurvivesAnInterruptedImportWithoutAnotherDownload() = runTest {
        val folder = java.nio.file.Files.createTempDirectory("queue-test").toFile()
        try {
            val archive = java.io.File(folder, "result.zip")
            try {
                keepCompletedArchive(archive) { partial ->
                    partial.writeText("partial")
                    throw kotlinx.coroutines.CancellationException("transfer stopped")
                }
                fail("Expected cancellation")
            } catch (_: kotlinx.coroutines.CancellationException) { }
            assertTrue(folder.listFiles().orEmpty().isEmpty())

            keepCompletedArchive(archive) { partial -> partial.writeText("complete archive"); true }
            // The same durable path is used by a later worker after an interrupted import.
            keepCompletedArchive(archive) { error("Completed archive was downloaded again") }
            assertEquals("complete archive", archive.readText())
            assertEquals(listOf(archive), folder.listFiles().orEmpty().toList())
        } finally {
            folder.deleteRecursively()
        }
    }
}

