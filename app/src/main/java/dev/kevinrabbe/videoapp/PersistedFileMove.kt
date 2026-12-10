package dev.kevinrabbe.videoapp

import java.io.File
import java.io.IOException

/** Idempotent publication of a completed download to permanent app-specific storage. */
object PersistedFileMove {
    fun finish(staged: File, destination: File) {
        // Recovery: after an atomic rename, the staging file is gone but the finished file exists.
        if (staged.absoluteFile == destination.absoluteFile && destination.isFile && destination.length() > 0) return
        if (!staged.isFile && destination.isFile && destination.length() > 0) return
        if (!staged.isFile || staged.length() == 0L) throw IOException("Downloaded file unavailable")
        val dir = destination.parentFile ?: throw IOException("Invalid download destination")
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Cannot create video directory")
        if (destination.exists() && !destination.delete()) throw IOException("Cannot replace incomplete video")
        if (staged.renameTo(destination)) return

        // OEM fallback if a rename between app-specific directories is unsupported.
        val pending = File(dir, destination.name + ".part")
        try {
            staged.inputStream().use { input ->
                pending.outputStream().use { output -> input.copyTo(output) }
            }
            if (pending.length() != staged.length() || !pending.renameTo(destination)) {
                throw IOException("Could not finalize completed download")
            }
        } finally {
            pending.delete()
        }
        // Keep staged until indexing succeeds; DownloadQueue removes it afterward.
    }
}
