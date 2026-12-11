package dev.kevinrabbe.videoapp

import android.content.Context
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

            assertTrue(store.removeSeries(group.id))
            val stillSaved = LibraryStore(app).find(id)!!
            assertEquals(null, stillSaved.seriesId)
            val file = store.fileFor(stillSaved)
            assertTrue("Removing a series must not remove its video", file.isFile)
            assertArrayEquals(originalBytes, file.readBytes())
        } finally {
            seriesId?.let { store.removeSeries(it) }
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
}
