# Xiaomi 15 (`dada`) — ColorOS 17 Hasselblad `OplusCamera` Port (`PMX110_17.0.1.202(CN01)`)

This repository contains the clean Java sources (`DadaCameraConfig`, `DadaJpegSaver`, `DadaPreviewStyle`, `DadaTelemetry`), smali patches, and reproducible builder (`tools/build_opluscam_v2.py`) porting the **OPPO Find X10 Pro Max (`PMX110_17.0.1.202(CN01)`) Hasselblad `OplusCamera`** experience to **Xiaomi 15 (`dada`, SM8750)** running **ColorOS 17 (`PLZ110_17.0.1.200(CN01)` base)**.

> **Strict No-Binaries Policy:** Zero proprietary `.apk`, `.jar`, `.so`, or firmware blobs are committed to this repository. Supply your own donor firmware artifacts when invoking `tools/build_opluscam_v2.py`.

---

## 1. Verified Feature Matrix (Live on Xiaomi 15 `dada`)

| Feature | Status | Live Verification Highlights |
|---|---|---|
| **Authentic Hasselblad Camera UI** | **Verified** | Orange Hasselblad shutter button, Hasselblad chrome, `HASSELBLAD HI-RES` on main mode bar, `PMX110_17.0.1.202(CN01)` `oplus_camera_config` & `camera_unit_feature_config.protobuf` |
| **Native Multi-Template AI Master Watermarks** | **Verified 1:1** | Delegates directly to ColorOS 17 `MasterWatermarkCreator` + `MasterWatermarkAssembler.assembleForGallery()` with `Lzs/g;->P = true` (Photo watermark dir), `Lzs/g;->X = <filesDir>/photo_watermark`, populated `Lzs/c;->c` (`mRefWidth[]`), `"Xiaomi 15"` branding, and live EXIF. Visually verified 1:1 across **all 5 families**: `Master's signature` (blue top calligraphy), `Flux` (5 dynamic palette dots), `Elegance` (5-color capsule pill), Row 2 `Classic camera` (TLR I icon), and Row 3 `Film` (2013 ColorOS film canister). |
| **Zero-Haze Real-Time Dual Hasselblad Styles (`Vibrant` vs `Natural` HNCS)** | **Verified** | Real-time hardware Spectra ISP `CaptureRequest.TONEMAP_MODE_CONTRAST_CURVE` (`DadaPreviewStyle` hooked in `BaseMode` startup + live toggle, reading live `DataManager(dd.d.a)` directly) + GPU OES GLSL shader injection + exact IEC 61966-2-1 sRGB OETF (zero linear black crush) + adaptive sRGB veil trim, 256-entry Hermite S-curve LUT, Rec.709 Hasselblad color volume (`Vibrant` `1.48x`, `Natural` HNCS `1.15x` + subtle vignette), and 3x3 luminance micro-contrast clarity (`0.125x`). Eliminates milky/foggy `opMode=0` haze on both live viewfinder and saved JPEG. |
| **Live Hardware EXIF Telemetry (`DadaTelemetry`)** | **Verified** | Hooks `Camera2Impl$CaptureCallback` & `Camera2Impl$6` `TotalCaptureResult` (`ISO`, `ExposureTime`, `Aperture`, per-lens `14mm`/`23mm`/`60mm`/`21mm` focal length) |
| **Instant Gallery Launch** | **Verified** | `DadaJpegSaver.resolveGalleryUri()` + `CameraManager$e.startGallery` hook + `GalleryOpenProvider` prewarm opens `com.coloros.gallery3d/com.oppo.gallery3d.app.ViewGallery` immediately with zero placeholder stall |
| **Rear Video (`720p60`, `1080p60`, `4K60`, `8K30`)** | **Verified** | HAL-safe `opMode=0` (Xiaomi `libmicamera_hal_policy.so` `cameraUser=0` compliant): `720p60` (`57.23 fps`), `1080p60` (`58.95 fps`), `4K60` (`3840x2160 HEVC` `59.54 fps`) |
| **Front Selfie Video (`720p30`, `1080p30/60`, `4K24/30/60`)** | **Verified** | Type-safe `id/g.smali` & `ke/g.smali` front FPS unlock; Front `4K60` verified live (`3840x2160 HEVC` `58.32 fps`) |
| **`HASSELBLAD HI-RES` Mode** | **Verified** | `CameraAlgoSwitchConfigUtil$PreviewConfig.<init>` null-guard + HAL-safe `opMode=0` + `4096x3072` stream config -> opens cleanly with zero `CF_DECISION_RESULT_IS_NULL` / `APP_MISS_FRAME` / `camera.provider` aborts |

---

## 2. Key Architectural Findings on Xiaomi 15 (`dada`) CamX/MIVI HAL

1. **Native ColorOS 17 AI Master Watermark Asset Loading:**
   - `MasterWatermarkElementProcessor.readImageFromProvider()` loads template graphics (signature calligraphy, Classic TLR camera icon, 2013 ColorOS film canister) from `Lzs/g;->X` (`mWatermarkResDirPath = <filesDir>/photo_watermark`) when `Lzs/g;->P = true` (Photo watermark). Passing a template ID in `X` or leaving `P = false` silently drops graphic elements.
   - `Lzs/c;->c` (`mRefWidth[]`) must be populated before invoking `MasterWatermarkAssembler.assembleForGallery()` to avoid `drawBitmaps:57` NPE.
2. **Real-Time Live Viewfinder Dual Styles (`Vibrant` <-> `Natural`) & Anti-Haze Rendering:**
   - Default Photo preview uses `SurfaceView`, and Xiaomi 15 Camera 0 (`SUPPORTED_HARDWARE_LEVEL_3`) natively supports `TONEMAP_MODE_CONTRAST_CURVE` (`maxCurvePoints=512`).
   - `BaseMode.i9()` can return stale `0` during `onDataChanged`; reading `DataManager.getInstance().b(dd.d.a, "0")` directly inside `DadaPreviewStyle` makes both hardware ISP `TonemapCurve` and the OES GLSL shader switch instantaneously on tap.
   - Using exact IEC 61966-2-1 sRGB OETF (zero linear radiance subtraction) in `TonemapCurve` paired with stride-8 adaptive sRGB black-floor veil trim + 3x3 luminance clarity in `DadaJpegSaver` eliminates `opMode=0` washed-out haze without crushing midtones.
3. **Xiaomi `libmicamera_hal_policy.so` OpMode Policy (`cameraUser=0`):**
   - Third-party (`cameraUser=0`) clients trigger `SIGABRT` inside `DeviceSessionPolicy::buildVendorConfiguration()` on OPPO (`0x8001`, `0x80AC`) or MIUI-only (`0x8004`) opmodes. Standard `opMode = "0"` in `camera_unit_config` cleanly runs `4K60` Rear/Front HEVC and `HASSELBLAD HI-RES`.
4. **16 KB Page-Size Alignment & Signing:**
   - Rebuilt `OplusCamera.apk` is aligned with `zipalign -f -P 16 4` and signed V1/V2/V3 for Android 16/17 16 KB page-size compliance.

---

## 3. Repository Layout

- `src/apk/com/oplus/camera/configure/DadaCameraConfig.java` — Runtime `CameraConfig` feature overrides (Hasselblad UI, Dual Picture Styles, Front 1080p60/4K60, `HASSELBLAD HI-RES`, Watermark).
- `src/apk/com/oplus/camera/util/DadaPreviewStyle.java` — Real-time hardware Spectra ISP IEC sRGB `TonemapCurve` + OES GLSL dual-style engine (`Vibrant` & `Natural` HNCS).
- `src/apk/com/oplus/camera/util/DadaJpegSaver.java` — Anti-haze Hasselblad still pipeline, native multi-template ColorOS 17 AI Master Watermark renderer (`Xiaomi 15` + live EXIF), and Instant Gallery URI handoff.
- `src/sdk/com/oplus/ocs/camera/common/util/DadaTelemetry.java` — `TotalCaptureResult` live ISO/Exposure/Aperture telemetry recorder.
- `tools/build_opluscam_v2.py` — End-to-end automated builder patching `com.oplus.camera.unit.sdk.jar`, `OplusCamera.apk`, and `camera_unit_config`.
- `patches/` — Reference unified smali & config diffs from initial bring-up.
