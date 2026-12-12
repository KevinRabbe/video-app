package dev.kevinrabbe.videoapp

import java.io.File

/**
 * Minimal file-header check, intentionally independent of Android to allow JVM unit tests.
 * This prevents HTML/error responses masquerading as MP4/WebM from entering the library.
 * It does not replace Media3 playback validation.
 */
object MediaFileSniffer {
    fun detect(file: File): String? {
        if (!file.isFile || file.length() < 8L) return null
        val header = ByteArray(4096)
        val count = file.inputStream().use { it.read(header) }
        if (count >= 8 && header[4] == 'f'.code.toByte() &&
            header[5] == 't'.code.toByte() &&
            header[6] == 'y'.code.toByte() &&
            header[7] == 'p'.code.toByte()
        ) return "mp4"

        // EBML is also used by Matroska; only accept the WebM document type.
        if (count >= 8 && header[0] == 0x1A.toByte() &&
            header[1] == 0x45.toByte() &&
            header[2] == 0xDF.toByte() &&
            header[3] == 0xA3.toByte() &&
            String(header, 0, count, Charsets.ISO_8859_1).contains("webm")
        ) return "webm"
        return null
    }
}
