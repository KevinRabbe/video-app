package dev.kevinrabbe.videoapp

import android.app.AlertDialog
import android.app.PictureInPictureParams
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.net.Uri
import android.os.Bundle
import android.util.Rational
import android.view.GestureDetector
import android.view.MotionEvent
import android.graphics.Rect
import android.view.View
import android.widget.Button
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.ui.PlayerView
import androidx.media3.ui.TrackSelectionDialogBuilder
import kotlin.math.roundToInt

class PlaybackActivity : ComponentActivity() {
    companion object {
        const val EXTRA_VIDEO_ID = "video_id"
        private const val STATE_POSITION_MS = "offline_playback_position_ms"
        private const val STATE_SLEEP_END = "sleep_timer_end_ms"
    }

    private val store by lazy { LibraryStore(applicationContext) }
    private lateinit var playerView: PlayerView
    private lateinit var actions: View
    private var videoId: String? = null
    private var player: ExoPlayer? = null
    private var session: MediaSession? = null
    private val checkpointHandler = Handler(Looper.getMainLooper())
    private val checkpoint = object : Runnable {
        override fun run() {
            if (isFinishing || isDestroyed) return
            persistPosition()
            checkpointHandler.postDelayed(this, 8_000L)
        }
    }
    private var videoAspectRatio = Rational(16, 9)
    private var manualLandscape = false
    private var sleepEndTimeMs = 0L
    private var trackingSeekGesture = false
    private val sleepHandler = Handler(Looper.getMainLooper())
    private val sleepTimer = Runnable {
        sleepEndTimeMs = 0L
        player?.pause()
        Toast.makeText(this, "Sleep timer finished", Toast.LENGTH_SHORT).show()
    }
    private val subtitlePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val id = videoId
            if (id != null) {
                runCatching { store.importExternalSubtitle(id, uri) }
                    .onSuccess { rebuildCurrentMediaItem() }
                    .onFailure { Toast.makeText(this, it.message ?: "Could not load subtitles", Toast.LENGTH_LONG).show() }
            }
        }
    }
    private val seekGestures by lazy {
        GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(event: MotionEvent): Boolean = true

            override fun onDoubleTap(event: MotionEvent): Boolean {
                val exo = player ?: return false
                val seconds = getSharedPreferences("playback_preferences", MODE_PRIVATE)
                    .getInt("seek_interval_seconds", 10).coerceIn(5, 60)
                val forward = event.x >= playerView.width / 2f
                val delta = seconds * 1_000L * if (forward) 1 else -1
                val target = (exo.currentPosition + delta).coerceAtLeast(0L)
                exo.seekTo(target)
                Toast.makeText(this@PlaybackActivity, if (forward) "+${seconds}s" else "-${seconds}s", Toast.LENGTH_SHORT).show()
                return true
            }
        })
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (this::playerView.isInitialized && player != null) {
            val surface = playerView.videoSurfaceView
            val surfaceBounds = Rect()
            val location = IntArray(2)
            playerView.getLocationOnScreen(location)
            val insideSurface = surface?.getGlobalVisibleRect(surfaceBounds) == true &&
                surfaceBounds.contains(event.rawX.toInt(), event.rawY.toInt())
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                trackingSeekGesture = insideSurface
            }
            if (trackingSeekGesture) {
                val localEvent = MotionEvent.obtain(event)
                localEvent.offsetLocation(
                    event.rawX - event.x - location[0],
                    event.rawY - event.y - location[1]
                )
                seekGestures.onTouchEvent(localEvent)
                localEvent.recycle()
                if (event.actionMasked == MotionEvent.ACTION_UP ||
                    event.actionMasked == MotionEvent.ACTION_CANCEL
                ) {
                    trackingSeekGesture = false
                }
            }
        }
        // Keep normal Media3 controls and its single-tap behavior intact.
        return super.dispatchTouchEvent(event)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val item = intent.getStringExtra(EXTRA_VIDEO_ID)?.let { store.find(it) }
        if (item == null || !store.fileFor(item).isFile) {
            Toast.makeText(this, "Video file unavailable", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        videoId = item.id
        setContentView(R.layout.activity_playback)
        playerView = findViewById(R.id.playerView)
        actions = findViewById(R.id.playbackActions)
        findViewById<Button>(R.id.closePlayer).setOnClickListener { finish() }
        findViewById<Button>(R.id.enterPip).setOnClickListener { enterPip() }
        findViewById<Button>(R.id.playbackMore).setOnClickListener { showPlaybackOptions() }
        manualLandscape = savedInstanceState?.getBoolean("manual_landscape") ?: false
        if (manualLandscape) requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        findViewById<Button>(R.id.rotateVideo).apply {
            text = if (manualLandscape) getString(R.string.follow_orientation)
                else getString(R.string.landscape)
            setOnClickListener {
                manualLandscape = !manualLandscape
                requestedOrientation = if (manualLandscape)
                    ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                text = if (manualLandscape) getString(R.string.follow_orientation)
                    else getString(R.string.landscape)
            }
        }

        val exo = ExoPlayer.Builder(this).build()
        player = exo
        session = MediaSession.Builder(this, exo).setId("video-${item.id}").build()
        playerView.player = exo
        exo.setMediaItem(mediaItemFor(item))
        exo.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) {
                    persistPosition()
                    videoId?.let { store.setWatched(it, true) }
                    playNextEpisodeIfAvailable()
                }
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) videoId?.let { store.setWatched(it, null) }
                updatePictureInPictureSettings()
            }
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    val ratio = (videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height)
                        .coerceIn(0.42f, 2.38f)
                    videoAspectRatio = Rational((ratio * 1000).roundToInt(), 1000)
                    updatePictureInPictureSettings()
                }
            }
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                Toast.makeText(this@PlaybackActivity, "Unable to play this file", Toast.LENGTH_LONG).show()
            }
        })
        exo.prepare()
        val restoredSleepEnd = savedInstanceState?.getLong(STATE_SLEEP_END, 0L) ?: 0L
        if (restoredSleepEnd > System.currentTimeMillis()) startSleepTimer(restoredSleepEnd)
        val recoveredPosition = if (savedInstanceState?.containsKey(STATE_POSITION_MS) == true) {
            savedInstanceState.getLong(STATE_POSITION_MS)
        } else item.positionMs
        exo.seekTo(PlaybackCheckpoint.resumeAt(recoveredPosition, item.durationMs))
        exo.playWhenReady = true
        updatePictureInPictureSettings()
        checkpointHandler.postDelayed(checkpoint, 8_000L)
    }

    private fun showPlaybackOptions() {
        val options = arrayOf(
            getString(R.string.playback_speed),
            getString(R.string.audio_tracks),
            getString(R.string.subtitle_tracks),
            getString(R.string.load_subtitles),
            getString(R.string.remove_subtitles),
            getString(R.string.seek_interval),
            getString(R.string.sleep_timer)
        )
        AlertDialog.Builder(this).setTitle(R.string.playback_options).setItems(options) { _, index ->
            when (index) {
                0 -> choosePlaybackSpeed()
                1 -> showTrackSelection(C.TRACK_TYPE_AUDIO, R.string.audio_tracks)
                2 -> showTrackSelection(C.TRACK_TYPE_TEXT, R.string.subtitle_tracks)
                3 -> subtitlePicker.launch(arrayOf("text/vtt", "application/x-subrip", "application/srt"))
                4 -> {
                    videoId?.let(store::removeExternalSubtitle)
                    rebuildCurrentMediaItem()
                }
                5 -> chooseSeekInterval()
                6 -> chooseSleepTimer()
            }
        }.show()
    }

    private fun showTrackSelection(trackType: Int, title: Int) {
        val exo = player ?: return
        TrackSelectionDialogBuilder(this, getString(title), exo, trackType).build().show()
    }

    private fun choosePlaybackSpeed() {
        val speeds = floatArrayOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)
        val labels = speeds.map { "${it}×" }.toTypedArray()
        AlertDialog.Builder(this).setTitle(R.string.playback_speed).setItems(labels) { _, which ->
            player?.setPlaybackSpeed(speeds[which])
        }.show()
    }

    private fun chooseSeekInterval() {
        val seconds = intArrayOf(5, 10, 15, 30, 60)
        val labels = seconds.map { "$it seconds" }.toTypedArray()
        val prefs = getSharedPreferences("playback_preferences", MODE_PRIVATE)
        val selected = seconds.indexOf(prefs.getInt("seek_interval_seconds", 10)).coerceAtLeast(0)
        AlertDialog.Builder(this).setTitle(R.string.seek_interval)
            .setSingleChoiceItems(labels, selected) { dialog, which ->
                prefs.edit().putInt("seek_interval_seconds", seconds[which]).apply()
                dialog.dismiss()
            }.setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun chooseSleepTimer() {
        val minutes = arrayOf(0, 15, 30, 45, 60)
        val labels = arrayOf("Off", "15 minutes", "30 minutes", "45 minutes", "60 minutes")
        AlertDialog.Builder(this).setTitle(R.string.sleep_timer).setItems(labels) { _, which ->
            if (minutes[which] == 0) {
                sleepHandler.removeCallbacks(sleepTimer)
                sleepEndTimeMs = 0L
            } else {
                startSleepTimer(System.currentTimeMillis() + minutes[which] * 60_000L)
            }
        }.show()
    }

    private fun startSleepTimer(endTimeMs: Long) {
        sleepHandler.removeCallbacks(sleepTimer)
        sleepEndTimeMs = endTimeMs
        sleepHandler.postDelayed(sleepTimer, (endTimeMs - System.currentTimeMillis()).coerceAtLeast(0L))
    }

    private fun mediaItemFor(item: StoredVideo): MediaItem {
        val builder = MediaItem.Builder().setUri(Uri.fromFile(store.fileFor(item)))
        val subtitle = store.externalSubtitleFile(item.id)
        if (subtitle != null) {
            val mime = if (subtitle.extension.equals("vtt", true)) MimeTypes.TEXT_VTT else MimeTypes.APPLICATION_SUBRIP
            val configuration = MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(subtitle))
                .setMimeType(mime).setLanguage("und").setSelectionFlags(C.SELECTION_FLAG_DEFAULT).build()
            builder.setSubtitleConfigurations(listOf(configuration))
        }
        return builder.build()
    }

    private fun rebuildCurrentMediaItem() {
        val id = videoId ?: return
        val item = store.find(id) ?: return
        val exo = player ?: return
        val position = exo.currentPosition.coerceAtLeast(0L)
        val shouldPlay = exo.playWhenReady
        exo.setMediaItem(mediaItemFor(item), position)
        exo.prepare()
        exo.playWhenReady = shouldPlay
    }

    private fun playNextEpisodeIfAvailable() {
        val current = videoId?.let(store::find) ?: return
        val videos = store.all()
        val next = NextEpisodePolicy.nextAfter(
            current,
            videos.filter { store.fileFor(it).isFile }
        )
        if (next == null) {
            if (NextEpisodePolicy.nextAfter(current, videos) != null) {
                Toast.makeText(this, "The next episode file is unavailable", Toast.LENGTH_LONG).show()
            }
            return
        }
        startActivity(android.content.Intent(this, PlaybackActivity::class.java)
            .putExtra(EXTRA_VIDEO_ID, next.id))
        finish()
    }

    private fun pipBuilder(autoEnter: Boolean): PictureInPictureParams.Builder {
        val builder = PictureInPictureParams.Builder().setAspectRatio(videoAspectRatio)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) builder.setAutoEnterEnabled(autoEnter)
        return builder
    }

    private fun updatePictureInPictureSettings() {
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            setPictureInPictureParams(pipBuilder(player?.isPlaying == true).build())
        }
    }

    private fun enterPip() {
        if (isFinishing || isDestroyed) return
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) {
            Toast.makeText(this, "Picture-in-Picture is not supported on this device", Toast.LENGTH_SHORT).show()
            return
        }
        runCatching { enterPictureInPictureMode(pipBuilder(false).build()) }
            .onFailure { Toast.makeText(this, "Picture-in-Picture unavailable", Toast.LENGTH_SHORT).show() }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // Android 12+ handles the smooth transition with setAutoEnterEnabled.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && player?.isPlaying == true) enterPip()
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        actions.visibility = if (isInPictureInPictureMode) View.GONE else View.VISIBLE
        playerView.useController = !isInPictureInPictureMode
        // Explicit PiP entry temporarily turns auto-enter off. Restore it after returning.
        if (!isInPictureInPictureMode) updatePictureInPictureSettings()
    }

    private fun persistPosition() {
        val id = videoId ?: return
        val exo = player ?: return
        runCatching {
            store.saveProgress(id, exo.currentPosition, exo.duration.coerceAtLeast(0L))
        }
    }

    override fun onPause() {
        persistPosition()
        super.onPause()
    }

    override fun onStop() {
        if (!isInPictureInPictureMode) player?.pause()
        persistPosition()
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("manual_landscape", manualLandscape)
        outState.putLong(STATE_SLEEP_END, sleepEndTimeMs)
        player?.let { outState.putLong(STATE_POSITION_MS, it.currentPosition.coerceAtLeast(0L)) }
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        checkpointHandler.removeCallbacks(checkpoint)
        sleepHandler.removeCallbacks(sleepTimer)
        persistPosition()
        if (::playerView.isInitialized) playerView.player = null
        session?.release()
        player?.release()
        player = null
        super.onDestroy()
    }
}

