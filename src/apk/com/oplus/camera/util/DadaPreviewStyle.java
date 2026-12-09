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
import android.opengl.GLUtils;
import android.opengl.Matrix;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.Log;
import android.util.SparseArray;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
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
    private static final String PREF_WM_STYLE = "dada_wm_style";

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

    public static String getQuickWatermarkStyle(Context ctx) {
        Context use = (ctx != null) ? ctx : getAppContext();
        if (use != null) {
            try {
                String s = use.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
                        .getString(PREF_WM_STYLE, "off");
                if (s != null && !s.isEmpty()) return s;
            } catch (Throwable ignored) {}
        }
        return "off";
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

    // Live 96x96 ungraded camera snapshot shared safely across EGL contexts (active ONLY while Filter panel is open)
    private static final int SNAP_SZ = 96;
    private static volatile long sLastThumbDrawMs = 0L;
    private static volatile long sLastSnapMs = 0L;
    private static volatile int sSnapGen = 0;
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
        if (now - sLastThumbDrawMs > 450L) return;
        if (now - sLastSnapMs < 120L) return;
        EGLContext curCtx = EGL14.eglGetCurrentContext();
        if (curCtx == null || curCtx.equals(EGL14.EGL_NO_CONTEXT)) return;

        int[] prevActive = new int[1];
        int[] prevOes = new int[1];
        GLES20.glGetIntegerv(GLES20.GL_ACTIVE_TEXTURE, prevActive, 0);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glGetIntegerv(GL_TEXTURE_BINDING_EXTERNAL_OES, prevOes, 0);
        int oesTex = prevOes[0];
        if (oesTex <= 0) {
            GLES20.glActiveTexture(prevActive[0] != 0 ? prevActive[0] : GLES20.GL_TEXTURE0);
            return;
        }
        sLastSnapMs = now;

        int[] prevFbo = new int[1];
        int[] prevVp = new int[4];
        int[] prevVbo = new int[1];
        int[] prevTex2d = new int[1];
        GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, prevFbo, 0);
        GLES20.glGetIntegerv(GLES20.GL_VIEWPORT, prevVp, 0);
        GLES20.glGetIntegerv(GLES20.GL_ARRAY_BUFFER_BINDING, prevVbo, 0);
        GLES20.glGetIntegerv(GLES20.GL_TEXTURE_BINDING_2D, prevTex2d, 0);
        boolean wasScissor = GLES20.glIsEnabled(GLES20.GL_SCISSOR_TEST);
        boolean wasBlend = GLES20.glIsEnabled(GLES20.GL_BLEND);
        boolean wasDepth = GLES20.glIsEnabled(GLES20.GL_DEPTH_TEST);
        boolean wasCull = GLES20.glIsEnabled(GLES20.GL_CULL_FACE);

        try {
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
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, sSnapTex);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
                GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, SNAP_SZ, SNAP_SZ, 0,
                        GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null);
            }
            if (sSnapProg == 0) {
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
                        GLES20.glDeleteProgram(p);
                    }
                }
            }
            if (sSnapProg != 0 && sSnapFbo != 0 && sSnapTex != 0) {
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, sSnapFbo);
                GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
                        GLES20.GL_TEXTURE_2D, sSnapTex, 0);
                if (GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) == GLES20.GL_FRAMEBUFFER_COMPLETE) {
                    GLES20.glDisable(GLES20.GL_SCISSOR_TEST);
                    GLES20.glDisable(GLES20.GL_BLEND);
                    GLES20.glDisable(GLES20.GL_DEPTH_TEST);
                    GLES20.glDisable(GLES20.GL_CULL_FACE);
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
                    }
                }
                GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
                        GLES20.GL_TEXTURE_2D, 0, 0);
            }
        } catch (Throwable t) {
            Log.w(TAG, "maybeCaptureLiveThumbSnap err: " + t);
        } finally {
            if (sSnapPosLoc >= 0) GLES20.glDisableVertexAttribArray(sSnapPosLoc);
            if (sSnapUvLoc >= 0) GLES20.glDisableVertexAttribArray(sSnapUvLoc);
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, prevFbo[0]);
            GLES20.glViewport(prevVp[0], prevVp[1], prevVp[2], prevVp[3]);
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, prevVbo[0]);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, prevTex2d[0]);
            GLES20.glBindTexture(GL_TEXTURE_EXTERNAL_OES, oesTex);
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
                ? "vec3(0.22 + 0.62 * vUv.x, 0.28 + 0.48 * vUv.y, 0.40 + 0.45 * (1.0 - vUv.x))"
                : "texture2D(uInTex, vUv).rgb";
        return header
                + "uniform sampler2D uDadaFilterLut;\n"
                + "uniform int uDadaDualStyle;\n"
                + "uniform int uDadaLutDim;\n"
                + "uniform int uDadaFilterFallback;\n"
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
                + "    vec2 q = abs(vUv - vec2(0.5)) - vec2(0.5 - 0.16);\n"
                + "    float dist = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - 0.16;\n"
                + "    float aa = 1.0 - smoothstep(-0.018, 0.018, dist);\n"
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
                GLES20.glGetUniformLocation(p, "uDadaFilterFallback")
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

    /**
     * Hooked into IpuFilterSdk.drawFiltersFrameMap: renders live camera-preview (or static bitmap)
     * 3D-LUT-graded thumbnails straight into OplusCamera's filter atlas texture (outTexId) using
     * the exact same 157 bundled LUTs as live preview & DadaJpegSaver, with zero APS dependency.
     */
    public static void drawFilterMenuThumbs(Context ctx, List<?> items, int inTexId, int outTexId,
                                            int texTarget, float padding, float angle) {
        if (items == null || items.isEmpty() || outTexId <= 0) return;
        sLastThumbDrawMs = SystemClock.uptimeMillis();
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
            int boundProg = 0;
            int drawn = 0;
            int lutHits = 0;
            StringBuilder sigSb = null;
            boolean wantLog = (sThumbLoggedSig == null);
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
                Log.i(TAG, "drawFilterMenuThumbs: drawn=" + drawn + "/" + items.size()
                        + " lutHits=" + lutHits + " inTex=" + inTexId + " outTex=" + outTexId
                        + " target=0x" + Integer.toHexString(texTarget) + " glErr=" + glErr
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

        String softLightBody;
        if (oesSampler != null && !uvVar.startsWith("vec2(")) {
            softLightBody =
                    "    if (uDadaSoftLight == 1) {\n"
                    + "        vec3 bloom = vec3(0.0);\n"
                    + "        vec2 r1 = vec2(0.0085, 0.0085);\n"
                    + "        vec2 r2 = vec2(0.0190, 0.0190);\n"
                    + "        vec3 s1 = " + texFn + "(" + oesSampler + ", clamp(uv + vec2( r1.x, 0.0), 0.0, 1.0)).rgb;\n"
                    + "        vec3 s2 = " + texFn + "(" + oesSampler + ", clamp(uv + vec2(-r1.x, 0.0), 0.0, 1.0)).rgb;\n"
                    + "        vec3 s3 = " + texFn + "(" + oesSampler + ", clamp(uv + vec2(0.0,  r1.y), 0.0, 1.0)).rgb;\n"
                    + "        vec3 s4 = " + texFn + "(" + oesSampler + ", clamp(uv + vec2(0.0, -r1.y), 0.0, 1.0)).rgb;\n"
                    + "        vec3 s5 = " + texFn + "(" + oesSampler + ", clamp(uv + vec2( r2.x,  r2.y), 0.0, 1.0)).rgb;\n"
                    + "        vec3 s6 = " + texFn + "(" + oesSampler + ", clamp(uv + vec2(-r2.x,  r2.y), 0.0, 1.0)).rgb;\n"
                    + "        vec3 s7 = " + texFn + "(" + oesSampler + ", clamp(uv + vec2( r2.x, -r2.y), 0.0, 1.0)).rgb;\n"
                    + "        vec3 s8 = " + texFn + "(" + oesSampler + ", clamp(uv + vec2(-r2.x, -r2.y), 0.0, 1.0)).rgb;\n"
                    + "        vec3 ring = (s1 + s2 + s3 + s4) * 0.15 + (s5 + s6 + s7 + s8) * 0.10;\n"
                    + "        float rl = dot(ring, vec3(0.2126, 0.7152, 0.0722));\n"
                    + "        float hl = smoothstep(0.45, 0.96, rl);\n"
                    + "        bloom = ring * hl * vec3(1.06, 1.02, 0.96);\n"
                    + "        // Screen-blend luminous Pro-Mist halation + dreamy milky shadow veil\n"
                    + "        vec3 veiled = c * 0.92 + vec3(0.036, 0.032, 0.030);\n"
                    + "        c = 1.0 - (1.0 - clamp(veiled, 0.0, 1.0)) * (1.0 - clamp(bloom * 0.62, 0.0, 0.75));\n"
                    + "        c = clamp(c, 0.0, 1.0);\n"
                    + "    }\n";
        } else {
            softLightBody =
                    "    if (uDadaSoftLight == 1) {\n"
                    + "        float y = dot(c, vec3(0.2126, 0.7152, 0.0722));\n"
                    + "        float hl = smoothstep(0.48, 0.96, y);\n"
                    + "        vec3 veiled = c * 0.92 + vec3(0.036, 0.032, 0.030);\n"
                    + "        vec3 glow = c * hl * vec3(0.42, 0.40, 0.36);\n"
                    + "        c = clamp(1.0 - (1.0 - veiled) * (1.0 - glow), 0.0, 1.0);\n"
                    + "    }\n";
        }

        String helper =
                "\nuniform int uDadaDualStyle;\n"
                + "uniform int uDadaLutDim;\n"
                + "uniform int uDadaFilterFallback;\n"
                + "uniform int uDadaSoftLight;\n"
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
                + "    c = clamp(c, 0.0, 1.0);\n"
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
                + "    c = dadaApplyFilter(c);\n"
                + softLightBody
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
                        GLES20.glGetUniformLocation(programId, "uDadaSoftLight")
                };
                sUniformLocCache.put(programId, locs);
            }
        }
        if (locs[0] >= 0) {
            maybeCaptureLiveThumbSnap(programId);
            GLES20.glUniform1i(locs[0], getActiveStyleMode());
        }
        if (locs.length > 4 && locs[4] >= 0) {
            GLES20.glUniform1i(locs[4], isSoftLightEnabled() ? 1 : 0);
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

    // ---- Optical Parallax-Aligned 1x <-> 2.6x Smooth Zoom Viewfinder Sync ----
    // Calibrated on Xiaomi 15 (dada) logical Camera 0: physical Tele ("4", 9.0mm) vs Wide ("2", 6.55mm).
    // Empirically zeroed from Wave 3b live bench measurement (raw_dy=-0.046 -> offV=0.046/1.11=+0.041).
    private static final float TELE_PARALLAX_SCALE = 1.11f;
    private static final float TELE_OFF_U = -0.010f;
    private static final float TELE_OFF_V = +0.041f;

    private static volatile boolean sReflectInit = false;
    private static Field sTeleField = null;
    private static Field sFrontField = null;
    private static Field sResZoomField = null;
    private static Field sLastSensorTsField = null;
    private static Field sReqZoomField = null;
    private static Method sLookupTsMethod = null;
    private static Method sGpuZoomActiveMethod = null;
    private static Method sDisplayZoomMethod = null;
    private static volatile long sBoundGlFrameTs = 0L;
    private static volatile boolean sLoggedMatrix = false;
    private static volatile boolean sLoggedTsSync = false;
    private static volatile boolean sLoggedTsMiss = false;
    private static volatile boolean sLastTeleState = false;
    private static final float[] sTsLookupOut = new float[4];
    private static final float[] sParallaxMat = new float[16];
    private static final float[] sOutMat = new float[16];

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

    /**
     * Hooked into y0.n(String, float[]) right before GLES20.glUniformMatrix4fv().
     * 1. Zero-lag 120Hz GPU zoom interpolation (displayZoom / resZoom >= 1.0) during lens/zoom transitions.
     * 2. Hardware-frame-synced optical parallax alignment (zero jump on 1x <-> 2.6x Tele handoff).
     * Strict zero-black-border UV clamping in all states.
     */
    public static float[] adjustTextureMatrix(String name, float[] mat) {
        if (mat == null || mat.length < 16 || !"uTextureMatrix".equals(name)) {
            return mat;
        }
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
        float resZoom = 1.0f;
        float reqZoom = 1.0f;
        boolean gpuZoomActive = false;
        float dispZoom = 1.0f;
        try {
            long glTs = sBoundGlFrameTs;
            boolean usedTs = false;
            if (sLookupTsMethod != null && glTs > 0L) {
                Object mk = sLookupTsMethod.invoke(null, Long.valueOf(glTs), sTsLookupOut);
                if (mk instanceof Integer) {
                    int kind = ((Integer) mk).intValue();
                    resZoom = sTsLookupOut[0];
                    teleActive = sTsLookupOut[1] > 0.5f;
                    front = sTsLookupOut[2] > 0.5f;
                    usedTs = true;
                    if (!sLoggedTsSync && kind > 0) {
                        sLoggedTsSync = true;
                        long camTs = (sLastSensorTsField != null) ? sLastSensorTsField.getLong(null) : 0L;
                        Log.i(TAG, "adjustTextureMatrix: SENSOR_TIMESTAMP sync active (kind=" + kind
                                + " glTs=" + glTs + " camTs=" + camTs
                                + " pipeLagMs=" + ((camTs - glTs) / 1000000L)
                                + " resZoom=" + resZoom + ")");
                    } else if (!sLoggedTsMiss && kind == 0 && sLastSensorTsField != null) {
                        long camTs = sLastSensorTsField.getLong(null);
                        if (camTs > 0L) {
                            sLoggedTsMiss = true;
                            Log.w(TAG, "adjustTextureMatrix: SENSOR_TIMESTAMP miss (glTs=" + glTs
                                    + " camTs=" + camTs + " deltaMs=" + ((camTs - glTs) / 1000000L) + ")");
                        }
                    }
                }
            }
            if (!usedTs) {
                if (sFrontField != null) front = sFrontField.getBoolean(null);
                if (sTeleField != null) teleActive = sTeleField.getBoolean(null);
                if (sResZoomField != null) resZoom = sResZoomField.getFloat(null);
            }
            if (sReqZoomField != null) reqZoom = sReqZoomField.getFloat(null);
            if (sGpuZoomActiveMethod != null && sDisplayZoomMethod != null) {
                Object act = sGpuZoomActiveMethod.invoke(null);
                if (act instanceof Boolean && ((Boolean) act).booleanValue()) {
                    Object dz = sDisplayZoomMethod.invoke(null, Float.valueOf(resZoom));
                    if (dz instanceof Float) {
                        gpuZoomActive = true;
                        dispZoom = ((Float) dz).floatValue();
                    }
                }
            }
        } catch (Throwable ignored) {}

        if (front) {
            return mat;
        }

        if (teleActive != sLastTeleState) {
            sLastTeleState = teleActive;
            Log.i(TAG, "adjustTextureMatrix: teleActive=" + teleActive
                    + " resZoom=" + resZoom + " reqZoom=" + reqZoom + " dispZoom=" + dispZoom);
        }

        float z = gpuZoomActive ? dispZoom : ((resZoom > 0.5f) ? resZoom : reqZoom);
        float parallaxScale = 1.0f;
        float offU = 0.0f;
        float offV = 0.0f;

        if (teleActive) {
            // Hardware Tele ("4") frame is live: engage full calibrated optical parallax alignment
            parallaxScale = TELE_PARALLAX_SCALE;
            offU = TELE_OFF_U;
            offV = TELE_OFF_V;
        } else if (z > 2.05f && z < 2.60f) {
            // Smooth cubic ease-in-out pre-scale ramp during 1x -> 2.6x glide so magnification stays continuous
            float k = smoothstep(2.05f, 2.52f, z);
            parallaxScale = 1.0f + (TELE_PARALLAX_SCALE - 1.0f) * k;
        }

        float zoomScale = 1.0f;
        if (gpuZoomActive && dispZoom >= 0.6f && resZoom >= 0.55f && dispZoom > resZoom * 1.002f) {
            zoomScale = dispZoom / resZoom;
            if (zoomScale > 3.45f) zoomScale = 3.45f;
        }

        float scale = parallaxScale * zoomScale;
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
    // Row 1: Auto HDR     | Timer      | Interval shooting | Watermark (direct inline Liquid Glass menu!)
    // Row 2: Settings     | Viewfinder FPS (30fps / 60fps — UI stays 120 Hz!)
    private static final String TAG_VF_FPS_TILE = "dada_viewfinder_fps_tile";
    private static final String TAG_DADA_TILE_PREFIX = "dada_drawer_tile_";
    private static final String TAG_WM_OVERLAY = "dada_inline_wm_overlay";
    private static final String PREF_FILE = "dada_cam_prefs";
    private static final String PREF_VF_FPS = "viewfinder_fps";
    private static final int ID_MENU_ITEM_ICON = 0x7f0900ea;
    private static final int ID_TAG_ROW = 0x7f0900eb;
    private static final int ID_TAG_COL = 0x7f0900e9;

    // Native OplusCamera.apk resource IDs (verified in q0.smali)
    private static final int ARR_SOFT_LIGHT_ICONS = 0x7f030160;
    private static final int DRW_SOFT_LIGHT_FALLBACK = 0x7f0808e1;
    private static final int ARR_ACTION_MODE_ICONS = 0x7f0300ff;
    private static final int DRW_ACTION_MODE_FALLBACK = 0x7f0802ce;
    private static final int ARR_MACRO_ICONS = 0x7f0300de;
    private static final int DRW_MACRO_FALLBACK = 0x7f0802cd;
    private static final int ARR_AUTO_HDR_ICONS = 0x7f0300a6;
    private static final int ARR_WATERMARK_ICONS = 0x7f0301d4;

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

    private static void syncWatermarkDataManager(Context ctx, String style) {
        boolean on = (style != null && !"off".equalsIgnoreCase(style));
        if (ctx != null) {
            try {
                ctx.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
                        .edit().putString(PREF_WM_STYLE, on ? style : "off").apply();
            } catch (Throwable ignored) {}
        }
        try {
            Class<?> dmCls = Class.forName("com.oplus.camera.data.DataManager");
            Object dm = dmCls.getMethod("getInstance").invoke(null);
            if (dm != null) {
                Class<?> p9d = Class.forName("p9.d");
                Class<?> dkCls = Class.forName("com.oplus.camera.data.DataKey");
                Method putM = null;
                for (Method m : dmCls.getMethods()) {
                    if ("g".equals(m.getName()) && m.getParameterTypes().length == 2
                            && dkCls.isAssignableFrom(m.getParameterTypes()[0])) {
                        putM = m;
                        break;
                    }
                }
                if (putM != null) {
                    putM.invoke(dm, p9d.getField("z1").get(null), on ? "on" : "off");
                    putM.invoke(dm, p9d.getField("m1").get(null), Boolean.valueOf(on));
                    putM.invoke(dm, p9d.getField("f2").get(null), on ? "on" : "off");
                    putM.invoke(dm, p9d.getField("k2").get(null), on ? "on" : "off");
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "syncWatermarkDataManager err: " + t);
        }
        Log.i(TAG, "Watermark quick-switch -> " + (on ? style : "off"));
    }

    private static boolean isAnyWatermarkActive(Context ctx) {
        String s = getQuickWatermarkStyle(ctx);
        if (s != null && !"off".equalsIgnoreCase(s)) return true;
        try {
            Class<?> dmCls = Class.forName("com.oplus.camera.data.DataManager");
            Object dm = dmCls.getMethod("getInstance").invoke(null);
            if (dm != null) {
                Class<?> p9d = Class.forName("p9.d");
                Class<?> dkCls = Class.forName("com.oplus.camera.data.DataKey");
                Method getM = dmCls.getMethod("b", dkCls, Object.class);
                Object v1 = getM.invoke(dm, p9d.getField("z1").get(null), "off");
                Object v2 = getM.invoke(dm, p9d.getField("m1").get(null), Boolean.FALSE);
                if ("on".equalsIgnoreCase(String.valueOf(v1)) || "true".equalsIgnoreCase(String.valueOf(v2))) {
                    return true;
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private static Drawable loadNativeDrawerIcon(Context ctx, int arrayId, int fallbackDrawableId, boolean active) {
        if (ctx == null) return null;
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

    private static void styleFeatureCircle(FrameLayout circle, ImageView iconIv, TextView badgeTv,
                                           View tileRoot, Context ctx, float density,
                                           String label, int arrayId, int fallbackId,
                                           String fallbackGlyph, boolean active) {
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        int fgColor;
        if (active) {
            bg.setColor(0x45FF9E2C);
            bg.setStroke(Math.max(2, Math.round(1.4f * density)), 0xDDFFB85C);
            fgColor = 0xFFFFD8A3;
        } else {
            bg.setColor(0x28FFFFFF);
            bg.setStroke(Math.max(1, Math.round(1.0f * density)), 0x5EFFFFFF);
            fgColor = Color.WHITE;
        }
        circle.setBackground(bg);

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

    /**
     * Direct inline COUI Liquid Glass Watermark quick-switcher overlay (Section 4, ref miuicam-watermark-menu).
     * Tapping Watermark in the swipe-up drawer opens this inline bar directly inside OplusCamera
     * (Off | Hasselblad | Master | Film | Settings ->) without leaving camera preview!
     */
    public static void showInlineWatermarkMenu(final View anchor, final Runnable onStyleChanged) {
        if (anchor == null) return;
        try {
            final Activity act = unwrapActivity(anchor.getContext());
            if (act == null || act.isFinishing()) return;
            Window win = act.getWindow();
            if (win == null) return;
            final ViewGroup decor = (ViewGroup) win.getDecorView();
            if (decor == null) return;

            View existing = decor.findViewWithTag(TAG_WM_OVERLAY);
            if (existing != null) {
                decor.removeView(existing);
                return;
            }

            final Context ctx = anchor.getContext();
            final Context appCtx = ctx.getApplicationContext();
            final float d = ctx.getResources().getDisplayMetrics().density;

            final FrameLayout scrim = new FrameLayout(ctx);
            scrim.setTag(TAG_WM_OVERLAY);
            scrim.setBackgroundColor(0x55000000);
            scrim.setClickable(true);
            scrim.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    decor.removeView(scrim);
                }
            });

            LinearLayout sheet = new LinearLayout(ctx);
            sheet.setOrientation(LinearLayout.VERTICAL);
            int padH = Math.round(16f * d);
            int padV = Math.round(14f * d);
            sheet.setPadding(padH, padV, padH, padV);
            sheet.setClickable(true);

            GradientDrawable sheetBg = new GradientDrawable();
            sheetBg.setShape(GradientDrawable.RECTANGLE);
            sheetBg.setCornerRadius(24f * d);
            sheetBg.setColor(0xE81C1E24);
            sheetBg.setStroke(Math.max(1, Math.round(1.0f * d)), 0x48FFFFFF);
            sheet.setBackground(sheetBg);

            // Header row: "Watermark" title + "Settings >" shortcut
            LinearLayout hdr = new LinearLayout(ctx);
            hdr.setOrientation(LinearLayout.HORIZONTAL);
            hdr.setGravity(Gravity.CENTER_VERTICAL);

            TextView titleTv = new TextView(ctx);
            titleTv.setText("Watermark");
            titleTv.setTextColor(Color.WHITE);
            titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.0f);
            titleTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            hdr.addView(titleTv, tLp);

            TextView moreTv = new TextView(ctx);
            moreTv.setText("More settings ›");
            moreTv.setTextColor(0xCCFFD8A3);
            moreTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            moreTv.setPadding(Math.round(10f * d), Math.round(4f * d), Math.round(6f * d), Math.round(4f * d));
            moreTv.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    decor.removeView(scrim);
                    try {
                        Class<?> utilCls = Class.forName("com.oplus.camera.util.Util");
                        Method vm = utilCls.getMethod("V0", Activity.class, String.class, boolean.class, boolean.class, String.class);
                        vm.invoke(null, act, "common", Boolean.FALSE, Boolean.TRUE, null);
                    } catch (Throwable t) {
                        Log.w(TAG, "open watermark settings err: " + t);
                    }
                }
            });
            hdr.addView(moreTv);
            sheet.addView(hdr, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            // Horizontal row of 4 direct COUI Watermark cards: Off | Hasselblad | Master | Film
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rLp.topMargin = Math.round(12f * d);

            final String curStyle = isAnyWatermarkActive(appCtx)
                    ? ("off".equalsIgnoreCase(getQuickWatermarkStyle(appCtx)) ? "hasselblad" : getQuickWatermarkStyle(appCtx))
                    : "off";
            final String[][] items = new String[][] {
                    {"off", "Off", "No frame"},
                    {"hasselblad", "Hasselblad", "White border"},
                    {"master", "Master", "Dark frame"},
                    {"film", "Film", "Corner tag"}
            };

            for (int i = 0; i < items.length; i++) {
                final String code = items[i][0];
                final String name = items[i][1];
                final String sub = items[i][2];
                boolean sel = code.equalsIgnoreCase(curStyle);

                LinearLayout card = new LinearLayout(ctx);
                card.setOrientation(LinearLayout.VERTICAL);
                card.setGravity(Gravity.CENTER);
                card.setPadding(Math.round(6f * d), Math.round(12f * d), Math.round(6f * d), Math.round(12f * d));
                card.setContentDescription("Watermark " + name);

                GradientDrawable cBg = new GradientDrawable();
                cBg.setShape(GradientDrawable.RECTANGLE);
                cBg.setCornerRadius(16f * d);
                if (sel) {
                    cBg.setColor(0x45FF9E2C);
                    cBg.setStroke(Math.max(2, Math.round(1.5f * d)), 0xEEFFB85C);
                } else {
                    cBg.setColor(0x22FFFFFF);
                    cBg.setStroke(Math.max(1, Math.round(0.8f * d)), 0x44FFFFFF);
                }
                card.setBackground(cBg);

                TextView nTv = new TextView(ctx);
                nTv.setText(name);
                nTv.setGravity(Gravity.CENTER);
                nTv.setSingleLine(true);
                nTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
                nTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
                nTv.setTextColor(sel ? 0xFFFFD8A3 : Color.WHITE);
                card.addView(nTv);

                TextView sTv = new TextView(ctx);
                sTv.setText(sub);
                sTv.setGravity(Gravity.CENTER);
                sTv.setSingleLine(true);
                sTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f);
                sTv.setTextColor(sel ? 0xE0FFD8A3 : 0xAAFFFFFF);
                LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                sLp.topMargin = Math.round(3f * d);
                card.addView(sTv, sLp);

                card.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        syncWatermarkDataManager(appCtx, code);
                        v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                        if (onStyleChanged != null) onStyleChanged.run();
                        decor.removeView(scrim);
                    }
                });

                LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                int gap = Math.round(4f * d);
                cLp.setMargins(gap, 0, gap, 0);
                row.addView(card, cLp);
            }
            sheet.addView(row, rLp);

            FrameLayout.LayoutParams fLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            int sideM = Math.round(14f * d);
            fLp.setMargins(sideM, 0, sideM, Math.round(170f * d));
            scrim.addView(sheet, fLp);
            decor.addView(scrim, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            Log.i(TAG, "showInlineWatermarkMenu: displayed inline COUI Watermark switcher (cur=" + curStyle + ")");
        } catch (Throwable t) {
            Log.w(TAG, "showInlineWatermarkMenu err: " + t);
        }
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
                                       View tileRoot, float density, int fps) {
        boolean hi = (fps >= 60);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        if (hi) {
            // Active 60fps: warm luminous Hasselblad/COUI Liquid Glass ring
            bg.setColor(0x45FF9E2C);
            bg.setStroke(Math.max(2, Math.round(1.4f * density)), 0xDDFFB85C);
            numTv.setText("60");
            numTv.setTextColor(0xFFFFD8A3);
            unitTv.setText("FPS");
            unitTv.setTextColor(0xE6FFD8A3);
        } else {
            // Balanced 30fps: native neutral frosted COUI Liquid Glass circle matching sibling tiles
            bg.setColor(0x28FFFFFF);
            bg.setStroke(Math.max(1, Math.round(1.0f * density)), 0x5EFFFFFF);
            numTv.setText("30");
            numTv.setTextColor(Color.WHITE);
            unitTv.setText("FPS");
            unitTv.setTextColor(0xCCFFFFFF);
        }
        circle.setBackground(bg);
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
                    watermarkTile = buildDrawerFeatureTile(ctx, d, circleSz, circleTopM, sample, sampleTv,
                            "watermark", "Watermark", ARR_WATERMARK_ICONS, 0, "WM",
                            isAnyWatermarkActive(appCtx), new Runnable() {
                                @Override
                                public void run() {
                                    long now = SystemClock.uptimeMillis();
                                    if (now - lastMs[0] < 160L) return;
                                    lastMs[0] = now;
                                    tRef[0].performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                                    showInlineWatermarkMenu(grid, new Runnable() {
                                        @Override
                                        public void run() {
                                            boolean active = isAnyWatermarkActive(appCtx);
                                            styleFeatureCircle(cRef[0], iRef[0], bRef[0], tRef[0], ctx, d,
                                                    "Watermark", ARR_WATERMARK_ICONS, 0, "WM", active);
                                        }
                                    });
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
            styleFpsCircle(circle, numTv, unitTv, tile, d, curFps);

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
                    styleFpsCircle(circle, numTv, unitTv, tile, d, nextFps);
                    labelTv.setSelected(true);
                    tile.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    apply120HzWindow(grid);
                    Log.i(TAG, "Viewfinder FPS drawer toggle tapped -> " + nextFps + "fps");
                }
            };

            // Assemble final ordered GridLayout matching OPPO Find X9/X10 00:06 exact layout:
            // Row 0: Aspect ratio | Soft light | Action mode | Macro shot
            // Row 1: Auto HDR     | Timer      | Interval shooting | Watermark
            // Row 2: Settings     | Viewfinder FPS
            java.util.ArrayList<View> ordered = new java.util.ArrayList<View>(baseCount + 6);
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
            } else {
                ordered.addAll(nativeViews);
                ordered.add(tile);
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
            Log.i(TAG, "ensureViewfinderFpsTile: populated " + ordered.size() + " drawer tiles ("
                    + totalRows + " rows x " + cols + " cols, photoSuite=" + hasAspectRatio
                    + ", fps=" + curFps + "fps)");
        } catch (Throwable t) {
            Log.w(TAG, "ensureViewfinderFpsTile err: " + t);
        }
    }
}
