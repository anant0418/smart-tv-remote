#!/bin/bash
# Builds "Mac TV Remote.app" next to this script and opens it.
# With --release it builds for Apple silicon and Intel, and makes the zip that the app's updater downloads.
set -euo pipefail
cd "$(dirname "$0")"
if ! xcrun --find swift >/dev/null 2>&1; then
  echo "Install Xcode's command line tools first: xcode-select --install"
  exit 1
fi
VERSION="$(cat VERSION)"
ARGS=(-c release --product MacTVRemote)
RELEASE=no
if [ "${1:-}" = "--release" ]; then
  RELEASE=yes
  ARGS+=(--arch arm64 --arch x86_64)
fi
swift build "${ARGS[@]}"
APP="Mac TV Remote.app"
rm -rf "$APP"
mkdir -p "$APP/Contents/MacOS"
cp "$(swift build "${ARGS[@]}" --show-bin-path)/MacTVRemote" "$APP/Contents/MacOS/"
cat > "$APP/Contents/Info.plist" <<PLIST
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
<key>CFBundleExecutable</key><string>MacTVRemote</string>
<key>CFBundleIdentifier</key><string>local.mactvremote</string>
<key>CFBundleName</key><string>Mac TV Remote</string>
<key>CFBundlePackageType</key><string>APPL</string>
<key>CFBundleShortVersionString</key><string>$VERSION</string>
<key>CFBundleVersion</key><string>$VERSION</string>
<key>LSMinimumSystemVersion</key><string>13.0</string>
<key>NSHighResolutionCapable</key><true/>
<key>NSLocalNetworkUsageDescription</key><string>Finds and controls the TVs on your Wi-Fi.</string>
<key>NSBonjourServices</key><array><string>_androidtvremote2._tcp</string></array>
</dict></plist>
PLIST
# Signing with your own identity, if there is one, lets macOS remember permissions between builds.
IDENTITY="$(security find-identity -v -p codesigning 2>/dev/null | awk '/Apple Development/ {print $2; exit}' || true)"
codesign --force --sign "${IDENTITY:--}" "$APP"
if [ "$RELEASE" = yes ]; then
  rm -f Mac-TV-Remote.zip
  ditto -c -k --keepParent "$APP" Mac-TV-Remote.zip
  exit
fi
pkill -x MacTVRemote || true
open "$APP"
echo "Done: $(pwd)/$APP"
