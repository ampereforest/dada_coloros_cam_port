package com.oplus.camera.util;

import android.content.ContentProviderClient;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Bundle;
import android.provider.MediaStore;
import android.util.Log;
import android.util.Size;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.Map;

/**
 * dada v6: Commits YUV->JPEG captures with:
 *  1. Authentic Hasselblad Dual Picture Style grading ("0"=Vibrant, "2"/"1"=Natural/Authentic)
 *     calibrated 1:1 with DadaPreviewStyle real-time GPU viewfinder shader
 *  2. Live hardware EXIF telemetry (ISO, Shutter Speed, Aperture, Focal Length) from DadaTelemetry
 *  3. 100% Native ColorOS 17 AI Master Watermark rendering via MasterWatermarkCreator +
 *     MasterWatermarkAssembler.assembleForGallery (supports ALL templates & sub-styles:
 *     Master's signature [None/Flux/Elegance], Classic camera, Film, custom Image/Text/Background)
 *  4. Instant Gallery URI handoff (sLastSavedUri + one-shot GalleryOpenProvider prewarm)
 */
public final class DadaJpegSaver {
    private static final String TAG = "DadaJpegSaver";
    private static final int MIN_BYTES = 200000;
    private static volatile long sLastTimestamp = -1L;
    private static long sLastFileMs = 0L;
    public static volatile Uri sLastSavedUri = null;
    public static volatile String sLastSavedMime = "image/jpeg";
    private static volatile boolean sGalleryPrewarmed = false;
    // v9.7 Sprint 6 Section 3: Real-time physical device orientation (0/90/180/270) fed directly from
    // OplusCamera's own Camera$o OrientationEventListener (0 extra sensors, works even with Rotation Lock ON!).
    private static volatile int sDeviceOrientationDeg = -1;

    public static void onRawDeviceOrientationChanged(int rawDeg) {
        if (rawDeg < 0 || rawDeg >= 360) return; // OrientationEventListener.ORIENTATION_UNKNOWN (-1) when flat
        int cur = sDeviceOrientationDeg;
        if (cur < 0) {
            sDeviceOrientationDeg = (((rawDeg + 45) / 90) * 90) % 360;
            return;
        }
        int diff = Math.abs(rawDeg - cur);
        if (diff > 180) diff = 360 - diff;
        if (diff >= 55) { // 10-deg hysteresis prevents jitter near 45 deg diagonal
            sDeviceOrientationDeg = (((rawDeg + 45) / 90) * 90) % 360;
        }
    }

    /**
     * Resolves exact upright JPEG clockwise rotation (0/90/180/270) at shutter press for Xiaomi 15:
     *  - Rear cameras (SENSOR_ORIENTATION=90):  (90 + deviceDeg) % 360
     *      Portrait(0) -> 90, Landscape CCW(270) -> 0, Landscape CW(90) -> 180, Upside-Down(180) -> 270
     *  - Front camera (SENSOR_ORIENTATION=270): (270 - deviceDeg + 360) % 360
     *      Portrait(0) -> 270, Landscape CCW(270) -> 0, Landscape CW(90) -> 180, Upside-Down(180) -> 90
     * Falls back cleanly to Display.getRotation() if device started flat (ORIENTATION_UNKNOWN).
     */
    public static int getCaptureOrientation(Context ctx, boolean front) {
        int devDeg = sDeviceOrientationDeg;
        if (devDeg < 0 && ctx != null) {
            try {
                android.view.WindowManager wm = (android.view.WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
                if (wm != null && wm.getDefaultDisplay() != null) {
                    int rot = wm.getDefaultDisplay().getRotation();
                    if (rot == android.view.Surface.ROTATION_90) devDeg = 270;
                    else if (rot == android.view.Surface.ROTATION_180) devDeg = 180;
                    else if (rot == android.view.Surface.ROTATION_270) devDeg = 90;
                    else devDeg = 0;
                }
            } catch (Throwable ignored) {}
        }
        if (devDeg < 0) devDeg = 0;
        return front ? ((270 - devDeg + 360) % 360) : ((90 + devDeg) % 360);
    }
    // Section 1B: Dedicated low-priority background executor for single-frame rapid-fire overflow saves
    // so rapid-fire taps 5..10 unlock CaptureProcessor immediately without colliding with 0.55s tap cadence.
    private static final java.util.concurrent.ExecutorService sSingleSaveExec =
            java.util.concurrent.Executors.newSingleThreadExecutor(new java.util.concurrent.ThreadFactory() {
                @Override
                public Thread newThread(final Runnable r) {
                    Thread t = new Thread(new Runnable() {
                        @Override
                        public void run() {
                            try {
                                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                            } catch (Throwable ignored) {}
                            r.run();
                        }
                    }, "DadaJpegBg");
                    t.setDaemon(true);
                    return t;
                }
            });

    private DadaJpegSaver() {}

    public static Uri resolveGalleryUri(Uri orig) {
        Uri latest = sLastSavedUri;
        return latest != null ? latest : orig;
    }

    public static String resolveGalleryMime(String orig) {
        if (sLastSavedUri != null && sLastSavedMime != null) {
            return sLastSavedMime;
        }
        return orig != null ? orig : "image/jpeg";
    }

    public static void prewarmGalleryOnce(Context ctx) {
        if (sGalleryPrewarmed || ctx == null) return;
        sGalleryPrewarmed = true;
        try {
            ContentProviderClient cpc =
                    ctx.getContentResolver().acquireUnstableContentProviderClient("com.oppo.gallery3d.open.provider");
            if (cpc != null) {
                cpc.close();
            }
        } catch (Throwable ignored) {}
    }

    public static void save(Context context, byte[] jpeg, int orientation, long timestamp) {
        if (context == null || jpeg == null || jpeg.length < MIN_BYTES) {
            Log.w(TAG, "save: skipped, len=" + (jpeg == null ? -1 : jpeg.length));
            return;
        }
        if (DadaIspEngine.claimSingleFrameSkip(timestamp, orientation)) {
            Log.i(TAG, "save: deferred single-frame APS JPEG to DadaIspEngine multi-frame merge (ts="
                    + timestamp + ", orient=" + orientation + ")");
            return;
        }
        synchronized (DadaJpegSaver.class) {
            if (timestamp == sLastTimestamp) {
                Log.w(TAG, "save: duplicate timestamp " + timestamp);
                return;
            }
            sLastTimestamp = timestamp;
        }

        prewarmGalleryOnce(context);
        // Section 1B: If multi-frame ISP queue is busy (rapid-fire overflow taps 5..10), unlock foreground
        // CaptureProcessor immediately and commit JPEG on DadaJpegBg so taps never collide at 0.55s spacing!
        if (DadaIspEngine.isBusyForNewBurst()) {
            try {
                Class<?> cfg = Class.forName("com.oplus.camera.configure.DadaCameraConfig");
                cfg.getMethod("completeActiveCaptureFast").invoke(null);
            } catch (Throwable ignored) {}
            final Context appCtx = context.getApplicationContext() != null ? context.getApplicationContext() : context;
            final byte[] jpegOwned = jpeg;
            final int orientVal = orientation;
            final long tsVal = timestamp;
            sSingleSaveExec.execute(new Runnable() {
                @Override
                public void run() {
                    commitInternal(appCtx, jpegOwned, null, orientVal, tsVal, false);
                }
            });
            return;
        }
        commitInternal(context, jpeg, null, orientation, timestamp, false);
    }

    /**
     * v9.7 Zero-Double-JPEG entry point called by DadaIspEngine after native ARM64 NEON
     * multi-frame HDR+ DCT Wiener merge + He et al. Guided Filter clarity.
     * Takes ownership of srcBmp and recycles it cleanly before returning.
     */
    public static void saveProcessedBitmap(Context context, Bitmap srcBmp, int orientation,
                                           long timestamp, boolean ispEnhanced) {
        if (context == null || srcBmp == null || srcBmp.isRecycled()) {
            return;
        }
        synchronized (DadaJpegSaver.class) {
            if (timestamp == sLastTimestamp) {
                Log.w(TAG, "saveProcessedBitmap: duplicate timestamp " + timestamp);
                srcBmp.recycle();
                return;
            }
            sLastTimestamp = timestamp;
        }
        prewarmGalleryOnce(context);
        commitInternal(context, null, srcBmp, orientation, timestamp, ispEnhanced);
    }

    private static void commitInternal(Context context, byte[] jpeg, Bitmap preDecodedBmp,
                                       int orientation, long timestamp, boolean ispEnhanced) {
        File tmp = null;
        Uri uri = null;
        Bitmap ownedBmp = preDecodedBmp;
        try {
            long now = System.currentTimeMillis();

            // 1. Read live hardware EXIF telemetry & lens optics
            int rawMax;
            if (ownedBmp != null) {
                rawMax = Math.max(ownedBmp.getWidth(), ownedBmp.getHeight());
            } else {
                BitmapFactory.Options bo = new BitmapFactory.Options();
                bo.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length, bo);
                rawMax = Math.max(bo.outWidth, bo.outHeight);
            }
            boolean front = (rawMax == 3264);
            // v9.7 Sprint 6 Section 3: Always resolve true physical orientation for single-frame shots
            // (multi-frame burst shots already pass exact shutter-time orientation from DadaIspEngine!).
            if (!ispEnhanced) {
                orientation = getCaptureOrientation(context, front);
            } else if (front) {
                orientation = getCaptureOrientation(context, true);
            }
            orientation = ((orientation % 360) + 360) % 360;
            if (orientation != 0 && orientation != 90 && orientation != 180 && orientation != 270) {
                orientation = 90;
            }
            boolean nightMode = readNightModeActive();
            float z = readLastZoomRatio();

            String focalFrac;
            String focal35;
            float apertureF;
            if (front) {
                focalFrac = "283/100";
                focal35 = "21";
                apertureF = 2.0f;
            } else if (z < 0.95f) {
                focalFrac = "216/100";
                focal35 = "14";
                apertureF = 2.2f;
            } else if (z >= 2.55f) {
                focalFrac = "900/100";
                focal35 = (z >= 5.0f) ? String.valueOf(Math.round(z * 23.0f)) : "60";
                apertureF = 2.0f;
            } else {
                focalFrac = "655/100";
                focal35 = (z >= 1.90f && z < 2.55f) ? "46" : "23";
                apertureF = 1.62f;
            }

            int iso = readTelemetryInt("sLastIso", 100);
            long exposureNs = readTelemetryLong("sLastExposureNs", 10000000L);
            float hwAp = readTelemetryFloat("sLastAperture", apertureF);
            if (hwAp >= 1.2f && hwAp <= 4.0f) {
                apertureF = hwAp;
            }

            // 2. Read active Hasselblad Dual Style, Soft Light, Macro, Master Effect (8 params) & Native Watermark preferences
            String dualStyle = readCameraPref(context, "pref_dual_style_key", "0");
            String photoRatio = readCameraPref(context, "pref_camera_photo_ratio_key", "standard");
            boolean watermarkOn = isWatermarkEnabled(context);
            float softLightLvl = readEffectiveSoftLightLevel();
            boolean softLightOn = (softLightLvl > 0.01f);
            boolean macroOn = readMacroModeActive();
            int[] masterParams = readMasterEffectParams();
            int[] photoParams = (masterParams == null) ? readPhotoEffectParams() : null;
            int[] effectParams = (masterParams != null) ? masterParams : photoParams;
            boolean hasEffectTuning = hasActiveMasterTuning(effectParams);

            byte[] finalBytes = jpeg;
            int finalExifOrient = toExifOrientation(orientation);
            String wmStyleApplied = "none";

            String finalFilterApplied = "default";
            boolean isTeleOptical = (!front && z >= 2.50f && rawMax < 8000);
            boolean applyStyle = ("0".equals(dualStyle) || "1".equals(dualStyle) || "2".equals(dualStyle));
            if (ownedBmp != null || applyStyle || watermarkOn || softLightOn || macroOn || hasEffectTuning || isTeleOptical || front || nightMode) {
                Bitmap work = ownedBmp;
                if (work == null) {
                    BitmapFactory.Options decOpts = new BitmapFactory.Options();
                    decOpts.inMutable = true;
                    decOpts.inPreferredConfig = Bitmap.Config.ARGB_8888;
                    work = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length, decOpts);
                }
                ownedBmp = null;
                if (work != null) {
                    if (!work.isMutable()) {
                        Bitmap mut = work.copy(Bitmap.Config.ARGB_8888, true);
                        work.recycle();
                        work = mut;
                    }
                    // v9.7 Sprint 6 Section 3: Bake upright pixel rotation on all non-50MP shots (and 50MP when watermark is ON)
                    // so Landscape (4:3, 16:9, 1:1, Full) & Portrait photos ALWAYS have upright dimensions + bottom watermark!
                    if ((rawMax < 8000 || watermarkOn || isTeleOptical || front) && orientation != 0) {
                        Matrix m = new Matrix();
                        m.postRotate(orientation);
                        Bitmap rotated = Bitmap.createBitmap(
                                work, 0, 0, work.getWidth(), work.getHeight(), m, true);
                        if (rotated != work) {
                            work.recycle();
                            work = rotated;
                        }
                        if (!work.isMutable()) {
                            Bitmap mut = work.copy(Bitmap.Config.ARGB_8888, true);
                            work.recycle();
                            work = mut;
                        }
                        finalExifOrient = 1; // upright baked in
                    } else if (orientation == 0) {
                        finalExifOrient = 1; // native sensor landscape is already upright!
                    }

                    // Match live viewfinder optical parallax compensation on 2.6x Tele (cid=4 -> cid=2 alignment)
                    if (isTeleOptical) {
                        Bitmap aligned = applyTeleParallaxCrop(work);
                        if (aligned != null && aligned != work) {
                            work.recycle();
                            work = aligned;
                        }
                    }

                    // v9.7 Sprint 6 Section 3: Enforce exact 1:1 square center-crop when aspect ratio is "square"
                    // (Qualcomm HAL outputs 4096x3072 YUV even in 1:1 mode; APS normally center-crops to 3072x3072).
                    if ("square".equals(photoRatio) && work.getWidth() != work.getHeight()) {
                        int sq = Math.min(work.getWidth(), work.getHeight());
                        int cx0 = (work.getWidth() - sq) / 2;
                        int cy0 = (work.getHeight() - sq) / 2;
                        Bitmap cropped = Bitmap.createBitmap(work, cx0, cy0, sq, sq);
                        if (cropped != null && cropped != work) {
                            work.recycle();
                            work = cropped;
                            if (!work.isMutable()) {
                                Bitmap mut = work.copy(Bitmap.Config.ARGB_8888, true);
                                work.recycle();
                                work = mut;
                            }
                        }
                    }

                    // In-place 64-row strip Hasselblad style (<5 MB peak extra RAM even at 50MP!)
                    // Skip legacy 3x3 unsharp when ispEnhanced=true (libdada_isp.so already ran Guided Filter clarity!)
                    float effectIntensity01 = (effectParams != null) ? (Math.max(0, Math.min(100, effectParams[0])) / 100.0f) : 1.0f;
                    boolean hasFilterOrLut = hasActiveFilterOrLut();
                    float dualStyleBlend = (!hasFilterOrLut && effectParams != null) ? effectIntensity01 : 1.0f;
                    if (nightMode) {
                        applyNightEnhanceInPlace(work);
                    } else if (applyStyle) {
                        applyHasselbladStyleInPlace(work, dualStyle, !ispEnhanced, dualStyleBlend);
                    }

                    // Composable 1:1 3D LUT / Film / Hasselblad / B&W Filter grading (matches DadaPreviewStyle live shader)
                    finalFilterApplied = applyActiveFilterInPlace(work, effectIntensity01);

                    // Master Mode (8 params) OR Photo Mode Effects 2D toning pad (Tonality, Saturation)
                    if (hasEffectTuning) {
                        applyMasterEffectParamsInPlace(work, effectParams);
                    }

                    // Macro shot micro-detail luminance sharpening (skipped when ispEnhanced=true: native ISP already applies macro clarity)
                    if (macroOn && !ispEnhanced) {
                        applyMacroDetailInPlace(work);
                    }

                    // OPPO Find X9/X10 Soft Light luminous Pro-Mist highlight diffusion (1:1 with live GPU shader)
                    if (softLightOn) {
                        applySoftLightInPlace(work, softLightLvl);
                    }

                    if (watermarkOn) {
                        if (Math.max(work.getWidth(), work.getHeight()) >= 6000) {
                            System.gc();
                        }
                        String[] outStyle = new String[1];
                        Bitmap wm = applyNativeMasterWatermark(
                                context, work, focal35, apertureF, exposureNs, iso, outStyle);
                        if (wm != null && wm != work) {
                            work.recycle();
                            work = wm;
                            wmStyleApplied = outStyle[0] != null ? outStyle[0] : "native";
                        } else if (outStyle[0] != null) {
                            wmStyleApplied = outStyle[0];
                        }
                    }

                    ByteArrayOutputStream baos = new ByteArrayOutputStream(
                            jpeg != null ? Math.max(jpeg.length, 262144) : 2097152);
                    work.compress(Bitmap.CompressFormat.JPEG, 97, baos);
                    work.recycle();
                    finalBytes = baos.toByteArray();
                }
            }

            if (finalBytes == null || finalBytes.length < MIN_BYTES) {
                Log.w(TAG, "commitInternal: finalBytes empty/too small, skipping");
                return;
            }

            tmp = new File(context.getCacheDir(), "dada_" + now + ".jpg");
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(finalBytes);
                fos.flush();
            }

            // 3. Stamp complete real EXIF metadata
            try {
                ExifInterface exif = new ExifInterface(tmp.getAbsolutePath());
                String when = new SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).format(new Date(now));
                exif.setAttribute(ExifInterface.TAG_ORIENTATION, String.valueOf(finalExifOrient));
                exif.setAttribute(ExifInterface.TAG_MAKE, "Xiaomi");
                exif.setAttribute(ExifInterface.TAG_MODEL, "Xiaomi 15");
                exif.setAttribute(ExifInterface.TAG_DATETIME, when);
                exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, when);
                exif.setAttribute(ExifInterface.TAG_FOCAL_LENGTH, focalFrac);
                exif.setAttribute(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, focal35);
                exif.setAttribute(ExifInterface.TAG_F_NUMBER, String.format(Locale.US, "%.2f", apertureF));
                exif.setAttribute(ExifInterface.TAG_ISO_SPEED_RATINGS, String.valueOf(iso));
                double expSec = (double) exposureNs / 1_000_000_000.0;
                exif.setAttribute(ExifInterface.TAG_EXPOSURE_TIME, String.format(Locale.US, "%.6f", expSec));
                exif.saveAttributes();
            } catch (Throwable t) {
                Log.w(TAG, "save: exif failed", t);
            }

            long fileMs;
            synchronized (DadaJpegSaver.class) {
                fileMs = Math.max(now, sLastFileMs + 1L);
                sLastFileMs = fileMs;
            }
            String name = "IMG_" + fileMs + ".jpg";
            ContentValues cv = new ContentValues();
            cv.put("_display_name", name);
            cv.put("mime_type", "image/jpeg");
            cv.put("relative_path", "DCIM/Camera");
            cv.put("datetaken", Long.valueOf(now));
            cv.put("is_pending", Integer.valueOf(1));

            ContentResolver cr = context.getContentResolver();
            uri = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
            if (uri == null) {
                Log.e(TAG, "save: insert returned null");
                return;
            }

            long total = 0L;
            try (InputStream in = new FileInputStream(tmp);
                 OutputStream out = cr.openOutputStream(uri)) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    total += n;
                }
                out.flush();
            }

            ContentValues done = new ContentValues();
            done.put("is_pending", Integer.valueOf(0));
            cr.update(uri, done, null, null);
            sLastSavedUri = uri;
            sLastSavedMime = "image/jpeg";
            Log.i(TAG, "save: committed " + total + "B uri=" + uri + " ispV97=" + ispEnhanced
                    + " style=" + dualStyle + " filter=" + finalFilterApplied
                    + " softLight=" + String.format(Locale.US, "%.2f", softLightLvl) + " macro=" + macroOn
                    + " master=" + (masterParams != null
                            ? (masterParams[0] + "," + masterParams[1] + "," + masterParams[2] + "," + masterParams[3]
                               + "," + masterParams[4] + "," + masterParams[5] + "," + masterParams[6] + "," + masterParams[7])
                            : (photoParams != null
                               ? ("photo:" + photoParams[0] + "," + photoParams[1] + "," + photoParams[2] + "," + photoParams[3])
                               : "off"))
                    + " night=" + nightMode + " front=" + front + " exifOrient=" + finalExifOrient
                    + " wm=" + watermarkOn + " wmTemplate=" + wmStyleApplied
                    + " iso=" + iso + " exp=" + formatShutter(exposureNs));

            purgeAppPendingRows(cr, "now");
        } catch (Throwable t) {
            Log.e(TAG, "save: failed", t);
            if (uri != null) {
                try {
                    context.getContentResolver().delete(uri, null, null);
                } catch (Throwable ignored) {}
            }
        } finally {
            if (ownedBmp != null && !ownedBmp.isRecycled()) {
                ownedBmp.recycle();
            }
            if (tmp != null) {
                tmp.delete();
            }
        }
    }

    /**
     * dada v12: Memory-Safe In-Place 64-Row Strip Zero-Haze + Hasselblad Dual Picture Style Engine.
     * Supports full 50MP (8192x6144 = 50.3 MP) with <5 MB peak extra RAM (zero duplicate Bitmap, zero OOM!):
     *  1. Adaptive black-point veil removal using stride-8 p1/p99 histogram.
     *  2. C-infinity Hermite S-curve tone mapping keeping full highlight headroom.
     *  3. Rec.709 luma-preserving Hasselblad color science (Vibrant vs Natural/HNCS).
     *  4. Rolling 3-row luminance 3x3 micro-contrast clarity (crisp 50MP & 12.5MP detail, zero color halo).
     */
    private static void applyHasselbladStyleInPlace(Bitmap bmp, String style, boolean applyBasicClarity, float styleBlend) {
        final int w = bmp.getWidth();
        final int h = bmp.getHeight();
        if (w <= 2 || h <= 2) return;
        if (styleBlend <= 0.001f && !applyBasicClarity) return;
        final boolean natural = "2".equals(style) || "1".equals(style);
        final boolean isHiRes = Math.max(w, h) >= 6000;

        // 1. Stride-8 luma histogram (1 row buffer = 32 KB at 8192px wide)
        int[] rowBuf = new int[w];
        int[] hist = new int[256];
        int totalSamples = 0;
        for (int y = 0; y < h; y += 8) {
            bmp.getPixels(rowBuf, 0, w, 0, y, w, 1);
            for (int x = 0; x < w; x += 8) {
                int c = rowBuf[x];
                int r = (c >> 16) & 0xff;
                int g = (c >> 8) & 0xff;
                int b = c & 0xff;
                int luma = (54 * r + 183 * g + 19 * b) >> 8;
                hist[luma]++;
                totalSamples++;
            }
        }
        int p1 = 0, p99 = 255;
        int acc = 0;
        int t1 = Math.max(1, totalSamples / 100);
        int t99 = Math.max(1, (totalSamples * 99) / 100);
        boolean found1 = false;
        for (int i = 0; i < 256; i++) {
            acc += hist[i];
            if (!found1 && acc >= t1) {
                p1 = i;
                found1 = true;
            }
            if (acc >= t99) {
                p99 = i;
                break;
            }
        }

        // Hardware LTM (ltmDarkBoost + ltmDynamicContrast + ltmBrightSupress + AutoHDR) already delivers
        // clean black anchor and zero-haze dynamic range; do NOT cut black floor or double-crush shadows here!
        double blackCut = 0.0;
        double whiteCeil = 255.0;

        // 2. Build 256-entry neutral-luminance Hasselblad tonal LUT (matched 1:1 with DadaPreviewStyle GPU shader, zero exposure drop)
        int[] lut = new int[256];
        double invSpan = 1.0 / (whiteCeil - blackCut);
        double gamma = 1.00;
        // Vibrant: crisp punchy S-curve (+0.14); Natural (HNCS): silky medium-format tonal gradation (-0.06)
        double sWeight = natural ? -0.06 : 0.14;
        for (int i = 0; i < 256; i++) {
            double u = (i - blackCut) * invSpan;
            if (u < 0.0) u = 0.0;
            if (u > 1.0) u = 1.0;
            double ug = Math.pow(u, gamma);
            double s = ug * ug * (3.0 - 2.0 * ug);
            double y = (1.0 - sWeight) * ug + sWeight * s;
            int v = (int) Math.round(y * 255.0);
            lut[i] = v < 0 ? 0 : (v > 255 ? 255 : v);
        }

        // 3. Streaming 64-row strip grading + rolling 3-row 3x3 luminance micro-contrast clarity
        // Exact 1:1 parity with DadaPreviewStyle: clear Hasselblad HNCS (Natural) vs Find X9/X10 Pop (Vibrant)
        final float baseSatGain = natural ? 0.90f : 1.30f;
        final float highSatGain = natural ? 0.82f : 1.16f;
        final float rTint = natural ? 1.024f : 0.996f;
        final float gTint = natural ? 1.002f : 1.002f;
        final float bTint = natural ? 0.960f : 1.022f;
        final float invCx = 2.0f / Math.max(1, w);
        final float invCy = 2.0f / Math.max(1, h);

        final int STRIP = 64;
        int[] inStrip = new int[w * STRIP];
        int[] outStrip = new int[w * STRIP];
        int[][] rgbRing = new int[3][w];
        byte[][] lumaRing = new byte[3][w];

        // Clarity gain: skipped (0) when libdada_isp.so already ran He et al. Guided Filter clarity!
        final int clarityGain = applyBasicClarity
                ? (isHiRes ? (natural ? 38 : 64) : (natural ? 22 : 42))
                : 0;
        final int clarityClamp = isHiRes ? 24 : 20;

        int inStartY = -1;
        int inRows = 0;
        int outStartY = 0;
        int outCount = 0;

        for (int y = 0; y < h; y++) {
            if (inStartY < 0 || y >= inStartY + inRows) {
                inStartY = y;
                inRows = Math.min(STRIP, h - y);
                bmp.getPixels(inStrip, 0, w, 0, inStartY, w, inRows);
            }
            int srcOff = (y - inStartY) * w;
            int curSlot = y % 3;
            int[] curRgb = rgbRing[curSlot];
            byte[] curLuma = lumaRing[curSlot];

            float dy = (y * invCy) - 1.0f;
            float dy2 = dy * dy;
            for (int x = 0; x < w; x++) {
                int c = inStrip[srcOff + x];
                int r = lut[(c >> 16) & 0xff];
                int g = lut[(c >> 8) & 0xff];
                int b = lut[c & 0xff];

                float luma = 0.2126f * r + 0.7152f * g + 0.0722f * b;
                // Vibrance-style chroma-aware saturation matching DadaPreviewStyle smoothstep(0.35, 0.85, sat)
                int mx = r > g ? (r > b ? r : b) : (g > b ? g : b);
                int mn = r < g ? (r < b ? r : b) : (g < b ? g : b);
                float sat = (mx > 4) ? ((float) (mx - mn) / (float) mx) : 0f;
                float satT = (sat - 0.35f) * 2.0f;
                if (satT < 0f) satT = 0f; else if (satT > 1f) satT = 1f;
                satT = satT * satT * (3.0f - 2.0f * satT);
                float satGain = baseSatGain + (highSatGain - baseSatGain) * satT;
                float nr = (luma + (r - luma) * satGain) * rTint;
                float ng = (luma + (g - luma) * satGain) * gTint;
                float nb = (luma + (b - luma) * satGain) * bTint;

                if (natural) {
                    float dx = (x * invCx) - 1.0f;
                    float dist = (float) Math.sqrt(dx * dx + dy2) * 0.5f;
                    if (dist > 0.48f) {
                        float t = Math.min(1.0f, (dist - 0.48f) / 0.47f);
                        float vig = 1.0f - (0.11f * t * t * (3.0f - 2.0f * t));
                        nr *= vig;
                        ng *= vig;
                        nb *= vig;
                    }
                }

                int ir = nr < 0f ? 0 : (nr > 255f ? 255 : (int) (nr + 0.5f));
                int ig = ng < 0f ? 0 : (ng > 255f ? 255 : (int) (ng + 0.5f));
                int ib = nb < 0f ? 0 : (nb > 255f ? 255 : (int) (nb + 0.5f));
                if (styleBlend < 0.999f) {
                    int or0 = (c >> 16) & 0xff;
                    int og0 = (c >> 8) & 0xff;
                    int ob0 = c & 0xff;
                    ir = (int) (or0 + (ir - or0) * styleBlend + 0.5f);
                    ig = (int) (og0 + (ig - og0) * styleBlend + 0.5f);
                    ib = (int) (ob0 + (ib - ob0) * styleBlend + 0.5f);
                }
                curRgb[x] = 0xff000000 | (ir << 16) | (ig << 8) | ib;
                curLuma[x] = (byte) ((54 * ir + 183 * ig + 19 * ib) >> 8);
            }

            if (y == 0) {
                // Emit row 0 directly (no upper neighbor)
                System.arraycopy(curRgb, 0, outStrip, outCount * w, w);
                outCount++;
            } else if (y >= 2) {
                // Emit row y-1 using 3x3 luminance micro-contrast clarity
                int midY = y - 1;
                byte[] upL = lumaRing[(midY - 1) % 3];
                byte[] mdL = lumaRing[midY % 3];
                byte[] dnL = lumaRing[curSlot];
                int[] mdRgb = rgbRing[midY % 3];
                int dstOff = outCount * w;
                outStrip[dstOff] = mdRgb[0];
                outStrip[dstOff + w - 1] = mdRgb[w - 1];
                for (int x = 1; x < w - 1; x++) {
                    int lc = mdL[x] & 0xff;
                    int avg = ((upL[x - 1] & 0xff) + (upL[x] & 0xff) + (upL[x + 1] & 0xff)
                             + (mdL[x - 1] & 0xff) + lc + (mdL[x + 1] & 0xff)
                             + (dnL[x - 1] & 0xff) + (dnL[x] & 0xff) + (dnL[x + 1] & 0xff)) / 9;
                    int delta = ((lc - avg) * clarityGain) >> 8;
                    if (delta > clarityClamp) delta = clarityClamp;
                    else if (delta < -clarityClamp) delta = -clarityClamp;
                    if (delta != 0) {
                        int c = mdRgb[x];
                        int r = ((c >> 16) & 0xff) + delta;
                        int g = ((c >> 8) & 0xff) + delta;
                        int b = (c & 0xff) + delta;
                        r = r < 0 ? 0 : (r > 255 ? 255 : r);
                        g = g < 0 ? 0 : (g > 255 ? 255 : g);
                        b = b < 0 ? 0 : (b > 255 ? 255 : b);
                        outStrip[dstOff + x] = 0xff000000 | (r << 16) | (g << 8) | b;
                    } else {
                        outStrip[dstOff + x] = mdRgb[x];
                    }
                }
                outCount++;
                if (outCount == STRIP) {
                    bmp.setPixels(outStrip, 0, w, 0, outStartY, w, outCount);
                    outStartY += outCount;
                    outCount = 0;
                }
            }
        }

        // Emit final row (h - 1) and flush remaining rows
        int lastSlot = (h - 1) % 3;
        if (outCount == STRIP) {
            bmp.setPixels(outStrip, 0, w, 0, outStartY, w, outCount);
            outStartY += outCount;
            outCount = 0;
        }
        System.arraycopy(rgbRing[lastSlot], 0, outStrip, outCount * w, w);
        outCount++;
        if (outCount > 0) {
            bmp.setPixels(outStrip, 0, w, 0, outStartY, w, outCount);
        }

        Log.i(TAG, "applyHasselbladStyleInPlace(" + (natural ? "Natural" : "Vibrant")
                + ", " + w + "x" + h + "): dehaze p1=" + p1 + "->cut=" + (int) blackCut
                + " p99=" + p99 + " clarity=" + clarityGain + "/256");
    }

    /**
     * Renders the EXACT user-selected ColorOS 17 watermark template & sub-style (Master's signature
     * [None/Flux/Elegance], Classic camera, Film, custom Image/Text/Background color) using
     * OplusCamera's native MasterWatermarkCreator + MasterWatermarkAssembler.assembleForGallery().
     */
    private static Bitmap applyNativeMasterWatermark(
            Context ctx, Bitmap src, String focal35, float aperture, long exposureNs, int iso,
            String[] outStyleName) {
        try {
            Context appCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;

            // 1. Resolve active native OPPO styleId & load JSON from /data/data/com.oplus.camera/files/photo_watermark/
            String styleId = readDataManagerField("p9.d", "t1", "");
            String styleGroup = readDataManagerField("p9.d", "p1", "Frame");
            boolean rFlag = "true".equalsIgnoreCase(readDataManagerField("p9.d", "y1", Boolean.FALSE));

            JSONObject json = null;
            File wmDir = new File(appCtx.getFilesDir(), "photo_watermark");
            String resolvedResDir = null;
            if (styleId != null && !styleId.isEmpty()) {
                File subDir = new File(wmDir, styleId);
                if (subDir.isDirectory()) {
                    resolvedResDir = subDir.getAbsolutePath();
                }
                try {
                    Class<?> dlp = Class.forName("dl.p");
                    String dlpArg = (subDir.isDirectory() || rFlag)
                            ? ("/photo_watermark/" + styleId) : styleId;
                    Object obj = dlp.getMethod("U", Context.class, String.class, boolean.class)
                            .invoke(null, appCtx, dlpArg, Boolean.TRUE);
                    if (obj instanceof JSONObject) {
                        json = (JSONObject) obj;
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "dl.p.U(" + styleId + ") err: " + t);
                }
            }

            // Fallback: read directly from files/photo_watermark/<styleId>/<styleId>.json,
            // files/photo_watermark/<styleId>.json, or newest *.json (including 1-level subdirs)
            if (json == null) {
                File target = null;
                if (styleId != null && !styleId.isEmpty()) {
                    File subJson = new File(new File(wmDir, styleId), styleId + ".json");
                    File flatJson = new File(wmDir, styleId + ".json");
                    if (subJson.isFile()) {
                        target = subJson;
                    } else if (flatJson.isFile()) {
                        target = flatJson;
                    } else {
                        File subDir = new File(wmDir, styleId);
                        if (subDir.isDirectory()) {
                            File[] subFiles = subDir.listFiles();
                            if (subFiles != null) {
                                for (File sf : subFiles) {
                                    if (sf.isFile() && sf.getName().endsWith(".json")) {
                                        target = sf;
                                        break;
                                    }
                                }
                            }
                        }
                    }
                }
                if (target == null || !target.isFile()) {
                    File[] files = wmDir.listFiles();
                    long bestMod = -1L;
                    if (files != null) {
                        for (File f : files) {
                            if (f.isFile() && f.getName().endsWith(".json") && f.lastModified() > bestMod) {
                                bestMod = f.lastModified();
                                target = f;
                            } else if (f.isDirectory()) {
                                File[] subFiles = f.listFiles();
                                if (subFiles != null) {
                                    for (File sf : subFiles) {
                                        if (sf.isFile() && sf.getName().endsWith(".json") && sf.lastModified() > bestMod) {
                                            bestMod = sf.lastModified();
                                            target = sf;
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                if (target != null && target.isFile()) {
                    byte[] raw = new byte[(int) target.length()];
                    try (FileInputStream fis = new FileInputStream(target)) {
                        int off = 0, n;
                        while (off < raw.length && (n = fis.read(raw, off, raw.length - off)) > 0) {
                            off += n;
                        }
                    }
                    json = new JSONObject(new String(raw, StandardCharsets.UTF_8));
                    String fn = target.getName();
                    styleId = fn.substring(0, fn.length() - 5);
                    if (target.getParentFile() != null) {
                        resolvedResDir = target.getParentFile().getAbsolutePath();
                    }
                }
            }

            if (json == null) {
                Log.w(TAG, "applyNativeMasterWatermark: no native photo_watermark JSON found (styleId=" + styleId + ")");
                return src;
            }
            if (outStyleName != null && outStyleName.length > 0) {
                outStyleName[0] = styleId;
            }

            // 2. Populate native Lzs/g (WatermarkYuvInfo) with real Xiaomi 15 EXIF + source bitmap (for Flux color picking)
            Class<?> gCls = Class.forName("zs.g");
            Object yuvInfo = gCls.getConstructor().newInstance();

            int w = src.getWidth();
            int h = src.getHeight();
            Size picSize = new Size(w, h);
            gCls.getField("p").set(yuvInfo, picSize);
            gCls.getField("L").set(yuvInfo, new Size(1200, 2670));
            gCls.getField("x").setInt(yuvInfo, 0); // upright already baked in
            gCls.getField("a").setBoolean(yuvInfo, false);
            gCls.getField("c").setBoolean(yuvInfo, false);
            gCls.getField("P").setBoolean(yuvInfo, true); // Photo watermark (not /video_watermark)
            gCls.getField("z0").set(yuvInfo, json);
            gCls.getField("Q").set(yuvInfo, styleGroup != null ? styleGroup : "Frame");
            // Lzs/g;->X is the watermark asset directory path (<filesDir>/photo_watermark/<styleId> or <filesDir>/photo_watermark)
            String resDirPath = resolvedResDir;
            if (resDirPath == null) {
                try {
                    Object dlpJ = Class.forName("dl.p").getField("J").get(null);
                    if (dlpJ instanceof String && !((String) dlpJ).isEmpty()) {
                        resDirPath = (String) dlpJ;
                    }
                } catch (Throwable ignored) {}
            }
            if (resDirPath == null) {
                resDirPath = wmDir.getAbsolutePath();
            }
            gCls.getField("X").set(yuvInfo, resDirPath);
            gCls.getField("R").setBoolean(yuvInfo, rFlag);
            String devName = DadaCustomDeviceName.getEffectiveDeviceName(appCtx);
            gCls.getField("A").set(yuvInfo, devName);
            gCls.getField("B").set(yuvInfo, devName);
            gCls.getField("J0").set(yuvInfo, src);

            // Compute native image ratio type via com.adobe.internal.xmp.impl.e.h(w, h)
            try {
                Class<?> xmpE = Class.forName("com.adobe.internal.xmp.impl.e");
                int ratioType = ((Integer) xmpE.getMethod("h", int.class, int.class).invoke(null, w, h)).intValue();
                gCls.getField("v").setInt(yuvInfo, ratioType);
            } catch (Throwable ignored) {}

            // Populate mWatermarkUserConfigure (Lzs/f) + mShotInfo (Lzs/d: iso, aperture, exposureNs, focal35)
            Object userCfg = gCls.getField("C").get(yuvInfo);
            if (userCfg != null) {
                Class<?> fCls = userCfg.getClass();
                Class<?> dCls = Class.forName("zs.d");
                Constructor<?> dCtor = dCls.getConstructor(String.class, String.class, String.class, String.class);
                Object shotInfo = dCtor.newInstance(
                        String.valueOf(iso),
                        String.format(Locale.US, "%.2f", aperture),
                        String.valueOf(exposureNs),
                        focal35);
                fCls.getField("b").set(userCfg, shotInfo);
                fCls.getField("d").setBoolean(userCfg, true);
                fCls.getField("e").setBoolean(userCfg, true);
                try {
                    Class<?> e0Cls = Class.forName("androidx.appcompat.app.e0");
                    Object timeStr = e0Cls.getMethod("l", Context.class).invoke(null, appCtx);
                    if (timeStr instanceof String) {
                        fCls.getField("f").set(userCfg, timeStr);
                    }
                } catch (Throwable ignored) {
                    String fallbackTs = new SimpleDateFormat("yyyy.MM.dd HH:mm", Locale.US).format(new Date());
                    fCls.getField("f").set(userCfg, fallbackTs);
                }
            }

            // 3. Invoke native MasterWatermarkCreator.createWatermarkBitmapHold(ctx, yuvInfo)
            Class<?> creatorCls = Class.forName("com.oplus.ocs.ipu.watermark.masterwatermark.MasterWatermarkCreator");
            Method createHold = creatorCls.getMethod("createWatermarkBitmapHold", Context.class, gCls);
            Object hold = createHold.invoke(null, appCtx, yuvInfo);
            if (hold == null) {
                Log.w(TAG, "applyNativeMasterWatermark: createWatermarkBitmapHold returned null for " + styleId);
                return src;
            }

            Class<?> cCls = hold.getClass();
            int outW = cCls.getField("h").getInt(hold);
            int outH = cCls.getField("i").getInt(hold);
            if (outW <= 0 || outH <= 0) {
                Log.w(TAG, "applyNativeMasterWatermark: invalid out dims " + outW + "x" + outH + " for " + styleId);
                return src;
            }

            // 4. Populate hold.c (mRefWidth[]) & guard hold.s/x/w before MasterWatermarkAssembler.assembleForGallery()
            Bitmap[] vArr = (Bitmap[]) cCls.getField("v").get(hold);
            if (cCls.getField("s").get(hold) == null) {
                cCls.getField("s").set(hold, yuvInfo);
            }
            if (cCls.getField("c").get(hold) == null && vArr != null) {
                int[] refW = new int[vArr.length];
                for (int idx = 0; idx < vArr.length; idx++) {
                    refW[idx] = (vArr[idx] != null) ? Math.max(vArr[idx].getWidth(), 1) : 0;
                }
                cCls.getField("c").set(hold, refW);
            }
            if (cCls.getField("x").get(hold) == null && vArr != null) {
                cCls.getField("x").set(hold, new Bitmap[vArr.length]);
            }
            if (cCls.getField("w").get(hold) == null && vArr != null) {
                Bitmap[] wFallback = new Bitmap[vArr.length];
                int lim = Math.min(5, vArr.length);
                for (int idx = 0; idx < lim; idx++) {
                    wFallback[idx] = vArr[idx];
                }
                cCls.getField("w").set(hold, wFallback);
            }

            Bitmap dst = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888);
            Class<?> asmCls = Class.forName("com.oplus.ocs.ipu.watermark.masterwatermark.MasterWatermarkAssembler");
            Method assemble = asmCls.getMethod("assembleForGallery", cCls, Bitmap.class, Bitmap.class, Context.class);
            assemble.invoke(null, hold, src, dst, appCtx);

            Object resObj = cCls.getField("p").get(hold);
            Bitmap result = (resObj instanceof Bitmap) ? (Bitmap) resObj : dst;
            if (result != dst && !dst.isRecycled()) {
                dst.recycle();
            }
            Log.i(TAG, "applyNativeMasterWatermark: rendered " + styleId + " (" + result.getWidth() + "x" + result.getHeight() + ")");
            return result;
        } catch (Throwable t) {
            Log.e(TAG, "applyNativeMasterWatermark failed", t);
            return src;
        }
    }

    private static String formatShutter(long exposureNs) {
        if (exposureNs <= 0L) return "1/100s";
        double sec = (double) exposureNs / 1_000_000_000.0;
        if (sec >= 0.5) {
            return String.format(Locale.US, "%.1fs", sec);
        }
        long denom = Math.max(1L, Math.round(1.0 / sec));
        return "1/" + denom + "s";
    }

    private static float readEffectiveSoftLightLevel() {
        try {
            Class<?> ps = Class.forName("com.oplus.camera.common.gl.DadaPreviewStyle");
            Object v = ps.getMethod("getEffectiveSoftLightLevel").invoke(null);
            if (v instanceof Float) return ((Float) v).floatValue();
        } catch (Throwable ignored) {}
        try {
            Class<?> ps = Class.forName("com.oplus.camera.common.gl.DadaPreviewStyle");
            Object v = ps.getMethod("isSoftLightEnabled").invoke(null);
            return ((v instanceof Boolean) && ((Boolean) v).booleanValue()) ? 1.0f : 0.0f;
        } catch (Throwable ignored) {}
        return 0.0f;
    }

    private static int[] readMasterEffectParams() {
        try {
            Class<?> ps = Class.forName("com.oplus.camera.common.gl.DadaPreviewStyle");
            Object v = ps.getMethod("getMasterEffectParams").invoke(null);
            if (v instanceof int[] && ((int[]) v).length >= 8) {
                return (int[]) v;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static int[] readPhotoEffectParams() {
        try {
            Class<?> ps = Class.forName("com.oplus.camera.common.gl.DadaPreviewStyle");
            Object v = ps.getMethod("getPhotoEffectParams").invoke(null);
            if (v instanceof int[] && ((int[]) v).length >= 8) {
                return (int[]) v;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static boolean hasActiveMasterTuning(int[] p) {
        if (p == null || p.length < 8) return false;
        return p[2] != 0 || p[3] != 0 || p[4] != 0 || p[5] != 0 || p[6] != 0 || p[7] > 0;
    }

    private static boolean hasActiveFilterOrLut() {
        try {
            Class<?> ps = Class.forName("com.oplus.camera.common.gl.DadaPreviewStyle");
            Object d = ps.getMethod("getActiveLutDim").invoke(null);
            if (d instanceof Integer && ((Integer) d).intValue() > 1) return true;
            Object f = ps.getMethod("getFallbackFilterId").invoke(null);
            if (f instanceof Integer && ((Integer) f).intValue() > 0) return true;
        } catch (Throwable ignored) {}
        return false;
    }

    /**
     * Section 5A: 1:1 CPU match for DadaPreviewStyle Master Mode fine-tuning GLES shader.
     * Single streaming pass (<2 MB RAM) applying Tonality, Saturation, Cold/Warm, Cyan/Magenta,
     * 5-tap Sharpness (rolling 3-row ring buffer), and optical medium-format Vignette.
     */
    private static void applyMasterEffectParamsInPlace(Bitmap bmp, int[] p) {
        if (bmp == null || p == null || p.length < 8) return;
        final int w = bmp.getWidth();
        final int h = bmp.getHeight();
        if (w < 8 || h < 8) return;

        final float ct = Math.max(-1f, Math.min(1f, p[2] / 100.0f));
        final float st = Math.max(-1f, Math.min(1f, p[3] / 100.0f));
        final float cw = Math.max(-1f, Math.min(1f, p[4] / 100.0f));
        final float cm = Math.max(-1f, Math.min(1f, p[5] / 100.0f));
        final float sh = Math.max(-1f, Math.min(1f, p[6] / 100.0f));
        final float vigAmt = (p[7] > 0) ? 1.0f : 0.0f;

        final boolean doCt = Math.abs(ct) > 0.005f;
        final boolean doSt = Math.abs(st) > 0.005f;
        final boolean doCw = Math.abs(cw) > 0.005f;
        final boolean doCm = Math.abs(cm) > 0.005f;
        final boolean doSh = Math.abs(sh) > 0.005f;
        final boolean doVig = vigAmt > 0.01f;
        if (!doCt && !doSt && !doCw && !doCm && !doSh && !doVig) return;

        final float sg = (st >= 0f) ? (1.0f + st * 0.85f) : (1.0f + st * 0.96f);
        final float cwR = 1.0f + cw * 0.24f, cwG = 1.0f + cw * 0.02f, cwB = 1.0f - cw * 0.24f;
        final float cmR = (cm >= 0f) ? (1.0f + cm * 0.16f) : (1.0f + cm * 0.20f);
        final float cmG = (cm >= 0f) ? (1.0f - cm * 0.18f) : (1.0f - cm * 0.14f);
        final float cmB = (cm >= 0f) ? (1.0f + cm * 0.12f) : (1.0f - cm * 0.08f);
        final float invW = 1.0f / Math.max(1, w - 1);
        final float invH = 1.0f / Math.max(1, h - 1);

        int[] prev = doSh ? new int[w] : null;
        int[] curr = new int[w];
        int[] next = doSh ? new int[w] : null;
        int[] out = new int[w];

        if (doSh) {
            bmp.getPixels(prev, 0, w, 0, 0, w, 1);
            bmp.getPixels(curr, 0, w, 0, 0, w, 1);
        }

        for (int y = 0; y < h; y++) {
            if (doSh) {
                if (y + 1 < h) bmp.getPixels(next, 0, w, 0, y + 1, w, 1);
                else System.arraycopy(curr, 0, next, 0, w);
            } else {
                bmp.getPixels(curr, 0, w, 0, y, w, 1);
            }
            float vy = (y * invH) - 0.5f;
            float vy2 = vy * vy;

            for (int x = 0; x < w; x++) {
                int px = curr[x];
                float r = ((px >> 16) & 0xff) * (1.0f / 255.0f);
                float g = ((px >> 8) & 0xff) * (1.0f / 255.0f);
                float b = (px & 0xff) * (1.0f / 255.0f);
                float rawLuma = doSh ? (0.2126f * r + 0.7152f * g + 0.0722f * b) : 0f;

                if (doCt) {
                    if (ct > 0f) {
                        float sr = r * r * (3f - 2f * r);
                        float sg2 = g * g * (3f - 2f * g);
                        float sb = b * b * (3f - 2f * b);
                        float wCt = ct * 0.65f;
                        r += (sr - r) * wCt;
                        g += (sg2 - g) * wCt;
                        b += (sb - b) * wCt;
                        float lin = 1.0f + ct * 0.30f;
                        r = clamp01((r - 0.5f) * lin + 0.5f);
                        g = clamp01((g - 0.5f) * lin + 0.5f);
                        b = clamp01((b - 0.5f) * lin + 0.5f);
                    } else {
                        float lin = 1.0f + ct * 0.45f;
                        float lift = -ct * 0.06f;
                        r = clamp01((r - 0.5f) * lin + 0.5f + lift * (1f - r));
                        g = clamp01((g - 0.5f) * lin + 0.5f + lift * (1f - g));
                        b = clamp01((b - 0.5f) * lin + 0.5f + lift * (1f - b));
                    }
                }
                if (doSt) {
                    float lum = 0.2126f * r + 0.7152f * g + 0.0722f * b;
                    r = clamp01(lum + (r - lum) * sg);
                    g = clamp01(lum + (g - lum) * sg);
                    b = clamp01(lum + (b - lum) * sg);
                }
                if (doCw) {
                    r = clamp01(r * cwR);
                    g = clamp01(g * cwG);
                    b = clamp01(b * cwB);
                }
                if (doCm) {
                    r = clamp01(r * cmR);
                    g = clamp01(g * cmG);
                    b = clamp01(b * cmB);
                }
                if (doSh && x > 0 && x + 1 < w) {
                    int n1 = prev[x], n2 = next[x], n3 = curr[x - 1], n4 = curr[x + 1];
                    float l1 = (0.2126f * ((n1 >> 16) & 0xff) + 0.7152f * ((n1 >> 8) & 0xff) + 0.0722f * (n1 & 0xff)) * (1.0f / 255.0f);
                    float l2 = (0.2126f * ((n2 >> 16) & 0xff) + 0.7152f * ((n2 >> 8) & 0xff) + 0.0722f * (n2 & 0xff)) * (1.0f / 255.0f);
                    float l3 = (0.2126f * ((n3 >> 16) & 0xff) + 0.7152f * ((n3 >> 8) & 0xff) + 0.0722f * (n3 & 0xff)) * (1.0f / 255.0f);
                    float l4 = (0.2126f * ((n4 >> 16) & 0xff) + 0.7152f * ((n4 >> 8) & 0xff) + 0.0722f * (n4 & 0xff)) * (1.0f / 255.0f);
                    float diff = rawLuma - 0.25f * (l1 + l2 + l3 + l4);
                    float delta = diff * sh * 1.65f;
                    if (delta > 0.22f) delta = 0.22f;
                    else if (delta < -0.22f) delta = -0.22f;
                    r = clamp01(r + delta);
                    g = clamp01(g + delta);
                    b = clamp01(b + delta);
                }
                if (doVig) {
                    float vx = (x * invW) - 0.5f;
                    float dv = (float) Math.sqrt(vx * vx + vy2);
                    if (dv > 0.30f) {
                        float tv = (dv - 0.30f) / (0.88f - 0.30f);
                        if (tv > 1f) tv = 1f;
                        float mvig = 1.0f - (tv * tv * (3f - 2f * tv)) * 0.38f * vigAmt;
                        r *= mvig;
                        g *= mvig;
                        b *= mvig;
                    }
                }
                int ir = (int) (r * 255.0f + 0.5f);
                int ig = (int) (g * 255.0f + 0.5f);
                int ib = (int) (b * 255.0f + 0.5f);
                out[x] = (px & 0xff000000) | (ir << 16) | (ig << 8) | ib;
            }
            bmp.setPixels(out, 0, w, 0, y, w, 1);
            if (doSh) {
                int[] t = prev;
                prev = curr;
                curr = next;
                next = t;
            }
        }
        Log.i(TAG, "applyMasterEffectParamsInPlace: ct=" + p[2] + " sat=" + p[3]
                + " cw=" + p[4] + " cm=" + p[5] + " sh=" + p[6] + " vig=" + p[7]
                + " on " + w + "x" + h);
    }

    private static float clamp01(float v) {
        return v < 0f ? 0f : (v > 1f ? 1f : v);
    }

    private static boolean readMacroModeActive() {
        try {
            Class<?> enh = Class.forName("com.oplus.ocs.camera.common.util.DadaCameraEnhancer");
            Object v = enh.getMethod("getMacroModeEnabled").invoke(null);
            return (v instanceof Boolean) && ((Boolean) v).booleanValue();
        } catch (Throwable ignored) {}
        return false;
    }

    /**
     * Memory-safe optical Soft Light (Pro-Mist highlight halation + dreamy luminous veil)
     * matching DadaPreviewStyle's live GPU viewfinder shader 1:1 (<1 MB extra RAM, ~60ms on 12.5MP).
     */
    private static void applySoftLightInPlace(Bitmap bmp, float strength) {
        if (bmp == null || strength <= 0.01f) return;
        final float sl = Math.max(0f, Math.min(1.25f, strength));
        final int w = bmp.getWidth();
        final int h = bmp.getHeight();
        if (w < 64 || h < 64) return;
        try {
            final int sw = Math.max(64, w / 8);
            final int sh = Math.max(64, h / 8);
            Bitmap small = Bitmap.createScaledBitmap(bmp, sw, sh, true);
            int[] px = new int[sw * sh];
            small.getPixels(px, 0, sw, 0, 0, sw, sh);
            small.recycle();

            // Sprint 20 Section 4: 1:1 optical parity with DadaPreviewStyle 12-tap Pro-Mist shader
            // Extract per-pixel smoothstep highlight bright-pass (luma 0.42..0.90) + full-color soft-focus copy
            float[] hr = new float[sw * sh];
            float[] hg = new float[sw * sh];
            float[] hb = new float[sw * sh];
            float[] srOrig = new float[sw * sh];
            float[] sgOrig = new float[sw * sh];
            float[] sbOrig = new float[sw * sh];
            for (int i = 0; i < px.length; i++) {
                int c = px[i];
                float r = ((c >> 16) & 0xff) / 255.0f;
                float g = ((c >> 8) & 0xff) / 255.0f;
                float b = (c & 0xff) / 255.0f;
                srOrig[i] = r;
                sgOrig[i] = g;
                sbOrig[i] = b;
                float y = 0.2126f * r + 0.7152f * g + 0.0722f * b;
                float t = (y - 0.42f) / 0.48f;
                if (t < 0f) t = 0f; else if (t > 1f) t = 1f;
                float hl = t * t * (3f - 2f * t);
                hr[i] = r * hl * 1.06f;
                hg[i] = g * hl * 1.02f;
                hb[i] = b * hl * 0.96f;
            }
            // 3 separable box-blur passes (Gaussian approx) with spread scaled dynamically by Weak/Medium/Strong
            float[] tmpR = new float[sw * sh];
            float[] tmpG = new float[sw * sh];
            float[] tmpB = new float[sw * sh];
            float spreadScale = 0.68f + 0.74f * Math.min(1f, sl / 1.18f);
            int baseRad = Math.max(4, Math.min(12, sw / 52));
            int rad = Math.max(3, Math.min(16, Math.round(baseRad * spreadScale)));
            for (int pass = 0; pass < 3; pass++) {
                // Horizontal
                for (int y = 0; y < sh; y++) {
                    int rowOff = y * sw;
                    float sr = 0, sg = 0, sb = 0;
                    int win = 2 * rad + 1;
                    for (int k = -rad; k <= rad; k++) {
                        int xi = Math.max(0, Math.min(sw - 1, k));
                        sr += hr[rowOff + xi]; sg += hg[rowOff + xi]; sb += hb[rowOff + xi];
                    }
                    for (int x = 0; x < sw; x++) {
                        tmpR[rowOff + x] = sr / win;
                        tmpG[rowOff + x] = sg / win;
                        tmpB[rowOff + x] = sb / win;
                        int xOut = Math.max(0, x - rad);
                        int xIn = Math.min(sw - 1, x + rad + 1);
                        sr += hr[rowOff + xIn] - hr[rowOff + xOut];
                        sg += hg[rowOff + xIn] - hg[rowOff + xOut];
                        sb += hb[rowOff + xIn] - hb[rowOff + xOut];
                    }
                }
                // Vertical
                for (int x = 0; x < sw; x++) {
                    float sr = 0, sg = 0, sb = 0;
                    int win = 2 * rad + 1;
                    for (int k = -rad; k <= rad; k++) {
                        int yi = Math.max(0, Math.min(sh - 1, k)) * sw + x;
                        sr += tmpR[yi]; sg += tmpG[yi]; sb += tmpB[yi];
                    }
                    for (int y = 0; y < sh; y++) {
                        int idx = y * sw + x;
                        hr[idx] = sr / win; hg[idx] = sg / win; hb[idx] = sb / win;
                        int yOut = Math.max(0, y - rad) * sw + x;
                        int yIn = Math.min(sh - 1, y + rad + 1) * sw + x;
                        sr += tmpR[yIn] - tmpR[yOut];
                        sg += tmpG[yIn] - tmpG[yOut];
                        sb += tmpB[yIn] - tmpB[yOut];
                    }
                }
            }

            // Stream full-res rows with bilinear bloom lookup + optical soft-focus micro-diffusion + dreamy veil
            int[] row = new int[w];
            float scaleX = (float) (sw - 1) / Math.max(1, w - 1);
            float scaleY = (float) (sh - 1) / Math.max(1, h - 1);
            float softMix = Math.min(0.24f, 0.14f * sl * sl);
            float keep = 1.0f - 0.09f * sl;
            float veilR = 0.036f * sl * sl;
            float veilG = 0.032f * sl * sl;
            float veilB = 0.028f * sl * sl;
            float bloomGain = 0.98f * sl;
            for (int y = 0; y < h; y++) {
                bmp.getPixels(row, 0, w, 0, y, w, 1);
                float fy = y * scaleY;
                int y0 = (int) fy;
                int y1 = Math.min(sh - 1, y0 + 1);
                float dy = fy - y0;
                int ro0 = y0 * sw;
                int ro1 = y1 * sw;
                for (int x = 0; x < w; x++) {
                    float fx = x * scaleX;
                    int x0 = (int) fx;
                    int x1 = Math.min(sw - 1, x0 + 1);
                    float dx = fx - x0;
                    float w00 = (1f - dx) * (1f - dy);
                    float w10 = dx * (1f - dy);
                    float w01 = (1f - dx) * dy;
                    float w11 = dx * dy;
                    float br = Math.min(0.90f, (hr[ro0 + x0] * w00 + hr[ro0 + x1] * w10 + hr[ro1 + x0] * w01 + hr[ro1 + x1] * w11) * bloomGain);
                    float bg = Math.min(0.90f, (hg[ro0 + x0] * w00 + hg[ro0 + x1] * w10 + hg[ro1 + x0] * w01 + hg[ro1 + x1] * w11) * bloomGain);
                    float bb = Math.min(0.90f, (hb[ro0 + x0] * w00 + hb[ro0 + x1] * w10 + hb[ro1 + x0] * w01 + hb[ro1 + x1] * w11) * bloomGain);

                    int c = row[x];
                    float cr = ((c >> 16) & 0xff) / 255.0f;
                    float cg = ((c >> 8) & 0xff) / 255.0f;
                    float cb = (c & 0xff) / 255.0f;
                    if (softMix > 0.005f) {
                        float srSoft = srOrig[ro0 + x0] * w00 + srOrig[ro0 + x1] * w10 + srOrig[ro1 + x0] * w01 + srOrig[ro1 + x1] * w11;
                        float sgSoft = sgOrig[ro0 + x0] * w00 + sgOrig[ro0 + x1] * w10 + sgOrig[ro1 + x0] * w01 + sgOrig[ro1 + x1] * w11;
                        float sbSoft = sbOrig[ro0 + x0] * w00 + sbOrig[ro0 + x1] * w10 + sbOrig[ro1 + x0] * w01 + sbOrig[ro1 + x1] * w11;
                        cr += (srSoft - cr) * softMix;
                        cg += (sgSoft - cg) * softMix;
                        cb += (sbSoft - cb) * softMix;
                    }
                    float vr = Math.min(1f, cr * keep + veilR);
                    float vg = Math.min(1f, cg * keep + veilG);
                    float vb = Math.min(1f, cb * keep + veilB);

                    float or = 1f - (1f - vr) * (1f - br);
                    float og = 1f - (1f - vg) * (1f - bg);
                    float ob = 1f - (1f - vb) * (1f - bb);
                    int ir = Math.max(0, Math.min(255, (int) (or * 255f + 0.5f)));
                    int ig = Math.max(0, Math.min(255, (int) (og * 255f + 0.5f)));
                    int ib = Math.max(0, Math.min(255, (int) (ob * 255f + 0.5f)));
                    row[x] = 0xff000000 | (ir << 16) | (ig << 8) | ib;
                }
                bmp.setPixels(row, 0, w, 0, y, w, 1);
            }
            Log.i(TAG, "applySoftLightInPlace: applied Pro-Mist bloom (sl="
                    + String.format(Locale.US, "%.2f", sl) + ", rad=" + rad + ") to " + w + "x" + h);
        } catch (Throwable t) {
            Log.w(TAG, "applySoftLightInPlace err: " + t);
        }
    }

    /**
     * Rolling 3-row luminance micro-detail clarity for 60mm Floating Telephoto Macro shots (zero chroma halo).
     */
    private static void applyMacroDetailInPlace(Bitmap bmp) {
        if (bmp == null) return;
        final int w = bmp.getWidth();
        final int h = bmp.getHeight();
        if (w < 16 || h < 16) return;
        try {
            int[] prev = new int[w];
            int[] curr = new int[w];
            int[] next = new int[w];
            int[] out = new int[w];
            bmp.getPixels(prev, 0, w, 0, 0, w, 1);
            bmp.getPixels(curr, 0, w, 0, 0, w, 1);
            for (int y = 0; y < h; y++) {
                if (y + 1 < h) bmp.getPixels(next, 0, w, 0, y + 1, w, 1);
                else System.arraycopy(curr, 0, next, 0, w);
                for (int x = 0; x < w; x++) {
                    int c = curr[x];
                    if (x == 0 || x == w - 1) {
                        out[x] = c;
                        continue;
                    }
                    int r = (c >> 16) & 0xff, g = (c >> 8) & 0xff, b = c & 0xff;
                    int lc = (54 * r + 183 * g + 19 * b) >> 8;
                    int lp = (54 * ((prev[x] >> 16) & 0xff) + 183 * ((prev[x] >> 8) & 0xff) + 19 * (prev[x] & 0xff)) >> 8;
                    int ln = (54 * ((next[x] >> 16) & 0xff) + 183 * ((next[x] >> 8) & 0xff) + 19 * (next[x] & 0xff)) >> 8;
                    int ll = (54 * ((curr[x - 1] >> 16) & 0xff) + 183 * ((curr[x - 1] >> 8) & 0xff) + 19 * (curr[x - 1] & 0xff)) >> 8;
                    int lr = (54 * ((curr[x + 1] >> 16) & 0xff) + 183 * ((curr[x + 1] >> 8) & 0xff) + 19 * (curr[x + 1] & 0xff)) >> 8;
                    int avg = (lp + ln + ll + lr) >> 2;
                    int diff = lc - avg;
                    if (Math.abs(diff) < 3) {
                        out[x] = c;
                        continue;
                    }
                    int delta = Math.max(-18, Math.min(18, (diff * 45) / 100));
                    int nr = Math.max(0, Math.min(255, r + delta));
                    int ng = Math.max(0, Math.min(255, g + delta));
                    int nb = Math.max(0, Math.min(255, b + delta));
                    out[x] = 0xff000000 | (nr << 16) | (ng << 8) | nb;
                }
                bmp.setPixels(out, 0, w, 0, y, w, 1);
                int[] t = prev; prev = curr; curr = next; next = t;
            }
            Log.i(TAG, "applyMacroDetailInPlace: enhanced close-focus micro-detail on " + w + "x" + h);
        } catch (Throwable t) {
            Log.w(TAG, "applyMacroDetailInPlace err: " + t);
        }
    }

    public static boolean isNaturalStyleActive(Context ctx) {
        if (ctx == null) return false;
        String dualStyle = readCameraPref(ctx, "pref_dual_style_key", "0");
        return "1".equals(dualStyle) || "2".equals(dualStyle);
    }

    private static boolean isWatermarkEnabled(Context ctx) {
        String[] keys = {
                "pref_watermark_capture_switch_key",
                "pref_ai_master_watermark_photo_open_state",
                "pref_hasselblad_watermark_function_key",
                "pref_watermark_function_key"
        };
        for (String k : keys) {
            String v = readCameraPref(ctx, k, null);
            if ("on".equalsIgnoreCase(v) || "true".equalsIgnoreCase(v) || "1".equals(v)) {
                return true;
            }
        }
        return false;
    }

    private static String readDataManagerField(String clsName, String fieldName, Object defVal) {
        try {
            Class<?> dmCls = Class.forName("com.oplus.camera.data.DataManager");
            Object dm = dmCls.getMethod("getInstance").invoke(null);
            if (dm != null) {
                Object dataKey = Class.forName(clsName).getField(fieldName).get(null);
                if (dataKey != null) {
                    Class<?> dkCls = Class.forName("com.oplus.camera.data.DataKey");
                    Object val = dmCls.getMethod("b", dkCls, Object.class).invoke(dm, dataKey, defVal);
                    if (val != null) {
                        return String.valueOf(val);
                    }
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "readDataManagerField(" + clsName + "." + fieldName + ") err: " + t);
        }
        return null;
    }

    private static String readCameraPref(Context ctx, String key, String defVal) {
        String dmVal = null;
        if ("pref_dual_style_key".equals(key)) {
            dmVal = readDataManagerField("dd.d", "a", defVal != null ? defVal : "0");
        } else if ("pref_watermark_capture_switch_key".equals(key)) {
            dmVal = readDataManagerField("p9.d", "z1", "off");
        } else if ("pref_ai_master_watermark_photo_open_state".equals(key)) {
            dmVal = readDataManagerField("p9.d", "m1", Boolean.FALSE);
        } else if ("pref_hasselblad_watermark_function_key".equals(key)) {
            dmVal = readDataManagerField("p9.d", "k2", "off");
        } else if ("pref_watermark_function_key".equals(key)) {
            dmVal = readDataManagerField("p9.d", "f2", "off");
        } else if ("pref_camera_photo_ratio_key".equals(key)) {
            dmVal = readDataManagerField("xd.c", "b", defVal != null ? defVal : "standard");
        }
        if (dmVal != null && !dmVal.isEmpty()) {
            return dmVal;
        }

        String[] prefNames = {
                ctx.getPackageName() + "_preferences",
                ctx.getPackageName() + "_preferences_0",
                ctx.getPackageName() + "_preferences_1",
                "camera_setting_default",
                "camera_setting_0",
                "camera_setting_1"
        };
        for (String name : prefNames) {
            try {
                SharedPreferences sp = ctx.getSharedPreferences(name, Context.MODE_PRIVATE);
                if (sp != null && sp.contains(key)) {
                    Map<String, ?> all = sp.getAll();
                    Object val = all.get(key);
                    if (val != null) {
                        return String.valueOf(val);
                    }
                }
            } catch (Throwable ignored) {}
        }
        return defVal;
    }

    static void purgeAppPendingRowsAsync(final Context ctx, final String tag) {
        if (ctx == null) return;
        final Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    purgeAppPendingRows(app.getContentResolver(), tag);
                } catch (Throwable ignored) {}
            }
        }, "dada-purge").start();
    }

    static void purgeAppPendingRows(ContentResolver cr, String tag) {
        if (cr == null) return;
        Cursor c = null;
        int deleted = 0;
        try {
            // 1. Purge abandoned is_pending=1 0-byte APS placeholders (IMG2*)
            Bundle q = new Bundle();
            q.putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_ONLY);
            q.putString(ContentResolver.QUERY_ARG_SQL_SELECTION,
                    "relative_path=? AND _display_name LIKE 'IMG2%' AND (_size IS NULL OR _size=0)");
            q.putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, new String[]{"DCIM/Camera/"});
            c = cr.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, new String[]{"_id"}, q, null);
            if (c != null) {
                while (c.moveToNext()) {
                    Uri u = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, c.getLong(0));
                    deleted += cr.delete(u, null, null);
                }
                c.close();
                c = null;
            }

            // 2. Purge any non-pending 0-byte _quick.JPG ghosts left by interrupted/force-closed sessions
            Bundle q2 = new Bundle();
            q2.putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_EXCLUDE);
            q2.putString(ContentResolver.QUERY_ARG_SQL_SELECTION,
                    "relative_path=? AND _display_name LIKE 'IMG2%_quick%' AND (_size IS NULL OR _size=0)");
            q2.putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, new String[]{"DCIM/Camera/"});
            c = cr.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, new String[]{"_id"}, q2, null);
            if (c != null) {
                while (c.moveToNext()) {
                    Uri u = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, c.getLong(0));
                    deleted += cr.delete(u, null, null);
                }
            }
            if (deleted > 0) {
                Log.w(TAG, "purge(" + tag + "): deleted " + deleted + " abandoned 0B/pending ghost row(s)");
            }
        } catch (Throwable t) {
            Log.w(TAG, "purge(" + tag + ") failed", t);
        } finally {
            if (c != null) c.close();
        }
    }

    static float readLastZoomRatio() {
        float halZ = 1.0f;
        try {
            Class<?> c = Class.forName("com.oplus.ocs.camera.common.util.Util");
            halZ = c.getField("sDadaLastZoomRatio").getFloat(null);
        } catch (Throwable ignored) {}
        if (halZ >= 9.5f) {
            try {
                Class<?> ps = Class.forName("com.oplus.camera.common.gl.DadaPreviewStyle");
                float uiZ = ps.getField("sUiZoomRatio").getFloat(null);
                if (uiZ > halZ && uiZ <= 30.05f) {
                    return uiZ;
                }
            } catch (Throwable ignored) {}
        }
        return halZ;
    }

    private static int readTelemetryInt(String field, int def) {
        try {
            Class<?> c = Class.forName("com.oplus.ocs.camera.common.util.DadaTelemetry");
            return c.getField(field).getInt(null);
        } catch (Throwable t) {
            return def;
        }
    }

    private static long readTelemetryLong(String field, long def) {
        try {
            Class<?> c = Class.forName("com.oplus.ocs.camera.common.util.DadaTelemetry");
            return c.getField(field).getLong(null);
        } catch (Throwable t) {
            return def;
        }
    }

    private static float readTelemetryFloat(String field, float def) {
        try {
            Class<?> c = Class.forName("com.oplus.ocs.camera.common.util.DadaTelemetry");
            return c.getField(field).getFloat(null);
        } catch (Throwable t) {
            return def;
        }
    }

    /**
     * Optical parallax alignment crop for Xiaomi 15 2.6x Tele (cid=4 -> cid=2 Wide center alignment),
     * matching DadaPreviewStyle.adjustTextureMatrix() 1:1 with zero black borders.
     */
    private static Bitmap applyTeleParallaxCrop(Bitmap src) {
        if (src == null) return null;
        int w = src.getWidth();
        int h = src.getHeight();
        if (w < 640 || h < 640) return src;
        final float scale = 1.11f;
        // Portrait (h > w): calibrated 1:1 with DadaPreviewStyle (dx=-0.010, dy=-0.041); Landscape rotates 90 deg
        float dx = (h >= w) ? -0.010f : -0.041f;
        float dy = (h >= w) ? -0.041f : +0.010f;
        int cropW = Math.round(w / scale);
        int cropH = Math.round(h / scale);
        int left = Math.round((0.5f + dx) * w - cropW * 0.5f);
        int top = Math.round((0.5f + dy) * h - cropH * 0.5f);
        if (left < 0) left = 0;
        if (top < 0) top = 0;
        if (left + cropW > w) left = w - cropW;
        if (top + cropH > h) top = h - cropH;
        try {
            Bitmap dst = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(dst);
            Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
            android.graphics.Rect sr = new android.graphics.Rect(left, top, left + cropW, top + cropH);
            android.graphics.Rect dr = new android.graphics.Rect(0, 0, w, h);
            c.drawBitmap(src, sr, dr, p);
            Log.i(TAG, "applyTeleParallaxCrop: " + w + "x" + h + " crop=[" + left + "," + top + " " + cropW + "x" + cropH + "]");
            return dst;
        } catch (Throwable t) {
            Log.w(TAG, "applyTeleParallaxCrop failed: " + t);
            return src;
        }
    }

    private static boolean readNightModeActive() {
        try {
            Class<?> c = Class.forName("com.oplus.ocs.camera.common.util.DadaCameraEnhancer");
            return c.getField("sIsNightMode").getBoolean(null);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Memory-safe in-place low-light Night pipeline (3-row rolling edge-preserving shadow denoise
     * + smooth shadow-lifting LUT with highlight roll-off protection + subtle warm-neutral clarity).
     * Peak extra RAM < 2 MB; produces genuine measurable shadow brightness lift & cleaner darks.
     */
    private static void applyNightEnhanceInPlace(Bitmap bmp) {
        final int w = bmp.getWidth();
        final int h = bmp.getHeight();
        if (w <= 2 || h <= 2) return;

        // 1. Build 256-entry shadow-lifting Night LUT (lifts shadows/mid-shadows cleanly, protects highlights)
        final int[] lut = new int[256];
        for (int i = 0; i < 256; i++) {
            double u = i / 255.0;
            // Smooth shadow lift: +20..35 luma in shadows while keeping 0 anchored and 255 unclipped
            double lift = 0.62 * Math.pow(u, 0.68) + 0.38 * u;
            // Gentle mid-tone S-curve to preserve depth and prevent flatness
            double s = lift * lift * (3.0 - 2.0 * lift);
            double y = 0.88 * lift + 0.12 * s;
            int v = (int) Math.round(y * 255.0);
            lut[i] = v < 0 ? 0 : (v > 255 ? 255 : v);
        }

        // 2. Rolling 3-row edge-preserving dark-region denoise + shadow lift + mild saturation balance
        int[] prev = new int[w];
        int[] curr = new int[w];
        int[] next = new int[w];
        int[] out = new int[w];

        bmp.getPixels(prev, 0, w, 0, 0, w, 1);
        bmp.getPixels(curr, 0, w, 0, 0, w, 1);

        for (int y = 0; y < h; y++) {
            if (y + 1 < h) {
                bmp.getPixels(next, 0, w, 0, y + 1, w, 1);
            } else {
                System.arraycopy(curr, 0, next, 0, w);
            }

            for (int x = 0; x < w; x++) {
                int c = curr[x];
                int r = (c >> 16) & 0xff;
                int g = (c >> 8) & 0xff;
                int b = c & 0xff;
                int luma = (54 * r + 183 * g + 19 * b) >> 8;

                // Edge-preserving bilateral-like 5-tap denoise ONLY in dark/shadow pixels (luma < 96)
                if (luma < 96 && x > 0 && x + 1 < w) {
                    int n0 = prev[x], n1 = next[x], n2 = curr[x - 1], n3 = curr[x + 1];
                    int sr = r * 2, sg = g * 2, sb = b * 2, wt = 2;
                    int[] nb = new int[]{n0, n1, n2, n3};
                    for (int k = 0; k < 4; k++) {
                        int nc = nb[k];
                        int nr = (nc >> 16) & 0xff;
                        int ng = (nc >> 8) & 0xff;
                        int nbv = nc & 0xff;
                        int diff = Math.abs(nr - r) + Math.abs(ng - g) + Math.abs(nbv - b);
                        if (diff < 48) {
                            sr += nr; sg += ng; sb += nbv; wt++;
                        }
                    }
                    r = sr / wt;
                    g = sg / wt;
                    b = sb / wt;
                }

                // Shadow lift LUT
                int lr = lut[r];
                int lg = lut[g];
                int lb = lut[b];

                // Mild saturation retention (1.12x) so lifted shadows don't look washed out
                int nl = (54 * lr + 183 * lg + 19 * lb) >> 8;
                lr = nl + (((lr - nl) * 112) / 100);
                lg = nl + (((lg - nl) * 112) / 100);
                lb = nl + (((lb - nl) * 110) / 100);
                if (lr < 0) lr = 0; else if (lr > 255) lr = 255;
                if (lg < 0) lg = 0; else if (lg > 255) lg = 255;
                if (lb < 0) lb = 0; else if (lb > 255) lb = 255;

                out[x] = 0xff000000 | (lr << 16) | (lg << 8) | lb;
            }
            bmp.setPixels(out, 0, w, 0, y, w, 1);

            int[] tmp = prev;
            prev = curr;
            curr = next;
            next = tmp;
        }
        Log.i(TAG, "applyNightEnhanceInPlace: enhanced " + w + "x" + h + " low-light shadow lift + denoise");
    }

    /**
     * In-place single-row-buffer trilinear 3D LUT (32^3 or 16^3 RGBA) + analytic fallback filter pass.
     * Matches DadaPreviewStyle GPU viewfinder shader 1:1 and composes cleanly on top of Natural / Vibrant.
     */
    private static String applyActiveFilterInPlace(Bitmap bmp, float intensity01) {
        if (bmp == null) return "default";
        final float blend = Math.max(0f, Math.min(1f, intensity01));
        if (blend <= 0.001f) return "default(int0)";
        String name = "default";
        byte[] lut = null;
        int dim = 0;
        int fb = 0;
        try {
            Class<?> ps = Class.forName("com.oplus.camera.common.gl.DadaPreviewStyle");
            Object nmObj = ps.getMethod("getActiveFilterName").invoke(null);
            if (nmObj instanceof String) name = (String) nmObj;
            Object rawObj = ps.getMethod("getActiveLutRaw").invoke(null);
            if (rawObj instanceof byte[]) lut = (byte[]) rawObj;
            Object dimObj = ps.getMethod("getActiveLutDim").invoke(null);
            if (dimObj instanceof Integer) dim = ((Integer) dimObj).intValue();
            Object fbObj = ps.getMethod("getFallbackFilterId").invoke(null);
            if (fbObj instanceof Integer) fb = ((Integer) fbObj).intValue();
        } catch (Throwable ignored) {
            return "default";
        }
        if ((lut == null || dim <= 1) && fb <= 0) return "default";

        final int w = bmp.getWidth();
        final int h = bmp.getHeight();
        int[] row = new int[w];
        if (lut != null && dim > 1 && lut.length >= dim * dim * dim * 4) {
            final float scale = (float) (dim - 1) / 255.0f;
            final int maxI = dim - 1;
            final int plane = dim * dim;
            for (int y = 0; y < h; y++) {
                bmp.getPixels(row, 0, w, 0, y, w, 1);
                for (int x = 0; x < w; x++) {
                    int px = row[x];
                    float fr = ((px >> 16) & 0xff) * scale;
                    float fg = ((px >> 8) & 0xff) * scale;
                    float fbv = (px & 0xff) * scale;
                    int r0 = (int) fr; int r1 = (r0 < maxI) ? (r0 + 1) : maxI; float dr = fr - r0;
                    int g0 = (int) fg; int g1 = (g0 < maxI) ? (g0 + 1) : maxI; float dg = fg - g0;
                    int b0 = (int) fbv; int b1 = (b0 < maxI) ? (b0 + 1) : maxI; float db = fbv - b0;

                    int i000 = (b0 * plane + g0 * dim + r0) * 4;
                    int i100 = (b0 * plane + g0 * dim + r1) * 4;
                    int i010 = (b0 * plane + g1 * dim + r0) * 4;
                    int i110 = (b0 * plane + g1 * dim + r1) * 4;
                    int i001 = (b1 * plane + g0 * dim + r0) * 4;
                    int i101 = (b1 * plane + g0 * dim + r1) * 4;
                    int i011 = (b1 * plane + g1 * dim + r0) * 4;
                    int i111 = (b1 * plane + g1 * dim + r1) * 4;

                    float or = trilerp(lut, i000, i100, i010, i110, i001, i101, i011, i111, 0, dr, dg, db);
                    float og = trilerp(lut, i000, i100, i010, i110, i001, i101, i011, i111, 1, dr, dg, db);
                    float ob = trilerp(lut, i000, i100, i010, i110, i001, i101, i011, i111, 2, dr, dg, db);
                    if (blend < 0.999f) {
                        int sr0 = (px >> 16) & 0xff;
                        int sg0 = (px >> 8) & 0xff;
                        int sb0 = px & 0xff;
                        or = sr0 + (or - sr0) * blend;
                        og = sg0 + (og - sg0) * blend;
                        ob = sb0 + (ob - sb0) * blend;
                    }
                    int ir = Math.max(0, Math.min(255, (int) (or + 0.5f)));
                    int ig = Math.max(0, Math.min(255, (int) (og + 0.5f)));
                    int ib = Math.max(0, Math.min(255, (int) (ob + 0.5f)));
                    row[x] = (px & 0xff000000) | (ir << 16) | (ig << 8) | ib;
                }
                bmp.setPixels(row, 0, w, 0, y, w, 1);
            }
            Log.i(TAG, "applyActiveFilterInPlace: applied 3D LUT " + name + " (" + dim + "^3) to " + w + "x" + h);
            return name + "(" + dim + "^3)";
        }

        for (int y = 0; y < h; y++) {
            bmp.getPixels(row, 0, w, 0, y, w, 1);
            for (int x = 0; x < w; x++) {
                int px = row[x];
                float r = ((px >> 16) & 0xff) / 255.0f;
                float g = ((px >> 8) & 0xff) / 255.0f;
                float b = (px & 0xff) / 255.0f;
                float or = r, og = g, ob = b;
                if (fb == 1) {
                    float lum = 0.30f * r + 0.59f * g + 0.11f * b;
                    float sc = lum * lum * (3.0f - 2.0f * lum);
                    lum = lum + (sc - lum) * 0.35f;
                    or = og = ob = lum;
                } else if (fb == 2) {
                    float wr = r * 1.10f + 0.02f, wg = g * 1.02f + 0.01f, wb = b * 0.84f;
                    float lum = 0.2126f * wr + 0.7152f * wg + 0.0722f * wb;
                    or = lum + (wr - lum) * 1.08f; og = lum + (wg - lum) * 1.08f; ob = lum + (wb - lum) * 1.08f;
                } else if (fb == 3) {
                    float kr = r * 0.88f, kg = g * 1.01f + 0.01f, kb = b * 1.14f + 0.02f;
                    float lum = 0.2126f * kr + 0.7152f * kg + 0.0722f * kb;
                    or = lum + (kr - lum) * 0.85f; og = lum + (kg - lum) * 0.85f; ob = lum + (kb - lum) * 0.85f;
                } else if (fb == 4) {
                    float er = r * 0.92f, eg = g * 1.08f + 0.015f, eb = b * 0.96f + 0.01f;
                    float lum = 0.2126f * er + 0.7152f * eg + 0.0722f * eb;
                    or = lum + (er - lum) * 1.12f; og = lum + (eg - lum) * 1.12f; ob = lum + (eb - lum) * 1.12f;
                } else if (fb == 5) {
                    r = r + (r * r * (3.0f - 2.0f * r) - r) * 0.28f;
                    g = g + (g * g * (3.0f - 2.0f * g) - g) * 0.28f;
                    b = b + (b * b * (3.0f - 2.0f * b) - b) * 0.28f;
                    float lum = 0.2126f * r + 0.7152f * g + 0.0722f * b;
                    or = lum + (r - lum) * 1.38f; og = lum + (g - lum) * 1.38f; ob = lum + (b - lum) * 1.38f;
                } else if (fb == 6) {
                    or = (r + (0.5f - r) * -0.04f) * 0.90f + 0.07f;
                    og = (g + (0.5f - g) * -0.04f) * 0.90f + 0.055f;
                    ob = (b + (0.5f - b) * -0.04f) * 0.90f + 0.06f;
                } else if (fb == 7) {
                    float lum = 0.2126f * r + 0.7152f * g + 0.0722f * b;
                    or = (lum + (r - lum) * 0.72f) * 1.16f + 0.04f * (1.0f - lum);
                    og = (lum + (g - lum) * 0.72f) * 1.01f + 0.09f * (1.0f - lum);
                    ob = (lum + (b - lum) * 0.72f) * 0.74f + 0.12f * (1.0f - lum);
                }
                if (blend < 0.999f) {
                    or = r + (or - r) * blend;
                    og = g + (og - g) * blend;
                    ob = b + (ob - b) * blend;
                }
                int ir = Math.max(0, Math.min(255, (int) (or * 255.0f + 0.5f)));
                int ig = Math.max(0, Math.min(255, (int) (og * 255.0f + 0.5f)));
                int ib = Math.max(0, Math.min(255, (int) (ob * 255.0f + 0.5f)));
                row[x] = (px & 0xff000000) | (ir << 16) | (ig << 8) | ib;
            }
            bmp.setPixels(row, 0, w, 0, y, w, 1);
        }
        Log.i(TAG, "applyActiveFilterInPlace: applied fallback #" + fb + " (" + name + ") to " + w + "x" + h);
        return name + "(fb" + fb + ")";
    }

    private static float trilerp(byte[] lut, int i000, int i100, int i010, int i110,
                                 int i001, int i101, int i011, int i111,
                                 int ch, float dr, float dg, float db) {
        float c000 = lut[i000 + ch] & 0xff;
        float c100 = lut[i100 + ch] & 0xff;
        float c010 = lut[i010 + ch] & 0xff;
        float c110 = lut[i110 + ch] & 0xff;
        float c001 = lut[i001 + ch] & 0xff;
        float c101 = lut[i101 + ch] & 0xff;
        float c011 = lut[i011 + ch] & 0xff;
        float c111 = lut[i111 + ch] & 0xff;
        float c00 = c000 + (c100 - c000) * dr;
        float c10 = c010 + (c110 - c010) * dr;
        float c01 = c001 + (c101 - c001) * dr;
        float c11 = c011 + (c111 - c011) * dr;
        float c0 = c00 + (c10 - c00) * dg;
        float c1 = c01 + (c11 - c01) * dg;
        return c0 + (c1 - c0) * db;
    }

    private static int toExifOrientation(int degrees) {
        if (degrees == 90) return 6;
        if (degrees == 180) return 3;
        if (degrees == 270) return 8;
        return 1;
    }

    /**
     * Section 6: Native DNG encoder for MASTER mode RAW / URAW / 50MP RAW captures.
     * Uses Android's hardware DngCreator (automatically hooked by ROM's DadaRtFix for:
     *  - 8192x6144 50MP RAW full-res active/pixel array metadata fallback,
     *  - Ultra RAW blackLevel=0 / whiteLevel=16383 when description="Xiaomi Ultra RAW").
     * Writes atomically via MediaStore IS_PENDING=1 -> 0 with ZERO 0 B / 691KP ghosts.
     */
    public static void saveRawDng(Context ctx, byte[] rawBytes, int w, int h,
                                  int rowStride, int pixStride, boolean isUltraRaw, long ts) {
        if (ctx == null || rawBytes == null || rawBytes.length < 100000 || w < 1000 || h < 1000) {
            return;
        }
        long t0 = android.os.SystemClock.uptimeMillis();
        Uri uri = null;
        try {
            android.hardware.camera2.CameraManager cm =
                    (android.hardware.camera2.CameraManager) ctx.getSystemService(Context.CAMERA_SERVICE);
            if (cm == null) return;

            Class<?> telCls = Class.forName("com.oplus.ocs.camera.common.util.DadaTelemetry");
            Object resObj = telCls.getField("sLastTotalResult").get(null);
            Object pidObj = telCls.getField("sActivePhysicalId").get(null);
            if (!(resObj instanceof android.hardware.camera2.TotalCaptureResult)) {
                Log.e(TAG, "saveRawDng: sLastTotalResult unavailable");
                return;
            }
            android.hardware.camera2.TotalCaptureResult res =
                    (android.hardware.camera2.TotalCaptureResult) resObj;
            String camId = (w >= 8000) ? "2" : (pidObj != null && !String.valueOf(pidObj).isEmpty() ? String.valueOf(pidObj) : "0");
            android.hardware.camera2.CameraCharacteristics chars;
            try {
                chars = cm.getCameraCharacteristics(camId);
            } catch (Throwable ignored) {
                camId = "0";
                chars = cm.getCameraCharacteristics("0");
            }

            // Repack tight if rowStride > w*2 (DngCreator.writeByteBuffer expects packed 16-bit rows)
            byte[] packed = rawBytes;
            int expectRow = w * 2;
            if (rowStride > expectRow && rawBytes.length >= rowStride * h) {
                packed = new byte[expectRow * h];
                for (int r = 0; r < h; r++) {
                    System.arraycopy(rawBytes, r * rowStride, packed, r * expectRow, expectRow);
                }
            }

            String prefix = isUltraRaw ? "IMG_URAW_" : "IMG_RAW_";
            String fname = prefix + System.currentTimeMillis() + ".dng";
            ContentResolver cr = ctx.getContentResolver();
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.Images.Media.DISPLAY_NAME, fname);
            cv.put(MediaStore.Images.Media.MIME_TYPE, "image/x-adobe-dng");
            cv.put(MediaStore.Images.Media.RELATIVE_PATH, "DCIM/Camera");
            cv.put(MediaStore.Images.Media.IS_PENDING, 1);
            uri = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
            if (uri == null) {
                Log.e(TAG, "saveRawDng: MediaStore insert failed");
                return;
            }

            Throwable lastErr = null;
            boolean wrote = false;
            String[] tryIds = "0".equals(camId) ? new String[]{"0"} : new String[]{camId, "0"};
            for (String tryId : tryIds) {
                try {
                    android.hardware.camera2.CameraCharacteristics tryChars = cm.getCameraCharacteristics(tryId);
                    try (android.hardware.camera2.DngCreator creator = new android.hardware.camera2.DngCreator(tryChars, res);
                         OutputStream os = cr.openOutputStream(uri, "wt")) {
                        if (os == null) throw new IllegalStateException("openOutputStream returned null");
                        creator.setOrientation(ExifInterface.ORIENTATION_ROTATE_90);
                        if (isUltraRaw) {
                            creator.setDescription("Xiaomi Ultra RAW");
                        }
                        creator.writeInputStream(os, new Size(w, h), new java.io.ByteArrayInputStream(packed), 0L);
                        os.flush();
                    }
                    camId = tryId;
                    wrote = true;
                    break;
                } catch (Throwable t) {
                    lastErr = t;
                    Log.w(TAG, "saveRawDng attempt camId=" + tryId + " err: " + t.getMessage());
                }
            }
            if (!wrote) {
                throw (lastErr != null) ? lastErr : new IllegalStateException("DngCreator write failed");
            }

            ContentValues done = new ContentValues();
            done.put(MediaStore.Images.Media.IS_PENDING, 0);
            cr.update(uri, done, null, null);
            sLastSavedUri = uri;
            sLastSavedMime = "image/x-adobe-dng";
            long dt = android.os.SystemClock.uptimeMillis() - t0;
            Log.i(TAG, "saveRawDng: committed " + fname + " " + w + "x" + h
                    + " camId=" + camId + " ultraRaw=" + isUltraRaw
                    + " rawBytes=" + packed.length + "B uri=" + uri + " dt=" + dt + "ms");
            purgeAppPendingRowsAsync(ctx, "raw_dng_commit");
        } catch (Throwable t) {
            Log.e(TAG, "saveRawDng failed for " + w + "x" + h, t);
            if (uri != null) {
                try { ctx.getContentResolver().delete(uri, null, null); } catch (Throwable ignored) {}
            }
        }
    }
}
