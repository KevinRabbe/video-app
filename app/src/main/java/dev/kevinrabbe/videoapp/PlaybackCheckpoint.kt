package dev.kevinrabbe.videoapp

/** Resume unfinished videos; replay completed videos from the beginning. */
object PlaybackCheckpoint {
    fun resumeAt(positionMs: Long, durationMs: Long): Long {
        if (positionMs <= 0L) return 0L
        if (durationMs > 0L && positionMs >= (durationMs - 5_000L).coerceAtLeast(0L)) return 0L
        return positionMs
    }
}

