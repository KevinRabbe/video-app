package dev.kevinrabbe.videoapp

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ActivityInfo
import android.view.WindowManager
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.atomic.AtomicReference

/**
 * Runs on an actual Android emulator. A short H.264 MP4 fixture is generated
 * by CI before the androidTest APK is assembled; tests never require Internet.
 */
@RunWith(AndroidJUnit4::class)
class OfflineAppSmokeTest {
    private val app: Context = ApplicationProvider.getApplicationContext()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun homeLaunchDoesNotOverrideBrightness() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                assertNotNull(activity.findViewById<EditText>(R.id.videoUrl))
                assertEquals(
                    WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE,
                    activity.window.attributes.screenBrightness,
                    0.0001f
                )
            }
        }
    }

    @Test
    fun browserShareWithTitlePrefillsLinkWithoutStartingDownload() {
        val intent = Intent(app, MainActivity::class.java).apply {
            action = Intent.ACTION_SEND
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, "Video title\nhttps://cdn.example/offline.mp4")
        }
        ActivityScenario.launch<MainActivity>(intent).use { scenario ->
            scenario.onActivity { activity ->
                assertEquals(
                    "https://cdn.example/offline.mp4",
                    activity.findViewById<EditText>(R.id.videoUrl).text.toString()
                )
                assertTrue(LibraryStore(app).all().none { it.id.startsWith("download-") && it.name == "offline" })
            }
        }
    }

    @Test
    fun wifiOnlyPreferenceDefaultsToSafeNetworkAndPersistsAcrossRecreate() {
        val prefs = app.getSharedPreferences("download_settings", Context.MODE_PRIVATE)
        val oldValue = prefs.getBoolean("wifi_only", true)
        try {
            prefs.edit().remove("wifi_only").commit()
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    val setting = activity.findViewById<CheckBox>(R.id.wifiOnlyDownloads)
                    assertTrue("Default must not allow metered mobile downloads", setting.isChecked)
                    setting.isChecked = false
                    assertEquals(false, prefs.getBoolean("wifi_only", true))
                }
                scenario.recreate()
                scenario.onActivity { activity ->
                    assertEquals(false,
                        activity.findViewById<CheckBox>(R.id.wifiOnlyDownloads).isChecked)
                }
            }
        } finally {
            prefs.edit().putBoolean("wifi_only", oldValue).commit()
        }
    }

    @Test
    fun offlineVideoOpensAndPersistsSeekPosition() {
        val id = createFixtureVideo()
        try {
            val intent = Intent(app, PlaybackActivity::class.java)
                .putExtra(PlaybackActivity.EXTRA_VIDEO_ID, id)
            ActivityScenario.launch<PlaybackActivity>(intent).use { scenario ->
                scenario.onActivity { activity ->
                    assertEquals(
                        WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE,
                        activity.window.attributes.screenBrightness,
                        0.0001f
                    )
                    val player = activity.findViewById<PlayerView>(R.id.playerView).player
                    assertNotNull("Media3 must initialize for a stored MP4", player)
                    player!!.seekTo(9_000)
                }
            }
            val saved = LibraryStore(app).find(id)
            assertNotNull(saved)
            assertTrue("A closed video must retain its playback position", saved!!.positionMs >= 8_000)
        } finally {
            LibraryStore(app).remove(id)
        }
    }

    @Test
    fun savedVideosAppearInLibraryAfterAsynchronousLoad() {
        val id = createFixtureVideo()
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                val activityRef = AtomicReference<MainActivity>()
                scenario.onActivity { activityRef.set(it) }
                assertTrue("Background library load should render the saved video", eventually(15_000) {
                    val activity = activityRef.get()
                    val rows = activity.findViewById<ViewGroup>(R.id.videoList)
                    fun containsName(view: View): Boolean =
                        (view is TextView && view.text.toString().contains("Offline smoke test")) ||
                            (view is ViewGroup && (0 until view.childCount).any {
                                containsName(view.getChildAt(it))
                            })
                    containsName(rows)
                })
            }
        } finally {
            LibraryStore(app).remove(id)
        }
    }

    @Test
    fun renameDoesNotModifyPersistentVideoAndSurvivesReopeningLibrary() {
        val id = createFixtureVideo()
        try {
            val store = LibraryStore(app)
            val before = store.find(id)!!
            val file = store.fileFor(before)
            val originalLength = file.length()
            assertTrue(store.rename(id, "  Season 01 / Episode 02  "))
            assertEquals("Season 01 / Episode 02", LibraryStore(app).find(id)!!.name)
            assertEquals(originalLength, file.length())
            assertTrue(file.isFile)
        } finally {
            LibraryStore(app).remove(id)
        }
    }

    @Test
    fun playerRetainsSeekPositionThroughActivityRecreation() {
        val id = createFixtureVideo()
        try {
            val intent = Intent(app, PlaybackActivity::class.java)
                .putExtra(PlaybackActivity.EXTRA_VIDEO_ID, id)
            ActivityScenario.launch<PlaybackActivity>(intent).use { scenario ->
                scenario.onActivity { activity ->
                    val player = activity.findViewById<PlayerView>(R.id.playerView).player!!
                    player.pause()
                    player.seekTo(12_000)
                }
                scenario.recreate()
                scenario.onActivity { activity ->
                    val newPlayer = activity.findViewById<PlayerView>(R.id.playerView).player!!
                    assertTrue(
                        "Playback position should survive Activity recreation",
                        newPlayer.currentPosition >= 11_000L
                    )
                }
            }
        } finally {
            LibraryStore(app).remove(id)
        }
    }

    @Test
    fun landscapeToggleDoesNotOverrideBrightness() {
        val id = createFixtureVideo()
        try {
            val intent = Intent(app, PlaybackActivity::class.java)
                .putExtra(PlaybackActivity.EXTRA_VIDEO_ID, id)
            ActivityScenario.launch<PlaybackActivity>(intent).use { scenario ->
                scenario.onActivity { activity ->
                    val rotate = activity.findViewById<Button>(R.id.rotateVideo)
                    assertNotNull(rotate)
                    rotate.performClick()
                    assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
                        activity.requestedOrientation)
                    assertEquals(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE,
                        activity.window.attributes.screenBrightness, 0.0001f)
                    rotate.performClick()
                    assertEquals(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
                        activity.requestedOrientation)
                }
            }
        } finally {
            LibraryStore(app).remove(id)
        }
    }

    @Test
    fun homeActionAutomaticallyEntersPipWhenVideoIsPlaying() {
        assumeTrue(
            "Automatic PiP requires Android 12+ and system PiP support",
            android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S &&
                app.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
        )
        val id = createFixtureVideo()
        try {
            val intent = Intent(app, PlaybackActivity::class.java)
                .putExtra(PlaybackActivity.EXTRA_VIDEO_ID, id)
            ActivityScenario.launch<PlaybackActivity>(intent).use { scenario ->
                val activityRef = AtomicReference<PlaybackActivity>()
                scenario.onActivity { activityRef.set(it) }
                assertTrue("Offline file should play before Home", eventually(15_000) {
                    activityRef.get()?.findViewById<PlayerView>(R.id.playerView)?.player?.isPlaying == true
                })
                instrumentation.uiAutomation.executeShellCommand("input keyevent KEYCODE_HOME").close()
                assertTrue("Home should automatically enter system PiP", eventually(12_000) {
                    activityRef.get()?.isInPictureInPictureMode == true
                })
                assertTrue("Playback must continue in automatic PiP", eventually(5_000) {
                    activityRef.get()?.findViewById<PlayerView>(R.id.playerView)?.player?.isPlaying == true
                })
            }
        } finally {
            LibraryStore(app).remove(id)
        }
    }

    @Test
    fun pipButtonEntersPictureInPictureDuringOfflinePlayback() {
        assumeTrue(
            "PiP is not available on this Android emulator",
            app.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
        )
        val id = createFixtureVideo()
        try {
            val intent = Intent(app, PlaybackActivity::class.java)
                .putExtra(PlaybackActivity.EXTRA_VIDEO_ID, id)
            ActivityScenario.launch<PlaybackActivity>(intent).use { scenario ->
                val activityRef = AtomicReference<PlaybackActivity>()
                scenario.onActivity { activityRef.set(it) }
                assertTrue("The offline MP4 should start playing", eventually(15_000) {
                    activityRef.get()?.findViewById<PlayerView>(R.id.playerView)?.player?.isPlaying == true
                })
                instrumentation.runOnMainSync {
                    activityRef.get().findViewById<Button>(R.id.enterPip).performClick()
                }
                assertTrue("PiP button should enter system PiP", eventually(8_000) {
                    activityRef.get().isInPictureInPictureMode
                })
                assertTrue("Offline playback should continue in PiP", eventually(5_000) {
                    activityRef.get().findViewById<PlayerView>(R.id.playerView).player?.isPlaying == true
                })
            }
        } finally {
            LibraryStore(app).remove(id)
        }
    }

    private fun createFixtureVideo(): String {
        val id = "download-" + System.currentTimeMillis() + (0..9999).random()
        val staging = File(app.getExternalFilesDir("download-staging"), "$id.part")
        staging.parentFile?.mkdirs()
        try {
            instrumentation.context.assets.open("smoke.mp4").use { input ->
                staging.outputStream().use { output -> input.copyTo(output) }
            }
            LibraryStore(app).importDownloadedFile(id, staging, "Offline smoke test", "mp4")
            return id
        } finally {
            staging.delete()
        }
    }

    private fun eventually(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val deadline = android.os.SystemClock.elapsedRealtime() + timeoutMs
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            var result = false
            instrumentation.runOnMainSync { result = condition() }
            if (result) return true
            Thread.sleep(150)
        }
        return false
    }
}
