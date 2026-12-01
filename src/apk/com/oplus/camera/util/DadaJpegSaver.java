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
import android.graphics.Shader;
import android.graphics.Typeface;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Bundle;
import android.provider.MediaStore;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.Map;

/**
 * dada v2: Commits YUV->JPEG captures with:
 *  1. Authentic Hasselblad Dual Picture Style grading ("0"=Vibrant, "2"/"1"=Natural/Authentic)
 *  2. Live hardware EXIF telemetry (ISO, Shutter Speed, Aperture, Focal Length) from DadaTelemetry
 *  3. Authentic Hasselblad white bottom-frame Watermark when enabled in OplusCamera settings
 *  4. Instant Gallery URI handoff (sLastSavedUri + one-shot GalleryOpenProvider prewarm)
 */
public final class DadaJpegSaver {
    private static final String TAG = "DadaJpegSaver";
    private static final int MIN_BYTES = 200000;
    private static volatile long sLastTimestamp = -1L;
    public static volatile Uri sLastSavedUri = null;
    public static volatile String sLastSavedMime = "image/jpeg";
    private static volatile boolean sGalleryPrewarmed = false;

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
        synchronized (DadaJpegSaver.class) {
            if (timestamp == sLastTimestamp) {
                Log.w(TAG, "save: duplicate timestamp " + timestamp);
                return;
            }
            sLastTimestamp = timestamp;
        }

        prewarmGalleryOnce(context);

        File tmp = null;
        Uri uri = null;
        try {
            long now = System.currentTimeMillis();

            // 1. Read live hardware EXIF telemetry & lens optics
            BitmapFactory.Options bo = new BitmapFactory.Options();
            bo.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length, bo);
            int rawMax = Math.max(bo.outWidth, bo.outHeight);
            boolean front = (rawMax == 3264);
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
                focal35 = "60";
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

            // 2. Read active Hasselblad Dual Style & Watermark preferences
            String dualStyle = readCameraPref(context, "pref_dual_style_key", "0");
            boolean watermarkOn = isWatermarkEnabled(context);

            byte[] finalBytes = jpeg;
            int finalExifOrient = toExifOrientation(orientation);

            // Apply Hasselblad Picture Style and/or Hasselblad Watermark
            boolean applyStyle = ("0".equals(dualStyle) || "1".equals(dualStyle) || "2".equals(dualStyle));
            if (applyStyle || watermarkOn) {
                Bitmap decoded = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length);
                if (decoded != null) {
                    Bitmap work = decoded;
                    if (watermarkOn && orientation != 0) {
                        Matrix m = new Matrix();
                        m.postRotate(orientation);
                        Bitmap rotated = Bitmap.createBitmap(
                                work, 0, 0, work.getWidth(), work.getHeight(), m, true);
                        if (rotated != work) {
                            work.recycle();
                            work = rotated;
                        }
                        finalExifOrient = 1; // upright baked in for watermark
                    }

                    Bitmap graded = applyHasselbladStyle(work, dualStyle);
                    if (graded != work) {
                        work.recycle();
                        work = graded;
                    }

                    if (watermarkOn) {
                        Bitmap wm = applyHasselbladWatermark(
                                context, work, focal35, apertureF, exposureNs, iso, now);
                        if (wm != work) {
                            work.recycle();
                            work = wm;
                        }
                    }

                    ByteArrayOutputStream baos = new ByteArrayOutputStream(jpeg.length);
                    work.compress(Bitmap.CompressFormat.JPEG, 97, baos);
                    work.recycle();
                    finalBytes = baos.toByteArray();
                }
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

            String name = "IMG_" + now + ".jpg";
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
            Log.i(TAG, "save: committed " + total + "B uri=" + uri + " style=" + dualStyle
                    + " wm=" + watermarkOn + " iso=" + iso + " exp=" + formatShutter(exposureNs));

            purgeAppPendingRows(cr, "now");
        } catch (Throwable t) {
            Log.e(TAG, "save: failed", t);
            if (uri != null) {
                try {
                    context.getContentResolver().delete(uri, null, null);
                } catch (Throwable ignored) {}
            }
        } finally {
            if (tmp != null) {
                tmp.delete();
            }
        }
    }

    /**
     * Two distinctly calibrated Hasselblad Picture Styles:
     *  - "0" (Vibrant): vivid lively color saturation (+24%), crisp lifted highlights, clean punch.
     *  - "2" / "1" (Natural / Crisp / Authentic): deeper medium-format contrast, restrained natural
     *    saturation (-14%), warm analog shadow tone, and subtle radial optical vignette.
     */
    private static Bitmap applyHasselbladStyle(Bitmap src, String style) {
        int w = src.getWidth();
        int h = src.getHeight();
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);

        boolean authentic = "2".equals(style) || "1".equals(style);
        ColorMatrix cm = new ColorMatrix();
        if (!authentic) {
            // Hasselblad Vibrant: lively saturation + crisp bright midtones
            ColorMatrix sat = new ColorMatrix();
            sat.setSaturation(1.26f);
            ColorMatrix tone = new ColorMatrix(new float[]{
                    1.06f, 0f, 0f, 0f, 4f,
                    0f, 1.07f, 0f, 0f, 4f,
                    0f, 0f, 1.09f, 0f, 5f,
                    0f, 0f, 0f, 1f, 0f
            });
            cm.postConcat(sat);
            cm.postConcat(tone);
            p.setColorFilter(new ColorMatrixColorFilter(cm));
            c.drawBitmap(src, 0, 0, p);
        } else {
            // Hasselblad Natural / Authentic: deeper contrast, restrained film saturation, warm shadow roll-off
            ColorMatrix sat = new ColorMatrix();
            sat.setSaturation(0.84f);
            ColorMatrix tone = new ColorMatrix(new float[]{
                    1.14f, 0f, 0f, 0f, -12f,
                    0f, 1.11f, 0f, 0f, -14f,
                    0f, 0f, 1.05f, 0f, -18f,
                    0f, 0f, 0f, 1f, 0f
            });
            cm.postConcat(sat);
            cm.postConcat(tone);
            p.setColorFilter(new ColorMatrixColorFilter(cm));
            c.drawBitmap(src, 0, 0, p);

            // Subtle optical medium-format vignette
            float cx = w * 0.5f;
            float cy = h * 0.5f;
            float radius = (float) Math.hypot(cx, cy);
            Paint vp = new Paint(Paint.ANTI_ALIAS_FLAG);
            vp.setShader(new RadialGradient(
                    cx, cy, radius,
                    new int[]{0x00000000, 0x00000000, 0x48000000},
                    new float[]{0f, 0.58f, 1f},
                    Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, vp);
        }
        return out;
    }

    /**
     * Renders authentic Hasselblad white bottom-frame watermark with live EXIF telemetry:
     * Left:  Xiaomi 15  |  [H] HASSELBLAD
     * Right: 23mm  f/1.62  1/100s  ISO100  /  yyyy.MM.dd HH:mm
     */
    private static Bitmap applyHasselbladWatermark(
            Context ctx, Bitmap src, String focal35, float aperture, long exposureNs, int iso, long nowMs) {
        int w = src.getWidth();
        int h = src.getHeight();
        int barH = Math.max(120, Math.round(Math.min(w, h) * 0.115f));
        Bitmap out = Bitmap.createBitmap(w, h + barH, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        c.drawColor(Color.WHITE);
        c.drawBitmap(src, 0, 0, null);

        Typeface gilroy = null;
        try {
            gilroy = Typeface.createFromAsset(ctx.getAssets(), "fonts/RadomirTinkovGilroy-Medium.otf");
        } catch (Throwable ignored) {}
        Typeface boldTf = gilroy != null ? Typeface.create(gilroy, Typeface.BOLD) : Typeface.DEFAULT_BOLD;
        Typeface regTf = gilroy != null ? gilroy : Typeface.SANS_SERIF;

        float padX = w * 0.048f;
        float topY = h + barH * 0.44f;
        float subY = h + barH * 0.72f;

        // Left: Device model + Hasselblad badge
        Paint pModel = new Paint(Paint.ANTI_ALIAS_FLAG);
        pModel.setColor(0xFF141414);
        pModel.setTypeface(boldTf);
        pModel.setTextSize(barH * 0.27f);
        String modelText = "Xiaomi 15";
        c.drawText(modelText, padX, topY, pModel);

        // Hasselblad signature orange H accent + HASSELBLAD wordmark
        Paint pOrange = new Paint(Paint.ANTI_ALIAS_FLAG);
        pOrange.setColor(0xFFFF6A00);
        pOrange.setTypeface(boldTf);
        pOrange.setTextSize(barH * 0.21f);
        pOrange.setLetterSpacing(0.08f);
        c.drawText("H", padX, subY, pOrange);

        float hAdv = pOrange.measureText("H ");
        Paint pBrand = new Paint(Paint.ANTI_ALIAS_FLAG);
        pBrand.setColor(0xFF555555);
        pBrand.setTypeface(regTf);
        pBrand.setTextSize(barH * 0.175f);
        pBrand.setLetterSpacing(0.16f);
        c.drawText("HASSELBLAD", padX + hAdv, subY, pBrand);

        // Right: Live optical EXIF telemetry (focal length, aperture, shutter speed, ISO)
        String telemetry = focal35 + "mm  f/" + String.format(Locale.US, "%.2f", aperture)
                + "  " + formatShutter(exposureNs) + "  ISO" + iso;
        Paint pExif = new Paint(Paint.ANTI_ALIAS_FLAG);
        pExif.setColor(0xFF1A1A1A);
        pExif.setTypeface(boldTf);
        pExif.setTextSize(barH * 0.225f);
        pExif.setTextAlign(Paint.Align.RIGHT);
        c.drawText(telemetry, w - padX, topY, pExif);

        String ts = new SimpleDateFormat("yyyy.MM.dd  HH:mm", Locale.US).format(new Date(nowMs));
        Paint pDate = new Paint(Paint.ANTI_ALIAS_FLAG);
        pDate.setColor(0xFF888888);
        pDate.setTypeface(regTf);
        pDate.setTextSize(barH * 0.165f);
        pDate.setTextAlign(Paint.Align.RIGHT);
        c.drawText(ts, w - padX, subY, pDate);

        // Subtle vertical divider left of telemetry block
        float telW = pExif.measureText(telemetry);
        float divX = w - padX - telW - barH * 0.20f;
        Paint pDiv = new Paint(Paint.ANTI_ALIAS_FLAG);
        pDiv.setColor(0xFFE0E0E0);
        pDiv.setStrokeWidth(Math.max(2f, barH * 0.012f));
        c.drawLine(divX, h + barH * 0.24f, divX, h + barH * 0.76f, pDiv);

        return out;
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
        // 1. Primary: OplusCamera live in-memory DataManager using exact static DataKey instances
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
        }
        if (dmVal != null && !dmVal.isEmpty()) {
            return dmVal;
        }

        // 2. Fallback: SharedPreferences XML stores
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

    static void purgeAppPendingRows(ContentResolver cr, String tag) {
        Cursor c = null;
        int deleted = 0;
        try {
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
            }
            if (deleted > 0) {
                Log.w(TAG, "purge(" + tag + "): deleted " + deleted + " abandoned pending row(s)");
            }
        } catch (Throwable t) {
            Log.w(TAG, "purge(" + tag + ") failed", t);
        } finally {
            if (c != null) c.close();
        }
    }

    private static float readLastZoomRatio() {
        try {
            Class<?> c = Class.forName("com.oplus.ocs.camera.common.util.Util");
            return c.getField("sDadaLastZoomRatio").getFloat(null);
        } catch (Throwable t) {
            return 1.0f;
        }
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

    private static int toExifOrientation(int degrees) {
        if (degrees == 90) return 6;
        if (degrees == 180) return 3;
        if (degrees == 270) return 8;
        return 1;
    }
}
