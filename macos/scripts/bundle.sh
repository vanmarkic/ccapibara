#!/bin/sh
# Construit "build/RP Sync.app" (signature ad hoc). Usage : scripts/bundle.sh [release|debug]
set -eu
cd "$(dirname "$0")/.."
CONFIG=${1:-release}

swift build -c "$CONFIG"
BIN="$(swift build -c "$CONFIG" --show-bin-path)/RPSyncApp"
APP="build/RP Sync.app"

rm -rf "$APP"
mkdir -p "$APP/Contents/MacOS" "$APP/Contents/Resources"
cp "$BIN" "$APP/Contents/MacOS/RPSyncApp"
cp Resources/Info.plist "$APP/Contents/Info.plist"
cp Resources/AppIcon.icns "$APP/Contents/Resources/AppIcon.icns"
plutil -lint "$APP/Contents/Info.plist"
codesign --force --sign - "$APP"
echo "OK : $APP"
