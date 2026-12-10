# Website-link support: technical decision record

Last reviewed: 2026-12-11. **This is research only; none of these site adapters is implemented or verified in the APK.**

## Constraints

Keep the native Kotlin/Media3 offline library stable even if an external streaming website changes. A copied page URL is not the same as a direct, downloadable MP4/WebM URL. No embedded browser, accounts, ads or required background cloud server. Any source adapter must gracefully fail without disabling access to previously saved files. Downloads must be explicitly initiated by the user for material they are permitted to save; do not bypass DRM, authentication or access restrictions.

## Options investigated

### A. NewPipeExtractor — best lightweight candidate for a controlled spike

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

## Proposed separation

Introduce a source-resolution boundary **only when working functionality is ready**:

`User supplied URL -> URL validation -> optional source adapter -> explicit playable/downloadable variant -> existing offline download queue -> local library -> Media3/PiP`

- Adapter result must distinguish `Unsupported`, `PermissionRequired`, `TemporaryFailure`, and `AvailableVariants`.
- Metadata extraction and network work occur away from the main/UI thread, without delaying offline startup.
- User reviews the resolved title, available quality and approximate size (only if known), then explicitly starts a download.
- Support only direct combined audio+video formats initially. Segmented HLS/DASH and audio/video muxing require a separate carefully tested download path.
- A source failure must never alter saved offline media or the playback database.
- Respect the existing unmetered-download preference and use the exact same persistent library for every adapter.
- Cache nothing that becomes a compulsory online dependency for playback.

## Exit criteria for the first supported source

1. Confirm dependency license, available API, minimum Android version and APK-size delta.
2. Build a separately testable adapter against authorized/public test media.
3. Prove it returns a downloadable **combined** stream, with a robust unsupported/error path.
4. Save the stream offline; kill the network; reopen it in Media3 and PiP with resume.
5. Verify failure/retry cases and host updates cannot break the base direct-file player.
6. Review platform terms, access rights and any redistribution obligations before shipping.

This decision record does **not** authorize adding a new dependency or enabling an untested download button.
