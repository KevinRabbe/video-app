package dev.kevinrabbe.videoapp

import android.app.DownloadManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.util.concurrent.TimeUnit
import java.util.concurrent.CountDownLatch

/**
 * End-to-end DownloadManager + offline library checks against a device-local server.
 * No external website or downloadable third-party media is involved.
 */
@RunWith(AndroidJUnit4::class)
class DownloadPipelineInstrumentedTest {
    private val app: Context = ApplicationProvider.getApplicationContext()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Before
    fun clearPersistedQueueBeforeTest() {
        clearPersistedQueue()
        app.getSharedPreferences("download_preferences", Context.MODE_PRIVATE)
            .edit().remove("max_concurrent").commit()
    }

    @After
    fun clearPersistedQueueAfterTest() {
        clearPersistedQueue()
        app.getSharedPreferences("download_preferences", Context.MODE_PRIVATE)
            .edit().remove("max_concurrent").commit()
    }

    private fun clearPersistedQueue() {
        val manager = DownloadQueue(app, LibraryStore(app))
        manager.snapshots().map { it.record.downloadId }.forEach(manager::cancel)
    }

    @Test
    fun actualMp4DownloadIsIndexedAndStaysOffline() {
        val payload = instrumentation.context.assets.open("smoke.mp4").use { it.readBytes() }
        GatedVideoServer(payload).use { server ->
            val store = LibraryStore(app)
            val group = store.createSeries("Batch transfer fixture")
            val manager = DownloadQueue(app, store)
            val queueKey = manager.enqueue(
                server.url("test.mp4"), "Loopback test MP4", wifiOnly = false,
                seriesId = group.id, seasonNumber = 2, episodeNumber = 4
            )
            var videoId: String? = null
            try {
                assertTrue("Download should be submitted when a queue slot is available: ${manager.snapshots().first { it.record.downloadId == queueKey }}", eventually(10_000) {
                    manager.snapshots().firstOrNull { it.record.downloadId == queueKey }?.record?.systemDownloadId != null
                })
                val initial = manager.snapshots().first { it.record.downloadId == queueKey }
                val systemId = requireNotNull(initial.record.systemDownloadId)
                val savedVideoId = "download-$systemId"
                videoId = savedVideoId
                assertTrue(
                    "DownloadManager did not connect (id=$systemId, state=${initial.state}, detail=${initial.detail}, system=${systemDownloadStatus(systemId)})",
                    server.awaitFirstRequest(10, TimeUnit.SECONDS)
                )
                try {
                    manager.enqueue(server.url("test.mp4"), "Duplicate", wifiOnly = false)
                    fail("An active duplicate URL must be rejected")
                } catch (expected: java.io.IOException) {
                    assertTrue(expected.message!!.contains("already in the download list"))
                }
                val recoveredManager = DownloadQueue(app, store)
                assertTrue("Queue metadata should survive a new manager instance", recoveredManager.snapshots().any { it.record.downloadId == queueKey })
                // Keep the transfer pending until recovery has been checked; the fixture is intentionally tiny.
                server.releaseResponse()
                assertTrue("Completed MP4 should be published without opening the app", eventually(45_000) {
                    val snapshot = manager.snapshots().firstOrNull { it.record.downloadId == queueKey }
                    if (snapshot?.state == DownloadState.FAILED) {
                        throw AssertionError("DownloadManager failed: ${snapshot.detail}")
                    }
                    store.find(savedVideoId) != null
                })
                val saved = store.find(savedVideoId)
                assertNotNull("Downloaded file must be in the offline library", saved)
                assertTrue(store.fileFor(saved!!).isFile)
                assertEquals(payload.size.toLong(), store.fileFor(saved).length())
                assertEquals("mp4", MediaFileSniffer.detect(store.fileFor(saved)))
                assertEquals(group.id, saved.seriesId)
                assertEquals(2, saved.seasonNumber)
                assertEquals(4, saved.episodeNumber)
                try {
                    manager.enqueue(server.url("test.mp4"), "Duplicate completed video", wifiOnly = false)
                    fail("A video already in the offline library must not be downloaded twice")
                } catch (expected: java.io.IOException) {
                    assertTrue(expected.message!!.contains("already in the download list"))
                }
                // Kill the HTTP origin and confirm persisted bytes are independent of it.
                server.close()
                assertTrue("Stored video should still exist after the server disappears", store.fileFor(saved).isFile)
                assertFalse("Download should leave the staging queue after indexing",
                    manager.snapshots().any { it.record.downloadId == queueKey })
            } finally {
                manager.cancel(queueKey)
                videoId?.let { store.remove(it) }
                store.removeSeries(group.id)
            }
        }
    }

    @Test
    fun htmlMasqueradingAsMp4NeverBecomesPlayable() {
        val html = "<html><title>not a video</title></html>".toByteArray()
        val validVideo = instrumentation.context.assets.open("smoke.mp4").use { it.readBytes() }
        InvalidThenGatedVideoServer(html, validVideo).use { server ->
            val store = LibraryStore(app)
            val manager = DownloadQueue(app, store)
            manager.setConcurrency(1)
            val queueKey = manager.enqueue(server.url("fake.mp4"), "Fake MP4", wifiOnly = false)
            val systemId = manager.snapshots().first { it.record.downloadId == queueKey }.record.systemDownloadId!!
            val videoId = "download-$systemId"
            assertTrue("DownloadManager did not connect to the invalid-media fixture", server.awaitInvalidRequest(10, TimeUnit.SECONDS))
            val nextKey = manager.enqueue(server.url("next.mp4"), "Next after invalid file", wifiOnly = false)
            try {
                assertTrue("The system downloader must finish or reject the response", eventually(45_000) {
                    manager.snapshots().firstOrNull { it.record.downloadId == queueKey }
                        ?.state in setOf(DownloadState.COMPLETE, DownloadState.FAILED)
                })
                assertFalse("Fake MP4 must not be published", manager.publishCompleted(systemId))
                assertEquals(null, store.find(videoId))
                val nextRequestReceived = server.awaitNextRequest(10, TimeUnit.SECONDS)
                assertTrue("The next request should reach the server after the invalid video frees its slot", nextRequestReceived)
                val nextStarted = eventually(10_000) {
                    manager.snapshots().firstOrNull { it.record.downloadId == nextKey }
                        ?.let { it.record.systemDownloadId != null && it.state in setOf(DownloadState.QUEUED, DownloadState.DOWNLOADING) } == true
                }
                val queueAfterRejection = manager.snapshots()
                assertTrue(
                    "Rejecting an invalid video should free a queue slot; next=" +
                        queueAfterRejection.firstOrNull { it.record.downloadId == nextKey }?.record +
                        ", queue=" + queueAfterRejection.joinToString { snapshot ->
                            "${snapshot.record.downloadId}:${snapshot.state}:" +
                                "system=${snapshot.record.systemDownloadId}:${snapshot.detail}"
                        },
                    nextStarted
                )
                server.releaseNextResponse()
                assertTrue("The next valid video should finish after its response is released", eventually(20_000) {
                    store.all().any { it.id != videoId && it.sourceUrlHash == DownloadUrlIdentity.key(server.url("next.mp4")) }
                })
                val retryId = manager.retry(queueKey)
                try {
                    assertEquals("Retry should preserve the queue entry", queueKey, retryId)
                    assertEquals(false, manager.snapshots().firstOrNull {
                        it.record.downloadId == retryId
                    }?.record?.wifiOnly)
                } finally {
                    manager.cancel(retryId)
                }
            } finally {
                manager.cancel(queueKey)
                manager.cancel(nextKey)
            }
        }
    }

    @Test
    fun persistentQueueHonorsConcurrencyOrderAndCancellation() {
        val payload = instrumentation.context.assets.open("smoke.mp4").use { it.readBytes() }
        GatedVideoServer(payload).use { server ->
            app.getSharedPreferences("download_preferences", Context.MODE_PRIVATE).edit().clear().commit()
            val manager = DownloadQueue(app, LibraryStore(app))
            assertEquals("The default queue limit should be two.", 2, manager.concurrency())
            manager.setConcurrency(1)
            assertEquals(1, manager.concurrency())
            val first = manager.enqueue(server.url("first.mp4"), "First", wifiOnly = false)
            val firstSnapshot = manager.snapshots().first { it.record.downloadId == first }
            val firstSystemId = firstSnapshot.record.systemDownloadId!!
            assertTrue(
                "First request did not reach local server (id=$firstSystemId, state=${firstSnapshot.state}, detail=${firstSnapshot.detail}, system=${systemDownloadStatus(firstSystemId)})",
                server.awaitFirstRequest(10, TimeUnit.SECONDS)
            )
            val second = manager.enqueue(server.url("second.mp4"), "Second", wifiOnly = false)
            val third = manager.enqueue(server.url("third.mp4"), "Third", wifiOnly = false)
            val testKeys = setOf(first, second, third)
            try {
                assertEquals(1, manager.snapshots().count { it.record.downloadId in testKeys && it.record.systemDownloadId != null })
                assertTrue(manager.move(third, -1))
                assertEquals(listOf(first, third, second), manager.snapshots().map { it.record.downloadId })
                manager.cancel(first)
                val promoted = manager.snapshots()
                assertNotNull("Freeing a slot should start the next item", promoted.first { it.record.downloadId == third }.record.systemDownloadId)
                assertEquals(null, promoted.first { it.record.downloadId == second }.record.systemDownloadId)

                manager.setConcurrency(2)
                assertNotNull("Increasing the cap should fill an available slot", manager.snapshots().first { it.record.downloadId == second }.record.systemDownloadId)
                assertEquals(2, manager.snapshots().count { it.record.downloadId in testKeys && it.record.systemDownloadId != null })
            } finally {
                manager.cancel(first)
                manager.cancel(second)
                manager.cancel(third)
            }
        }
    }

    private fun eventually(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val deadline = android.os.SystemClock.elapsedRealtime() + timeoutMs
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return true
            Thread.sleep(250)
        }
        return false
    }

    private fun systemDownloadStatus(id: Long): String = runCatching {
        app.getSystemService(DownloadManager::class.java)
            .query(DownloadManager.Query().setFilterById(id)).use { cursor ->
                if (cursor == null || !cursor.moveToFirst()) "missing"
                else "${cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))}:${cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))}"
            }
    }.getOrElse { "query-error:${it.message}" }

    private class InvalidThenGatedVideoServer(
        private val invalidBody: ByteArray,
        private val validBody: ByteArray
    ) : Closeable {
        private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        private val invalidAccepted = CountDownLatch(1)
        private val nextAccepted = CountDownLatch(1)
        private val releaseNext = CountDownLatch(1)
        private val thread = Thread({
            while (!socket.isClosed) {
                try {
                    val client = socket.accept()
                    Thread({
                        client.use {
                            it.soTimeout = 5_000
                            val input = it.getInputStream().bufferedReader(Charsets.US_ASCII)
                            val requestPath = input.readLine().orEmpty().split(' ').getOrNull(1).orEmpty()
                            while (true) {
                                val line = input.readLine() ?: break
                                if (line.isEmpty()) break
                            }
                            val isNext = requestPath.endsWith("/next.mp4")
                            val body = if (isNext) validBody else invalidBody
                            if (isNext) {
                                nextAccepted.countDown()
                                releaseNext.await(30, TimeUnit.SECONDS)
                            } else {
                                invalidAccepted.countDown()
                            }
                            val output = it.getOutputStream()
                            output.write((
                                "HTTP/1.1 200 OK\r\n" +
                                    "Content-Type: video/mp4\r\n" +
                                    "Content-Length: ${body.size}\r\n" +
                                    "Accept-Ranges: bytes\r\n" +
                                    "Connection: close\r\n\r\n"
                                ).toByteArray(Charsets.US_ASCII))
                            output.write(body)
                            output.flush()
                        }
                    }, "invalid-then-gated-video-response").apply { isDaemon = true; start() }
                } catch (_: SocketException) {
                    break
                }
            }
        }, "invalid-then-gated-video-server").apply { isDaemon = true; start() }

        fun url(path: String) = "http://127.0.0.1:${socket.localPort}/$path"
        fun awaitInvalidRequest(timeout: Long, unit: TimeUnit) = invalidAccepted.await(timeout, unit)
        fun awaitNextRequest(timeout: Long, unit: TimeUnit) = nextAccepted.await(timeout, unit)
        fun releaseNextResponse() = releaseNext.countDown()

        override fun close() {
            releaseNext.countDown()
            if (!socket.isClosed) socket.close()
            thread.join(TimeUnit.SECONDS.toMillis(2))
        }
    }

    private class GatedVideoServer(private val body: ByteArray) : Closeable {
        private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        private val release = CountDownLatch(1)
        private val accepted = CountDownLatch(1)
        private val thread = Thread({
            while (!socket.isClosed) {
                try {
                    val client = socket.accept()
                    accepted.countDown()
                    Thread({
                        client.use {
                            it.soTimeout = 5_000
                            val input = it.getInputStream().bufferedReader(Charsets.US_ASCII)
                            while (true) {
                                val line = input.readLine() ?: break
                                if (line.isEmpty()) break
                            }
                            release.await(10, TimeUnit.SECONDS)
                            val output = it.getOutputStream()
                            output.write(("HTTP/1.1 200 OK\r\nContent-Type: video/mp4\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
                            output.write(body)
                            output.flush()
                        }
                    }, "gated-video-response").apply { isDaemon = true; start() }
                } catch (_: SocketException) {
                    break
                }
            }
        }, "gated-video-server").apply { isDaemon = true; start() }

        fun url(path: String) = "http://127.0.0.1:${socket.localPort}/$path"

        fun awaitFirstRequest(timeout: Long, unit: TimeUnit): Boolean = accepted.await(timeout, unit)

        fun releaseResponse() = release.countDown()

        override fun close() {
            release.countDown()
            if (!socket.isClosed) socket.close()
            thread.join(TimeUnit.SECONDS.toMillis(2))
        }
    }
}

