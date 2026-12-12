#!/usr/bin/env bash
set -euo pipefail

# Instrumentation may uninstall the target APK during cleanup.
adb install -r app/build/outputs/apk/debug/app-debug.apk
echo "=== Offline process-start benchmark (no network) ==="
adb shell cmd connectivity airplane-mode enable

: > offline-startup.txt
: > offline-startup-ms.txt
for sample in 1 2 3 4 5 6; do
  adb shell am force-stop dev.kevinrabbe.videoapp
  printf "=== sample %s ===\n" "$sample" | tee -a offline-startup.txt
  output="$(adb shell am start -W -n dev.kevinrabbe.videoapp/.MainActivity)"
  printf "%s\n" "$output" | tee -a offline-startup.txt
  grep -q '^Status: ok' <<< "$output"
  grep -Eq '^TotalTime: [0-9]+' <<< "$output"
  awk '/^TotalTime:/ {print $2; exit}' <<< "$output" >> offline-startup-ms.txt
done

python3 - <<'PY' | tee offline-startup-summary.txt
import statistics
from pathlib import Path
samples = [int(x) for x in Path("offline-startup-ms.txt").read_text().splitlines()]
assert len(samples) == 6 and all(0 < x < 120000 for x in samples)
repeated = samples[1:]
print("Emulator API 35, airplane mode, force-stop before every launch.")
print("First launch after APK install (ms):", samples[0])
print("Repeated process-start samples (ms):", repeated)
print("Repeated process-start median (ms):", int(statistics.median(repeated)))
print("Repeated process-start max (ms):", max(repeated))
print("These measurements are emulator diagnostics, not physical-device guarantees.")
PY
