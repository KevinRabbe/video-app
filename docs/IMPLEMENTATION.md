# Implementation history and verification evidence

**Management note (2026-12-11):** This document preserves historical implementation and verification records. The authoritative current work queue and acceptance criteria are in [PROJECT_CONTROL.md](PROJECT_CONTROL.md); earlier milestone instructions are superseded.

## M1 — Offline playback foundation (source included)

- App launches into a local library without waiting on the network.
- SAF file-picker import copies a user-selected video into private, persistent files.
- Local videos play via Media3 with scrubbing and resume after closing/reopening.
- Home gesture while playing invokes Picture-in-Picture; a visible PiP button is available.
- Uses Android system brightness/volume; the app never writes them.
- Explicit delete with confirmation; no automatic deletion.
- Unit tests for resume checkpoint and CI debug APK build.

**Current validation:** Android 15 emulator regressions and the permitted Internet Archive share-to-offline-playback flow pass; see the verified run links under Website adapter research. Physical-phone behavior remains unverified.

## M2 — User-supplied links and download manager (implemented)

- Paste a URL (no embedded web browser). Accept Android ACTION_SEND text/plain.
- Validate http/https URLs with informative errors before any network call.
- For a direct, downloadable MP4/WebM URL: queue download in an Android-appropriate worker/service with progress, cancellation, retry and disk-space checks. Keep incomplete files hidden; atomic finalize.
- Explicit user action starts each download. No automatic scraping or downloading.
- Downloaded files are added to the same local library and remain playable offline even if the source disappears.
- Handle process death, connectivity loss and partial failures without corrupting library.
- Do not create a nonfunctional 'Save' control.

**Implementation notes:** Android Share pre-fills the URL field and still requires the user to press Save. Android DownloadManager owns the resumable network transfer and notification; the app stores its queue metadata across restarts. Completed files are checked for MP4/WebM content, copied into private persistent library storage through a `.part` file, then indexed. Incomplete files never appear in the library. Cancellation removes both the system transfer and staging file. Android retries transient interruptions; terminal failures offer Retry and Remove.

**Visible limitations:** Direct HTTP/HTTPS MP4 and WebM files are supported. Internet Archive, PeerTube, media.ccc.de and Wikimedia Commons page URLs can resolve through public metadata APIs and offer listed progressive MP4/WebM files to the same download queue. Internet Archive, media.ccc.de and Commons have passed end-to-end checks with permitted items; PeerTube still needs live-instance verification. YouTube, Aniworld and SerienStream page links remain unsupported and are rejected before transfer. Unknown-length downloads rely on Android's storage error reporting after the initial 16 MB free-space check. No download is started automatically from a shared link.

## M3 — Site compatibility and optional UX refinements

- Research legal, permitted source compatibility before adding extractors. Wikimedia Commons, Internet Archive and media.ccc.de are verified end-to-end for permitted items. PeerTube has parser/API coverage but still needs a live end-to-end test. YouTube / Aniworld / SerienStream remain unsupported.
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

**Device evidence (2026-12-10):** Android 15 (API 35) emulator run #5 completed all **7 instrumented tests**, with zero failures and zero skips (https://github.com/KevinRabbe/video-app/actions/runs/48649643120). These cover local MP4 playback/resume, PiP, browser sharing, landscape rotation, system-brightness preservation, a real localhost HTTP MP4 download and fake-MP4 rejection. This does **not** substitute for tests on a real phone or against permitted external hosts.

**Startup measurement:** Run #5's instrumentation succeeded, but its post-test `am start -W` reported a missing activity because the instrumentation runner had uninstalled the app. The CI workflow now explicitly reinstalls the APK after tests and requires `Status: ok` and a numeric `TotalTime`. Do not report a startup figure until that corrected workflow passes.

## Build

JDK 17; Android SDK Platform 36; Gradle 8.13; AGP 8.13.2; Kotlin 2.2.21; Media3 1.11.1.

Use Android Studio or `gradle :app:testDebugUnitTest :app:assembleDebug`.
The Gradle 8.13 wrapper is checked in and used by GitHub Actions. Run `./gradlew :app:testDebugUnitTest :app:assembleDebug` on macOS/Linux, or `gradlew.bat :app:testDebugUnitTest :app:assembleDebug` on Windows.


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

## Background download completion

- A manifest-registered `DownloadCompleteReceiver` finalizes the requesting app's DownloadManager transfers when Android delivers the completion broadcast. Files are promoted to persistent app-owned storage and indexed without waiting for MainActivity to reopen. The user must still initiate every download.
- Receiver work is off the main thread via `goAsync()`; it only validates and moves already downloaded bytes. On resumed app startup, the existing polling/finalization path remains a safety net when a device restricts background broadcasts.
- DownloadQueue now shares a process-wide lock for queue metadata writes across the Activity and receiver instances. The library already synchronizes its index across instances.
- Instrumented DownloadManager test now verifies that an MP4 appears in the offline library automatically after system completion, without manually calling `publishCompleted`. Confirm actual behavior in the next emulator run before claiming success.

## Android 15 receiver fix

- Emulator run #8 (2026-12-10) exposed a real regression: the manifest receiver did **not** receive the DownloadManager completion broadcast with `android:exported="false"`. Its background-publication assertion failed, while other instrumentation tests completed.
- The receiver is now exported so Android's separately-UID DownloadProvider can deliver the broadcast. The handler is intentionally defensive: it acts **only** on an existing queue download ID and re-queries Android DownloadManager for `STATUS_SUCCESSFUL`, checks file bytes/MIME, and publishes only a file staged under the app-owned directory. A forged broadcast cannot create or authorize a new download.
- MainActivity polls only metadata and updates the library when video IDs change, so the finished file appears in an already-open library without redrawing rows on every poll.
- The follow-up Android 15 emulator [run #9](https://github.com/KevinRabbe/video-app/actions/runs/48657836179) passed the background-publication tests, including the receiver path.

## Wi-Fi-only download protection

- New direct downloads default to **Wi-Fi-only** to avoid accidental cellular data charges. Users can uncheck the setting explicitly on the main screen before saving a URL.
- The choice is persisted using Android SharedPreferences; it applies to **newly queued** downloads and does not retroactively alter active transfers.
- DownloadManager handles network restrictions natively via `setAllowedOverMetered(!wifiOnly)`; roaming stays disallowed regardless of this preference.
- The network preference is saved per download record and carried through manual retries. Legacy queue records without the field retain their original metered-allowed behavior, avoiding silent changes to existing transfers.
- Emulator localhost download tests explicitly permit metered networking because the emulator's network metering classification may differ from Wi-Fi on a physical phone.
- Run a real phone test toggling Wi-Fi off during a download, verifying no mobile-data transfer occurs when Wi-Fi-only is enabled.

## Repeatable offline startup profiling

Android emulator CI reinstalls the debug APK after instrumentation and then performs six `am start -W` launches under airplane mode, force-stopping the app before each launch. It captures the fresh-install first launch separately from five repeated cold-process launches, reporting the repeated median and maximum. The artifacts contain raw Android startup output and derived summaries. This measures Android's activity launch timing, **not** end-to-end video decoding or behavior on a physical device. No fixed latency threshold is imposed before an emulator baseline exists.

**Precision about Android network rules:** The UI says **unmetered connections only** rather than promising Wi-Fi transport specifically. Android DownloadManager's `setAllowedOverMetered(false)` blocks networks Android classifies as metered, including some Wi-Fi hotspots; an unmetered connection (usually home Wi-Fi) remains eligible. This distinction follows the Android API contract. It is not a custom cellular-vs-Wi-Fi network monitor.

## Battery-conscious download polling

- While MainActivity is visible, the app checks download progress every 1.5 seconds only when a queued, running, paused or finishing transfer is present. With no active transfers it checks every 15 seconds, reducing repeated disk and DownloadManager queries.
- Polling stops when the activity is paused and restarts immediately on resume. Failed downloads remain visible and manual Retry immediately refreshes the UI.
- The system DownloadManager and completion receiver continue to work independently of whether MainActivity is foregrounded. This optimization does not throttle actual network transfers.

## Website adapter research

The media.ccc.de adapter uses the public `api.media.ccc.de/public/events/search` endpoint and offers only exact event matches with direct CDN MP4/WebM progressive recordings. The event page carries the licence and the app prompts users to check it.

See [SOURCE_ADAPTERS.md](SOURCE_ADAPTERS.md) for current website-link behavior and the NewPipeExtractor versus yt-dlp research. PeerTube, Internet Archive, media.ccc.de and Wikimedia Commons pages resolve through public metadata APIs and offer listed progressive MP4/WebM qualities to the existing download queue. The media.ccc.de resolver requires an exact event match and direct CDN-hosted recording URL; its page-specific licence reminder leaves rights verification to the user. Commons resolution requires a machine-readable file licence and creator metadata when provided. API/parser instrumentation coverage is included. `website-offline-smoke.yml` passed on Android 15 emulator in [run #14](https://github.com/KevinRabbe/video-app/actions/runs/48704490695): the permitted CC BY Internet Archive sample was shared from a browser-style intent, resolved to a title and qualities, downloaded through DownloadManager, confirmed to contain audio and video, then played with no validated Internet network, resumed, and played in PiP. Build/APK [run #51](https://github.com/KevinRabbe/video-app/actions/runs/48703202542) and full 16-test regression emulator [run #28](https://github.com/KevinRabbe/video-app/actions/runs/48703202470) also passed. YouTube, Aniworld and SerienStream page extraction remain unsupported; PeerTube still needs live end-to-end verification.

## Startup CI correction, December 11

Emulator run #11 executed all 9 Android instrumentation tests with zero failures, but the workflow subsequently failed during the startup benchmark. The emulator-runner action executes script entries individually through `sh -c`, so an inline multiline `for` loop was split at its first line and produced an "expecting done" syntax error. The benchmark has been moved into `.github/scripts/offline-startup-benchmark.sh`, invoked as a single `bash` command, to support the loop and Python heredoc correctly. Re-run the workflow before reporting repeated launch timings.

## Asynchronous offline library load

- MainActivity renders a lightweight local shell and "Loading offline library…" placeholder immediately. It reads/parses `library.json` through the existing single-threaded executor, not the UI thread. Only view rendering happens on UI.
- Generation tokens drop outdated in-flight read results after subsequent refresh requests; returning from playback, rename, delete, receiver finalization, and local-file import still refresh through the same asynchronous path.
- Added an Android instrumentation test that stores a fixture MP4 before launching MainActivity and verifies its row appears without manually reopening the screen.
- The six-sample emulator baseline before this change was 6387 ms first-after-install, and 4039/4999/5115/5159/3788 ms (4999 ms median) for repeated process starts on Android API 35. Do **not** attribute a speedup to this change until a fresh benchmark has run. The emulator timings include Android framework/emulator overhead and are not physical-phone latency promises.

## Offline library mutation responsiveness

- Video rename and delete now execute their JSON index and filesystem work on the existing serialized executor rather than on the main/UI thread. This keeps the player/library screen responsive while storage is busy.
- After completion, MainActivity reports the result and schedules the same async library refresh. A failed delete leaves the visible row in place, rather than implying it was deleted.

## Configuration-change playback recovery

- PlaybackActivity saves its current position in Android's saved-instance-state Bundle as well as the persistent library checkpoint. This ensures a recreation doesn't depend on a concurrent JSON write having finished first.
- Added a device-test that seeks to 12 seconds, recreates the Activity and verifies the new Media3 player retains at least 11 seconds.
- Video bytes and persistent resume metadata continue to use the same local-only library regardless of configuration changes.

## Automatic Home-to-PiP verification

- Added an Android 12+ emulator test that plays a local file, sends the system Home key, requires automatic Picture-in-Picture entry and verifies the Media3 player remains playing. The existing explicit PiP-button test remains separate.
- Run against a device or emulator with system PiP enabled. A green build alone cannot verify the automatic transition; inspect the instrumentation result.

## Milestone 2 — download queue and storage management (verified December 11, 2026)

- The app keeps stable queue-entry IDs separate from Android DownloadManager IDs. Waiting entries and their order live in the atomic queue index; on process recreation, DownloadManager IDs are reattached and the scheduler fills available slots.
- The concurrent-download preference defaults to two and is limited to 1–3. Only the configured number of requests is submitted to DownloadManager at once; completion, failure or cancellation frees a slot for the next waiting item. Terminal DownloadManager failures now detach their system ID and remove the failed provider row while preserving the failed app queue entry for retry.
- A temporarily missing DownloadManager provider row conservatively retains its slot. The queue marks it lost only after eight consecutive checks. Per-download unmetered-network settings are applied when an item starts and survive retry.
- Waiting entries can be reordered. Cancel removes the app queue entry and partial file. Retry reuses the failed queue entry and its place. Duplicate source links are rejected while queued or downloading and after the downloaded source is saved in the library.
- The storage line totals indexed saved videos, staging `.part` files and available bytes on the download volume. Individual library rows include their file size. DownloadManager insufficient-space errors remain retryable and are displayed without deleting existing library files; the preflight check requires 16 MB available.
- **More → Export video…** opens Android's document picker. A successful export copies the original MP4/WebM bytes and leaves the private offline file intact. Cancelling before choosing a document is a no-op; provider-open and partial-write failures trigger best-effort deletion of the incomplete destination. The source video remains untouched.
- JVM coverage passes for queue ordering/slot selection, the free-space threshold, export cancellation, provider-open and partial-write failures, partial-output cleanup attempts, and export byte-copy/source preservation. Emulator coverage exercises queue persistence, duplicate rejection, local HTTP download and invalid-media rejection, retry, cancellation, reordering, concurrency and failure-slot release. The active download recovery test gates its local response so the assertion cannot race instant fixture completion.
- Code checkpoint [`1d8929b`](https://github.com/KevinRabbe/video-app/commit/1d8929b06598ede48fed53d4dbac1bb784f3da42) passed [Android build run #98](https://github.com/KevinRabbe/video-app/actions/runs/48832099559) (JVM tests, debug APK assembly and upload) and [Android emulator run #75](https://github.com/KevinRabbe/video-app/actions/runs/48832099466) (all 20 instrumented tests passed; 0 skipped, 0 failed). The installable `video-app-debug-apk` artifact is available from the build run.
- The APK is a debug-signed test build (not a stable owner-signed release). Automated coverage exercises the export helper and safe failure cleanup; driving Android's actual SAF picker on a physical phone remains a manual verification item.
## Milestone 3 — library and series organization (verified December 11, 2026)

- Series groups can be created, renamed and removed. Removing a group only unassigns its videos; it does not delete media bytes.
- Existing `library.json` videos remain readable: series, season, episode, watched and added-at fields are optional during migration. Episode and watch metadata can be corrected manually.
- Filename suggestions recognize common `S01E02` and `1x02` patterns. Series episodes can be sorted numerically. Library search includes titles and series names, with watched, unwatched, in-progress and Continue Watching views plus newest/title/size/episode sorts.
- Video thumbnails are generated from local files and cached in app-private storage; playback never depends on thumbnail availability.
- Unit coverage exercises filename suggestions, status filters, series-name search and numeric ordering. Emulator coverage exercises series assignment/editing/removal and verifies removing a group preserves the video file, plus local thumbnail generation/cache loading. CI passed: the Android debug build and JVM tests passed in [build run #69](https://github.com/KevinRabbe/video-app/actions/runs/48806856614), and [Android emulator run #46](https://github.com/KevinRabbe/video-app/actions/runs/48806856570) passed all 19 instrumented tests (0 skipped, 0 failed), including queue promotion after invalid media rejection.


## Milestone 4 — playback conveniences (verified December 11, 2026)

- External SRT and VTT files selected through Android's document picker are copied into app-private storage, so playback does not depend on continued access to the original document URI. They can be removed from the playback options menu.
- Media3 embedded/external subtitle and audio tracks can be selected from playback options. Playback speed options range from 0.5× to 2×.
- Double-tapping the left or right side seeks backward or forward. The interval is user-selectable from 5 to 60 seconds and persists in preferences.
- A sleep timer offers Off, 15, 30, 45 or 60 minutes. Its deadline survives Activity recreation.
- At end-of-file, playback advances to the next downloaded episode with numeric season/episode metadata in the same series. Unnumbered videos and videos without a series stop normally.
- Existing saved-position recovery, PiP and native Android brightness/volume controls remain in place.
- Numeric next-episode policy has JVM coverage. Build [run #77](https://github.com/KevinRabbe/video-app/actions/runs/48812245864) passed and uploaded an installable debug APK; Android 15 emulator [run #54](https://github.com/KevinRabbe/video-app/actions/runs/48812245811) passed the full regression suite. The prior M4 implementation also passed [build #74](https://github.com/KevinRabbe/video-app/actions/runs/48809961818) and [emulator #51](https://github.com/KevinRabbe/video-app/actions/runs/48809962042).
- External SRT/VTT rendering, double-tap gesture behavior and audio-track switching still need direct on-device/manual verification; CI checks compile and regressions, not those interactive playback controls.

## Milestone 5 — batch downloads and optional cleanup (verified December 11, 2026)

- Batch entry accepts up to 50 direct HTTP/HTTPS MP4/WebM links, one per line; a title can be supplied as `URL | title`. Each link is queued independently, so the existing concurrency limit, per-download unmetered preference, cancellation, retry, duplicate checks and progress rows continue to apply.
- Batch items can be assigned to an existing series and given a season plus starting episode number. Filename suggestions take precedence when a line contains recognized episode metadata. Queue records persist series/episode metadata and completed downloads publish it into the library.
- Website page adapters currently resolve one item at a time; they do not expose permitted episode lists to batch mode. Batch therefore accepts direct media links only and does not scrape playlists or bypass access controls.
- Watched-video cleanup is disabled by default. The user can opt into 7, 30 or 90 days; only watched, expired, unprotected videos are removed. A per-video protection toggle always wins. The app checks cleanup when returning to the main screen.
- Android emulator [run #63](https://github.com/KevinRabbe/video-app/actions/runs/48815131342) passed all 20 instrumented tests, including retention cleanup protection and episode metadata surviving download publication. Android build [run #86](https://github.com/KevinRabbe/video-app/actions/runs/48815131513) passed JVM tests and APK compilation. Its installable debug APK is the latest build artifact at that checkpoint.
- Batch dialog interaction and a real series of remote files remain suitable for manual device verification; CI covers queue integration and metadata publication against a local permitted test fixture.

## Milestone 6 — personal installation (automated update path verified; owner checks remain)

- The repository's opt-in personal release signing workflow reads the owner's keystore only from GitHub Actions secrets, checks the APK certificate and assigns increasing version codes. No signing material is stored in this repository.
- Emulator CI now creates a disposable test-only JKS key, installs signed version 1, writes an app-private library index and video marker, then installs version 2 with the same key. On head `d71f83f7`, [emulator run #71](https://github.com/KevinRabbe/video-app/actions/runs/48823884103) passed all 20 instrumented tests and the same-key update smoke check; the library index and video marker survived. [Android build run](https://github.com/KevinRabbe/video-app/actions/runs/48823884027) passed and uploaded an installable debug APK artifact.
- This verifies Android's same-key app-update behavior in CI, not the owner's private signing configuration or physical phone. Remaining owner checks: configure private signing secrets, run the signed-release workflow, install two owner-key APKs over each other on a physical phone, and confirm downloaded videos remain available.
- Regular CI debug APKs are still not stable upgrade APKs. Use them for testing only and keep valuable downloaded videos off the app installation until the owner-key phone update is verified; see [INSTALLATION.md](INSTALLATION.md).


## Milestone 2 follow-up verification — PeerTube policy and queue regression (December 11, 2026)

- Code checkpoint [7f80cde](https://github.com/KevinRabbe/video-app/commit/7f80cde87137644a5596e6b5b56beecbad9d8ac8) passed [Android build #101](https://github.com/KevinRabbe/video-app/actions/runs/48837788998), including JVM tests, debug APK assembly and upload.
- [Android emulator run #78](https://github.com/KevinRabbe/video-app/actions/runs/48837789276) passed all 21 instrumented tests (0 skipped, 0 failed), including the explicit concurrency-one invalid-media slot-release check and PeerTube API coverage for the downloadEnabled=false case.
- [Website smoke run #22](https://github.com/KevinRabbe/video-app/actions/runs/48837779206) passed the permitted Internet Archive download-to-offline-playback test. Its PeerTube live download test was skipped because the CI runner could not resolve the Framatube host; live PeerTube download therefore remains unverified.
- Installable debug APK artifact: [video-app-debug-apk](https://github.com/KevinRabbe/video-app/actions/runs/48837788998/artifacts/16553390393) (5.7 MiB; available through March 11, 2027).
- The PeerTube resolver offers progressive audio/video files only when the instance API explicitly sets downloadEnabled to true. The ten-entry site information view remains capped at ten.
- Actual Android document picker export, physical-phone installation and owner-key update remain manual checks documented above. This pull request remains open, draft, and unmerged.


## Milestone 2 and source regression checkpoint (December 11, 2026)

- Source-parser correction commit [972b0c3](https://github.com/KevinRabbe/video-app/commit/972b0c39366655b994845a3e7a8619b00d17f86d) passed [Android build #105](https://github.com/KevinRabbe/video-app/actions/runs/48873150820) and [Android emulator run #82](https://github.com/KevinRabbe/video-app/actions/runs/48873151683), with all 25 instrumented tests passing (0 skipped, 0 failed). Website smoke [run #25](https://github.com/KevinRabbe/video-app/actions/runs/48873141958) passed its Internet Archive, Commons and media.ccc.de checks; the PeerTube live case skipped because the CI runner could not resolve its host.
- The live PeerTube test now targets the PeerTube project's [documented demo video](https://peertube.cpy.re/videos/watch/da2b08d4-a242-4170-b32a-4ec8cbdca701), on its documented stable demonstration instance. This is a more appropriate smoke-test fixture, but still does not count as live verification because the runner again could not resolve `peertube.cpy.re` in [run #26](https://github.com/KevinRabbe/video-app/actions/runs/48875020632).
- Current head [1061416](https://github.com/KevinRabbe/video-app/commit/1061416aeb10fb9ae32a1e5035d5d01714b76e4c) passed [Android build #106](https://github.com/KevinRabbe/video-app/actions/runs/48875029192) and [Android emulator run #83](https://github.com/KevinRabbe/video-app/actions/runs/48875029193), with all 25 instrumented tests passing (0 skipped, 0 failed). The installable debug APK is available as [video-app-debug-apk](https://github.com/KevinRabbe/video-app/actions/runs/48875029192/artifacts/16569742001).
- The in-app source view remains capped at ten entries. PeerTube stays marked unverified until a reachable live instance completes the download test. Physical-phone behavior and using Android's real document picker remain manual checks.


## Management acceptance review — 2026-12-12

- Application checkpoint `e3f15195020ad66395d44764826f0f4e9cc059e6`: build #169, full emulator #148 (38/38; no failures or skips), separate forced-stop prepare/verify checks (1/1 each), same-key upgrade, and live-source #48 (PeerTube skipped) passed their stated gates. See [PROJECT_CONTROL.md](PROJECT_CONTROL.md) for links and exact limitations.
- Added mixed direct/page batch review with quality selection and explicit confirmation, queue-wide progress, legacy data migration tests, playback interaction tests and resolver failure/retry tests. No source collection enumeration.
- Playback tests verify detector/player seek behavior, not device touch routing. Embedded subtitle and external VTT cue checks passed; SRT-specific interaction and real picker are manual acceptance items.
- Automated candidate accepted for phone testing; original requested sites remain unsupported, PeerTube live is unverified, private signing and physical-device acceptance remain outstanding. No new development goal or merge approved.
