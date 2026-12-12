package dev.kevinrabbe.videoapp

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.AtomicFile
import android.webkit.MimeTypeMap
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID

data class StoredVideo(
    val id: String,
    val name: String,
    val fileName: String,
    val sizeBytes: Long,
    val positionMs: Long,
    val durationMs: Long,
    val sourceUrlHash: String? = null,
    val seriesId: String? = null,
    val seasonNumber: Int? = null,
    val episodeNumber: Int? = null,
    val watched: Boolean? = null,
    val addedAtMs: Long = System.currentTimeMillis(),
    val watchedAtMs: Long = 0L,
    val protectedFromCleanup: Boolean = false
)

data class SeriesGroup(val id: String, val name: String)

/** Display labels are metadata only; never use them as paths. */
object VideoTitlePolicy {
    fun normalize(input: String): String {
        val name = input.filterNot { it.isISOControl() }.trim().take(200).trim()
        require(name.isNotEmpty()) { "Enter a video name." }
        return name
    }
}

/** The app owns the imported bytes. Files remain playable even after the original URI is gone. */
class LibraryStore(private val context: Context) {
    private val videoDir = File(context.filesDir, "videos").apply { mkdirs() }
    private val index = AtomicFile(File(context.filesDir, "library.json"))
    private val seriesIndex = AtomicFile(File(context.filesDir, "series.json"))

    companion object {
        // PlaybackActivity and MainActivity have different LibraryStore instances.
        // Lock the complete read-modify-write transaction, not just individual writes.
        private val indexLock = Any()
    }

    fun all(): List<StoredVideo> = synchronized(indexLock) { readIndex() }

    fun allSeries(): List<SeriesGroup> = synchronized(indexLock) { readSeries() }

    fun createSeries(proposedName: String): SeriesGroup {
        val name = VideoTitlePolicy.normalize(proposedName)
        return synchronized(indexLock) {
            val groups = readSeries()
            if (groups.any { it.name.equals(name, ignoreCase = true) }) {
                throw IOException("A series with that name already exists.")
            }
            val group = SeriesGroup(UUID.randomUUID().toString(), name)
            writeSeries(groups + group)
            group
        }
    }

    fun renameSeries(id: String, proposedName: String): Boolean {
        val name = VideoTitlePolicy.normalize(proposedName)
        return synchronized(indexLock) {
            val groups = readSeries()
            if (groups.none { it.id == id }) return@synchronized false
            if (groups.any { it.id != id && it.name.equals(name, ignoreCase = true) }) {
                throw IOException("A series with that name already exists.")
            }
            writeSeries(groups.map { if (it.id == id) it.copy(name = name) else it })
            true
        }
    }

    /** Removing a group only unassigns its videos; it never deletes their media files. */
    fun removeSeries(id: String): Boolean = synchronized(indexLock) {
        val groups = readSeries()
        if (groups.none { it.id == id }) return@synchronized false
        writeSeries(groups.filterNot { it.id == id })
        val videos = readIndex()
        if (videos.any { it.seriesId == id }) {
            writeIndex(videos.map { if (it.seriesId == id) it.copy(seriesId = null) else it })
        }
        true
    }

    fun assignSeries(videoId: String, seriesId: String?): Boolean = synchronized(indexLock) {
        if (seriesId != null && readSeries().none { it.id == seriesId }) {
            throw IOException("That series no longer exists.")
        }
        val videos = readIndex()
        if (videos.none { it.id == videoId }) return@synchronized false
        writeIndex(videos.map { if (it.id == videoId) it.copy(seriesId = seriesId) else it })
        true
    }

    fun saveEpisodeMetadata(videoId: String, season: Int?, episode: Int?): Boolean {
        require(season == null || season in 1..999) { "Season number must be between 1 and 999." }
        require(episode == null || episode in 1..9999) { "Episode number must be between 1 and 9999." }
        return synchronized(indexLock) {
            val videos = readIndex()
            if (videos.none { it.id == videoId }) return@synchronized false
            writeIndex(videos.map {
                if (it.id == videoId) it.copy(seasonNumber = season, episodeNumber = episode) else it
            })
            true
        }
    }

    fun setWatched(
        videoId: String,
        watched: Boolean?,
        completedAtMs: Long = System.currentTimeMillis()
    ): Boolean = synchronized(indexLock) {
        val videos = readIndex()
        if (videos.none { it.id == videoId }) return@synchronized false
        writeIndex(videos.map {
            if (it.id == videoId) it.copy(
                watched = watched,
                watchedAtMs = if (watched == true) completedAtMs.coerceAtLeast(1L) else 0L
            ) else it
        })
        true
    }

    fun setCleanupProtection(videoId: String, protected: Boolean): Boolean = synchronized(indexLock) {
        val videos = readIndex()
        if (videos.none { it.id == videoId }) return@synchronized false
        writeIndex(videos.map { if (it.id == videoId) it.copy(protectedFromCleanup = protected) else it })
        true
    }

    /** Removes only watched, unprotected videos whose watched timestamp exceeds the selected retention. */
    fun removeWatchedOlderThan(days: Int, nowMs: Long = System.currentTimeMillis()): Int {
        require(days in 1..365)
        return synchronized(indexLock) {
            val cutoff = nowMs - days.toLong() * 24L * 60L * 60L * 1000L
            val records = readIndex()
            val expired = records.filter {
                it.watched == true && !it.protectedFromCleanup && it.watchedAtMs in 1 until cutoff
            }
            val removed = expired.filter { item ->
                val file = fileFor(item)
                !file.exists() || file.delete()
            }.map { it.id }.toSet()
            if (removed.isNotEmpty()) writeIndex(records.filterNot { it.id in removed })
            removed.size
        }
    }

    fun externalSubtitleFile(videoId: String): File? {
        require(videoId.matches(Regex("[A-Za-z0-9-]+")))
        val directory = File(context.filesDir, "subtitles")
        return listOf("vtt", "srt").map { File(directory, "$videoId.$it") }.firstOrNull { it.isFile }
    }

    /** Copies a user-selected SRT/VTT into app-private storage so playback survives URI revocation. */
    fun importExternalSubtitle(videoId: String, uri: Uri): File {
        require(videoId.matches(Regex("[A-Za-z0-9-]+")))
        val display = displayName(uri).lowercase()
        val extension = display.substringAfterLast('.', "")
        if (extension != "srt" && extension != "vtt") {
            throw IOException("Choose a SubRip (.srt) or WebVTT (.vtt) subtitle.")
        }
        val directory = File(context.filesDir, "subtitles")
        if (!directory.exists() && !directory.mkdirs()) throw IOException("Could not save subtitles.")
        val destination = File(directory, "$videoId.$extension")
        val pending = File(directory, "$videoId.$extension.part")
        try {
            val input = context.contentResolver.openInputStream(uri)
                ?: throw IOException("The selected subtitle cannot be opened.")
            input.use { source -> pending.outputStream().use { target -> source.copyTo(target) } }
            if (pending.length() == 0L) throw IOException("The selected subtitle is empty.")
            if (destination.exists() && !destination.delete()) throw IOException("Could not replace the previous subtitle.")
            if (!pending.renameTo(destination)) throw IOException("Could not save the selected subtitle.")
            listOf("vtt", "srt").filter { it != extension }.forEach { File(directory, "$videoId.$it").delete() }
            return destination
        } finally {
            pending.delete()
        }
    }

    fun removeExternalSubtitle(videoId: String) {
        require(videoId.matches(Regex("[A-Za-z0-9-]+")))
        val directory = File(context.filesDir, "subtitles")
        listOf("vtt", "srt").forEach { File(directory, "$videoId.$it").delete() }
    }

    fun find(id: String): StoredVideo? = synchronized(indexLock) {
        readIndex().firstOrNull { it.id == id }
    }

    /** Rename only the library label, leaving the persistent video bytes untouched. */
    fun rename(id: String, proposedName: String): Boolean {
        val name = VideoTitlePolicy.normalize(proposedName)
        return synchronized(indexLock) {
            val records = readIndex()
            if (records.none { it.id == id }) return@synchronized false
            writeIndex(records.map { if (it.id == id) it.copy(name = name) else it })
            true
        }
    }

    fun fileFor(item: StoredVideo): File {
        // Preserve access to older downloads previously copied into internal storage.
        val internal = File(videoDir, item.fileName)
        if (internal.isFile || !item.id.startsWith("download-")) return internal
        return downloadFileFor(item.id, item.fileName.substringAfterLast('.', ""))
            ?: internal
    }

    /** App-specific external files persist until explicitly deleted or app data is cleared. */
    fun downloadFileFor(id: String, extension: String): File? {
        require(id.matches(Regex("download-[0-9]+")))
        require(extension == "mp4" || extension == "webm")
        return context.getExternalFilesDir("videos")?.let { File(it, "$id.$extension") }
    }

    @Synchronized
    fun importFile(uri: Uri): StoredVideo {
        val name = displayName(uri).take(200).ifBlank { "Imported video" }
        val extension = name.substringAfterLast('.', "")
            .lowercase().takeIf { it.matches(Regex("[a-z0-9]{2,5}")) }
            ?: MimeTypeMap.getSingleton().getExtensionFromMimeType(context.contentResolver.getType(uri))
            ?: "mp4"
        val id = UUID.randomUUID().toString()
        val destination = File(videoDir, id + "." + extension)
        val pending = File(videoDir, id + ".part")
        try {
            val stream = context.contentResolver.openInputStream(uri)
                ?: throw IOException("The selected video cannot be opened")
            stream.use { input -> pending.outputStream().use { output -> input.copyTo(output) } }
            if (pending.length() == 0L) throw IOException("The selected video is empty")
            if (!pending.renameTo(destination)) throw IOException("Could not save the selected video")
            val result = StoredVideo(id, name, destination.name, destination.length(), 0L, 0L)
            try {
                synchronized(indexLock) { writeIndex(readIndex() + result) }
            } catch (error: Exception) {
                destination.delete()
                throw error
            }
            return result
        } finally {
            pending.delete()
        }
    }

    @Synchronized
    fun importDownloadedFile(
        id: String,
        source: File,
        displayName: String,
        extension: String,
        sourceUrl: String? = null,
        seriesId: String? = null,
        seasonNumber: Int? = null,
        episodeNumber: Int? = null
    ): Boolean {
        synchronized(indexLock) {
        require(id.matches(Regex("download-[0-9]+")))
        val existing = readIndex().firstOrNull { it.id == id }
        if (existing != null && fileFor(existing).isFile) return true

        val destination = downloadFileFor(id, extension)
            ?: throw IOException("Persistent download storage is unavailable")
        val candidate = if (destination.isFile) destination else source
        if (!LibraryPublicationPolicy.canIndex(candidate.isFile, candidate.length(), extension)) {
            throw IOException("Only complete, non-empty MP4 or WebM files can enter the library")
        }

        // Staging and finished files use the same app-specific external volume.
        // On normal devices this is a fast rename rather than a second full download-size copy.
        PersistedFileMove.finish(source, destination)

        val safeName = displayName.filterNot { it.isISOControl() || it == '/' || it == '\\' }
            .trim().take(200).ifBlank { "Downloaded video" }
        val record = StoredVideo(
            id, safeName, destination.name, destination.length(), 0L, 0L,
            sourceUrl?.let(DownloadUrlIdentity::key),
            seriesId = seriesId,
            seasonNumber = seasonNumber,
            episodeNumber = episodeNumber
        )
        // If a process dies after rename but before indexing, the finished file remains
        // available for re-indexing when the DownloadManager completion is rediscovered.
        writeIndex(readIndex().filterNot { it.id == id } + record)
        return true
        }
    }

    @Synchronized
    fun saveProgress(id: String, positionMs: Long, durationMs: Long) {
        synchronized(indexLock) {
        val records = readIndex()
        if (records.none { it.id == id }) return
        writeIndex(records.map {
            if (it.id == id) it.copy(
                positionMs = positionMs.coerceAtLeast(0L),
                durationMs = durationMs.coerceAtLeast(0L)
            ) else it
        })
        }
    }

    @Synchronized
    fun remove(id: String) {
        synchronized(indexLock) {
        val records = readIndex()
        val record = records.firstOrNull { it.id == id } ?: return
        val file = fileFor(record)
        if (file.exists() && !file.delete()) throw IOException("Unable to delete video")
        writeIndex(records.filterNot { it.id == id })
        }
    }

    private fun displayName(uri: Uri): String {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (column >= 0) return cursor.getString(column) ?: "Imported video"
                }
            }
        return uri.lastPathSegment ?: "Imported video"
    }

    private fun readIndex(): List<StoredVideo> {
        val json = try {
            index.openRead().use { input -> JSONObject(input.reader(Charsets.UTF_8).readText()) }
        } catch (_: java.io.FileNotFoundException) {
            return emptyList()
        }
        val videos = json.getJSONArray("videos")
        return (0 until videos.length()).map { position ->
            val item = videos.getJSONObject(position)
            StoredVideo(
                id = item.getString("id"),
                name = item.getString("name"),
                fileName = item.getString("fileName"),
                sizeBytes = item.getLong("sizeBytes"),
                positionMs = item.optLong("positionMs", 0L),
                durationMs = item.optLong("durationMs", 0L),
                sourceUrlHash = item.opt("sourceUrlHash") as? String,
                seriesId = item.opt("seriesId") as? String,
                seasonNumber = item.optInt("seasonNumber").takeIf { item.has("seasonNumber") && !item.isNull("seasonNumber") },
                episodeNumber = item.optInt("episodeNumber").takeIf { item.has("episodeNumber") && !item.isNull("episodeNumber") },
                watched = item.opt("watched") as? Boolean,
                addedAtMs = item.optLong("addedAtMs", 0L),
                watchedAtMs = item.optLong("watchedAtMs", 0L),
                protectedFromCleanup = item.optBoolean("protectedFromCleanup", false)
            )
        }
    }

    private fun writeIndex(records: List<StoredVideo>) {
        val videos = JSONArray()
        records.forEach { item ->
            videos.put(JSONObject().apply {
                put("id", item.id)
                put("name", item.name)
                put("fileName", item.fileName)
                put("sizeBytes", item.sizeBytes)
                put("positionMs", item.positionMs)
                put("durationMs", item.durationMs)
                put("sourceUrlHash", item.sourceUrlHash)
                put("seriesId", item.seriesId)
                put("seasonNumber", item.seasonNumber)
                put("episodeNumber", item.episodeNumber)
                put("watched", item.watched)
                put("addedAtMs", item.addedAtMs)
                put("watchedAtMs", item.watchedAtMs)
                put("protectedFromCleanup", item.protectedFromCleanup)
            })
        }
        val contents = JSONObject().put("videos", videos).toString().toByteArray(Charsets.UTF_8)
        val stream = index.startWrite()
        try {
            stream.write(contents)
            index.finishWrite(stream)
        } catch (error: Exception) {
            index.failWrite(stream)
            throw error
        }
    }

    private fun readSeries(): List<SeriesGroup> {
        val json = try {
            seriesIndex.openRead().use { input -> JSONObject(input.reader(Charsets.UTF_8).readText()) }
        } catch (_: java.io.FileNotFoundException) {
            return emptyList()
        }
        val groups = json.getJSONArray("series")
        return (0 until groups.length()).map { position ->
            val item = groups.getJSONObject(position)
            SeriesGroup(item.getString("id"), item.getString("name"))
        }
    }

    private fun writeSeries(groups: List<SeriesGroup>) {
        val rows = JSONArray()
        groups.forEach { group -> rows.put(JSONObject().put("id", group.id).put("name", group.name)) }
        val bytes = JSONObject().put("series", rows).toString().toByteArray(Charsets.UTF_8)
        val stream = seriesIndex.startWrite()
        try {
            stream.write(bytes)
            seriesIndex.finishWrite(stream)
        } catch (error: Exception) {
            seriesIndex.failWrite(stream)
            throw error
        }
    }
}

