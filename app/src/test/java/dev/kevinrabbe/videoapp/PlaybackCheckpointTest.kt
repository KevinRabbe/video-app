package dev.kevinrabbe.videoapp

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackCheckpointTest {
    @Test fun startsFresh() {
        assertEquals(0L, PlaybackCheckpoint.resumeAt(0L, 100_000L))
        assertEquals(0L, PlaybackCheckpoint.resumeAt(-30L, 100_000L))
    }
    @Test fun resumesUnfinishedVideo() {
        assertEquals(30_000L, PlaybackCheckpoint.resumeAt(30_000L, 100_000L))
    }
    @Test fun restartsFinishedVideo() {
        assertEquals(0L, PlaybackCheckpoint.resumeAt(98_000L, 100_000L))
        assertEquals(0L, PlaybackCheckpoint.resumeAt(100_000L, 100_000L))
    }
    @Test fun handlesUnknownDuration() {
        assertEquals(32_000L, PlaybackCheckpoint.resumeAt(32_000L, 0L))
    }
}

