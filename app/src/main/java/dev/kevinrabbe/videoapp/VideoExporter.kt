package dev.kevinrabbe.videoapp

import java.io.File
import java.io.OutputStream

/** Copies a saved video to a user-picked document while leaving the app's offline source untouched. */
object VideoExporter {
    fun copy(source: File, destination: OutputStream): Long {
        require(source.isFile && source.length() > 0L) { "The saved video is no longer available." }
        source.inputStream().use { input -> input.copyTo(destination) }
        return source.length()
    }
}
