#!/usr/bin/env bash
# Build and launch only the side-by-side preview. No screen or system settings are changed.
set -euo pipefail
cd "$(dirname "$0")/.."
package=com.karewinkcloud.agentweb.client.preview
apk=native/build/outputs/apk/debug/native-debug.apk
sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
if [[ -z "$sdk" ]]; then
  for candidate in "$HOME/Library/Android/sdk" "$HOME/Android/Sdk"; do
    if [[ -d "$candidate" ]]; then sdk=$candidate; break; fi
  done
fi
if [[ -n "$sdk" ]]; then
  export ANDROID_HOME="$sdk"
  export PATH="$sdk/platform-tools:$sdk/build-tools/36.1.0:$PATH"
fi
command -v adb >/dev/null || { echo "ADB is missing from the Android SDK or PATH." >&2; exit 1; }
command -v aapt >/dev/null || { echo "Install Android Build Tools 36.1.0 or add aapt to PATH." >&2; exit 1; }
serial=${ANDROID_SERIAL:-}
if [[ -z "$serial" ]]; then
  serial=$(adb devices | awk '$2 == "device" { print $1 }')
  if [[ -z "$serial" || "$serial" == *$'\n'* ]]; then
    echo "Select one authorized device with ANDROID_SERIAL." >&2
    adb devices -l
    exit 1
  fi
fi
device=(adb -s "$serial")
[[ "$("${device[@]}" get-state)" == device ]] || exit 1
bash gradlew -PuiPreview=true :native:testDebugUnitTest :native:lintDebug :native:assembleDebug
actual=$(aapt dump badging "$apk" | awk -F"'" '/^package: / {print $2}')
if [[ "$actual" != "$package" ]]; then
  echo "Unexpected application ID. Installation cancelled." >&2
  exit 1
fi
"${device[@]}" install -r "$apk"
"${device[@]}" shell am start -W -n "$package/com.karewinkcloud.agentweb.client.MainActivity"
echo "Preview launched. Inspect the foreground app before capturing any screenshots."
