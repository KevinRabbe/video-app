# Install and update the video app safely

**Important:** Until a stable personal release-signing key is configured, GitHub's regular `Android debug build` APK is **testing only**. Fresh CI runners generate temporary debug signing certificates; an APK from a different run may not update the copy already installed on your phone. Android compares signing certificates during upgrades. Uninstalling this app deletes its app-private offline videos and resume data, and Android backup is deliberately disabled.

Do **not** rely on CI debug APKs for a growing personal video library.

## Stable personal APK signing

1. On a computer you control, generate a new private signing keystore (example with JDK installed):

   ```bash
   keytool -genkeypair -v -keystore video-app-personal.jks -alias offline-video -keyalg RSA -keysize 3072 -validity 10000
   ```

2. Store the keystore and its passwords privately, with a second safe backup. **Never** commit the `.jks` file, paste passwords into chat, or attach these values to public issues or pull requests. Losing this key prevents in-place updates with the same app identity.
3. When you are ready to build personal releases on GitHub, add these four GitHub Actions repository secrets under **Settings → Secrets and variables → Actions**:

   - `VIDEO_APP_RELEASE_KEYSTORE_BASE64`: base64 encoding of the private keystore bytes (not plaintext text of its filename).
   - `VIDEO_APP_RELEASE_STORE_PASSWORD`: keystore password.
   - `VIDEO_APP_RELEASE_ALIAS`: the alias chosen above, e.g. `offline-video`.
   - `VIDEO_APP_RELEASE_KEY_PASSWORD`: private key password.

4. Once the signing workflow is present on the repository's **default branch**, run **Actions → Personal signed Android APK → Run workflow** on the desired source revision. The workflow fails before producing an APK if any secret is missing, verifies its signing certificate, and uploads `video-app-personal-release-apk`. Because the workflow is currently developed on an **unmerged draft branch**, this manual action may not be available in Actions until merged.
5. Install the first signed APK before building a persistent video library on your phone. For later updates, use the same keystore, alias and application ID; increase `versionCode` for each public/personal release and install the new APK over the existing installation. Never uninstall just to change app versions if you need to keep saved videos.

If testing with locally generated APKs in Android Studio, use **Generate Signed APK** with that same private signing key. Do not mix the debug and personal-release APKs when you intend to preserve app data.

## What remains unverified

- The conditional Gradle signing config is exercised by ordinary debug CI without secrets; a truly signed **personal release** cannot be verified until a private keystore is configured and the manual signing workflow runs.
- Physical phone install/update without data loss must be checked with two successively signed APKs using the **same key**.
- APKs from fresh debug CI runs may carry different certificates, and should not be represented as reliably upgradeable builds.

Official Android documentation: https://developer.android.com/studio/publish/app-signing

## Build verification

The ordinary PR CI now compiles both debug and **unsigned release** variants, testing that the optional Gradle release-signing configuration does not break builds without secrets. CI uploads only the debug APK; an unsigned release build is **not installable** and must never be shown as a personal release. The separate manual workflow verifies APK signing and is only usable after the private secrets are configured.

## Updating version codes

The personal GitHub Actions release workflow automatically assigns Android `versionCode` from its own monotonically increasing workflow run number (`VIDEO_APP_VERSION_CODE`). A local build can set the same environment variable to a positive integer, or uses `1` when omitted. Increasing version codes alone is **not** enough for in-place updates: the signing certificate must also match.
