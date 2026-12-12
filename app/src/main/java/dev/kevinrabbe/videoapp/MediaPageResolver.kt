package dev.kevinrabbe.videoapp

import android.text.Html
import org.json.JSONObject
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder

data class MediaVariant(
    val url: String,
    val label: String,
    val resolution: Int,
    val sizeBytes: Long?
)

data class ResolvedMediaPage(
    val title: String,
    val source: String,
    val rightsNote: String,
    val variants: List<MediaVariant>
)

sealed interface MediaPageResolution {
    data class Found(val media: ResolvedMediaPage) : MediaPageResolution
    data class Unsupported(val message: String) : MediaPageResolution
    data class Failed(val message: String) : MediaPageResolution
}

interface MediaPageLinkResolver {
    fun isKnownPage(url: String): Boolean
    fun resolve(url: String): MediaPageResolution
}

data class VideoSite(val name: String, val status: String)

/** Small, honest picker list; unsupported page extractors remain visibly marked as such. */
object VideoSiteCatalog {
    val sites = listOf(
        VideoSite("PeerTube", "Page resolver implemented; live-instance verification is pending."),
        VideoSite("Internet Archive", "End-to-end verified with a permitted CC BY 3.0 item; check item rights."),
        VideoSite("Direct MP4/WebM links", "Supported."),
        VideoSite("Wikimedia Commons", "Verified with a permitted video file; check the file-page licence and attribution."),
        VideoSite("media.ccc.de", "Verified with a permitted CC BY 4.0 video; check the event licence."),
        VideoSite("NASA video", "Direct downloads only; page-link support is not integrated."),
        VideoSite("Vimeo", "Use an official download option when available; page links are not supported."),
        VideoSite("YouTube", "Page links are not supported; use YouTube's own offline feature."),
        VideoSite("Aniworld", "Not supported."),
        VideoSite("SerienStream (S.to)", "Not supported.")
    )
}

/** Resolves only documented public metadata APIs. It never follows a page's player or embeds. */
class MediaPageResolver(
    private val fetchJson: (String) -> JSONObject = ::getJson
) : MediaPageLinkResolver {
    override fun isKnownPage(url: String): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        val host = uri.host?.lowercase()?.trimEnd('.') ?: return false
        val path = uri.path.orEmpty()
        return (isArchiveHost(host) && path.startsWith("/details/")) ||
            peerTubeVideoId(path) != null ||
            (isMediaCccHost(host) && mediaCccSlug(path) != null) ||
            (isCommonsHost(host) && commonsFileTitle(path) != null)
    }

    override fun resolve(url: String): MediaPageResolution {
        val uri = runCatching { URI(url) }.getOrNull()
            ?: return MediaPageResolution.Failed("Enter a valid website URL.")
        val host = uri.host?.lowercase()?.trimEnd('.')
            ?: return MediaPageResolution.Failed("The link has no valid host.")
        return when {
            isArchiveHost(host) -> resolveArchive(uri)
            isCommonsHost(host) && commonsFileTitle(uri.path.orEmpty()) != null -> resolveCommons(uri)
            isMediaCccHost(host) && mediaCccSlug(uri.path.orEmpty()) != null -> resolveMediaCcc(uri)
            peerTubeVideoId(uri.path.orEmpty()) != null -> resolvePeerTube(uri)
            else -> MediaPageResolution.Unsupported("This page has no supported video download options yet.")
        }
    }

    private fun resolvePeerTube(page: URI): MediaPageResolution {
        val match = peerTubeVideoId(page.path.orEmpty())
            ?: return MediaPageResolution.Unsupported("Paste a PeerTube video page link.")
        val apiUrl = page.resolve("${match.first}/api/v1/videos/${encodePathPart(match.second)}")
        return try {
            val data = fetchJson(apiUrl.toASCIIString())
            if (!data.optBoolean("downloadEnabled", false)) {
                return MediaPageResolution.Unsupported("This PeerTube video or instance does not allow downloads.")
            }
            val files = buildList {
                data.optJSONArray("files")?.let { directFiles ->
                    for (i in 0 until directFiles.length()) directFiles.optJSONObject(i)?.let(::add)
                }
                data.optJSONArray("streamingPlaylists")?.let { playlists ->
                    for (i in 0 until playlists.length()) {
                        playlists.optJSONObject(i)?.optJSONArray("files")?.let { playlistFiles ->
                            for (i in 0 until playlistFiles.length()) playlistFiles.optJSONObject(i)?.let(::add)
                        }
                    }
                }
            }
            if (files.isEmpty()) {
                return MediaPageResolution.Unsupported("This PeerTube instance does not list downloadable files.")
            }
            val variants = buildList {
                for (file in files) {
                    val resolution = file.optJSONObject("resolution")
                    val height = resolution?.optInt("id", 0)?.takeIf { it > 0 } ?: file.optInt("height", 0)
                    // Only offer ready-to-play progressive files; never create a broken video-only save.
                    if (height <= 0 || !file.optBoolean("hasVideo", false) || !file.optBoolean("hasAudio", false)) continue
                    val fileUrl = file.optString("fileDownloadUrl").ifBlank { file.optString("fileUrl") }
                    val validUrl = (DownloadUrlValidator.validate(fileUrl) as? UrlValidation.Valid)?.url ?: continue
                    val extension = DownloadFilePolicy.extension(null, validUrl) ?: continue
                    val size = file.optLong("size", -1L).takeIf { it > 0L }
                    val quality = resolution?.optString("label").orEmpty().ifBlank { "${height}p" }
                    val label = "$quality · ${extension.uppercase()}"
                    add(MediaVariant(validUrl, label, height, size))
                }
            }.distinctBy { it.url }.sortedWith(compareByDescending<MediaVariant> { it.resolution }.thenBy { it.label })
            if (variants.isEmpty()) {
                MediaPageResolution.Unsupported("This PeerTube video has no listed progressive MP4/WebM file with both video and audio.")
            } else {
                MediaPageResolution.Found(
                    ResolvedMediaPage(
                        title = data.optString("name").ifBlank { "PeerTube video" }.take(200),
                        source = "PeerTube · ${page.host}",
                        rightsNote = "Check the video's licence and the instance rules before saving. The API licence id is ${data.opt("licence") ?: "unknown"}.",
                        variants = variants
                    )
                )
            }
        } catch (error: Exception) {
            MediaPageResolution.Failed(explain(error))
        }
    }

    private fun resolveCommons(page: URI): MediaPageResolution {
        val fileTitle = commonsFileTitle(page.path.orEmpty())
            ?: return MediaPageResolution.Unsupported("Paste a Wikimedia Commons video file page link.")
        val endpoint = "https://commons.wikimedia.org/w/api.php?action=query&prop=imageinfo" +
            "&format=json&formatversion=2&iiprop=url%7Csize%7Cmime%7Cextmetadata&titles=" + encodePathPart(fileTitle)
        return try {
            val data = fetchJson(endpoint)
            val pages = data.optJSONObject("query")?.optJSONArray("pages")
                ?: return MediaPageResolution.Unsupported("Wikimedia Commons returned no file metadata.")
            val pageInfo = pages.optJSONObject(0)
                ?: return MediaPageResolution.Unsupported("That Wikimedia Commons file was not found.")
            val image = pageInfo.optJSONArray("imageinfo")?.optJSONObject(0)
                ?: return MediaPageResolution.Unsupported("That Wikimedia Commons page has no downloadable file.")
            val mime = image.optString("mime").substringBefore(';').trim().lowercase()
            if (mime !in setOf("video/mp4", "video/webm")) {
                return MediaPageResolution.Unsupported("Only progressive MP4 and WebM files are supported from Wikimedia Commons.")
            }
            val rawUrl = image.optString("url")
            val validUrl = (DownloadUrlValidator.validate(rawUrl) as? UrlValidation.Valid)?.url
                ?: return MediaPageResolution.Unsupported("Wikimedia Commons did not provide a valid file URL.")
            val downloadHost = runCatching { URI(validUrl).host?.lowercase() }.getOrNull()
            if (downloadHost != "upload.wikimedia.org") {
                return MediaPageResolution.Unsupported("The file URL is not hosted by Wikimedia Commons.")
            }
            val metadata = image.optJSONObject("extmetadata") ?: JSONObject()
            val license = metadata.optJSONObject("LicenseShortName")?.optString("value").orEmpty().let(::plainMetadata)
            if (license.isBlank()) {
                return MediaPageResolution.Unsupported("This file page has no machine-readable licence. Check it manually before using a direct file link.")
            }
            val licenseUrl = metadata.optJSONObject("LicenseUrl")?.optString("value").orEmpty().let(::plainMetadata)
            val artist = metadata.optJSONObject("Artist")?.optString("value").orEmpty().let(::plainMetadata)
            val credit = listOfNotNull(license.takeIf { it.isNotBlank() }, artist.takeIf { it.isNotBlank() })
                .joinToString(" · ")
            val rightsNote = buildString {
                append("Licence and attribution: ").append(credit).append(".")
                if (licenseUrl.isNotBlank()) append(" Licence details: ").append(licenseUrl)
            }.take(600)
            val extension = DownloadFilePolicy.extension(mime, validUrl)
                ?: return MediaPageResolution.Unsupported("That Commons file is not a supported MP4 or WebM.")
            val height = image.optInt("height", 0).coerceAtLeast(0)
            val quality = if (height > 0) "${height}p" else extension.uppercase()
            val title = pageInfo.optString("title").removePrefix("File:").substringBeforeLast('.').replace('_', ' ').take(200)
            MediaPageResolution.Found(
                ResolvedMediaPage(
                    title = title.ifBlank { "Wikimedia Commons video" },
                    source = "Wikimedia Commons",
                    rightsNote = rightsNote,
                    variants = listOf(MediaVariant(
                        validUrl, "$quality · ${extension.uppercase()}", height, image.optLong("size", -1L).takeIf { it > 0L }
                    ))
                )
            )
        } catch (error: Exception) {
            MediaPageResolution.Failed(explain(error))
        }
    }

    private fun commonsFileTitle(path: String): String? {
        val title = path.substringAfter("/wiki/", "").takeIf { it.isNotBlank() } ?: return null
        val prefix = title.substringBefore(':', "")
        if (!prefix.equals("File", ignoreCase = true) && !prefix.equals("Image", ignoreCase = true)) return null
        val name = title.substringAfter(':', "").trim()
        if (name.isBlank()) return null
        return "File:$name"
    }

    private fun isCommonsHost(host: String) = host == "commons.wikimedia.org"

    private fun plainMetadata(value: String): String =
        Html.fromHtml(value, Html.FROM_HTML_MODE_LEGACY).toString().replace(Regex("\\s+"), " ").trim().take(300)

    private fun resolveMediaCcc(page: URI): MediaPageResolution {
        val slug = mediaCccSlug(page.path.orEmpty())
            ?: return MediaPageResolution.Unsupported("Paste a media.ccc.de event page link.")
        val endpoint = "https://api.media.ccc.de/public/events/search?q=" + URLEncoder.encode(slug, "UTF-8")
        return try {
            val response = fetchJson(endpoint)
            val events = response.optJSONArray("events")
                ?: return MediaPageResolution.Unsupported("The media.ccc.de API did not return event listings.")
            val event = (0 until events.length()).asSequence()
                .mapNotNull(events::optJSONObject)
                .firstOrNull { candidate ->
                    candidate.optString("slug") == slug || candidate.optString("frontend_link")
                        .let { link -> runCatching { URI(link).path?.trimEnd('/')?.substringAfterLast('/') }.getOrNull() == slug }
                } ?: return MediaPageResolution.Unsupported("That event was not found in the media.ccc.de public catalogue.")
            val recordings = event.optJSONArray("recordings")
                ?: return MediaPageResolution.Unsupported("This media.ccc.de event has no downloadable recordings.")
            val variants = buildList {
                for (i in 0 until recordings.length()) {
                    val recording = recordings.optJSONObject(i) ?: continue
                    val mime = recording.optString("mime_type").substringBefore(';').trim().lowercase()
                    if (mime.isNotEmpty() && !mime.startsWith("video/")) continue
                    val rawUrl = recording.optString("recording_url")
                    val validUrl = (DownloadUrlValidator.validate(rawUrl) as? UrlValidation.Valid)?.url ?: continue
                    val downloadHost = runCatching { URI(validUrl).host?.lowercase() }.getOrNull()
                    if (!isMediaCccDownloadHost(downloadHost)) continue
                    val extension = DownloadFilePolicy.extension(mime, validUrl) ?: continue
                    if (extension !in setOf("mp4", "webm")) continue
                    val height = recording.optInt("height", 0).coerceAtLeast(0)
                    val quality = when {
                        height > 0 -> "${height}p"
                        recording.optString("label").isNotBlank() -> recording.optString("label").take(40)
                        recording.optString("folder").isNotBlank() -> recording.optString("folder").replace('-', ' ').take(40)
                        else -> "Video"
                    }
                    val sizeMb = recording.optLong("size", -1L).takeIf { it > 0L }
                    val sizeBytes = sizeMb?.let { it * 1024L * 1024L }
                    add(MediaVariant(validUrl, "$quality · ${extension.uppercase()}", height, sizeBytes))
                }
            }.distinctBy { it.url }
                .sortedWith(compareByDescending<MediaVariant> { it.resolution }.thenBy { it.label })
            if (variants.isEmpty()) {
                MediaPageResolution.Unsupported("This media.ccc.de event has no listed progressive MP4/WebM video recordings.")
            } else {
                MediaPageResolution.Found(
                    ResolvedMediaPage(
                        title = event.optString("title").ifBlank { slug }.take(200),
                        source = "media.ccc.de",
                        rightsNote = "Check the individual event page licence; ask the organizers if no licence is shown.",
                        variants = variants
                    )
                )
            }
        } catch (error: Exception) {
            MediaPageResolution.Failed(explain(error))
        }
    }

    private fun mediaCccSlug(path: String): String? {
        val segments = path.trim('/').split('/')
        return segments.getOrNull(1)?.takeIf {
            segments.size == 2 && segments.firstOrNull() == "v" && it.isNotBlank()
        }
    }

    private fun isMediaCccHost(host: String) = host == "media.ccc.de" || host == "app.media.ccc.de"

    private fun isMediaCccDownloadHost(host: String?): Boolean =
        host == "cdn.media.ccc.de" || host?.matches(Regex("cdn[0-9]+\\.media\\.ccc\\.de")) == true

    private fun resolveArchive(page: URI): MediaPageResolution {
        val identifier = page.path.orEmpty().removePrefix("/details/").substringBefore('/')
        if (identifier.isBlank()) return MediaPageResolution.Unsupported("Paste an Internet Archive item page link.")
        val endpoint = "https://archive.org/metadata/${encodePathPart(identifier)}"
        return try {
            val data = fetchJson(endpoint)
            val metadata = data.optJSONObject("metadata") ?: JSONObject()
            val files = data.optJSONArray("files")
                ?: return MediaPageResolution.Unsupported("This Internet Archive item has no downloadable files.")
            val variants = buildList {
                for (i in 0 until files.length()) {
                    val file = files.optJSONObject(i) ?: continue
                    val name = file.optString("name")
                    val extension = name.substringAfterLast('.', "").lowercase()
                    if (extension != "mp4" && extension != "webm") continue
                    val format = file.optString("format").ifBlank { extension.uppercase() }
                    val url = "https://archive.org/download/${encodePathPart(identifier)}/${encodePath(name)}"
                    val validUrl = (DownloadUrlValidator.validate(url) as? UrlValidation.Valid)?.url ?: continue
                    val size = file.optString("size").toLongOrNull()?.takeIf { it > 0L }
                    val resolution = Regex("(?:^|[^0-9])(\\d{3,4})p(?:[^0-9]|$)", RegexOption.IGNORE_CASE)
                        .find("$name $format")?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
                    val label = if (resolution > 0) "${resolution}p · $format" else format
                    add(MediaVariant(validUrl, label, resolution, size))
                }
            }.distinctBy { it.url }.sortedWith(compareByDescending<MediaVariant> { it.resolution }.thenBy { it.label })
            if (variants.isEmpty()) {
                MediaPageResolution.Unsupported("This Internet Archive item has no MP4/WebM video files.")
            } else {
                val rights = listOf("licenseurl", "rights").firstNotNullOfOrNull { key ->
                    metadata.optString(key).takeIf { it.isNotBlank() }?.take(300)
                } ?: "Check this item's rights statement on Internet Archive."
                MediaPageResolution.Found(
                    ResolvedMediaPage(
                        title = metadata.optString("title").ifBlank { identifier }.take(200),
                        source = "Internet Archive",
                        rightsNote = rights,
                        variants = variants
                    )
                )
            }
        } catch (error: Exception) {
            MediaPageResolution.Failed(explain(error))
        }
    }

    private fun peerTubeVideoId(path: String): Pair<String, String>? {
        val route = listOf("/videos/watch/", "/w/").firstNotNullOfOrNull { marker ->
            val start = path.indexOf(marker)
            if (start < 0) null else {
                val prefix = path.substring(0, start)
                val id = path.substring(start + marker.length).substringBefore('/')
                if (id.isBlank()) null else prefix to id
            }
        }
        return route
    }

    private fun isArchiveHost(host: String) = host == "archive.org" || host.endsWith(".archive.org")

    private fun explain(error: Exception): String = when (error) {
        is java.net.SocketTimeoutException -> "The source took too long to respond. Try again later."
        is java.net.UnknownHostException -> "Could not reach that source. Check the connection and try again."
        else -> error.message?.takeIf { it.isNotBlank() } ?: "Could not read video options from this page."
    }

    companion object {
        private const val MAX_METADATA_CHARS = 2_000_000

        private fun getJson(url: String): JSONObject {
            val connection = URL(url).openConnection() as HttpURLConnection
            connection.connectTimeout = 12_000
            connection.readTimeout = 18_000
            connection.instanceFollowRedirects = true
            connection.setRequestProperty("Accept", "application/json")
            val userAgent = if (url.startsWith("https://commons.wikimedia.org/w/api.php")) {
                "OfflineVideo/0.1 (https://github.com/KevinRabbe/video-app)"
            } else {
                "OfflineVideo/0.1 (personal Android app)"
            }
            connection.setRequestProperty("User-Agent", userAgent)
            try {
                val status = connection.responseCode
                if (status !in 200..299) throw IOException("The source returned HTTP $status.")
                val body = BufferedReader(InputStreamReader(connection.inputStream, Charsets.UTF_8)).use { reader ->
                    val result = StringBuilder()
                    val buffer = CharArray(8_192)
                    while (true) {
                        val read = reader.read(buffer)
                        if (read < 0) break
                        if (result.length + read > MAX_METADATA_CHARS) throw IOException("The source response was too large.")
                        result.append(buffer, 0, read)
                    }
                    result.toString()
                }
                return JSONObject(body)
            } finally {
                connection.disconnect()
            }
        }

        private fun encodePathPart(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

        private fun encodePath(value: String): String = value.split('/').joinToString("/") { encodePathPart(it) }
    }
}
