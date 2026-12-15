package com.oplus.camera.common.gl;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.content.res.TypedArray;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.TonemapCurve;
import android.opengl.EGL14;
import android.opengl.EGLContext;
import android.opengl.GLES20;
import android.opengl.GLES30;
import android.opengl.GLUtils;
import android.opengl.Matrix;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.Log;
import android.util.SparseArray;
import android.util.TypedValue;
import android.view.Choreographer;
import android.view.Display;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * dada v7: Real-time Hardware ISP + GPU Hasselblad Dual Picture Style live viewfinder grading.
 *
 * 1. Hardware Spectra ISP TonemapCurve (works on direct SurfaceView & OplusGLSurfaceView at 60fps
 *    with AE/AWB preserved 100%, zero extra GPU copy):
 *    - applyToConfig(fg, style): called at preview startup in BaseMode.smali (Lcb/q;->v).
 *    - applyToOneCamera(a1, style): called instantaneously on Vibrant <-> Natural toggle in
 *      BaseMode.smali (onDataChanged -> Lcb/a1;->y + Lcb/a1;->f).
 * 2. GPU GLSL 300 es fallback hook (y0.h / y0.s) for any GL-composited preview modes.
 */
public final class DadaPreviewStyle {
    private static final String TAG = "DadaPreviewStyle";
    private static final int GL_FRAGMENT_SHADER = 0x8B30;

    // -1 = uninitialized (lazy read from DataManager), 1 = Vibrant ("0"), 2 = Natural ("1"/"2")
    private static volatile int sStyleMode = -1;
    private static final SparseArray<int[]> sUniformLocCache = new SparseArray<int[]>(16);
    private static volatile TonemapCurve sVibrantCurve = null;
    private static volatile TonemapCurve sNaturalCurve = null;

    // Real-time 3D LUT filter state (shared 1:1 with DadaJpegSaver, composable on top of Vibrant/Natural)
    private static final int LUT_TEX_UNIT = 7;
    private static volatile String sActiveFilter = "default";
    private static volatile byte[] sActiveLutRaw = null;
    private static volatile ByteBuffer sActiveLutStrip = null;
    private static volatile int sActiveLutDim = 0;
    private static volatile int sFallbackFilterId = 0;
    private static volatile int sFilterGen = 0;
    private static int sLutTexId = 0;
    private static int sUploadedGen = -1;
    private static EGLContext sUploadedCtx = null;
    private static final int[] sPrevActiveTex = new int[1];
    private static final HashMap<String, String> LUT_ALIASES = new HashMap<String, String>();
    private static final LinkedHashMap<String, LutEntry> sLutCache =
            new LinkedHashMap<String, LutEntry>(24, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, LutEntry> eldest) {
                    return size() > 24;
                }
            };
    private static final HashMap<String, Boolean> sLutMissing = new HashMap<String, Boolean>();

    private static final class LutEntry {
        final byte[] raw;
        final ByteBuffer strip;
        final int dim;
        LutEntry(byte[] raw, ByteBuffer strip, int dim) {
            this.raw = raw;
            this.strip = strip;
            this.dim = dim;
        }
    }

    static {
        LUT_ALIASES.put("fuji_cc.bin", "type_fuji_chrome");
        LUT_ALIASES.put("fuji-nc.bin", "fuji.cube.rgb.bin");
        LUT_ALIASES.put("fuji-proneghi.bin", "fuji-eterna-v2.cube.rgb.bin");
        LUT_ALIASES.put("blackandwhite_hc_normal.bin", "blackandwhite.cube.rgb.bin");
        LUT_ALIASES.put("blackandwhite_hc_hdr_normal.bin", "blackandwhite.cube.rgb.bin");
        LUT_ALIASES.put("blackandwhite_hc_sdr.bin", "blackandwhite.cube.rgb.bin");
        LUT_ALIASES.put("portra400_sdr_gen_a_1.bin", "Serenity.cube.rgb.bin");
        LUT_ALIASES.put("positive_sdr_gen_a_1.bin", "Radiance.cube.rgb.bin");
        LUT_ALIASES.put("dl_a_moneyball.bin", "DL_D_G4.cube.rgb.bin");
        LUT_ALIASES.put("dl_b_inception.bin", "DL_L_B6.cube.rgb.bin");
        LUT_ALIASES.put("dl_c_r3_80.bin", "fuji-eterna-v2.cube.rgb.bin");
        LUT_ALIASES.put("ccd_cold", "Cold.cube.rgb.bin");
        LUT_ALIASES.put("ccd_warm", "vivid-warm.cube.rgb.bin");
        LUT_ALIASES.put("ccd_classic", "fuji.cube.rgb.bin");
    }

    public static String getActiveFilterName() { return sActiveFilter; }
    public static byte[] getActiveLutRaw() { return sActiveLutRaw; }
    public static int getActiveLutDim() { return sActiveLutDim; }
    public static int getFallbackFilterId() { return sFallbackFilterId; }

    // Real-time OPPO Find X9/X10 Soft Light luminous highlight diffusion state (shared 1:1 with DadaJpegSaver)
    private static volatile boolean sSoftLightEnabled = false;
    private static volatile boolean sSoftLightPrefLoaded = false;
    private static final String PREF_SOFT_LIGHT = "dada_soft_light";

    // v9.7 Sprint 4 Section 5A: ALL 8 Master Effect fine-tuning parameters (synced live from Lff/p$b;->a)
    // Ranges verified from bytecode: intensity 0..100, softLight 0..3, contrast/sat/cw/cm -100..+100,
    // sharpness -100..+100 (default 0), vignette 0=OFF / >0 (101)=ON.
    private static volatile int sMasterIntensity = 100;
    private static volatile int sMasterSoftLight = 0;
    private static volatile int sMasterContrast = 0;
    private static volatile int sMasterSaturation = 0;
    private static volatile int sMasterColdWarm = 0;
    private static volatile int sMasterCyanMagenta = 0;
    private static volatile int sMasterSharpness = 0;
    private static volatile int sMasterVignette = 0;
    private static volatile boolean sMasterModeFieldInit = false;
    private static Field sMasterModeField = null;
    private static volatile boolean sVideoModeFieldInit = false;
    private static Field sVideoModeField = null;
    private static volatile boolean sDataKeyNameFieldInit = false;
    private static Field sDataKeyNameField = null;

    // v9.9 Sprint 19 Section 7: Photo-mode Effects 2D toning pad (Tonality/Saturation) + Style intensity + Soft light
    // Strictly isolated from Master mode's 8 fine-tune sliders (sMaster*).
    private static volatile int sPhotoStyleIntensity = 100;
    private static volatile int sPhotoTonality = 0;
    private static volatile int sPhotoSaturation = 0;
    private static volatile int sPhotoSoftLight = 0;

    public static boolean isMasterModeActive() {
        if (!sMasterModeFieldInit) {
            sMasterModeFieldInit = true;
            try {
                Class<?> cls = Class.forName("com.oplus.camera.configure.DadaCameraConfig");
                Field f = cls.getField("sIsMasterModeActive");
                f.setAccessible(true);
                sMasterModeField = f;
            } catch (Throwable ignored) {}
        }
        if (sMasterModeField != null) {
            try {
                return sMasterModeField.getBoolean(null);
            } catch (Throwable ignored) {}
        }
        return false;
    }

    public static boolean isVideoModeActive() {
        if (!sVideoModeFieldInit) {
            sVideoModeFieldInit = true;
            try {
                Class<?> cls = Class.forName("com.oplus.camera.configure.DadaCameraConfig");
                Field f = cls.getField("sIsVideoModeActive");
                f.setAccessible(true);
                sVideoModeField = f;
            } catch (Throwable ignored) {}
        }
        if (sVideoModeField != null) {
            try {
                return sVideoModeField.getBoolean(null);
            } catch (Throwable ignored) {}
        }
        return false;
    }

    private static int clampInt(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    private static float mapMasterSoftLightLevel(int idx) {
        if (idx <= 0) return 0.0f;
        if (idx == 1) return 0.38f;
        if (idx == 2) return 0.68f;
        return 1.0f;
    }

    /**
     * Sprint 20 Section 4: Calibrated optical Pro-Mist Soft Light levels for Photo mode
     * (None=0.00 < Weak=0.36 < Medium=0.74 < Strong=1.18) with unmistakably distinct halation.
     */
    private static float mapPhotoSoftLightLevel(int idx) {
        if (idx <= 0) return 0.0f;
        if (idx == 1) return 0.36f;
        if (idx == 2) return 0.74f;
        return 1.18f;
    }

    private static String extractDataKeyName(Object dataKeyObj) {
        if (dataKeyObj == null) return null;
        if (dataKeyObj instanceof String) return (String) dataKeyObj;
        if (!sDataKeyNameFieldInit) {
            sDataKeyNameFieldInit = true;
            try {
                Field f = dataKeyObj.getClass().getDeclaredField("f");
                f.setAccessible(true);
                sDataKeyNameField = f;
            } catch (Throwable ignored) {}
        }
        if (sDataKeyNameField != null) {
            try {
                Object v = sDataKeyNameField.get(dataKeyObj);
                if (v instanceof String) return (String) v;
            } catch (Throwable ignored) {}
        }
        return String.valueOf(dataKeyObj);
    }

    /**
     * Hooked at entry of Lff/p$b;->a(ILcom/oplus/camera/data/DataKey;)V:
     * Wires ALL 8 Master Effect fine-tuning sliders + Vignette + Soft Light + Reset live to
     * both the GLES viewfinder shader and DadaJpegSaver (strictly gated to MASTER mode).
     */
    public static void onMasterEffectParamChanged(int val, Object dataKeyObj) {
        if (dataKeyObj == null) {
            sMasterIntensity = 100;
            sMasterSoftLight = 0;
            sMasterContrast = 0;
            sMasterSaturation = 0;
            sMasterColdWarm = 0;
            sMasterCyanMagenta = 0;
            sMasterSharpness = 0;
            sMasterVignette = 0;
            Log.i(TAG, "onMasterEffectParamChanged: RESET all 8 params (val=" + val + ")");
            return;
        }
        String k = extractDataKeyName(dataKeyObj);
        if (k == null) return;
        String kl = k.toLowerCase(Locale.US);
        boolean hit = true;
        if (kl.contains("filter_intensity")) {
            sMasterIntensity = clampInt(val, 0, 100);
        } else if (kl.contains("soft_light")) {
            sMasterSoftLight = clampInt(val, 0, 3);
        } else if (kl.contains("contrast")) {
            sMasterContrast = clampInt(val, -100, 100);
        } else if (kl.contains("saturation")) {
            sMasterSaturation = clampInt(val, -100, 100);
        } else if (kl.contains("cold_warm")) {
            sMasterColdWarm = clampInt(val, -100, 100);
        } else if (kl.contains("cyan_magenta")) {
            sMasterCyanMagenta = clampInt(val, -100, 100);
        } else if (kl.contains("sharpness")) {
            sMasterSharpness = clampInt(val, -100, 100);
        } else if (kl.contains("vignette")) {
            sMasterVignette = (val > 0) ? val : 0;
        } else {
            hit = false;
        }
        if (hit) {
            Log.i(TAG, "onMasterEffectParamChanged: key=" + k + " val=" + val
                    + " -> [int=" + sMasterIntensity + " sl=" + sMasterSoftLight
                    + " ct=" + sMasterContrast + " sat=" + sMasterSaturation
                    + " cw=" + sMasterColdWarm + " cm=" + sMasterCyanMagenta
                    + " sh=" + sMasterSharpness + " vig=" + sMasterVignette + "]");
        }
    }

    /**
     * Snapshot for DadaJpegSaver (returns null outside MASTER mode so Photo/Portrait/Night stay untouched).
     * Order: [0]=intensity(0..100), [1]=softLight(0..3), [2]=contrast(-100..100), [3]=saturation(-100..100),
     *        [4]=coldWarm(-100..100), [5]=cyanMagenta(-100..100), [6]=sharpness(-100..100), [7]=vignette(0/101).
     */
    public static int[] getMasterEffectParams() {
        if (!isMasterModeActive()) return null;
        return new int[] {
                sMasterIntensity, sMasterSoftLight, sMasterContrast, sMasterSaturation,
                sMasterColdWarm, sMasterCyanMagenta, sMasterSharpness, sMasterVignette
        };
    }

    /**
     * Hooked into Photo mode PaletteContrastController (Lbg/y;->a & c):
     * Live 2D toning pad Tonality (-100..+100), Reset (0), and per-filter restore.
     */
    public static void onPhotoPaletteTonality(int val) {
        int clamped = clampInt(val, -100, 100);
        if (sPhotoTonality != clamped) {
            sPhotoTonality = clamped;
            Log.i(TAG, "onPhotoPaletteTonality: tonality=" + clamped
                    + " [int=" + sPhotoStyleIntensity + " sat=" + sPhotoSaturation + " sl=" + sPhotoSoftLight + "]");
        }
    }

    /**
     * Hooked into Photo mode PaletteSaturationController (Lbg/a0;->a & c):
     * Live 2D toning pad Saturation (-100..+100), Reset (0), and per-filter restore.
     */
    public static void onPhotoPaletteSaturation(int val) {
        int clamped = clampInt(val, -100, 100);
        if (sPhotoSaturation != clamped) {
            sPhotoSaturation = clamped;
            Log.i(TAG, "onPhotoPaletteSaturation: sat=" + clamped
                    + " [int=" + sPhotoStyleIntensity + " tonality=" + sPhotoTonality + " sl=" + sPhotoSoftLight + "]");
        }
    }

    /**
     * Hooked into Photo mode PaletteFilterIntensityController (Lbg/z;->a):
     * Live Style intensity slider (0..100), Reset (100), and per-filter restore.
     */
    public static void onPhotoStyleIntensity(int val) {
        int clamped = clampInt(val, 0, 100);
        if (sPhotoStyleIntensity != clamped) {
            sPhotoStyleIntensity = clamped;
            Log.i(TAG, "onPhotoStyleIntensity: intensity=" + clamped
                    + " [tonality=" + sPhotoTonality + " sat=" + sPhotoSaturation + " sl=" + sPhotoSoftLight + "]");
        }
    }

    /**
     * Sprint 20 Section 4: Hooked directly at entry of FilterPresenter (Lbg/v;->u4(I)V),
     * the universal Photo SoftLightScaleBar / Reset / Filter-restore funnel (strictly isolated from Master).
     */
    public static void onPhotoSoftLightIndex(int uiIdx) {
        int clamped = clampInt(uiIdx, 0, 3);
        if (sPhotoSoftLight != clamped) {
            sPhotoSoftLight = clamped;
            Log.i(TAG, "onPhotoSoftLightIndex: slIdx=" + clamped
                    + " lvl=" + mapPhotoSoftLightLevel(clamped)
                    + " [int=" + sPhotoStyleIntensity + " tonality=" + sPhotoTonality + " sat=" + sPhotoSaturation + "]");
        }
    }

    /**
     * Hooked into FilterPresenter (Lbg/v;->j5):
     * Syncs Photo mode Soft Light level (0..3) and Style intensity (0..100) on filter/softlight updates.
     */
    public static void onPhotoFilterUpdate(String softLightType, int intensity) {
        onPhotoFilterUpdateEx(softLightType, -1, intensity);
    }

    /**
     * Sprint 20 Section 4: Also accepts direct raw UI index p2 (0..3) from bg/v.j5 so Photo Soft Light
     * works even when pref_soft_light_process_key causes softLightType to fall back to "default".
     */
    public static void onPhotoFilterUpdateEx(String softLightType, int softLightIdx, int intensity) {
        int slIdx = resolveSoftLightIndex(softLightType);
        if (slIdx == 0 && softLightIdx >= 0 && softLightIdx <= 3) {
            slIdx = softLightIdx;
        }
        boolean changed = (slIdx != sPhotoSoftLight);
        sPhotoSoftLight = slIdx;
        if (intensity >= 0 && intensity <= 100) {
            if (intensity != sPhotoStyleIntensity) changed = true;
            sPhotoStyleIntensity = intensity;
        }
        if (changed) {
            Log.i(TAG, "onPhotoFilterUpdateEx: softLight=" + softLightType + " rawIdx=" + softLightIdx
                    + " -> slIdx=" + slIdx + " lvl=" + mapPhotoSoftLightLevel(slIdx)
                    + " intensity=" + sPhotoStyleIntensity
                    + " [tonality=" + sPhotoTonality + " sat=" + sPhotoSaturation + "]");
        }
    }

    private static int resolveSoftLightIndex(String type) {
        if (type == null || type.isEmpty() || "default".equalsIgnoreCase(type)) return 0;
        try {
            Class<?> cls = Class.forName("com.oplus.camera.filter.FilterHelper$SoftLightMapping");
            Object res = cls.getMethod("getUiIndexByType", String.class).invoke(null, type);
            if (res instanceof Integer) {
                return clampInt(((Integer) res).intValue(), 0, 3);
            }
        } catch (Throwable ignored) {}
        String tl = type.toLowerCase(Locale.US);
        if (tl.contains("roumei")) return 1;
        if (tl.contains("menglong")) return 2;
        if (tl.contains("menghuan")) return 3;
        return 0;
    }

    /**
     * Snapshot for DadaJpegSaver when NOT in Master or Video mode.
     * Matches getMasterEffectParams() 8-slot layout: [intensity, softLight, tonality, saturation, 0, 0, 0, 0].
     */
    public static int[] getPhotoEffectParams() {
        if (isMasterModeActive() || isVideoModeActive()) return null;
        return new int[] {
                sPhotoStyleIntensity, sPhotoSoftLight, sPhotoTonality, sPhotoSaturation,
                0, 0, 0, 0
        };
    }

    public static float getEffectiveSoftLightLevel() {
        float lvl = isSoftLightEnabled() ? 1.0f : 0.0f;
        if (isMasterModeActive()) {
            float ml = mapMasterSoftLightLevel(sMasterSoftLight);
            if (ml > lvl) lvl = ml;
        } else if (!isVideoModeActive()) {
            float pl = mapPhotoSoftLightLevel(sPhotoSoftLight);
            if (pl > lvl) lvl = pl;
        }
        return lvl;
    }

    public static boolean isSoftLightEnabled() {
        if (!sSoftLightPrefLoaded) {
            Context ctx = getAppContext();
            if (ctx != null) {
                sSoftLightPrefLoaded = true;
                try {
                    sSoftLightEnabled = ctx.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
                            .getBoolean(PREF_SOFT_LIGHT, false);
                } catch (Throwable ignored) {}
            }
        }
        return sSoftLightEnabled;
    }

    public static void setSoftLightEnabled(boolean enabled) {
        sSoftLightEnabled = enabled;
        sSoftLightPrefLoaded = true;
        Context ctx = getAppContext();
        if (ctx != null) {
            try {
                ctx.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
                        .edit().putBoolean(PREF_SOFT_LIGHT, enabled).apply();
            } catch (Throwable ignored) {}
        }
        Log.i(TAG, "setSoftLightEnabled: SoftLight(Pro-Mist glow) -> " + (enabled ? "ON" : "OFF"));
    }

    private static Context getAppContext() {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object app = at.getMethod("currentApplication").invoke(null);
            if (app instanceof Context) return (Context) app;
        } catch (Throwable ignored) {}
        return null;
    }

    private static byte[] readAllBytes(InputStream in) {
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream(131072);
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) {
                baos.write(buf, 0, n);
            }
            return baos.toByteArray();
        } catch (Throwable ignored) {
            return null;
        } finally {
            try { in.close(); } catch (Throwable ignored) {}
        }
    }

    private static byte[] openLutBytes(Context ctx, String name) {
        if (name == null || name.isEmpty()) return null;
        if (ctx != null) {
            try {
                return readAllBytes(ctx.getAssets().open("dada_luts/" + name));
            } catch (Throwable ignored) {}
        }
        File f = new File("/odm/etc/camera/filters_lut/" + name);
        if (f.isFile() && f.canRead()) {
            try {
                return readAllBytes(new FileInputStream(f));
            } catch (Throwable ignored) {}
        }
        return null;
    }

    private static ByteBuffer buildStripBuffer(byte[] raw, int dim) {
        int stripW = dim * dim;
        ByteBuffer bb = ByteBuffer.allocateDirect(stripW * dim * 4);
        byte[] tmp = new byte[stripW * dim * 4];
        for (int b = 0; b < dim; b++) {
            int bOffSrc = b * dim * dim;
            int bOffDstX = b * dim;
            for (int g = 0; g < dim; g++) {
                int srcRow = (bOffSrc + g * dim) * 4;
                int dstRow = (g * stripW + bOffDstX) * 4;
                for (int r = 0; r < dim; r++) {
                    int si = srcRow + r * 4;
                    int di = dstRow + r * 4;
                    tmp[di]     = raw[si];
                    tmp[di + 1] = raw[si + 1];
                    tmp[di + 2] = raw[si + 2];
                    tmp[di + 3] = (byte) 0xFF;
                }
            }
        }
        bb.put(tmp);
        bb.position(0);
        return bb;
    }

    private static int classifyFallbackFilter(String lower) {
        if (lower.contains("bw") || lower.contains("b-w") || lower.contains("b_w")
                || lower.contains("mono") || lower.contains("blackandwhite") || lower.contains("black_and_white")
                || lower.contains("gray") || lower.contains("grey") || lower.contains("acros")
                || lower.contains("delta400") || lower.contains("2010") || lower.contains("silver")) {
            return 1; // Classic high-contrast B&W
        }
        if (lower.contains("black_gold") || lower.contains("black-gold") || lower.contains("cyber")
                || lower.contains("neon") || lower.contains("nightcity") || lower.contains("yellow-blue")) {
            return 7; // Teal & Amber Black-Gold
        }
        if (lower.contains("emerald") || lower.contains("green") || lower.contains("eterna")
                || lower.contains("forest") || lower.contains("fuji-nc") || lower.contains("hideaki")
                || lower.contains("bowu") || lower.contains("lvtu")) {
            return 4; // Hasselblad Emerald / Film Green
        }
        if (lower.contains("cold") || lower.contains("cool") || lower.contains("seren")
                || lower.contains("chrome") || lower.contains("fuji_cc") || lower.contains("blue")
                || lower.contains("nordic") || lower.contains("misty") || lower.contains("ice")) {
            return 3; // Cool Serenity / Classic Chrome
        }
        if (lower.contains("warm") || lower.contains("radian") || lower.contains("portra")
                || lower.contains("posit") || lower.contains("retro") || lower.contains("vintage")
                || lower.contains("valencia") || lower.contains("jiari") || lower.contains("sun")
                || lower.contains("amber") || lower.contains("gold") || lower.contains("fall")
                || lower.contains("1994") || lower.contains("ccd") || lower.contains("film")
                || lower.contains("kodak") || lower.contains("fuji")) {
            return 2; // Warm Radiance / Analog Film
        }
        if (lower.contains("vivid") || lower.contains("pop") || lower.contains("clarendon")
                || lower.contains("velvia") || lower.contains("bright") || lower.contains("food")
                || lower.contains("juno") || lower.contains("land")) {
            return 5; // Vivid Pop
        }
        if (lower.contains("soft") || lower.contains("sweet") || lower.contains("candy")
                || lower.contains("delight") || lower.contains("mellow") || lower.contains("alice")
                || lower.contains("pretty") || lower.contains("adorable") || lower.contains("pastel")
                || lower.contains("pink") || lower.contains("peach") || lower.contains("fresh")) {
            return 6; // Soft Pastel Glow
        }
        return 2; // Distinct warm film tint so every non-default filter visibly grades
    }

    private static String normalizeFilterToken(String filterType) {
        if (filterType == null) return "";
        String token = filterType.trim();
        int comma = token.indexOf(',');
        if (comma > 0) token = token.substring(0, comma).trim();
        int slash = token.lastIndexOf('/');
        if (slash >= 0) token = token.substring(slash + 1);
        return token;
    }

    private static boolean isDefaultFilterToken(String trimmed) {
        return trimmed == null || trimmed.isEmpty()
                || "default".equalsIgnoreCase(trimmed)
                || "original".equalsIgnoreCase(trimmed)
                || "none".equalsIgnoreCase(trimmed);
    }

    private static LutEntry resolveLutEntry(Context ctx, String token) {
        if (token == null || token.isEmpty()) return null;
        synchronized (sLutCache) {
            LutEntry cached = sLutCache.get(token);
            if (cached != null) return cached;
            if (Boolean.TRUE.equals(sLutMissing.get(token))) return null;
        }
        Context useCtx = (ctx != null) ? ctx : getAppContext();
        String lower = token.toLowerCase(Locale.US);
        byte[] raw = openLutBytes(useCtx, token);
        if (raw == null) {
            String alias = LUT_ALIASES.get(lower);
            if (alias != null) raw = openLutBytes(useCtx, alias);
        }
        if (raw == null && !lower.endsWith(".bin")) {
            raw = openLutBytes(useCtx, token + ".cube.rgb.bin");
        }
        int dim = 0;
        if (raw != null) {
            if (raw.length == 32 * 32 * 32 * 4) dim = 32;
            else if (raw.length == 16 * 16 * 16 * 4) dim = 16;
        }
        if (dim > 0) {
            LutEntry entry = new LutEntry(raw, buildStripBuffer(raw, dim), dim);
            synchronized (sLutCache) {
                sLutCache.put(token, entry);
            }
            return entry;
        }
        if (useCtx != null) {
            synchronized (sLutCache) {
                sLutMissing.put(token, Boolean.TRUE);
            }
        }
        return null;
    }

    /** Hooked into FilterPresenter (Lbg/v;->updateFilterParam): syncs active filter to both GL preview & DadaJpegSaver. */
    public static void setActiveFilter(String filterType) {
        if (filterType == null) filterType = "default";
        String trimmed = filterType.trim();
        if (isDefaultFilterToken(trimmed)) {
            if (!"default".equals(sActiveFilter) || sActiveLutDim != 0 || sFallbackFilterId != 0) {
                sActiveFilter = "default";
                sActiveLutRaw = null;
                sActiveLutStrip = null;
                sActiveLutDim = 0;
                sFallbackFilterId = 0;
                sFilterGen++;
                Log.i(TAG, "setActiveFilter: reset -> default");
            }
            return;
        }
        if (trimmed.equals(sActiveFilter)) return;

        String token = normalizeFilterToken(trimmed);
        String lower = token.toLowerCase(Locale.US);
        LutEntry entry = resolveLutEntry(null, token);

        sActiveFilter = trimmed;
        if (entry != null) {
            sActiveLutRaw = entry.raw;
            sActiveLutStrip = entry.strip;
            sActiveLutDim = entry.dim;
            sFallbackFilterId = 0;
            sFilterGen++;
            Log.i(TAG, "setActiveFilter: " + trimmed + " -> 3D LUT " + entry.dim + "^3 loaded");
        } else {
            sActiveLutRaw = null;
            sActiveLutStrip = null;
            sActiveLutDim = 0;
            sFallbackFilterId = classifyFallbackFilter(lower);
            sFilterGen++;
            Log.i(TAG, "setActiveFilter: " + trimmed + " -> analytic fallback #" + sFallbackFilterId);
        }
    }

    // Live 128x128 ungraded camera snapshot shared safely across EGL contexts (active ONLY while Filter panel is open)
    private static final int SNAP_SZ = 128;
    private static volatile long sLastThumbDrawMs = 0L;
    private static volatile long sLastSnapMs = 0L;
    private static volatile int sSnapGen = 0;
    private static volatile int sSnapFpsCount = 0;
    private static volatile long sSnapFpsWindowMs = 0L;
    private static volatile int sThumbDrawFpsCount = 0;
    private static volatile long sThumbDrawFpsWindowMs = 0L;
    private static volatile int sLastLoggedOrient = -999;
    private static java.lang.reflect.Field sFilterOrientField = null;
    private static boolean sFilterOrientChecked = false;
    private static final Object sSnapLock = new Object();
    private static byte[] sSnapPixels = null;
    private static ByteBuffer sSnapReadBuf = null;
    private static EGLContext sSnapCtx = null;
    private static int sSnapFbo = 0;
    private static int sSnapTex = 0;
    private static int sSnapProg = 0;
    private static int sSnapPosLoc = -1;
    private static int sSnapUvLoc = -1;
    private static int sSnapTexLoc = -1;
    private static int sSnapMatLoc = -1;
    private static final float[] sLastTexMat = new float[] {
            1, 0, 0, 0,  0, 1, 0, 0,  0, 0, 1, 0,  0, 0, 0, 1
    };
    private static volatile boolean sHasTexMat = false;
    private static int sThumbSnapTex = 0;
    private static int sThumbSnapGen = -1;
    private static ByteBuffer sThumbUploadBuf = null;
    private static boolean sThumbLoggedLive = false;
    private static boolean sSnapDiagLogged = false;
    private static volatile int sBoundOesTexId = 0;

    public static void onBindTexture(int target, int texId) {
        if (target == GL_TEXTURE_EXTERNAL_OES && texId > 0) {
            sBoundOesTexId = texId;
        }
    }

    public static void onAfterGlDraw(int programId) {
        if (programId <= 0) return;
        int[] locs;
        synchronized (sUniformLocCache) {
            locs = sUniformLocCache.get(programId);
        }
        if (locs == null || locs.length == 0 || locs[0] < 0) return;
        maybeCaptureLiveThumbSnap(programId);
    }

    private static final String SNAP_VS =
            "attribute vec2 aPos;\n"
            + "attribute vec2 aUv;\n"
            + "uniform mat4 uTexMat;\n"
            + "varying vec2 vUv;\n"
            + "void main() {\n"
            + "    vUv = (uTexMat * vec4(aUv, 0.0, 1.0)).xy;\n"
            + "    gl_Position = vec4(aPos, 0.0, 1.0);\n"
            + "}\n";

    private static final String SNAP_FS =
            "#extension GL_OES_EGL_image_external : require\n"
            + "precision mediump float;\n"
            + "uniform samplerExternalOES uOes;\n"
            + "varying vec2 vUv;\n"
            + "void main() {\n"
            + "    gl_FragColor = vec4(texture2D(uOes, clamp(vUv, 0.0, 1.0)).rgb, 1.0);\n"
            + "}\n";

    private static void maybeCaptureLiveThumbSnap(int callerProg) {
        long now = SystemClock.uptimeMillis();
        // Only the open Filter tray consumes live snaps: closed tray = zero GL readbacks (v9.8 Section 3).
        boolean trayOpen = (now - sLastThumbDrawMs <= 800L);
        if (!trayOpen) return;
        if (now - sLastSnapMs < 20L) return;
        EGLContext curCtx = EGL14.eglGetCurrentContext();
        if (curCtx == null || curCtx.equals(EGL14.EGL_NO_CONTEXT)) return;

        int[] prevActive = new int[1];
        int[] prevOes = new int[1];
        GLES20.glGetIntegerv(GLES20.GL_ACTIVE_TEXTURE, prevActive, 0);
        int oesTex = sBoundOesTexId;
        int oesUnit = GLES20.GL_TEXTURE0;
        if (oesTex <= 0) {
            // Probe active texture unit & TEXTURE0..TEXTURE2 as secondary lookup
            int[] probeUnits = new int[] {
                    (prevActive[0] != 0 ? prevActive[0] : GLES20.GL_TEXTURE0),
                    GLES20.GL_TEXTURE0, GLES20.GL_TEXTURE1, GLES20.GL_TEXTURE2
            };
            for (int u : probeUnits) {
                GLES20.glActiveTexture(u);
                prevOes[0] = 0;
                GLES20.glGetIntegerv(GL_TEXTURE_BINDING_EXTERNAL_OES, prevOes, 0);
                if (prevOes[0] > 0) {
                    oesTex = prevOes[0];
                    oesUnit = u;
                    break;
                }
            }
        }
        int[] prevFbo = new int[1];
        int[] prevVp = new int[4];
        GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, prevFbo, 0);
        GLES20.glGetIntegerv(GLES20.GL_VIEWPORT, prevVp, 0);
        boolean useBlit = (oesTex <= 0);
        if (useBlit && (prevVp[2] < 64 || prevVp[3] < 64)) {
            GLES20.glActiveTexture(prevActive[0] != 0 ? prevActive[0] : GLES20.GL_TEXTURE0);
            return;
        }
        sLastSnapMs = now;

        int[] prevVbo = new int[1];
        int[] prevVao = new int[1];
        int[] prevTex2d = new int[1];
        GLES20.glGetIntegerv(GLES20.GL_ARRAY_BUFFER_BINDING, prevVbo, 0);
        GLES20.glGetIntegerv(0x85B5, prevVao, 0); // GL_VERTEX_ARRAY_BINDING
        GLES20.glGetIntegerv(GLES20.GL_TEXTURE_BINDING_2D, prevTex2d, 0);
        boolean wasScissor = GLES20.glIsEnabled(GLES20.GL_SCISSOR_TEST);
        boolean wasBlend = GLES20.glIsEnabled(GLES20.GL_BLEND);
        boolean wasDepth = GLES20.glIsEnabled(GLES20.GL_DEPTH_TEST);
        boolean wasCull = GLES20.glIsEnabled(GLES20.GL_CULL_FACE);

        try {
            if (prevVao[0] != 0) {
                GLES30.glBindVertexArray(0);
            }
            if (!curCtx.equals(sSnapCtx)) {
                sSnapCtx = curCtx;
                sSnapFbo = 0;
                sSnapTex = 0;
                sSnapProg = 0;
            }
            ensureThumbBuffers();
            if (sSnapFbo == 0) {
                int[] ids = new int[1];
                GLES20.glGenFramebuffers(1, ids, 0);
                sSnapFbo = ids[0];
                GLES20.glGenTextures(1, ids, 0);
                sSnapTex = ids[0];
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, sSnapTex);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
                GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, SNAP_SZ, SNAP_SZ, 0,
                        GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null);
            }
            if (!useBlit && sSnapProg == 0) {
                int vs = compileThumbShader(GLES20.GL_VERTEX_SHADER, SNAP_VS);
                int fs = compileThumbShader(GLES20.GL_FRAGMENT_SHADER, SNAP_FS);
                if (vs != 0 && fs != 0) {
                    int p = GLES20.glCreateProgram();
                    GLES20.glAttachShader(p, vs);
                    GLES20.glAttachShader(p, fs);
                    GLES20.glLinkProgram(p);
                    GLES20.glDeleteShader(vs);
                    GLES20.glDeleteShader(fs);
                    int[] ok = new int[1];
                    GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0);
                    if (ok[0] != 0) {
                        sSnapProg = p;
                        sSnapPosLoc = GLES20.glGetAttribLocation(p, "aPos");
                        sSnapUvLoc = GLES20.glGetAttribLocation(p, "aUv");
                        sSnapTexLoc = GLES20.glGetUniformLocation(p, "uOes");
                        sSnapMatLoc = GLES20.glGetUniformLocation(p, "uTexMat");
                    } else {
                        Log.e(TAG, "maybeCaptureLiveThumbSnap: link fail: " + GLES20.glGetProgramInfoLog(p));
                        GLES20.glDeleteProgram(p);
                    }
                }
            }
            if (sSnapFbo != 0 && sSnapTex != 0 && (useBlit || sSnapProg != 0)) {
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, sSnapFbo);
                GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
                        GLES20.GL_TEXTURE_2D, sSnapTex, 0);
                int fboStatus = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER);
                if (fboStatus == GLES20.GL_FRAMEBUFFER_COMPLETE) {
                    GLES20.glDisable(GLES20.GL_SCISSOR_TEST);
                    GLES20.glDisable(GLES20.GL_BLEND);
                    GLES20.glDisable(GLES20.GL_DEPTH_TEST);
                    GLES20.glDisable(GLES20.GL_CULL_FACE);
                    if (useBlit) {
                        // Hardware GLES3 blit of center-square live camera viewfinder from prevFbo -> sSnapFbo.
                        // On portrait full-window prevFbo (e.g. 1200x2670), the 4:3 viewfinder sits centered at ~60% height
                        // above the bottom shutter/filter bar (GL_y ~720..2470), avoiding bottom-bar black leakage.
                        int sq = Math.min(prevVp[2], prevVp[3]);
                        int sx0 = prevVp[0] + (prevVp[2] - sq) / 2;
                        int sy0;
                        if (prevVp[3] > (prevVp[2] * 9) / 5) {
                            int centerY = prevVp[1] + Math.round(prevVp[3] * 0.60f);
                            sy0 = centerY - sq / 2;
                            int minY = prevVp[1];
                            int maxY = prevVp[1] + prevVp[3] - sq;
                            if (sy0 < minY) sy0 = minY;
                            if (sy0 > maxY) sy0 = maxY;
                        } else {
                            sy0 = prevVp[1] + (prevVp[3] - sq) / 2;
                        }
                        GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, prevFbo[0]);
                        GLES30.glBindFramebuffer(GLES30.GL_DRAW_FRAMEBUFFER, sSnapFbo);
                        GLES30.glBlitFramebuffer(sx0, sy0, sx0 + sq, sy0 + sq,
                                0, 0, SNAP_SZ, SNAP_SZ,
                                GLES20.GL_COLOR_BUFFER_BIT, GLES20.GL_LINEAR);
                        GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, sSnapFbo);
                    } else {
                        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);
                        GLES20.glViewport(0, 0, SNAP_SZ, SNAP_SZ);
                        GLES20.glUseProgram(sSnapProg);
                        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
                        GLES20.glBindTexture(GL_TEXTURE_EXTERNAL_OES, oesTex);
                        if (sSnapTexLoc >= 0) GLES20.glUniform1i(sSnapTexLoc, 0);
                        if (sSnapMatLoc >= 0) {
                            float[] m = new float[16];
                            synchronized (sLastTexMat) {
                                System.arraycopy(sLastTexMat, 0, m, 0, 16);
                            }
                            GLES20.glUniformMatrix4fv(sSnapMatLoc, 1, false, m, 0);
                        }
                        if (sSnapPosLoc >= 0) {
                            GLES20.glEnableVertexAttribArray(sSnapPosLoc);
                            sThumbPosBuf.position(0);
                            GLES20.glVertexAttribPointer(sSnapPosLoc, 2, GLES20.GL_FLOAT, false, 0, sThumbPosBuf);
                        }
                        if (sSnapUvLoc >= 0) {
                            GLES20.glEnableVertexAttribArray(sSnapUvLoc);
                            sThumbCropUvBuf.position(0);
                            GLES20.glVertexAttribPointer(sSnapUvLoc, 2, GLES20.GL_FLOAT, false, 0, sThumbCropUvBuf);
                        }
                        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
                    }
                    if (sSnapReadBuf == null) {
                        sSnapReadBuf = ByteBuffer.allocateDirect(SNAP_SZ * SNAP_SZ * 4);
                    }
                    sSnapReadBuf.position(0);
                    GLES20.glPixelStorei(GLES20.GL_PACK_ALIGNMENT, 1);
                    GLES20.glReadPixels(0, 0, SNAP_SZ, SNAP_SZ, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, sSnapReadBuf);
                    synchronized (sSnapLock) {
                        if (sSnapPixels == null) sSnapPixels = new byte[SNAP_SZ * SNAP_SZ * 4];
                        sSnapReadBuf.position(0);
                        sSnapReadBuf.get(sSnapPixels);
                        sSnapGen++;
                        if (trayOpen) {
                            if (sSnapFpsWindowMs == 0L) sSnapFpsWindowMs = now;
                            sSnapFpsCount++;
                            long dt = now - sSnapFpsWindowMs;
                            if (dt >= 2000L) {
                                Log.i(TAG, "maybeCaptureLiveThumbSnap: trayOpen snapFps="
                                        + String.format(Locale.US, "%.1f", (sSnapFpsCount * 1000.0f) / dt)
                                        + " (gen=" + sSnapGen + ")");
                                sSnapFpsCount = 0;
                                sSnapFpsWindowMs = now;
                            }
                        } else {
                            sSnapFpsCount = 0;
                            sSnapFpsWindowMs = 0L;
                        }
                        if (sSnapGen == 1) {
                            Log.i(TAG, "maybeCaptureLiveThumbSnap: captured first live " + SNAP_SZ + "x" + SNAP_SZ + " frame (mode="
                                    + (useBlit ? "BLIT" : "OES") + " oesTex=" + oesTex
                                    + " prevFbo=" + prevFbo[0] + " vp=" + prevVp[2] + "x" + prevVp[3] + ")");
                        }
                    }
                } else if (!sSnapDiagLogged) {
                    sSnapDiagLogged = true;
                    Log.w(TAG, "maybeCaptureLiveThumbSnap: FBO incomplete 0x" + Integer.toHexString(fboStatus));
                }
                GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
                        GLES20.GL_TEXTURE_2D, 0, 0);
            }
        } catch (Throwable t) {
            Log.w(TAG, "maybeCaptureLiveThumbSnap err: " + t);
        } finally {
            if (!useBlit) {
                if (sSnapPosLoc >= 0) GLES20.glDisableVertexAttribArray(sSnapPosLoc);
                if (sSnapUvLoc >= 0) GLES20.glDisableVertexAttribArray(sSnapUvLoc);
            }
            if (prevVao[0] != 0) {
                GLES30.glBindVertexArray(prevVao[0]);
            }
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, prevFbo[0]);
            GLES20.glViewport(prevVp[0], prevVp[1], prevVp[2], prevVp[3]);
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, prevVbo[0]);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, prevTex2d[0]);
            if (oesTex > 0) {
                GLES20.glActiveTexture(oesUnit);
                GLES20.glBindTexture(GL_TEXTURE_EXTERNAL_OES, oesTex);
            }
            GLES20.glActiveTexture(prevActive[0] != 0 ? prevActive[0] : GLES20.GL_TEXTURE0);
            if (wasScissor) GLES20.glEnable(GLES20.GL_SCISSOR_TEST); else GLES20.glDisable(GLES20.GL_SCISSOR_TEST);
            if (wasBlend) GLES20.glEnable(GLES20.GL_BLEND); else GLES20.glDisable(GLES20.GL_BLEND);
            if (wasDepth) GLES20.glEnable(GLES20.GL_DEPTH_TEST); else GLES20.glDisable(GLES20.GL_DEPTH_TEST);
            if (wasCull) GLES20.glEnable(GLES20.GL_CULL_FACE); else GLES20.glDisable(GLES20.GL_CULL_FACE);
            GLES20.glUseProgram(callerProg);
        }
    }

    // ---- Pure-GLES20 Live 3D-LUT Filter Carousel Atlas Renderer (IpuFilterSdk.drawFiltersFrameMap) ----
    private static final int GL_TEXTURE_EXTERNAL_OES = 0x8D65;
    private static final int GL_TEXTURE_BINDING_EXTERNAL_OES = 0x8D67;
    private static EGLContext sThumbCtx = null;
    private static int sThumbFbo = 0;
    private static int sThumbProgOes = 0;
    private static int sThumbProg2d = 0;
    private static int sThumbProgGrad = 0;
    private static int sThumbDummyTex = 0;
    private static int sThumbBmpTex = 0;
    private static final HashMap<String, int[]> sThumbLutTexMap = new HashMap<String, int[]>(); // token -> {texId, dim}
    private static final HashMap<Integer, int[]> sThumbLocMap = new HashMap<Integer, int[]>();
    private static FloatBuffer sThumbPosBuf = null;
    private static FloatBuffer sThumbUvBuf = null;
    private static FloatBuffer sThumbCropUvBuf = null;
    private static String sThumbLoggedSig = null;

    private static final String THUMB_VS =
            "attribute vec2 aPos;\n"
            + "attribute vec2 aUv;\n"
            + "varying vec2 vUv;\n"
            + "void main() {\n"
            + "    vUv = aUv;\n"
            + "    gl_Position = vec4(aPos, 0.0, 1.0);\n"
            + "}\n";

    private static String buildThumbFs(int mode) {
        // mode: 0 = OES, 1 = 2D, 2 = synthetic studio gradient fallback
        String header = (mode == 0)
                ? "#extension GL_OES_EGL_image_external : require\nprecision mediump float;\nuniform samplerExternalOES uInTex;\n"
                : "precision mediump float;\n" + (mode == 1 ? "uniform sampler2D uInTex;\n" : "");
        String sampleExpr = (mode == 2)
                ? "vec3(0.18 + 0.52 * (1.0 - sUv.y) + 0.10 * sUv.x, 0.16 + 0.48 * (1.0 - sUv.y) + 0.08 * sUv.x, 0.14 + 0.42 * (1.0 - sUv.y) + 0.06 * (1.0 - sUv.x))"
                : "texture2D(uInTex, sUv).rgb";
        return header
                + "uniform sampler2D uDadaFilterLut;\n"
                + "uniform int uDadaDualStyle;\n"
                + "uniform int uDadaLutDim;\n"
                + "uniform int uDadaFilterFallback;\n"
                + "uniform vec2 uHalfExt;\n"
                + "uniform float uCornerRad;\n"
                + "uniform int uRotMode;\n"
                + "varying vec2 vUv;\n"
                + "vec3 dadaApplyFilterThumb(vec3 c) {\n"
                + "    if (uDadaLutDim > 1) {\n"
                + "        float fN = float(uDadaLutDim);\n"
                + "        float maxIdx = fN - 1.0;\n"
                + "        float b = c.b * maxIdx;\n"
                + "        float b0 = floor(b);\n"
                + "        float b1 = min(b0 + 1.0, maxIdx);\n"
                + "        float fb = b - b0;\n"
                + "        float invW = 1.0 / (fN * fN);\n"
                + "        float rOff = c.r * maxIdx + 0.5;\n"
                + "        float v = (c.g * maxIdx + 0.5) / fN;\n"
                + "        vec3 s0 = texture2D(uDadaFilterLut, vec2((b0 * fN + rOff) * invW, v)).rgb;\n"
                + "        vec3 s1 = texture2D(uDadaFilterLut, vec2((b1 * fN + rOff) * invW, v)).rgb;\n"
                + "        return clamp(mix(s0, s1, fb), 0.0, 1.0);\n"
                + "    }\n"
                + "    if (uDadaFilterFallback == 1) {\n"
                + "        float y = dot(c, vec3(0.30, 0.59, 0.11));\n"
                + "        float sc = y * y * (3.0 - 2.0 * y);\n"
                + "        return vec3(clamp(mix(y, sc, 0.35), 0.0, 1.0));\n"
                + "    } else if (uDadaFilterFallback == 2) {\n"
                + "        vec3 w = c * vec3(1.10, 1.02, 0.84) + vec3(0.02, 0.01, 0.00);\n"
                + "        float y = dot(w, vec3(0.2126, 0.7152, 0.0722));\n"
                + "        return clamp(mix(vec3(y), w, 1.08), 0.0, 1.0);\n"
                + "    } else if (uDadaFilterFallback == 3) {\n"
                + "        vec3 k = c * vec3(0.88, 1.01, 1.14) + vec3(0.00, 0.01, 0.02);\n"
                + "        float y = dot(k, vec3(0.2126, 0.7152, 0.0722));\n"
                + "        return clamp(mix(vec3(y), k, 0.85), 0.0, 1.0);\n"
                + "    } else if (uDadaFilterFallback == 4) {\n"
                + "        vec3 e = c * vec3(0.92, 1.08, 0.96) + vec3(0.00, 0.015, 0.01);\n"
                + "        float y = dot(e, vec3(0.2126, 0.7152, 0.0722));\n"
                + "        return clamp(mix(vec3(y), e, 1.12), 0.0, 1.0);\n"
                + "    } else if (uDadaFilterFallback == 5) {\n"
                + "        vec3 sc = c * c * (3.0 - 2.0 * c);\n"
                + "        c = mix(c, sc, 0.28);\n"
                + "        float y = dot(c, vec3(0.2126, 0.7152, 0.0722));\n"
                + "        return clamp(mix(vec3(y), c, 1.38), 0.0, 1.0);\n"
                + "    } else if (uDadaFilterFallback == 6) {\n"
                + "        vec3 sf = mix(c, vec3(0.5), -0.04) * 0.90 + vec3(0.07, 0.055, 0.06);\n"
                + "        return clamp(sf, 0.0, 1.0);\n"
                + "    } else if (uDadaFilterFallback == 7) {\n"
                + "        float y = dot(c, vec3(0.2126, 0.7152, 0.0722));\n"
                + "        vec3 sh = vec3(0.04, 0.09, 0.12) * (1.0 - y);\n"
                + "        vec3 hi = vec3(1.16, 1.01, 0.74);\n"
                + "        return clamp(mix(vec3(y), c, 0.72) * hi + sh, 0.0, 1.0);\n"
                + "    }\n"
                + "    return c;\n"
                + "}\n"
                + "void main() {\n"
                + "    // v9.7 Sprint 4 Section 3: Exact square aspect-fill inside OPPO's rounded orange frame + orientation-compensated UV\n"
                + "    vec2 p = (vUv - vec2(0.5)) / max(uHalfExt, vec2(0.01));\n"
                + "    vec2 boxUv = clamp(p * 0.5 + vec2(0.5), 0.0, 1.0);\n"
                + "    vec2 sUv;\n"
                + "    if (uRotMode == 1) {\n"
                + "        // Portrait (0) & Landscape-Left (270): counter FilterMenuCanvas2D's 90-deg vertex UV transpose\n"
                + "        sUv = vec2(boxUv.y, boxUv.x);\n"
                + "    } else if (uRotMode == 2) {\n"
                + "        // Landscape-Right (90): 180-deg opposite of 270\n"
                + "        sUv = vec2(1.0 - boxUv.y, 1.0 - boxUv.x);\n"
                + "    } else {\n"
                + "        sUv = boxUv;\n"
                + "    }\n"
                + "    vec3 c = clamp(" + sampleExpr + ", 0.0, 1.0);\n"
                + "    if (uDadaDualStyle == 1) {\n"
                + "        vec3 sc = c * c * (3.0 - 2.0 * c);\n"
                + "        c = mix(c, sc, 0.14);\n"
                + "        float luma = dot(c, vec3(0.2126, 0.7152, 0.0722));\n"
                + "        float mx = max(c.r, max(c.g, c.b));\n"
                + "        float mn = min(c.r, min(c.g, c.b));\n"
                + "        float sat = (mx > 0.001) ? ((mx - mn) / mx) : 0.0;\n"
                + "        c = clamp(mix(vec3(luma), c, mix(1.30, 1.16, smoothstep(0.35, 0.85, sat))) * vec3(0.996, 1.002, 1.022), 0.0, 1.0);\n"
                + "    } else if (uDadaDualStyle == 2) {\n"
                + "        vec3 sc = c * c * (3.0 - 2.0 * c);\n"
                + "        c = mix(c, sc, -0.06);\n"
                + "        float luma = dot(c, vec3(0.2126, 0.7152, 0.0722));\n"
                + "        float mx = max(c.r, max(c.g, c.b));\n"
                + "        float mn = min(c.r, min(c.g, c.b));\n"
                + "        float sat = (mx > 0.001) ? ((mx - mn) / mx) : 0.0;\n"
                + "        c = clamp(mix(vec3(luma), c, mix(0.90, 0.82, smoothstep(0.35, 0.85, sat))) * vec3(1.024, 1.002, 0.960), 0.0, 1.0);\n"
                + "    }\n"
                + "    vec3 graded = dadaApplyFilterThumb(c);\n"
                + "    vec2 q = abs(p) - vec2(1.0 - uCornerRad);\n"
                + "    float dist = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - uCornerRad;\n"
                + "    float aa = 1.0 - smoothstep(-0.024, 0.024, dist);\n"
                + "    gl_FragColor = vec4(graded * aa, aa);\n"
                + "}\n";
    }

    private static int compileThumbShader(int type, String src) {
        int s = GLES20.glCreateShader(type);
        if (s == 0) return 0;
        GLES20.glShaderSource(s, src);
        GLES20.glCompileShader(s);
        int[] ok = new int[1];
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0);
        if (ok[0] == 0) {
            Log.e(TAG, "thumb shader compile fail: " + GLES20.glGetShaderInfoLog(s));
            GLES20.glDeleteShader(s);
            return 0;
        }
        return s;
    }

    private static int linkThumbProgram(int mode) {
        int vs = compileThumbShader(GLES20.GL_VERTEX_SHADER, THUMB_VS);
        int fs = compileThumbShader(GLES20.GL_FRAGMENT_SHADER, buildThumbFs(mode));
        if (vs == 0 || fs == 0) {
            if (vs != 0) GLES20.glDeleteShader(vs);
            if (fs != 0) GLES20.glDeleteShader(fs);
            return 0;
        }
        int p = GLES20.glCreateProgram();
        GLES20.glAttachShader(p, vs);
        GLES20.glAttachShader(p, fs);
        GLES20.glLinkProgram(p);
        GLES20.glDeleteShader(vs);
        GLES20.glDeleteShader(fs);
        int[] ok = new int[1];
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0);
        if (ok[0] == 0) {
            Log.e(TAG, "thumb program link fail: " + GLES20.glGetProgramInfoLog(p));
            GLES20.glDeleteProgram(p);
            return 0;
        }
        int[] locs = new int[] {
                GLES20.glGetAttribLocation(p, "aPos"),
                GLES20.glGetAttribLocation(p, "aUv"),
                GLES20.glGetUniformLocation(p, "uInTex"),
                GLES20.glGetUniformLocation(p, "uDadaFilterLut"),
                GLES20.glGetUniformLocation(p, "uDadaDualStyle"),
                GLES20.glGetUniformLocation(p, "uDadaLutDim"),
                GLES20.glGetUniformLocation(p, "uDadaFilterFallback"),
                GLES20.glGetUniformLocation(p, "uHalfExt"),
                GLES20.glGetUniformLocation(p, "uCornerRad"),
                GLES20.glGetUniformLocation(p, "uRotMode")
        };
        sThumbLocMap.put(p, locs);
        return p;
    }

    private static void ensureThumbBuffers() {
        if (sThumbPosBuf == null) {
            float[] pos = new float[] { -1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f };
            sThumbPosBuf = ByteBuffer.allocateDirect(pos.length * 4)
                    .order(ByteOrder.nativeOrder()).asFloatBuffer();
            sThumbPosBuf.put(pos);
            sThumbPosBuf.position(0);
        }
        if (sThumbUvBuf == null) {
            float[] uv = new float[] { 0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f };
            sThumbUvBuf = ByteBuffer.allocateDirect(uv.length * 4)
                    .order(ByteOrder.nativeOrder()).asFloatBuffer();
            sThumbUvBuf.put(uv);
            sThumbUvBuf.position(0);
        }
        if (sThumbCropUvBuf == null) {
            // Center-square crop on 4:3 sensor feed keeps aspect balanced inside square carousel tiles
            float[] cuv = new float[] { 0.0f, 0.125f, 1.0f, 0.125f, 0.0f, 0.875f, 1.0f, 0.875f };
            sThumbCropUvBuf = ByteBuffer.allocateDirect(cuv.length * 4)
                    .order(ByteOrder.nativeOrder()).asFloatBuffer();
            sThumbCropUvBuf.put(cuv);
            sThumbCropUvBuf.position(0);
        }
    }

    private static int[] getOrUploadThumbLut(Context ctx, String token) {
        int[] cached = sThumbLutTexMap.get(token);
        if (cached != null) return cached;
        LutEntry entry = resolveLutEntry(ctx, token);
        if (entry == null || entry.dim <= 1 || entry.strip == null) {
            int[] none = new int[] { 0, 0 };
            sThumbLutTexMap.put(token, none);
            return none;
        }
        int[] ids = new int[1];
        GLES20.glGenTextures(1, ids, 0);
        int tex = ids[0];
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1);
        ByteBuffer dup = entry.strip.duplicate();
        dup.position(0);
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA,
                entry.dim * entry.dim, entry.dim, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, dup);
        int[] out = new int[] { tex, entry.dim };
        sThumbLutTexMap.put(token, out);
        return out;
    }

    private static int readFilterScreenOrientation() {
        if (!sFilterOrientChecked) {
            sFilterOrientChecked = true;
            try {
                Class<?> fu = Class.forName("com.oplus.camera.filter.FilterUtil");
                java.lang.reflect.Field f = fu.getDeclaredField("sScreenOrientation");
                f.setAccessible(true);
                sFilterOrientField = f;
            } catch (Throwable ignored) {}
        }
        if (sFilterOrientField != null) {
            try {
                return sFilterOrientField.getInt(null);
            } catch (Throwable ignored) {}
        }
        return 0;
    }

    /**
     * Hooked into IpuFilterSdk.drawFiltersFrameMap: renders live camera-preview (or static bitmap)
     * 3D-LUT-graded thumbnails straight into OplusCamera's filter atlas texture (outTexId) using
     * the exact same 157 bundled LUTs as live preview & DadaJpegSaver, with zero APS dependency.
     */
    public static void drawFilterMenuThumbs(Context ctx, List<?> items, int inTexId, int outTexId,
                                            int texTarget, float padding, float angle) {
        if (items == null || items.isEmpty() || outTexId <= 0) return;
        long nowMs = SystemClock.uptimeMillis();
        sLastThumbDrawMs = nowMs;
        if (sThumbDrawFpsWindowMs == 0L || nowMs - sThumbDrawFpsWindowMs > 5000L) {
            sThumbDrawFpsWindowMs = nowMs;
            sThumbDrawFpsCount = 0;
        }
        sThumbDrawFpsCount++;
        long drawDt = nowMs - sThumbDrawFpsWindowMs;
        if (drawDt >= 2000L) {
            Log.i(TAG, "drawFilterMenuThumbs: drawFps="
                    + String.format(Locale.US, "%.1f", (sThumbDrawFpsCount * 1000.0f) / drawDt)
                    + " snapGen=" + sSnapGen);
            sThumbDrawFpsCount = 0;
            sThumbDrawFpsWindowMs = nowMs;
        }
        EGLContext curCtx = EGL14.eglGetCurrentContext();
        if (curCtx == null || curCtx.equals(EGL14.EGL_NO_CONTEXT)) return;

        if (!curCtx.equals(sThumbCtx)) {
            sThumbCtx = curCtx;
            sThumbFbo = 0;
            sThumbProgOes = 0;
            sThumbProg2d = 0;
            sThumbProgGrad = 0;
            sThumbDummyTex = 0;
            sThumbBmpTex = 0;
            sThumbSnapTex = 0;
            sThumbSnapGen = -1;
            sThumbLutTexMap.clear();
            sThumbLocMap.clear();
            sThumbLoggedSig = null;
            sThumbLoggedLive = false;
        }

        // Save caller GL state completely so GLProducerRender2D never sees dirty bindings or GL error 1282
        int[] prevFbo = new int[1];
        int[] prevProg = new int[1];
        int[] prevVp = new int[4];
        int[] prevActive = new int[1];
        int[] prevTex0_2d = new int[1];
        int[] prevTex0_oes = new int[1];
        int[] prevTex7_2d = new int[1];
        int[] prevVbo = new int[1];
        GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, prevFbo, 0);
        GLES20.glGetIntegerv(GLES20.GL_CURRENT_PROGRAM, prevProg, 0);
        GLES20.glGetIntegerv(GLES20.GL_VIEWPORT, prevVp, 0);
        GLES20.glGetIntegerv(GLES20.GL_ACTIVE_TEXTURE, prevActive, 0);
        GLES20.glGetIntegerv(GLES20.GL_ARRAY_BUFFER_BINDING, prevVbo, 0);
        boolean wasScissor = GLES20.glIsEnabled(GLES20.GL_SCISSOR_TEST);
        boolean wasBlend = GLES20.glIsEnabled(GLES20.GL_BLEND);
        boolean wasDepth = GLES20.glIsEnabled(GLES20.GL_DEPTH_TEST);
        boolean wasCull = GLES20.glIsEnabled(GLES20.GL_CULL_FACE);

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glGetIntegerv(GLES20.GL_TEXTURE_BINDING_2D, prevTex0_2d, 0);
        GLES20.glGetIntegerv(GL_TEXTURE_BINDING_EXTERNAL_OES, prevTex0_oes, 0);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + LUT_TEX_UNIT);
        GLES20.glGetIntegerv(GLES20.GL_TEXTURE_BINDING_2D, prevTex7_2d, 0);

        int lastPosLoc = -1;
        int lastUvLoc = -1;
        try {
            ensureThumbBuffers();
            if (sThumbFbo == 0) {
                int[] f = new int[1];
                GLES20.glGenFramebuffers(1, f, 0);
                sThumbFbo = f[0];
            }
            if (sThumbDummyTex == 0) {
                int[] t = new int[1];
                GLES20.glGenTextures(1, t, 0);
                sThumbDummyTex = t[0];
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + LUT_TEX_UNIT);
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, sThumbDummyTex);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
                ByteBuffer px = ByteBuffer.allocateDirect(4);
                px.put((byte) 255).put((byte) 255).put((byte) 255).put((byte) 255);
                px.position(0);
                GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, 1, 1, 0,
                        GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, px);
            }

            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, sThumbFbo);
            GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
                    GLES20.GL_TEXTURE_2D, outTexId, 0);
            int status = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER);
            if (status != GLES20.GL_FRAMEBUFFER_COMPLETE) {
                Log.w(TAG, "drawFilterMenuThumbs: FBO incomplete 0x" + Integer.toHexString(status) + " outTex=" + outTexId);
                return;
            }

            GLES20.glDisable(GLES20.GL_SCISSOR_TEST);
            GLES20.glDisable(GLES20.GL_BLEND);
            GLES20.glDisable(GLES20.GL_DEPTH_TEST);
            GLES20.glDisable(GLES20.GL_CULL_FACE);
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);

            // Upload latest live 96x96 camera snapshot when inTexId == 0
            int snapTexReady = 0;
            if (inTexId <= 0) {
                int g = sSnapGen;
                if (g > 0 && g != sThumbSnapGen) {
                    byte[] copy = null;
                    synchronized (sSnapLock) {
                        if (sSnapPixels != null && sSnapGen == g) {
                            if (sThumbUploadBuf == null) {
                                sThumbUploadBuf = ByteBuffer.allocateDirect(SNAP_SZ * SNAP_SZ * 4);
                            }
                            sThumbUploadBuf.position(0);
                            sThumbUploadBuf.put(sSnapPixels);
                            sThumbUploadBuf.position(0);
                            copy = sSnapPixels;
                        }
                    }
                    if (copy != null) {
                        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
                        if (sThumbSnapTex == 0) {
                            int[] st = new int[1];
                            GLES20.glGenTextures(1, st, 0);
                            sThumbSnapTex = st[0];
                            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, sThumbSnapTex);
                            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
                            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
                            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
                            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
                        } else {
                            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, sThumbSnapTex);
                        }
                        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1);
                        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, SNAP_SZ, SNAP_SZ, 0,
                                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, sThumbUploadBuf);
                        sThumbSnapGen = g;
                        if (!sThumbLoggedLive) {
                            sThumbLoggedLive = true;
                            Log.i(TAG, "drawFilterMenuThumbs: live 96x96 preview snapshot active (gen=" + g + ")");
                        }
                    }
                }
                if (sThumbSnapTex != 0 && sThumbSnapGen > 0) {
                    snapTexReady = sThumbSnapTex;
                }
            }

            // Clear atlas transparent so rounded-rect corners blend smoothly inside OPPO's highlight ring
            GLES20.glClearColor(0f, 0f, 0f, 0f);
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);

            int styleMode = getActiveStyleMode();
            int screenOrient = readFilterScreenOrientation();
            int boundProg = 0;
            int drawn = 0;
            int lutHits = 0;
            int firstRw = 0, firstRh = 0, firstRotMode = 0;
            float firstHx = 0.495f, firstHy = 0.495f;
            StringBuilder sigSb = null;
            boolean wantLog = (sThumbLoggedSig == null) || (screenOrient != sLastLoggedOrient);
            if (wantLog) sigSb = new StringBuilder();

            for (int i = 0; i < items.size(); i++) {
                Object obj = items.get(i);
                if (!(obj instanceof Map)) continue;
                Map<?, ?> m = (Map<?, ?>) obj;
                Object rObj = m.get("drawing_item_rect");
                if (!(rObj instanceof Rect)) continue;
                Rect rect = (Rect) rObj;
                int rw = rect.width();
                int rh = rect.height();
                if (rw <= 0 || rh <= 0) continue;

                Object tObj = m.get("drawing_item_filter_type");
                String ftype = (tObj instanceof String) ? ((String) tObj).trim() : "default";
                Object bObj = m.get("drawing_item_thumb_bitmap");
                Bitmap bmp = (bObj instanceof Bitmap && !((Bitmap) bObj).isRecycled()) ? (Bitmap) bObj : null;

                int prog;
                int useMode;
                int src2dTex = inTexId;
                if (bmp != null) {
                    useMode = 1;
                    if (sThumbProg2d == 0) sThumbProg2d = linkThumbProgram(1);
                    prog = sThumbProg2d;
                } else if (inTexId > 0 && texTarget == GL_TEXTURE_EXTERNAL_OES) {
                    useMode = 0;
                    if (sThumbProgOes == 0) sThumbProgOes = linkThumbProgram(0);
                    prog = sThumbProgOes;
                } else if (inTexId > 0) {
                    useMode = 1;
                    if (sThumbProg2d == 0) sThumbProg2d = linkThumbProgram(1);
                    prog = sThumbProg2d;
                } else if (snapTexReady > 0) {
                    useMode = 1;
                    src2dTex = snapTexReady;
                    if (sThumbProg2d == 0) sThumbProg2d = linkThumbProgram(1);
                    prog = sThumbProg2d;
                } else {
                    useMode = 2;
                    if (sThumbProgGrad == 0) sThumbProgGrad = linkThumbProgram(2);
                    prog = sThumbProgGrad;
                }
                if (prog == 0) continue;
                int[] locs = sThumbLocMap.get(prog);
                if (locs == null) continue;

                if (prog != boundProg) {
                    if (lastPosLoc >= 0) GLES20.glDisableVertexAttribArray(lastPosLoc);
                    if (lastUvLoc >= 0) GLES20.glDisableVertexAttribArray(lastUvLoc);
                    GLES20.glUseProgram(prog);
                    boundProg = prog;
                    lastPosLoc = locs[0];
                    lastUvLoc = locs[1];
                    if (lastPosLoc >= 0) {
                        GLES20.glEnableVertexAttribArray(lastPosLoc);
                        sThumbPosBuf.position(0);
                        GLES20.glVertexAttribPointer(lastPosLoc, 2, GLES20.GL_FLOAT, false, 0, sThumbPosBuf);
                    }
                    if (lastUvLoc >= 0) {
                        GLES20.glEnableVertexAttribArray(lastUvLoc);
                        sThumbUvBuf.position(0);
                        GLES20.glVertexAttribPointer(lastUvLoc, 2, GLES20.GL_FLOAT, false, 0, sThumbUvBuf);
                    }
                    if (locs[2] >= 0) GLES20.glUniform1i(locs[2], 0);
                    if (locs[3] >= 0) GLES20.glUniform1i(locs[3], LUT_TEX_UNIT);
                    if (locs[4] >= 0) GLES20.glUniform1i(locs[4], styleMode);
                }

                if (bmp != null) {
                    GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
                    if (sThumbBmpTex == 0) {
                        int[] bt = new int[1];
                        GLES20.glGenTextures(1, bt, 0);
                        sThumbBmpTex = bt[0];
                        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, sThumbBmpTex);
                        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
                        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
                        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
                        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
                    } else {
                        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, sThumbBmpTex);
                    }
                    GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0);
                } else if (useMode == 0) {
                    GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
                    GLES20.glBindTexture(GL_TEXTURE_EXTERNAL_OES, inTexId);
                } else if (useMode == 1) {
                    GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
                    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, src2dTex);
                }

                int lutDim = 0;
                int lutTex = sThumbDummyTex;
                int fbId = 0;
                if (!isDefaultFilterToken(ftype)) {
                    String token = normalizeFilterToken(ftype);
                    GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + LUT_TEX_UNIT);
                    int[] ld = getOrUploadThumbLut(ctx, token);
                    if (ld[0] > 0 && ld[1] > 1) {
                        lutTex = ld[0];
                        lutDim = ld[1];
                        lutHits++;
                    } else {
                        fbId = classifyFallbackFilter(token.toLowerCase(Locale.US));
                    }
                }
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + LUT_TEX_UNIT);
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, lutTex);
                if (locs[5] >= 0) GLES20.glUniform1i(locs[5], lutDim);
                if (locs[6] >= 0) GLES20.glUniform1i(locs[6], fbId);

                // Compute exact square half-extents inside rect so swatch fills 100% of OPPO's rounded orange frame
                // with zero top/bottom gaps and zero overflow across both portrait and landscape.
                float hx = 0.495f;
                float hy = 0.495f;
                if (padding > 0.005f && padding < 0.35f) {
                    if (rw >= rh) {
                        hx = Math.max(0.20f, (0.5f - padding) * 0.99f);
                        hy = 0.495f;
                    } else {
                        hx = 0.495f;
                        hy = Math.max(0.20f, (0.5f - padding) * 0.99f);
                    }
                } else if (rw > rh + 2) {
                    hx = Math.max(0.20f, (0.5f * (float) rh / (float) rw) * 0.99f);
                    hy = 0.495f;
                } else if (rh > rw + 2) {
                    hx = 0.495f;
                    hy = Math.max(0.20f, (0.5f * (float) rw / (float) rh) * 0.99f);
                }
                int rotMode = 0;
                if (bmp == null && inTexId <= 0 && snapTexReady > 0) {
                    // sSnapTex is portrait physical prevFbo; FilterMenuCanvas2D transposes (u,v) via :array_8a.
                    // Orient 0 (portrait) & 270 (landscape-left) -> rotMode 1 (boxUv.yx); orient 90 -> rotMode 2 (1-boxUv.yx).
                    rotMode = (screenOrient == 90) ? 2 : 1;
                }
                if (locs[7] >= 0) GLES20.glUniform2f(locs[7], hx, hy);
                if (locs[8] >= 0) GLES20.glUniform1f(locs[8], 0.38f);
                if (locs[9] >= 0) GLES20.glUniform1i(locs[9], rotMode);
                if (drawn == 0) {
                    firstRw = rw;
                    firstRh = rh;
                    firstHx = hx;
                    firstHy = hy;
                    firstRotMode = rotMode;
                }

                GLES20.glViewport(rect.left, rect.top, rw, rh);
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
                drawn++;

                if (wantLog) {
                    if (i > 0) sigSb.append(',');
                    sigSb.append(ftype).append(lutDim > 0 ? ("[" + lutDim + "]") : (fbId > 0 ? ("[fb" + fbId + "]") : "[0]"));
                }
            }

            GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
                    GLES20.GL_TEXTURE_2D, 0, 0);

            if (wantLog && drawn > 0) {
                int glErr = GLES20.glGetError();
                sThumbLoggedSig = sigSb.toString();
                sLastLoggedOrient = screenOrient;
                Log.i(TAG, "drawFilterMenuThumbs: drawn=" + drawn + "/" + items.size()
                        + " lutHits=" + lutHits + " inTex=" + inTexId + " outTex=" + outTexId
                        + " target=0x" + Integer.toHexString(texTarget) + " orient=" + screenOrient
                        + " rect0=" + firstRw + "x" + firstRh + " pad=" + padding + " ang=" + angle
                        + " halfExt=(" + String.format(Locale.US, "%.3f,%.3f", firstHx, firstHy)
                        + ") rotMode=" + firstRotMode + " glErr=" + glErr
                        + " items=" + sThumbLoggedSig);
            }
        } catch (Throwable t) {
            Log.w(TAG, "drawFilterMenuThumbs err: " + t);
        } finally {
            if (lastPosLoc >= 0) GLES20.glDisableVertexAttribArray(lastPosLoc);
            if (lastUvLoc >= 0) GLES20.glDisableVertexAttribArray(lastUvLoc);
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, prevFbo[0]);
            GLES20.glUseProgram(prevProg[0]);
            GLES20.glViewport(prevVp[0], prevVp[1], prevVp[2], prevVp[3]);
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, prevVbo[0]);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, prevTex0_2d[0]);
            GLES20.glBindTexture(GL_TEXTURE_EXTERNAL_OES, prevTex0_oes[0]);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + LUT_TEX_UNIT);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, prevTex7_2d[0]);
            GLES20.glActiveTexture(prevActive[0] != 0 ? prevActive[0] : GLES20.GL_TEXTURE0);
            if (wasScissor) GLES20.glEnable(GLES20.GL_SCISSOR_TEST); else GLES20.glDisable(GLES20.GL_SCISSOR_TEST);
            if (wasBlend) GLES20.glEnable(GLES20.GL_BLEND); else GLES20.glDisable(GLES20.GL_BLEND);
            if (wasDepth) GLES20.glEnable(GLES20.GL_DEPTH_TEST); else GLES20.glDisable(GLES20.GL_DEPTH_TEST);
            if (wasCull) GLES20.glEnable(GLES20.GL_CULL_FACE); else GLES20.glDisable(GLES20.GL_CULL_FACE);
        }
    }

    private DadaPreviewStyle() {}

    public static TonemapCurve getTonemapCurve(int styleInt) {
        boolean natural = (styleInt != 0);
        if (!natural) {
            if (sVibrantCurve == null) {
                // Vibrant: true sRGB EOTF + crisp clean S-curve (p50 matches flagship ~108, zero haze, zero black crush)
                sVibrantCurve = buildCurve(1.00, 1.00, 1.00, false);
            }
            return sVibrantCurve;
        } else {
            if (sNaturalCurve == null) {
                // Natural (HNCS): true sRGB EOTF + medium-format Hasselblad contrast & refined organic warmth (p50 ~98)
                sNaturalCurve = buildCurve(1.01, 0.99, 0.96, true);
            }
            return sNaturalCurve;
        }
    }

    private static TonemapCurve buildCurve(double scaleR, double scaleG, double scaleB, boolean naturalHncs) {
        final int n = 33;
        float[] r = new float[n * 2];
        float[] g = new float[n * 2];
        float[] b = new float[n * 2];
        for (int i = 0; i < n; i++) {
            double x = (double) i / (double) (n - 1);
            r[i * 2] = (float) x;
            g[i * 2] = (float) x;
            b[i * 2] = (float) x;
            r[i * 2 + 1] = evalChannel(x, scaleR, naturalHncs);
            g[i * 2 + 1] = evalChannel(x, scaleG, naturalHncs);
            b[i * 2 + 1] = evalChannel(x, scaleB, naturalHncs);
        }
        return new TonemapCurve(r, g, b);
    }

    private static float evalChannel(double x, double chScale, boolean naturalHncs) {
        if (x <= 0.0) return 0.0f;
        if (x >= 1.0) return 1.0f;
        // Exact IEC 61966-2-1 sRGB OETF from linear sensor radiance (zero linear black crush!)
        double y = (x <= 0.0031308) ? (12.92 * x) : (1.055 * Math.pow(x, 1.0 / 2.4) - 0.055);
        // Smooth sRGB-domain Hermite S-curve to remove opMode=0 haze cleanly while keeping p50/p99 bright
        double s = y * y * (3.0 - 2.0 * y);
        if (naturalHncs) {
            y = (0.78 * y + 0.22 * s) * chScale;
        } else {
            y = (0.86 * y + 0.14 * s) * chScale;
        }
        if (y < 0.0) y = 0.0;
        if (y > 1.0) y = 1.0;
        return (float) y;
    }

    /** Reads true live pref_dual_style_key directly from DataManager (0=Vibrant, 1/2=Natural). */
    public static int readLiveStyleFromDataManager(int fallback) {
        try {
            Class<?> dmCls = Class.forName("com.oplus.camera.data.DataManager");
            Object dm = dmCls.getMethod("getInstance").invoke(null);
            if (dm != null) {
                Object dk = Class.forName("dd.d").getField("a").get(null);
                Class<?> dkCls = Class.forName("com.oplus.camera.data.DataKey");
                Object val = dmCls.getMethod("b", dkCls, Object.class).invoke(dm, dk, String.valueOf(fallback));
                if (val != null) {
                    String s = String.valueOf(val).trim();
                    if ("1".equals(s) || "2".equals(s)) return 2;
                    if ("0".equals(s)) return 0;
                }
            }
        } catch (Throwable ignored) {}
        return fallback;
    }

    /** Called from BaseMode preview startup right after fg.b(Lcb/q;->v, style). */
    public static void applyToConfig(Object fg, int styleInt) {
        if (fg == null) return;
        int realStyle = readLiveStyleFromDataManager(styleInt);
        sStyleMode = (realStyle != 0) ? 2 : 1;
        try {
            Method m = fg.getClass().getMethod("b", CaptureRequest.Key.class, Object.class);
            // Keep Qualcomm Spectra native ADRC/LTM/GTM active (TONEMAP_MODE_HIGH_QUALITY) —
            // dual-style Hasselblad color science runs cleanly in GPU preview & DadaJpegSaver without crushing shadows.
            m.invoke(fg, CaptureRequest.TONEMAP_MODE, Integer.valueOf(CaptureRequest.TONEMAP_MODE_HIGH_QUALITY));
            Log.i(TAG, "applyToConfig: ISP TONEMAP_MODE_HIGH_QUALITY active for realStyle=" + realStyle
                    + " (arg=" + styleInt + ", mode=" + sStyleMode + (realStyle == 0 ? " Vibrant)" : " Natural)"));
        } catch (Throwable t) {
            Log.w(TAG, "applyToConfig failed", t);
        }
    }

    /** Called from BaseMode.onDataChanged right after a1.y(Lcb/q;->v, style, true). */
    public static void applyToOneCamera(Object oneCam, int styleInt) {
        if (oneCam == null) return;
        int realStyle = readLiveStyleFromDataManager(styleInt);
        sStyleMode = (realStyle != 0) ? 2 : 1;
        try {
            Method m = oneCam.getClass().getMethod("y", CaptureRequest.Key.class, Object.class, boolean.class);
            m.invoke(oneCam, CaptureRequest.TONEMAP_MODE, Integer.valueOf(CaptureRequest.TONEMAP_MODE_HIGH_QUALITY), Boolean.TRUE);
            Log.i(TAG, "applyToOneCamera: LIVE Hasselblad style switched to realStyle=" + realStyle
                    + " (arg=" + styleInt + ", mode=" + sStyleMode + (realStyle == 0 ? " Vibrant)" : " Natural)"));
        } catch (Throwable t) {
            Log.w(TAG, "applyToOneCamera failed", t);
        }
    }

    public static void setActiveStyle(String val) {
        if ("1".equals(val) || "2".equals(val)) {
            sStyleMode = 2;
        } else if ("0".equals(val)) {
            sStyleMode = 1;
        }
        Log.i(TAG, "setActiveStyle(" + val + ") -> mode=" + sStyleMode);
    }

    public static int getActiveStyleMode() {
        int cur = sStyleMode;
        if (cur >= 0) return cur;
        int resolved = 1; // default Vibrant ("0")
        try {
            Class<?> dmCls = Class.forName("com.oplus.camera.data.DataManager");
            Object dm = dmCls.getMethod("getInstance").invoke(null);
            if (dm != null) {
                Object dk = Class.forName("dd.d").getField("a").get(null);
                Class<?> dkCls = Class.forName("com.oplus.camera.data.DataKey");
                Object val = dmCls.getMethod("b", dkCls, Object.class).invoke(dm, dk, "0");
                if (val != null) {
                    String s = String.valueOf(val);
                    resolved = ("1".equals(s) || "2".equals(s)) ? 2 : 1;
                }
            }
        } catch (Throwable ignored) {}
        sStyleMode = resolved;
        return resolved;
    }

    public static String patchShader(int shaderType, String src) {
        if (shaderType != GL_FRAGMENT_SHADER || src == null) return src;
        if (!src.contains("samplerExternalOES")) return src;
        if (src.contains("layout (yuv)") || src.contains("layout(yuv)")
                || src.contains("__samplerExternal2DY2YEXT")) {
            return src;
        }
        if (src.contains("uDadaDualStyle")) return src;

        // Detect exact RGB output variable name used by this GLSL 300 es shader
        String outVar = null;
        if (src.contains("out vec4 vFragColor")) {
            outVar = "vFragColor";
        } else if (src.contains("out vec4 outColor0")) {
            outVar = "outColor0";
        } else if (src.contains("out vec4 outColor")) {
            outVar = "outColor";
        } else if (src.contains("gl_FragColor")) {
            outVar = "gl_FragColor";
        }
        if (outVar == null) return src;

        // Detect UV coord variable for subtle medium-format vignette in Natural mode
        String uvVar = "vec2(0.5, 0.5)";
        if (src.contains("vTextureCoord")) {
            uvVar = "vTextureCoord";
        } else if (src.contains("vTexCoords")) {
            uvVar = "vTexCoords";
        } else if (src.contains("vSharedTexCoord")) {
            uvVar = "vSharedTexCoord";
        }

        // Insert uniform + grading helper right before "void main"
        int mainIdx = src.indexOf("void main");
        if (mainIdx < 0) return src;
        int lastBrace = src.lastIndexOf('}');
        if (lastBrace <= mainIdx) return src;

        boolean isEs3 = src.contains("#version 300 es") || !"gl_FragColor".equals(outVar);
        String texFn = isEs3 ? "texture" : "texture2D";

        // Auto-detect samplerExternalOES uniform name for real 8-tap optical Soft Light highlight bloom
        String oesSampler = null;
        try {
            int idxOes = src.indexOf("samplerExternalOES");
            if (idxOes >= 0) {
                int semi = src.indexOf(';', idxOes);
                if (semi > idxOes) {
                    String decl = src.substring(idxOes + "samplerExternalOES".length(), semi).trim();
                    int sp = decl.lastIndexOf(' ');
                    String cand = (sp >= 0) ? decl.substring(sp + 1).trim() : decl;
                    if (!cand.isEmpty() && cand.matches("[A-Za-z_][A-Za-z0-9_]*")) {
                        oesSampler = cand;
                    }
                }
            }
        } catch (Throwable ignored) {}

        String sharpBody;
        String softLightBody;
        if (oesSampler != null && !uvVar.startsWith("vec2(")) {
            sharpBody =
                    "    if (abs(uDadaMasterB.y) > 0.005) {\n"
                    + "        vec2 ds = vec2(0.0014, 0.0014);\n"
                    + "        vec3 n1 = " + texFn + "(" + oesSampler + ", clamp(uv + vec2( ds.x, 0.0), 0.0, 1.0)).rgb;\n"
                    + "        vec3 n2 = " + texFn + "(" + oesSampler + ", clamp(uv + vec2(-ds.x, 0.0), 0.0, 1.0)).rgb;\n"
                    + "        vec3 n3 = " + texFn + "(" + oesSampler + ", clamp(uv + vec2(0.0,  ds.y), 0.0, 1.0)).rgb;\n"
                    + "        vec3 n4 = " + texFn + "(" + oesSampler + ", clamp(uv + vec2(0.0, -ds.y), 0.0, 1.0)).rgb;\n"
                    + "        vec3 nAvg = 0.25 * (n1 + n2 + n3 + n4);\n"
                    + "        float lDiff = dot(rawC - nAvg, vec3(0.2126, 0.7152, 0.0722));\n"
                    + "        c = clamp(c + vec3(clamp(lDiff * uDadaMasterB.y * 1.65, -0.22, 0.22)), 0.0, 1.0);\n"
                    + "    }\n";
            softLightBody =
                    "    if (uDadaMasterB.w > 0.01) {\n"
                    + "        float sl = uDadaMasterB.w;\n"
                    + "        float sln = clamp(sl, 0.0, 1.25);\n"
                    + "        float spread = mix(0.68, 1.42, clamp(sln / 1.18, 0.0, 1.0));\n"
                    + "        vec2 r1 = vec2(0.0075, 0.0075) * spread;\n"
                    + "        vec2 r2 = vec2(0.0175, 0.0175) * spread;\n"
                    + "        vec2 r3 = vec2(0.0320, 0.0320) * spread;\n"
                    + "        vec3 t1 = " + texFn + "(" + oesSampler + ", clamp(uv + vec2( r1.x, 0.0), 0.0, 1.0)).rgb;\n"
                    + "        vec3 t2 = " + texFn + "(" + oesSampler + ", clamp(uv + vec2(-r1.x, 0.0), 0.0, 1.0)).rgb;\n"
                    + "        vec3 t3 = " + texFn + "(" + oesSampler + ", clamp(uv + vec2(0.0,  r1.y), 0.0, 1.0)).rgb;\n"
                    + "        vec3 t4 = " + texFn + "(" + oesSampler + ", clamp(uv + vec2(0.0, -r1.y), 0.0, 1.0)).rgb;\n"
                    + "        vec3 t5 = " + texFn + "(" + oesSampler + ", clamp(uv + vec2( r2.x,  r2.y), 0.0, 1.0)).rgb;\n"
                    + "        vec3 t6 = " + texFn + "(" + oesSampler + ", clamp(uv + vec2(-r2.x,  r2.y), 0.0, 1.0)).rgb;\n"
                    + "        vec3 t7 = " + texFn + "(" + oesSampler + ", clamp(uv + vec2( r2.x, -r2.y), 0.0, 1.0)).rgb;\n"
                    + "        vec3 t8 = " + texFn + "(" + oesSampler + ", clamp(uv + vec2(-r2.x, -r2.y), 0.0, 1.0)).rgb;\n"
                    + "        vec3 t9 = " + texFn + "(" + oesSampler + ", clamp(uv + vec2( r3.x, 0.0), 0.0, 1.0)).rgb;\n"
                    + "        vec3 t10 = " + texFn + "(" + oesSampler + ", clamp(uv + vec2(-r3.x, 0.0), 0.0, 1.0)).rgb;\n"
                    + "        vec3 t11 = " + texFn + "(" + oesSampler + ", clamp(uv + vec2(0.0,  r3.y), 0.0, 1.0)).rgb;\n"
                    + "        vec3 t12 = " + texFn + "(" + oesSampler + ", clamp(uv + vec2(0.0, -r3.y), 0.0, 1.0)).rgb;\n"
                    + "        // Per-tap highlight extraction BEFORE Gaussian sum so bright edges genuinely bloom into dark neighbors\n"
                    + "        vec3 bloom = vec3(0.0);\n"
                    + "        bloom += t1  * smoothstep(0.42, 0.90, dot(t1,  vec3(0.2126, 0.7152, 0.0722))) * 0.11;\n"
                    + "        bloom += t2  * smoothstep(0.42, 0.90, dot(t2,  vec3(0.2126, 0.7152, 0.0722))) * 0.11;\n"
                    + "        bloom += t3  * smoothstep(0.42, 0.90, dot(t3,  vec3(0.2126, 0.7152, 0.0722))) * 0.11;\n"
                    + "        bloom += t4  * smoothstep(0.42, 0.90, dot(t4,  vec3(0.2126, 0.7152, 0.0722))) * 0.11;\n"
                    + "        bloom += t5  * smoothstep(0.42, 0.90, dot(t5,  vec3(0.2126, 0.7152, 0.0722))) * 0.085;\n"
                    + "        bloom += t6  * smoothstep(0.42, 0.90, dot(t6,  vec3(0.2126, 0.7152, 0.0722))) * 0.085;\n"
                    + "        bloom += t7  * smoothstep(0.42, 0.90, dot(t7,  vec3(0.2126, 0.7152, 0.0722))) * 0.085;\n"
                    + "        bloom += t8  * smoothstep(0.42, 0.90, dot(t8,  vec3(0.2126, 0.7152, 0.0722))) * 0.085;\n"
                    + "        bloom += t9  * smoothstep(0.42, 0.90, dot(t9,  vec3(0.2126, 0.7152, 0.0722))) * 0.055;\n"
                    + "        bloom += t10 * smoothstep(0.42, 0.90, dot(t10, vec3(0.2126, 0.7152, 0.0722))) * 0.055;\n"
                    + "        bloom += t11 * smoothstep(0.42, 0.90, dot(t11, vec3(0.2126, 0.7152, 0.0722))) * 0.055;\n"
                    + "        bloom += t12 * smoothstep(0.42, 0.90, dot(t12, vec3(0.2126, 0.7152, 0.0722))) * 0.055;\n"
                    + "        bloom *= vec3(1.06, 1.02, 0.96);\n"
                    + "        // Subtle optical soft-focus micro-diffusion + dreamy Pro-Mist veil + screen halation\n"
                    + "        vec3 softAvg = 0.25 * (t1 + t2 + t3 + t4);\n"
                    + "        vec3 softC = mix(c, softAvg, clamp(0.14 * sln * sln, 0.0, 0.24));\n"
                    + "        vec3 veiled = softC * (1.0 - 0.09 * sln) + vec3(0.036, 0.032, 0.028) * (sln * sln);\n"
                    + "        c = 1.0 - (1.0 - clamp(veiled, 0.0, 1.0)) * (1.0 - clamp(bloom * (0.98 * sln), 0.0, 0.90));\n"
                    + "        c = clamp(c, 0.0, 1.0);\n"
                    + "    }\n";
        } else {
            sharpBody = "";
            softLightBody =
                    "    if (uDadaMasterB.w > 0.01) {\n"
                    + "        float sl = uDadaMasterB.w;\n"
                    + "        float y = dot(c, vec3(0.2126, 0.7152, 0.0722));\n"
                    + "        float hl = smoothstep(0.48, 0.96, y);\n"
                    + "        vec3 veiled = c * (1.0 - 0.08 * sl) + vec3(0.036, 0.032, 0.030) * sl;\n"
                    + "        vec3 glow = c * hl * vec3(0.42, 0.40, 0.36) * sl;\n"
                    + "        c = clamp(1.0 - (1.0 - veiled) * (1.0 - glow), 0.0, 1.0);\n"
                    + "    }\n";
        }

        String helper =
                "\nuniform int uDadaDualStyle;\n"
                + "uniform int uDadaLutDim;\n"
                + "uniform int uDadaFilterFallback;\n"
                + "uniform int uDadaSoftLight;\n"
                + "uniform vec4 uDadaMasterA;\n" // (styleIntensity[0..1], contrast[-1..1], sat[-1..1], coldWarm[-1..1])
                + "uniform vec4 uDadaMasterB;\n" // (cyanMagenta[-1..1], sharpness[-1..1], vignette[0..1], softLight[0..1])
                + "uniform vec3 uDadaLensTone;\n" // Cross-lens neutral WB parity & smooth 120ms lens-flip bridge
                + "uniform sampler2D uDadaFilterLut;\n"
                + "vec3 dadaApplyFilter(vec3 c) {\n"
                + "    c = clamp(c, 0.0, 1.0);\n"
                + "    if (uDadaLutDim > 1) {\n"
                + "        float fN = float(uDadaLutDim);\n"
                + "        float maxIdx = fN - 1.0;\n"
                + "        float bScaled = c.b * maxIdx;\n"
                + "        float b0 = floor(bScaled);\n"
                + "        float b1 = min(b0 + 1.0, maxIdx);\n"
                + "        float fb = bScaled - b0;\n"
                + "        float invW = 1.0 / (fN * fN);\n"
                + "        float rOff = c.r * maxIdx + 0.5;\n"
                + "        float v = (c.g * maxIdx + 0.5) / fN;\n"
                + "        vec3 s0 = " + texFn + "(uDadaFilterLut, vec2((b0 * fN + rOff) * invW, v)).rgb;\n"
                + "        vec3 s1 = " + texFn + "(uDadaFilterLut, vec2((b1 * fN + rOff) * invW, v)).rgb;\n"
                + "        return clamp(mix(s0, s1, fb), 0.0, 1.0);\n"
                + "    }\n"
                + "    if (uDadaFilterFallback == 1) {\n"
                + "        float y = dot(c, vec3(0.30, 0.59, 0.11));\n"
                + "        float sc = y * y * (3.0 - 2.0 * y);\n"
                + "        y = mix(y, sc, 0.35);\n"
                + "        return vec3(clamp(y, 0.0, 1.0));\n"
                + "    } else if (uDadaFilterFallback == 2) {\n"
                + "        vec3 w = c * vec3(1.10, 1.02, 0.84) + vec3(0.02, 0.01, 0.00);\n"
                + "        float y = dot(w, vec3(0.2126, 0.7152, 0.0722));\n"
                + "        return clamp(mix(vec3(y), w, 1.08), 0.0, 1.0);\n"
                + "    } else if (uDadaFilterFallback == 3) {\n"
                + "        vec3 k = c * vec3(0.88, 1.01, 1.14) + vec3(0.00, 0.01, 0.02);\n"
                + "        float y = dot(k, vec3(0.2126, 0.7152, 0.0722));\n"
                + "        return clamp(mix(vec3(y), k, 0.85), 0.0, 1.0);\n"
                + "    } else if (uDadaFilterFallback == 4) {\n"
                + "        vec3 e = c * vec3(0.92, 1.08, 0.96) + vec3(0.00, 0.015, 0.01);\n"
                + "        float y = dot(e, vec3(0.2126, 0.7152, 0.0722));\n"
                + "        return clamp(mix(vec3(y), e, 1.12), 0.0, 1.0);\n"
                + "    } else if (uDadaFilterFallback == 5) {\n"
                + "        vec3 sc = c * c * (3.0 - 2.0 * c);\n"
                + "        c = mix(c, sc, 0.28);\n"
                + "        float y = dot(c, vec3(0.2126, 0.7152, 0.0722));\n"
                + "        return clamp(mix(vec3(y), c, 1.38), 0.0, 1.0);\n"
                + "    } else if (uDadaFilterFallback == 6) {\n"
                + "        vec3 sf = mix(c, vec3(0.5), -0.04) * 0.90 + vec3(0.07, 0.055, 0.06);\n"
                + "        return clamp(sf, 0.0, 1.0);\n"
                + "    } else if (uDadaFilterFallback == 7) {\n"
                + "        float y = dot(c, vec3(0.2126, 0.7152, 0.0722));\n"
                + "        vec3 sh = vec3(0.04, 0.09, 0.12) * (1.0 - y);\n"
                + "        vec3 hi = vec3(1.16, 1.01, 0.74);\n"
                + "        return clamp(mix(vec3(y), c, 0.72) * hi + sh, 0.0, 1.0);\n"
                + "    }\n"
                + "    return c;\n"
                + "}\n"
                + "vec3 dadaGradePreview(vec3 c, vec2 uv) {\n"
                + "    vec3 lt = (uDadaLensTone.g > 0.1) ? uDadaLensTone : vec3(1.0);\n"
                + "    vec3 rawC = clamp(c * lt, 0.0, 1.0);\n"
                + "    c = rawC;\n"
                + "    if (uDadaDualStyle == 1) {\n"
                + "        // Vibrant (Find X9/X10 Hasselblad Pop): crisp S-curve punch, rich jewel-like chroma volume, fresh cool-neutral clarity, zero exposure drop\n"
                + "        vec3 sc = c * c * (3.0 - 2.0 * c);\n"
                + "        c = mix(c, sc, 0.14);\n"
                + "        float luma = dot(c, vec3(0.2126, 0.7152, 0.0722));\n"
                + "        float mx = max(c.r, max(c.g, c.b));\n"
                + "        float mn = min(c.r, min(c.g, c.b));\n"
                + "        float sat = (mx > 0.001) ? ((mx - mn) / mx) : 0.0;\n"
                + "        float gain = mix(1.30, 1.16, smoothstep(0.35, 0.85, sat));\n"
                + "        vec3 s = mix(vec3(luma), c, gain);\n"
                + "        s *= vec3(0.996, 1.002, 1.022);\n"
                + "        c = clamp(s, 0.0, 1.0);\n"
                + "    } else if (uDadaDualStyle == 2) {\n"
                + "        // Natural (Hasselblad HNCS Medium-Format): restrained authentic chroma, organic silky highlight roll-off, refined warm ivory tone & subtle optical vignette\n"
                + "        vec3 sc = c * c * (3.0 - 2.0 * c);\n"
                + "        c = mix(c, sc, -0.06);\n"
                + "        float luma = dot(c, vec3(0.2126, 0.7152, 0.0722));\n"
                + "        float mx = max(c.r, max(c.g, c.b));\n"
                + "        float mn = min(c.r, min(c.g, c.b));\n"
                + "        float sat = (mx > 0.001) ? ((mx - mn) / mx) : 0.0;\n"
                + "        float gain = mix(0.90, 0.82, smoothstep(0.35, 0.85, sat));\n"
                + "        vec3 s = mix(vec3(luma), c, gain);\n"
                + "        s *= vec3(1.024, 1.002, 0.960);\n"
                + "        float d = length(uv - vec2(0.5));\n"
                + "        float vig = 1.0 - smoothstep(0.48, 0.95, d) * 0.11;\n"
                + "        c = clamp(s * vig, 0.0, 1.0);\n"
                + "    }\n"
                + "    // 1. Style Intensity (uDadaMasterA.x): blends 3D LUT/filter or Dual Style smoothly 0..100%\n"
                + "    if (uDadaLutDim > 1 || uDadaFilterFallback > 0) {\n"
                + "        vec3 fltC = dadaApplyFilter(c);\n"
                + "        c = mix(c, fltC, uDadaMasterA.x);\n"
                + "    } else if (uDadaMasterA.x < 0.999) {\n"
                + "        c = mix(rawC, c, uDadaMasterA.x);\n"
                + "    }\n"
                + "    // 2. Master Tonality / Contrast (uDadaMasterA.y, -1..+1)\n"
                + "    if (abs(uDadaMasterA.y) > 0.005) {\n"
                + "        float ct = uDadaMasterA.y;\n"
                + "        if (ct > 0.0) {\n"
                + "            vec3 sc = c * c * (3.0 - 2.0 * c);\n"
                + "            c = mix(c, sc, ct * 0.65);\n"
                + "            c = clamp((c - 0.5) * (1.0 + ct * 0.30) + 0.5, 0.0, 1.0);\n"
                + "        } else {\n"
                + "            c = clamp((c - 0.5) * (1.0 + ct * 0.45) + 0.5 - ct * 0.06 * (1.0 - c), 0.0, 1.0);\n"
                + "        }\n"
                + "    }\n"
                + "    // 3. Master Saturation (uDadaMasterA.z, -1..+1)\n"
                + "    if (abs(uDadaMasterA.z) > 0.005) {\n"
                + "        float st = uDadaMasterA.z;\n"
                + "        float y = dot(c, vec3(0.2126, 0.7152, 0.0722));\n"
                + "        float sg = (st >= 0.0) ? (1.0 + st * 0.85) : (1.0 + st * 0.96);\n"
                + "        c = clamp(mix(vec3(y), c, sg), 0.0, 1.0);\n"
                + "    }\n"
                + "    // 4. Master Cold / Warm (uDadaMasterA.w, -1..+1)\n"
                + "    if (abs(uDadaMasterA.w) > 0.005) {\n"
                + "        float cw = uDadaMasterA.w;\n"
                + "        c = clamp(c * vec3(1.0 + cw * 0.24, 1.0 + cw * 0.02, 1.0 - cw * 0.24), 0.0, 1.0);\n"
                + "    }\n"
                + "    // 5. Master Cyan / Magenta (uDadaMasterB.x, -1..+1)\n"
                + "    if (abs(uDadaMasterB.x) > 0.005) {\n"
                + "        float cm = uDadaMasterB.x;\n"
                + "        vec3 tint = (cm >= 0.0) ? vec3(1.0 + cm * 0.16, 1.0 - cm * 0.18, 1.0 + cm * 0.12)\n"
                + "                                : vec3(1.0 + cm * 0.20, 1.0 - cm * 0.14, 1.0 - cm * 0.08);\n"
                + "        c = clamp(c * tint, 0.0, 1.0);\n"
                + "    }\n"
                + "    // 6. Master Sharpness (uDadaMasterB.y, -1..+1)\n"
                + sharpBody
                + "    // 7. Soft Light (uDadaMasterB.w, 0..1)\n"
                + softLightBody
                + "    // 8. Master Vignette (uDadaMasterB.z, 0..1)\n"
                + "    if (uDadaMasterB.z > 0.01) {\n"
                + "        float dv = length(uv - vec2(0.5));\n"
                + "        float mvig = 1.0 - smoothstep(0.30, 0.88, dv) * 0.38 * uDadaMasterB.z;\n"
                + "        c = clamp(c * mvig, 0.0, 1.0);\n"
                + "    }\n"
                + "    return c;\n"
                + "}\n";

        String gradeStmt = "\n    " + outVar + ".rgb = dadaGradePreview(" + outVar + ".rgb, " + uvVar + ");\n";

        String beforeMain = src.substring(0, mainIdx);
        String mainBody = src.substring(mainIdx, lastBrace);
        String afterMain = src.substring(lastBrace);

        // Also apply before any early return; statements inside main()
        mainBody = mainBody.replace("return;", gradeStmt + "    return;");

        String patched = beforeMain + helper + mainBody + gradeStmt + afterMain;
        Log.i(TAG, "patchShader: injected uDadaDualStyle + uDadaFilterLut into OES shader (out=" + outVar + ", uv=" + uvVar + ", es3=" + isEs3 + ")");
        return patched;
    }

    public static void applyUniform(int programId) {
        if (programId <= 0) return;
        int[] locs;
        synchronized (sUniformLocCache) {
            locs = sUniformLocCache.get(programId);
            if (locs == null) {
                locs = new int[] {
                        GLES20.glGetUniformLocation(programId, "uDadaDualStyle"),
                        GLES20.glGetUniformLocation(programId, "uDadaLutDim"),
                        GLES20.glGetUniformLocation(programId, "uDadaFilterFallback"),
                        GLES20.glGetUniformLocation(programId, "uDadaFilterLut"),
                        GLES20.glGetUniformLocation(programId, "uDadaSoftLight"),
                        GLES20.glGetUniformLocation(programId, "uDadaMasterA"),
                        GLES20.glGetUniformLocation(programId, "uDadaMasterB"),
                        GLES20.glGetUniformLocation(programId, "uDadaLensTone")
                };
                sUniformLocCache.put(programId, locs);
            }
        }
        if (locs[0] >= 0) {
            GLES20.glUniform1i(locs[0], getActiveStyleMode());
        }
        float slLvl = getEffectiveSoftLightLevel();
        if (locs.length > 4 && locs[4] >= 0) {
            GLES20.glUniform1i(locs[4], slLvl > 0.01f ? 1 : 0);
        }
        if (locs.length > 6) {
            boolean masterOn = isMasterModeActive();
            boolean photoEffectOn = !masterOn && !isVideoModeActive();
            if (locs[5] >= 0) {
                if (masterOn) {
                    GLES20.glUniform4f(locs[5],
                            sMasterIntensity / 100.0f,
                            sMasterContrast / 100.0f,
                            sMasterSaturation / 100.0f,
                            sMasterColdWarm / 100.0f);
                } else if (photoEffectOn) {
                    GLES20.glUniform4f(locs[5],
                            sPhotoStyleIntensity / 100.0f,
                            sPhotoTonality / 100.0f,
                            sPhotoSaturation / 100.0f,
                            0.0f);
                } else {
                    GLES20.glUniform4f(locs[5], 1.0f, 0.0f, 0.0f, 0.0f);
                }
            }
            if (locs[6] >= 0) {
                if (masterOn) {
                    GLES20.glUniform4f(locs[6],
                            sMasterCyanMagenta / 100.0f,
                            sMasterSharpness / 100.0f,
                            sMasterVignette > 0 ? 1.0f : 0.0f,
                            slLvl);
                } else {
                    GLES20.glUniform4f(locs[6], 0.0f, 0.0f, 0.0f, slLvl);
                }
            }
        }
        if (locs.length > 7 && locs[7] >= 0) {
            updateAndUploadLensTone(locs[7]);
        }
        if (locs[1] < 0 && locs[2] < 0) return;

        int dim = sActiveLutDim;
        ByteBuffer strip = sActiveLutStrip;
        int gen = sFilterGen;
        if (dim > 1 && strip != null && locs[3] >= 0) {
            try {
                EGLContext curCtx = EGL14.eglGetCurrentContext();
                GLES20.glGetIntegerv(GLES20.GL_ACTIVE_TEXTURE, sPrevActiveTex, 0);
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + LUT_TEX_UNIT);
                if (sLutTexId <= 0 || curCtx == null || !curCtx.equals(sUploadedCtx)) {
                    int[] ids = new int[1];
                    GLES20.glGenTextures(1, ids, 0);
                    sLutTexId = ids[0];
                    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, sLutTexId);
                    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
                    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
                    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
                    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
                    sUploadedCtx = curCtx;
                    sUploadedGen = -1;
                } else {
                    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, sLutTexId);
                }
                if (sUploadedGen != gen) {
                    GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1);
                    ByteBuffer dup = strip.duplicate();
                    dup.position(0);
                    GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA,
                            dim * dim, dim, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, dup);
                    sUploadedGen = gen;
                }
                GLES20.glUniform1i(locs[3], LUT_TEX_UNIT);
                if (locs[1] >= 0) GLES20.glUniform1i(locs[1], dim);
                if (locs[2] >= 0) GLES20.glUniform1i(locs[2], 0);
                GLES20.glActiveTexture(sPrevActiveTex[0] != 0 ? sPrevActiveTex[0] : GLES20.GL_TEXTURE0);
                return;
            } catch (Throwable t) {
                Log.w(TAG, "applyUniform LUT upload err: " + t);
            }
        }
        if (locs[3] >= 0) {
            // Always assign sampler2D to dedicated unit 7 so it never shares default unit 0 with samplerExternalOES (GLES3 GL_INVALID_OPERATION 1282).
            GLES20.glUniform1i(locs[3], LUT_TEX_UNIT);
        }
        if (locs[1] >= 0) GLES20.glUniform1i(locs[1], 0);
        if (locs[2] >= 0) GLES20.glUniform1i(locs[2], sFallbackFilterId);
    }

    // ---- Optical Parallax-Aligned & 120Hz GPU-Bridged Zero-Delay Smooth Zoom (Sprint 24 Addendum) ----
    // Calibrated empirically on Xiaomi 15 (dada) logical Camera 0 via NCC frame tracking:
    //   - UW ("3", 2.16mm) -> Wide ("2", 6.55mm): UW_NATIVE_OPTICAL = 0.535f, UW_OFF_U = -0.028f, UW_OFF_V = -0.042f
    //   - Wide ("2", 6.55mm) -> Tele ("4", 9.00mm): ZERO permanent Tele crop (1.0f!); true uncropped Tele FOV
    //     is ~2.84x in Photo/Master and ~2.60x in Video (EIS crop). Wide pre-aligns smoothly in 1x-invariant
    //     angular UV coordinates (TELE_ANG_U, TELE_ANG_V) scaled by actualOpt, snapping to (0, 0) on Tele arrival.
    //   - Front ("1", 0.8x <-> 1.0x): single-sensor linear optical mapping (hwZoom = uiZoom / 0.8f -> 1.00x..1.25x).
    private static final float UW_NATIVE_OPTICAL = 0.535f;
    private static final float UW_OFF_U = -0.028f;
    private static final float UW_OFF_V = -0.042f;
    private static final float TELE_NATIVE_OPTICAL_PHOTO = 2.86f;
    private static final float TELE_NATIVE_OPTICAL_VIDEO = 3.18f;
    private static final float TELE_ANG_U = +0.028f;
    private static final float TELE_ANG_V_PHOTO = +0.008f;
    private static final float TELE_ANG_V_VIDEO = -0.012f;
    private static final int ID_GL_ROOT_VIEW = 0x7f0902e2;
    private static volatile String sLastZoomDiag = "";

    private static volatile boolean sReflectInit = false;
    private static Field sTeleField = null;
    private static Field sUwField = null;
    private static Field sFrontField = null;
    private static Field sResZoomField = null;
    private static Field sLastSensorTsField = null;
    private static Field sReqZoomField = null;
    private static Field sIsVideoModeField = null;
    private static Method sLookupTsMethod = null;
    private static Method sGpuZoomActiveMethod = null;
    private static Method sDisplayZoomMethod = null;
    private static volatile long sBoundGlFrameTs = 0L;
    private static volatile boolean sLoggedMatrix = false;
    private static volatile boolean sLoggedTsSync = false;
    private static volatile boolean sLoggedTsMiss = false;
    private static volatile boolean sLastTeleState = false;
    private static volatile boolean sLastUwState = false;
    private static volatile long sLastTeleFlipMs = 0L;
    private static volatile long sLastUwFlipMs = 0L;
    private static volatile long sLastSmoothMs = 0L;
    private static volatile float sSmoothedOffU = 0.0f;
    private static volatile float sSmoothedOffV = 0.0f;
    private static volatile float sSmoothedTeleScale = 1.0f;
    private static volatile float sToneCurR = 1.0f;
    private static volatile float sToneCurG = 1.0f;
    private static volatile float sToneCurB = 1.0f;
    private static volatile long sToneLastNs = 0L;

    private static void updateAndUploadLensTone(int loc) {
        ensureParallaxReflect();
        boolean front = false;
        boolean uw = false;
        boolean tele = false;
        try {
            if (sFrontField != null) front = sFrontField.getBoolean(null);
            if (!front) {
                if (sTeleField != null) tele = sTeleField.getBoolean(null);
                if (sUwField != null) uw = sUwField.getBoolean(null);
            }
        } catch (Throwable ignored) {}
        float tgtR = 1.0f, tgtG = 1.0f, tgtB = 1.0f;
        if (!front) {
            if (tele) {
                if (isSdkVideoMode()) {
                    // Paired with getTeleVideoCurve(0.978 / 1.030): exact 1:1 tone parity with Wide 1x/2x
                    tgtR = 1.022f;
                    tgtB = 0.972f;
                } else {
                    // Photo/Master Tele (S5KJN5): neutralizes measured -8.5% R / +14.8% B cool shift vs Wide 1x
                    tgtR = 1.052f;
                    tgtB = 0.935f;
                }
            } else if (uw) {
                // UW (S5KJN1): neutralizes +3.5% blue cast vs Wide 1x (zero 1x <-> 0.6x / 2.6x <-> 0.6x tone jump)
                tgtR = 1.018f;
                tgtB = 0.962f;
            }
        }
        long nowNs = SystemClock.elapsedRealtimeNanos();
        long prevNs = sToneLastNs;
        sToneLastNs = nowNs;
        if (prevNs <= 0L || (nowNs - prevNs) > 400_000_000L) {
            sToneCurR = tgtR;
            sToneCurG = tgtG;
            sToneCurB = tgtB;
        } else {
            double dtMs = (nowNs - prevNs) / 1_000_000.0d;
            float alpha = (float) (1.0d - Math.exp(-dtMs / 110.0d));
            sToneCurR += (tgtR - sToneCurR) * alpha;
            sToneCurG += (tgtG - sToneCurG) * alpha;
            sToneCurB += (tgtB - sToneCurB) * alpha;
            if (Math.abs(tgtR - sToneCurR) < 0.0015f) sToneCurR = tgtR;
            if (Math.abs(tgtB - sToneCurB) < 0.0015f) sToneCurB = tgtB;
        }
        GLES20.glUniform3f(loc, sToneCurR, sToneCurG, sToneCurB);
    }
    private static final float[] sTsLookupOut = new float[5];
    private static final float[] sParallaxMat = new float[16];
    private static final float[] sOutMat = new float[16];

    // Sprint 24 Iter 3: True 120Hz PreviewGLThread unlock (clears mn.f1.v1 33ms Thread.sleep + enables Q0 reuse
    // strictly during active zoom; restores 100% stock 30fps idle immediately on settle -> 0% idle cost!)
    private static volatile WeakReference<Activity> sActivityRef = null;
    private static volatile WeakReference<Object> sGlHandlerRef = null;
    private static volatile WeakReference<android.view.SurfaceView> sGlRootViewRef = null;
    private static volatile Method sGlRequestRenderMethod = null;
    private static Field sGlScreenNailField = null;
    private static Field sGlSkipSwapHField = null;
    private static Field sGlThreadField = null;
    private static Field sScreenNailDrawDoneAField = null;
    private static Field sF1MinFrameMsV1Field = null;
    private static Field sF1ReuseQ0Field = null;
    private static Field sF1SleepingDField = null;
    private static volatile boolean sF1FieldsBound = false;
    private static volatile long sSavedF1V1 = -1L;
    private static volatile boolean sSavedF1Q0 = true;
    private static volatile boolean sGlUnlocked120 = false;
    private static volatile boolean sGlBindLogged = false;
    private static final int[] sCurProgBuf = new int[1];
    private static volatile int sGpuOesDraws = 0;
    private static volatile int sGpuSkip2d = 0;
    private static final SparseArray<Boolean> sOesProgCache = new SparseArray<Boolean>(16);
    private static EGLContext sOesProgCacheCtx = null;

    private static volatile boolean sGpuZoomActive = false;
    private static volatile boolean sGpuZoomOut = false;
    private static volatile boolean sGpuOutMoving = false;
    private static volatile boolean sGpuFrontMode = false;
    private static volatile float sGpuStartZ = 1.0f;
    private static volatile float sGpuTargetZ = 1.0f;
    private static volatile float sGpuStartOpt = 1.0f;
    private static volatile float sGpuTargetOpt = 1.0f;
    private static volatile float sLastDispZoom = 1.0f;
    private static volatile float sLastDispOpt = 1.0f;
    private static volatile long sGpuStartNs = 0L;
    private static volatile long sGpuOutStartNs = 0L;
    private static volatile long sGpuDurNs = 210_000_000L;
    private static volatile long sGpuMaxEndNs = 0L;
    private static volatile int sGpuZoomGen = 0;

    private static Field findDeclaredFieldUp(Class<?> cls, String name, Class<?> expectedType) {
        for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                if (expectedType == null || f.getType() == expectedType) {
                    f.setAccessible(true);
                    return f;
                }
            } catch (NoSuchFieldException ignored) {}
        }
        return null;
    }

    private static void bindGlHandler(Activity act) {
        if (act == null || act.isFinishing()) return;
        sActivityRef = new WeakReference<Activity>(act);
        try {
            View glRoot = act.findViewById(ID_GL_ROOT_VIEW);
            if (glRoot == null) return;
            if (glRoot instanceof android.view.SurfaceView) {
                sGlRootViewRef = new WeakReference<android.view.SurfaceView>((android.view.SurfaceView) glRoot);
            }
            Object handler = null;
            try {
                Field fD = findDeclaredFieldUp(glRoot.getClass(), "d", null);
                if (fD != null) handler = fD.get(glRoot);
            } catch (Throwable ignored) {}
            if (handler == null) {
                try {
                    Field fC = findDeclaredFieldUp(glRoot.getClass(), "c", null);
                    Object renderer = (fC != null) ? fC.get(glRoot) : null;
                    if (renderer != null) {
                        Field rC = findDeclaredFieldUp(renderer.getClass(), "c", null);
                        if (rC != null) handler = rC.get(renderer);
                    }
                } catch (Throwable ignored) {}
            }
            if (handler != null) {
                Method w0 = handler.getClass().getMethod("W0");
                w0.setAccessible(true);
                sGlScreenNailField = findDeclaredFieldUp(handler.getClass(), "t", null);
                sGlSkipSwapHField = findDeclaredFieldUp(handler.getClass(), "h", boolean.class);
                sGlThreadField = findDeclaredFieldUp(handler.getClass(), "f", null);
                sGlHandlerRef = new WeakReference<Object>(handler);
                sGlRequestRenderMethod = w0;
                bindF1FieldsIfNeeded(handler);
                if (!sGlBindLogged) {
                    sGlBindLogged = true;
                    long curV1 = -1L;
                    boolean curQ0 = false;
                    try {
                        Object nail = (sGlScreenNailField != null) ? sGlScreenNailField.get(handler) : null;
                        if (nail != null) {
                            if (sF1MinFrameMsV1Field != null) curV1 = sF1MinFrameMsV1Field.getLong(nail);
                            if (sF1ReuseQ0Field != null) curQ0 = sF1ReuseQ0Field.getBoolean(nail);
                        }
                    } catch (Throwable ignored) {}
                    Log.i(TAG, "bindGlHandler: bound " + handler.getClass().getName()
                            + ".W0() f1.v1=" + curV1 + "ms f1.Q0=" + curQ0
                            + " hasThread=" + (sGlThreadField != null));
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "bindGlHandler err: " + t);
        }
    }

    private static Object bindF1FieldsIfNeeded(Object handler) {
        if (handler == null || sGlScreenNailField == null) return null;
        try {
            Object nail = sGlScreenNailField.get(handler);
            if (nail != null && !sF1FieldsBound) {
                Class<?> nc = nail.getClass();
                sScreenNailDrawDoneAField = findDeclaredFieldUp(nc, "A", boolean.class);
                sF1MinFrameMsV1Field = findDeclaredFieldUp(nc, "v1", long.class);
                sF1ReuseQ0Field = findDeclaredFieldUp(nc, "Q0", boolean.class);
                sF1SleepingDField = findDeclaredFieldUp(nc, "d", boolean.class);
                sF1FieldsBound = true;
            }
            return nail;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void setGl120HzZoomMode(boolean enable, boolean wakeSleepingThread) {
        Object h = (sGlHandlerRef != null) ? sGlHandlerRef.get() : null;
        if (h == null) {
            Activity act = resolveCurrentActivity();
            if (act != null) {
                bindGlHandler(act);
                h = (sGlHandlerRef != null) ? sGlHandlerRef.get() : null;
            }
        }
        try {
            android.view.SurfaceView sv = (sGlRootViewRef != null) ? sGlRootViewRef.get() : null;
            if (sv != null && sv.getHolder() != null) {
                android.view.Surface surf = sv.getHolder().getSurface();
                if (surf != null && surf.isValid()) {
                    surf.setFrameRate(enable ? 120.0f : 0.0f, 0);
                }
            }
        } catch (Throwable ignored) {}

        if (h == null) return;
        try {
            Object nail = bindF1FieldsIfNeeded(h);
            if (enable) {
                if (sGlSkipSwapHField != null) sGlSkipSwapHField.setBoolean(h, false);
                if (nail != null) {
                    if (sScreenNailDrawDoneAField != null) sScreenNailDrawDoneAField.setBoolean(nail, false);
                    if (sF1MinFrameMsV1Field != null) {
                        long curV1 = sF1MinFrameMsV1Field.getLong(nail);
                        if (!sGlUnlocked120 && curV1 > 0L) {
                            sSavedF1V1 = curV1;
                        }
                        if (curV1 != 0L) {
                            sF1MinFrameMsV1Field.setLong(nail, 0L);
                        }
                    }
                    if (sF1ReuseQ0Field != null) {
                        if (!sGlUnlocked120) {
                            sSavedF1Q0 = sF1ReuseQ0Field.getBoolean(nail);
                        }
                        sF1ReuseQ0Field.setBoolean(nail, true);
                    }
                    if (wakeSleepingThread && sF1SleepingDField != null && sGlThreadField != null) {
                        if (sF1SleepingDField.getBoolean(nail)) {
                            Object thr = sGlThreadField.get(h);
                            if (thr instanceof Thread) {
                                ((Thread) thr).interrupt();
                            }
                        }
                    }
                }
                sGlUnlocked120 = true;
            } else if (sGlUnlocked120) {
                sGlUnlocked120 = false;
                if (nail != null) {
                    if (sF1MinFrameMsV1Field != null && sSavedF1V1 > 0L) {
                        sF1MinFrameMsV1Field.setLong(nail, sSavedF1V1);
                    }
                    if (sF1ReuseQ0Field != null) {
                        sF1ReuseQ0Field.setBoolean(nail, sSavedF1Q0);
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    private static Activity resolveCurrentActivity() {
        Activity cached = (sActivityRef != null) ? sActivityRef.get() : null;
        if (cached != null && !cached.isFinishing()) return cached;
        try {
            Class<?> atCls = Class.forName("android.app.ActivityThread");
            Object at = atCls.getMethod("currentActivityThread").invoke(null);
            if (at != null) {
                Field f = atCls.getDeclaredField("mActivities");
                f.setAccessible(true);
                Object m = f.get(at);
                if (m instanceof Map) {
                    for (Object rec : ((Map<?, ?>) m).values()) {
                        if (rec == null) continue;
                        Field pf = rec.getClass().getDeclaredField("paused");
                        pf.setAccessible(true);
                        if (!pf.getBoolean(rec)) {
                            Field af = rec.getClass().getDeclaredField("activity");
                            af.setAccessible(true);
                            Object a = af.get(rec);
                            if (a instanceof Activity && !((Activity) a).isFinishing()) {
                                return (Activity) a;
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    public static void requestPreviewRender() {
        Object h = (sGlHandlerRef != null) ? sGlHandlerRef.get() : null;
        Method m = sGlRequestRenderMethod;
        if (h == null || m == null) {
            Activity act = resolveCurrentActivity();
            if (act != null) {
                bindGlHandler(act);
                h = (sGlHandlerRef != null) ? sGlHandlerRef.get() : null;
                m = sGlRequestRenderMethod;
            }
        }
        if (h != null && m != null) {
            try {
                if (sGpuZoomActive) {
                    setGl120HzZoomMode(true, false);
                }
                m.invoke(h);
            } catch (Throwable ignored) {}
        }
    }

    private static boolean isSdkVideoMode() {
        ensureParallaxReflect();
        if (sIsVideoModeField != null) {
            try {
                return sIsVideoModeField.getBoolean(null);
            } catch (Throwable ignored) {}
        }
        return false;
    }

    private static float getTeleNativeOptical() {
        return isSdkVideoMode() ? TELE_NATIVE_OPTICAL_VIDEO : TELE_NATIVE_OPTICAL_PHOTO;
    }

    private static float toOpticalZoom(float nominalZ, boolean front) {
        if (front) {
            // Front camera maps UI 0.80x -> hwZoom 1.00f, UI 1.00x -> hwZoom 1.17f (exact 1:1 with CamX resZoom!)
            return Math.max(1.0f, 1.0f + (nominalZ - 0.80f) * 0.85f);
        }
        if (nominalZ <= 0.60f) return UW_NATIVE_OPTICAL;
        if (nominalZ < 1.0f) {
            float t = (nominalZ - 0.60f) / 0.40f;
            return (float) (UW_NATIVE_OPTICAL * Math.pow(1.0d / UW_NATIVE_OPTICAL, t));
        }
        if (nominalZ <= 2.0f) {
            return nominalZ;
        }
        float teleNative = getTeleNativeOptical();
        if (nominalZ < 2.60f) {
            float t = (nominalZ - 2.0f) / 0.60f;
            return (float) (2.0d * Math.pow((double) teleNative / 2.0d, t));
        }
        return nominalZ * (teleNative / 2.60f);
    }

    private static float fromOpticalZoom(float optZ, boolean front) {
        if (front) {
            return Math.max(0.80f, 0.80f + (optZ - 1.0f) / 0.85f);
        }
        if (optZ <= UW_NATIVE_OPTICAL) return 0.60f;
        if (optZ < 1.0f) {
            double frac = Math.log(optZ / UW_NATIVE_OPTICAL) / Math.log(1.0d / UW_NATIVE_OPTICAL);
            return (float) (0.60d + 0.40d * Math.max(0.0d, Math.min(1.0d, frac)));
        }
        if (optZ <= 2.0f) {
            return optZ;
        }
        float teleNative = getTeleNativeOptical();
        if (optZ < teleNative) {
            double frac = Math.log(optZ / 2.0d) / Math.log((double) teleNative / 2.0d);
            return (float) (2.0d + 0.60d * Math.max(0.0d, Math.min(1.0d, frac)));
        }
        return optZ * (2.60f / teleNative);
    }

    private static float computeActualOpticalZoom(float resZoom, boolean uwActive, boolean teleActive, boolean front) {
        if (front) {
            return Math.max(1.00f, resZoom);
        }
        float teleNative = getTeleNativeOptical();
        if (teleActive) {
            // Physical Tele ("4") native FOV matches teleNative at resZoom=2.60f (zero landing scale snap!)
            float scaled = resZoom * (teleNative / 2.60f);
            return Math.max(teleNative, scaled);
        }
        if (resZoom >= 2.50f) {
            // CamX SAT delivers 2-3 transition frames at resZoom=2.60 before ACTIVE_PHYSICAL_ID flips "4":
            // those frames are ALREADY SAT-aligned/zoomed to teleNative, so treat actualOpt=teleNative (sc=1.00, zero spike!)
            return teleNative * (resZoom / 2.60f);
        }
        if (uwActive) {
            // UW ("3"): native 0.60x = 0.535x Wide (div=1.121); at resZoom=1.00 CamX crops 1.727x -> div=1.092
            float r = Math.max(0.60f, resZoom);
            float t = Math.max(0.0f, Math.min(1.0f, (r - 0.60f) / 0.40f));
            float uwDiv = 1.121f - 0.029f * t;
            return r / uwDiv;
        }
        // Physical Wide ("2") CANNOT render wider than 1.00x even if CaptureResult echoes 0.60 during SAT handoff!
        return Math.max(1.00f, resZoom);
    }

    public static float getCurrentVisualZoom() {
        if (sGpuZoomActive && sLastDispZoom >= 0.55f) {
            return sLastDispZoom;
        }
        return -1.0f;
    }

    public static void cancelGpuZoom() {
        sGpuZoomGen++;
        sGpuZoomActive = false;
        sGpuFrontMode = false;
        setGl120HzZoomMode(false, false);
    }

    private static void finishGpuZoom(String dir, long nowNs) {
        sGpuZoomActive = false;
        setGl120HzZoomMode(false, false);
        long totalMs = Math.max(1L, (nowNs - sGpuStartNs) / 1_000_000L);
        Log.i(TAG, "gpuZoomDone[" + dir + (sGpuFrontMode ? ",front" : "") + "]: "
                + String.format(Locale.US, "%.2f->%.2f", sGpuStartZ, sGpuTargetZ)
                + " oesDraws=" + sGpuOesDraws + " skip2d=" + sGpuSkip2d
                + " durMs=" + totalMs + " fps=" + String.format(Locale.US, "%.1f", sGpuOesDraws * 1000.0 / totalMs)
                + " savedV1=" + sSavedF1V1 + "ms");
    }

    /**
     * Sprint 24 Addendum: Instant t=0ms true-120Hz Choreographer-driven GPU smooth zoom controller
     * across Rear (Photo/Video/Master) AND Front (Selfie Photo/Video) cameras.
     */
    public static void startGpuZoom(float startZ, float targetZ, long durMs) {
        startGpuZoom(startZ, targetZ, durMs, false);
    }

    public static void startGpuZoom(float startZ, float targetZ, long durMs, boolean isFront) {
        if (startZ < 0.55f || targetZ < 0.55f || Math.abs(targetZ - startZ) < 0.005f) {
            return;
        }
        final int gen = ++sGpuZoomGen;
        long nowNs = SystemClock.elapsedRealtimeNanos();
        long durNanos = Math.max(130L, durMs) * 1_000_000L;
        sGpuFrontMode = isFront;
        sGpuStartZ = startZ;
        sGpuTargetZ = targetZ;
        sGpuStartOpt = toOpticalZoom(startZ, isFront);
        sGpuTargetOpt = toOpticalZoom(targetZ, isFront);
        sGpuZoomOut = (sGpuTargetOpt < sGpuStartOpt);
        sGpuOutMoving = false;
        sGpuStartNs = nowNs;
        sGpuOutStartNs = 0L;
        sGpuDurNs = durNanos;
        sGpuMaxEndNs = nowNs + durNanos + 680_000_000L;
        sLastDispZoom = startZ;
        sLastDispOpt = sGpuStartOpt;
        sGpuOesDraws = 0;
        sGpuSkip2d = 0;
        sGpuZoomActive = true;

        // Immediately unlock 120Hz GLThread + interrupt any in-flight 33ms sleep for 0ms frame-0 draw!
        setGl120HzZoomMode(true, true);
        requestPreviewRender();

        Runnable armChoreo = new Runnable() {
            @Override
            public void run() {
                if (!sGpuZoomActive || sGpuZoomGen != gen) {
                    return;
                }
                try {
                    final Choreographer choreo = Choreographer.getInstance();
                    choreo.postFrameCallback(new Choreographer.FrameCallback() {
                        @Override
                        public void doFrame(long frameTimeNanos) {
                            if (!sGpuZoomActive || sGpuZoomGen != gen) {
                                return;
                            }
                            long curNs = SystemClock.elapsedRealtimeNanos();
                            if (curNs >= sGpuMaxEndNs) {
                                finishGpuZoom("cap", curNs);
                                requestPreviewRender();
                                return;
                            }
                            requestPreviewRender();
                            choreo.postFrameCallback(this);
                        }
                    });
                } catch (Throwable t) {
                    Log.w(TAG, "startGpuZoom Choreographer err: " + t);
                }
            }
        };
        if (android.os.Looper.myLooper() != null) {
            armChoreo.run();
        } else {
            new android.os.Handler(android.os.Looper.getMainLooper()).post(armChoreo);
        }
    }

    private static float evalGpuDisplayOpticalZoom(float actualOpt, boolean uwActive, boolean teleActive, boolean front) {
        if (!sGpuZoomActive) {
            return -1.0f;
        }
        if (front != sGpuFrontMode) {
            // Camera flipped mid-animation -> abort stale GPU zoom cleanly
            cancelGpuZoom();
            return -1.0f;
        }
        long nowNs = SystemClock.elapsedRealtimeNanos();
        if (nowNs >= sGpuMaxEndNs) {
            finishGpuZoom("cap", nowNs);
            return -1.0f;
        }

        final float startOpt = sGpuStartOpt;
        final float targetOpt = sGpuTargetOpt;
        final long durNs = sGpuDurNs;

        if (!sGpuZoomOut) {
            // ZOOM-IN: Instant t=0ms launch with smooth power-2.25 easeOut in unified optical space
            double elapsedNs = (double) Math.max(0L, nowNs - sGpuStartNs);
            double t = elapsedNs / (double) durNs;
            float dispOpt;
            if (t >= 1.0d) {
                dispOpt = targetOpt;
                boolean optReady = (actualOpt >= targetOpt * 0.96f);
                boolean lensReady = true;
                if (!front) {
                    if (sGpuTargetZ >= 0.98f && sGpuStartZ < 0.70f && uwActive) lensReady = false;
                    if (sGpuTargetZ >= 2.55f && !teleActive) lensReady = false;
                }
                if ((optReady && lensReady) || elapsedNs >= (double) durNs + 340_000_000.0d) {
                    finishGpuZoom("in", nowNs);
                }
            } else {
                double inv = 1.0d - t;
                double ease = 1.0d - Math.pow(inv, 2.25d);
                dispOpt = (float) ((double) startOpt * Math.pow((double) targetOpt / (double) startOpt, ease));
            }
            if (actualOpt > 0.45f && dispOpt < actualOpt) {
                dispOpt = actualOpt;
            }
            sLastDispOpt = dispOpt;
            sLastDispZoom = fromOpticalZoom(dispOpt, front);
            return dispOpt;
        } else {
            // ZOOM-OUT: Hold exact startOpt while waiting on narrower physical lens (ZERO bogus zoom-in!),
            // then the exact ms wider physical lens arrives (actualOpt < startOpt), glide smoothly at 120Hz
            // from startOpt -> targetOpt in durNs with power-2.25 easeOut!
            if (!sGpuOutMoving) {
                if (actualOpt < startOpt * 0.985f) {
                    sGpuOutMoving = true;
                    sGpuOutStartNs = nowNs;
                } else {
                    sLastDispOpt = startOpt;
                    sLastDispZoom = sGpuStartZ;
                    return startOpt;
                }
            }
            double elapsedNs = (double) Math.max(0L, nowNs - sGpuOutStartNs);
            double t = elapsedNs / (double) durNs;
            float dispOpt;
            if (t >= 1.0d) {
                dispOpt = targetOpt;
                boolean optReady = (actualOpt <= targetOpt * 1.05f);
                if (optReady || elapsedNs >= (double) durNs + 260_000_000.0d) {
                    finishGpuZoom("out", nowNs);
                }
            } else {
                double inv = 1.0d - t;
                double ease = 1.0d - Math.pow(inv, 2.25d);
                dispOpt = (float) ((double) startOpt * Math.pow((double) targetOpt / (double) startOpt, ease));
            }
            if (actualOpt > 0.45f && dispOpt < actualOpt) {
                dispOpt = actualOpt;
            }
            sLastDispOpt = dispOpt;
            sLastDispZoom = fromOpticalZoom(dispOpt, front);
            return dispOpt;
        }
    }

    /**
     * Hooked into mn/f1.smali (Lmn/f1;->R:J in drawNormalPreview, prepareNextTexture, getTransformMatrix):
     * Captures the exact nanosecond CLOCK_BOOTTIME SENSOR_TIMESTAMP of the rendered HardwareBuffer
     * or SurfaceTexture frame so adjustTextureMatrix() looks up THAT frame's exact resZoom & lens.
     */
    public static void onFrameTimestamp(long tsNs) {
        if (tsNs > 0L) {
            sBoundGlFrameTs = tsNs;
        }
    }

    public static void onSurfaceTextureBound(SurfaceTexture st) {
        if (st == null) return;
        try {
            long ts = st.getTimestamp();
            if (ts > 0L) {
                sBoundGlFrameTs = ts;
            }
        } catch (Throwable ignored) {}
    }

    /**
     * Hooked into ZoomStreetFocalLengthUnit (ll/h.b(F)F) so the zoom pill NEVER renders "0 mm"
     * or blank when focal-length display mode is toggled. Maps Xiaomi 15's exact Leica optics:
     * 0.6x = 14 mm (UW), 1.0x = 23 mm (Main), 1.2x = 28 mm, 1.5x = 35 mm, 2.0x = 46 mm, 2.6x = 60 mm (Tele).
     */
    public static float mapZoomToFocalMm(float zoom) {
        if (Float.isNaN(zoom) || Float.isInfinite(zoom) || zoom <= 0.605f) {
            return 14.0f;
        }
        float mm;
        if (zoom < 1.0f) {
            mm = 14.0f + (zoom - 0.6f) * ((23.0f - 14.0f) / 0.4f);
        } else if (zoom <= 2.6f) {
            mm = 23.0f + (zoom - 1.0f) * ((60.0f - 23.0f) / 1.6f);
        } else {
            mm = zoom * (60.0f / 2.6f);
        }
        float rounded = (float) Math.round(mm);
        return (rounded < 14.0f) ? 14.0f : rounded;
    }

    private static void ensureParallaxReflect() {
        if (sReflectInit) return;
        sReflectInit = true;
        try {
            Class<?> tel = Class.forName("com.oplus.ocs.camera.common.util.DadaTelemetry");
            sTeleField = tel.getField("sIsTeleActive");
            sUwField = tel.getField("sIsUwActive");
            sFrontField = tel.getField("sIsFrontActive");
            sResZoomField = tel.getField("sResultZoomRatio");
            sLastSensorTsField = tel.getField("sLastSensorTimestampNs");
            sLookupTsMethod = tel.getMethod("lookupForTimestamp", long.class, float[].class);
        } catch (Throwable ignored) {}
        try {
            Class<?> util = Class.forName("com.oplus.ocs.camera.common.util.Util");
            sReqZoomField = util.getField("sDadaLastZoomRatio");
        } catch (Throwable ignored) {}
        try {
            Class<?> enh = Class.forName("com.oplus.ocs.camera.common.util.DadaCameraEnhancer");
            sIsVideoModeField = enh.getField("sIsVideoMode");
        } catch (Throwable ignored) {}
        try {
            Class<?> za = Class.forName("com.oplus.ocs.camera.producer.device.DadaZoomAnimator");
            sGpuZoomActiveMethod = za.getMethod("isGpuZoomActive");
            sDisplayZoomMethod = za.getMethod("getDisplayZoomRatioForRes", float.class);
        } catch (Throwable ignored) {}
    }

    private static float smoothstep(float edge0, float edge1, float x) {
        float t = (x - edge0) / (edge1 - edge0);
        if (t <= 0.0f) return 0.0f;
        if (t >= 1.0f) return 1.0f;
        return t * t * (3.0f - 2.0f * t);
    }

    private static boolean isCurrentProgramOes() {
        sCurProgBuf[0] = 0;
        GLES20.glGetIntegerv(GLES20.GL_CURRENT_PROGRAM, sCurProgBuf, 0);
        int prog = sCurProgBuf[0];
        if (prog <= 0) return false;
        EGLContext curCtx = EGL14.eglGetCurrentContext();
        synchronized (sOesProgCache) {
            if (curCtx != null && !curCtx.equals(sOesProgCacheCtx)) {
                sOesProgCache.clear();
                sOesProgCacheCtx = curCtx;
            }
            Boolean cached = sOesProgCache.get(prog);
            if (cached != null) return cached.booleanValue();
        }
        boolean isOes = false;
        synchronized (sUniformLocCache) {
            int[] locs = sUniformLocCache.get(prog);
            if (locs != null && locs.length > 0) {
                isOes = (locs[0] >= 0);
            }
        }
        if (!isOes) {
            // Probe once before first applyUniform() if needed
            isOes = (GLES20.glGetUniformLocation(prog, "uDadaDualStyle") >= 0);
        }
        synchronized (sOesProgCache) {
            sOesProgCache.put(prog, Boolean.valueOf(isOes));
        }
        return isOes;
    }

    /**
     * Hooked into y0.n(String, float[]) right before GLES20.glUniformMatrix4fv().
     * Strictly gated to OES camera shader passes (prevents 2-pass FBO->screen scale^2 doubling!).
     * 1. Zero-lag 120Hz GPU zoom interpolation (displayZoom / resZoom >= 1.0) during lens/zoom transitions.
     * 2. Hardware-frame-synced optical parallax alignment (zero jump across UW 0.6x <-> Wide 1x <-> Tele 2.6x).
     * Strict zero-black-border UV clamping in all states.
     */
    public static float[] adjustTextureMatrix(String name, float[] mat) {
        if (mat == null || mat.length < 16 || !"uTextureMatrix".equals(name)) {
            return mat;
        }
        // CRITICAL: OplusCamera runs 2 GL passes (OES camera -> FBO, then 2D FBO -> screen), BOTH
        // using uniform "uTextureMatrix". Only transform the OES camera shader pass (1x, never scale^2)!
        if (!isCurrentProgramOes()) {
            if (sGpuZoomActive) sGpuSkip2d++;
            return mat;
        }
        if (sGpuZoomActive) sGpuOesDraws++;
        synchronized (sLastTexMat) {
            System.arraycopy(mat, 0, sLastTexMat, 0, 16);
            sHasTexMat = true;
        }
        ensureParallaxReflect();

        if (!sLoggedMatrix) {
            sLoggedMatrix = true;
            Log.i(TAG, "adjustTextureMatrix active: m=["
                    + mat[0] + "," + mat[1] + "," + mat[4] + "," + mat[5]
                    + " | t=" + mat[12] + "," + mat[13] + "]");
        }

        boolean front = false;
        boolean teleActive = false;
        boolean uwActive = false;
        float resZoom = 1.0f;
        float reqZoom = 1.0f;
        boolean gpuZoomActive = false;
        float dispZoom = 1.0f;
        int tsKind = 0;
        long dbgGlTs = sBoundGlFrameTs;
        long dbgCamTs = 0L;
        try {
            long glTs = dbgGlTs;
            boolean usedTs = false;
            if (sLookupTsMethod != null && glTs > 0L) {
                sTsLookupOut[4] = 0.0f;
                Object mk = sLookupTsMethod.invoke(null, Long.valueOf(glTs), sTsLookupOut);
                if (mk instanceof Integer) {
                    int kind = ((Integer) mk).intValue();
                    tsKind = kind;
                    resZoom = sTsLookupOut[0];
                    teleActive = sTsLookupOut[1] > 0.5f;
                    front = sTsLookupOut[2] > 0.5f;
                    uwActive = sTsLookupOut[4] > 0.5f;
                    usedTs = true;
                    if (sLastSensorTsField != null) dbgCamTs = sLastSensorTsField.getLong(null);
                    if (!sLoggedTsSync && kind > 0) {
                        sLoggedTsSync = true;
                        Log.i(TAG, "adjustTextureMatrix: SENSOR_TIMESTAMP sync active (kind=" + kind
                                + " glTs=" + glTs + " camTs=" + dbgCamTs
                                + " pipeLagMs=" + ((dbgCamTs - glTs) / 1000000L)
                                + " resZoom=" + resZoom + " uw=" + uwActive + ")");
                    } else if (!sLoggedTsMiss && kind == 0 && dbgCamTs > 0L) {
                        sLoggedTsMiss = true;
                        Log.w(TAG, "adjustTextureMatrix: SENSOR_TIMESTAMP miss (glTs=" + glTs
                                + " camTs=" + dbgCamTs + " deltaMs=" + ((dbgCamTs - glTs) / 1000000L) + ")");
                    }
                }
            }
            if (!usedTs) {
                if (sFrontField != null) front = sFrontField.getBoolean(null);
                if (sTeleField != null) teleActive = sTeleField.getBoolean(null);
                if (sUwField != null) uwActive = sUwField.getBoolean(null);
                if (sResZoomField != null) resZoom = sResZoomField.getFloat(null);
            }
            if (sReqZoomField != null) reqZoom = sReqZoomField.getFloat(null);
        } catch (Throwable ignored) {}

        // Front camera: clean single-sensor 120Hz GPU smooth zoom (0.8x <-> 1.0x -> hwZoom 1.00x <-> 1.25x, zero parallax!)
        if (front) {
            float actualOptF = computeActualOpticalZoom(resZoom, false, false, true);
            float gpuDispOptF = evalGpuDisplayOpticalZoom(actualOptF, false, false, true);
            if (gpuDispOptF <= 0.45f) {
                sLastDispOpt = actualOptF;
                sLastDispZoom = fromOpticalZoom(actualOptF, true);
                return mat;
            }
            float frontScale = (actualOptF >= 0.50f && gpuDispOptF > actualOptF * 1.001f)
                    ? Math.min(3.5f, gpuDispOptF / actualOptF)
                    : 1.0f;
            if (frontScale <= 1.0005f) {
                return mat;
            }
            float invS = 1.0f / frontScale;
            Matrix.setIdentityM(sParallaxMat, 0);
            sParallaxMat[0] = invS;
            sParallaxMat[5] = invS;
            sParallaxMat[12] = 0.5f * (1.0f - invS);
            sParallaxMat[13] = 0.5f * (1.0f - invS);
            Matrix.multiplyMM(sOutMat, 0, mat, 0, sParallaxMat, 0);
            return sOutMat;
        }

        // Debounce 1-frame out-of-order stale physical lens flips during switch
        long nowMs = android.os.SystemClock.uptimeMillis();
        boolean lensFlipped = false;
        if (teleActive != sLastTeleState) {
            boolean likelyStaleBounce = false;
            if ((nowMs - sLastTeleFlipMs) < 150L) {
                if (teleActive && reqZoom < 2.40f) likelyStaleBounce = true;
                else if (!teleActive && reqZoom >= 2.55f) likelyStaleBounce = true;
            }
            if (likelyStaleBounce) {
                teleActive = sLastTeleState;
            } else {
                sLastTeleState = teleActive;
                sLastTeleFlipMs = nowMs;
                lensFlipped = true;
            }
        }
        if (uwActive != sLastUwState) {
            boolean likelyStaleUw = false;
            if ((nowMs - sLastUwFlipMs) < 150L) {
                if (uwActive && reqZoom >= 0.99f) likelyStaleUw = true;
                else if (!uwActive && reqZoom <= 0.65f) likelyStaleUw = true;
            }
            if (likelyStaleUw) {
                uwActive = sLastUwState;
            } else {
                sLastUwState = uwActive;
                sLastUwFlipMs = nowMs;
                lensFlipped = true;
            }
        }

        // Convert (physLens, resZoom) into true physical magnification in unified Wide-1x optical units!
        // Prevents bogus zoom-in when HAL echoes target < physical native FOV (e.g. Wide echoing 0.6x or Tele echoing 1.0x).
        float actualOpt = computeActualOpticalZoom(resZoom, uwActive, teleActive, false);

        // Evaluate Sprint 24 Addendum 120Hz GPU smooth zoom ratio in unified optical space
        float gpuDispOpt = evalGpuDisplayOpticalZoom(actualOpt, uwActive, teleActive, false);
        if (gpuDispOpt > 0.45f) {
            gpuZoomActive = true;
            dispZoom = gpuDispOpt;
        } else {
            sLastDispOpt = actualOpt;
            sLastDispZoom = fromOpticalZoom(actualOpt, false);
        }

        float zOpt = gpuZoomActive ? dispZoom : actualOpt;
        boolean vidMode = isSdkVideoMode();
        float teleNative = vidMode ? TELE_NATIVE_OPTICAL_VIDEO : TELE_NATIVE_OPTICAL_PHOTO;
        float teleAngV = vidMode ? TELE_ANG_V_VIDEO : TELE_ANG_V_PHOTO;

        // Optical parallax pre-alignment (ZERO permanent crop on Tele: parallaxScale is always 1.0f!).
        // - On UW ("3"): ramps from (0,0) at 0.6x -> (UW_OFF_U, UW_OFF_V) at 0.98x, relaxing smoothly above 1.15x
        //   so direct Tele 2.6x -> UW 0.6x zoom-outs don't bias sideways before UW widens!
        // - On Wide ("2") approaching Tele ("4"): ramps smoothly from (0,0) at 2.00x -> (TELE_ANG_U, teleAngV) * actualOpt
        //   at teleNative, snapping cleanly to (0,0) the exact frame Tele ("4") arrives -> ZERO scale/shift landing jump!
        float offU = 0.0f;
        float offV = 0.0f;
        if (uwActive && resZoom < 2.50f) {
            float kUw = smoothstep(0.58f, 0.98f, zOpt) * (1.0f - smoothstep(1.15f, 1.80f, zOpt));
            offU = UW_OFF_U * kUw;
            offV = UW_OFF_V * kUw;
        } else if (!teleActive && resZoom < 2.50f && zOpt > 2.00f) {
            // Only pre-shift Wide while resZoom < 2.50 (once CamX sends resZoom>=2.50 SAT-aligned or Tele flips, off=0!)
            float kTele = smoothstep(2.00f, teleNative, zOpt);
            offU = TELE_ANG_U * actualOpt * kTele;
            offV = teleAngV * actualOpt * kTele;
        }
        sSmoothedTeleScale = 1.0f;
        sSmoothedOffU = offU;
        sSmoothedOffV = offV;
        sLastSmoothMs = nowMs;

        float zoomScale = 1.0f;
        float uiZ = sUiZoomRatio;
        float effSuperZ = (resZoom >= 9.5f && uiZ > 10.02f) ? uiZ : reqZoom;
        if (effSuperZ > 10.02f && resZoom >= 9.5f) {
            // Section 6C Super-Zoom (10.1x..30.0x)
            zoomScale = Math.min(3.0f, effSuperZ / 10.0f);
        } else if (gpuZoomActive && dispZoom >= 0.45f && actualOpt >= 0.45f && dispZoom > actualOpt * 1.001f) {
            zoomScale = dispZoom / actualOpt;
            if (zoomScale > 5.80f) zoomScale = 5.80f;
        }

        if (gpuZoomActive) {
            String dsig = "k=" + tsKind + " t=" + (teleActive ? 1 : 0) + " u=" + (uwActive ? 1 : 0)
                    + " rz=" + String.format(Locale.US, "%.2f", resZoom);
            if (!dsig.equals(sLastZoomDiag)) {
                sLastZoomDiag = dsig;
                Log.i(TAG, "zoomDiag: " + dsig + " lagMs=" + ((dbgCamTs - dbgGlTs) / 1000000L)
                        + " act=" + String.format(Locale.US, "%.2f", actualOpt)
                        + " disp=" + String.format(Locale.US, "%.2f", dispZoom)
                        + " sc=" + String.format(Locale.US, "%.2f", zoomScale)
                        + " off=(" + String.format(Locale.US, "%.3f,%.3f", offU, offV) + ")");
            }
        } else {
            sLastZoomDiag = "";
        }

        float scale = zoomScale;
        if (scale <= 1.0005f) {
            return mat;
        }

        float invS = 1.0f / scale;
        float maxOff = 0.5f * (1.0f - invS) - 0.001f;
        if (maxOff < 0.0f) maxOff = 0.0f;
        if (offU > maxOff) offU = maxOff;
        if (offU < -maxOff) offU = -maxOff;
        if (offV > maxOff) offV = maxOff;
        if (offV < -maxOff) offV = -maxOff;

        Matrix.setIdentityM(sParallaxMat, 0);
        sParallaxMat[0] = invS;
        sParallaxMat[5] = invS;
        sParallaxMat[12] = 0.5f * (1.0f - invS) + offU;
        sParallaxMat[13] = 0.5f * (1.0f - invS) + offV;

        Matrix.multiplyMM(sOutMat, 0, mat, 0, sParallaxMat, 0);
        return sOutMat;
    }

    // ---- Native Frosted COUI Liquid Glass Swipe-Up Drawer Suite (Find X9/X10 10-Tile Parity) ----
    // Row 0: Aspect ratio | Soft light | Action mode | Macro shot
    // Row 1: Auto HDR     | Timer      | Interval shooting | Watermark (real native OPPO Watermark Studio!)
    // Row 2: Settings     | Viewfinder FPS (30fps / 60fps — UI stays 120 Hz!)
    private static final String TAG_VF_FPS_TILE = "dada_viewfinder_fps_tile";
    private static final String TAG_DADA_TILE_PREFIX = "dada_drawer_tile_";
    private static final String TAG_DRAWER_SCROLL = "dada_drawer_scroll_v97";
    private static volatile Drawable.ConstantState sNativeOffBgState = null;

    private static Drawable buildStockDrawerCircleBg(Context ctx, float density, boolean active) {
        if (active) {
            // 1:1 with stock OPPO Face Metering ON circle: full warm luminous orange gradient fill
            GradientDrawable bg = new GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[] { 0xFFFFA33F, 0xFFF18229, 0xFFE66A17 });
            bg.setShape(GradientDrawable.OVAL);
            bg.setStroke(Math.max(1, Math.round(0.6f * density)), 0x38FFD9A8);
            return bg;
        }
        // 1:1 with stock OPPO OFF frosted translucent glass circle (Interval shooting / Focus / Histogram)
        Drawable.ConstantState cs = sNativeOffBgState;
        if (cs != null && ctx != null) {
            try {
                Drawable cloned = cs.newDrawable(ctx.getResources());
                if (cloned != null) return cloned.mutate();
            } catch (Throwable ignored) {}
        }
        GradientDrawable bg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[] { 0x2AFFFFFF, 0x1AFFFFFF });
        bg.setShape(GradientDrawable.OVAL);
        bg.setStroke(Math.max(1, Math.round(0.65f * density)), 0x26FFFFFF);
        return bg;
    }

    private static final class DadaDrawerScrollView extends ScrollView {
        private int mMaxHeightPx = 0;
        private float mDownY = 0f;
        private final int mTouchSlop;

        DadaDrawerScrollView(Context ctx) {
            super(ctx);
            mTouchSlop = ViewConfiguration.get(ctx).getScaledTouchSlop();
            setTag(TAG_DRAWER_SCROLL);
            setFillViewport(false);
            setClipToPadding(false);
            setVerticalScrollBarEnabled(true);
            setScrollbarFadingEnabled(true);
            setVerticalFadingEdgeEnabled(true);
            setFadingEdgeLength(Math.round(14f * ctx.getResources().getDisplayMetrics().density));
            setOverScrollMode(View.OVER_SCROLL_ALWAYS);
        }

        void setMaxHeightPx(int maxH) {
            if (mMaxHeightPx != maxH) {
                mMaxHeightPx = maxH;
                requestLayout();
            }
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            if (mMaxHeightPx > 0) {
                int hMode = MeasureSpec.getMode(heightMeasureSpec);
                int hSize = MeasureSpec.getSize(heightMeasureSpec);
                int cap = (hMode == MeasureSpec.UNSPECIFIED) ? mMaxHeightPx : Math.min(hSize, mMaxHeightPx);
                heightMeasureSpec = MeasureSpec.makeMeasureSpec(cap, MeasureSpec.AT_MOST);
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec);
        }

        @Override
        public boolean dispatchTouchEvent(MotionEvent ev) {
            if (ev != null) {
                int act = ev.getActionMasked();
                boolean canScroll = canScrollVertically(1) || canScrollVertically(-1);
                ViewParent p = getParent();
                if (act == MotionEvent.ACTION_DOWN) {
                    mDownY = ev.getY();
                    if (p != null && canScroll) {
                        p.requestDisallowInterceptTouchEvent(true);
                    }
                } else if (act == MotionEvent.ACTION_MOVE && p != null && canScroll) {
                    float dy = ev.getY() - mDownY;
                    if (dy > mTouchSlop && !canScrollVertically(-1)) {
                        // At top edge & swiping down: allow native drawer swipe-down dismiss
                        p.requestDisallowInterceptTouchEvent(false);
                    } else {
                        p.requestDisallowInterceptTouchEvent(true);
                    }
                } else if ((act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) && p != null) {
                    p.requestDisallowInterceptTouchEvent(false);
                }
            }
            return super.dispatchTouchEvent(ev);
        }
    }
    private static final String PREF_FILE = "dada_cam_prefs";
    private static final String PREF_VF_FPS = "viewfinder_fps";
    private static final int ID_MENU_ITEM_ICON = 0x7f0900ea;
    private static final int ID_TAG_ROW = 0x7f0900eb;
    private static final int ID_TAG_COL = 0x7f0900e9;

    // Native OplusCamera.apk resource IDs (verified in aapt2 dump resources & q0.smali)
    private static final int ARR_SOFT_LIGHT_ICONS = 0x7f030160;
    private static final int DRW_SOFT_LIGHT_FALLBACK = 0x7f0808e1;
    private static final int ARR_ACTION_MODE_ICONS = 0x7f0300ff;
    private static final int DRW_ACTION_MODE_FALLBACK = 0x7f0802ce;
    private static final int ARR_MACRO_ICONS = 0x7f0300de;
    private static final int DRW_MACRO_FALLBACK = 0x7f0802cd;
    private static final int ARR_AUTO_HDR_ICONS = 0x7f0300a6;
    private static final int ARR_WATERMARK_ICONS = 0x7f0301d3; // array/water_mark_icons = [watermark_switch_off, watermark_switch_on]
    private static final int DRW_WATERMARK_OFF = 0x7f0809d3;   // drawable/watermark_switch_off (native rubber-stamp icon)
    private static final int DRW_WATERMARK_ON = 0x7f0809d4;    // drawable/watermark_switch_on

    private static boolean readEnhancerBool(String methodName, boolean defVal) {
        try {
            Class<?> enh = Class.forName("com.oplus.ocs.camera.common.util.DadaCameraEnhancer");
            Object v = enh.getMethod(methodName).invoke(null);
            if (v instanceof Boolean) return ((Boolean) v).booleanValue();
        } catch (Throwable ignored) {}
        return defVal;
    }

    private static void writeEnhancerBool(String methodName, boolean val) {
        try {
            Class<?> enh = Class.forName("com.oplus.ocs.camera.common.util.DadaCameraEnhancer");
            enh.getMethod(methodName, boolean.class).invoke(null, Boolean.valueOf(val));
        } catch (Throwable t) {
            Log.w(TAG, "writeEnhancerBool(" + methodName + ") err: " + t);
        }
    }

    private static boolean isAnyWatermarkActive(Context ctx) {
        try {
            Class<?> dmCls = Class.forName("com.oplus.camera.data.DataManager");
            Object dm = dmCls.getMethod("getInstance").invoke(null);
            if (dm != null) {
                Class<?> p9d = Class.forName("p9.d");
                Class<?> dkCls = Class.forName("com.oplus.camera.data.DataKey");
                Method getM = dmCls.getMethod("b", dkCls, Object.class);
                Object v1 = getM.invoke(dm, p9d.getField("z1").get(null), "off");
                Object v2 = getM.invoke(dm, p9d.getField("m1").get(null), Boolean.FALSE);
                Object v3 = getM.invoke(dm, p9d.getField("k2").get(null), "off");
                Object v4 = getM.invoke(dm, p9d.getField("f2").get(null), "off");
                if ("on".equalsIgnoreCase(String.valueOf(v1))
                        || "true".equalsIgnoreCase(String.valueOf(v2))
                        || "on".equalsIgnoreCase(String.valueOf(v3))
                        || "on".equalsIgnoreCase(String.valueOf(v4))) {
                    return true;
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private static boolean readIsFrontCamera() {
        try {
            Class<?> tel = Class.forName("com.oplus.ocs.camera.common.util.DadaTelemetry");
            return tel.getField("sIsFrontActive").getBoolean(null);
        } catch (Throwable ignored) {}
        return false;
    }

    /**
     * Launches ColorOS 17's 100% REAL native OPPO AI Master Watermark Studio
     * (com.coloros.gallery3d / PhotoEditorActivity, edit_skill=oplus.watermark.camera)
     * using OplusCamera's exact native drawer entry point com.oplus.camera.util.Util.V0().
     */
    private static void openNativeWatermarkStudio(View anchor) {
        if (anchor == null) return;
        try {
            Activity act = unwrapActivity(anchor.getContext());
            if (act == null || act.isFinishing()) return;
            boolean isFront = readIsFrontCamera();
            Class<?> utilCls = Class.forName("com.oplus.camera.util.Util");
            Method vm = utilCls.getMethod("V0", Activity.class, String.class, boolean.class, boolean.class, String.class);
            Object ok = vm.invoke(null, act, "common", Boolean.valueOf(isFront), Boolean.TRUE, null);
            Log.i(TAG, "openNativeWatermarkStudio: Util.V0(common, front=" + isFront + ", capture=true) -> " + ok);
        } catch (Throwable t) {
            Log.w(TAG, "openNativeWatermarkStudio err: " + t);
        }
    }

    private static Drawable loadNativeDrawerIcon(Context ctx, int arrayId, int fallbackDrawableId, boolean active) {
        if (ctx == null) return null;
        if (fallbackDrawableId == ICON_MIKU_NOTE) return DadaMikuTheme.noteDrawable(ctx);
        if (fallbackDrawableId == ICON_EXTRA_PROC) return sparkleDrawable(ctx);
        if (arrayId != 0) {
            TypedArray ta = null;
            try {
                ta = ctx.getResources().obtainTypedArray(arrayId);
                int len = ta.length();
                if (len > 0) {
                    int idx = (active && len > 1) ? 1 : 0;
                    Drawable d = ta.getDrawable(idx);
                    if (d == null && len > 0) d = ta.getDrawable(0);
                    if (d != null) return d.mutate();
                }
            } catch (Throwable ignored) {
            } finally {
                if (ta != null) ta.recycle();
            }
        }
        if (fallbackDrawableId != 0) {
            try {
                Drawable d = ctx.getDrawable(fallbackDrawableId);
                if (d != null) return d.mutate();
            } catch (Throwable ignored) {}
        }
        return null;
    }

    // v9.8 S2B: render custom drawer circles with OplusCamera's own stock tile renderer
    // (com.oplus.camera.common.view.BottomMenuIcon: ON = native orange LinearGradient + inner sheen,
    // OFF = native color_menu_grey_bg glass + rim/shadow pass). Inserted as a passive background layer.
    private static final String TAG_NATIVE_BMI = "dada_native_bmi_v98";
    private static final int ICON_MIKU_NOTE = -0x4D1C0;   // sentinel: Path-drawn filled single note
    private static final int ICON_EXTRA_PROC = -0x4D1C1;  // sentinel: Path-drawn 4-sparkle cluster (sparkle-example.png)
    private static volatile Constructor<?> sBmiCtor = null;
    private static volatile boolean sBmiFailed = false;

    /**
     * Sprint 23 Section 5: Crisp vector 4-sparkle cluster matching sparkle-example.png 1:1.
     * Filled white Path in 24x24 space honoring setColorFilter(fgColor, SRC_IN) identically to native drawer icons.
     */
    private static Drawable sparkleDrawable(Context ctx) {
        final float dp = ctx.getResources().getDisplayMetrics().density;
        return new Drawable() {
            private final android.graphics.Paint mPaint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            private final android.graphics.Path mUnit = buildSparklePath();
            private final android.graphics.Path mScaled = new android.graphics.Path();
            private final android.graphics.Matrix mM = new android.graphics.Matrix();

            { mPaint.setStyle(android.graphics.Paint.Style.FILL); mPaint.setColor(0xFFFFFFFF); }

            @Override
            public void draw(android.graphics.Canvas canvas) {
                Rect b = getBounds();
                float s = Math.min(b.width(), b.height()) / 24f;
                mM.setScale(s, s);
                mM.postTranslate(b.left + (b.width() - 24f * s) / 2f, b.top + (b.height() - 24f * s) / 2f);
                mUnit.transform(mM, mScaled);
                canvas.drawPath(mScaled, mPaint);
            }

            @Override public void setAlpha(int alpha) { mPaint.setAlpha(alpha); invalidateSelf(); }
            @Override public void setColorFilter(android.graphics.ColorFilter cf) { mPaint.setColorFilter(cf); invalidateSelf(); }
            @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
            @Override public int getIntrinsicWidth() { return Math.round(24f * dp); }
            @Override public int getIntrinsicHeight() { return Math.round(24f * dp); }
        };
    }

    private static void addRoundedFourPointStar(android.graphics.Path p, float cx, float cy, float r, float tipFrac, float waistFrac) {
        float rt = r * tipFrac;
        float w = r * waistFrac;
        android.graphics.RectF oval = new android.graphics.RectF();
        // Top tip (centered at (cx, cy - (r - rt)), arc -152deg to -28deg)
        oval.set(cx - rt, cy - r, cx + rt, cy - r + 2f * rt);
        p.arcTo(oval, -152f, 124f, true);
        // Concave NE curve to Right tip (-62deg to +62deg)
        p.quadTo(cx + w, cy - w, cx + r - 0.53f * rt, cy - 0.88f * rt);
        oval.set(cx + r - 2f * rt, cy - rt, cx + r, cy + rt);
        p.arcTo(oval, -62f, 124f, false);
        // Concave SE curve to Bottom tip (+28deg to +152deg)
        p.quadTo(cx + w, cy + w, cx + 0.88f * rt, cy + r - 0.53f * rt);
        oval.set(cx - rt, cy + r - 2f * rt, cx + rt, cy + r);
        p.arcTo(oval, 28f, 124f, false);
        // Concave SW curve to Left tip (+118deg to +242deg)
        p.quadTo(cx - w, cy + w, cx - r + 0.53f * rt, cy + 0.88f * rt);
        oval.set(cx - r, cy - rt, cx - r + 2f * rt, cy + rt);
        p.arcTo(oval, 118f, 124f, false);
        // Concave NW curve back to Top tip
        p.quadTo(cx - w, cy - w, cx - 0.88f * rt, cy - r + 0.53f * rt);
        p.close();
    }

    private static android.graphics.Path buildSparklePath() {
        android.graphics.Path p = new android.graphics.Path();
        p.setFillType(android.graphics.Path.FillType.WINDING);
        // Exact 4-star layout measured from sparkle-example.png normalized into 24x24dp:
        addRoundedFourPointStar(p, 4.75f, 4.75f, 3.25f, 0.21f, 0.28f);   // Small top-left
        addRoundedFourPointStar(p, 17.28f, 6.72f, 5.22f, 0.16f, 0.26f);  // Medium top-right
        addRoundedFourPointStar(p, 8.03f, 15.97f, 6.53f, 0.14f, 0.24f);  // Large bottom-left
        addRoundedFourPointStar(p, 19.25f, 19.25f, 3.25f, 0.21f, 0.28f); // Small bottom-right
        return p;
    }

    private static boolean readExtraProcessing(Context ctx) {
        try {
            Class<?> isp = Class.forName("com.oplus.camera.util.DadaIspEngine");
            Object v = isp.getMethod("isExtraProcessingEnabled", Context.class).invoke(null, ctx);
            if (v instanceof Boolean) return ((Boolean) v).booleanValue();
        } catch (Throwable ignored) {}
        if (ctx != null) {
            try {
                return ctx.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
                        .getBoolean("extra_processing_enabled", false);
            } catch (Throwable ignored) {}
        }
        return false;
    }

    private static void writeExtraProcessing(Context ctx, boolean enabled) {
        try {
            Class<?> isp = Class.forName("com.oplus.camera.util.DadaIspEngine");
            isp.getMethod("setExtraProcessingEnabled", Context.class, boolean.class)
                    .invoke(null, ctx, Boolean.valueOf(enabled));
            return;
        } catch (Throwable t) {
            Log.w(TAG, "writeExtraProcessing reflection err: " + t);
        }
        if (ctx != null) {
            try {
                ctx.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
                        .edit().putBoolean("extra_processing_enabled", enabled).apply();
            } catch (Throwable ignored) {}
        }
    }

    private static View ensureNativeCircleLayer(FrameLayout circle, Context ctx) {
        if (circle == null || ctx == null) return null;
        for (int i = 0; i < circle.getChildCount(); i++) {
            View c = circle.getChildAt(i);
            if (TAG_NATIVE_BMI.equals(c.getTag())) return c;
        }
        if (sBmiFailed) return null;
        try {
            Constructor<?> ctor = sBmiCtor;
            if (ctor == null) {
                Class<?> cls = Class.forName("com.oplus.camera.common.view.BottomMenuIcon", true,
                        DadaPreviewStyle.class.getClassLoader());
                ctor = cls.getConstructor(Context.class);
                sBmiCtor = ctor;
            }
            View v = (View) ctor.newInstance(ctx);
            v.setTag(TAG_NATIVE_BMI);
            v.setClickable(false);
            v.setFocusable(false);
            v.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            circle.addView(v, 0, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));
            return v;
        } catch (Throwable t) {
            sBmiFailed = true;
            Log.w(TAG, "native BottomMenuIcon unavailable, using fallback circle: " + t);
            return null;
        }
    }

    private static void applyNativeCircle(FrameLayout circle, Context ctx, float density, boolean active) {
        View bmi = ensureNativeCircleLayer(circle, ctx);
        if (bmi != null) {
            circle.setBackground(null);
            bmi.setSelected(active);
            applyAccentToNativeCircle(bmi, ctx);
            bmi.invalidate();
        } else {
            circle.setBackground(buildStockDrawerCircleBg(ctx, density, active));
        }
    }

    // Section 4C hook point: re-shade the native ON paint (field "m") when an accent theme is active.
    private static void applyAccentToNativeCircle(View bmi, Context ctx) {
    }

    private static void styleFeatureCircle(FrameLayout circle, ImageView iconIv, TextView badgeTv,
                                           View tileRoot, Context ctx, float density,
                                           String label, int arrayId, int fallbackId,
                                           String fallbackGlyph, boolean active) {
        applyNativeCircle(circle, ctx, density, active);
        int fgColor = active ? 0xFF000000 : 0xF2FFFFFF;

        Drawable dr = loadNativeDrawerIcon(ctx, arrayId, fallbackId, active);
        if (dr != null) {
            dr.setColorFilter(fgColor, PorterDuff.Mode.SRC_IN);
            iconIv.setImageDrawable(dr);
            iconIv.setVisibility(View.VISIBLE);
            badgeTv.setVisibility(View.GONE);
        } else {
            iconIv.setVisibility(View.GONE);
            badgeTv.setText(fallbackGlyph);
            badgeTv.setTextColor(fgColor);
            badgeTv.setVisibility(View.VISIBLE);
        }
        String desc = label + " " + (active ? "on" : "off");
        tileRoot.setContentDescription(desc);
        circle.setContentDescription(desc);
    }

    private static View buildDrawerFeatureTile(
            final Context ctx, final float d, final int circleSz, final int circleTopM,
            final View sample, final TextView sampleTv,
            final String tagSuffix, final String label,
            final int arrayId, final int fallbackId, final String fallbackGlyph,
            final boolean initialActive, final Runnable onTap,
            final ImageView[] outIconRef, final TextView[] outBadgeRef, final FrameLayout[] outCircleRef) {
        final FrameLayout circle = new FrameLayout(ctx);
        final ImageView iconIv = new ImageView(ctx);
        final TextView badgeTv = new TextView(ctx);
        final float slopPx = 24f * d;

        final LinearLayout tile = new LinearLayout(ctx) {
            private boolean mDownInside = false;

            @Override
            public boolean onInterceptTouchEvent(MotionEvent ev) {
                return true;
            }

            @Override
            public boolean onTouchEvent(MotionEvent ev) {
                if (ev == null) return false;
                int act = ev.getActionMasked();
                float x = ev.getX();
                float y = ev.getY();
                boolean inside = (x >= -slopPx && x <= getWidth() + slopPx
                        && y >= -slopPx && y <= getHeight() + slopPx);
                if (act == MotionEvent.ACTION_DOWN) {
                    mDownInside = true;
                    circle.animate().cancel();
                    circle.animate().scaleX(0.90f).scaleY(0.90f).setDuration(70L).start();
                    return true;
                } else if (act == MotionEvent.ACTION_MOVE) {
                    if (!inside && mDownInside) {
                        mDownInside = false;
                        circle.animate().cancel();
                        circle.animate().scaleX(1.0f).scaleY(1.0f).setDuration(110L).start();
                    }
                    return true;
                } else if (act == MotionEvent.ACTION_UP) {
                    boolean fire = mDownInside && inside;
                    mDownInside = false;
                    circle.animate().cancel();
                    circle.animate().scaleX(1.0f).scaleY(1.0f).setDuration(140L).start();
                    if (fire && onTap != null) {
                        onTap.run();
                    }
                    return true;
                } else if (act == MotionEvent.ACTION_CANCEL) {
                    mDownInside = false;
                    circle.animate().cancel();
                    circle.animate().scaleX(1.0f).scaleY(1.0f).setDuration(110L).start();
                    return true;
                }
                return true;
            }

            @Override
            public boolean performClick() {
                super.performClick();
                if (onTap != null) onTap.run();
                return true;
            }

            @Override
            public void onWindowFocusChanged(boolean hasWindowFocus) {
                super.onWindowFocusChanged(hasWindowFocus);
                if (hasWindowFocus && "watermark".equals(tagSuffix)) {
                    boolean active = isAnyWatermarkActive(ctx.getApplicationContext());
                    styleFeatureCircle(circle, iconIv, badgeTv, this, ctx, d,
                            label, arrayId, active ? DRW_WATERMARK_ON : DRW_WATERMARK_OFF, "", active);
                }
            }
        };
        tile.setTag(TAG_DADA_TILE_PREFIX + tagSuffix);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setGravity(Gravity.CENTER_HORIZONTAL | Gravity.TOP);
        if (sample != null) {
            tile.setPadding(sample.getPaddingLeft(), sample.getPaddingTop(),
                    sample.getPaddingRight(), sample.getPaddingBottom());
        }
        tile.setClickable(true);
        tile.setFocusable(true);
        tile.setClipChildren(false);
        tile.setClipToPadding(false);

        circle.setId(ID_MENU_ITEM_ICON);
        circle.setClickable(false);
        circle.setFocusable(false);
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(circleSz, circleSz);
        cLp.gravity = Gravity.CENTER_HORIZONTAL;
        cLp.topMargin = circleTopM;

        int iconPad = Math.round(circleSz * 0.24f);
        iconIv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iconIv.setPadding(iconPad, iconPad, iconPad, iconPad);
        iconIv.setClickable(false);
        circle.addView(iconIv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));

        badgeTv.setGravity(Gravity.CENTER);
        badgeTv.setIncludeFontPadding(false);
        badgeTv.setClickable(false);
        badgeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        badgeTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        circle.addView(badgeTv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));

        tile.addView(circle, cLp);

        TextView labelTv = new TextView(ctx);
        labelTv.setText(label);
        labelTv.setGravity(Gravity.CENTER_HORIZONTAL);
        labelTv.setMaxLines(1);
        labelTv.setSingleLine(true);
        labelTv.setEllipsize(TextUtils.TruncateAt.MARQUEE);
        labelTv.setMarqueeRepeatLimit(-1);
        labelTv.setHorizontallyScrolling(true);
        labelTv.setSelected(true);
        labelTv.setClickable(false);
        labelTv.setTextColor(0xF2FFFFFF);
        if (sampleTv != null) {
            labelTv.setTextSize(TypedValue.COMPLEX_UNIT_PX, sampleTv.getTextSize());
            if (sampleTv.getTypeface() != null) {
                labelTv.setTypeface(sampleTv.getTypeface());
            }
        } else {
            labelTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.0f);
        }
        LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lLp.topMargin = Math.round(6f * d);
        if (sampleTv != null && sampleTv.getLayoutParams() instanceof ViewGroup.MarginLayoutParams) {
            int st = ((ViewGroup.MarginLayoutParams) sampleTv.getLayoutParams()).topMargin;
            if (st > 0) lLp.topMargin = st;
        }
        tile.addView(labelTv, lLp);

        styleFeatureCircle(circle, iconIv, badgeTv, tile, ctx, d, label, arrayId, fallbackId, fallbackGlyph, initialActive);
        if (outIconRef != null && outIconRef.length > 0) outIconRef[0] = iconIv;
        if (outBadgeRef != null && outBadgeRef.length > 0) outBadgeRef[0] = badgeTv;
        if (outCircleRef != null && outCircleRef.length > 0) outCircleRef[0] = circle;
        return tile;
    }

    private static int readViewfinderFps(Context ctx) {
        try {
            Class<?> enh = Class.forName("com.oplus.ocs.camera.common.util.DadaCameraEnhancer");
            Object v = enh.getMethod("getViewfinderFpsMode").invoke(null);
            if (v instanceof Integer) return (((Integer) v).intValue() >= 60) ? 60 : 30;
        } catch (Throwable ignored) {}
        if (ctx != null) {
            try {
                SharedPreferences sp = ctx.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE);
                return (sp.getInt(PREF_VF_FPS, 30) >= 60) ? 60 : 30;
            } catch (Throwable ignored) {}
        }
        return 30;
    }

    private static void writeViewfinderFps(Context ctx, int fps) {
        int val = (fps >= 60) ? 60 : 30;
        if (ctx != null) {
            try {
                ctx.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
                        .edit().putInt(PREF_VF_FPS, val).apply();
            } catch (Throwable ignored) {}
        }
        try {
            Class<?> enh = Class.forName("com.oplus.ocs.camera.common.util.DadaCameraEnhancer");
            enh.getMethod("setViewfinderFpsMode", int.class).invoke(null, Integer.valueOf(val));
        } catch (Throwable t) {
            Log.w(TAG, "writeViewfinderFps reflection err: " + t);
        }
    }

    private static TextView findFirstTextView(View v) {
        if (v instanceof TextView) return (TextView) v;
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                TextView found = findFirstTextView(vg.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    private static void styleFpsCircle(FrameLayout circle, TextView numTv, TextView unitTv,
                                       View tileRoot, Context ctx, float density, int fps) {
        boolean hi = (fps >= 60);
        applyNativeCircle(circle, ctx, density, hi);
        if (hi) {
            // Active 60fps: native stock ON circle with black typography (BottomMenuIcon ON filter = 0xFF000000)
            numTv.setText("60");
            numTv.setTextColor(0xFF000000);
            unitTv.setText("FPS");
            unitTv.setTextColor(0xDD000000);
        } else {
            // Balanced 30fps: native frosted translucent glass circle matching Interval shooting / Focus / Histogram OFF
            numTv.setText("30");
            numTv.setTextColor(0xF2FFFFFF);
            unitTv.setText("FPS");
            unitTv.setTextColor(0xCCFFFFFF);
        }
        String desc = "Viewfinder FPS " + (hi ? "60fps" : "30fps");
        tileRoot.setContentDescription(desc);
        circle.setContentDescription(desc);
    }

    private static Activity unwrapActivity(Context ctx) {
        Context c = ctx;
        for (int i = 0; i < 8 && c != null; i++) {
            if (c instanceof Activity) return (Activity) c;
            if (c instanceof ContextWrapper) {
                c = ((ContextWrapper) c).getBaseContext();
            } else {
                break;
            }
        }
        return null;
    }

    private static volatile boolean sLogged120Hz = false;

    /**
     * One-shot foreground window refresh-rate request (120 Hz) for OplusCamera's UI layer.
     * Viewfinder FPS (30/60fps) controls Camera2 stream ONLY; camera UI/animations stay 120 Hz.
     * Zero loops, zero idle impact once OplusCamera leaves foreground.
     */
    private static void apply120HzWindow(View anchor) {
        if (anchor == null) return;
        try {
            Activity act = unwrapActivity(anchor.getContext());
            if (act == null || act.isFinishing()) return;
            bindGlHandler(act);
            DadaPunchHoleGlowView.attachToActivity(act);
            Window win = act.getWindow();
            if (win == null) return;
            Display disp = act.getDisplay();
            if (disp == null) return;
            Display.Mode cur = disp.getMode();
            Display.Mode[] modes = disp.getSupportedModes();
            int bestId = (cur != null) ? cur.getModeId() : 1;
            float bestRate = (cur != null) ? cur.getRefreshRate() : 60f;
            int cw = (cur != null) ? cur.getPhysicalWidth() : 0;
            int ch = (cur != null) ? cur.getPhysicalHeight() : 0;
            if (modes != null) {
                for (Display.Mode m : modes) {
                    if (m == null) continue;
                    if (cw > 0 && ch > 0 && (m.getPhysicalWidth() != cw || m.getPhysicalHeight() != ch)) continue;
                    float r = m.getRefreshRate();
                    if (r > bestRate + 0.5f) {
                        bestRate = r;
                        bestId = m.getModeId();
                    }
                }
            }
            WindowManager.LayoutParams lp = win.getAttributes();
            if (lp.preferredDisplayModeId != bestId || Math.abs(lp.preferredRefreshRate - bestRate) > 0.5f) {
                lp.preferredDisplayModeId = bestId;
                lp.preferredRefreshRate = bestRate;
                win.setAttributes(lp);
                if (!sLogged120Hz) {
                    sLogged120Hz = true;
                    Log.i(TAG, "apply120HzWindow: requested modeId=" + bestId + " rate=" + bestRate + "Hz");
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "apply120HzWindow err: " + t);
        }
    }

    /**
     * Hooked at end of CameraMenuContainerBottom.L0(List) right before requestLayout().
     * Appends 1 always-ON frosted COUI Liquid Glass tile ("Viewfinder FPS" with 30fps/60fps circle badge)
     * strictly matching sibling GridLayout geometry, typography, tags (row/col) and icon id (0x7f0900ea).
     * Uses onInterceptTouchEvent + onTouchEvent so runtime setClickable(true) walks inside
     * CameraMenuContainerBottom can never swallow taps on inner TextViews.
     * Toggles Camera2 preview stream FPS ONLY — UI display stays 120 Hz.
     */
    public static void ensureViewfinderFpsTile(View container, final GridLayout grid) {
        if (grid == null) return;
        try {
            // Keep OplusCamera UI window at 120 Hz (one-shot post after setGallerySceneFrameRateInternal)
            grid.post(new Runnable() {
                @Override
                public void run() {
                    apply120HzWindow(grid);
                }
            });
            grid.postDelayed(new Runnable() {
                @Override
                public void run() {
                    apply120HzWindow(grid);
                }
            }, 450L);

            // Remove any prior injected copies so repeated L0() rebuilds never duplicate or mis-index
            for (int i = grid.getChildCount() - 1; i >= 0; i--) {
                View ch = grid.getChildAt(i);
                Object tag = (ch != null) ? ch.getTag() : null;
                if (TAG_VF_FPS_TILE.equals(tag) || (tag instanceof String && ((String) tag).startsWith(TAG_DADA_TILE_PREFIX))) {
                    grid.removeViewAt(i);
                }
            }
            int baseCount = grid.getChildCount();
            if (baseCount <= 0) return;

            Context ctx = grid.getContext();
            final float d = ctx.getResources().getDisplayMetrics().density;
            int cols = Math.max(1, grid.getColumnCount());

            // Snapshot native tiles & check if this is Photo mode (has "Aspect ratio" or >=3 native items)
            java.util.ArrayList<View> nativeViews = new java.util.ArrayList<View>(baseCount);
            boolean hasAspectRatio = false;
            boolean hasSoftLight = false, hasAction = false, hasMacro = false, hasAutoHdr = false, hasWatermark = false;
            for (int i = 0; i < baseCount; i++) {
                View ch = grid.getChildAt(i);
                nativeViews.add(ch);
                TextView tv = findFirstTextView(ch);
                String t = (tv != null && tv.getText() != null) ? tv.getText().toString().toLowerCase(Locale.US) : "";
                if (t.contains("aspect") || t.contains("ratio")) hasAspectRatio = true;
                if (t.contains("soft light")) hasSoftLight = true;
                if (t.contains("action mode")) hasAction = true;
                if (t.contains("macro")) hasMacro = true;
                if (t.contains("hdr")) hasAutoHdr = true;
                if (t.contains("watermark")) hasWatermark = true;
            }

            View sample = grid.getChildAt(0);
            int tileW = Math.round(76f * d);
            int tileH = Math.round(92f * d);
            int mL = 0, mT = 0, mR = 0, mB = 0;
            if (sample != null && sample.getLayoutParams() instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) sample.getLayoutParams();
                if (mlp.width > 0) tileW = mlp.width;
                if (mlp.height > 0) tileH = mlp.height;
                mL = mlp.leftMargin;
                mT = mlp.topMargin;
                mR = mlp.rightMargin;
                mB = mlp.bottomMargin;
            }

            int circleSz = Math.round(52f * d);
            int circleTopM = 0;
            if (sample != null) {
                View sampleIcon = sample.findViewById(ID_MENU_ITEM_ICON);
                if (sampleIcon != null && sampleIcon.getLayoutParams() != null) {
                    int sw = sampleIcon.getLayoutParams().width;
                    int sh = sampleIcon.getLayoutParams().height;
                    if (sw > 0 && sh > 0) circleSz = Math.min(sw, sh);
                    if (sampleIcon.getLayoutParams() instanceof ViewGroup.MarginLayoutParams) {
                        circleTopM = ((ViewGroup.MarginLayoutParams) sampleIcon.getLayoutParams()).topMargin;
                    }
                }
            }

            TextView sampleTv = (sample != null) ? findFirstTextView(sample) : null;
            final Context appCtx = ctx.getApplicationContext();

            // Capture native OPPO frosted glass OFF circle background from a stock OFF sibling tile (Settings/Timer/Interval)
            if (sNativeOffBgState == null) {
                for (View nv : nativeViews) {
                    TextView tv = findFirstTextView(nv);
                    String lt = (tv != null && tv.getText() != null) ? tv.getText().toString().toLowerCase(Locale.US) : "";
                    if (lt.contains("setting") || lt.contains("timer") || lt.contains("interval") || lt.contains("histogram")) {
                        View iv = nv.findViewById(ID_MENU_ITEM_ICON);
                        if (iv != null && iv.getBackground() != null && iv.getBackground().getConstantState() != null) {
                            sNativeOffBgState = iv.getBackground().getConstantState();
                            Log.i(TAG, "ensureViewfinderFpsTile: cloned native OFF glass bg from '" + lt + "' (" + iv.getBackground().getClass().getSimpleName() + ")");
                            break;
                        }
                    }
                }
            }

            // Build the 5 missing Find X9/X10 Photo swipe-up drawer tiles using OplusCamera's own icons
            View softLightTile = null, actionTile = null, macroTile = null, autoHdrTile = null, watermarkTile = null;
            if (hasAspectRatio) {
                if (!hasSoftLight) {
                    final ImageView[] iRef = new ImageView[1];
                    final TextView[] bRef = new TextView[1];
                    final FrameLayout[] cRef = new FrameLayout[1];
                    final View[] tRef = new View[1];
                    final long[] lastMs = new long[] { 0L };
                    softLightTile = buildDrawerFeatureTile(ctx, d, circleSz, circleTopM, sample, sampleTv,
                            "soft_light", "Soft light", ARR_SOFT_LIGHT_ICONS, DRW_SOFT_LIGHT_FALLBACK, "SL",
                            isSoftLightEnabled(), new Runnable() {
                                @Override
                                public void run() {
                                    long now = SystemClock.uptimeMillis();
                                    if (now - lastMs[0] < 160L) return;
                                    lastMs[0] = now;
                                    boolean next = !isSoftLightEnabled();
                                    setSoftLightEnabled(next);
                                    styleFeatureCircle(cRef[0], iRef[0], bRef[0], tRef[0], ctx, d,
                                            "Soft light", ARR_SOFT_LIGHT_ICONS, DRW_SOFT_LIGHT_FALLBACK, "SL", next);
                                    tRef[0].performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                                }
                            }, iRef, bRef, cRef);
                    tRef[0] = softLightTile;
                }
                if (!hasAction) {
                    final ImageView[] iRef = new ImageView[1];
                    final TextView[] bRef = new TextView[1];
                    final FrameLayout[] cRef = new FrameLayout[1];
                    final View[] tRef = new View[1];
                    final long[] lastMs = new long[] { 0L };
                    actionTile = buildDrawerFeatureTile(ctx, d, circleSz, circleTopM, sample, sampleTv,
                            "action_mode", "Action mode", ARR_ACTION_MODE_ICONS, DRW_ACTION_MODE_FALLBACK, "ACT",
                            readEnhancerBool("getActionModeEnabled", false), new Runnable() {
                                @Override
                                public void run() {
                                    long now = SystemClock.uptimeMillis();
                                    if (now - lastMs[0] < 160L) return;
                                    lastMs[0] = now;
                                    boolean next = !readEnhancerBool("getActionModeEnabled", false);
                                    writeEnhancerBool("setActionModeEnabled", next);
                                    styleFeatureCircle(cRef[0], iRef[0], bRef[0], tRef[0], ctx, d,
                                            "Action mode", ARR_ACTION_MODE_ICONS, DRW_ACTION_MODE_FALLBACK, "ACT", next);
                                    tRef[0].performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                                }
                            }, iRef, bRef, cRef);
                    tRef[0] = actionTile;
                }
                if (!hasMacro) {
                    final ImageView[] iRef = new ImageView[1];
                    final TextView[] bRef = new TextView[1];
                    final FrameLayout[] cRef = new FrameLayout[1];
                    final View[] tRef = new View[1];
                    final long[] lastMs = new long[] { 0L };
                    macroTile = buildDrawerFeatureTile(ctx, d, circleSz, circleTopM, sample, sampleTv,
                            "macro_shot", "Macro shot", ARR_MACRO_ICONS, DRW_MACRO_FALLBACK, "MAC",
                            readEnhancerBool("getMacroModeEnabled", false), new Runnable() {
                                @Override
                                public void run() {
                                    long now = SystemClock.uptimeMillis();
                                    if (now - lastMs[0] < 200L) return;
                                    lastMs[0] = now;
                                    boolean next = !readEnhancerBool("getMacroModeEnabled", false);
                                    writeEnhancerBool("setMacroModeEnabled", next);
                                    styleFeatureCircle(cRef[0], iRef[0], bRef[0], tRef[0], ctx, d,
                                            "Macro shot", ARR_MACRO_ICONS, DRW_MACRO_FALLBACK, "MAC", next);
                                    tRef[0].performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                                }
                            }, iRef, bRef, cRef);
                    tRef[0] = macroTile;
                }
                if (!hasAutoHdr) {
                    final ImageView[] iRef = new ImageView[1];
                    final TextView[] bRef = new TextView[1];
                    final FrameLayout[] cRef = new FrameLayout[1];
                    final View[] tRef = new View[1];
                    final long[] lastMs = new long[] { 0L };
                    autoHdrTile = buildDrawerFeatureTile(ctx, d, circleSz, circleTopM, sample, sampleTv,
                            "auto_hdr", "Auto HDR", ARR_AUTO_HDR_ICONS, 0, "HDR",
                            readEnhancerBool("getAutoHdrEnabled", true), new Runnable() {
                                @Override
                                public void run() {
                                    long now = SystemClock.uptimeMillis();
                                    if (now - lastMs[0] < 160L) return;
                                    lastMs[0] = now;
                                    boolean next = !readEnhancerBool("getAutoHdrEnabled", true);
                                    writeEnhancerBool("setAutoHdrEnabled", next);
                                    styleFeatureCircle(cRef[0], iRef[0], bRef[0], tRef[0], ctx, d,
                                            "Auto HDR", ARR_AUTO_HDR_ICONS, 0, "HDR", next);
                                    tRef[0].performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                                }
                            }, iRef, bRef, cRef);
                    tRef[0] = autoHdrTile;
                }
                if (!hasWatermark) {
                    final ImageView[] iRef = new ImageView[1];
                    final TextView[] bRef = new TextView[1];
                    final FrameLayout[] cRef = new FrameLayout[1];
                    final View[] tRef = new View[1];
                    final long[] lastMs = new long[] { 0L };
                    boolean wmInit = isAnyWatermarkActive(appCtx);
                    watermarkTile = buildDrawerFeatureTile(ctx, d, circleSz, circleTopM, sample, sampleTv,
                            "watermark", "Watermark", ARR_WATERMARK_ICONS,
                            wmInit ? DRW_WATERMARK_ON : DRW_WATERMARK_OFF, "",
                            wmInit, new Runnable() {
                                @Override
                                public void run() {
                                    long now = SystemClock.uptimeMillis();
                                    if (now - lastMs[0] < 220L) return;
                                    lastMs[0] = now;
                                    tRef[0].performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                                    openNativeWatermarkStudio(grid);
                                }
                            }, iRef, bRef, cRef);
                    tRef[0] = watermarkTile;
                }
            }

            final FrameLayout circle = new FrameLayout(ctx);
            final TextView numTv = new TextView(ctx);
            final TextView unitTv = new TextView(ctx);
            final float slopPx = 24f * d;

            final Runnable[] toggleRef = new Runnable[1];
            final LinearLayout tile = new LinearLayout(ctx) {
                private boolean mDownInside = false;

                @Override
                public boolean onInterceptTouchEvent(MotionEvent ev) {
                    // Always intercept so child TextViews marked clickable=true by OplusCamera never swallow taps
                    return true;
                }

                @Override
                public boolean onTouchEvent(MotionEvent ev) {
                    if (ev == null) return false;
                    int act = ev.getActionMasked();
                    float x = ev.getX();
                    float y = ev.getY();
                    boolean inside = (x >= -slopPx && x <= getWidth() + slopPx
                            && y >= -slopPx && y <= getHeight() + slopPx);
                    if (act == MotionEvent.ACTION_DOWN) {
                        mDownInside = true;
                        circle.animate().cancel();
                        circle.animate().scaleX(0.90f).scaleY(0.90f).setDuration(70L).start();
                        return true;
                    } else if (act == MotionEvent.ACTION_MOVE) {
                        if (!inside && mDownInside) {
                            mDownInside = false;
                            circle.animate().cancel();
                            circle.animate().scaleX(1.0f).scaleY(1.0f).setDuration(110L).start();
                        }
                        return true;
                    } else if (act == MotionEvent.ACTION_UP) {
                        boolean fire = mDownInside && inside;
                        mDownInside = false;
                        circle.animate().cancel();
                        circle.animate().scaleX(1.0f).scaleY(1.0f).setDuration(140L).start();
                        if (fire && toggleRef[0] != null) {
                            toggleRef[0].run();
                        }
                        return true;
                    } else if (act == MotionEvent.ACTION_CANCEL) {
                        mDownInside = false;
                        circle.animate().cancel();
                        circle.animate().scaleX(1.0f).scaleY(1.0f).setDuration(110L).start();
                        return true;
                    }
                    return true;
                }

                @Override
                public boolean performClick() {
                    super.performClick();
                    if (toggleRef[0] != null) {
                        toggleRef[0].run();
                    }
                    return true;
                }
            };
            tile.setTag(TAG_VF_FPS_TILE);
            tile.setOrientation(LinearLayout.VERTICAL);
            tile.setGravity(Gravity.CENTER_HORIZONTAL | Gravity.TOP);
            if (sample != null) {
                tile.setPadding(sample.getPaddingLeft(), sample.getPaddingTop(),
                        sample.getPaddingRight(), sample.getPaddingBottom());
            }
            tile.setClickable(true);
            tile.setFocusable(true);
            tile.setClipChildren(false);
            tile.setClipToPadding(false);

            circle.setId(ID_MENU_ITEM_ICON);
            circle.setClickable(false);
            circle.setFocusable(false);
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(circleSz, circleSz);
            cLp.gravity = Gravity.CENTER_HORIZONTAL;
            cLp.topMargin = circleTopM;

            LinearLayout badgeCol = new LinearLayout(ctx);
            badgeCol.setOrientation(LinearLayout.VERTICAL);
            badgeCol.setGravity(Gravity.CENTER);
            badgeCol.setClickable(false);
            FrameLayout.LayoutParams bLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);

            numTv.setGravity(Gravity.CENTER);
            numTv.setIncludeFontPadding(false);
            numTv.setClickable(false);
            numTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f);
            numTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));

            unitTv.setGravity(Gravity.CENTER);
            unitTv.setIncludeFontPadding(false);
            unitTv.setClickable(false);
            unitTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 7.5f);
            unitTv.setLetterSpacing(0.08f);
            unitTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            LinearLayout.LayoutParams uLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            uLp.topMargin = -Math.round(1.5f * d);

            badgeCol.addView(numTv);
            badgeCol.addView(unitTv, uLp);
            circle.addView(badgeCol, bLp);
            tile.addView(circle, cLp);

            final TextView labelTv = new TextView(ctx);
            labelTv.setText("Viewfinder FPS");
            labelTv.setGravity(Gravity.CENTER_HORIZONTAL);
            labelTv.setMaxLines(1);
            labelTv.setSingleLine(true);
            // Match native sibling marquee behavior ("Aspect ratio", "Interval shooting") instead of "Viewfind..."
            labelTv.setEllipsize(TextUtils.TruncateAt.MARQUEE);
            labelTv.setMarqueeRepeatLimit(-1);
            labelTv.setHorizontallyScrolling(true);
            labelTv.setSelected(true);
            labelTv.setClickable(false);
            labelTv.setTextColor(0xF2FFFFFF);
            if (sampleTv != null) {
                labelTv.setTextSize(TypedValue.COMPLEX_UNIT_PX, sampleTv.getTextSize());
                if (sampleTv.getTypeface() != null) {
                    labelTv.setTypeface(sampleTv.getTypeface());
                }
            } else {
                labelTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.0f);
            }
            LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lLp.topMargin = Math.round(6f * d);
            if (sampleTv != null && sampleTv.getLayoutParams() instanceof ViewGroup.MarginLayoutParams) {
                int st = ((ViewGroup.MarginLayoutParams) sampleTv.getLayoutParams()).topMargin;
                if (st > 0) lLp.topMargin = st;
            }
            tile.addView(labelTv, lLp);

            int curFps = readViewfinderFps(ctx);
            styleFpsCircle(circle, numTv, unitTv, tile, ctx, d, curFps);

            final long[] lastTapMs = new long[] { 0L };
            toggleRef[0] = new Runnable() {
                @Override
                public void run() {
                    long now = SystemClock.uptimeMillis();
                    if (now - lastTapMs[0] < 160L) return;
                    lastTapMs[0] = now;
                    int nowFps = readViewfinderFps(appCtx);
                    int nextFps = (nowFps >= 60) ? 30 : 60;
                    writeViewfinderFps(appCtx, nextFps);
                    styleFpsCircle(circle, numTv, unitTv, tile, ctx, d, nextFps);
                    labelTv.setSelected(true);
                    tile.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    apply120HzWindow(grid);
                    Log.i(TAG, "Viewfinder FPS drawer toggle tapped -> " + nextFps + "fps");
                }
            };

            // v9.8 S4A: Miku theme toggle (filled single-note icon, native ON/OFF circle, persisted state)
            final View[] mikuRef = new View[1];
            final long[] mikuLastMs = new long[] { 0L };
            final View mikuTile = buildDrawerFeatureTile(ctx, d, circleSz, circleTopM, sample, sampleTv,
                    "miku", "Miku", 0, ICON_MIKU_NOTE, "\u266A",
                    DadaMikuTheme.isOn(appCtx), new Runnable() {
                        @Override
                        public void run() {
                            long now = SystemClock.uptimeMillis();
                            if (now - mikuLastMs[0] < 600L) return;
                            mikuLastMs[0] = now;
                            if (mikuRef[0] != null) mikuRef[0].performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                            Activity act = unwrapActivity(ctx);
                            if (act != null) DadaMikuTheme.toggle(act);
                        }
                    }, null, null, null);
            mikuRef[0] = mikuTile;

            // Sprint 23 Section 5: "Extra processing" toggle in Row 2 Col 3 (bottom-right slot next to Miku)
            final ImageView[] epIconRef = new ImageView[1];
            final TextView[] epBadgeRef = new TextView[1];
            final FrameLayout[] epCircleRef = new FrameLayout[1];
            final View[] epTileRef = new View[1];
            final long[] epLastMs = new long[] { 0L };
            final View extraProcTile = buildDrawerFeatureTile(ctx, d, circleSz, circleTopM, sample, sampleTv,
                    "extra_processing", "Extra processing", 0, ICON_EXTRA_PROC, "\u2728",
                    readExtraProcessing(appCtx), new Runnable() {
                        @Override
                        public void run() {
                            long now = SystemClock.uptimeMillis();
                            if (now - epLastMs[0] < 160L) return;
                            epLastMs[0] = now;
                            boolean next = !readExtraProcessing(appCtx);
                            writeExtraProcessing(appCtx, next);
                            styleFeatureCircle(epCircleRef[0], epIconRef[0], epBadgeRef[0], epTileRef[0], ctx, d,
                                    "Extra processing", 0, ICON_EXTRA_PROC, "\u2728", next);
                            if (epTileRef[0] != null) {
                                epTileRef[0].performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                            }
                            Log.i(TAG, "Extra processing drawer toggle tapped -> " + (next ? "ON" : "OFF"));
                        }
                    }, epIconRef, epBadgeRef, epCircleRef);
            epTileRef[0] = extraProcTile;

            // Assemble final ordered GridLayout matching OPPO Find X9/X10 00:06 exact layout:
            // Row 0: Aspect ratio | Soft light | Action mode | Macro shot
            // Row 1: Auto HDR     | Timer      | Interval shooting | Watermark
            // Row 2: Settings     | Viewfinder FPS | Miku | Extra processing
            java.util.ArrayList<View> ordered = new java.util.ArrayList<View>(baseCount + 7);
            if (hasAspectRatio) {
                View aspectV = null, settingsV = null;
                java.util.ArrayList<View> middleNative = new java.util.ArrayList<View>();
                for (View v : nativeViews) {
                    TextView tv = findFirstTextView(v);
                    String t = (tv != null && tv.getText() != null) ? tv.getText().toString().toLowerCase(Locale.US) : "";
                    if (aspectV == null && (t.contains("aspect") || t.contains("ratio"))) {
                        aspectV = v;
                    } else if (settingsV == null && t.contains("setting")) {
                        settingsV = v;
                    } else {
                        middleNative.add(v);
                    }
                }
                if (aspectV != null) ordered.add(aspectV);
                if (softLightTile != null) ordered.add(softLightTile);
                if (actionTile != null) ordered.add(actionTile);
                if (macroTile != null) ordered.add(macroTile);
                if (autoHdrTile != null) ordered.add(autoHdrTile);
                ordered.addAll(middleNative);
                if (watermarkTile != null) ordered.add(watermarkTile);
                if (settingsV != null) ordered.add(settingsV);
                ordered.add(tile);
                ordered.add(mikuTile);
                ordered.add(extraProcTile);
            } else {
                ordered.addAll(nativeViews);
                ordered.add(tile);
                ordered.add(mikuTile);
                ordered.add(extraProcTile);
            }

            grid.removeAllViews();
            int totalRows = (ordered.size() + cols - 1) / cols;
            if (grid.getRowCount() < totalRows) {
                grid.setRowCount(totalRows);
            }
            for (int idx = 0; idx < ordered.size(); idx++) {
                View v = ordered.get(idx);
                int r = idx / cols;
                int c = idx % cols;
                v.setTag(ID_TAG_ROW, Integer.valueOf(r));
                v.setTag(ID_TAG_COL, Integer.valueOf(c));
                GridLayout.LayoutParams gLp = new GridLayout.LayoutParams(
                        GridLayout.spec(r), GridLayout.spec(c));
                gLp.width = tileW;
                gLp.height = tileH;
                gLp.setMargins(mL, mT, mR, mB);
                v.setVisibility(View.VISIBLE);
                v.setAlpha(1.0f);
                grid.addView(v, gLp);
            }

            // v9.7 Sprint 3 Section 3: Wrap GridLayout inside vertical DadaDrawerScrollView so 4+ rows (Master mode)
            // scroll smoothly with zero top clipping while preserving 100% native drawer width & Liquid Glass frame.
            int rowStride = tileH + mT + mB;
            int maxScrollH = (totalRows > 3 && rowStride > 0) ? Math.round(3.20f * rowStride) : 0;
            ViewParent vp = grid.getParent();
            DadaDrawerScrollView sv = null;
            if (vp instanceof DadaDrawerScrollView) {
                sv = (DadaDrawerScrollView) vp;
            } else if (vp instanceof ViewGroup) {
                ViewGroup parent = (ViewGroup) vp;
                int gIdx = parent.indexOfChild(grid);
                ViewGroup.LayoutParams origLp = grid.getLayoutParams();
                parent.removeViewAt(gIdx);
                sv = new DadaDrawerScrollView(ctx);
                FrameLayout.LayoutParams innerLp = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.TOP | Gravity.CENTER_HORIZONTAL);
                sv.addView(grid, innerLp);
                if (origLp != null) {
                    parent.addView(sv, gIdx, origLp);
                } else {
                    parent.addView(sv, gIdx, new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                }
            }
            if (sv != null) {
                sv.setMaxHeightPx(maxScrollH);
                if (maxScrollH <= 0) {
                    sv.scrollTo(0, 0);
                }
            }
            Log.i(TAG, "ensureViewfinderFpsTile: populated " + ordered.size() + " drawer tiles ("
                    + totalRows + " rows x " + cols + " cols, photoSuite=" + hasAspectRatio
                    + ", maxScrollH=" + maxScrollH + ", fps=" + curFps + "fps)");
        } catch (Throwable t) {
            Log.w(TAG, "ensureViewfinderFpsTile err: " + t);
        }
    }

    /**
     * Hooked into BaseBottomMenuExpanded (container/h.smali) right before setY():
     * compensates for DadaDrawerScrollView vertical scroll offset so expanded submenus
     * (Timer / Aspect ratio / Interval shooting) always anchor on the exact visible tile row.
     */
    public static int adjustExpandedMenuY(View grid, int rawY) {
        if (grid != null) {
            ViewParent vp = grid.getParent();
            if (vp instanceof DadaDrawerScrollView) {
                int sy = ((DadaDrawerScrollView) vp).getScrollY();
                if (sy > 0) {
                    return Math.max(0, rawY - sy);
                }
            }
        }
        return rawY;
    }

    private static volatile boolean sLoggedMaxZoom30 = false;
    public static volatile float sUiZoomRatio = 1.0f;

    /**
     * Section 6C: Hooked into ZoomPresenter (jl/h0.smali) on every pill tap and slider drag.
     * Feeds exact 0.6x..30.0x target zoom to adjustTextureMatrix() (120Hz WYSIWYG crop > 10x)
     * and DadaJpegSaver.readLastZoomRatio() -> Real-ESRGAN 4x super-resolution crop!
     */
    public static void onUiZoomChanged(float z) {
        if (Float.isNaN(z) || z < 0.5f) return;
        if (z > 30.0f) z = 30.0f;
        sUiZoomRatio = z;
    }

    /**
     * Section 6C: Hooked into OplusCamera's central max-zoom resolver Lcb/j1;->r(Ldb/c;)F.
     * Unlocks smooth 0.6x..30.0x zoom slider on rear Photo ("common") & Master ("professional")
     * while leaving Front, Video, Portrait, Night, and 50MP strictly untouched.
     */
    public static float adjustApkMaxZoom(String modeName, float orig) {
        if (orig >= 9.5f && orig < 30.0f
                && ("common".equals(modeName) || "professional".equals(modeName))) {
            if (!sLoggedMaxZoom30) {
                sLoggedMaxZoom30 = true;
                Log.i(TAG, "adjustApkMaxZoom[Section6C]: unlocked " + modeName + " maxZoom " + orig + " -> 30.0x");
            }
            return 30.0f;
        }
        return orig;
    }
}
