# Offline Video (Android)

An **offline-first personal Android video library**, written in Kotlin with Media3/ExoPlayer. No ads, accounts, analytics, embedded browser or custom brightness/volume controls.

## Development control

[PROJECT_CONTROL.md](docs/PROJECT_CONTROL.md) is the authoritative current goal, acceptance criteria and remaining tasks. [AGENTS.md](AGENTS.md) defines the division between management and implementation. Historical documentation is reference only.

## Working features

- Import local video files into app-owned persistent storage.
- Paste a URL or share text containing a link from a normal Android browser.
- Download direct MP4/WebM files through Android DownloadManager, including background completion and retry. A downloaded error page does not enter the playable library.
- Resolve public PeerTube, Internet Archive, media.ccc.de and Wikimedia Commons file pages into available progressive MP4/WebM quality choices; the app asks the existing download queue to fetch only after the user picks a variant.
- Open **Video sites and support** to see a list of ten sources and their current support status.
- New downloads default to **unmetered connections only** (usually Wi-Fi). Users can explicitly permit metered mobile data; each download retains its setting for retries.
- Downloads wait in a persistent ordered queue. Choose a limit of 1–3 simultaneous transfers (default 2), move waiting items, cancel or retry them, and prevent repeat downloads already queued or saved.
- The library shows saved, incomplete and available storage; each video shows its size. **More → Export video…** copies a video through Android's file picker and keeps the offline copy.
- Open the app without a network connection; watch saved videos with Media3, playback-position resume and Picture-in-Picture.
- Manual landscape button, rename/delete, series groups, season/episode labels, filename suggestions, library search and sorting, watched/in-progress filters, Continue Watching, and locally cached thumbnails.
- Playback options include external SRT/VTT subtitles, embedded audio/subtitle track selection, speed control, configurable double-tap seeking, a sleep timer and next-episode playback.
- Batch-add up to 50 direct media or supported video-page links with per-item quality review, explicit confirmation and optional series/episode metadata. Batch mode skips duplicates and follows the same concurrency/network preferences as the queue; queue-wide progress survives restart.
- Optional watched-video cleanup defaults off. Choose 7/30/90 days and protect any video from cleanup individually.
- Saved local video files are not treated as temporary cache. They remain until explicit deletion, enabled watched-video cleanup, clearing app data or uninstall.

**Source verification:** Wikimedia Commons was verified with a CC BY 2.0 original WebM, licence/creator metadata and audio/video checks. media.ccc.de was verified with a permitted CC BY 4.0 page and small MP4 quality in [live workflow run #22](https://github.com/KevinRabbe/video-app/actions/runs/48837779206). Internet Archive page sharing, title and quality selection, download, combined audio/video, offline playback with no validated network, resume, and PiP passed in [Android emulator run #14](https://github.com/KevinRabbe/video-app/actions/runs/48704490695). PeerTube has parser tests but still needs a live-instance end-to-end check. Physical-phone behavior is unverified.

**Batch limitation:** Batch mode accepts pasted direct and supported page links; website adapters do not currently enumerate series episodes.

**Not implemented:** YouTube, AniWorld and SerienStream page extraction. Their page links remain unsupported; use official offline features where available. The ten-entry source view shows which page adapters are implemented or still under evaluation. No DRM/access bypass exists.

## Build and verification

Requires JDK 17, Android SDK 36 and the checked-in Gradle 8.13 wrapper:

```bash
./gradlew :app:testDebugUnitTest :app:assembleDebug
```

GitHub Actions runs JVM tests, assembles APKs, and runs an Android 15 emulator test suite using local permitted video fixtures. See the draft pull request for per-commit results; emulator validation does **not** substitute for real-phone testing.

- [Implementation, recovery and device QA](docs/IMPLEMENTATION.md)
- [Streaming-page adapter research](docs/SOURCE_ADAPTERS.md)
- [Safe phone installation and stable signing](docs/INSTALLATION.md)
- [Project collaboration rules](AGENTS.md)

## Important: keeping downloaded videos across app updates

APK updates must use a compatible signing certificate. Debug APKs built by fresh CI runners may not share the same debug key and therefore should **not** be relied upon for updating an existing installation with valuable offline videos. A separate opt-in personal-release workflow accepts a privately stored stable signing key; **no signing key is committed to this repository**. Read [docs/INSTALLATION.md](docs/INSTALLATION.md) before installing the app on your main phone.

The automated test candidate is ready for owner phone acceptance: [build #169](https://github.com/KevinRabbe/video-app/actions/runs/48958252397), [38/38 emulator tests](https://github.com/KevinRabbe/video-app/actions/runs/48958252479). Physical-device checks and the original requested sources remain unresolved. Draft PR #2 should not be merged without explicit instruction.
