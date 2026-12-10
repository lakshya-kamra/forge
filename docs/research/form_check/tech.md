# Form check: implementation tech (verified 2026-12-08)

Machine-readable version: `tech.json` (same folder). Project constraints: AGP 9.4.0, compileSdk 37.2, **minSdk 26**, CameraX 1.6.2, target vivo X200 Pro (Dimensity 9400, arm64).

## TL;DR

| Piece | Pick | Artifact |
|---|---|---|
| Pose | MediaPipe Tasks Pose Landmarker, **VIDEO** mode, Full model bundled | `com.google.mediapipe:tasks-vision:1.2.3` (pinned; 1.3.0 needs minSdk 28) + `pose_landmarker_full.task` (9.4 MB) |
| Frames | MediaExtractor for timestamps + `MediaMetadataRetriever.getFramesAtIndex` in small batches (API 28+); MediaCodec path only if profiling demands it | platform |
| Bar | Pure Kotlin: tap plate, auto-fit the rim, NCC template matching + circle refinement, wrist/shoulder landmark fallback; scale from 450 mm plate | none (no OpenCV) |
| Record | CameraX `VideoCapture` + `MediaStoreOutputOptions` to `Movies/Forge Form`, 60 fps via `SessionConfig` frame-rate range, no audio | `androidx.camera:camera-video:1.6.2` |

## 1. On-device pose

### Verified facts

| | ML Kit Pose | MediaPipe Pose Landmarker |
|---|---|---|
| Latest artifact | `pose-detection` / `pose-detection-accurate` **18.0.0-beta5** | `tasks-vision` **1.3.0** (2026-12-03); 1.2.3 (2026-11-11) |
| Last published | **2024-08-07**, beta, no SLA or deprecation policy | releases every few weeks (1.0.0 Jul, 1.1.x Oct, 1.2.x Oct-Nov, 1.3.0 Dec 2026) |
| AAR minSdk | 21 | 1.2.3: 24. **1.3.0: 28** (checked in both AAR manifests) |
| Models | base: lite landmark 2.8 MB + detector 3.0 MB; accurate: full 6.4 MB + detector 3.0 MB (bundled in AAR) | lite 5.8 MB, full 9.4 MB, heavy 30.7 MB `.task` (you bundle or download) |
| Native lib (arm64, uncompressed) | `libxeno_native.so` 21.6 MB (from `mlkit:mediapipe-internal:17.0.0-beta10`) | `libmediapipe_tasks_jni.so` 16.0 MB (1.2.3) |
| 16 KB page alignment | yes (PT_LOAD align 16384) | yes (PT_LOAD align 16384) |
| Landmarks | 33, `inFrameLikelihood` 0..1; z experimental, in pixels | 33 normalized + **33 world landmarks in metres (origin mid-hip)**, `visibility` + `presence` |
| Video handling | STREAM_MODE (detect then track, for camera) or SINGLE_IMAGE_MODE (detect every frame, no tracking); no timestamps | **VIDEO mode**: synchronous, every frame, `detectForVideo(MPImage, timestampMs)` with monotonic timestamps; LIVE_STREAM for camera |
| Published speed | base about 30 fps Pixel 4 | Full about 18 fps CPU / 40 fps GPU on Pixel 3 (model card) |
| Dependencies | Play services base/basement, Firebase components, okhttp; adds INTERNET permission | guava, flogger, protobuf-lite, datatransport; no Play services |
| Data | Frames and outputs stay on device; usage/performance metrics sent to Google ([ML Kit terms](https://developers.google.com/ml-kit/terms)) | Same: input stays on device; metrics sent ([privacy notice](https://developers.google.com/edge/mediapipe/solutions/privacy)); maintainer says no opt-out API and "will never send any input data" ([#6291](https://github.com/google-ai-edge/mediapipe/issues/6291)) |
| Licence | Google APIs ToS + ML Kit terms | Apache-2.0 (library POM and model card) |

Common landmark indices (both SDKs): shoulders 11/12, elbows 13/14, wrists 15/16, hips 23/24, knees 25/26, ankles 27/28, heels 29/30, toes 31/32. Model card limits: single person, under 4 m from camera, head visible. The 2-3 m floor setup fits.

### Recommendation: MediaPipe, pinned to 1.2.3

1. **VIDEO mode matches an offline file.** Every frame is analysed in order with temporal smoothing keyed on the real timestamp. ML Kit has no timestamped video mode.
2. **World landmarks in metres** give a second, image-plane-independent estimate of the thigh and back angles.
3. **Maintained.** ML Kit pose has had no release in 16 months and is still beta.
4. **Apache-2.0, no Play services.** Upgrading the model to Heavy later is a file swap.
5. The networks are the same BlazePose family, so ML Kit's accuracy isn't better.

Pin **1.2.3** because 1.3.0 raises minSdk to 28. Don't force it with `tools:overrideLibrary`. If Forge moves to minSdk 28, bump it.

Setup: `BaseOptions.builder().setModelAssetPath("pose_landmarker_full.task").setDelegate(Delegate.GPU)` (catch and retry with CPU), `RunningMode.VIDEO`, `numPoses = 1`. Add `androidResources { noCompress += "task" }`. Input `BitmapImageBuilder(bitmap).build()`. Choose the side facing the camera by the higher mean `visibility` of hip/knee/ankle.

**Privacy-policy note:** both SDKs send usage metrics (not frames). Forge already ships ML Kit barcode, so this is already the case today. The Form check privacy line should say "video frames never leave the phone; Google's on-device ML library reports anonymous performance statistics."

## 2. Decoding frames from a content Uri

Verified from the [MediaMetadataRetriever reference](https://developer.android.com/reference/android/media/MediaMetadataRetriever) and AOSP source:

- `getFrameAtIndex` and `getFramesAtIndex` (API 28): use `getFramesAtIndex` for consecutive frames ("preferred ... for efficiency"). It may return fewer bitmaps than asked. Frame count comes from `METADATA_KEY_VIDEO_FRAME_COUNT`. `BitmapParams` needs API 30.
- **They return no timestamps.** Phone video is often variable frame rate, so index / fps would corrupt velocity. **Take timestamps from `MediaExtractor`**: walk the video track with `getSampleTime()` + `advance()` (no decoding), then sort, because B-frames are stored in decode order. Pair the i-th sorted PTS with frame index i.
- **Rotation is applied.** In `android_media_MediaMetadataRetriever.cpp`, `getBitmapFromVideoFrame` swaps width/height and rotates pixels by `mRotationAngle`, so the bitmaps are upright. MediaCodec output is *not* rotated; apply `KEY_ROTATION` yourself.
- API 26-27 fallback: `getFrameAtTime(us, OPTION_CLOSEST)`, which the docs warn is slow. Either accept a slower analysis there or use the MediaCodec path.
- Memory: a 1080p ARGB frame is 8.3 MB and 4K is 33 MB. Batch = clamp(64 MB / frame, 1, 8). Downscale to about 960 px long edge for pose plus a luminance plane for the bar, then recycle immediately. Only per-frame numbers survive.
- MediaCodec + ImageReader (YUV_420_888) is the fastest path: sequential decode, exact `presentationTimeUs`, and the Y plane gives the bar tracker its grayscale for free. It costs more code and vendor quirks, so use it only if the X200 Pro profile shows MMR as the bottleneck.
- Media3 `FrameExtractor` (`androidx.media3:media3-inspector-frame`) exists only as **1.12.0-rc01**, not stable. Revisit later.
- Privacy: read the picked Uri directly. Make no cache copy and take no persistable permission.

## 3. Bar tracking without a sensor

What others do: OpenCV tracker zoos including TemplateMatching/KCF/CSRT ([Marticles/barbell-path-tracker](https://github.com/Marticles/barbell-path-tracker)), ArUco tags on the plate at 60 fps side-on ([NeythonLecStreitz/BarbellTrackingCode](https://github.com/NeythonLecStreitz/BarbellTrackingCode)), and Hough circles (MATLAB [BarTrace](https://github.com/DaveBergstein/BarTrace), which its author says often fails and is slow). Commercial apps (Qwik VBT, Metric, MyLift) track a known-diameter plate.

**Evidence.** [Renner, Mitter & Baca 2024, PLoS One, doi:10.1371/journal.pone.0313919](https://pmc.ncbi.nlm.nih.gov/articles/PMC11575817): phone on a 1 m stand 3 m from the bar end, 1080p60. Against Vicon, Qwik VBT matched a linear transducer for mean concentric velocity (RMSE 0.01-0.04 m/s). Metric and MyLift were worse (RMSE up to 0.14 m/s) and missed many reps: 52 and 175 respectively. **Plate tracking at 60 fps can be accurate enough; rep detection is where apps fail.**

**Recommended pure-Kotlin tracker:**
1. **Calibrate.** The user taps the plate centre on the first frame. Forge fits the rim by a radial-gradient vote (64 rays) and the user can drag to correct. `pxPerMetre = 2r / 0.450`. If the plate looks elliptical (minor/major < 0.9), warn "move the phone square to the bar".
2. **Track.** Use NCC template matching on downscaled luminance, with the plate scaled to about 100 px. Search a window around a constant-velocity prediction. Normalise with integral images, search coarse at half resolution and then refine at full, and find the sub-pixel peak with a parabola fit.
3. **Guard against drift.** Accept a match at NCC >= 0.6. Update the template only at >= 0.85 (blend 10%). Re-match the original template every 15 frames. Refine the centre each frame with a fixed-radius circle fit.
4. **Recover.** After 3 low-confidence frames, re-search near the pose proxy: wrists for bench and deadlift, shoulder plus a calibrated offset for squat. Flag those frames and leave them out of the scores.
5. **Kinematics.** Apply a Savitzky-Golay filter (about 0.1 s window, order 2) on real PTS, differentiate it for velocity, and compute per-rep mean and peak concentric velocity and velocity loss. Segment reps from bar vertical turning points **and** pose hip/knee angle cycles to avoid ghost or missed reps.

Cost is about 2.5 M multiply-adds per frame, well under 5 ms (an estimate, not measured).

**No OpenCV.** `org.opencv:opencv:5.1.0` (Maven Central) is a 148 MB AAR across all ABIs. CSRT/KCF are in opencv_contrib, not the stock Android package. The few primitives Forge needs are small and testable on the JVM.

**Plate size.** The IWF specifies 450 mm +-1 mm for the largest discs. 20 kg bumpers and 20/25 kg powerlifting plates are 450 mm, so that is the default. Expose a setting for smaller plates. The IPF "max 45 cm" rule is not re-verified here.

## 4. In-app recording (CameraX 1.6.2)

Verified with `javap` against the 1.6.2 jars and the [video capture guide](https://developer.android.com/media/camera/camerax/video-capture):

- Add `androidx.camera:camera-video` with `version.ref = "camera"` (1.6.2). 1.7.0 shipped 2026-11-18; bump all CameraX artifacts together later.
- `QualitySelector.fromOrderedList(listOf(Quality.FHD, Quality.HD), FallbackStrategy.lowerQualityOrHigherThan(Quality.HD))`. Use 1080p, not 4K.
- **60 fps:** build `SessionConfig(listOf(preview, videoCapture))` and read `cameraInfo.getSupportedFrameRateRanges(sessionConfig)`. If 60 is supported, rebuild with that `frameRateRange` (constructor param or `SessionConfig.Builder.setFrameRateRange`) and `bindToLifecycle(owner, DEFAULT_BACK_CAMERA, sessionConfig)`. Otherwise use 30 and tell the user. `VideoCapture.Builder.setTargetFrameRate(Range(60,60))` also exists but only requests the rate. Read the actual fps back from the file before analysis.
- **Output (Android 10+):** `MediaStoreOutputOptions.Builder(resolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI).setContentValues(...)` with `DISPLAY_NAME`, `MIME_TYPE video/mp4`, `RELATIVE_PATH = Movies/Forge Form`. No permission needed.
- **Output (Android 8-9):** no `RELATIVE_PATH`. Mirror `GalleryPhotos.kt` and use `FileDescriptorOutputOptions` on an `ACTION_CREATE_DOCUMENT` file the user picks.
- **No `withAudioEnabled()`**, so there is no microphone permission.
- On `VideoRecordEvent.Finalize`, analyse `outputResults.outputUri` with the same decode path. Keep no reference to the Uri afterwards.
- High-speed (`HighSpeedVideoSessionConfig`, 120/240 fps) is unnecessary. The validated apps used 60 fps.

## Still unverified (needs the device)

- Pose Landmarker Full latency on the Dimensity 9400 (CPU and GPU).
- Whether the X200 Pro back camera reports 60 fps for Preview + VideoCapture at FHD via CameraX.
- MMR `getFramesAtIndex` throughput on 1080p60 HEVC.
- IPF disc-diameter wording. The IWF page returned 403; its 450 +-1 mm figure comes from search snippets of iwf.sport.
