# AI Vision Analyzer

An Android app that detects, tracks and counts people and vehicles in video, entirely on the phone.
Kotlin, Jetpack Compose (Material 3), ONNX Runtime, OpenCV, ByteTrack, Room. Android 9 or newer.

## Get the APK

Open the [**Releases**](../../releases) page, download `AIVisionAnalyzer-arm64.apk` and open it on your phone.
Step-by-step instructions: [docs/INSTALL.md](docs/INSTALL.md).

GitHub builds the APK itself on every push to `main` (see the **Actions** tab). A release is published only
after the engine tests and the on-emulator tests pass.

## What it does

* Import a video (MP4, MOV, MKV; AVI only if the phone can decode it), record one, or watch the live camera.
* Detects people, bicycles, cars, motorcycles, buses and trucks with real neural-network inference.
* Keeps an ID on each object (`PERSON #001`), through short occlusions.
* Says whether each object is moving, stopped, stationary or uncertain, and in which direction, with camera
  shake removed.
* Describes pairs of people by distance and motion only (walking together, standing close, approaching…).
  You can mark a pair yourself; a decorative heart is possible only for pairs you confirmed.
* Player with overlays, frame stepping, speed, filters and tap-to-inspect.
* Dashboard, annotated MP4 export (original, 1080p, 720p), and PDF, CSV and XLSX reports.

## Limits

* **Vans, rickshaws and auto-rickshaws are not detected by the built-in models.** The standard training data
  (COCO) has no such classes. They may show up as car, truck or motorcycle, or be missed. The app can import
  a model trained on them, see [Custom models](docs/TECHNICAL.md#custom-models).
* IDs are not re-identification. Someone who leaves the picture and returns gets a new number.
* Movement is relative to the picture. No physical speed or distance is measured.
* Hardware acceleration is available through NNAPI only; otherwise the CPU is used.
* Expect lower accuracy at night, in rain, in dense crowds and for very small or distant objects.

## Privacy

Videos are processed on the device and never uploaded. The only network use is the optional download of a
larger model, after you confirm it. No face recognition, no identification, no gender or relationship guessing.

## Build from source

JDK 17 and the Android SDK (API 35):

```bash
./gradlew :core:test                 # engine tests
./gradlew :app:assembleDebug         # debug APK
./gradlew :app:assembleRelease       # release APK
```

APKs appear in `app/build/outputs/apk/`. The folder can also be opened directly in Android Studio.

## Documentation

* [Installation](docs/INSTALL.md)
* [Technical documentation](docs/TECHNICAL.md)
* [Testing](docs/TESTING.md)
* [Third-party software, models and data](THIRD_PARTY.md)
