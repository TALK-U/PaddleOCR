# Yupp Android WebView App

This module contains the Android WebView wrapper for [yupp.ai](https://yupp.ai/). The app is configured as a debug-only build that wraps the production site while enabling native integrations such as file uploads, camera/microphone access, geolocation, downloads, and custom error handling.

## Prerequisites

- Android Studio Hedgehog (or newer) with the Android SDK 34 platform installed
- Java 17 (JDK 17) – automatically configured when using Android Studio or the bundled Gradle wrapper
- Python 3.8+ for running helper scripts
- ImageMagick (`convert`) for generating launcher icons

## Project structure

```
android/
├── app/                 # Android application module
├── gradle/              # Gradle wrapper files
├── gradlew(.bat)        # Gradle wrapper scripts
└── scripts/             # Helper scripts (icon fetching)
```

## Generating the launcher icon

Run the helper script to fetch the best available launcher icon from yupp.ai and generate the adaptive icon assets:

```bash
python scripts/fetch_site_icon.py
```

The script downloads the icon, samples a background color, and populates the `mipmap-*` densities and adaptive icon resources under `app/src/main/res/` using ImageMagick for resizing.

## Building the debug APK

From the repository root:

```bash
./gradlew -p android app:assembleDebug
```

or from the `android/` directory:

```bash
./gradlew assembleDebug
```

The resulting APK will be located at:

```
android/app/build/outputs/apk/debug/app-debug.apk
```

You can install the APK on an emulator or device using `adb install`.

## Running from Android Studio

1. Open Android Studio and choose **Open an existing project**.
2. Select the `android/` directory.
3. Allow the Gradle sync to complete.
4. Use the **Run** or **Debug** actions to deploy the `debug` build variant to a connected device or emulator.

## Notes

- The application targets Android 14 (API 34) and supports devices running Android 5.0 (API 21) and above.
- The debug build enables WebView debugging tools. Do not distribute debug builds to production users.
- Ensure the launcher icon script is rerun if the upstream site updates its branding assets.
