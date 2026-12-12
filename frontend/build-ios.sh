#!/bin/sh
set -eu
cd "$(dirname "$0")"

output="${CARGO_TARGET_DIR:-target}"
case "${1:-device}" in
    simulator)
        target=aarch64-apple-ios-sim
        app="$output/$target/SiteVisitCopilot.app"
        ;;
    device)
        target=aarch64-apple-ios
        export VISIT_API_URL="${VISIT_API_URL:-https://reonic-api.pitpath.net/api/v1}"
        if [ -n "${IOS_PROFILE:-}" ] && [ -n "${IOS_SIGNING_IDENTITY:-}" ]; then
            app="$output/$target/Payload/SiteVisitCopilot.app"
        else
            app="$output/$target/unsigned/SiteVisitCopilot.app"
        fi
        ;;
    *) echo 'Usage: build-ios.sh [device|simulator]' >&2; exit 2 ;;
esac
IPHONEOS_DEPLOYMENT_TARGET=15.0 cargo build --locked --target "$target" --target-dir "$output"

mkdir -p "$app"
cp "$output/$target/debug/reonic-site-visits" ios/Info.plist "$app/"
cp ios/AppIcon.png "$app/AppIcon60@3x.png"
sips -z 120 120 ios/AppIcon.png --out "$app/AppIcon60@2x.png" >/dev/null
sips -z 152 152 ios/AppIcon.png --out "$app/AppIcon76@2x.png" >/dev/null
sips -z 167 167 ios/AppIcon.png --out "$app/AppIcon83.5@2x.png" >/dev/null
if [ "$target" = aarch64-apple-ios-sim ]; then
    codesign --force --sign - "$app"
elif [ -z "${IOS_PROFILE:-}" ] || [ -z "${IOS_SIGNING_IDENTITY:-}" ]; then
    echo "Unsigned iOS app. Set IOS_PROFILE and IOS_SIGNING_IDENTITY to produce an installable IPA." >&2
else
    cp "$IOS_PROFILE" "$app/embedded.mobileprovision"
    security cms -D -i "$IOS_PROFILE" > "$output/$target/profile.plist"
    plutil -extract Entitlements xml1 -o "$output/$target/entitlements.plist" "$output/$target/profile.plist"
    codesign --force --sign "$IOS_SIGNING_IDENTITY" --entitlements "$output/$target/entitlements.plist" "$app"
    codesign --verify --strict "$app"
    ditto -c -k --keepParent "$output/$target/Payload" "$output/$target/SiteVisitCopilot.ipa"
    echo "$output/$target/SiteVisitCopilot.ipa"
fi
echo "$app"
