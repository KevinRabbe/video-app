package dev.kevinrabbe.videoapp

import android.app.DownloadManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import java.io.File
import org.junit.Test

class DownloadUrlTest {
    @Test fun acceptsOnlyAbsoluteHttpAndHttpsUrls() {
        assertEquals(
            "https://cdn.example/video.mp4?token=abc",
            (DownloadUrlValidator.validate("  https://cdn.example/video.mp4?token=abc  ") as UrlValidation.Valid).url
        )
        assertTrue(DownloadUrlValidator.validate("file:///sdcard/video.mp4") is UrlValidation.Invalid)
        assertTrue(DownloadUrlValidator.validate("javascript:alert(1)") is UrlValidation.Invalid)
        assertTrue(DownloadUrlValidator.validate("https:///missing-host.mp4") is UrlValidation.Invalid)
        assertTrue(DownloadUrlValidator.validate("https://user:pass@example.com/video.mp4") is UrlValidation.Invalid)
    }

    @Test fun classifiesSupportedVideoResponsesAndRejectsPages() {
        assertEquals("mp4", DownloadFilePolicy.extension("video/mp4; charset=binary", "https://cdn.example/file"))
        assertEquals("webm", DownloadFilePolicy.extension("video/webm", "https://cdn.example/file"))
        assertEquals("mp4", DownloadFilePolicy.extension("application/octet-stream", "https://cdn.example/video.mp4"))
        assertEquals(null, DownloadFilePolicy.extension("text/html", "https://example.com/watch/123"))
        assertEquals(null, DownloadFilePolicy.extension(null, "https://example.com/watch/123"))
    }

    @Test fun derivesSafeDisplayTitlesFromDirectUrls() {
        assertEquals("My video", DownloadFilePolicy.title("https://cdn.example/My%20video.webm?sig=secret"))
        assertEquals("Downloaded video", DownloadFilePolicy.title("https://cdn.example/"))
    }

    @Test fun failedAndMissingSystemRowsRecoverAsRetryableFailures() {
        assertEquals(DownloadState.FAILED, DownloadStatePolicy.resolve(null, null))
        assertEquals(DownloadState.FAILED, DownloadStatePolicy.resolve(DownloadManager.STATUS_RUNNING, "Saved failure"))
        assertEquals(DownloadState.FAILED, DownloadStatePolicy.resolve(DownloadManager.STATUS_FAILED, null))
        assertEquals(DownloadState.RUNNING, DownloadStatePolicy.resolve(DownloadManager.STATUS_RUNNING, null))
        assertEquals(DownloadState.PAUSED, DownloadStatePolicy.resolve(DownloadManager.STATUS_PAUSED, null))
    }

    @Test fun extractsBrowserShareLinksWithTitles() {
        assertEquals(
            "https://cdn.example/video.mp4?token=abc",
            SharedVideoLink.extract("My movie\\nhttps://cdn.example/video.mp4?token=abc")
        )
        assertEquals(
            "https://www.youtube.com/watch?v=abc",
            SharedVideoLink.extract("Watch this! https://www.youtube.com/watch?v=abc.")
        )
        assertEquals(null, SharedVideoLink.extract("This has no link"))
        assertEquals(null, SharedVideoLink.extract("javascript:alert(1)"))
    }

    @Test fun pageLinksAreBlockedByExactDomainAndNotSubstrings() {
        assertTrue(PageLinkSupport.unsupportedMessage("https://www.youtube.com/watch?v=1")!!.contains("YouTube"))
        assertTrue(PageLinkSupport.unsupportedMessage("https://aniworld.to/anime/stream/test")!!.contains("Aniworld"))
        assertTrue(PageLinkSupport.unsupportedMessage("https://s.to/serie/stream/test")!!.contains("SerienStream"))
        assertEquals(null, PageLinkSupport.unsupportedMessage("https://youtube.com.evil.example/video.mp4"))
        assertEquals(null, PageLinkSupport.unsupportedMessage("https://cdn.example/video.mp4"))
    }

    @Test fun checksFileSignaturesBeforeAddingToOfflineLibrary() {
        val mp4 = File.createTempFile("video", ".mp4")
        val webm = File.createTempFile("video", ".webm")
        val html = File.createTempFile("video", ".mp4")
        try {
            mp4.writeBytes(byteArrayOf(0, 0, 0, 20, 102, 116, 121, 112, 105, 115, 111, 109))
            webm.writeBytes(byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte()) + "webm".toByteArray())
            html.writeText("<html>This is not a video</html>")
            assertEquals("mp4", MediaFileSniffer.detect(mp4))
            assertEquals("webm", MediaFileSniffer.detect(webm))
            assertEquals(null, MediaFileSniffer.detect(html))
        } finally {
            mp4.delete()
            webm.delete()
            html.delete()
        }
    }

    @Test fun onlyCompleteNonEmptyMp4AndWebmFilesCanBeIndexed() {
        assertTrue(LibraryPublicationPolicy.canIndex(true, 12L, "mp4"))
        assertTrue(LibraryPublicationPolicy.canIndex(true, 12L, "webm"))
        assertTrue(!LibraryPublicationPolicy.canIndex(false, 12L, "mp4"))
        assertTrue(!LibraryPublicationPolicy.canIndex(true, 0L, "mp4"))
        assertTrue(!LibraryPublicationPolicy.canIndex(true, 12L, "html"))
    }
}
