#!/bin/sh
set -eu
cd "$(dirname "$0")"
output="${CARGO_TARGET_DIR:-target}"
app="$output/Site Visit Copilot.app"
cargo build --locked --target-dir "$output"
mkdir -p "$app/Contents/MacOS"
cp "$output/debug/reonic-site-visits" "$app/Contents/MacOS/"
cp apple/DesktopInfo.plist "$app/Contents/Info.plist"
codesign --force --sign - "$app"
codesign --verify --strict "$app"
echo "$app"
