#!/bin/sh
set -eu
cd "$(dirname "$0")"
export VISIT_API_URL="${VISIT_API_URL:-https://reonic-api.pitpath.net/api/v1}"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
./build-web.sh
mkdir -p android/build/gpui android/build/branding/mipmap-xxxhdpi
cp ios/AppIcon.png android/build/branding/mipmap-xxxhdpi/launcher.png
cp dist/index.html dist/reonic-site-visits.js dist/reonic-site-visits_bg.wasm android/build/gpui/
cp -R dist/snippets android/build/gpui/
cd android
"${GRADLE:-gradle}" --no-daemon assembleDebug
