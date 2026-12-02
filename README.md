# Circle

A degoogled "Circle to Search" for Android. Long-press home, circle or tap text on screen, and see DuckDuckGo (or Brave) results in a sheet, without Google apps or Play Services.

- **Assistant app**: runs as the default digital assistant (VoiceInteractionService), so it gets the screenshot and the on-screen text the current app reports.
- **Text**: words are found with on-device OCR (PaddleOCR PP-OCRv5 mobile through ONNX Runtime) and highlighted in place. Where the app reports its own text, that exact text corrects the OCR spelling (`text/TextAlign.kt`). Tap words to add or remove them.
- **Results**: shown in an embedded GeckoView (Mozilla) in private mode with strict tracking protection. Result links open in the default browser.
- **Nothing uploaded** except the search query, which goes to the chosen engine. `com.google.android.gms` and Firebase are excluded from all dependencies.

## Build

Needs JDK 21 and an Android SDK with platform 37.2.

```bash
echo "sdk.dir=$HOME/Android/Sdk" > local.properties
# Release signing: create keystore.properties (gitignored) with
# storeFile, storePassword, keyAlias, keyPassword
./gradlew :app:testDebugUnitTest :app:assembleRelease
adb install -r app/build/outputs/apk/release/app-release.apk
```

Then choose **Circle** in Settings → Default apps → Digital assistant app, and turn on "Use screenshot" and "Analyse text on screen".

Only `arm64-v8a` is built.

## Third-party components

| Component | Licence |
|---|---|
| [GeckoView](https://mozilla.github.io/geckoview/) (Mozilla) | MPL-2.0 |
| [ONNX Runtime](https://github.com/microsoft/onnxruntime) (Microsoft) | MIT |
| [PP-OCRv5 mobile det / en rec models](https://huggingface.co/PaddlePaddle) (PaddlePaddle), in `app/src/main/assets/ocr/` | Apache-2.0 |
