package dev.kevinrabbe.videoapp

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class MediaPageResolverInstrumentedTest {
    @Test
    fun peertubeOffersOnlyCompleteProgressiveQualitiesHighestFirst() {
        var requested = ""
        val metadata = JSONObject()
            .put("name", "Permitted sample")
            .put("licence", 7)
            .put("downloadEnabled", true)
            .put("files", JSONArray()
                .put(peerTubeFile(720, "720p", "https://tube.example/download/720.mp4", true, true, 4_000_000L))
                .put(peerTubeFile(1080, "1080p", "https://tube.example/download/1080.webm", true, true, 8_000_000L))
                .put(peerTubeFile(1080, "1080p video only", "https://tube.example/download/video-only.mp4", false, true, 7_000_000L)))
        val resolver = MediaPageResolver { apiUrl -> requested = apiUrl; metadata }

        val result = resolver.resolve("https://tube.example/videos/watch/video-123") as MediaPageResolution.Found

        assertEquals("https://tube.example/api/v1/videos/video-123", requested)
        assertEquals("Permitted sample", result.media.title)
        assertEquals(2, result.media.variants.size)
        assertEquals(1080, result.media.variants.first().resolution)
        assertEquals("1080p · WEBM", result.media.variants.first().label)
        assertEquals(8_000_000L, result.media.variants.first().sizeBytes)
    }

    @Test
    fun peerTubeUsesPermittedCombinedFilesFromStreamingPlaylist() {
        val playlistFiles = JSONArray()
            .put(JSONObject()
                .put("height", 1080)
                .put("hasVideo", true)
                .put("hasAudio", true)
                .put("size", 8_000_000L)
                .put("fileUrl", "https://tube.example/static/1080-fragmented.mp4")
                .put("fileDownloadUrl", "https://tube.example/download/1080-fragmented.mp4"))
            .put(JSONObject()
                .put("height", 720)
                .put("hasVideo", true)
                .put("hasAudio", false)
                .put("size", 6_000_000L)
                .put("fileDownloadUrl", "https://tube.example/download/video-only.mp4"))
            .put(JSONObject()
                .put("height", 480)
                .put("hasVideo", true)
                .put("hasAudio", true)
                .put("size", 2_000_000L)
                .put("fileDownloadUrl", "https://tube.example/download/480-fragmented.webm"))
        val metadata = JSONObject()
            .put("name", "Permitted PeerTube fixture")
            .put("licence", 1)
            .put("downloadEnabled", true)
            .put("files", JSONArray())
            .put("streamingPlaylists", JSONArray().put(JSONObject().put("files", playlistFiles)))

        val result = MediaPageResolver { metadata }.resolve(
            "https://tube.example/videos/watch/123e4567-e89b-12d3-a456-426614174000"
        ) as MediaPageResolution.Found

        assertEquals("Permitted PeerTube fixture", result.media.title)
        assertEquals(2, result.media.variants.size)
        assertEquals(1080, result.media.variants.first().resolution)
        assertEquals("1080p · MP4", result.media.variants.first().label)
        assertEquals("https://tube.example/download/1080-fragmented.mp4", result.media.variants.first().url)
        assertTrue("A video-only file must not be offered as a playable download",
            result.media.variants.none { it.url.endsWith("video-only.mp4") })
    }

    @Test
    fun mediaCccOffersOnlyProgressiveVideoQualitiesForExactEvent() {
        var requested = ""
        val event = JSONObject()
            .put("slug", "vcfb26-110781-eroffnungsveranstaltung")
            .put("frontend_link", "https://media.ccc.de/v/vcfb26-110781-eroffnungsveranstaltung")
            .put("title", "Eröffnungsveranstaltung")
            .put("recordings", JSONArray()
                .put(mediaCccRecording("video/mp4", "https://cdn.media.ccc.de/events/vcfb/sd.mp4", 576, 8))
                .put(mediaCccRecording("video/webm", "https://cdn.media.ccc.de/events/vcfb/hd.webm", 1080, 29))
                .put(mediaCccRecording("audio/mpeg", "https://cdn.media.ccc.de/events/vcfb/audio.mp3", 0, 2))
                .put(mediaCccRecording("video/mp4", "https://elsewhere.example/video.mp4", 720, 5)))
        val resolver = MediaPageResolver { apiUrl ->
            requested = apiUrl
            JSONObject().put("events", JSONArray().put(event))
        }

        val result = resolver.resolve("https://media.ccc.de/v/vcfb26-110781-eroffnungsveranstaltung") as MediaPageResolution.Found

        assertEquals("https://api.media.ccc.de/public/events/search?q=vcfb26-110781-eroffnungsveranstaltung", requested)
        assertEquals("Eröffnungsveranstaltung", result.media.title)
        assertTrue(result.media.rightsNote.contains("licence"))
        assertEquals(2, result.media.variants.size)
        assertEquals(1080, result.media.variants.first().resolution)
        assertEquals("1080p · WEBM", result.media.variants.first().label)
        assertEquals(29L * 1024L * 1024L, result.media.variants.first().sizeBytes)
    }

    @Test
    fun mediaCccSearchDoesNotSelectAnUnrelatedEvent() {
        val event = JSONObject()
            .put("slug", "different-event")
            .put("frontend_link", "https://media.ccc.de/v/different-event")
            .put("title", "Different event")
            .put("recordings", JSONArray().put(mediaCccRecording("video/mp4", "https://cdn.media.ccc.de/test.mp4", 720, 5)))
        val resolver = MediaPageResolver { JSONObject().put("events", JSONArray().put(event)) }

        val result = resolver.resolve("https://app.media.ccc.de/v/requested-event")

        assertTrue(result is MediaPageResolution.Unsupported)
    }

    @Test
    fun wikimediaCommonsFilePageResolvesDirectVideoAndAttribution() {
        var requested = ""
        val image = JSONObject()
            .put("url", "https://upload.wikimedia.org/wikipedia/commons/a/ab/Video-1564524973.webm")
            .put("mime", "video/webm")
            .put("size", 5_010_000L)
            .put("height", 720)
            .put("extmetadata", JSONObject()
                .put("LicenseShortName", JSONObject().put("value", "CC BY 2.0"))
                .put("LicenseUrl", JSONObject().put("value", "https://creativecommons.org/licenses/by/2.0/"))
                .put("Artist", JSONObject().put("value", "<a href=\"https://commons.wikimedia.org/wiki/User:Becker1999\">Becker1999</a>")))
        val page = JSONObject()
            .put("title", "File:Video-1564524973.webm")
            .put("imageinfo", JSONArray().put(image))
        val resolver = MediaPageResolver { apiUrl ->
            requested = apiUrl
            JSONObject().put("query", JSONObject().put("pages", JSONArray().put(page)))
        }

        val result = resolver.resolve("https://commons.wikimedia.org/wiki/File:Video-1564524973.webm") as MediaPageResolution.Found

        assertEquals("https://commons.wikimedia.org/w/api.php?action=query&prop=imageinfo&format=json&formatversion=2&iiprop=url%7Csize%7Cmime%7Cextmetadata&titles=File%3AVideo-1564524973.webm", requested)
        assertEquals("Video-1564524973", result.media.title)
        assertTrue(result.media.rightsNote.contains("CC BY 2.0"))
        assertTrue(result.media.rightsNote.contains("Becker1999"))
        assertEquals(1, result.media.variants.size)
        assertEquals("720p · WEBM", result.media.variants.first().label)
        assertEquals(5_010_000L, result.media.variants.first().sizeBytes)
    }

    @Test
    fun wikimediaCommonsWithoutMachineReadableLicenceFailsClosed() {
        val image = JSONObject()
            .put("url", "https://upload.wikimedia.org/wikipedia/commons/a/ab/file.webm")
            .put("mime", "video/webm")
            .put("extmetadata", JSONObject())
        val resolver = MediaPageResolver {
            JSONObject().put("query", JSONObject().put("pages", JSONArray().put(
                JSONObject().put("title", "File:file.webm").put("imageinfo", JSONArray().put(image))
            )))
        }

        val result = resolver.resolve("https://commons.wikimedia.org/wiki/File:file.webm")

        assertTrue(result is MediaPageResolution.Unsupported)
    }

    @Test
    fun internetArchiveOffersOnlyMp4AndWebmAndShowsRights() {
        var requested = ""
        val metadata = JSONObject()
            .put("metadata", JSONObject().put("title", "Archive sample")
                .put("licenseurl", "https://creativecommons.org/licenses/by/4.0/"))
            .put("files", JSONArray()
                .put(JSONObject().put("name", "sample_720p.mp4").put("format", "MPEG4").put("size", "1048576"))
                .put(JSONObject().put("name", "sample_1080p.webm").put("format", "WebM").put("size", "2097152"))
                .put(JSONObject().put("name", "cover.jpg").put("format", "JPEG").put("size", "1000")))
        val resolver = MediaPageResolver { apiUrl -> requested = apiUrl; metadata }

        val result = resolver.resolve("https://archive.org/details/sample-id") as MediaPageResolution.Found

        assertEquals("https://archive.org/metadata/sample-id", requested)
        assertEquals("Archive sample", result.media.title)
        assertTrue(result.media.rightsNote.contains("creativecommons.org/licenses/by/4.0"))
        assertEquals(2, result.media.variants.size)
        assertEquals("1080p · WebM", result.media.variants.first().label)
        assertEquals("https://archive.org/download/sample-id/sample_1080p.webm", result.media.variants.first().url)
        assertEquals(1080, result.media.variants.first().resolution)
    }

    @Test
    fun catalogIsCappedAndUnsupportedSitesAreClearlyMarked() {
        assertEquals(10, VideoSiteCatalog.sites.size)
        assertTrue(VideoSiteCatalog.sites.first { it.name == "Wikimedia Commons" }.status.contains("Verified"))
        assertTrue(VideoSiteCatalog.sites.first { it.name == "media.ccc.de" }.status.contains("Verified"))
        assertTrue(VideoSiteCatalog.sites.first { it.name == "YouTube" }.status.contains("not supported"))
        assertTrue(VideoSiteCatalog.sites.first { it.name == "Aniworld" }.status.contains("Not supported"))
    }

    @Test
    fun peertubeWithDownloadsDisabledFailsClosed() {
        val metadata = JSONObject()
            .put("downloadEnabled", false)
            .put("files", JSONArray().put(peerTubeFile(720, "720p", "https://tube.example/download/720.mp4", true, true, 4_000_000L)))
        val resolver = MediaPageResolver { metadata }

        val result = resolver.resolve("https://tube.example/videos/watch/video-123")

        assertTrue(result is MediaPageResolution.Unsupported)
        assertTrue((result as MediaPageResolution.Unsupported).message.contains("does not allow downloads"))
    }

    @Test
    fun peertubeWithoutCombinedAudioAndVideoFailsClosed() {
        val metadata = JSONObject().put("downloadEnabled", true).put("files", JSONArray()
            .put(peerTubeFile(720, "720p", "https://tube.example/download/720.mp4", false, true, 4_000_000L)))
        val resolver = MediaPageResolver { metadata }

        val result = resolver.resolve("https://tube.example/videos/watch/video-123")

        assertTrue(result is MediaPageResolution.Unsupported)
    }

    @Test
    fun temporaryMetadataFailureCanBeRetriedWithoutChangingTheSource() {
        var attempts = 0
        val metadata = JSONObject()
            .put("name", "Retry sample")
            .put("licence", 7)
            .put("downloadEnabled", true)
            .put("files", JSONArray().put(
                peerTubeFile(720, "720p", "https://tube.example/download/720.mp4", true, true, 4_000_000L)
            ))
        val resolver = MediaPageResolver {
            attempts++
            if (attempts == 1) throw java.net.SocketTimeoutException("temporary metadata outage")
            metadata
        }

        val firstAttempt = resolver.resolve("https://tube.example/videos/watch/video-123")
        val retry = resolver.resolve("https://tube.example/videos/watch/video-123")

        assertTrue(firstAttempt is MediaPageResolution.Failed)
        assertTrue((firstAttempt as MediaPageResolution.Failed).message.contains("Try again"))
        assertTrue(retry is MediaPageResolution.Found)
        assertEquals("Retry sample", (retry as MediaPageResolution.Found).media.title)
        assertEquals(2, attempts)
    }

    @Test
    fun peerTubeWithoutCombinedAudioAndVideoInAnyDownloadListFailsClosed() {
        val audioOnly = JSONObject()
            .put("height", 480)
            .put("hasAudio", true)
            .put("hasVideo", false)
            .put("size", 1_000_000L)
            .put("fileDownloadUrl", "https://tube.example/download/audio-only.mp4")
        val videoOnly = JSONObject()
            .put("height", 720)
            .put("hasAudio", false)
            .put("hasVideo", true)
            .put("size", 2_000_000L)
            .put("fileDownloadUrl", "https://tube.example/download/video-only.mp4")
        val metadata = JSONObject()
            .put("name", "Audio-only fixture")
            .put("licence", 1)
            .put("downloadEnabled", true)
            .put("files", JSONArray().put(audioOnly))
            .put("streamingPlaylists", JSONArray()
                .put(JSONObject().put("files", JSONArray().put(videoOnly)))
                .put(JSONObject().put("files", JSONArray().put(audioOnly))))
        val resolver = MediaPageResolver { metadata }

        val result = resolver.resolve(
            "https://tube.example/videos/watch/123e4567-e89b-12d3-a456-426614174000"
        )

        assertTrue("Audio-only or video-only files must not be offered as a playable download",
            result is MediaPageResolution.Unsupported)
        assertTrue((result as MediaPageResolution.Unsupported).message.contains("both video and audio"))
    }

    @Test
    fun metadataNetworkFailureDoesNotChangeOrDisableAnExistingOfflineVideo() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val store = LibraryStore(app)
        val id = "download-${System.currentTimeMillis()}${(0..9999).random()}"
        val staging = File(app.getExternalFilesDir("download-staging"), "$id.part")
        staging.parentFile?.mkdirs()
        try {
            instrumentation.context.assets.open("smoke.mp4").use { input ->
                staging.outputStream().use { output -> input.copyTo(output) }
            }
            store.importDownloadedFile(id, staging, "Offline retained fixture", "mp4")
            val saved = store.find(id) ?: throw AssertionError("Fixture video was not indexed")
            val originalBytes = store.fileFor(saved).readBytes()

            val result = MediaPageResolver { throw UnknownHostException("temporary metadata outage") }
                .resolve("https://tube.example/videos/watch/temporary")

            assertTrue(result is MediaPageResolution.Failed)
            assertEquals(saved, store.find(id))
            assertArrayEquals(originalBytes, store.fileFor(saved).readBytes())
            val intent = Intent(app, PlaybackActivity::class.java)
                .putExtra(PlaybackActivity.EXTRA_VIDEO_ID, id)
            ActivityScenario.launch<PlaybackActivity>(intent).use { scenario ->
                val ready = AtomicReference(false)
                assertTrue("Existing local video should still play after metadata network failure", eventually(15_000) {
                    scenario.onActivity { activity ->
                        ready.set(activity.findViewById<PlayerView>(R.id.playerView).player?.let {
                            it.playbackState == Player.STATE_READY && it.duration >= 20_000L
                        } == true)
                    }
                    ready.get()
                })
            }
        } finally {
            staging.delete()
            runCatching { store.remove(id) }
        }
    }

    private fun eventually(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val end = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < end) {
            if (condition()) return true
            SystemClock.sleep(50)
        }
        return condition()
    }

    private fun mediaCccRecording(mime: String, url: String, height: Int, sizeMb: Long) =
        JSONObject()
            .put("mime_type", mime)
            .put("recording_url", url)
            .put("height", height)
            .put("size", sizeMb)
            .put("label", "Test recording")
            .put("folder", "h264-sd")

    private fun peerTubeFile(        height: Int,
        label: String,
        url: String,
        hasAudio: Boolean,
        hasVideo: Boolean,
        size: Long
    ) = JSONObject()
        .put("resolution", JSONObject().put("id", height).put("label", label))
        .put("fileDownloadUrl", url)
        .put("fileUrl", url)
        .put("hasAudio", hasAudio)
        .put("hasVideo", hasVideo)
        .put("size", size)
}
