package dev.kevinrabbe.videoapp

import android.app.DownloadManager
import java.net.URI
import java.security.MessageDigest

object DownloadUrlValidator {
    fun validate(input: String): UrlValidation {
        val value = input.trim()
        if (value.isEmpty()) return UrlValidation.Invalid("Paste a video URL first.")
        if (value.length > 4_096) return UrlValidation.Invalid("That URL is too long.")
        if (value.any { it.isWhitespace() || it.isISOControl() }) {
            return UrlValidation.Invalid("The URL contains spaces or control characters.")
        }
        val uri = runCatching { URI(value) }.getOrNull()
            ?: return UrlValidation.Invalid("Enter a complete HTTP or HTTPS URL.")
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") {
            return UrlValidation.Invalid("Only HTTP and HTTPS links are supported.")
        }
        if (uri.host.isNullOrBlank() || uri.rawUserInfo != null) {
            return UrlValidation.Invalid("The URL must have a valid host and no embedded credentials.")
        }
        return UrlValidation.Valid(uri.toASCIIString())
    }
}

sealed interface UrlValidation {
    data class Valid(val url: String) : UrlValidation
    data class Invalid(val message: String) : UrlValidation
}

object DownloadFilePolicy {
    fun extension(mimeType: String?, url: String): String? {
        val mime = mimeType?.substringBefore(';')?.trim()?.lowercase()
        val fromMime = when (mime) {
            "video/mp4" -> "mp4"
            "video/webm" -> "webm"
            else -> null
        }
        if (fromMime != null) return fromMime
        if (mime != null && mime != "application/octet-stream") return null
        val path = runCatching { URI(url).path.orEmpty() }.getOrDefault("")
        return when (path.substringAfterLast('.', "").lowercase()) {
            "mp4" -> "mp4"
            "webm" -> "webm"
            else -> null
        }
    }

    fun title(url: String): String {
        val segment = runCatching { URI(url).path.orEmpty().substringAfterLast('/') }.getOrDefault("")
        val decoded = runCatching { java.net.URLDecoder.decode(segment, Charsets.UTF_8.name()) }
            .getOrDefault(segment)
        val withoutExtension = decoded.substringBeforeLast('.', decoded)
        val safe = withoutExtension.filterNot { it.isISOControl() || it == '/' || it == '\\' }
            .trim().take(200)
        return safe.ifBlank { "Downloaded video" }
    }
}

/** Stable exact-link duplicate key without keeping a signed source URL in the library index forever. */
object DownloadUrlIdentity {
    fun key(url: String): String = MessageDigest.getInstance("SHA-256").digest(url.toByteArray(Charsets.UTF_8))
        .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
}

enum class DownloadState { QUEUED, RUNNING, PAUSED, COMPLETE, FAILED }

object DownloadStatePolicy {
    /** A missing system row or saved error survives process restarts as a retryable failure. */
    fun resolve(systemStatus: Int?, savedFailure: String?): DownloadState {
        if (!savedFailure.isNullOrBlank() || systemStatus == null || systemStatus == DownloadManager.STATUS_FAILED) {
            return DownloadState.FAILED
        }
        return when (systemStatus) {
            DownloadManager.STATUS_PENDING -> DownloadState.QUEUED
            DownloadManager.STATUS_RUNNING -> DownloadState.RUNNING
            DownloadManager.STATUS_PAUSED -> DownloadState.PAUSED
            DownloadManager.STATUS_SUCCESSFUL -> DownloadState.COMPLETE
            else -> DownloadState.QUEUED
        }
    }
}

object LibraryPublicationPolicy {
    fun canIndex(fileExists: Boolean, byteLength: Long, extension: String): Boolean =
        fileExists && byteLength > 0L && (extension == "mp4" || extension == "webm")
}

/** Text shares from browsers may include a human title before the actual link. */
object SharedVideoLink {
    private val urlPattern = Regex("""https?://[^\s<>"']+""", RegexOption.IGNORE_CASE)

    fun extract(text: String): String? =
        urlPattern.findAll(text).mapNotNull { match ->
            val candidate = match.value.trimEnd('.', ',', ';', ')', ']', '}', '!', '?')
            (DownloadUrlValidator.validate(candidate) as? UrlValidation.Valid)?.url
        }.firstOrNull()
}

/** Page links need an extractor; don't enqueue HTML as if it were a video. */
object PageLinkSupport {
    fun unsupportedMessage(url: String): String? {
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        val host = uri.host?.lowercase()?.trimEnd('.') ?: return null
        fun matches(domain: String) = host == domain || host.endsWith(".$domain")
        val site = when {
            matches("youtube.com") || matches("youtu.be") || matches("youtube-nocookie.com") -> "YouTube"
            matches("aniworld.to") -> "Aniworld"
            matches("s.to") || matches("serienstream.to") -> "SerienStream"
            else -> null
        } ?: return null
        return "$site page links aren't supported yet. This build can save direct MP4/WebM files, not website pages."
    }
}
