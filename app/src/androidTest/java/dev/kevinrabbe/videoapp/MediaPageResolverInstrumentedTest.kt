package dev.kevinrabbe.videoapp

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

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

    private fun peerTubeFile(
        height: Int,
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
