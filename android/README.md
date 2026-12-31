# TV Remote for Android (design N4)

A phone remote for **Android TV / Google TV** and **LG webOS** TVs on the same Wi‑Fi.

- **Top:** your TVs side by side. Tap one to switch. Hold it to pair again or forget it. The dot is green when the TV is on the network.
- **One tap:** Audio (language) and Subtitles. Hold either to change what it sends, with a Test button. Then **123** for a channel number and **Aa** to type.
- **Big D‑pad:** hold an arrow to keep moving. Below it are Back, Home, Play/pause, Mute and Volume.
- **More:** apps, channels, the Yellow and Blue keys, Guide, Input, TV settings, Search, Channel +/−, HDMI 1–3, Live TV, and adding or re‑pairing TVs.
- **Phone volume buttons:** they change the TV's volume while the app is open.
- **Typing:** the Aa sheet opens by itself when the TV shows its keyboard, and letters go to the TV as you type. Otherwise you can type or say what you want: `netflix`, `volume 12`, `channel 104`, `hdmi 2`, `off in 30 min`, `youtube kholo`, `awaaz 10`.
- **Pairing happens once.** Android TV asks for the code shown on the TV. LG asks you to press Accept (or enter a PIN). The phone keeps its key in the app's private storage.

## Getting the APK

**A. From GitHub (no Android Studio needed).** Every push to `main` that changes `android/` runs `.github/workflows/android.yml`, which builds the app and attaches `TVRemote.apk` to a release named `android-v1.0`. Open that release on the phone, download the APK and install it. The first time, the phone asks you to allow installing from the browser.

**B. On a Mac.** Install [Android Studio](https://developer.android.com/studio) and open it once, so it downloads the Android SDK. Then run:

```
./build.sh
```

The APK goes to `dist/TVRemote.apk`. If a phone with USB debugging is plugged in, the script installs it as well.

Every build is signed with the same key (`signing/tvremote.jks`), so a new version installs over the old one and your paired TVs stay.

## Finding TVs

The app finds TVs three ways. Android TVs are found with Android's own mDNS. LG TVs are found with SSDP. On top of that, it checks every address on the Wi‑Fi for the TVs' ports (6466 for Android TV, 3001 or 3000 for LG), which still works when a router blocks the first two. If a TV doesn't show up, use **Search again**, or **Enter its IP address**. On LG, turn on *LG Connect Apps* in the TV's network settings.

## Code

- `app/src/main/java/com/tvremote/core/`: the TV protocols, in plain Kotlin with no Android dependencies.
  - Android TV Remote v2: pairing on port 6467 and remote control on port 6466, over TLS with the phone's own certificate.
  - LG SSAP: its own small WebSocket, Accept/PIN registration, the button channel and Wake‑on‑LAN.
  - Discovery, the command parser, settings and the controller.
- `app/src/main/java/com/tvremote/app/`: the Compose screens (remote, sheets, Add a TV, key editor), NSD discovery and the volume keys.
