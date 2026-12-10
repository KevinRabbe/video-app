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
import org.junit.Test
import org.junit.runner.RunWith
import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.util.concurrent.TimeUnit

/**
 * End-to-end DownloadManager + offline library checks against a device-local server.
 * No external website or downloadable third-party media is involved.
 */
@RunWith(AndroidJUnit4::class)
class DownloadPipelineInstrumentedTest {
    private val app: Context = ApplicationProvider.getApplicationContext()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun actualMp4DownloadIsIndexedAndStaysOffline() {
        val payload = instrumentation.context.assets.open("smoke.mp4").use { it.readBytes() }
        LocalVideoServer(payload, "video/mp4").use { server ->
            val store = LibraryStore(app)
            val manager = DownloadQueue(app, store)
            val downloadId = manager.enqueue(server.url("test.mp4"), "Loopback test MP4")
            val videoId = "download-$downloadId"
            try {
                assertTrue("The system downloader must finish the MP4 transfer", eventually(45_000) {
                    val snapshot = manager.snapshots().firstOrNull { it.record.downloadId == downloadId }
                    if (snapshot?.state == DownloadState.FAILED) {
                        throw AssertionError("DownloadManager failed: ${snapshot.detail}")
                    }
                    snapshot?.state == DownloadState.COMPLETE
                })
                assertTrue("Incomplete/staged downloads must never enter library", store.find(videoId) == null)
                assertTrue("Finalization should succeed", manager.publishCompleted(downloadId))
                val saved = store.find(videoId)
                assertNotNull("Downloaded file must be in the offline library", saved)
                assertTrue(store.fileFor(saved!!).isFile)
                assertEquals(payload.size.toLong(), store.fileFor(saved).length())
                assertEquals("mp4", MediaFileSniffer.detect(store.fileFor(saved)))
                // Kill the HTTP origin and confirm persisted bytes are independent of it.
                server.close()
                assertTrue("Stored video should still exist after the server disappears", store.fileFor(saved).isFile)
                assertFalse("Download should leave the staging queue after indexing",
                    manager.snapshots().any { it.record.downloadId == downloadId })
            } finally {
                manager.cancel(downloadId)
                store.remove(videoId)
            }
        }
    }

    @Test
    fun htmlMasqueradingAsMp4NeverBecomesPlayable() {
        val html = "<html><title>not a video</title></html>".toByteArray()
        LocalVideoServer(html, "video/mp4").use { server ->
            val store = LibraryStore(app)
            val manager = DownloadQueue(app, store)
            val downloadId = manager.enqueue(server.url("fake.mp4"), "Fake MP4")
            val videoId = "download-$downloadId"
            try {
                assertTrue("The system downloader must finish or reject the response", eventually(45_000) {
                    manager.snapshots().firstOrNull { it.record.downloadId == downloadId }
                        ?.state in setOf(DownloadState.COMPLETE, DownloadState.FAILED)
                })
                assertFalse("Fake MP4 must not be published", manager.publishCompleted(downloadId))
                assertEquals(null, store.find(videoId))
                val retryId = manager.retry(downloadId)
                try {
                    assertTrue("Retry should create a new system download", retryId != downloadId)
                    assertFalse("Replaced download should leave the queue",
                        manager.snapshots().any { it.record.downloadId == downloadId })
                } finally {
                    manager.cancel(retryId)
                }
            } finally {
                manager.cancel(downloadId)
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

    private class LocalVideoServer(private val body: ByteArray, private val contentType: String) : Closeable {
        private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        private val thread = Thread({
            while (!socket.isClosed) {
                try {
                    socket.accept().use { client ->
                        client.soTimeout = 5_000
                        val input = client.getInputStream().bufferedReader(Charsets.US_ASCII)
                        while (true) {
                            val line = input.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        val output = client.getOutputStream()
                        val headers = (
                            "HTTP/1.1 200 OK\r\n" +
                            "Content-Type: $contentType\r\n" +
                            "Content-Length: ${body.size}\r\n" +
                            "Accept-Ranges: bytes\r\n" +
                            "Connection: close\r\n\r\n"
                        )
                        output.write(headers.toByteArray(Charsets.US_ASCII))
                        output.write(body)
                        output.flush()
                    }
                } catch (_: SocketException) {
                    break
                } catch (_: Exception) {
                    if (socket.isClosed) break
                }
            }
        }, "offline-fixture-server").apply {
            isDaemon = true
            start()
        }

        fun url(name: String): String = "http://127.0.0.1:${socket.localPort}/$name"

        override fun close() {
            if (!socket.isClosed) socket.close()
            thread.join(TimeUnit.SECONDS.toMillis(2))
        }
    }
}
