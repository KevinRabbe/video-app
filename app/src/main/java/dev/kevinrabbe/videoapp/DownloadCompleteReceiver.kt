package dev.kevinrabbe.videoapp

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Publish finished system downloads into persistent app-owned video storage without
 * requiring the user to reopen the app. No network activity occurs here.
 *
 * The UI also performs the same idempotent finalization on resume as a fallback if
 * a broadcast is delayed or blocked by the device.
 */
class DownloadCompleteReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != DownloadManager.ACTION_DOWNLOAD_COMPLETE) return
        val id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L)
        if (id < 0L) return
        val pending = goAsync()
        val app = context.applicationContext
        Thread({
            try {
                DownloadQueue(app, LibraryStore(app)).publishCompleted(id)
            } catch (error: Exception) {
                Log.w("OfflineVideo", "Could not finalize completed download; will retry on next open", error)
            } finally {
                pending.finish()
            }
        }, "video-download-finalizer").start()
    }
}
