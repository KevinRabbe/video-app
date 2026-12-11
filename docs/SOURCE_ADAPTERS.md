# Website-link support: technical decision record

Last reviewed: 2026-12-11. This document records current behavior and remaining source research. Website resolution uses public metadata APIs only; see `MediaPageResolver.kt` and `MediaPageResolverInstrumentedTest.kt`.

## Constraints

Keep the native Kotlin/Media3 offline library stable even if an external streaming website changes. A copied page URL is not the same as a direct, downloadable MP4/WebM URL. No embedded browser, accounts, ads or required background cloud server. Any source adapter must gracefully fail without disabling access to previously saved files. Downloads must be explicitly initiated by the user for material they are permitted to save; do not bypass DRM, authentication or access restrictions.

## Implemented website links

### Wikimedia Commons

- The app requests the official MediaWiki Action API for the exact `File:` page, including file URL, size, MIME, height and extmetadata.
- It uses the official [MediaWiki Action API](https://www.mediawiki.org/wiki/API:Imageinfo) and its [machine-readable file metadata](https://commons.wikimedia.org/wiki/Commons:Machine-readable_data). It offers only the original progressive MP4/WebM file served by `upload.wikimedia.org`; files without machine-readable licence metadata are not offered.
- The quality row includes available resolution and size. The rights note includes the machine-readable licence and artist/creator when present. Check the file page for full attribution terms.
- Live Android smoke coverage uses `Video-1564524973.webm` (CC BY 2.0), downloads the original WebM, and verifies its audio and video tracks.

### media.ccc.de

- The app searches the official public event JSON API for the exact page slug and reads that event's recordings.
- It offers only direct CDN-hosted progressive MP4/WebM recordings, ordered by reported height, with sizes when supplied. Audio-only files and off-site URLs are excluded.
- The site offers direct file downloads, but each event has its own licence. The UI reminds the user to check the event page; ask organizers if no licence is shown.
- Live Android smoke coverage uses the 2-minute `vcfb26-110781-eroffnungsveranstaltung` event, whose page identifies CC BY 4.0, selects a small MP4 quality, downloads it through Android DownloadManager, and checks its audio/video tracks.

### PeerTube

- The app requires the instance API to explicitly report downloadEnabled=true before offering any files.
- The app requests the same instance's documented `/api/v1/videos/{id}` metadata endpoint for `/videos/watch/{id}` and `/w/{shortId}` pages.
- It offers only listed progressive MP4/WebM files whose API metadata says they contain both audio and video. Quality is sorted highest first; size is shown only when the instance provides it.
- HLS playlists, video-only files, and instances that omit the audio/video fields are not offered. This deliberately fails closed rather than queueing an unplayable file.
- The UI displays the instance and a reminder to check the licence. Verify the item's actual licence and permission before downloading.
- No extractor dependency, embedded browser, login, player scraping, or DRM/access-control bypass is used.

### Internet Archive

- The app requests the public `/metadata/{identifier}` API for `archive.org/details/{identifier}` links.
- It offers listed `.mp4` and `.webm` files, showing resolution when it is present in the file name/format, along with known file size and the item's licence/rights field where supplied.
- Check the individual item's rights statement and access terms before saving.

The normal emulator suite covers the API parsers. The opt-in `website-offline-smoke.yml` workflow verifies a permitted media.ccc.de CC BY 4.0 event and a real, CC BY 3.0 Internet Archive item to verify Android Share, extracted title and qualities, quality selection, Android DownloadManager, audio/video tracks, no validated Internet connection, offline playback, resume and PiP. [Run #14 passed](https://github.com/KevinRabbe/video-app/actions/runs/48704490695), so Internet Archive page links are end-to-end verified for that permitted item. Check each item's rights before saving; the workflow is not a blanket authorization for every Archive file. The app's source view lists ten entries and marks unimplemented or unverified sources clearly.

## Requested sources reviewed

### YouTube

YouTube's [Terms of Service](https://www.youtube.com/t/terms) permit access to and personal viewing of content, but restrict downloading except where specifically enabled by the service, with prior written permission, or where applicable law permits it. The terms also restrict automated access such as scraping. Do not add a page extractor or bypass these restrictions; use YouTube's official offline feature where available. A separately authorized owner's own upload could be handled as a direct file only when the owner has a permitted download URL.

### AniWorld

AniWorld's [support answer about downloads](https://aniworld.to/support/frage/wie-kann-ich-eine-anime-folge-herunterladen) says the site does not provide or support downloads. The link page points to external hosts, so there is no verified, permitted combined-media download interface to integrate. Keep AniWorld page links unsupported; do not extract third-party player streams.

### SerienStream (S.to)

S.to's [support answer](https://serienstream.to/faqs/3851-folgen-downloaden) says the site only links streams and offers no download support. Its [terms](https://serienstream.to/nutzungsbedingungen) prohibit automated scraping/actions on the website and reproducing content without express authorization. Keep S.to page links unsupported.

For all three sources, the project has not found an expressly authorized third-party page-download route that meets the owner's requirements. Unsupported status is deliberate and can change only if the rights holder/platform provides a permitted interface or test media with explicit download authorization.

## Options investigated

### A. NewPipeExtractor — reviewed but not used for the requested sources

Official repository: https://github.com/TeamNewPipe/NewPipeExtractor  
Official releases: https://github.com/TeamNewPipe/NewPipeExtractor/releases

- Current repository documentation lists support for YouTube, PeerTube, SoundCloud, Bandcamp and media.ccc.de. **It does not list Aniworld or SerienStream.**
- The latest release visible during this review is `v0.27.1` (2026-11-10).
- It is a standalone Java library, with no Python runtime requirement; likely a better fit for startup/size than bundling full yt-dlp. This is a hypothesis, **not an APK size measurement**.
- Its documentation requires Java 17 and `desugar_jdk_libs_nio` core library desugaring when `minSdk < 33` (our app uses minSdk 26).
- Distributed under GPL-3.0-or-later. If the app is distributed, license obligations must be reviewed before integration.
- Extraction may return multiple format variants, temporary signed URLs or separate audio/video streams. Our direct file queue cannot automatically mux video-only and audio-only tracks. Do not promise 1080p as a finished offline MP4 before a combined-stream path is demonstrated.
- The dependency is shipped via JitPack; pin a release and test build reproducibility before making it mandatory.

### B. yt-dlp-based adapter — broad coverage but significant native integration

Official project: https://github.com/yt-dlp/yt-dlp  
Official EJS requirements: https://github.com/yt-dlp/yt-dlp/wiki/EJS

- Current yt-dlp needs Python 3.11+; full YouTube handling also requires a supported JavaScript runtime and EJS scripts.
- The older youtubedl-android README still says it bundles Python 3.8, so do **not** simply add that old wrapper: https://github.com/yausername/youtubedl-android
- A maintained Android stack would need tested Python, JavaScript runtime, extractor updates, and usually media muxing. This adds packaging, ABI, security, and startup risks.
- Do not bundle this into our current player until the smaller native option is measured and rejected for a documented reason.

### C. Aniworld and SerienStream

Treat each as a separately researched source. A page URL may reference third-party player/host pages; individual hosts can have different downloadable formats, authentication and licensing restrictions. Never claim these sites are supported without permitted test media and documented tests per host. Do not implement DRM or access-control circumvention.

## Source boundary

Current supported flow:

`User supplied URL -> URL validation -> optional metadata resolver -> explicit playable/downloadable variant -> existing offline download queue -> local library -> Media3/PiP`

- Resolver results distinguish found media, unsupported pages, and temporary/other failures.
- Metadata extraction and network work occur away from the main/UI thread, without delaying offline startup.
- User reviews the resolved title, available quality and approximate size (only if known), then explicitly starts a download.
- Support only direct combined audio+video formats initially. Segmented HLS/DASH and audio/video muxing require a separate carefully tested download path.
- A source failure must never alter saved offline media or the playback database.
- Respect the existing unmetered-download preference and use the exact same persistent library for every adapter.
- Cache nothing that becomes a compulsory online dependency for playback.

## Historical validation gates

Current task priorities and source blocker decisions are managed in [PROJECT_CONTROL.md](PROJECT_CONTROL.md).

1. Verify a live PeerTube instance end-to-end with a permitted combined audio/video file. The smoke-test target is now PeerTube's project-linked demo video on its documented stable demo instance, but CI still could not resolve `peertube.cpy.re` in run #26; live PeerTube support remains unverified.
2. Verify an Internet Archive item without a combined file, transient metadata failures, retry, and host updates do not affect direct downloads or saved media.
3. Confirm the verified Archive flow on a physical phone when one is available.
4. Review the item's licence and source terms before each download. Never bypass DRM, login, or other access controls.

## Not implemented

- YouTube page downloads are not supported. Use YouTube's official offline feature where available; do not use an extractor to bypass platform restrictions.
- Aniworld and SerienStream remain unsupported. Do not scrape third-party players/hosts, authentication flows, or protected streams.
- Vimeo and NASA page URLs are not integrated. Direct MP4/WebM links remain supported regardless of host.
- NewPipeExtractor and yt-dlp were investigated as alternatives, not added. The compatibility, licensing, and maintenance considerations below remain relevant only if future work proposes one.

Any additional dependency or new source adapter still requires a separate compatibility and permitted-media review before it is exposed in the app.
