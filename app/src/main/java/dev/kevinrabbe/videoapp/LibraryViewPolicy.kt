package dev.kevinrabbe.videoapp

enum class VideoWatchState { UNWATCHED, IN_PROGRESS, WATCHED }
enum class LibraryFilter { ALL, UNWATCHED, IN_PROGRESS, WATCHED }
enum class LibrarySort { NEWEST, TITLE, FILE_SIZE, EPISODE }

data class EpisodeSuggestion(val seriesName: String, val seasonNumber: Int, val episodeNumber: Int)

object EpisodeMetadataSuggester {
    private val patterns = listOf(
        Regex("(?i)(?:^|[ ._-])S(\\d{1,3})[ ._-]*E(\\d{1,4})(?=$|[ ._-])"),
        Regex("(?i)(?:^|[ ._-])(\\d{1,3})x(\\d{1,4})(?=$|[ ._-])")
    )

    fun suggest(filename: String): EpisodeSuggestion? {
        val withoutExtension = filename.substringBeforeLast('.', filename)
        val match = patterns.firstNotNullOfOrNull { it.find(withoutExtension) } ?: return null
        val season = match.groupValues[1].toIntOrNull()?.takeIf { it in 1..999 } ?: return null
        val episode = match.groupValues[2].toIntOrNull()?.takeIf { it in 1..9999 } ?: return null
        val series = withoutExtension.substring(0, match.range.first)
            .replace(Regex("[._-]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (series.isBlank()) return null
        return EpisodeSuggestion(series, season, episode)
    }
}

object LibraryViewPolicy {
    fun state(video: StoredVideo): VideoWatchState {
        return when (video.watched) {
            true -> VideoWatchState.WATCHED
            false -> VideoWatchState.UNWATCHED
            null -> if (video.positionMs > 0L) VideoWatchState.IN_PROGRESS else VideoWatchState.UNWATCHED
        }
    }

    fun filterAndSort(
        videos: List<StoredVideo>,
        groups: List<SeriesGroup>,
        query: String,
        filter: LibraryFilter,
        sort: LibrarySort
    ): List<StoredVideo> {
        val groupNames = groups.associate { it.id to it.name }
        val normalizedQuery = query.trim().lowercase()
        val visible = videos.filter { video ->
            val state = state(video)
            val matchesFilter = when (filter) {
                LibraryFilter.ALL -> true
                LibraryFilter.UNWATCHED -> state == VideoWatchState.UNWATCHED
                LibraryFilter.IN_PROGRESS -> state == VideoWatchState.IN_PROGRESS
                LibraryFilter.WATCHED -> state == VideoWatchState.WATCHED
            }
            val matchesQuery = normalizedQuery.isBlank() ||
                video.name.lowercase().contains(normalizedQuery) ||
                video.seriesId?.let(groupNames::get)?.lowercase()?.contains(normalizedQuery) == true
            matchesFilter && matchesQuery
        }
        return when (sort) {
            LibrarySort.NEWEST -> visible.sortedWith(compareByDescending<StoredVideo> { it.addedAtMs }.thenBy { it.name.lowercase() })
            LibrarySort.TITLE -> visible.sortedBy { it.name.lowercase() }
            LibrarySort.FILE_SIZE -> visible.sortedByDescending { it.sizeBytes }
            LibrarySort.EPISODE -> visible.sortedWith(
                compareBy<StoredVideo> { it.seriesId?.let(groupNames::get)?.lowercase().orEmpty() }
                    .thenBy { it.seasonNumber ?: Int.MAX_VALUE }
                    .thenBy { it.episodeNumber ?: Int.MAX_VALUE }
                    .thenBy { it.name.lowercase() }
            )
        }
    }
}
