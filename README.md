# Mac TV Remote

Controls LG webOS, Android TV and Google TV from a Mac. Needs macOS 13 or later.

## Install

Paste this in Terminal, once:

```
curl -fsSL https://raw.githubusercontent.com/anant0418/smart-tv-remote/main/install.sh | bash
```

Then allow Local Network access, choose **Add a TV…**, and accept or enter the code on the TV.
For new versions, choose **Mac TV Remote > Check for Updates…** in the menu bar.

## Good to know

- **Typing:** press any letter, or select a search box on the TV. Return submits, Esc closes. Apps with their own keyboard may not accept it.
- **Volume keys** control the TV once you allow Accessibility access in System Settings › Privacy & Security. macOS may ask again after an update.
- **Apps & Files** (Android TV only) also needs `brew install --cask android-platform-tools` and USB or wireless debugging on the TV.
- Saved TVs and pairing keys stay on the Mac, in `~/Library/Application Support/Mac TV Remote`.

## For developers

`./build.sh` builds and opens the app. A push to `main` with a new number in `VERSION` makes GitHub build and release it.

The LG registration message comes from aiowebostv, and the Android TV protocol follows androidtvremote2. Both are open source under the Apache License 2.0.

## Android phone app

The Android remote for the same TVs is in [`android/`](android/README.md). GitHub builds it, and `TVRemote.apk` is attached to the `android-v…` releases.
