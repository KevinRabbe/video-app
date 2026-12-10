# Implementation plan and acceptance criteria

## M1 — Offline playback foundation (source included)

- App launches into a local library without waiting on the network.
- SAF file-picker import copies a user-selected video into private, persistent files.
- Local videos play via Media3 with scrubbing and resume after closing/reopening.
- Home gesture while playing invokes Picture-in-Picture; a visible PiP button is available.
- Uses Android system brightness/volume; the app never writes them.
- Explicit delete with confirmation; no automatic deletion.
- Unit tests for resume checkpoint and CI debug APK build.

**Current validation:** Code committed; actual Android compilation and on-device behavior must be confirmed by GitHub Actions and manual smoke tests. No APK is claimed working until that evidence exists.

## M2 — User-supplied links and download manager (Codex target)

- Paste a URL (no embedded web browser). Accept Android ACTION_SEND text/plain.
- Validate http/https URLs with informative errors before any network call.
- For a direct, downloadable MP4/WebM URL: queue download in an Android-appropriate worker/service with progress, cancellation, retry and disk-space checks. Keep incomplete files hidden; atomic finalize.
- Explicit user action starts each download. No automatic scraping or downloading.
- Downloaded files are added to the same local library and remain playable offline even if the source disappears.
- Handle process death, connectivity loss and partial failures without corrupting library.
- Do not create a nonfunctional 'Save' control.

## M3 — Site compatibility and optional UX refinements

- Research legal, permitted source compatibility before adding extractors. YouTube / Aniworld / SerienStream are desired sources but not currently supported.
- Site URLs typically identify pages, not direct downloadable media; test each host separately.
- Honor DRM, licensing, and platform access restrictions. Do not promise arbitrary site support.
- Video quality selection where sources expose it; no hidden network on playback.
- Consider a user-enabled 'remove watched' preference only after robust progress persistence.

## Device smoke test

1. Install debug APK on Android 8+ phone and enable airplane mode.
2. Import an MP4 from the Files picker. Kill and reopen app: item must persist.
3. Start video, seek to 1 minute, close, reopen: resumes near 1 minute.
4. Swipe Home during playback: video continues in PiP; return to fullscreen.
5. Exit PiP, reopen app; verify position was saved.
6. Confirm system auto brightness and hardware volume behave normally.
7. Delete video, confirm it disappears and frees app storage.
8. Kill app and repeat: no startup network and no cloud dependency.

## Build

JDK 17; Android SDK Platform 36; Gradle 8.13; AGP 8.13.2; Kotlin 2.2.21; Media3 1.11.1.

Use Android Studio or `gradle :app:testDebugUnitTest :app:assembleDebug`.
The GitHub Actions workflow builds without a checked-in Gradle wrapper binary; a conventional Gradle wrapper should be generated and checked in once via `gradle wrapper --gradle-version 8.13`.

