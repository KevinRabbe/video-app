package dev.kevinrabbe.videoapp

import android.content.Context
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.view.WindowManager
import android.view.InputDevice
import android.view.MotionEvent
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
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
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

    @Test
    fun doubleTapSeekIntervalAndDirectionPersistAcrossRecreation() {
        val store = LibraryStore(app)
        val id = createFixtureVideo("smoke.mp4")
        val preferences = app.getSharedPreferences("playback_preferences", Context.MODE_PRIVATE)
        val oldInterval = preferences.getInt("seek_interval_seconds", 10)
        try {
            val intent = Intent(app, PlaybackActivity::class.java)
                .putExtra(PlaybackActivity.EXTRA_VIDEO_ID, id)
            ActivityScenario.launch<PlaybackActivity>(intent).use { scenario ->
                val activityRef = AtomicReference<PlaybackActivity>()
                scenario.onActivity { activity ->
                    activityRef.set(activity)
                    activity.findViewById<Button>(R.id.playbackMore).performClick()
                }
                assertTrue("The initial player should finish preparing before gesture setup", eventually(15_000) {
                    val player = activityRef.get()?.findViewById<PlayerView>(R.id.playerView)?.player
                    player != null && player.playbackState == androidx.media3.common.Player.STATE_READY &&
                        player.duration >= 20_000L
                })
                scenario.onActivity { activity ->
                    val player = activity.findViewById<PlayerView>(R.id.playerView).player!!
                    player.pause()
                    player.seekTo(5_000L)
                }
                assertTrue("The initial test position should settle before gesture setup", eventually(3_000) {
                    kotlin.math.abs(activityRef.get().findViewById<PlayerView>(R.id.playerView).player!!.currentPosition - 5_000L) < 1_000L
                })
                clickDialogItem("Double-tap seek interval")
                clickDialogItem("15 seconds")
                assertTrue("The seek interval choice should persist", eventually(3_000) {
                    preferences.getInt("seek_interval_seconds", 10) == 15
                })

                val rightBounds = AtomicReference<IntArray>()
                scenario.onActivity { activity ->
                    val view = activity.findViewById<PlayerView>(R.id.playerView)
                    val point = IntArray(2)
                    view.getLocationOnScreen(point)
                    rightBounds.set(intArrayOf(point[0], point[1], view.width, view.height))
                }
                rightBounds.get().let { bounds ->
                    injectDoubleTap(bounds[0] + bounds[2] * 3 / 4, bounds[1] + bounds[3] / 2)
                }
                val rightSeekReached = eventually(5_000) {
                    val player = activityRef.get().findViewById<PlayerView>(R.id.playerView).player!!
                    player.pause()
                    player.currentPosition in 19_000L..22_000L
                }
                val rightState = AtomicReference<Pair<Long, Long>>()
                scenario.onActivity { activity ->
                    val player = activity.findViewById<PlayerView>(R.id.playerView).player!!
                    rightState.set(player.currentPosition to player.duration)
                }
                assertTrue(
                    "Right-side double tap should seek forward by 15 seconds; " +
                        "position=${rightState.get().first}ms, duration=${rightState.get().second}ms",
                    rightSeekReached
                )

                scenario.recreate()
                scenario.onActivity { activityRef.set(it) }
                assertEquals("Seek interval should remain set after Activity recreation", 15,
                    preferences.getInt("seek_interval_seconds", 10))
                assertTrue("The recreated player should finish preparing before the reverse seek",
                    eventually(15_000) {
                        val player = activityRef.get()?.findViewById<PlayerView>(R.id.playerView)?.player
                        player != null && player.playbackState == androidx.media3.common.Player.STATE_READY &&
                            player.duration >= 20_000L
                    })
                scenario.onActivity {
                    val player = it.findViewById<PlayerView>(R.id.playerView).player!!
                    player.pause()
                    player.seekTo(20_000L)
                }
                assertTrue("The recreated player should reach the reverse-seek start position", eventually(3_000) {
                    kotlin.math.abs(activityRef.get().findViewById<PlayerView>(R.id.playerView).player!!.currentPosition - 20_000L) < 1_000L
                })
                val leftBounds = AtomicReference<IntArray>()
                scenario.onActivity { activity ->
                    val view = activity.findViewById<PlayerView>(R.id.playerView)
                    val point = IntArray(2)
                    view.getLocationOnScreen(point)
                    leftBounds.set(intArrayOf(point[0], point[1], view.width, view.height))
                }
                leftBounds.get().let { bounds ->
                    injectDoubleTap(bounds[0] + bounds[2] / 4, bounds[1] + bounds[3] / 2)
                }
                val leftSeekReached = eventually(5_000) {
                    val player = activityRef.get().findViewById<PlayerView>(R.id.playerView).player!!
                    player.pause()
                    player.currentPosition in 3_000L..7_000L
                }
                val finalPosition = AtomicReference<Long>()
                val duration = AtomicReference<Long>()
                scenario.onActivity { activity ->
                    val player = activity.findViewById<PlayerView>(R.id.playerView).player!!
                    finalPosition.set(player.currentPosition)
                    duration.set(player.duration)
                }
                assertTrue(
                    "Left-side double tap should seek backward by 15 seconds; " +
                        "position=${finalPosition.get()}ms, duration=${duration.get()}ms",
                    leftSeekReached
                )
            }
        } finally {
            preferences.edit().putInt("seek_interval_seconds", oldInterval).commit()
            store.remove(id)
        }
    }

    @Test
    fun sleepTimerCanBeSetCancelledAndExpiresAfterActivityRecreation() {
        val store = LibraryStore(app)
        val id = createFixtureVideo("smoke.mp4")
        try {
            val intent = Intent(app, PlaybackActivity::class.java)
                .putExtra(PlaybackActivity.EXTRA_VIDEO_ID, id)
            ActivityScenario.launch<PlaybackActivity>(intent).use { scenario ->
                val activityRef = AtomicReference<PlaybackActivity>()
                scenario.onActivity {
                    activityRef.set(it)
                    it.findViewById<Button>(R.id.playbackMore).performClick()
                }
                clickDialogItem("Sleep timer")
                clickDialogItem("15 minutes")
                assertTrue("Selecting a timer should set a deadline", eventually(3_000) {
                    sleepTimerEnd(activityRef.get()) > System.currentTimeMillis()
                })

                scenario.onActivity { it.findViewById<Button>(R.id.playbackMore).performClick() }
                clickDialogItem("Sleep timer")
                clickDialogItem("Off")
                assertTrue("Off should cancel the pending timer", eventually(3_000) {
                    sleepTimerEnd(activityRef.get()) == 0L
                })

                scenario.onActivity { it.findViewById<Button>(R.id.playbackMore).performClick() }
                clickDialogItem("Sleep timer")
                clickDialogItem("15 minutes")
                scenario.onActivity { startSleepTimer(it, System.currentTimeMillis() + 2_500L) }
                scenario.recreate()
                scenario.onActivity { activityRef.set(it) }
                assertTrue("A pending timer should restore after Activity recreation", eventually(2_000) {
                    sleepTimerEnd(activityRef.get()) > System.currentTimeMillis()
                })

                assertTrue("The restored timer should pause playback on expiry", eventually(5_000) {
                    val activity = activityRef.get()
                    val player = activity.findViewById<PlayerView>(R.id.playerView).player!!
                    !player.isPlaying && sleepTimerEnd(activity) == 0L
                })
            }
        } finally {
            store.remove(id)
        }
    }

    @Test
    fun nextEpisodeSkipsMissingFileAndStopsAtFinalEpisode() {
        val store = LibraryStore(app)
        val firstId = createFixtureVideo("smoke.mp4")
        val missingId = createFixtureVideo("smoke.mp4")
        val lastId = createFixtureVideo("smoke.mp4")
        val group = store.createSeries("Playback transition fixture")
        val ids = listOf(firstId, missingId, lastId)
        try {
            ids.forEachIndexed { index, id ->
                store.assignSeries(id, group.id)
                store.saveEpisodeMetadata(id, 1, index + 1)
            }
            assertTrue("The missing middle episode file should be removed for the test",
                store.fileFor(store.find(missingId)!!).delete())

            val intent = Intent(app, PlaybackActivity::class.java)
                .putExtra(PlaybackActivity.EXTRA_VIDEO_ID, firstId)
            ActivityScenario.launch<PlaybackActivity>(intent).use { scenario ->
                val initial = AtomicReference<PlaybackActivity>()
                scenario.onActivity { initial.set(it) }
                assertTrue("First episode should prepare", eventually(15_000) {
                    val player = initial.get()?.findViewById<PlayerView>(R.id.playerView)?.player
                    player != null && player.duration > 0L
                })
                scenario.onActivity { activity ->
                    val player = activity.findViewById<PlayerView>(R.id.playerView).player!!
                    player.pause()
                    player.seekTo((player.duration - 300L).coerceAtLeast(0L))
                    player.play()
                }
                assertTrue("Playback should transition past a missing middle file to the next saved episode",
                    eventually(15_000) { resumedPlayback()?.intent?.getStringExtra(PlaybackActivity.EXTRA_VIDEO_ID) == lastId })
                assertTrue("The final episode should start playing", eventually(10_000) {
                    val player = resumedPlayback()?.findViewById<PlayerView>(R.id.playerView)?.player
                    player?.isPlaying == true
                })

                val finalActivity = AtomicReference<PlaybackActivity>()
                instrumentation.runOnMainSync { finalActivity.set(resumedPlayback()) }
                assertNotNull(finalActivity.get())
                instrumentation.runOnMainSync {
                    val player = finalActivity.get().findViewById<PlayerView>(R.id.playerView).player!!
                    player.pause()
                    player.seekTo((player.duration - 300L).coerceAtLeast(0L))
                    player.play()
                }
                assertTrue("The final episode should end without launching another Activity", eventually(15_000) {
                    val current = resumedPlayback()
                    current?.intent?.getStringExtra(PlaybackActivity.EXTRA_VIDEO_ID) == lastId &&
                        !current.isFinishing &&
                        current.findViewById<PlayerView>(R.id.playerView).player?.playbackState == androidx.media3.common.Player.STATE_ENDED
                })
            }
        } finally {
            instrumentation.runOnMainSync {
                ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                    .filterIsInstance<PlaybackActivity>().forEach(Activity::finish)
            }
            runCatching { store.removeSeries(group.id) }
            ids.forEach { runCatching { store.remove(it) } }
        }
    }

    private fun injectDoubleTap(x: Int, y: Int) {
        val downTime = SystemClock.uptimeMillis()
        fun inject(action: Int, offsetMs: Long) {
            val event = MotionEvent.obtain(
                downTime, downTime + offsetMs, action, x.toFloat(), y.toFloat(), 0
            )
            event.setSource(InputDevice.SOURCE_TOUCHSCREEN)
            try {
                instrumentation.sendPointerSync(event)
            } finally {
                event.recycle()
            }
        }
        // Use fixed event times so command latency cannot turn the two taps into separate singles.
        inject(MotionEvent.ACTION_DOWN, 0)
        inject(MotionEvent.ACTION_UP, 40)
        inject(MotionEvent.ACTION_DOWN, 120)
        inject(MotionEvent.ACTION_UP, 160)
    }

    private fun resumedPlayback(): PlaybackActivity? =
        ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
            .firstOrNull { it is PlaybackActivity } as? PlaybackActivity

    private fun sleepTimerEnd(activity: PlaybackActivity): Long =
        PlaybackActivity::class.java.getDeclaredField("sleepEndTimeMs").run {
            isAccessible = true
            getLong(activity)
        }

    private fun startSleepTimer(activity: PlaybackActivity, endTimeMs: Long) {
        PlaybackActivity::class.java.getDeclaredMethod("startSleepTimer", Long::class.javaPrimitiveType).run {
            isAccessible = true
            invoke(activity, endTimeMs)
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
        device.waitForIdle()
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
