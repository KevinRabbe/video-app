package dev.kevinrabbe.videoapp

import android.app.DownloadManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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

    @Test fun onlyCompleteNonEmptyMp4AndWebmFilesCanBeIndexed() {
        assertTrue(LibraryPublicationPolicy.canIndex(true, 12L, "mp4"))
        assertTrue(LibraryPublicationPolicy.canIndex(true, 12L, "webm"))
        assertTrue(!LibraryPublicationPolicy.canIndex(false, 12L, "mp4"))
        assertTrue(!LibraryPublicationPolicy.canIndex(true, 0L, "mp4"))
        assertTrue(!LibraryPublicationPolicy.canIndex(true, 12L, "html"))
    }
}
