package dev.kevinrabbe.videoapp

import java.io.File
import java.io.IOException
import java.io.OutputStream

/** Copies a saved video to a user-picked document while leaving the app's offline source untouched. */
object VideoExporter {
    fun copy(source: File, destination: OutputStream): Long {
        require(source.isFile && source.length() > 0L) { "The saved video is no longer available." }
        source.inputStream().use { input -> input.copyTo(destination) }
        return source.length()
    }

    /**
     * A null destination factory means the user cancelled before choosing a document.
     * Any failure after selection makes a best-effort attempt to remove the partial document.
     */
    fun export(
        source: File,
        createDestination: (() -> OutputStream?)?,
        discardPartial: () -> Unit
    ): Long? {
        if (createDestination == null) return null
        return try {
            val destination = createDestination()
                ?: throw IOException("The selected location could not be opened.")
            destination.use { copy(source, it) }
        } catch (error: Exception) {
            runCatching(discardPartial)
            throw error
        }
    }
}
