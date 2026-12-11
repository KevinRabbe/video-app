package dev.kevinrabbe.videoapp

/** Selects the next fully downloaded episode in the same series by numeric season/episode order. */
object NextEpisodePolicy {
    fun nextAfter(current: StoredVideo?, videos: List<StoredVideo>): StoredVideo? {
        current ?: return null
        val seriesId = current.seriesId ?: return null
        val season = current.seasonNumber ?: return null
        val episode = current.episodeNumber ?: return null
        return videos.asSequence()
            .filter { it.id != current.id && it.seriesId == seriesId }
            .filter { it.seasonNumber != null && it.episodeNumber != null }
            .filter {
                val candidateSeason = it.seasonNumber!!
                val candidateEpisode = it.episodeNumber!!
                candidateSeason > season || candidateSeason == season && candidateEpisode > episode
            }
            .minWithOrNull(compareBy<StoredVideo>({ it.seasonNumber }, { it.episodeNumber }))
    }
}
