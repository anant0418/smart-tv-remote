#!/bin/bash
# Installs the newest Mac TV Remote from GitHub. Needed only once: after that the app updates itself.
set -euo pipefail
REPO="anant0418/smart-tv-remote"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
echo "Downloading Mac TV Remote…"
curl -fL --progress-bar -o "$WORK/app.zip" "https://github.com/$REPO/releases/latest/download/Mac-TV-Remote.zip"
ditto -x -k "$WORK/app.zip" "$WORK"
codesign --verify --deep --strict "$WORK/Mac TV Remote.app"
TARGET="/Applications"
if [ ! -w "$TARGET" ]; then
  TARGET="$HOME/Applications"
  mkdir -p "$TARGET"
fi
pkill -x MacTVRemote || true
rm -rf "$TARGET/Mac TV Remote.app"
mv "$WORK/Mac TV Remote.app" "$TARGET/"
open "$TARGET/Mac TV Remote.app"
echo "Installed in $TARGET. For new versions, use Mac TV Remote > Check for Updates in the menu bar."
