# Huedini Launcher

An Android launcher for finding and opening apps fast: by name, by color, by category, or straight from the apps you are likely to want now.

Huedini Launcher is an independent fork of [Lawnchair](https://github.com/LawnchairLauncher/lawnchair) (branch `16-dev`), which is based on Launcher3 from Android 16. It is not affiliated with or endorsed by the Lawnchair team. Please report problems with Huedini [here](https://github.com/prullmann/huedini/issues), not to Lawnchair.

Status: early development, no release yet.

## Build

```
git clone --recurse-submodules https://github.com/prullmann/huedini.git
cd huedini
./gradlew assembleLawnWithQuickstepGithubDebug
```

This needs JDK 21 and the Android SDK. The APK ends up in `build/outputs/apk/`.

## License

Like Lawnchair, most of the code is under the [Apache License 2.0](LICENSE.txt). Changes made for Huedini are listed in this repository's Git history. The Lawnchair name and logo belong to the Lawnchair team and are not used for this app.
