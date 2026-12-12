#!/bin/sh
set -eu
cd "$(dirname "$0")"

target=aarch64-apple-ios-sim
output="${CARGO_TARGET_DIR:-target}"
app="$output/$target/SiteVisitCopilot.app"
IPHONEOS_DEPLOYMENT_TARGET=15.0 cargo build --locked --target "$target" --target-dir "$output"

mkdir -p "$app"
cp "$output/$target/debug/reonic-site-visits" ios/Info.plist "$app/"
cp ios/AppIcon.png "$app/AppIcon60@3x.png"
sips -z 120 120 ios/AppIcon.png --out "$app/AppIcon60@2x.png" >/dev/null
sips -z 152 152 ios/AppIcon.png --out "$app/AppIcon76@2x.png" >/dev/null
sips -z 167 167 ios/AppIcon.png --out "$app/AppIcon83.5@2x.png" >/dev/null
codesign --force --sign - "$app"
echo "$app"
