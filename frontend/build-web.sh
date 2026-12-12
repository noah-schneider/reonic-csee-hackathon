#!/bin/sh
set -eu
cd "$(dirname "$0")"
cargo build --locked --release --target wasm32-unknown-unknown
mkdir -p dist
wasm-bindgen --target web --no-typescript --out-dir dist --out-name reonic-site-visits target/wasm32-unknown-unknown/release/reonic-site-visits.wasm
cp index.html dist/
