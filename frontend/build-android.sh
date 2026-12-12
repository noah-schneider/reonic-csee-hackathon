#!/bin/sh
set -eu
cd "$(dirname "$0")"
export VISIT_API_URL="${VISIT_API_URL:-https://reonic-api.pitpath.net/api/v1}"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
./build-web.sh
mkdir -p android/build/gpui android/build/branding/mipmap-xxxhdpi
cp ios/AppIcon.png android/build/branding/mipmap-xxxhdpi/launcher.png
module=$(grep -oE 'assets/[a-f0-9]+/reonic-site-visits.js' dist/index.html)
bundle=$(dirname "$module")
mkdir -p "android/build/gpui/$bundle"
cp dist/index.html android/build/gpui/
cp -R "dist/$bundle/." "android/build/gpui/$bundle/"
cd android
"${GRADLE:-gradle}" --no-daemon assembleDebug
