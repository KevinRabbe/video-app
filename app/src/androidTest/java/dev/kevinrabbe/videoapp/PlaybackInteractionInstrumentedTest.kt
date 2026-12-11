package dev.kevinrabbe.videoapp

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.view.WindowManager
import android.widget.Button
import androidx.media3.common.C
import androidx.media3.common.text.CueGroup
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class PlaybackInteractionInstrumentedTest {
    private val app: Context = ApplicationProvider.getApplicationContext()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device by lazy { UiDevice.getInstance(instrumentation) }

    @Test
    fun audioTrackSelectionAndPlaybackSpeedControlsChangeThePlayer() {
        val store = LibraryStore(app)
        val videoId = createFixtureVideo("playback-interactions.mp4")
        try {
            val intent = Intent(app, PlaybackActivity::class.java)
                .putExtra(PlaybackActivity.EXTRA_VIDEO_ID, videoId)
            ActivityScenario.launch<PlaybackActivity>(intent).use { scenario ->
                val playerRef = AtomicReference<ExoPlayer>()
                scenario.onActivity { activity ->
                    playerRef.set(activity.findViewById<PlayerView>(R.id.playerView).player as ExoPlayer)
                }
                val player = playerRef.get()
                assertTrue("The muxed fixture should expose two audio tracks", eventually(15_000) {
                    player.currentTracks.groups
                        .filter { it.type == C.TRACK_TYPE_AUDIO }
                        .sumOf { it.length } == 2
                })
                val initialLanguage = AtomicReference<String?>()
                scenario.onActivity { initialLanguage.set(selectedTrack(player, C.TRACK_TYPE_AUDIO)?.language) }
                assertNotNull("Media3 should select an audio track before interaction", initialLanguage.get())

                scenario.onActivity { activity ->
                    activity.findViewById<Button>(R.id.playbackMore).performClick()
                }
                clickDialogItem("Audio tracks")
                clickDialogItem("German")
                confirmTrackSelectionDialog()

                val switched = eventually(8_000) {
                    selectedTrack(player, C.TRACK_TYPE_AUDIO)?.let {
                        it.language == "de" || it.language == "deu" || it.label?.contains("Secondary fixture audio") == true
                    } == true
                }
                val selectedDescription = AtomicReference<String?>()
                scenario.onActivity {
                    selectedDescription.set(selectedTrack(player, C.TRACK_TYPE_AUDIO)?.let {
                        "language=${it.language}, label=${it.label}, id=${it.id}"
                    })
                }
                assertTrue("The Audio tracks dialog should switch to the second track; selected: ${selectedDescription.get()}",
                    switched)

                scenario.onActivity { activity ->
                    player.pause()
                    activity.findViewById<Button>(R.id.playbackMore).performClick()
                }
                clickDialogItem("Playback speed")
                clickDialogItem("1.5×")
                assertTrue("The speed picker should set Media3 to 1.5×", eventually(5_000) {
                    kotlin.math.abs(player.playbackParameters.speed - 1.5f) < 0.01f
                })
            }
        } finally {
            store.remove(videoId)
        }
    }

    @Test
    fun embeddedAndExternalSubtitleTracksRenderTheirText() {
        val store = LibraryStore(app)
        val embeddedId = createFixtureVideo("playback-interactions.mp4")
        val externalId = createFixtureVideo("smoke.mp4")
        val externalSource = File(app.cacheDir, "external-subtitle-" + externalId + ".vtt")
        try {
            val externalText = "WEBVTT\n\n00:00:01.000 --> 00:00:12.000\nExternal subtitle fixture\n"
            externalSource.writeText(externalText)
            store.importExternalSubtitle(externalId, Uri.fromFile(externalSource))

            val embeddedIntent = Intent(app, PlaybackActivity::class.java)
                .putExtra(PlaybackActivity.EXTRA_VIDEO_ID, embeddedId)
            ActivityScenario.launch<PlaybackActivity>(embeddedIntent).use { scenario ->
                val playerRef = AtomicReference<ExoPlayer>()
                val visibleCue = AtomicReference("")
                scenario.onActivity { activity ->
                    val player = activity.findViewById<PlayerView>(R.id.playerView).player as ExoPlayer
                    playerRef.set(player)
                    player.pause()
                    player.addListener(object : Player.Listener {
                        override fun onCues(cueGroup: CueGroup) {
                            visibleCue.set(cueGroup.cues.joinToString("\n") { it.text?.toString().orEmpty() })
                        }
                    })
                }
                val player = playerRef.get()
                assertTrue("The MP4 fixture should expose an embedded subtitle track", eventually(15_000) {
                    player.currentTracks.groups.any { it.type == C.TRACK_TYPE_TEXT }
                })
                scenario.onActivity { activity -> activity.findViewById<Button>(R.id.playbackMore).performClick() }
                clickDialogItem("Subtitle tracks")
                clickSingleTrackRow()
                confirmTrackSelectionDialog()
                assertTrue("The embedded subtitle track should become selected", eventually(8_000) {
                    player.currentTracks.groups.any { group ->
                        group.type == C.TRACK_TYPE_TEXT && (0 until group.length).any(group::isTrackSelected)
                    }
                })
                scenario.onActivity {
                    player.seekTo(1_000L)
                    player.play()
                }
                assertTrue("Media3 should emit the embedded subtitle cue", eventually(8_000) {
                    visibleCue.get().contains("Embedded subtitle fixture")
                })
            }

            val externalIntent = Intent(app, PlaybackActivity::class.java)
                .putExtra(PlaybackActivity.EXTRA_VIDEO_ID, externalId)
            ActivityScenario.launch<PlaybackActivity>(externalIntent).use { scenario ->
                val playerRef = AtomicReference<ExoPlayer>()
                val visibleCue = AtomicReference("")
                scenario.onActivity { activity ->
                    val player = activity.findViewById<PlayerView>(R.id.playerView).player as ExoPlayer
                    playerRef.set(player)
                    player.addListener(object : Player.Listener {
                        override fun onCues(cueGroup: CueGroup) {
                            visibleCue.set(cueGroup.cues.joinToString("\n") { it.text?.toString().orEmpty() })
                        }
                    })
                    player.seekTo(1_000L)
                }
                assertTrue("The external VTT track should render its cue", eventually(8_000) {
                    visibleCue.get().contains("External subtitle fixture")
                })
                assertTrue("The selected subtitle should be copied into app-owned storage",
                    store.externalSubtitleFile(externalId)?.isFile == true)
            }
        } finally {
            store.removeExternalSubtitle(embeddedId)
            store.removeExternalSubtitle(externalId)
            externalSource.delete()
            store.remove(embeddedId)
            store.remove(externalId)
        }
    }

    private fun createFixtureVideo(assetName: String): String {
        val id = "download-" + System.currentTimeMillis() + (0..9999).random()
        val staging = File(app.getExternalFilesDir("download-staging"), id + ".part")
        staging.parentFile?.mkdirs()
        try {
            instrumentation.context.assets.open(assetName).use { input ->
                staging.outputStream().use { output -> input.copyTo(output) }
            }
            storeForImport().importDownloadedFile(id, staging, "Playback interaction fixture", "mp4")
            return id
        } finally {
            staging.delete()
        }
    }

    private fun storeForImport() = LibraryStore(app)

    private fun selectedTrack(player: ExoPlayer, trackType: Int) =
        player.currentTracks.groups.asSequence()
            .filter { it.type == trackType }
            .flatMap { group ->
                (0 until group.length).asSequence()
                    .filter(group::isTrackSelected)
                    .map(group::getTrackFormat)
            }
            .firstOrNull()

    private fun clickDialogItem(text: String) {
        val item = device.wait(Until.findObject(By.textContains(text)), 5_000)
        if (item == null) {
            val hierarchy = File(app.cacheDir, "playback-dialog.xml")
            device.dumpWindowHierarchy(hierarchy)
            throw AssertionError("Expected dialog row containing '$text' was not shown. UI: " + hierarchy.readText())
        }
        item.click()
    }

    private fun clickSingleTrackRow() {
        val rows = device.wait(Until.findObjects(By.clazz("android.widget.CheckedTextView")), 3_000)
            ?: throw AssertionError("Native subtitle selection view did not expose checked rows")
        if (rows.size < 2) throw AssertionError("Expected Off plus the single embedded subtitle track, found ${rows.size} checked rows")
        rows.last().click()
    }

    private fun confirmTrackSelectionDialog() {
        val positive = device.wait(Until.findObject(By.text("OK")), 3_000)
            ?: throw AssertionError("Native track dialog did not expose its OK button")
        positive.click()
    }

    private fun eventually(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            val result = AtomicBoolean(false)
            instrumentation.runOnMainSync { result.set(condition()) }
            if (result.get()) return true
            Thread.sleep(100)
        }
        return false
    }
}
