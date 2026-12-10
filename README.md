# Video App

A personal, offline-first Android video library. **No ads, accounts, integrated browser, or app-specific brightness controls.**

## Product behavior

- Import local video files into private, persistent app storage (not an eviction-prone cache).
- Play videos offline through AndroidX Media3, including Picture-in-Picture.
- Resume playback and remove videos when no longer needed.
- Follow Android's system brightness and media volume. No swipe gestures that alter either.
- Keep the library usable without any network connection.

**Status:** Milestone 1 (local import/playback foundation) is being implemented. Importing website URLs, Android Share links, and host extraction are **not implemented yet**. They are separate future milestones and must not be presented as working.

## Development

Native Kotlin Android project. Open in Android Studio with JDK 17 and Android SDK 36; build with Gradle 8.13 (`gradle :app:assembleDebug`). A GitHub Actions workflow will build and test each push and upload an unsigned-for-release but installable debug APK when successful.

See [docs/IMPLEMENTATION.md](docs/IMPLEMENTATION.md) and [AGENTS.md](AGENTS.md) for precise acceptance criteria and next work.
