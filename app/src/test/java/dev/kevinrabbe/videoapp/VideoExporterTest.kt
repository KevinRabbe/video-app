package dev.kevinrabbe.videoapp

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File

class VideoExporterTest {
    @Test fun exportCopiesBytesAndKeepsOfflineOriginal() {
        val source = File.createTempFile("offline-video", ".mp4")
        try {
            val bytes = ByteArray(4096) { (it % 251).toByte() }
            source.writeBytes(bytes)
            val output = ByteArrayOutputStream()
            assertEquals(bytes.size.toLong(), VideoExporter.copy(source, output))
            assertArrayEquals(bytes, output.toByteArray())
            assertTrue(source.isFile)
            assertArrayEquals(bytes, source.readBytes())
        } finally {
            source.delete()
        }
    }
}
