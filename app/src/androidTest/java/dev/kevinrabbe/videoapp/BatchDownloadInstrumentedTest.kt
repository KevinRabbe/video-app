package dev.kevinrabbe.videoapp

import android.content.Context
import android.content.Intent
import android.widget.Button
import android.widget.CheckBox
import android.widget.TextView
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.Closeable
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class BatchDownloadInstrumentedTest {
    private val app: Context = ApplicationProvider.getApplicationContext()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device by lazy { UiDevice.getInstance(instrumentation) }
    private val store by lazy { LibraryStore(app) }

    @Test
    fun mixedDirectAndPageBatchReviewsQualityBeforeQueuingAndPlaysOffline() {
        val payload = instrumentation.context.assets.open("smoke.mp4").use { it.readBytes() }
        GatedVideoServer(payload).use { server ->
            clearQueue()
            val settings = app.getSharedPreferences("download_settings", Context.MODE_PRIVATE)
            val oldWifiOnly = settings.getBoolean("wifi_only", true)
            val beforeIds = store.all().map { it.id }.toSet()
            val directUrl = server.url("direct.mp4")
            val highUrl = server.url("page-720.mp4")
            val lowUrl = server.url("page-480.mp4")
            val page = "https://archive.org/details/batch-fixture"
            try {
                ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                    scenario.onActivity { activity ->
                        setResolver(activity, FixtureResolver(page, highUrl, lowUrl))
                        activity.findViewById<CheckBox>(R.id.wifiOnlyDownloads).isChecked = false
                        activity.findViewById<Button>(R.id.addBatch).performClick()
                    }
                    enterBatch(
                        "${directUrl}|Example.S01E01.Direct\n$page|Example.S01E02.Page"
                    )
                    assertTrue("Opening the batch dialog must not enqueue anything",
                        DownloadQueue(app, store).snapshots().isEmpty())
                    click("Review downloads")
                    assertTrue("Resolved page quality choices should be shown", waitForText("720p · MP4", 5_000))
                    assertTrue("Direct files and resolved pages should both appear in review",
                        waitForText("Example.S01E01.Direct", 2_000) && waitForText("Example.S01E02.Page", 2_000))

                    device.findObject(By.text("Example.S01E02.Page")).click()
                    assertTrue("Tapping a page item should change only its selected quality",
                        waitForText("480p · MP4", 2_000))
                    click("Add to queue")
                    server.releaseResponse()

                    assertTrue("Confirmed direct and page items should be downloaded and indexed", eventually(30_000) {
                        val videos = store.all().filter { it.id !in beforeIds }
                        videos.any { it.sourceUrlHash == DownloadUrlIdentity.key(directUrl) && it.episodeNumber == 1 } &&
                            videos.any { it.sourceUrlHash == DownloadUrlIdentity.key(lowUrl) && it.episodeNumber == 2 } &&
                            videos.none { it.sourceUrlHash == DownloadUrlIdentity.key(highUrl) }
                    })
                    val saved = store.all().filter { it.id !in beforeIds }
                    assertEquals("Only the explicitly selected page quality should be saved", 2, saved.size)
                    val direct = saved.single { it.sourceUrlHash == DownloadUrlIdentity.key(directUrl) }
                    val pageVideo = saved.single { it.sourceUrlHash == DownloadUrlIdentity.key(lowUrl) }
                    assertEquals(1, direct.episodeNumber)
                    assertEquals(2, pageVideo.episodeNumber)

                    listOf(direct, pageVideo).forEach { video ->
                        ActivityScenario.launch<PlaybackActivity>(Intent(app, PlaybackActivity::class.java)
                            .putExtra(PlaybackActivity.EXTRA_VIDEO_ID, video.id)).use { playerScenario ->
                            val playerRef = AtomicReference<PlayerView>()
                            playerScenario.onActivity { playerRef.set(it.findViewById(R.id.playerView)) }
                            assertTrue("A batched download should play from its local file", eventually(10_000) {
                                playerRef.get()?.player?.let { it.playbackState == Player.STATE_READY && it.duration >= 20_000L } == true
                            })
                        }
                    }
                }
            } finally {
                settings.edit().putBoolean("wifi_only", oldWifiOnly).commit()
                store.all().filter { it.id !in beforeIds }.forEach { runCatching { store.remove(it.id) } }
                clearQueue()
            }
        }
    }

    @Test
    fun queueItemSurvivesProcessRestart() {
        val stage = InstrumentationRegistry.getArguments().getString("queueRestartStage")
        val restartPrefs = app.getSharedPreferences("queue_restart_instrumentation", Context.MODE_PRIVATE)
        val queue = DownloadQueue(app, store)
        val url = "http://127.0.0.1:1/process-restart.mp4"
        val title = "Process restart fixture"

        fun hasQueuedItem(): Boolean = queue.snapshots().any { it.record.url == url }
        fun progressVisible(activity: MainActivity): Boolean {
            val summary = activity.findViewById<TextView>(R.id.queueProgressSummary)
            return summary.isShown && summary.text.contains("Queue: 1 videos")
        }

        when (stage) {
            "prepare" -> {
                clearQueue()
                restartPrefs.edit().clear().commit()
                val originalProcessId = AtomicReference<Int>()
                ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                    scenario.onActivity { originalProcessId.set(android.os.Process.myPid()) }
                    queue.enqueue(url, title, false, null, null, null)
                    assertTrue("The queue fixture should be persisted before the process is stopped",
                        eventuallyOnInstrumentationThread(10_000) { hasQueuedItem() })
                    assertTrue("The original app process ID should be recorded",
                        restartPrefs.edit().putString("url", url)
                            .putInt("pid", originalProcessId.get() ?: -1).commit())
                }
            }
            "verify" -> {
                val expectedUrl = restartPrefs.getString("url", null)
                    ?: throw AssertionError("The process-restart fixture marker was not saved")
                val expectedProcessId = restartPrefs.getInt("pid", -1)
                val activity = AtomicReference<MainActivity>()
                val currentProcessId = AtomicReference<Int>()
                try {
                    ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                        scenario.onActivity {
                            activity.set(it)
                            currentProcessId.set(android.os.Process.myPid())
                        }
                        assertTrue("The app process should have restarted before verification",
                            expectedProcessId > 0 && currentProcessId.get() != expectedProcessId)
                        assertTrue("The queued item should be restored from persistent state",
                            eventuallyOnInstrumentationThread(10_000) {
                                queue.snapshots().any { it.record.url == expectedUrl }
                            })
                        assertTrue("Aggregate queue progress should reappear after process restart",
                            eventually(10_000) { activity.get()?.let(::progressVisible) == true })
                    }
                } finally {
                    clearQueue()
                    restartPrefs.edit().clear().commit()
                }
            }
            else -> {
                clearQueue()
                restartPrefs.edit().clear().commit()
                try {
                    queue.enqueue(url, title, false, null, null, null)
                    assertTrue("The queued item should be stored before Activity recreation",
                        eventuallyOnInstrumentationThread(10_000) { hasQueuedItem() })
                    val activity = AtomicReference<MainActivity>()
                    ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                        scenario.onActivity { activity.set(it) }
                        assertTrue("Queue progress should be visible after a fresh Activity launch",
                            eventually(10_000) { activity.get()?.let(::progressVisible) == true })
                    }
                } finally {
                    clearQueue()
                    restartPrefs.edit().clear().commit()
                }
            }
        }
    }

    @Test
    fun batchCancellationAndPartialFailuresDoNotBlockUniqueDownloads() {
        val payload = instrumentation.context.assets.open("smoke.mp4").use { it.readBytes() }
        GatedVideoServer(payload).use { server ->
            clearQueue()
            val settings = app.getSharedPreferences("download_settings", Context.MODE_PRIVATE)
            val oldWifiOnly = settings.getBoolean("wifi_only", true)
            val beforeIds = store.all().map { it.id }.toSet()
            val directUrl = server.url("duplicate.mp4")
            val failedPage = "https://archive.org/details/temporary-failure"
            val resolver = FixtureResolver(failedPage, null, null)
            val activeActivity = AtomicReference<MainActivity>()
            try {
                val scenario = ActivityScenario.launch(MainActivity::class.java)
                try {
                    scenario.onActivity { activity ->
                        activeActivity.set(activity)
                        setResolver(activity, resolver)
                        activity.findViewById<CheckBox>(R.id.wifiOnlyDownloads).isChecked = false
                        activity.findViewById<Button>(R.id.addBatch).performClick()
                    }
                    val batch = "$directUrl\n$directUrl\n$failedPage"
                    enterBatch(batch)
                    click("Review downloads")
                    assertTrue("A failed page should be isolated and reported", waitForText("temporary metadata failure", 5_000))
                    assertTrue("Valid direct links should remain available after one page fails", waitForText("duplicate", 2_000))

                    click("Cancel")
                    assertTrue("Cancelling review must leave the queue untouched", DownloadQueue(app, store).snapshots().isEmpty())

                    scenario.onActivity { it.findViewById<Button>(R.id.addBatch).performClick() }
                    enterBatch(batch)
                    click("Review downloads")
                    assertTrue(waitForText("temporary metadata failure", 5_000))
                    click("Add to queue")
                    assertTrue("Duplicate direct links should enqueue once", eventuallyOnInstrumentationThread(10_000) {
                        DownloadQueue(app, store).snapshots().count { it.record.url == directUrl } == 1
                    })
                    assertTrue("The accepted and skipped counts should be reported in the main status view", eventually(5_000) {
                        activeActivity.get()?.findViewById<TextView>(R.id.status)?.text
                            ?.toString()?.contains("1 queued · 1 duplicates skipped") == true
                    })
                    assertTrue("Queue-wide progress should be visible for the persistent queued item", eventually(5_000) {
                        val summary = activeActivity.get()?.findViewById<TextView>(R.id.queueProgressSummary)
                        summary?.isShown == true && summary.text.contains("Queue: 1 videos")
                    })
                    assertTrue("The local server should receive the one accepted unique URL", server.awaitFirstRequest(10, TimeUnit.SECONDS))

                    scenario.close()
                    val relaunched = instrumentation.startActivitySync(
                        Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    ) as MainActivity
                    try {
                        assertTrue("Aggregate queue progress should be rebuilt from persisted queue state after Activity recreation",
                            eventually(10_000) {
                                val summary = relaunched.findViewById<TextView>(R.id.queueProgressSummary)
                                summary.isShown && summary.text.contains("Queue: 1 videos")
                            })
                        server.releaseResponse()
                        assertTrue("The confirmed item should finish after the Activity is recreated", eventually(20_000) {
                            store.all().any { it.id !in beforeIds && it.sourceUrlHash == DownloadUrlIdentity.key(directUrl) }
                        })
                    } finally {
                        instrumentation.runOnMainSync { relaunched.finish() }
                    }
                } finally {
                    runCatching { scenario.close() }
                }
            } finally {
                settings.edit().putBoolean("wifi_only", oldWifiOnly).commit()
                store.all().filter { it.id !in beforeIds }.forEach { runCatching { store.remove(it.id) } }
                clearQueue()
            }
        }
    }

    private fun enterBatch(text: String) {
        val input = device.wait(Until.findObject(By.res(app.packageName, "batchLinks")), 5_000)
            ?: throw AssertionError("Batch URL field was not shown. ${batchUiDiagnostic()}")
        input.text = text
        if (isSoftKeyboardShown()) {
            device.pressBack()
            device.waitForIdle()
        }
        assertTrue("The batch dialog should remain open after hiding the keyboard",
            device.wait(Until.hasObject(By.res(app.packageName, "batchLinks")), 2_000))
        assertTrue("The software keyboard should be hidden before locating dialog buttons; ${softKeyboardState().takeLast(1_000)}",
            !isSoftKeyboardShown())
    }

    private fun click(text: String) {
        val button = device.wait(Until.findObject(By.text(text)), 1_000)
            ?: device.wait(Until.findObject(By.text(text.uppercase(Locale.ROOT))), 5_000)
            ?: throw AssertionError("Expected dialog control '$text' was not shown. ${batchUiDiagnostic()}")
        button.click()
        device.waitForIdle()
    }

    private fun waitForText(text: String, timeoutMs: Long): Boolean =
        device.wait(Until.hasObject(By.textContains(text)), timeoutMs)

    private fun isSoftKeyboardShown(): Boolean =
        softKeyboardState().let { it.contains("mInputShown=true") || it.contains("mShowRequested=true") }

    private fun softKeyboardState(): String = device.executeShellCommand("dumpsys input_method")

    private fun batchUiDiagnostic(): String {
        val hierarchy = File(app.cacheDir, "batch-window.xml")
        val controls = runCatching {
            device.dumpWindowHierarchy(hierarchy)
            val nodes = Regex("<node[^>]*>").findAll(hierarchy.readText()).map { it.value }
            nodes.filter { node ->
                node.contains("Review downloads", ignoreCase = true) ||
                    node.contains("batchLinks", ignoreCase = true) ||
                    node.contains("android.widget.Button", ignoreCase = true)
            }.joinToString(" | ").takeLast(3_000)
        }.getOrElse { "Unable to dump UI hierarchy: ${it.message}" }
        val window = runCatching {
            device.executeShellCommand("dumpsys window").lineSequence()
                .filter { it.contains("mCurrentFocus") || it.contains("mFocusedApp") }
                .joinToString(" ").takeLast(500)
        }.getOrElse { "Unable to read focused window: ${it.message}" }
        return "package=${device.currentPackageName}; focusedWindow=$window; visibleControls=$controls"
    }

    private fun setResolver(activity: MainActivity, resolver: MediaPageLinkResolver) {
        MainActivity::class.java.getDeclaredField("pageResolver").run {
            isAccessible = true
            set(activity, resolver)
        }
    }

    private fun clearQueue() {
        runCatching { DownloadQueue(app, store).snapshots().forEach { DownloadQueue(app, store).cancel(it.record.downloadId) } }
    }

    private fun eventually(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val deadline = android.os.SystemClock.elapsedRealtime() + timeoutMs
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            val result = AtomicReference(false)
            instrumentation.runOnMainSync { result.set(condition()) }
            if (result.get()) return true
            Thread.sleep(100)
        }
        return false
    }

    private fun eventuallyOnInstrumentationThread(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val deadline = android.os.SystemClock.elapsedRealtime() + timeoutMs
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return true
            Thread.sleep(100)
        }
        return false
    }

    private class FixtureResolver(
        private val page: String,
        private val highUrl: String?,
        private val lowUrl: String?
    ) : MediaPageLinkResolver {
        override fun isKnownPage(url: String): Boolean = url == page

        override fun resolve(url: String): MediaPageResolution = if (url != page) {
            MediaPageResolution.Unsupported("Unknown fixture page")
        } else if (highUrl == null || lowUrl == null) {
            MediaPageResolution.Failed("temporary metadata failure")
        } else {
            MediaPageResolution.Found(ResolvedMediaPage(
                title = "Example.S01E02.Page",
                source = "Fixture archive",
                rightsNote = "Permitted local test fixture.",
                variants = listOf(
                    MediaVariant(highUrl, "720p · MP4", 720, 1_000),
                    MediaVariant(lowUrl, "480p · MP4", 480, 500)
                )
            ))
        }
    }

    private class GatedVideoServer(private val body: ByteArray) : Closeable {
        private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        private val release = CountDownLatch(1)
        private val accepted = CountDownLatch(1)
        private val thread = Thread({
            while (!socket.isClosed) {
                try {
                    socket.accept().use { client ->
                        accepted.countDown()
                        client.soTimeout = 5_000
                        val input = client.getInputStream().bufferedReader(Charsets.US_ASCII)
                        while (true) {
                            val line = input.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        release.await(20, TimeUnit.SECONDS)
                        val output = client.getOutputStream()
                        output.write(("HTTP/1.1 200 OK\r\nContent-Type: video/mp4\r\nContent-Length: ${body.size}\r\nAccept-Ranges: bytes\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
                        output.write(body)
                        output.flush()
                    }
                } catch (_: SocketException) {
                    break
                } catch (_: Exception) {
                    if (socket.isClosed) break
                }
            }
        }, "batch-video-fixture").apply { isDaemon = true; start() }

        fun url(path: String): String = "http://127.0.0.1:${socket.localPort}/$path"
        fun awaitFirstRequest(timeout: Long, unit: TimeUnit): Boolean = accepted.await(timeout, unit)
        fun releaseResponse() = release.countDown()

        override fun close() {
            release.countDown()
            if (!socket.isClosed) socket.close()
            thread.join(TimeUnit.SECONDS.toMillis(2))
        }
    }
}

