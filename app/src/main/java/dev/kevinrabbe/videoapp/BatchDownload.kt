package dev.kevinrabbe.videoapp

data class BatchInputLine(
    val lineNumber: Int,
    val url: String,
    val titleOverride: String?
)

data class BatchDownloadItem(
    val lineNumber: Int,
    val sourceUrl: String,
    val title: String,
    val source: String,
    val rightsNote: String,
    val variants: List<MediaVariant>
)

sealed interface BatchInputResult {
    data class Valid(val lines: List<BatchInputLine>) : BatchInputResult
    data class Invalid(val message: String) : BatchInputResult
}

object BatchInputParser {
    fun parse(text: String, maximum: Int = 50): BatchInputResult {
        require(maximum > 0)
        val lines = text.lineSequence().withIndex()
            .map { (index, value) -> index + 1 to value.trim() }
            .filter { it.second.isNotEmpty() }
            .toList()
        if (lines.size > maximum) return BatchInputResult.Invalid("Please add no more than $maximum links at once.")
        return BatchInputResult.Valid(lines.map { (lineNumber, value) ->
            val parts = value.split('|', limit = 2)
            val url = (DownloadUrlValidator.validate(parts[0].trim()) as? UrlValidation.Valid)?.url
            BatchInputLine(lineNumber, url.orEmpty(), parts.getOrNull(1)?.trim()?.takeIf(String::isNotEmpty))
        })
    }
}

data class QueueProgress(
    val videoCount: Int,
    val queuedCount: Int,
    val runningCount: Int,
    val pausedCount: Int,
    val failedCount: Int,
    val bytesDownloaded: Long,
    val bytesTotal: Long
)

object QueueProgressPolicy {
    fun summarize(snapshots: List<DownloadSnapshot>): QueueProgress? {
        if (snapshots.isEmpty()) return null
        return QueueProgress(
            videoCount = snapshots.size,
            queuedCount = snapshots.count { it.state == DownloadState.QUEUED },
            runningCount = snapshots.count { it.state == DownloadState.RUNNING },
            pausedCount = snapshots.count { it.state == DownloadState.PAUSED },
            failedCount = snapshots.count { it.state == DownloadState.FAILED },
            bytesDownloaded = snapshots.sumOf { it.bytesDownloaded.coerceAtLeast(0L) },
            bytesTotal = snapshots.sumOf { it.bytesTotal.coerceAtLeast(0L) }
        )
    }
}
