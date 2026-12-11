#!/usr/bin/env bash
set -euo pipefail

keystore="$RUNNER_TEMP/video-app-test-signing.jks"
keytool -genkeypair -v -storetype JKS -keystore "$keystore" \
  -storepass test-store-pass -keypass test-key-pass \
  -alias video-app-ci -keyalg RSA -keysize 2048 -validity 365 \
  -dname "CN=Video App CI Test"

export VIDEO_APP_KEYSTORE_FILE="$keystore"
export VIDEO_APP_KEYSTORE_PASSWORD=test-store-pass
export VIDEO_APP_KEY_ALIAS=video-app-ci
export VIDEO_APP_KEY_PASSWORD=test-key-pass
export VIDEO_APP_VERSION_CODE=1
./gradlew :app:assemblePersonalTest

apk="app/build/outputs/apk/personalTest/app-personalTest.apk"
cp "$apk" "$RUNNER_TEMP/video-app-v1.apk"
apksigner="$ANDROID_HOME/build-tools/36.0.0/apksigner"
cert_v1="$("$apksigner" verify --print-certs "$RUNNER_TEMP/video-app-v1.apk" |
  awk -F': ' '/certificate SHA-256 digest/ { print $2; exit }')"

adb uninstall dev.kevinrabbe.videoapp || true
adb install "$RUNNER_TEMP/video-app-v1.apk"
adb shell run-as dev.kevinrabbe.videoapp mkdir -p files/videos
printf '%s' '{"videos":[]}' | adb shell run-as dev.kevinrabbe.videoapp tee files/library.json >/dev/null
printf '%s' 'offline-data-survives' | adb shell run-as dev.kevinrabbe.videoapp tee files/videos/update-marker >/dev/null

export VIDEO_APP_VERSION_CODE=2
./gradlew :app:assemblePersonalTest
cp "$apk" "$RUNNER_TEMP/video-app-v2.apk"
cert_v2="$("$apksigner" verify --print-certs "$RUNNER_TEMP/video-app-v2.apk" |
  awk -F': ' '/certificate SHA-256 digest/ { print $2; exit }')"

test -n "$cert_v1" && test "$cert_v1" = "$cert_v2"
adb install -r "$RUNNER_TEMP/video-app-v2.apk"
library="$(adb shell run-as dev.kevinrabbe.videoapp cat files/library.json | tr -d '\r')"
marker="$(adb shell run-as dev.kevinrabbe.videoapp cat files/videos/update-marker | tr -d '\r')"
test "$library" = '{"videos":[]}'
test "$marker" = "offline-data-survives"
adb shell dumpsys package dev.kevinrabbe.videoapp | grep -q 'versionCode=2'

echo "Same-key version 1 → version 2 update preserved the library index and video data."
