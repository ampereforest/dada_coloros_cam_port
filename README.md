# Xiaomi 15 (`dada`) — ColorOS 17 Hasselblad `OplusCamera` Port (`PMX110_17.0.1.202(CN01)`)

This repository contains the clean Java sources (`DadaCameraConfig`, `DadaJpegSaver`, `DadaTelemetry`), smali patches, and reproducible builder (`tools/build_opluscam_v2.py`) porting the **OPPO Find X10 Pro Max (`PMX110_17.0.1.202(CN01)`) Hasselblad `OplusCamera`** experience to **Xiaomi 15 (`dada`, SM8750)** running **ColorOS 17 (`PLZ110_17.0.1.200(CN01)` base)**.

> **Strict No-Binaries Policy:** Zero proprietary `.apk`, `.jar`, `.so`, or firmware blobs are committed to this repository. Supply your own donor firmware artifacts when invoking `tools/build_opluscam_v2.py`.

---

## 1. Verified Feature Matrix (Live on Xiaomi 15 `dada`)

| Feature | Status | Live Verification Highlights |
|---|---|---|
| **Authentic Hasselblad Camera UI** | **Verified** | Orange Hasselblad shutter button, Hasselblad chrome, `HASSELBLAD HI-RES` on main mode bar, `PMX110_17.0.1.202(CN01)` `oplus_camera_config` & `camera_unit_feature_config.protobuf` |
| **Dual Hasselblad Picture Styles (`Vibrant` vs `Natural`)** | **Verified** | Live in-memory `DataManager` read (`dd.d.a` `pref_dual_style_key`) driving calibrated Hasselblad color matrices (`Vibrant`: `meanSat=0.6347` vs `Natural`: `meanSat=0.5375`) |
| **Live Hardware EXIF Telemetry (`DadaTelemetry`)** | **Verified** | Hooks `Camera2Impl$CaptureCallback` & `Camera2Impl$6` `TotalCaptureResult` (`ISO`, `ExposureTime`, `Aperture`, per-lens `14mm`/`23mm`/`60mm`/`21mm` focal length) |
| **Authentic Hasselblad Watermark** | **Verified** | Reads ColorOS 17 `DataManager` keys (`p9.d.z1` `pref_watermark_capture_switch_key`, `p9.d.m1` `pref_ai_master_watermark_photo_open_state`, `p9.d.k2`/`f2`); renders crisp white bottom-frame (`Xiaomi 15 \| H HASSELBLAD \| 23mm f/1.62 1/14s ISO3192`) |
| **Instant Gallery Launch** | **Verified** | `DadaJpegSaver.resolveGalleryUri()` + `CameraManager$e.startGallery` hook + `GalleryOpenProvider` prewarm opens `com.coloros.gallery3d/com.oppo.gallery3d.app.ViewGallery` immediately with zero placeholder stall |
| **Rear Video (`720p60`, `1080p60`, `4K60`, `8K30`)** | **Verified** | HAL-safe `opMode=0` (Xiaomi `libmicamera_hal_policy.so` `cameraUser=0` compliant): `720p60` (`57.23 fps` `10.86 Mbps`), `1080p60` (`58.95 fps` `9.84 Mbps`), `4K60` (`3840x2160 HEVC` `59.54 fps` `45.26 Mbps`) |
| **Front Selfie Video (`720p30`, `1080p30/60`, `4K24/30/60`)** | **Verified** | Type-safe `id/g.smali` & `ke/g.smali` front FPS unlock; Front `4K60` verified live (`3840x2160 HEVC` `58.32 fps` `55.20 Mbps`) |
| **`HASSELBLAD HI-RES` Mode** | **Verified** | `CameraAlgoSwitchConfigUtil$PreviewConfig.<init>` null-guard + HAL-safe `opMode=0` + `4096x3072` stream config -> live viewfinder & AF reticle with zero `camera.provider` abort |

---

## 2. Key Architectural Findings on Xiaomi 15 (`dada`) CamX/MIVI HAL

1. **Xiaomi `libmicamera_hal_policy.so` OpMode Policy (`cameraUser=0`):**
   - Third-party (`cameraUser=0`) clients such as `com.oplus.camera` trigger a `SIGABRT` inside `DeviceSessionPolicy::buildVendorConfiguration()` if given OPPO opmodes (`0x8001`, `0x80AC`) or MIUI-only opmodes (`0x8004`).
   - Standard `opMode = "0"` in `camera_unit_config` (`feature_operation_mode` and `mode_operation_mode`) cleanly supports `720p60`/`1080p60`/`4K60` HEVC on both Rear and Front sensors as well as live `HASSELBLAD HI-RES` preview.
2. **ColorOS 17 MMKV `DataManager` Keys:**
   - `OplusCamera` stores live user toggles in MMKV accessed via `com.oplus.camera.data.DataManager.getInstance().b(DataKey, nonNullDefault)`.
   - `DadaJpegSaver` queries the exact static `DataKey` fields: `dd.d.a` (`pref_dual_style_key`), `p9.d.z1` (`pref_watermark_capture_switch_key`), `p9.d.m1` (`pref_ai_master_watermark_photo_open_state`), `p9.d.k2` (`pref_hasselblad_watermark_function_key`), and `p9.d.f2` (`pref_watermark_function_key`).
3. **16 KB Page-Size Alignment & Signing:**
   - Rebuilt `OplusCamera.apk` is aligned with `zipalign -f -P 16 4` and signed V1/V2/V3 for Android 16/17 16 KB page-size compliance.

---

## 3. Repository Layout

- `src/apk/com/oplus/camera/configure/DadaCameraConfig.java` — Runtime `CameraConfig` feature overrides (Hasselblad UI, Dual Picture Styles, Front 1080p60/4K60, `HASSELBLAD HI-RES`, Watermark).
- `src/apk/com/oplus/camera/util/DadaJpegSaver.java` — Still capture saver with live EXIF telemetry, Dual Hasselblad Picture Styles, Hasselblad white bottom-frame Watermark, and Instant Gallery URI handoff.
- `src/sdk/com/oplus/ocs/camera/common/util/DadaTelemetry.java` — `TotalCaptureResult` live ISO/Exposure/Aperture telemetry recorder.
- `tools/build_opluscam_v2.py` — End-to-end automated builder patching `com.oplus.camera.unit.sdk.jar`, `OplusCamera.apk`, and `camera_unit_config`.
- `patches/` — Reference unified smali & config diffs from the initial bring-up.
