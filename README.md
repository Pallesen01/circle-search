# Circle

A degoogled "Circle to Search" for Android. Long-press home, circle or tap text on screen, and see DuckDuckGo (or Brave) results in a sheet, without Google apps or Play Services. Circle a picture and it searches with the image instead (Bing, Yandex or TinEye).

- **Assistant app**: runs as the default digital assistant (VoiceInteractionService), so it gets the screenshot and the on-screen text the current app reports.
- **Text**: words are found with on-device OCR (PaddleOCR PP-OCRv5 mobile through ONNX Runtime) and highlighted in place. Where the app reports its own text, that exact text corrects the OCR spelling (`text/TextAlign.kt`). Tap words to add or remove them.
- **Actions**: links, phone numbers, email addresses and street addresses in the selection get chips (open, call, email, map). QR codes and barcodes are found with ZXing; Wi-Fi codes offer to join the network.
- **Image search**: circling something with no text (or only a few stray OCR letters, such as on a photo) uploads the circled area to the image search engine picked in Settings: Bing (default), Yandex or TinEye. The **Image** chip does the same for any selection; while image results show it turns into **Search** (as does Back) to return to the text search. The app uploads the crop itself (at most 1024 px, JPEG) and loads the engine's results page (`search/ImageSearch.kt`). These engines have no official upload API, so a change on their side can break one.
- **Translate**: translate the whole screen (button on the opening screen) or the selection (chip in the sheet). Paragraphs are redrawn in place, translated on the phone by Firefox's engine (Bergamot) inside GeckoView. Each language model downloads once from Mozilla. The page is served to GeckoView from `127.0.0.1` under a random path and never touches disk.
- **Other scripts**: Settings → Text languages downloads extra PaddleOCR recognisers (Latin, Chinese & Japanese, Korean, Cyrillic, Arabic, Devanagari, Thai, Greek, Tamil, Telugu) from a pinned Hugging Face revision, checked by SHA-256.
- **Results**: shown in an embedded GeckoView (Mozilla) in private mode with strict tracking protection. Result links open in the default browser. A built-in extension (`assets/bingdark`) asks Bing for its dark theme when the phone is in dark mode, since Bing ignores the system setting.
- **What goes online**: OCR and translation run on the phone. The search query goes to the chosen search engine. For an image search, the circled area of the screen is uploaded to the chosen image engine (Microsoft Bing, Yandex or TinEye), so avoid circling anything private. Downloads: translation models (Mozilla) and script packs (Hugging Face), only when you ask. `com.google.android.gms` and Firebase are excluded from all dependencies.

## Build

Needs JDK 21 and an Android SDK with platform 37.2.

```bash
echo "sdk.dir=$HOME/Android/Sdk" > local.properties
# Release signing: create keystore.properties (gitignored) with
# storeFile, storePassword, keyAlias, keyPassword
./gradlew :app:testDebugUnitTest :app:assembleRelease
adb install -r app/build/outputs/apk/release/app-arm64-v8a-release.apk
```

Then choose **Circle** in Settings → Default apps → Digital assistant app, and turn on "Use screenshot" and "Analyse text on screen".

This builds one APK per ABI (`arm64-v8a`, `armeabi-v7a`, `x86_64`) and a universal APK with all three, in `app/build/outputs/apk/release/`. Most phones want `arm64-v8a`; the universal one is about 2.5 times bigger.

## Third-party components

| Component | Licence |
|---|---|
| [GeckoView](https://mozilla.github.io/geckoview/) (Mozilla) | MPL-2.0 |
| [ONNX Runtime](https://github.com/microsoft/onnxruntime) (Microsoft) | MIT |
| [ZXing](https://github.com/zxing/zxing) core | Apache-2.0 |
| Firefox Translations (Bergamot), part of GeckoView | MPL-2.0 |
| Downloadable recognisers from [monkt/paddleocr-onnx](https://huggingface.co/monkt/paddleocr-onnx) (PaddleOCR) | Apache-2.0 |
| [PP-OCRv5 mobile det / en rec models](https://huggingface.co/PaddlePaddle) (PaddlePaddle), in `app/src/main/assets/ocr/` | Apache-2.0 |

## License

Circle is free software under the [GNU General Public License v3.0](LICENSE). The third-party components above keep their own licences.
