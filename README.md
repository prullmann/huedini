# Huedini Launcher

An Android launcher for finding and opening apps fast: by name, by color, by category, or straight from the apps you are likely to want now.

Huedini Launcher is an independent fork of [Lawnchair](https://github.com/LawnchairLauncher/lawnchair) (branch `16-dev`), which is based on Launcher3 from Android 16. It is not affiliated with or endorsed by the Lawnchair team. Please report problems with Huedini [here](https://github.com/prullmann/huedini/issues), not to Lawnchair.

Status: early development. The first release, 0.1.0, is out.

## Install

Download the APK from the [latest release](https://github.com/prullmann/huedini/releases/latest) and open it on your phone (Android 8 or newer). Then choose Huedini as your home app.

Android may ask you to allow installs from your browser or file manager. For the best suggestions, give Huedini usage access in Android's settings: this stays on your phone.

Notification dots and gestures that need accessibility access are left out of the downloadable app, because Google Play Protect blocks downloaded apps that ask for them.

## Screenshots

| Likely next | By letter | By color | By category |
| :---: | :---: | :---: | :---: |
| <img src="docs/assets/screenshots/home.webp" width="200" alt="Home screen with three rows of apps, two of them marked as new, above the home, A–Z, Color and Category buttons"> | <img src="docs/assets/screenshots/letter.webp" width="200" alt="The letter C with 11 apps, including Google Calendar and Pocket Casts"> | <img src="docs/assets/screenshots/color.webp" width="200" alt="The color green with 8 apps such as WhatsApp, Spotify and Duolingo"> | <img src="docs/assets/screenshots/category.webp" width="200" alt="The category Music &amp; games with 8 apps"> |

- **Likely next:** the home screen shows the apps you use most, those you tend to open around this time, and new ones (with a star).
- **By letter:** an app is listed under every word of its name, so Google Calendar is also under C.
- **By color:** apps are sorted by the main color of their icon. Colorful icons have a section of their own.
- **By category:** apps are grouped on their own, with nothing to set up.

Press a button, slide to a letter, color or category, then on to the app, and let go to open it. It works in one move or with single taps.

<sub>Taken from a test build with sample apps. App names and logos belong to their owners, who are not connected to Huedini.</sub>

## Build

```
git clone --recurse-submodules https://github.com/prullmann/huedini.git
cd huedini
./gradlew assembleLawnWithQuickstepGithubDebug
```

This needs JDK 21 and the Android SDK. The APK ends up in `build/outputs/apk/`.

## License

Like Lawnchair, most of the code is under the [Apache License 2.0](LICENSE.txt). Changes made for Huedini are listed in this repository's Git history. The Lawnchair name and logo belong to the Lawnchair team and are not used for this app.
