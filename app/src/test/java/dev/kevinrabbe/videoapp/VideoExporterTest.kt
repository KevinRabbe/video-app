package dev.kevinrabbe.videoapp

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.fail
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream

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
    @Test fun cancellingBeforeChoosingADocumentDoesNotTouchTheOfflineVideo() {
        val source = File.createTempFile("offline-video", ".mp4")
        try {
            val bytes = ByteArray(128) { it.toByte() }
            source.writeBytes(bytes)
            var cleanupCalled = false

            assertEquals(null, VideoExporter.export(source, null) { cleanupCalled = true })

            assertFalse(cleanupCalled)
            assertTrue(source.isFile)
            assertArrayEquals(bytes, source.readBytes())
        } finally {
            source.delete()
        }
    }

    @Test fun failedDocumentWriteDeletesPartialExportAndPreservesOfflineVideo() {
        val source = File.createTempFile("offline-video", ".mp4")
        try {
            val bytes = ByteArray(4096) { (it % 251).toByte() }
            source.writeBytes(bytes)
            val partial = ByteArrayOutputStream()
            var cleanupCalled = false
            val destination = object : OutputStream() {
                override fun write(value: Int) {
                    partial.write(value)
                    throw IOException("simulated storage full")
                }

                override fun write(buffer: ByteArray, offset: Int, length: Int) {
                    partial.write(buffer, offset, minOf(length, 16))
                    throw IOException("simulated storage full")
                }
            }

            try {
                VideoExporter.export(source, { destination }) { cleanupCalled = true }
                fail("An output failure must be reported")
            } catch (expected: IOException) {
                assertEquals("simulated storage full", expected.message)
            }

            assertTrue("A partially written destination should be discarded", cleanupCalled)
            assertTrue("The partial output fixture must fail after writing some bytes", partial.size() > 0)
            assertTrue(source.isFile)
            assertArrayEquals(bytes, source.readBytes())
        } finally {
            source.delete()
        }
    }

    @Test fun destinationOpenFailureAlsoAttemptsPartialCleanup() {
        val source = File.createTempFile("offline-video", ".mp4")
        try {
            source.writeBytes(byteArrayOf(1, 2, 3))
            var cleanupCalled = false
            try {
                VideoExporter.export(source, { throw IOException("provider unavailable") }) {
                    cleanupCalled = true
                }
                fail("A document provider failure must be reported")
            } catch (expected: IOException) {
                assertEquals("provider unavailable", expected.message)
            }
            assertTrue(cleanupCalled)
            assertTrue(source.isFile)
            assertArrayEquals(byteArrayOf(1, 2, 3), source.readBytes())
        } finally {
            source.delete()
        }
    }

}
