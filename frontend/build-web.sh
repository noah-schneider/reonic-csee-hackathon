#!/bin/sh
set -eu
cd "$(dirname "$0")"
cargo build --locked --release --target wasm32-unknown-unknown
mkdir -p dist/assets
stage=$(mktemp -d dist/.web.XXXXXXXX)
trap 'rm -rf "$stage"' EXIT
wasm-bindgen --target web --no-typescript --out-dir "$stage" --out-name reonic-site-visits target/wasm32-unknown-unknown/release/reonic-site-visits.wasm

# Bindgen resolves WASM and snippets relative to its loader. Give the entire
# module graph one content address, including changes to JS-only dependencies.
digest() {
    if command -v sha256sum >/dev/null; then sha256sum; else shasum -a 256; fi
}
rev=$(
    cd "$stage"
    find . -type f | LC_ALL=C sort | while IFS= read -r file; do
        printf '%s ' "$file"
        digest < "$file"
    done | digest | cut -d ' ' -f1
)
# mktemp creates a private directory. The web server runs as an unprivileged user.
chmod 755 "$stage"
if [ ! -d "dist/assets/$rev" ]; then mv "$stage" "dist/assets/$rev"; fi
chmod 755 "dist/assets/$rev"
sed "s|\./reonic-site-visits.js|./assets/$rev/reonic-site-visits.js|" index.html > dist/.index.html
mv dist/.index.html dist/index.html
