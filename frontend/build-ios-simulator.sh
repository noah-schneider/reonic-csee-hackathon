#!/bin/sh
set -eu
exec "$(dirname "$0")/build-ios.sh" simulator
