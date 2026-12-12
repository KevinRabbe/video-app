package dev.kevinrabbe.videoapp

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import java.io.File
import java.security.MessageDigest

/** Local, best-effort thumbnails. Playback and the saved video never depend on this cache. */
class VideoThumbnailCache(context: Context) {
    private val directory = File(context.filesDir, "thumbnails").apply { mkdirs() }

    fun thumbnailFor(video: StoredVideo, store: LibraryStore): Bitmap? {
        val name = MessageDigest.getInstance("SHA-256")
            .digest(video.id.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) } + ".jpg"
        val cached = File(directory, name)
        if (!cached.isFile) generate(store.fileFor(video), cached)
        return BitmapFactory.decodeFile(cached.absolutePath)
    }

    private fun generate(source: File, destination: File) {
        if (!source.isFile) return
        val retriever = MediaMetadataRetriever()
        val frame = runCatching {
            retriever.setDataSource(source.absolutePath)
            retriever.getFrameAtTime(2_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        }.getOrNull()
        retriever.release()
        if (frame == null) return
        try {
            val scale = minOf(240f / frame.width, 135f / frame.height, 1f)
            val width = (frame.width * scale).toInt().coerceAtLeast(1)
            val height = (frame.height * scale).toInt().coerceAtLeast(1)
            val thumbnail = if (width == frame.width && height == frame.height) frame
                else Bitmap.createScaledBitmap(frame, width, height, true)
            val pending = File(destination.parentFile, destination.name + ".part")
            try {
                pending.outputStream().use { thumbnail.compress(Bitmap.CompressFormat.JPEG, 78, it) }
                if (!pending.renameTo(destination)) pending.delete()
            } finally {
                pending.delete()
                if (thumbnail !== frame) thumbnail.recycle()
            }
        } finally {
            frame.recycle()
        }
    }
}
