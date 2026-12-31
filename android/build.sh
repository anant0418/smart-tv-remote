#!/bin/bash
# Builds TV Remote for Android on a Mac (or Linux) and installs it on a phone connected by USB.
set -e
cd "$(dirname "$0")"

if [ -z "$ANDROID_HOME" ]; then
  for d in "$HOME/Library/Android/sdk" "$HOME/Android/Sdk"; do [ -d "$d" ] && export ANDROID_HOME="$d" && break; done
fi
if [ -z "$ANDROID_HOME" ]; then
  echo "The Android SDK is needed. Install Android Studio (https://developer.android.com/studio),"
  echo "open it once so it downloads the SDK, then run ./build.sh again."
  exit 1
fi
if [ -z "$JAVA_HOME" ]; then
  for j in "/Applications/Android Studio.app/Contents/jbr/Contents/Home" "$HOME/Applications/Android Studio.app/Contents/jbr/Contents/Home"; do
    [ -d "$j" ] && export JAVA_HOME="$j" && break
  done
fi
echo "sdk.dir=$ANDROID_HOME" > local.properties

chmod +x gradlew
./gradlew assembleRelease
mkdir -p dist
cp app/build/outputs/apk/release/app-release.apk dist/TVRemote.apk
echo
echo "Done: dist/TVRemote.apk"

ADB="$ANDROID_HOME/platform-tools/adb"
if [ -x "$ADB" ] && "$ADB" devices | grep -q "device$"; then
  echo "Installing on the connected phone…"
  "$ADB" install -r dist/TVRemote.apk && echo "Installed. Open TV Remote on the phone."
else
  echo "To install: copy dist/TVRemote.apk to the phone and open it (allow installing from this source),"
  echo "or connect the phone with USB debugging on and run ./build.sh again."
fi
