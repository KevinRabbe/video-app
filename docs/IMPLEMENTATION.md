# Implementation plan and acceptance criteria

## M1 — Offline playback foundation (source included)

- App launches into a local library without waiting on the network.
- SAF file-picker import copies a user-selected video into private, persistent files.
- Local videos play via Media3 with scrubbing and resume after closing/reopening.
- Home gesture while playing invokes Picture-in-Picture; a visible PiP button is available.
- Uses Android system brightness/volume; the app never writes them.
- Explicit delete with confirmation; no automatic deletion.
- Unit tests for resume checkpoint and CI debug APK build.

**Current validation:** The initial source build and unit test workflow passed on GitHub Actions on 2026-12-10 and produced a debug APK. Manual Android behavior, including PiP, still requires a device smoke test.

## M2 — User-supplied links and download manager (Codex target)

- Paste a URL (no embedded web browser). Accept Android ACTION_SEND text/plain.
- Validate http/https URLs with informative errors before any network call.
- For a direct, downloadable MP4/WebM URL: queue download in an Android-appropriate worker/service with progress, cancellation, retry and disk-space checks. Keep incomplete files hidden; atomic finalize.
- Explicit user action starts each download. No automatic scraping or downloading.
- Downloaded files are added to the same local library and remain playable offline even if the source disappears.
- Handle process death, connectivity loss and partial failures without corrupting library.
- Do not create a nonfunctional 'Save' control.

**Implementation notes:** Android Share pre-fills the URL field and still requires the user to press Save. Android DownloadManager owns the resumable network transfer and notification; the app stores its queue metadata across restarts. Completed files are checked for MP4/WebM content, copied into private persistent library storage through a `.part` file, then indexed. Incomplete files never appear in the library. Cancellation removes both the system transfer and staging file. Android retries transient interruptions; terminal failures offer Retry and Remove.

**Visible limitations:** Only direct HTTP/HTTPS MP4 and WebM files are supported. A page URL (including YouTube, Aniworld, or SerienStream) is not extracted and will fail the media-type check after the server response. Unknown-length downloads rely on Android's storage error reporting after the initial 16 MB free-space check. No download is started automatically from a shared link.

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

## Download smoke test

1. Paste a permitted direct MP4 URL and save. Confirm a visible notification and changing progress.
2. Share a direct WebM URL from a browser. Confirm it only fills the field; Save starts the transfer.
3. Cancel a running transfer and confirm its partial file never appears in the library.
4. Start another transfer, force-stop the app, reopen it, and confirm the system transfer is still visible and can finish.
5. Try an HTTP page URL and confirm it is rejected as unsupported after response validation; confirm it never becomes playable.
6. Retry a failed transfer. Confirm a successful file plays offline in airplane mode, resumes, supports PiP, and can be deleted.
7. Test a low-storage device and confirm Android's insufficient-space failure is actionable.

**Device evidence:** Not yet run in this workspace. Record Android version/device, URL type (use public/test media you are permitted to download), and results for both smoke-test sections before claiming on-device behavior.

## Build

JDK 17; Android SDK Platform 36; Gradle 8.13; AGP 8.13.2; Kotlin 2.2.21; Media3 1.11.1.

Use Android Studio or `gradle :app:testDebugUnitTest :app:assembleDebug`.
The GitHub Actions workflow builds without a checked-in Gradle wrapper binary; a conventional Gradle wrapper should be generated and checked in once via `gradle wrapper --gradle-version 8.13`.


## Post-handoff hardening (ChatGPT)

- Android Share accepts common browser `title + newline + URL` payloads instead of requiring a bare URL.
- Known YouTube, Aniworld and SerienStream page URLs are rejected immediately with an explicit unsupported-source message; they remain **not implemented**. Domain matching is boundary-safe.
- A completed download is checked against MP4/WebM file signatures before entering the library. HTML and incorrectly labeled downloads are rejected, including when a server sends a misleading extension.
- Tests cover shared-link extraction, domain detection, and actual media signatures.
- Note: the signature check is a minimum format check, not a complete decoder/DRM compatibility guarantee.

## Fast completion and recovery

- Successful downloads are now finalized by renaming the staged file into persistent **app-specific external files** on the same storage volume. This avoids copying hundreds of megabytes to the internal app directory when the user next opens the app.
- A crash after the rename but before index publication is recoverable: the completed file is re-detected and indexed on the next launch.
- Existing internal-library downloads remain readable via a backwards-compatible lookup.
- App-specific external files persist until delete, clear-data, or uninstall; they are not Android's temporary cache.
- Validate a large (>1 GB) download on a physical Android device after force-stopping the app during transfer and during completion; this is still unverified.
