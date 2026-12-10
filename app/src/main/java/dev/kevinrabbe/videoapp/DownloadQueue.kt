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
    val wifiOnly: Boolean = true
)

data class DownloadSnapshot(
    val record: DownloadRecord,
    val status: Int,
    val state: DownloadState,
    val bytesDownloaded: Long,
    val bytesTotal: Long,
    val detail: String
)

/** Uses Android's persistent DownloadManager queue; partial files never enter the library. */
class DownloadQueue(context: Context, private val library: LibraryStore) {
    private val appContext = context.applicationContext
    private val manager = appContext.getSystemService(DownloadManager::class.java)
        ?: throw IOException("Android downloads are unavailable on this device")
    private val stagingDir = appContext.getExternalFilesDir("download-staging")
        ?: throw IOException("Private download storage is unavailable on this device")
    private val recordsFile = AtomicFile(File(appContext.filesDir, "downloads.json"))

    init {
        if (!stagingDir.exists() && !stagingDir.mkdirs()) {
            throw IOException("Could not create download storage")
        }
    }

    @Synchronized
    fun enqueue(url: String, title: String = DownloadFilePolicy.title(url), wifiOnly: Boolean = true): Long {
        synchronized(indexLock) {
            val available = StatFs(stagingDir.absolutePath).availableBytes
            if (available < MINIMUM_FREE_BYTES) throw IOException("Free at least 16 MB of space before downloading")
            val token = UUID.randomUUID().toString()
            val stagingName = "$token.part"
            val request = DownloadManager.Request(Uri.parse(url))
                .setTitle(title)
                .setDescription("Saving a direct MP4 or WebM file")
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setAllowedOverRoaming(false)
                .setAllowedOverMetered(!wifiOnly)
                .setDestinationInExternalFilesDir(appContext, "download-staging", stagingName)
            val id = manager.enqueue(request)
            try {
                write(records() + DownloadRecord(id, url, title, stagingName, wifiOnly = wifiOnly))
            } catch (error: Exception) {
                manager.remove(id)
                File(stagingDir, stagingName).delete()
                throw error
            }
            return id
        }
    }

    @Synchronized
    fun snapshots(): List<DownloadSnapshot> {
        synchronized(indexLock) {
            var changed = false
            val snapshots = records().map { record ->
                if (record.failure != null) {
                    DownloadSnapshot(record, DownloadManager.STATUS_FAILED, DownloadState.FAILED, 0, 0, record.failure)
                } else {
                    val query = DownloadManager.Query().setFilterById(record.downloadId)
                    manager.query(query).use { cursor ->
                        if (cursor == null || !cursor.moveToFirst()) {
                            val failed = record.copy(failure = "Download was lost; retry it.")
                            changed = true
                            DownloadSnapshot(failed, DownloadManager.STATUS_FAILED, DownloadState.FAILED, 0, 0, failed.failure!!)
                        } else {
                            val status = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                            val bytes = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                            val total = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                            val error = if (status == DownloadManager.STATUS_FAILED) {
                                reason(cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON)))
                            } else null
                            val updated = if (error == null) record else record.copy(failure = error)
                            if (updated != record) changed = true
                            val state = DownloadStatePolicy.resolve(status, updated.failure)
                            DownloadSnapshot(updated, status, state, bytes, total, error ?: statusText(status, bytes, total, updated.wifiOnly))
                        }
                    }
                }
            }
            if (changed) write(snapshots.map { it.record })
            return snapshots
        }
    }

    @Synchronized
    fun publishCompleted(downloadId: Long): Boolean {
        synchronized(indexLock) {
            val record = records().firstOrNull { it.downloadId == downloadId } ?: return false
            val query = DownloadManager.Query().setFilterById(downloadId)
            val published = manager.query(query).use { cursor ->
                if (cursor == null || !cursor.moveToFirst() ||
                    cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)) != DownloadManager.STATUS_SUCCESSFUL
                ) return false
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
                    library.importDownloadedFile(id, source, record.title, extension)
                } catch (error: Exception) {
                    saveFailure(record, "Could not save this video: ${error.message ?: "storage error"}")
                    return false
                }
            }
            if (published) {
                manager.remove(downloadId)
                File(stagingDir, record.stagingName).delete()
                write(records().filterNot { it.downloadId == downloadId })
            }
            return published
        }
    }

    @Synchronized
    fun cancel(downloadId: Long) {
        synchronized(indexLock) {
            val record = records().firstOrNull { it.downloadId == downloadId } ?: return
            manager.remove(downloadId)
            File(stagingDir, record.stagingName).delete()
            write(records().filterNot { it.downloadId == downloadId })
        }
    }

    @Synchronized
    fun retry(downloadId: Long): Long {
        synchronized(indexLock) {
            val record = records().firstOrNull { it.downloadId == downloadId }
                ?: throw IOException("Download is no longer available")
            val query = DownloadManager.Query().setFilterById(downloadId)
            val alreadyDownloaded = manager.query(query).use { cursor ->
                cursor != null && cursor.moveToFirst() &&
                    cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)) == DownloadManager.STATUS_SUCCESSFUL
            }
            if (alreadyDownloaded && record.failure?.startsWith("Could not save this video:") == true) {
                write(records().map { if (it.downloadId == downloadId) it.copy(failure = null) else it })
                return downloadId
            }
            // Keep the original URL and failure details until the replacement was queued.
            // A low-storage or DownloadManager error must not erase the only retryable record.
            val replacement = enqueue(record.url, record.title, record.wifiOnly)
            try {
                cancel(downloadId)
            } catch (error: Exception) {
                runCatching { cancel(replacement) }
                throw error
            }
            return replacement
        }
    }

    private fun fail(record: DownloadRecord, message: String) {
        manager.remove(record.downloadId)
        File(stagingDir, record.stagingName).delete()
        saveFailure(record, message)
    }

    private fun saveFailure(record: DownloadRecord, message: String) {
        write(records().map { if (it.downloadId == record.downloadId) it.copy(failure = message) else it })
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
                item.optBoolean("wifiOnly", false)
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
        private const val MINIMUM_FREE_BYTES = 16L * 1024L * 1024L
    }
}
