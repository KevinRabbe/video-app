package dev.kevinrabbe.videoapp

import android.app.PictureInPictureParams
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.util.Rational
import android.view.View
import android.widget.Button
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.ui.PlayerView

class PlaybackActivity : ComponentActivity() {
    companion object { const val EXTRA_VIDEO_ID = "video_id" }

    private val store by lazy { LibraryStore(applicationContext) }
    private lateinit var playerView: PlayerView
    private lateinit var actions: View
    private var videoId: String? = null
    private var player: ExoPlayer? = null
    private var session: MediaSession? = null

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

        val exo = ExoPlayer.Builder(this).build()
        player = exo
        session = MediaSession.Builder(this, exo).build()
        playerView.player = exo
        exo.setMediaItem(MediaItem.fromUri(Uri.fromFile(store.fileFor(item))))
        exo.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) persistPosition()
            }
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                Toast.makeText(this@PlaybackActivity, "Unable to play this file", Toast.LENGTH_LONG).show()
            }
        })
        exo.prepare()
        exo.seekTo(PlaybackCheckpoint.resumeAt(item.positionMs, item.durationMs))
        exo.playWhenReady = true
    }

    private fun enterPip() {
        if (isFinishing || isDestroyed) return
        val params = PictureInPictureParams.Builder()
            .setAspectRatio(Rational(16, 9))
            .build()
        runCatching { enterPictureInPictureMode(params) }
            .onFailure { Toast.makeText(this, "Picture-in-Picture unavailable", Toast.LENGTH_SHORT).show() }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (player?.isPlaying == true) enterPip()
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        actions.visibility = if (isInPictureInPictureMode) View.GONE else View.VISIBLE
        playerView.useController = !isInPictureInPictureMode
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

    override fun onDestroy() {
        persistPosition()
        if (::playerView.isInitialized) playerView.player = null
        session?.release()
        player?.release()
        player = null
        super.onDestroy()
    }
}

