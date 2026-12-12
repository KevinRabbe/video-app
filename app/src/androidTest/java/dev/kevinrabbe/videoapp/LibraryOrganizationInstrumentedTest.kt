package dev.kevinrabbe.videoapp

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

@RunWith(AndroidJUnit4::class)
class LibraryOrganizationInstrumentedTest {
    private val app: Context = ApplicationProvider.getApplicationContext()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun seriesMetadataAndGroupRemovalPreserveTheOfflineVideo() {
        val store = LibraryStore(app)
        val id = "download-${System.currentTimeMillis()}"
        var seriesId: String? = null
        val staged = File(app.getExternalFilesDir("download-staging"), "$id.part")
        try {
            instrumentation.context.assets.open("smoke.mp4").use { input -> staged.outputStream().use { output -> input.copyTo(output) } }
            val originalBytes = staged.readBytes()
            store.importDownloadedFile(id, staged, "Example Show S01E02", "mp4")
            val group = store.createSeries("Example Show")
            seriesId = group.id
            assertTrue(store.assignSeries(id, group.id))
            assertTrue(store.saveEpisodeMetadata(id, 1, 2))
            assertTrue(store.setWatched(id, true))
            val updated = LibraryStore(app).find(id)!!
            assertEquals(group.id, updated.seriesId)
            assertEquals(1, updated.seasonNumber)
            assertEquals(2, updated.episodeNumber)
            assertEquals(true, updated.watched)
            assertTrue(store.renameSeries(group.id, "Renamed Show"))
            assertEquals("Renamed Show", store.allSeries().first { it.id == group.id }.name)

            val destination = store.createSeries("Destination Show")
            assertTrue("Moving an episode should change its group without replacing its media",
                store.assignSeries(id, destination.id))
            val moved = LibraryStore(app).find(id)!!
            assertEquals(destination.id, moved.seriesId)
            assertEquals(1, moved.seasonNumber)
            assertEquals(2, moved.episodeNumber)
            assertTrue(store.fileFor(moved).isFile)
            assertArrayEquals(originalBytes, store.fileFor(moved).readBytes())

            assertTrue(store.removeSeries(destination.id))
            val stillSaved = LibraryStore(app).find(id)!!
            assertEquals(null, stillSaved.seriesId)
            val file = store.fileFor(stillSaved)
            assertTrue("Removing a series must not remove its video", file.isFile)
            assertArrayEquals(originalBytes, file.readBytes())
        } finally {
            seriesId?.let { store.removeSeries(it) }
            store.allSeries().filter { it.name == "Destination Show" }.forEach { store.removeSeries(it.id) }
            store.remove(id)
            staged.delete()
        }
    }

    @Test
    fun watchedCleanupRespectsRetentionAndPerVideoProtection() {
        val store = LibraryStore(app)
        val now = System.currentTimeMillis()
        val expiredId = "download-${now}1"
        val protectedId = "download-${now}2"
        val recentId = "download-${now}3"
        val ids = listOf(expiredId, protectedId, recentId)
        try {
            ids.forEachIndexed { index, id ->
                val staged = File(app.getExternalFilesDir("download-staging"), "$id.part")
                instrumentation.context.assets.open("smoke.mp4").use { input ->
                    staged.outputStream().use { output -> input.copyTo(output) }
                }
                store.importDownloadedFile(id, staged, "Cleanup fixture $index", "mp4")
            }
            val eightDaysAgo = now - 8L * 24 * 60 * 60 * 1000
            store.setWatched(expiredId, true, eightDaysAgo)
            store.setWatched(protectedId, true, eightDaysAgo)
            store.setCleanupProtection(protectedId, true)
            store.setWatched(recentId, true, now - 24L * 60 * 60 * 1000)

            val reopened = LibraryStore(app)
            assertEquals(true, reopened.find(protectedId)?.watched)
            assertEquals(eightDaysAgo, reopened.find(protectedId)?.watchedAtMs)
            assertEquals(true, reopened.find(protectedId)?.protectedFromCleanup)

            assertEquals(1, store.removeWatchedOlderThan(days = 7, nowMs = now))
            assertEquals(null, store.find(expiredId))
            assertNotNull(store.find(protectedId))
            assertNotNull(store.find(recentId))
            assertTrue(store.fileFor(store.find(protectedId)!!).isFile)
            assertTrue(store.fileFor(store.find(recentId)!!).isFile)
        } finally {
            ids.forEach { id ->
                runCatching { store.remove(id) }
                File(app.getExternalFilesDir("download-staging"), "$id.part").delete()
            }
        }
    }

    @Test
    fun videoThumbnailIsGeneratedFromTheLocalFile() {
        val store = LibraryStore(app)
        val id = "download-${System.currentTimeMillis()}"
        val staged = File(app.getExternalFilesDir("download-staging"), "$id.part")
        try {
            instrumentation.context.assets.open("smoke.mp4").use { input -> staged.outputStream().use { output -> input.copyTo(output) } }
            store.importDownloadedFile(id, staged, "Thumbnail fixture", "mp4")
            val video = store.find(id)!!
            val first = VideoThumbnailCache(app).thumbnailFor(video, store)
            assertNotNull("A local MP4 should produce a cached thumbnail", first)
            assertTrue(first!!.width <= 240 && first.height <= 135)
            first.recycle()
            val second = VideoThumbnailCache(app).thumbnailFor(video, store)
            assertNotNull("The cached thumbnail should load again", second)
            second!!.recycle()
        } finally {
            store.remove(id)
            staged.delete()
        }
    }

    @Test
    fun legacyLibraryAndQueueRecordsKeepMediaResumeMetadataAndLegacySystemId() {
        val root = File(app.cacheDir, "legacy-migration-" + java.util.UUID.randomUUID())
        val videos = File(root, "videos")
        assertTrue(videos.mkdirs())
        val videoBytes = instrumentation.context.assets.open("smoke.mp4").use { it.readBytes() }
        val videoFile = File(videos, "legacy-video.mp4").apply { writeBytes(videoBytes) }
        val oldLibraryJson = JSONObject().put("videos", JSONArray().put(JSONObject()
            .put("id", "legacy-video")
            .put("name", "Legacy Show S01E04")
            .put("fileName", videoFile.name)
            .put("sizeBytes", videoBytes.size.toLong())
            .put("positionMs", 9_000L)
            .put("durationMs", 25_000L)))
        File(root, "library.json").writeText(oldLibraryJson.toString())

        val legacyDownloadId = System.currentTimeMillis()
        val legacyUrl = "https://cdn.example/Legacy.S02E06.mp4"
        val oldQueueJson = JSONObject().put("downloads", JSONArray().put(JSONObject()
            .put("downloadId", legacyDownloadId)
            .put("url", legacyUrl)
            .put("title", "Legacy S02E06")
            .put("stagingName", "legacy.part")
            .put("seriesId", "legacy-series")
            .put("seasonNumber", 2)
            .put("episodeNumber", 6)))
        File(root, "downloads.json").writeText(oldQueueJson.toString())

        val isolated = IsolatedFilesContext(app, root)
        val store = LibraryStore(isolated)
        try {
            val legacy = store.find("legacy-video")!!
            assertEquals("Legacy Show S01E04", legacy.name)
            assertEquals(videoFile.name, legacy.fileName)
            assertEquals(videoBytes.size.toLong(), legacy.sizeBytes)
            assertEquals(9_000L, legacy.positionMs)
            assertEquals(25_000L, legacy.durationMs)
            assertArrayEquals(videoBytes, store.fileFor(legacy).readBytes())

            store.saveProgress("legacy-video", 12_500L, 25_000L)
            val migrated = LibraryStore(isolated).find("legacy-video")!!
            assertEquals("Legacy Show S01E04", migrated.name)
            assertEquals(videoFile.name, migrated.fileName)
            assertEquals(12_500L, migrated.positionMs)
            assertEquals(25_000L, migrated.durationMs)
            assertArrayEquals("Writing new metadata must not change stored video bytes", videoBytes,
                LibraryStore(isolated).fileFor(migrated).readBytes())

            val recovered = DownloadQueue(isolated, LibraryStore(isolated)).snapshots().single()
            assertEquals(legacyDownloadId, recovered.record.downloadId)
            assertEquals(legacyDownloadId, recovered.record.systemDownloadId)
            assertEquals(legacyUrl, recovered.record.url)
            assertEquals("Legacy S02E06", recovered.record.title)
            assertEquals("legacy-series", recovered.record.seriesId)
            assertEquals(2, recovered.record.seasonNumber)
            assertEquals(6, recovered.record.episodeNumber)
            assertEquals(false, recovered.record.wifiOnly)
        } finally {
            runCatching { DownloadQueue(isolated, LibraryStore(isolated)).cancel(legacyDownloadId) }
            root.deleteRecursively()
        }
    }

    private class IsolatedFilesContext(base: Context, private val isolatedFilesDir: File) : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = isolatedFilesDir
    }
}
