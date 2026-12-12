package dev.kevinrabbe.videoapp

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.ParcelFileDescriptor
import android.provider.Settings
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiScrollable
import androidx.test.uiautomator.UiSelector
import androidx.test.uiautomator.Until
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.atomic.AtomicReference

/** Live-source acceptance test. Run only on demand; the normal emulator suite stays offline and deterministic. */
@RunWith(AndroidJUnit4::class)
class InternetArchiveOfflinePlaybackInstrumentedTest {
    private val app: Context = ApplicationProvider.getApplicationContext()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device by lazy { UiDevice.getInstance(instrumentation) }
    private val pageUrl = "https://archive.org/details/BigBuckBunny_328"
    private val mediaCccPageUrl = "https://media.ccc.de/v/vcfb26-110781-eroffnungsveranstaltung"
    private val commonsPageUrl = "https://commons.wikimedia.org/wiki/File:Video-1564524973.webm"
    private val peerTubePageUrl = "https://video.macver.org/videos/watch/3214b178-ef9f-4fb5-87a3-27cad759373d"

    @Test
    fun sharedPermittedPageCanBeDownloadedAndPlayedWithNetworkingOff() {
        val resolved = MediaPageResolver().resolve(pageUrl)
        assertTrue("Internet Archive page should resolve: $resolved", resolved is MediaPageResolution.Found)
        val media = (resolved as MediaPageResolution.Found).media
        assertTrue("The item title should be extracted", media.title.contains("Big Buck Bunny", ignoreCase = true))
        assertTrue("The item's licence should be visible", media.rightsNote.contains("creativecommons.org", ignoreCase = true) ||
            media.rightsNote.contains("attribution", ignoreCase = true))
        val variant = media.variants
            .filter { DownloadFilePolicy.extension(null, it.url) == "mp4" }
            .filter { it.sizeBytes == null || it.sizeBytes in 1_000_000L..100_000_000L }
            .minByOrNull { it.sizeBytes ?: Long.MAX_VALUE }
        assertNotNull("A reasonably sized MP4 option should be listed", variant)
        val selected = variant!!

        val store = LibraryStore(app)
        val queue = DownloadQueue(app, store)
        val initialIds = store.all().map { it.id }.toSet()
        var downloadId: Long? = null
        var videoId: String? = null
        val connectivityManager = app.getSystemService(ConnectivityManager::class.java)
        val wifiWasEnabled = runShell("settings get global wifi_on").trim() == "1"
        val mobileDataWasEnabled = runShell("settings get global mobile_data").trim() == "1"
        val airplaneModeWasEnabled = Settings.Global.getInt(
            app.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0
        ) == 1
        var networkSettingsChanged = false
        try {
            val shared = Intent(app, MainActivity::class.java).apply {
                action = Intent.ACTION_SEND
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, "Big Buck Bunny\n$pageUrl")
            }
            ActivityScenario.launch<MainActivity>(shared).use { scenario ->
                scenario.onActivity { activity ->
                    assertEquals(pageUrl, activity.findViewById<EditText>(R.id.videoUrl).text.toString())
                    activity.findViewById<CheckBox>(R.id.wifiOnlyDownloads).isChecked = false
                    activity.findViewById<Button>(R.id.saveUrl).performClick()
                }
                val pickerPrompt = By.textContains("Choose a quality to download")
                val metadataError = By.textContains("Could not check this page:")
                var pickerShown = false
                for (attempt in 0..2) {
                    // Resolver network timeouts can take 30 seconds; leave time for
                    // the UI thread to publish the failure before deciding to retry.
                    if (device.wait(Until.hasObject(pickerPrompt), 45_000)) {
                        pickerShown = true
                        break
                    }
                    val errorShown = device.wait(Until.hasObject(metadataError), 15_000)
                    val statusRef = AtomicReference<String>()
                    scenario.onActivity { activity ->
                        statusRef.set(activity.findViewById<TextView>(R.id.status).text.toString())
                    }
                    val statusText = statusRef.get()
                    if (!errorShown || !statusText.startsWith("Could not check this page:") || attempt == 2) {
                        throw AssertionError("Page title and quality picker did not appear. Status: $statusText")
                    }
                    scenario.onActivity { activity ->
                        val saveButton = activity.findViewById<Button>(R.id.saveUrl)
                        assertTrue("Save should be enabled after metadata lookup fails", saveButton.isEnabled)
                        saveButton.performClick()
                    }
                }
                assertTrue("Page title and quality picker should appear after metadata retry", pickerShown)
                val listSelector = UiSelector().resourceId(app.resources.getResourceName(R.id.videoVariants))
                val list = device.findObject(listSelector)
                assertTrue("The quality choice list should be present", list.waitForExists(10_000))
                val optionSelector = UiSelector().textStartsWith(selected.label)
                var option = device.findObject(optionSelector)
                if (!option.waitForExists(1_000)) {
                    runCatching { UiScrollable(listSelector).scrollIntoView(optionSelector) }
                    option = device.findObject(optionSelector)
                }
                if (!option.waitForExists(10_000)) {
                    val visibleText = device.findObjects(By.pkg(app.packageName))
                        .mapNotNull { it.text }.joinToString(" | ")
                    throw AssertionError("Quality '${selected.label}' was missing from dialog. Visible text: $visibleText")
                }
                option.click()
            }

            assertTrue("The selected video should finish and enter the library", eventually(300_000) {
                val item = store.all().firstOrNull { it.id !in initialIds && it.name.startsWith(media.title) }
                if (item != null) {
                    videoId = item.id
                    return@eventually true
                }
                val failed = queue.snapshots().firstOrNull { it.record.url == selected.url && it.state == DownloadState.FAILED }
                if (failed != null) throw AssertionError("Archive transfer failed: ${failed.detail}")
                false
            })

            val saved = store.find(videoId!!)!!
            val savedFile = store.fileFor(saved)
            assertTrue("The promoted library file should exist", savedFile.isFile)
            assertEquals("mp4", MediaFileSniffer.detect(savedFile))
            assertHasAudioAndVideo(savedFile)
            downloadId = videoId!!.removePrefix("download-").toLongOrNull()
            assertNotNull("The item should come from the persistent DownloadManager queue", downloadId)

            runShell("cmd connectivity airplane-mode enable")
            networkSettingsChanged = true
            runShell("svc wifi disable")
            runShell("svc data disable")
            assertEquals(1, Settings.Global.getInt(app.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0))
            assertEquals("The emulator Wi-Fi radio should be disabled", "0",
                runShell("settings get global wifi_on").trim())
            assertTrue("The emulator should have no validated internet network", eventually(15_000) {
                val activeNetwork = connectivityManager.activeNetwork ?: return@eventually true
                val capabilities = connectivityManager.getNetworkCapabilities(activeNetwork)
                    ?: return@eventually true
                !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            })

            val playbackIntent = Intent(app, PlaybackActivity::class.java)
                .putExtra(PlaybackActivity.EXTRA_VIDEO_ID, saved.id)
            ActivityScenario.launch<PlaybackActivity>(playbackIntent).use { scenario ->
                assertTrue("The downloaded file should play without networking", eventually(30_000) {
                    playbackSnapshot(scenario).isPlaying
                })
                scenario.onActivity { activity -> activity.findViewById<PlayerView>(R.id.playerView).player!!.seekTo(18_000L) }
                val resumedAfterSeek = eventually(10_000) {
                    val snapshot = playbackSnapshot(scenario)
                    snapshot.isPlaying && snapshot.positionMs >= 17_000L
                }
                assertTrue(
                    "Playback should resume at the saved seek point before testing PiP; " +
                        playbackSnapshot(scenario),
                    resumedAfterSeek
                )
                val playbackBeforeHome = playbackSnapshot(scenario)
                val pipContextBeforeHome = AtomicReference<String>()
                scenario.onActivity { activity ->
                    val player = activity.findViewById<PlayerView>(R.id.playerView).player
                    pipContextBeforeHome.set(
                        "playing=${player?.isPlaying}; playbackState=${player?.playbackState}; " +
                            "positionMs=${player?.currentPosition}; taskRoot=${activity.isTaskRoot}; " +
                            "finishing=${activity.isFinishing}; destroyed=${activity.isDestroyed}; " +
                            "lifecycle=${activity.lifecycle.currentState}"
                    )
                }
                assertTrue(
                    "Downloaded playback must still be playing immediately before Home; " +
                        pipContextBeforeHome.get(),
                    playbackBeforeHome.isPlaying
                )
                runShell("input keyevent KEYCODE_HOME")
                val enteredPip = eventually(12_000) { isInPictureInPicture(scenario) }
                val focusedWindow = runShell("dumpsys window").lineSequence()
                    .firstOrNull { it.contains("mCurrentFocus") }.orEmpty()
                val playbackAfterHome = playbackSnapshot(scenario)
                assertTrue(
                    "Home should enter PiP while the downloaded video plays; enteredPip=$enteredPip; " +
                        "beforeHome={${pipContextBeforeHome.get()}}; afterHome=$playbackAfterHome; " +
                        "package=${device.currentPackageName}; $focusedWindow",
                    enteredPip
                )
                assertTrue("Downloaded playback should continue in PiP", eventually(5_000) {
                    playbackSnapshot(scenario).isPlaying
                })
            }
            assertTrue("The playback checkpoint should be persisted", (store.find(saved.id)?.positionMs ?: 0L) >= 17_000L)

            ActivityScenario.launch<PlaybackActivity>(playbackIntent).use { scenario ->
                assertTrue("Offline playback should resume near its saved position", eventually(20_000) {
                    var position = 0L
                    var playing = false
                    scenario.onActivity { activity ->
                        val player = activity.findViewById<PlayerView>(R.id.playerView).player
                        position = player?.currentPosition ?: 0L
                        playing = player?.isPlaying == true
                    }
                    position >= 17_000L && playing
                })
            }
        } finally {
            if (networkSettingsChanged) {
                if (!airplaneModeWasEnabled) runCatching { runShell("cmd connectivity airplane-mode disable") }
                if (wifiWasEnabled) runCatching { runShell("svc wifi enable") }
                if (mobileDataWasEnabled) runCatching { runShell("svc data enable") }
            }
            downloadId?.let { runCatching { queue.cancel(it) } }
            videoId?.let { runCatching { store.remove(it) } }
        }
    }


    @Test
    fun permittedCommonsFilePageDownloadsLicensedVideoAndShowsAttribution() {
        val resolution = MediaPageResolver().resolve(commonsPageUrl)
        assertTrue("Wikimedia Commons file page should resolve: $resolution", resolution is MediaPageResolution.Found)
        val media = (resolution as MediaPageResolution.Found).media
        assertTrue("The original file title should be shown", media.title.contains("Video-1564524973"))
        assertTrue("The file licence should be visible", media.rightsNote.contains("CC BY 2.0"))
        assertTrue("The creator attribution should be visible", media.rightsNote.contains("Becker1999"))
        val selected = media.variants.singleOrNull {
            DownloadFilePolicy.extension(null, it.url) == "webm" && it.sizeBytes?.let { size -> size in 1_000_000L..10_000_000L } == true
        }
        assertNotNull("A small original WebM should be available", selected)

        val store = LibraryStore(app)
        val queue = DownloadQueue(app, store)
        val chosen = selected!!
        val initialIds = store.all().map { it.id }.toSet()
        val queueKey = queue.enqueue(chosen.url, media.title, wifiOnly = false)
        var videoId: String? = null
        try {
            assertTrue("The licensed Commons WebM should finish downloading", eventually(180_000) {
                val item = store.all().firstOrNull {
                    it.id !in initialIds && it.sourceUrlHash == DownloadUrlIdentity.key(chosen.url)
                }
                if (item != null) {
                    videoId = item.id
                    return@eventually true
                }
                val failed = queue.snapshots().firstOrNull {
                    it.record.downloadId == queueKey && it.state == DownloadState.FAILED
                }
                if (failed != null) throw AssertionError("Wikimedia Commons transfer failed: ${failed.detail}")
                false
            })
            val saved = store.find(videoId!!)!!
            val file = store.fileFor(saved)
            assertTrue("The downloaded Commons file should be present", file.isFile)
            assertEquals("webm", MediaFileSniffer.detect(file))
            assertHasAudioAndVideo(file)
        } finally {
            queue.cancel(queueKey)
            videoId?.let { runCatching { store.remove(it) } }
        }
    }

    @Test
    fun permittedMediaCccPageOffersQualityAndDownloadsPlayableFile() {
        val resolution = MediaPageResolver().resolve(mediaCccPageUrl)
        assertTrue("media.ccc.de page should resolve: $resolution", resolution is MediaPageResolution.Found)
        val media = (resolution as MediaPageResolution.Found).media
        assertTrue("Expected the public event title", media.title.contains("Eröffnungsveranstaltung", ignoreCase = true))
        assertTrue("The event-specific licence reminder should be shown", media.rightsNote.contains("licence", ignoreCase = true))
        val selected = media.variants
            .filter { DownloadFilePolicy.extension(null, it.url) == "mp4" }
            .filter { it.sizeBytes != null && it.sizeBytes in 1_000_000L..15_000_000L }
            .minByOrNull { it.sizeBytes!! }
        assertNotNull("A small MP4 quality should be listed for the CC BY 4.0 sample", selected)

        val store = LibraryStore(app)
        val queue = DownloadQueue(app, store)
        val chosen = selected!!
        val initialIds = store.all().map { it.id }.toSet()
        val queueKey = queue.enqueue(chosen.url, media.title, wifiOnly = false)
        var videoId: String? = null
        try {
            assertTrue("The permitted media.ccc.de MP4 should finish downloading", eventually(180_000) {
                val item = store.all().firstOrNull {
                    it.id !in initialIds && it.sourceUrlHash == DownloadUrlIdentity.key(chosen.url)
                }
                if (item != null) {
                    videoId = item.id
                    return@eventually true
                }
                val failed = queue.snapshots().firstOrNull {
                    it.record.downloadId == queueKey && it.state == DownloadState.FAILED
                }
                if (failed != null) throw AssertionError("media.ccc.de transfer failed: ${failed.detail}")
                false
            })
            val saved = store.find(videoId!!)!!
            val file = store.fileFor(saved)
            assertTrue("The downloaded media.ccc.de file should be present", file.isFile)
            assertEquals("mp4", MediaFileSniffer.detect(file))
            assertHasAudioAndVideo(file)
        } finally {
            queue.cancel(queueKey)
            videoId?.let { runCatching { store.remove(it) } }
        }
    }

    @Test
    fun publicPeerTubePageDownloadsItsPermittedAudioVideoFile() {
        val resolution = MediaPageResolver().resolve(peerTubePageUrl)
        if (resolution is MediaPageResolution.Failed && resolution.message.startsWith("Could not reach that source")) {
            assumeTrue("PeerTube instance DNS is unavailable in this runner: ${resolution.message}", false)
        }
        assertTrue("Public PeerTube page should resolve: $resolution", resolution is MediaPageResolution.Found)
        val media = (resolution as MediaPageResolution.Found).media
        assertTrue("PeerTube title should come from public metadata", media.title.contains("The Newbie Linux Experience in 2025", ignoreCase = true))
        assertTrue("PeerTube source should remain identifiable", media.source.contains("video.macver.org", ignoreCase = true))
        assertTrue("The app should remind the user to check the licence", media.rightsNote.contains("licence", ignoreCase = true))

        val selected = media.variants
            .filter { DownloadFilePolicy.extension(null, it.url) == "mp4" }
            .filter { it.sizeBytes == null || it.sizeBytes in 1_000_000L..100_000_000L }
            .minByOrNull { it.sizeBytes ?: Long.MAX_VALUE }
        assertNotNull("A reasonably sized progressive MP4 quality should be listed", selected)

        val store = LibraryStore(app)
        val queue = DownloadQueue(app, store)
        val initialIds = store.all().map { it.id }.toSet()
        val chosen = selected!!
        val queueKey = queue.enqueue(chosen.url, media.title, wifiOnly = false)
        var videoId: String? = null
        try {
            assertTrue("The PeerTube MP4 should download into the offline library", eventually(300_000) {
                val item = store.all().firstOrNull {
                    it.id !in initialIds && it.sourceUrlHash == DownloadUrlIdentity.key(chosen.url)
                }
                if (item != null) {
                    videoId = item.id
                    return@eventually true
                }
                val failed = queue.snapshots().firstOrNull {
                    it.record.downloadId == queueKey && it.state == DownloadState.FAILED
                }
                if (failed != null) throw AssertionError("PeerTube transfer failed: ${failed.detail}")
                false
            })
            val saved = store.find(videoId!!)!!
            val file = store.fileFor(saved)
            assertTrue("Downloaded PeerTube media should be stored in the library", file.isFile)
            assertEquals("mp4", MediaFileSniffer.detect(file))
            assertHasAudioAndVideo(file)
        } finally {
            queue.cancel(queueKey)
            videoId?.let { runCatching { store.remove(it) } }
        }
    }

    private fun assertHasAudioAndVideo(file: File) {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            val types = (0 until extractor.trackCount).mapNotNull { index ->
                runCatching { extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME) }.getOrNull()
            }
            assertTrue("Downloaded media must contain a video track: $types", types.any { it.startsWith("video/") })
            assertTrue("Downloaded media must contain an audio track: $types", types.any { it.startsWith("audio/") })
        } finally {
            extractor.release()
        }
    }

    private data class PlayerSnapshot(val isPlaying: Boolean, val positionMs: Long)

    private fun playbackSnapshot(scenario: ActivityScenario<PlaybackActivity>): PlayerSnapshot {
        val result = AtomicReference<PlayerSnapshot>()
        scenario.onActivity { activity ->
            val player = activity.findViewById<PlayerView>(R.id.playerView).player
            result.set(PlayerSnapshot(player?.isPlaying == true, player?.currentPosition ?: 0L))
        }
        return result.get()
    }

    private fun isInPictureInPicture(scenario: ActivityScenario<PlaybackActivity>): Boolean {
        val result = AtomicReference<Boolean>()
        scenario.onActivity { activity -> result.set(activity.isInPictureInPictureMode) }
        return result.get()
    }

    private fun runShell(command: String): String {
        val descriptor = instrumentation.uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes().toString(Charsets.UTF_8) }
    }

    private fun eventually(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val deadline = android.os.SystemClock.elapsedRealtime() + timeoutMs
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return true
            Thread.sleep(250)
        }
        return false
    }
}
