package dev.kevinrabbe.videoapp

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.StatFs
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID

data class DownloadRecord(
    val downloadId: Long,
    val url: String,
    val title: String,
    val stagingName: String,
    val failure: String? = null,
    // Existing pre-setting records migrate to false because they were originally unrestricted.
    val wifiOnly: Boolean = true,
    // Queue identity stays stable while a waiting item is promoted to Android DownloadManager.
    val systemDownloadId: Long? = downloadId,
    val order: Long = 0L,
    val missingChecks: Int = 0,
    val seriesId: String? = null,
    val seasonNumber: Int? = null,
    val episodeNumber: Int? = null
)

data class DownloadSnapshot(
    val record: DownloadRecord,
    val status: Int,
    val state: DownloadState,
    val bytesDownloaded: Long,
    val bytesTotal: Long,
    val detail: String
)

/** Small scheduling policy kept independent of Android DownloadManager for deterministic regression coverage. */
object DownloadQueuePolicy {
    fun waitingKeys(records: List<DownloadRecord>, activeCount: Int, limit: Int): List<Long> {
        require(limit in 1..3)
        val slots = (limit - activeCount.coerceAtLeast(0)).coerceAtLeast(0)
        return records.asSequence().filter { it.systemDownloadId == null && it.failure == null }
            .sortedBy { it.order }.take(slots).map { it.downloadId }.toList()
    }

    fun hasEnoughFreeSpace(availableBytes: Long): Boolean = availableBytes >= 16L * 1024L * 1024L
}

/** Distinguishes a new queue item's explicit JSON null from an old record missing the field. */
object DownloadQueueRecordMigration {
    fun systemId(hasField: Boolean, isNull: Boolean, legacyId: Long, storedId: Long): Long? = when {
        !hasField -> legacyId
        isNull -> null
        else -> storedId
    }
}

/** Uses Android's persistent DownloadManager queue; partial files never enter the library. */
class DownloadQueue(context: Context, private val library: LibraryStore) {
    private val appContext = context.applicationContext
    private val manager = appContext.getSystemService(DownloadManager::class.java)
        ?: throw IOException("Android downloads are unavailable on this device")
    private val stagingDir = appContext.getExternalFilesDir("download-staging")
        ?: throw IOException("Private download storage is unavailable on this device")
    private val recordsFile = AtomicFile(File(appContext.filesDir, "downloads.json"))
    private val preferences = appContext.getSharedPreferences("download_preferences", Context.MODE_PRIVATE)

    init {
        if (!stagingDir.exists() && !stagingDir.mkdirs()) {
            throw IOException("Could not create download storage")
        }
    }

    @Synchronized
    fun enqueue(
        url: String,
        title: String = DownloadFilePolicy.title(url),
        wifiOnly: Boolean = true,
        seriesId: String? = null,
        seasonNumber: Int? = null,
        episodeNumber: Int? = null
    ): Long {
        require(seasonNumber == null || seasonNumber in 1..999)
        require(episodeNumber == null || episodeNumber in 1..9999)
        synchronized(indexLock) {
            val available = StatFs(stagingDir.absolutePath).availableBytes
            if (!DownloadQueuePolicy.hasEnoughFreeSpace(available)) throw IOException("Free at least 16 MB of space before downloading")
            val current = records()
            if (current.any { it.url == url } ||
                library.all().any { it.sourceUrlHash == DownloadUrlIdentity.key(url) }
            ) {
                throw IOException("This link is already in the download list.")
            }
            val token = UUID.randomUUID().toString()
            val stagingName = "$token.part"
            val key = nextQueueKey(current)
            val record = DownloadRecord(
                key, url, title, stagingName, wifiOnly = wifiOnly,
                systemDownloadId = null, order = (current.maxOfOrNull { it.order } ?: -1L) + 1L,
                seriesId = seriesId, seasonNumber = seasonNumber, episodeNumber = episodeNumber
            )
            write(current + record)
            try {
                startWaiting()
            } catch (error: Exception) {
                write(records().filterNot { it.downloadId == key })
                throw error
            }
            return key
        }
    }

    /** Limit requests submitted to Android DownloadManager so its internal parallelism cannot exceed the user setting. */
    private fun startWaiting() {
        val all = records()
        val limit = preferences.getInt("max_concurrent", 2).coerceIn(1, 3)
        var active = all.count { record ->
            record.systemDownloadId?.let { id -> systemStatus(id)?.let { it in ACTIVE_STATUSES } ?: true } == true
        }
        if (active >= limit) return
        val launch = DownloadQueuePolicy.waitingKeys(all, active, limit).toSet()
        for (waiting in all.filter { it.downloadId in launch }.sortedBy { it.order }) {
            val request = request(waiting)
            val systemId = manager.enqueue(request)
            val updated = records().map {
                if (it.downloadId == waiting.downloadId) it.copy(systemDownloadId = systemId) else it
            }
            write(updated)
            active++
        }
    }

    private fun request(record: DownloadRecord): DownloadManager.Request = DownloadManager.Request(Uri.parse(record.url))
        .setTitle(record.title)
        .setDescription("Saving a direct MP4 or WebM file")
        .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
        .setAllowedOverRoaming(false)
        .setAllowedOverMetered(!record.wifiOnly)
        .setDestinationInExternalFilesDir(appContext, "download-staging", record.stagingName)

    private fun systemStatus(id: Long): Int? {
        return manager.query(DownloadManager.Query().setFilterById(id)).use { cursor ->
            if (cursor == null || !cursor.moveToFirst()) null
            else cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
        }
    }

    private fun nextQueueKey(current: List<DownloadRecord>): Long {
        var candidate = -1L
        while (current.any { it.downloadId == candidate }) candidate--
        return candidate
    }

    fun setConcurrency(limit: Int) {
        require(limit in 1..3) { "Concurrent downloads must be between 1 and 3." }
        synchronized(indexLock) {
            preferences.edit().putInt("max_concurrent", limit).apply()
            startWaiting()
        }
    }

    fun concurrency(): Int = preferences.getInt("max_concurrent", 2).coerceIn(1, 3)

    /** Move a waiting item one place earlier/later. Running transfers retain their Android order. */
    fun move(downloadId: Long, direction: Int): Boolean {
        require(direction == -1 || direction == 1)
        synchronized(indexLock) {
            val all = records().sortedBy { it.order }.toMutableList()
            val index = all.indexOfFirst { it.downloadId == downloadId && it.systemDownloadId == null }
            val target = index + direction
            if (index < 0 || target !in all.indices || all[target].systemDownloadId != null) return false
            val a = all[index]
            val b = all[target]
            all[index] = a.copy(order = b.order)
            all[target] = b.copy(order = a.order)
            write(all)
            return true
        }
    }

    data class StorageUsage(val savedBytes: Long, val incompleteBytes: Long, val availableBytes: Long)

    fun storageUsage(): StorageUsage {
        val saved = library.all().sumOf { it.sizeBytes.coerceAtLeast(0L) }
        val incomplete = stagingDir.listFiles()?.filter { it.isFile && it.name.endsWith(".part") }
            ?.sumOf { it.length() } ?: 0L
        return StorageUsage(saved, incomplete, StatFs(stagingDir.absolutePath).availableBytes)
    }

    @Synchronized
    fun snapshots(): List<DownloadSnapshot> {
        synchronized(indexLock) {
            var changed = false
            val terminalDownloadIds = mutableListOf<Long>()
            val snapshots = records().sortedBy { it.order }.map { record ->
                if (record.failure != null) {
                    DownloadSnapshot(record, DownloadManager.STATUS_FAILED, DownloadState.FAILED, 0, 0, record.failure)
                } else if (record.systemDownloadId == null) {
                    DownloadSnapshot(record, DownloadManager.STATUS_PENDING, DownloadState.QUEUED, 0, 0, "Waiting in app queue")
                } else {
                    val query = DownloadManager.Query().setFilterById(record.systemDownloadId)
                    manager.query(query).use { cursor ->
                        if (cursor == null || !cursor.moveToFirst()) {
                            // DownloadManager can briefly omit a freshly enqueued row while its provider commits it.
                            // Treat unknown rows as occupying a slot and only fail after repeated polls.
                            val misses = record.missingChecks + 1
                            val updated = if (misses >= MAX_MISSING_CHECKS) {
                                record.copy(failure = "Download was lost; retry it.", systemDownloadId = null, missingChecks = 0)
                            } else record.copy(missingChecks = misses)
                            changed = true
                            if (updated.failure != null) {
                                DownloadSnapshot(updated, DownloadManager.STATUS_FAILED, DownloadState.FAILED, 0, 0, updated.failure)
                            } else {
                                DownloadSnapshot(updated, DownloadManager.STATUS_PENDING, DownloadState.QUEUED, 0, 0, "Waiting for Android download status")
                            }
                        } else {
                            val status = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                            val bytes = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                            val total = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                            val error = if (status == DownloadManager.STATUS_FAILED) {
                                reason(cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON)))
                            } else null
                            val updated = if (error == null) {
                                record.copy(missingChecks = 0)
                            } else {
                                // Terminal system failures cannot occupy an app queue slot or keep an orphan row
                                // attached forever. Retry keeps the stable app queue key and starts a fresh request.
                                record.systemDownloadId?.let(terminalDownloadIds::add)
                                record.copy(failure = error, systemDownloadId = null, missingChecks = 0)
                            }
                            if (updated != record) changed = true
                            val state = DownloadStatePolicy.resolve(status, updated.failure)
                            DownloadSnapshot(updated, status, state, bytes, total, error ?: statusText(status, bytes, total, updated.wifiOnly))
                        }
                    }
                }
            }
            terminalDownloadIds.distinct().forEach(manager::remove)
            if (changed) write(snapshots.map { it.record })
            startWaiting()
            return snapshots
        }
    }

    @Synchronized
    fun publishCompleted(downloadId: Long): Boolean {
        synchronized(indexLock) {
            val record = records().firstOrNull { it.systemDownloadId == downloadId } ?: return false
            val query = DownloadManager.Query().setFilterById(downloadId)
            val published = manager.query(query).use { cursor ->
                if (cursor == null || !cursor.moveToFirst()) {
                    // A lost system row no longer occupies a transfer slot.
                    startWaiting()
                    return false
                }
                if (cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)) != DownloadManager.STATUS_SUCCESSFUL) {
                    // Failure broadcasts arrive here too; keep their retryable record but let the queue continue.
                    startWaiting()
                    return false
                }
                val mime = cursor.getString(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_MEDIA_TYPE))
                val id = "download-$downloadId"
                val staging = File(stagingDir, record.stagingName)
                // Recovery after a crash between atomic relocation and writing the library index.
                val source = if (staging.isFile) staging else {
                    listOf("mp4", "webm").mapNotNull { library.downloadFileFor(id, it) }
                        .firstOrNull { it.isFile } ?: staging
                }
                if (!source.isFile || source.length() == 0L) {
                    fail(record, "The downloaded file is empty or unavailable.")
                    return false
                }
                // Never put downloaded HTML, error pages or mislabeled files in the playable library.
                val announcedType = mime?.substringBefore(';')?.trim()?.lowercase()
                val announcedExtension = DownloadFilePolicy.extension(mime, record.url)
                val actualExtension = MediaFileSniffer.detect(source)
                val allowedType = announcedType == null ||
                    announcedType == "application/octet-stream" ||
                    announcedType == "video/mp4" || announcedType == "video/webm"
                if (!allowedType || actualExtension == null ||
                    (announcedExtension != null && announcedExtension != actualExtension)
                ) {
                    fail(record, "That link did not return a playable MP4 or WebM video file.")
                    return false
                }
                val extension = actualExtension
                try {
                    library.importDownloadedFile(
                        id, source, record.title, extension, record.url,
                        record.seriesId, record.seasonNumber, record.episodeNumber
                    )
                } catch (error: Exception) {
                    saveFailure(record, "Could not save this video: ${error.message ?: "storage error"}")
                    return false
                }
            }
            if (published) {
                manager.remove(downloadId)
                File(stagingDir, record.stagingName).delete()
                write(records().filterNot { it.downloadId == record.downloadId })
                startWaiting()
            }
            return published
        }
    }

    @Synchronized
    fun cancel(downloadId: Long) {
        synchronized(indexLock) {
            val record = records().firstOrNull { it.downloadId == downloadId || it.systemDownloadId == downloadId } ?: return
            record.systemDownloadId?.let { manager.remove(it) }
            File(stagingDir, record.stagingName).delete()
            write(records().filterNot { it.downloadId == record.downloadId })
            startWaiting()
        }
    }

    @Synchronized
    fun retry(downloadId: Long): Long {
        synchronized(indexLock) {
            val record = records().firstOrNull { it.downloadId == downloadId || it.systemDownloadId == downloadId }
                ?: throw IOException("Download is no longer available")
            val queueKey = record.downloadId
            val systemId = record.systemDownloadId
            val query = systemId?.let { DownloadManager.Query().setFilterById(it) }
            val alreadyDownloaded = query?.let { manager.query(it).use { cursor ->
                cursor != null && cursor.moveToFirst() &&
                    cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)) == DownloadManager.STATUS_SUCCESSFUL
            } } ?: false
            if (alreadyDownloaded && record.failure?.startsWith("Could not save this video:") == true) {
                write(records().map { if (it.downloadId == queueKey) it.copy(failure = null) else it })
                return queueKey
            }
            systemId?.let { manager.remove(it) }
            File(stagingDir, record.stagingName).delete()
            write(records().map {
                if (it.downloadId == queueKey) it.copy(failure = null, systemDownloadId = null, missingChecks = 0) else it
            })
            startWaiting()
            return queueKey
        }
    }

    private fun fail(record: DownloadRecord, message: String) {
        record.systemDownloadId?.let { manager.remove(it) }
        File(stagingDir, record.stagingName).delete()
        write(records().map {
            if (it.downloadId == record.downloadId) it.copy(failure = message, systemDownloadId = null, missingChecks = 0) else it
        })
        startWaiting()
    }

    private fun saveFailure(record: DownloadRecord, message: String) {
        write(records().map { if (it.downloadId == record.downloadId) it.copy(failure = message) else it })
        startWaiting()
    }

    private fun records(): List<DownloadRecord> {
        val json = try {
            recordsFile.openRead().use { JSONObject(it.reader(Charsets.UTF_8).readText()) }
        } catch (_: java.io.FileNotFoundException) {
            return emptyList()
        }
        val array = json.getJSONArray("downloads")
        return (0 until array.length()).map { index ->
            val item = array.getJSONObject(index)
            DownloadRecord(
                item.getLong("downloadId"), item.getString("url"), item.getString("title"),
                item.getString("stagingName"), item.optString("failure").takeIf { it.isNotBlank() },
                item.optBoolean("wifiOnly", false),
                DownloadQueueRecordMigration.systemId(
                    item.has("systemDownloadId"), item.isNull("systemDownloadId"),
                    item.getLong("downloadId"), item.optLong("systemDownloadId", item.getLong("downloadId"))
                ),
                item.optLong("order", index.toLong()),
                item.optInt("missingChecks", 0),
                item.optString("seriesId").takeIf { it.isNotBlank() },
                item.optInt("seasonNumber").takeIf { item.has("seasonNumber") && !item.isNull("seasonNumber") },
                item.optInt("episodeNumber").takeIf { item.has("episodeNumber") && !item.isNull("episodeNumber") }
            )
        }
    }

    private fun write(records: List<DownloadRecord>) {
        val array = JSONArray()
        records.forEach { record ->
            array.put(JSONObject().apply {
                put("downloadId", record.downloadId)
                put("url", record.url)
                put("title", record.title)
                put("stagingName", record.stagingName)
                put("failure", record.failure)
                put("wifiOnly", record.wifiOnly)
                put("systemDownloadId", record.systemDownloadId ?: JSONObject.NULL)
                put("order", record.order)
                put("missingChecks", record.missingChecks)
                put("seriesId", record.seriesId)
                put("seasonNumber", record.seasonNumber)
                put("episodeNumber", record.episodeNumber)
            })
        }
        val stream = recordsFile.startWrite()
        try {
            stream.write(JSONObject().put("downloads", array).toString().toByteArray(Charsets.UTF_8))
            recordsFile.finishWrite(stream)
        } catch (error: Exception) {
            recordsFile.failWrite(stream)
            throw error
        }
    }

    private fun statusText(status: Int, bytes: Long, total: Long, wifiOnly: Boolean): String = when (status) {
        DownloadManager.STATUS_PENDING -> "Waiting to start"
        DownloadManager.STATUS_RUNNING -> if (total > 0) {
            "Downloading ${bytes * 100 / total}%"
        } else "Downloading ${bytes / 1024} KB"
        DownloadManager.STATUS_PAUSED -> if (wifiOnly) {
            "Paused; waiting for unmetered network or retry"
        } else "Paused; Android will retry when possible"
        DownloadManager.STATUS_SUCCESSFUL -> "Finishing download…"
        else -> "Preparing download"
    }

    private fun reason(reason: Int): String = when (reason) {
        DownloadManager.ERROR_INSUFFICIENT_SPACE -> "Not enough free storage. Free space, then retry."
        DownloadManager.ERROR_CANNOT_RESUME -> "The server could not resume this transfer. Retry it."
        DownloadManager.ERROR_HTTP_DATA_ERROR,
        DownloadManager.ERROR_UNHANDLED_HTTP_CODE -> "The server could not provide this file. Check the link and retry."
        DownloadManager.ERROR_TOO_MANY_REDIRECTS -> "The link redirected too many times."
        DownloadManager.ERROR_FILE_ERROR -> "Android could not write the download. Check free storage."
        else -> "Download failed (code $reason). Check the link or connection, then retry."
    }

    companion object {
        // Activity and completion receiver use distinct instances. Serializing only each
        // instance is insufficient: both edit downloads.json and the final library file.
        private val indexLock = Any()
        private val ACTIVE_STATUSES = setOf(
            DownloadManager.STATUS_PENDING, DownloadManager.STATUS_RUNNING, DownloadManager.STATUS_PAUSED
        )
        private const val MAX_MISSING_CHECKS = 8
    }
}
