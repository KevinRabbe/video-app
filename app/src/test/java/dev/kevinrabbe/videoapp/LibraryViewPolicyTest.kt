package dev.kevinrabbe.videoapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryViewPolicyTest {
    @Test fun suggestsSeriesAndEpisodeNumbersFromCommonFilenames() {
        assertEquals(EpisodeSuggestion("The Office", 2, 4), EpisodeMetadataSuggester.suggest("The.Office.S02E04.1080p.mkv"))
        assertEquals(EpisodeSuggestion("My Show", 1, 12), EpisodeMetadataSuggester.suggest("My-Show-1x12.mp4"))
        assertNull(EpisodeMetadataSuggester.suggest("Holiday video.mp4"))
    }

    @Test fun progressFiltersAndSeriesSearchUsePersistedMetadata() {
        val group = SeriesGroup("g", "Example Show")
        val unwatched = StoredVideo("1", "S01E01", "1.mp4", 100, 0, 1000, seriesId = group.id, seasonNumber = 1, episodeNumber = 1)
        val progress = StoredVideo("2", "S01E02", "2.mp4", 200, 200, 1000, seriesId = group.id, seasonNumber = 1, episodeNumber = 2)
        val watched = StoredVideo("3", "S01E03", "3.mp4", 300, 900, 1000, watched = true)
        val manuallyUnwatched = progress.copy(watched = false)
        assertEquals(VideoWatchState.UNWATCHED, LibraryViewPolicy.state(unwatched))
        assertEquals(VideoWatchState.IN_PROGRESS, LibraryViewPolicy.state(progress))
        assertEquals(VideoWatchState.UNWATCHED, LibraryViewPolicy.state(manuallyUnwatched))
        assertEquals(VideoWatchState.WATCHED, LibraryViewPolicy.state(watched))
        assertEquals(listOf(progress), LibraryViewPolicy.filterAndSort(listOf(unwatched, progress, watched), listOf(group), "example", LibraryFilter.IN_PROGRESS, LibrarySort.EPISODE))
        assertTrue(LibraryViewPolicy.filterAndSort(listOf(unwatched, progress, watched), listOf(group), "s01e03", LibraryFilter.ALL, LibrarySort.TITLE).contains(watched))
    }

    @Test fun episodeSortingIsNumericRatherThanLexical() {
        val second = StoredVideo("2", "Episode 2", "2.mp4", 100, 0, 0, seriesId = "g", seasonNumber = 1, episodeNumber = 2)
        val tenth = StoredVideo("10", "Episode 10", "10.mp4", 100, 0, 0, seriesId = "g", seasonNumber = 1, episodeNumber = 10)
        assertEquals(listOf(second, tenth), LibraryViewPolicy.filterAndSort(listOf(tenth, second), listOf(SeriesGroup("g", "Show")), "", LibraryFilter.ALL, LibrarySort.EPISODE))
    }
}
