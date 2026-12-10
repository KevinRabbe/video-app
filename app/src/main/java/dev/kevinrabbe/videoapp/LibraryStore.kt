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
    val durationMs: Long
)

/** The app owns the imported bytes. Files remain playable even after the original URI is gone. */
class LibraryStore(private val context: Context) {
    private val videoDir = File(context.filesDir, "videos").apply { mkdirs() }
    private val index = AtomicFile(File(context.filesDir, "library.json"))

    @Synchronized
    fun all(): List<StoredVideo> = readIndex()

    @Synchronized
    fun find(id: String): StoredVideo? = readIndex().firstOrNull { it.id == id }

    fun fileFor(item: StoredVideo): File = File(videoDir, item.fileName)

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
                writeIndex(readIndex() + result)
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
    fun importDownloadedFile(id: String, source: File, displayName: String, extension: String): Boolean {
        require(id.matches(Regex("download-[0-9]+")))
        if (!LibraryPublicationPolicy.canIndex(source.isFile, source.length(), extension)) {
            throw IOException("Only complete, non-empty MP4 or WebM files can enter the library")
        }
        val existing = readIndex().firstOrNull { it.id == id }
        if (existing != null && fileFor(existing).isFile) return true

        val safeName = displayName.filterNot { it.isISOControl() || it == '/' || it == '\\' }
            .trim().take(200).ifBlank { "Downloaded video" }
        val destination = File(videoDir, "$id.$extension")
        val pending = File(videoDir, "$id.part")
        try {
            source.inputStream().use { input -> pending.outputStream().use { output -> input.copyTo(output) } }
            if (pending.length() == 0L) throw IOException("The downloaded video is empty")
            if (!pending.renameTo(destination)) throw IOException("Could not finalize the downloaded video")
            val result = StoredVideo(id, safeName, destination.name, destination.length(), 0L, 0L)
            try {
                writeIndex(readIndex().filterNot { it.id == id } + result)
            } catch (error: Exception) {
                destination.delete()
                throw error
            }
            return true
        } finally {
            pending.delete()
        }
    }

    @Synchronized
    fun saveProgress(id: String, positionMs: Long, durationMs: Long) {
        val records = readIndex()
        if (records.none { it.id == id }) return
        writeIndex(records.map {
            if (it.id == id) it.copy(
                positionMs = positionMs.coerceAtLeast(0L),
                durationMs = durationMs.coerceAtLeast(0L)
            ) else it
        })
    }

    @Synchronized
    fun remove(id: String) {
        val records = readIndex()
        val record = records.firstOrNull { it.id == id } ?: return
        val file = fileFor(record)
        if (file.exists() && !file.delete()) throw IOException("Unable to delete video")
        writeIndex(records.filterNot { it.id == id })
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
                durationMs = item.optLong("durationMs", 0L)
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
}

