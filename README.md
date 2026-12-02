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
| **Rear Video (`720p60`, `1080p60`, `4K60`, `8K30`)** | **Verified (Zero-Haze 60fps)** | HAL-safe `opMode=0` + `DadaCameraEnhancer.onBuildRequest()` hooked into BOTH `CaptureRequestBuilderProxy.build()` AND `Util.smali` Constrained High-Speed (`setCHSRequestList`) with calibrated `getCrisp60fpsCurve()`: locked **60.1 FPS** (`720p60` `60.14fps`, `1080p60` `60.10fps`, `4K60` `60.13fps`, Front `1080p60` `60.11fps`) with zero milky/foggy veil, 1:1 visual parity with 30fps! |
| **Front Selfie Video (`720p30/60`, `1080p30/60`, `4K24/30/60`)** | **Verified** | Type-safe `id/g.smali` & `ke/g.smali` front FPS unlock; all 6 front video modes enabled (`720p60`, `1080p60`, `4K60`) |
| **True Hardware `50MP` (`8192x6144`) `HASSELBLAD HI-RES` & Multi-Template Watermarks** | **Verified (`50.3–56.6 MP`)** | Clean 2-stream `8192x6144` native JPEG pipeline (`DadaCameraEnhancer` drops auxiliary OPPO multi-RAW streams, upgrades `capture_raw10_size_200m` -> `ImageFormat.JPEG(256)`, sets `SENSOR_PIXEL_MODE=MAXIMUM_RESOLUTION`, `EDGE/NR/ABERRATION=HIGH_QUALITY`, `JPEG_QUALITY=97`) + memory-safe 64-row strip processing in `DadaJpegSaver` (`<5 MB` peak extra RAM, 3x3 luminance clarity `56/256`). Full multi-template native watermarks verified at **zero downscaling (`9.0–11.0 MB`, `50.33–56.62 MP`)** across `Flux`, `Master's signature`, `Elegance`, `Classic camera`, `Film`, and `Brand power ColorOS`. |
| **`PRO` Mode `12.5MP` <-> `50MP` (`Extra HD`) Live Switcher** | **Verified** | Native golden 4-diamond `Extra HD` (`pref_high_resolution_key`) exposed in `PRO` `SubSet` drawer (`q0.smali` `O(0x8)`), wired to `CameraManager.Z1() -> h3()` session reconfigure + `ProfessionalMode.getSurfaceSize()` (`8192x6144` when ON, `4096x3072` when OFF). Live-verified `6144x9216` (`56.62 MP`, `9.23 MB`) ON vs `3072x4608` (`12.5 MP + wm`, `3.70 MB`) OFF. |
| **`PORTRAIT` Mode `1x` & `2.6x` + Full Native Controls** | **Verified** | Unlocked `1x` (`23mm`) & `2.6x` (`60mm`) lens pills, interactive `Depth of field` bokeh blur slider (`f/1.4–f/16`), `Vibrant`/`Natural` styles, and `Retouch` beauty controls (`DadaCameraConfig.augmentFeatureSet` + `allowPortraitAlgo` + `hm/i1.smali` APS capture bypass) with zero crashes. |
| **Hardware-Synced `1x <-> 2.6x` Optical Parallax Alignment & Smooth Zoom** | **Verified (`dy <= 0.005`)** | `DadaTelemetry.record()` tracks live `LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID` (`"2"` Wide `6.55mm` <-> `"4"` Tele `9.00mm`) with **3–5 ms** sync to `DadaPreviewStyle.adjustTextureMatrix()` (`y0.n("uTextureMatrix")`, cubic ease-in-out pre-scale `1.0x -> 1.11x`, `offU=-0.010, offV=+0.041`, strict zero-black-border UV clamp) + matching `DadaJpegSaver.applyTeleParallaxCrop()`. Live cross-correlation: VF `dy=+0.0050`, saved JPEG **`dy=+0.0000`** (`corr=0.976`, down from `-96 px` jump!). |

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

- `src/apk/com/oplus/camera/configure/DadaCameraConfig.java` — Runtime `CameraConfig` feature overrides (Hasselblad UI, Dual Picture Styles, Front 720p/1080p/4K 60fps, `HASSELBLAD HI-RES` 50MP, `PRO` `Extra HD` 50MP, `PORTRAIT` `1x`/`2.6x` + bokeh/beauty/filters, Watermark).
- `src/apk/com/oplus/camera/util/DadaPreviewStyle.java` — Real-time hardware Spectra ISP IEC sRGB `TonemapCurve` + OES GLSL dual-style engine (`Vibrant` & `Natural` HNCS) + `adjustTextureMatrix()` hardware-synced `1x <-> 2.6x` optical parallax alignment.
- `src/apk/com/oplus/camera/util/DadaJpegSaver.java` — Memory-safe 64-row strip Hasselblad still pipeline (50MP-safe), `2.6x` optical parallax crop, native multi-template ColorOS 17 AI Master Watermark renderer (`Xiaomi 15` + live EXIF, zero downscaling up to `56.62 MP`), and Instant Gallery URI handoff.
- `src/sdk/com/oplus/ocs/camera/common/util/DadaCameraEnhancer.java` — SDK-level zero-haze `60fps` Constrained High-Speed `TonemapCurve` (`Util.smali` + `CaptureRequestBuilderProxy`), 2-stream `8192x6144` hardware `50MP` JPEG pipeline (`HASSELBLAD HI-RES` + `PRO Extra HD`).
- `src/sdk/com/oplus/ocs/camera/common/util/DadaTelemetry.java` — `TotalCaptureResult` live ISO/Exposure/Aperture & physical lens ID (`"3"` UW / `"2"` Wide / `"4"` Tele) frame-synchronous recorder.
- `tools/build_opluscam_v2.py` — End-to-end automated builder patching `com.oplus.camera.unit.sdk.jar`, `OplusCamera.apk`, and `camera_unit_config`.
- `patches/` — Reference unified smali & config diffs from initial bring-up.
