package dev.kevinrabbe.videoapp

import android.app.DownloadManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BatchDownloadPolicyTest {
    @Test
    fun parserKeepsSourceLineNumbersAndOptionalTitles() {
        val result = BatchInputParser.parse("\n https://cdn.example/one.mp4 | First \nhttps://archive.org/details/item\n")
            as BatchInputResult.Valid

        assertEquals(2, result.lines.size)
        assertEquals(2, result.lines[0].lineNumber)
        assertEquals("https://cdn.example/one.mp4", result.lines[0].url)
        assertEquals("First", result.lines[0].titleOverride)
        assertEquals(3, result.lines[1].lineNumber)
        assertNull(result.lines[1].titleOverride)
    }

    @Test
    fun parserRejectsOverLimitBeforeAnyItemCanBeQueued() {
        val input = (1..3).joinToString("\n") { "https://cdn.example/$it.mp4" }
        val result = BatchInputParser.parse(input, maximum = 2)

        assertTrue(result is BatchInputResult.Invalid)
        assertEquals("Please add no more than 2 links at once.", (result as BatchInputResult.Invalid).message)
    }

    @Test
    fun queueProgressAggregatesPersistedItemStatesAndKnownBytes() {
        val queueId = -1L
        val snapshots = listOf(
            DownloadSnapshot(
                DownloadRecord(queueId, "https://cdn.example/a.mp4", "A", "a.part"),
                DownloadManager.STATUS_RUNNING, DownloadState.RUNNING, 40, 100, "Downloading"
            ),
            DownloadSnapshot(
                DownloadRecord(queueId - 1, "https://cdn.example/b.mp4", "B", "b.part", systemDownloadId = null),
                DownloadManager.STATUS_PENDING, DownloadState.QUEUED, 0, 0, "Waiting"
            ),
            DownloadSnapshot(
                DownloadRecord(queueId - 2, "https://cdn.example/c.mp4", "C", "c.part", failure = "failed"),
                DownloadManager.STATUS_FAILED, DownloadState.FAILED, 0, 0, "Failed"
            )
        )

        assertEquals(
            QueueProgress(3, queuedCount = 1, runningCount = 1, pausedCount = 0, failedCount = 1,
                bytesDownloaded = 40, bytesTotal = 100),
            QueueProgressPolicy.summarize(snapshots)
        )
        assertNull(QueueProgressPolicy.summarize(emptyList()))
    }
}
