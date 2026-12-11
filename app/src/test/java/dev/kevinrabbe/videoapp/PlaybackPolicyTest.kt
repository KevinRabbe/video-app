package dev.kevinrabbe.videoapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaybackPolicyTest {
    private fun video(id: String, series: String?, season: Int?, episode: Int?) = StoredVideo(
        id = id,
        name = id,
        fileName = "$id.mp4",
        sizeBytes = 10,
        positionMs = 0,
        durationMs = 100,
        seriesId = series,
        seasonNumber = season,
        episodeNumber = episode
    )

    @Test
    fun selectsTheClosestNumericallyLaterEpisodeInTheSameSeries() {
        val current = video("current", "show", 1, 2)
        val later = video("later", "show", 1, 3)
        val nextSeason = video("season-two", "show", 2, 1)
        val wrongSeries = video("other", "other-show", 1, 3)
        val previous = video("previous", "show", 1, 1)

        assertEquals(later, NextEpisodePolicy.nextAfter(current, listOf(
            nextSeason, wrongSeries, previous, later, current
        )))
    }

    @Test
    fun returnsNullWithoutSeriesOrEpisodeNumbering() {
        assertNull(NextEpisodePolicy.nextAfter(video("one", null, 1, 1), emptyList()))
        assertNull(NextEpisodePolicy.nextAfter(video("one", "show", null, 1), emptyList()))
        assertNull(NextEpisodePolicy.nextAfter(video("one", "show", 1, 1), emptyList()))
    }
}
