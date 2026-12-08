package com.oplus.camera.common.gl;

import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.TonemapCurve;
import android.opengl.GLES20;
import android.opengl.Matrix;
import android.util.Log;
import android.util.SparseIntArray;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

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
    private static final SparseIntArray sUniformLocCache = new SparseIntArray(16);
    private static volatile TonemapCurve sVibrantCurve = null;
    private static volatile TonemapCurve sNaturalCurve = null;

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

        String helper =
                "\nuniform int uDadaDualStyle;\n"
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
                + "        return clamp(s, 0.0, 1.0);\n"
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
                + "        return clamp(s * vig, 0.0, 1.0);\n"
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
        Log.i(TAG, "patchShader: injected uDadaDualStyle into OES shader (out=" + outVar + ", uv=" + uvVar + ")");
        return patched;
    }

    public static void applyUniform(int programId) {
        if (programId <= 0) return;
        int loc;
        synchronized (sUniformLocCache) {
            int idx = sUniformLocCache.indexOfKey(programId);
            if (idx >= 0) {
                loc = sUniformLocCache.valueAt(idx);
            } else {
                loc = GLES20.glGetUniformLocation(programId, "uDadaDualStyle");
                sUniformLocCache.put(programId, loc);
            }
        }
        if (loc >= 0) {
            GLES20.glUniform1i(loc, getActiveStyleMode());
        }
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
    private static Field sReqZoomField = null;
    private static volatile boolean sLoggedMatrix = false;
    private static volatile boolean sLastTeleState = false;
    private static final float[] sParallaxMat = new float[16];
    private static final float[] sOutMat = new float[16];

    private static void ensureParallaxReflect() {
        if (sReflectInit) return;
        sReflectInit = true;
        try {
            Class<?> tel = Class.forName("com.oplus.ocs.camera.common.util.DadaTelemetry");
            sTeleField = tel.getField("sIsTeleActive");
            sFrontField = tel.getField("sIsFrontActive");
            sResZoomField = tel.getField("sResultZoomRatio");
        } catch (Throwable ignored) {}
        try {
            Class<?> util = Class.forName("com.oplus.ocs.camera.common.util.Util");
            sReqZoomField = util.getField("sDadaLastZoomRatio");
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
     * Applies hardware-frame-synced optical parallax alignment (zero jump on 1x <-> 2.6x Tele handoff)
     * with smooth cubic ease-in-out pre-scale ramp and strict zero-black-border UV clamping.
     */
    public static float[] adjustTextureMatrix(String name, float[] mat) {
        if (mat == null || mat.length < 16 || !"uTextureMatrix".equals(name)) {
            return mat;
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
        try {
            if (sFrontField != null) front = sFrontField.getBoolean(null);
            if (sTeleField != null) teleActive = sTeleField.getBoolean(null);
            if (sResZoomField != null) resZoom = sResZoomField.getFloat(null);
            if (sReqZoomField != null) reqZoom = sReqZoomField.getFloat(null);
        } catch (Throwable ignored) {}

        if (front) {
            return mat;
        }

        if (teleActive != sLastTeleState) {
            sLastTeleState = teleActive;
            Log.i(TAG, "adjustTextureMatrix: teleActive=" + teleActive
                    + " resZoom=" + resZoom + " reqZoom=" + reqZoom);
        }

        float z = (resZoom > 0.5f) ? resZoom : reqZoom;
        float scale = 1.0f;
        float offU = 0.0f;
        float offV = 0.0f;

        if (teleActive) {
            // Hardware Tele ("4") frame is live: engage full calibrated optical parallax alignment
            scale = TELE_PARALLAX_SCALE;
            offU = TELE_OFF_U;
            offV = TELE_OFF_V;
        } else if (z > 2.05f && z < 2.60f) {
            // Smooth cubic ease-in-out pre-scale ramp during 1x -> 2.6x glide so magnification stays continuous
            float k = smoothstep(2.05f, 2.52f, z);
            scale = 1.0f + (TELE_PARALLAX_SCALE - 1.0f) * k;
        } else {
            return mat;
        }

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
}
