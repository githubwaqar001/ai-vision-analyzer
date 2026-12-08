# Testing

## 1. Engine tests (`./gradlew :core:test`)

20 tests on a desktop JVM, using the same Kotlin code and model files as the app.

| Area | What is checked |
|---|---|
| Detection | Output matches an independent Python reference on real frames; inference size is configurable |
| Tracking | IDs kept while moving, through occlusion and over skipped frames; weak detections never start a track; people and vehicles numbered separately; class flicker keeps the ID; resume continues numbering |
| Movement | Jittery parked car stays stationary; stop after moving; camera pan removed; unknown camera motion never reported as movement; approaching objects |
| Camera shake | On real footage with artificial pan and shake: most observations read "moving" without compensation, none with it |
| Real footage | Two people walking together are found as exactly two people, walking, with a "walking together" episode; a resumed analysis keeps the same IDs |
| Pairs | Walking together and repeated proximity; people at different depths are not "near" |
| Other | Playback timeline interpolation; YUV conversion with rotation and stride |

## 2. Device tests (GitHub Actions, emulators)

`scripts/emulator-test.sh` runs on Android 9 and Android 15 emulators. It drives the real app screens
(`app/src/androidTest/.../EndToEndTest.kt`) on a 78-frame test video:

* import → settings → background analysis; all 78 frames decoded and analysed, none failed; 2 to 3 people tracked
* player, box settings, dashboard and its tabs, PDF, CSV and XLSX reports
* MP4 export keeps all 78 frames and the 640x360 size; a 3-second 720p section export
* pause (nothing processed while paused), cancel, resume: every frame stored exactly once
* model benchmark, settings and reports screens
* live camera detection and recording with the emulated camera (**Android 15 only**: the Android 9 emulator
  image crashes when its emulated camera is opened)
* the shrunk **release** APK runs a model benchmark, and on Android 15 live detection

Screenshots and logs of the latest run are on the `ci-results` branch.

## 3. Problems found by testing, and fixed

* Starting an analysis crashed the app on Android 15 (foreground service type was dropped by a support library).
* One person could get two IDs when the detector also boxed their upper half.
* Cyclists were labelled as running.
* A large car was briefly labelled as a bus; the finished track now uses its majority class.

## 4. Not tested

Please treat these as unknown until you have tried them:

* any physical phone, and therefore real speed, heat, battery use and hardware acceleration. For scale only: the
  engine takes about 30 ms per frame on a two-core desktop machine, while the emulators, which do everything in
  software, took about 0.4 s per frame
* night, rain, dense crowds, distant or very small objects, and local road traffic
* videos longer than a few seconds on a device, 4K or HDR video, MOV, MKV and AVI files on a device
* downloading YOLOX-S and importing a custom model on a device

## 5. Checklist for your phone

1. Analyse a 20 to 30 second street clip. Compare the counted people and vehicles with your own count.
2. Open the results, step through frames, check that boxes sit on the objects.
3. Walk while recording and check that parked vehicles are still reported as stationary.
4. Export the video and open it in the gallery.
5. Create a PDF and an Excel report and open them.
6. Start a longer analysis, leave the app, come back through the notification.
