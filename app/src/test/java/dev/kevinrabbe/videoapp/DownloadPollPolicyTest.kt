package dev.kevinrabbe.videoapp

import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadPollPolicyTest {
    @Test fun slowsDownWhileLibraryIsIdle() {
        assertEquals(15_000L, DownloadPollPolicy.interval(emptyList()))
        assertEquals(15_000L, DownloadPollPolicy.interval(listOf(DownloadState.FAILED)))
    }

    @Test fun keepsProgressResponsiveDuringTransfers() {
        listOf(DownloadState.QUEUED, DownloadState.RUNNING, DownloadState.PAUSED, DownloadState.COMPLETE)
            .forEach { state ->
                assertEquals(1_500L, DownloadPollPolicy.interval(listOf(state)))
            }
    }
}
