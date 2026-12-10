package dev.kevinrabbe.videoapp

import org.junit.Assert.assertEquals
import org.junit.Test

class VideoTitlePolicyTest {
    @Test fun trimsAndPreservesEpisodePunctuation() {
        assertEquals("S01 / E02", VideoTitlePolicy.normalize("  S01 / E02  "))
    }

    @Test fun removesControlCharacters() {
        assertEquals("Episode 12", VideoTitlePolicy.normalize("Episode\n 12"))
    }

    @Test fun limitsLength() {
        assertEquals(200, VideoTitlePolicy.normalize("X".repeat(250)).length)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsEmptyTitle() {
        VideoTitlePolicy.normalize("  \t\n ")
    }
}
