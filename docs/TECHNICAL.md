# Technical documentation

## Modules

| Module | Contents | Android dependency |
|---|---|---|
| `core` | detection, tracking, camera motion, movement, pose, interaction, statistics, CSV/XLSX | none (plain Kotlin/JVM) |
| `app` | video decoding and export, database, background service, camera, drawing, PDF, screens | yes |

`core` is plain Kotlin so that the same engine and the same model files are tested on a desktop JVM.

```
core/        detect/ pose/ track/ motion/ interaction/ pipeline/ stats/ report/ video/
app/         ai/        model registry, ONNX sessions, NNAPI self-check
             video/     probe, frame decoder, annotated exporter
             processing/ analysis controller, foreground service, thermal monitor
             data/      Room database, repository, settings, importer
             render/    one overlay renderer used by playback, camera and export
             report/    PDF / CSV / XLSX creation
             ui/        Compose screens
```

## Processing pipeline

```
video ─ MediaExtractorCompat + MediaCodec (one frame at a time)
      ─ YUV to RGB, rotation, downscale to 960 px
      ─ camera motion (OpenCV optical flow on the background)
      ─ YOLOX detection ─ NMS ─ ByteTrack
      ─ movement ─ MoveNet pose (some people, a few times a second) ─ pair analysis
      ─ Room, written in batches (at least every 2 s)
```

Every decoded frame is accounted for: analysed, skipped by the speed setting, or failed. The three numbers
are shown and reported. Fifteen consecutive failures stop the run with the error message.

### Detection
YOLOX (Apache-2.0) through ONNX Runtime. The official ONNX files were changed to accept any square input that
is a multiple of 32 (`tools/make_dynamic_input.py`). Besides ordinary non-maximum suppression, a box mostly
contained in a stronger box of the same class is removed, which stops half-body duplicates.

| Bundled model | File | mAP50 on COCO128* |
|---|---|---|
| YOLOX-Nano float, 416 px | 3.6 MB | 0.502 |
| YOLOX-Tiny int8, 416 px (default) | 5.4 MB | 0.554 |
| YOLOX-S, 640 px (downloaded) | 36 MB | 0.642 |

\* Six person/vehicle classes only, on 128 images taken from COCO's *training* set. These numbers compare the
models with each other; they are not an estimate of accuracy on your footage. The int8 model was calibrated on
96 of the same images. On the other 32, which quantisation never saw, float YOLOX-Tiny scored 0.445 and int8
0.439, so quantisation cost very little while shrinking the file from 20 MB.

### Hardware use
`Automatic` times CPU against NNAPI once per model and size on a bundled picture. NNAPI is used only if it
finds the same objects and is at least 15% faster. A failure during processing falls back to the CPU.

### Tracking
ByteTrack (Zhang et al., 2022): Kalman filter and optimal assignment, with a second pass that lets weak
detections continue existing tracks. Tracks survive 2 s without a detection. People and vehicles are numbered
separately. A track's class is the confidence-weighted majority over its life.

### Movement
Frame-to-frame camera motion is estimated from background feature points and removed from each track's
history. Over a window of about 1.2 s:

* **Moving**: displacement relative to the object's own size, or steady growth/shrinkage (approaching, receding).
* **Temporarily stopped**: moved before, still for less than 5 s.
* **Stationary**: still.
* **Uncertain**: not enough history, or camera motion could not be estimated.

### Activity
Walking and running come from relative speed. Sitting and standing need a pose. A person overlapping a
two-wheeler is labelled riding. When the evidence is insufficient the activity is *Unknown*.

### Pairs
Distance is measured between people's feet in units of their box height; pairs with very different heights
are ignored because they are at different depths. Episodes: walking together, standing close, approaching,
same direction, remaining near, repeated proximity. These are geometric descriptions. The app has no code that
estimates identity, gender or relationship.

## Database (Room)

| Table | Main columns |
|---|---|
| `videos` | video_id, filename, file_path, duration, resolution, upload_date |
| `analysis` | analysis_id, video_id, model_version, processing_status, frames_processed, processing_time, settings |
| `detected_objects` | detection_id, analysis_id, tracking_id, object_class, confidence, bounding box, timestamp, movement_status |
| `frames` | analysis_id, frame_index, timestamp, camera motion, active pairs |
| `interactions` | interaction_id, analysis_id, person_track_id_1/2, interaction_type, confidence, start/end, user_confirmed |
| `reports` | report_id, analysis_id, report_path, export_format, creation_date |

Boxes are stored as fractions of the picture, so they apply at any display or export size.

## Background work, recovery and heat

A foreground service with a visible notification does the work. Results are saved while processing, so a
cancelled or interrupted analysis can be resumed with the same IDs. The app slows down when Android reports
thermal pressure (battery temperature is used on Android 9). Only one analysis runs at a time.

Android limits how long some background work may run per day (Android 15). If the system stops the service,
the analysis is marked interrupted and can be resumed.

## Export

Media3 Transformer re-encodes the analysed section to H.264 and draws the overlay with the same renderer as
the player. Audio and frame timing are carried over. The source file is only read.

## Custom models

**AI Model Settings → Import a model** accepts a YOLOX or YOLOv8/YOLO11 detection model in ONNX format with a
square input, plus a text file with one class name per line in training order. Class names the app maps:
`person`, `bicycle`, `car`, `motorcycle`, `bus`, `truck`, `van`, `rickshaw`, `auto rickshaw` (and close
spellings, see `Category.fromLabel` in `core`).

To detect rickshaws and vans you need images of them with bounding boxes, from your own footage or a dataset
whose licence suits you, and a fine-tuned detector exported to ONNX. YOLOX is Apache-2.0; Ultralytics YOLO
code and weights are AGPL-3.0, which matters if you distribute the app. Imported models of that kind have
not been tested with this app.

## Security

No storage permission; videos and reports live in app-private storage, excluded from backup. Files are shared
through a `FileProvider` with temporary grants. Downloaded models are checked against a SHA-256. CSV cells
that a spreadsheet could treat as formulas are neutralised.
