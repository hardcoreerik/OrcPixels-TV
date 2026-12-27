# OrcPixels TV

OrcPixels TV turns an Android TV or Google TV into a big LED-matrix display and screensaver.
It plays animated loops, preset cards and live screens (clock, weather, space weather, ISS,
crypto and more) drawn as glowing LED dots, and it can also show frames from the
[OrcPixels](https://github.com/hardcoreerik/OrcPixels) desktop app.

- Runs on its own out of the box (**Standalone** mode). No PC, account or sign-in needed.
- Works as a **screensaver** (Android "Daydream") as well as a normal app.
- 134 screens: 106 preset cards, 20 loops and 8 live screens, in one rotation you control.
- A **setup page** in your browser to pick screens, order them and set timings.
- Optional **PC (LAN)** mode: the OrcPixels Windows app pushes its own screens to the TV.
- Renders with OpenGL ES 2.0 shaders tuned for low-end TV GPUs (Mali-400/450/470 class).

## Requirements
- Android TV or Google TV device (Chromecast with Google TV, TCL/Hisense/Sony Google TV sets,
  NVIDIA Shield, onn. boxes and similar), Android 8.0 (API 26) or newer.
- OpenGL ES 2.0 (every Android TV device has it).
- Network access for the live screens; the loops and presets work offline.

## Install (sideload)
OrcPixels TV is not in the Play Store. Download `OrcPixelsTV-<version>.apk` from the
[Releases page](../../releases/latest) and check it against `SHA256SUMS`.

1. **Turn on developer options.** Settings → System → About → scroll to **Android TV OS build**
   and press OK seven times until it says you are a developer.
   (Older Android TV: Settings → Device Preferences → About → Build.)
2. **Allow installs from the app you will use.** Settings → Apps → Security & restrictions →
   **Unknown sources**, and turn it on for that app (for example Downloader or Send Files to TV).
3. Install the APK in one of these ways:
   - **Downloader app** (by AFTVnews): open it, enter the APK download URL from the Releases
     page, and choose Install.
   - **Send Files to TV** app: install it on the TV and on your phone, send the APK, then open it
     on the TV to install.
   - **adb** from a computer on the same network: turn on Settings → System → Developer options →
     **Network debugging** (or USB debugging), then

     ```
     adb connect <tv-ip>:5555
     adb install -r OrcPixelsTV-<version>.apk
     ```
     Accept the "Allow debugging?" prompt on the TV the first time.
4. Open **OrcPixels TV** from the Apps row.

Updating: install the newer APK over the old one (`adb install -r` or open it again).
If Android says the app is "not compatible" or the "package conflicts", you have a build signed
with a different key (for example a development build). Uninstall that one first, then install.

## Use it as the screensaver
1. Settings → System → **Ambient mode** / **Screen saver** (the name varies by device) →
   choose **OrcPixels**, then set "When to start".
2. Some Google TV builds hide third-party screensavers from that menu. You can set it with adb:

   ```
   adb shell settings put secure screensaver_components com.oregonradiocompany.orcpixelstv/.OrcPixelsDreamService
   adb shell settings put secure screensaver_enabled 1
   ```
   To go back to the stock Google TV ambient mode, pick it again in Settings (or
   `adb shell settings delete secure screensaver_components`).

The app and the screensaver play the same rotation.

## Remote control
- **OK / Menu**: open the menu (mode, setup PIN, screen info).
- **Left / Right**: previous / next screen. **Back**: close the menu.

## Standalone vs PC (LAN) mode
- **Standalone** (default): the TV plays its own rotation of bundled loops, preset cards and live
  screens. Nothing else is needed.
- **PC (LAN)**: the TV shows frames pushed by the
  [OrcPixels Windows app](https://github.com/hardcoreerik/OrcPixels) on the same network, so you get
  every OrcPixels screen, including ones that need data on your PC. Switch with the **Mode** button in
  the TV menu or on the setup page, then pair from the OrcPixels app using the PIN shown on the TV.
  The TV only accepts connections from private (LAN) addresses.

## Setup page
On a phone or computer on the same network, open `http://<tv-ip>:18766/setup` and enter the
6-digit PIN shown on the TV. There you can pick screens, order them, set seconds per screen,
shuffle, switch modes and step or pause the rotation. The PIN and setup sessions stay on the TV.
Find the TV's address under Settings → Network & Internet → your network.

Privacy: the app has no accounts, analytics or ads. Settings stay on the TV. Any optional keys
you add later (for example a GitHub token for higher API limits) are kept encrypted on the TV
with the Android Keystore and are never part of this repository.

## Build from source
Android Studio (or JDK 17 + Android SDK 36):

```
./gradlew testDebugUnitTest
./gradlew assembleDebug        # debug build, signed with your local debug key
./gradlew assembleRelease      # unsigned release APK unless signing is configured
```

Release signing is optional and lives outside the repo: set `ORCPIXELSTV_SIGNING` to a
properties file with `storeFile`, `storePassword`, `keyAlias` and `keyPassword`.
Never commit keystores or `local.properties`; `.gitignore` already excludes them.

The bundled loops and presets are generated from an OrcPixels checkout; see
[docs/STANDALONE.md](docs/STANDALONE.md). Every loop is checked to join seamlessly before it is written.

## License
MIT. See [LICENSE](LICENSE) and [NOTICE](NOTICE). Made by Oregon Radio Company LLC.
