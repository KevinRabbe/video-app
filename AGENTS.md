# Codex collaboration rules

Goal: a fast, reliable, personal Android offline video app, not a demo.

- Native Android/Kotlin + AndroidX Media3, minimum API 26.
- Keep video files in private persistent storage until deliberately deleted.
- No advertising, account, analytics, embedded browser, or forced network access.
- Do NOT change screen brightness, intercept vertical swipes for brightness, or change system volume.
- Ensure offline playback remains functional even when site extractors stop working.
- Never claim support for a streaming site until tested against permitted/accessible media and the APK build is green.
- Do not implement DRM circumvention or copy protected media without authorization.
- Each change must run unit tests and assemble a debug APK; verify PiP on a real device or emulator and document any untested manual behavior.
- Do not silently add an external download executable/service or broad storage permissions.
- Prefer small, reviewable commits and record test evidence in pull request descriptions.

Next task: read docs/IMPLEMENTATION.md. Fix any initial CI compilation failures first; then implement paste/share URL intake and bounded download lifecycle without weakening offline playback.

