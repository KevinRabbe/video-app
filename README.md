# Video App

A personal, offline-first Android video library. **No ads, accounts, integrated browser, or app-specific brightness controls.**

## Product behavior

- Import local video files into private, persistent app storage (not an eviction-prone cache).
- Play videos offline through AndroidX Media3, including Picture-in-Picture.
- Resume playback and remove videos when no longer needed.
- Follow Android's system brightness and media volume. No swipe gestures that alter either.
- Keep the library usable without any network connection.

**Status:** Local import/playback is implemented. The app can accept a pasted URL or Android Share text and download direct MP4/WebM files through Android DownloadManager. Page links and streaming-site extraction are not supported.

## Development

Native Kotlin Android project. Open in Android Studio with JDK 17 and Android SDK 36; build with the checked-in Gradle 8.13 wrapper (`./gradlew :app:testDebugUnitTest :app:assembleDebug`). GitHub Actions runs the same tasks and uploads an installable debug APK when successful.

See [docs/IMPLEMENTATION.md](docs/IMPLEMENTATION.md) and [AGENTS.md](AGENTS.md) for acceptance criteria and device smoke tests.

## Safe phone installation

CI debug APKs are for testing, not reliable in-place upgrades across fresh CI runners. A stable private signing key is needed to preserve saved videos across app updates. See [docs/INSTALLATION.md](docs/INSTALLATION.md) before installing the app on your main phone.
