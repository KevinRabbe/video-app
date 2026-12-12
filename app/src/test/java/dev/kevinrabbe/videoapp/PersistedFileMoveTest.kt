package dev.kevinrabbe.videoapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

class PersistedFileMoveTest {
    @Test fun movesCompletedFileWithoutChangingBytes() {
        val root = Files.createTempDirectory("download-move").toFile()
        try {
            val stage = File(root, "staging/video.part").apply {
                parentFile!!.mkdirs()
                writeBytes(ByteArray(4096) { it.toByte() })
            }
            val finished = File(root, "videos/video.mp4")
            PersistedFileMove.finish(stage, finished)
            assertFalse(stage.exists())
            assertTrue(finished.isFile)
            assertEquals(4096L, finished.length())
            PersistedFileMove.finish(stage, finished) // crash/restart replay
            assertEquals(4096L, finished.length())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun replacesStaleDestinationWhenNewStagingExists() {
        val root = Files.createTempDirectory("stale-video").toFile()
        try {
            val stage = File(root, "staging/video.part").apply {
                parentFile!!.mkdirs()
                writeText("valid new bytes")
            }
            val finished = File(root, "videos/video.mp4").apply {
                parentFile!!.mkdirs()
                writeText("stale")
            }
            PersistedFileMove.finish(stage, finished)
            assertEquals("valid new bytes", finished.readText())
            PersistedFileMove.finish(finished, finished) // retry when staged name is gone
            assertEquals("valid new bytes", finished.readText())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test(expected = IOException::class)
    fun missingDownloadCannotBeIndexed() {
        val root = Files.createTempDirectory("missing-video").toFile()
        try {
            PersistedFileMove.finish(File(root, "missing.part"), File(root, "video.mp4"))
        } finally {
            root.deleteRecursively()
        }
    }
}
