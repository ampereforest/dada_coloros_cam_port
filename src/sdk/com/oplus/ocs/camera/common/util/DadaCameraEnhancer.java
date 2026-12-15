package com.oplus.ocs.camera.common.util;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.graphics.YuvImage;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.ColorSpaceTransform;
import android.hardware.camera2.params.RggbChannelVector;
import android.hardware.camera2.params.TonemapCurve;
import android.media.ExifInterface;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.util.Log;
import android.util.Pair;
import android.util.Range;
import android.util.Size;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * dada v12 SDK Enhancer (com.oplus.camera.unit.sdk.jar):
 *  1. Universal Zero-Haze Hardware ISP TonemapCurve in CaptureRequestBuilderProxy.build():
 *     eliminates CamX opMode=0 milky/foggy veil across ALL 30fps & 60fps video modes
 *     (720p60, 1080p60, 4K60, rear & front) while sustaining locked 60.0 FPS and preserving
 *     DadaPreviewStyle's custom Vibrant/Natural curves when already set.
 *  2. True Hardware 50MP (8192x6144) Capture Pipeline for HASSELBLAD HI-RES & PRO 50MP:
 *     - SurfacePool.createImageReader(): upgrades >=8000px YUV(35) -> native JPEG(256) ImageReader
 *     - CaptureRequestBuilderProxy.build(): sets SENSOR_PIXEL_MODE=MAXIMUM_RESOLUTION(1),
 *       EDGE_MODE=HIGH_QUALITY(2), NOISE_REDUCTION_MODE=HIGH_QUALITY(2),
 *       COLOR_CORRECTION_ABERRATION_MODE=HIGH_QUALITY(2), JPEG_QUALITY=97, crisp TonemapCurve
 *     - ConsumerImpl.lambda$pictureProcess$39(): intercepts full 8192x6144 hardware JPEG,
 *       dispatches to memory-safe DadaJpegSaver.save() asynchronously, and cleanly bypasses APS.
 */
public final class DadaCameraEnhancer {
    private static final String TAG = "DadaCameraEnhancer";
    private static final int HI_RES_MIN_WIDTH = 8000;

    private static volatile boolean sActive50MP = false;
    private static volatile int sActiveRawMode = 0; // 0=JPG, 1=RAW, 2=URAW/RAW_MAX
    private static volatile Object sLastPreviewResult = null;

    /**
     * Hooked into BaseMode.selectTakePicturePreviewResult():
     * Caches every non-null CameraPreviewCallbackAdapter$PreviewResult and restores it when
     * mid-session ModeManager.reconfigureSession() (MASTER RAW/RAW+/50MP toggle) clears
     * BaseMode.mPreviewResult before APS posts a new decision.
     */
    public static Object ensurePreviewResult(Object cur) {
        if (cur != null) {
            sLastPreviewResult = cur;
            return cur;
        }
        Object cached = sLastPreviewResult;
        if (cached != null) {
            Log.i(TAG, "ensurePreviewResult: restored cached PreviewResult after session reconfigure");
        }
        return cached;
    }
    public static volatile boolean sIsNightMode = false;
    public static volatile boolean sIsVideoMode = false;
    private static volatile boolean sIsProMode = false;
    private static volatile boolean sActive4kSlowMo = false;
    private static volatile int sTargetSlowMoFps = 0;
    private static volatile TonemapCurve sCrispVideoCurve = null;
    private static volatile TonemapCurve sCrisp60fpsCurve = null;
    private static volatile TonemapCurve sTeleVideoCurve = null;
    private static volatile TonemapCurve sTeleVideoCurveDim = null;
    private static volatile int sLastTeleVideoAe = 0;
    private static volatile int sLastUwVideoAe = 0;
    private static volatile boolean sWasTeleVideo = false;
    private static volatile String sLastVideoSig = "";
    private static volatile TonemapCurve sNightCurve = null;
    private static volatile TonemapCurve sStillToneCurve = null;
    private static final double STILL_LIFT_GAMMA = 0.95;
    private static volatile boolean sLogged60fps = false;
    private static volatile int sCurrentAeTier = 0; // 0=bright/desk-lamp(0), 1=indoor(+3), 2=dim(+4), 3=very-dim(+5)
    private static volatile int sLastAppliedAe = 0;
    private static volatile double sLastSceneEv100 = 6.0;
    private static volatile int sActiveUserEv = 0; // live user EV offset steps from global EV slider / touch EV (-12..+12)
    private static final WeakHashMap<CaptureRequest.Builder, Integer> sBuilderUserEv = new WeakHashMap<>();
    private static volatile String sLastPhotoSig = "";
    private static final String PREF_FILE = "dada_cam_prefs";
    private static final String PREF_VF_FPS = "viewfinder_fps";
    private static final String PREF_AUTO_HDR = "dada_auto_hdr";
    private static final String PREF_ACTION_MODE = "dada_action_mode";
    private static final String PREF_MACRO_MODE = "dada_macro_mode";
    private static volatile int sViewfinderFpsMode = 30; // 30 or 60 (Camera2 preview stream ONLY; UI stays 120 Hz!)
    private static volatile boolean sFpsPrefLoaded = false;
    public static volatile boolean sAutoHdrEnabled = true;
    public static volatile boolean sActionModeEnabled = false;
    public static volatile boolean sMacroModeEnabled = false;
    private static volatile float sPreMacroZoom = 1.0f;
    private static final Range<Integer> PHOTO_FPS_30 = new Range<Integer>(Integer.valueOf(14), Integer.valueOf(30));
    private static final Range<Integer> PHOTO_FPS_MACRO = new Range<Integer>(Integer.valueOf(25), Integer.valueOf(30));
    private static final Range<Integer> PHOTO_FPS_ADAPT_60 = new Range<Integer>(Integer.valueOf(14), Integer.valueOf(60));
    private static final Range<Integer> PHOTO_FPS_60 = new Range<Integer>(Integer.valueOf(60), Integer.valueOf(60));
    private static volatile WeakReference<Object> sActiveCamRef = null;
    private static volatile WeakReference<Handler> sActiveHandlerRef = null;
    private static volatile WeakReference<Object> sActiveProducerRef = null;

    public static void recordProducer(Object producer) {
        if (producer != null) {
            sActiveProducerRef = new WeakReference<Object>(producer);
        }
    }
    private static final ExecutorService sSaveExec = Executors.newSingleThreadExecutor();
    private static volatile Method sIspBeginBurst = null;
    private static volatile Method sIspOnBurstImage = null;
    private static volatile Method sIspIsBusy = null;
    private static volatile boolean sIspLoadAttempted = false;

    // Phase A Macro Hand-Tremor Anti-Shake: zero-idle-cost Gyroscope-gated sharp-frame shutter trigger.
    // Registered ONLY while Macro shot is ON in foreground; unregistered immediately on OFF / mode exit!
    // Hard ceiling <= 65 ms and ALWAYS falls through to capture (NEVER refuses/drops shutter on shake!).
    private static volatile SensorManager sGyroMgr = null;
    private static volatile SensorEventListener sGyroListener = null;
    private static volatile boolean sGyroActive = false;
    private static volatile float sGyroOmegaRadS = 0.0f;
    private static volatile long sGyroLastTsMs = 0L;
    private static final float MACRO_TREMOR_GATE_RAD_S = 0.14f;
    private static final long MACRO_TREMOR_MAX_WAIT_MS = 65L;

    private static Context getAppContext() {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object app = at.getMethod("currentApplication").invoke(null);
            if (app instanceof Context) return (Context) app;
        } catch (Throwable ignored) {}
        return null;
    }

    private static void ensureIspEngineLoaded(Context ctx) {
        if (sIspLoadAttempted || ctx == null) return;
        synchronized (DadaCameraEnhancer.class) {
            if (sIspLoadAttempted) return;
            sIspLoadAttempted = true;
            try {
                Class<?> cls = Class.forName("com.oplus.camera.util.DadaIspEngine", true, ctx.getClassLoader());
                sIspBeginBurst = cls.getMethod("beginBurst",
                        Context.class, int.class, int.class, float.class, int.class, boolean.class);
                sIspOnBurstImage = cls.getMethod("onBurstImage", Context.class, Image.class);
                sIspIsBusy = cls.getMethod("isBusyForNewBurst");
                Log.i(TAG, "ensureIspEngineLoaded: linked DadaIspEngine multi-frame computational ISP");
            } catch (Throwable t) {
                Log.w(TAG, "ensureIspEngineLoaded: unavailable, falling back to single-frame", t);
            }
        }
    }

    private static boolean isIspEngineBusy() {
        Method m = sIspIsBusy;
        if (m == null) return false;
        try {
            Object v = m.invoke(null);
            return (v instanceof Boolean) && ((Boolean) v).booleanValue();
        } catch (Throwable ignored) {}
        return false;
    }

    private static volatile boolean sLoggedPreviewEis = false;

    /**
     * Section 6C: Unlock 30.0x photo/master zoom on Xiaomi 15 rear SAT/main/wide while keeping
     * Front (1.0x), Portrait (2.6x), Night, 50MP, and Video (10.0x) strictly untouched.
     */
    public static float adjustMaxZoomValue(String cameraType, float orig) {
        if (cameraType == null || sIsVideoMode || sIsNightMode || sActive50MP) return orig;
        if (cameraType.contains("front") || cameraType.contains("portrait")) return orig;
        if (orig >= 9.5f && orig < 30.0f) {
            return 30.0f;
        }
        return orig;
    }

    /**
     * Section 6C: Clamp hardware CaptureRequest.CONTROL_ZOOM_RATIO to Xiaomi 15 Camera 0's
     * native [0.6, 10.0] HAL limit while Util.sDadaLastZoomRatio carries the true 0.6..30.0x target.
     */
    public static float clampHalZoomRatio(float z) {
        if (z < 0.6f) return 0.6f;
        if (z > 10.0f) return 10.0f;
        return z;
    }

    public static boolean isMultiFrameBurstCandidate() {
        boolean isMasterRaw = (sIsProMode || readIsMasterModeActive()) && sActiveRawMode > 0;
        return !sActive50MP && !sIsNightMode && !sIsVideoMode && !isMasterRaw
                && !sActionModeEnabled && !DadaTelemetry.sIsFrontActive;
    }

    /**
     * Hooked into Camera2Impl.takePicture() right before captureBurst() / mPictureRequests assignment.
     * Expands single-frame rear 12MP Photo/Master-JPG STILL_CAPTURE into a 4-frame (daylight) or 8-frame (indoor/dim)
     * aligned YUV_420_888 burst for libdada_isp.so HDR+ DCT Wiener temporal merge + Guided Clarity + AI restoration.
     */
    public static List<CaptureRequest> expandBurstRequests(List<CaptureRequest> orig, Object requestTag) {
        if (orig == null || orig.size() != 1 || !isMultiFrameBurstCandidate()) {
            return orig;
        }
        try {
            CaptureRequest req = orig.get(0);
            if (req == null) return orig;
            Integer intent = req.get(CaptureRequest.CONTROL_CAPTURE_INTENT);
            if (intent == null || intent.intValue() != CaptureRequest.CONTROL_CAPTURE_INTENT_STILL_CAPTURE) {
                return orig;
            }
            // Keep single-frame on Master manual long exposures (> 1/10s) so tripod shots don't multiply shutter time x8
            if (sIsProMode || readIsMasterModeActive()) {
                Integer aeMode = req.get(CaptureRequest.CONTROL_AE_MODE);
                Long manExp = req.get(CaptureRequest.SENSOR_EXPOSURE_TIME);
                if (aeMode != null && aeMode.intValue() == CaptureRequest.CONTROL_AE_MODE_OFF
                        && manExp != null && manExp.longValue() > 100_000_000L) {
                    Log.i(TAG, "expandBurstRequests[V97-ISP]: Master manual long shutter (" + (manExp / 1_000_000L) + "ms) -> single-frame");
                    return orig;
                }
            }
            Context ctx = getAppContext();
            if (ctx == null) return orig;
            ensureIspEngineLoaded(ctx);
            Method beginM = sIspBeginBurst;
            if (beginM == null) return orig;

            int iso = Math.max(50, DadaTelemetry.sLastIso);
            float ev100 = (float) sLastSceneEv100;
            // Daylight (EV>=7.5 & ISO<=200): crisp 4-frame burst; indoor/medium/dim: full 8-frame burst (~73ms photon integration!)
            int n = (ev100 >= 7.5f && iso <= 200) ? 4 : 8;
            Integer jOrient = req.get(CaptureRequest.JPEG_ORIENTATION);
            // YUV_420_888 requests often carry JPEG_ORIENTATION=0 while ThumbnailHelper carries real portrait=90;
            // pass -1 unless explicitly non-zero so DadaIspEngine takes exact ThumbnailHelper orientation (fallback 90).
            int orient = (jOrient != null && jOrient.intValue() > 0) ? jOrient.intValue() : -1;
            Object armedObj = beginM.invoke(null, ctx, Integer.valueOf(n), Integer.valueOf(iso),
                    Float.valueOf(ev100), Integer.valueOf(orient), Boolean.valueOf(sMacroModeEnabled));
            if (!(armedObj instanceof Boolean) || !((Boolean) armedObj).booleanValue()) {
                return orig;
            }
            ArrayList<CaptureRequest> burst = new ArrayList<CaptureRequest>(n);
            for (int i = 0; i < n; i++) {
                burst.add(req);
            }
            Log.i(TAG, "expandBurstRequests[V97-ISP]: expanded 1 -> " + n
                    + " frames (iso=" + iso + " ev100=" + String.format(java.util.Locale.US, "%.1f", ev100)
                    + " orient=" + orient + " macro=" + sMacroModeEnabled + ")");
            return burst;
        } catch (Throwable t) {
            Log.w(TAG, "expandBurstRequests err: " + t);
            return orig;
        }
    }

    private static void ensureFpsPrefLoaded() {
        if (sFpsPrefLoaded) return;
        Context ctx = getAppContext();
        if (ctx == null) return;
        sFpsPrefLoaded = true;
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE);
            int saved = sp.getInt(PREF_VF_FPS, 30);
            sViewfinderFpsMode = (saved == 60) ? 60 : 30;
            sAutoHdrEnabled = sp.getBoolean(PREF_AUTO_HDR, true);
            sActionModeEnabled = sp.getBoolean(PREF_ACTION_MODE, false);
            sMacroModeEnabled = false; // always start Photo with Macro OFF (never stuck at 2.6x on relaunch)
            Log.i(TAG, "ensureFpsPrefLoaded: viewfinder_fps=" + sViewfinderFpsMode
                    + " autoHdr=" + sAutoHdrEnabled + " actionMode=" + sActionModeEnabled);
        } catch (Throwable ignored) {}
    }

    public static int getViewfinderFpsMode() {
        ensureFpsPrefLoaded();
        return sViewfinderFpsMode;
    }

    public static void setViewfinderFpsMode(int fps) {
        int clamped = (fps >= 60) ? 60 : 30;
        sViewfinderFpsMode = clamped;
        sFpsPrefLoaded = true;
        sLastPhotoSig = "";
        Context ctx = getAppContext();
        if (ctx != null) {
            try {
                ctx.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
                        .edit().putInt(PREF_VF_FPS, clamped).apply();
            } catch (Throwable ignored) {}
        }
        Log.i(TAG, "setViewfinderFpsMode: switched Camera2 preview target -> " + clamped + "fps (UI stays 120Hz)");
        refreshActivePreview();
        if (clamped >= 60) {
            // Single one-shot post-settle refresh (380ms) so CamX's settled 60fps ISO/PRB locks exact EV tier once (zero loops!)
            WeakReference<Handler> hr = sActiveHandlerRef;
            Handler h = (hr != null) ? hr.get() : null;
            if (h != null) {
                h.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        if (sViewfinderFpsMode >= 60) {
                            sLastPhotoSig = "";
                            refreshActivePreview();
                        }
                    }
                }, 380L);
            }
        }
    }

    public static boolean getAutoHdrEnabled() {
        ensureFpsPrefLoaded();
        return sAutoHdrEnabled;
    }

    public static void setAutoHdrEnabled(boolean enabled) {
        sAutoHdrEnabled = enabled;
        sFpsPrefLoaded = true;
        sLastPhotoSig = "";
        Context ctx = getAppContext();
        if (ctx != null) {
            try {
                ctx.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
                        .edit().putBoolean(PREF_AUTO_HDR, enabled).apply();
            } catch (Throwable ignored) {}
        }
        Log.i(TAG, "setAutoHdrEnabled: AutoHDR -> " + (enabled ? "ON" : "OFF"));
        refreshActivePreview();
    }

    public static boolean getActionModeEnabled() {
        ensureFpsPrefLoaded();
        return sActionModeEnabled;
    }

    public static void setActionModeEnabled(boolean enabled) {
        sActionModeEnabled = enabled;
        sFpsPrefLoaded = true;
        sLastPhotoSig = "";
        Context ctx = getAppContext();
        if (ctx != null) {
            try {
                ctx.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
                        .edit().putBoolean(PREF_ACTION_MODE, enabled).apply();
            } catch (Throwable ignored) {}
        }
        Log.i(TAG, "setActionModeEnabled: ActionMode(fast-shutter sports) -> " + (enabled ? "ON" : "OFF"));
        refreshActivePreview();
    }

    public static boolean getMacroModeEnabled() {
        return sMacroModeEnabled;
    }

    private static synchronized void setMacroGyroActive(boolean enable) {
        if (enable == sGyroActive) return;
        try {
            if (enable) {
                Context ctx = getAppContext();
                if (ctx == null) return;
                SensorManager sm = (SensorManager) ctx.getSystemService(Context.SENSOR_SERVICE);
                if (sm == null) return;
                Sensor gyro = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE);
                if (gyro == null) return;
                SensorEventListener l = new SensorEventListener() {
                    @Override
                    public void onSensorChanged(SensorEvent event) {
                        if (event == null || event.values == null || event.values.length < 3) return;
                        float x = event.values[0], y = event.values[1], z = event.values[2];
                        float omega = (float) Math.sqrt(x * x + y * y + z * z);
                        sGyroOmegaRadS = 0.55f * omega + 0.45f * sGyroOmegaRadS;
                        sGyroLastTsMs = android.os.SystemClock.uptimeMillis();
                    }
                    @Override
                    public void onAccuracyChanged(Sensor sensor, int accuracy) {}
                };
                if (sm.registerListener(l, gyro, SensorManager.SENSOR_DELAY_GAME)) {
                    sGyroMgr = sm;
                    sGyroListener = l;
                    sGyroActive = true;
                    sGyroOmegaRadS = 0.0f;
                    sGyroLastTsMs = android.os.SystemClock.uptimeMillis();
                    Log.i(TAG, "MacroStabilizer[PhaseA]: Gyroscope registered (active ONLY while Macro ON)");
                }
            } else {
                SensorManager sm = sGyroMgr;
                SensorEventListener l = sGyroListener;
                if (sm != null && l != null) {
                    sm.unregisterListener(l);
                }
                sGyroMgr = null;
                sGyroListener = null;
                sGyroActive = false;
                sGyroOmegaRadS = 0.0f;
                Log.i(TAG, "MacroStabilizer[PhaseA]: Gyroscope unregistered (0% idle cost)");
            }
        } catch (Throwable t) {
            Log.w(TAG, "setMacroGyroActive err: " + t);
            sGyroActive = false;
        }
    }

    private static void waitForMacroSharpWindow() {
        if (!sMacroModeEnabled || !sGyroActive) return;
        long t0 = android.os.SystemClock.uptimeMillis();
        if (t0 - sGyroLastTsMs > 500L) return; // stale sensor, don't stall
        float initOmega = sGyroOmegaRadS;
        float bestOmega = initOmega;
        long waited = 0L;
        while (waited < MACRO_TREMOR_MAX_WAIT_MS && sGyroOmegaRadS >= MACRO_TREMOR_GATE_RAD_S) {
            try {
                Thread.sleep(10L);
            } catch (InterruptedException ignored) {
                break;
            }
            waited = android.os.SystemClock.uptimeMillis() - t0;
            if (sGyroOmegaRadS < bestOmega) bestOmega = sGyroOmegaRadS;
        }
        Log.i(TAG, "MacroStabilizer[PhaseA]: OIS=ON MFNR=1 initOmega="
                + String.format(java.util.Locale.US, "%.3f", initOmega)
                + " fireOmega=" + String.format(java.util.Locale.US, "%.3f", sGyroOmegaRadS)
                + " rad/s waited=" + waited + "ms");
    }

    private static void applyZoomOnActiveCam(final float zoomRatio) {
        WeakReference<Object> cr = sActiveCamRef;
        final Object cam = (cr != null) ? cr.get() : null;
        if (cam == null) return;
        WeakReference<Handler> hr = sActiveHandlerRef;
        final Handler h = (hr != null) ? hr.get() : null;
        Runnable r = new Runnable() {
            @Override
            public void run() {
                try {
                    Method m = cam.getClass().getMethod("dadaApplyAnimatedZoom", float.class, Handler.class);
                    m.invoke(cam, Float.valueOf(zoomRatio), h);
                } catch (Throwable t) {
                    Log.w(TAG, "applyZoomOnActiveCam(" + zoomRatio + ") err: " + t);
                }
            }
        };
        if (h != null) h.post(r);
        else r.run();
    }

    public static void setMacroModeEnabled(boolean enabled) {
        if (enabled == sMacroModeEnabled) return;
        sMacroModeEnabled = enabled;
        sLastPhotoSig = "";
        if (enabled) {
            float curZ = DadaTelemetry.sResultZoomRatio;
            sPreMacroZoom = (curZ >= 0.6f && curZ < 2.5f) ? curZ : 1.0f;
            setMacroGyroActive(true);
            // Switch to Xiaomi 15's 60mm Floating-Lens Telephoto Macro (2.6x, phys=4, 10cm close-focus)
            if (curZ < 2.55f) {
                applyZoomOnActiveCam(2.6f);
            }
            Log.i(TAG, "setMacroModeEnabled: ON -> 60mm Floating Telephoto Macro (2.6x) + HW OIS + MFNR + PhaseA Gyro Gate");
        } else {
            setMacroGyroActive(false);
            if (DadaTelemetry.sResultZoomRatio >= 2.50f && sPreMacroZoom < 2.50f) {
                applyZoomOnActiveCam(sPreMacroZoom);
            }
            Log.i(TAG, "setMacroModeEnabled: OFF -> restored zoom=" + sPreMacroZoom + "x (Gyro unregistered)");
        }
        refreshActivePreview();
    }

    public static void recordActiveCamera(Object cam2Impl, Handler cbHandler) {
        if (cam2Impl != null) {
            sActiveCamRef = new WeakReference<Object>(cam2Impl);
        }
        if (cbHandler != null) {
            sActiveHandlerRef = new WeakReference<Handler>(cbHandler);
        }
    }

    public static void refreshActivePreview() {
        WeakReference<Object> cr = sActiveCamRef;
        final Object cam = (cr != null) ? cr.get() : null;
        if (cam == null) return;
        WeakReference<Handler> hr = sActiveHandlerRef;
        final Handler h = (hr != null) ? hr.get() : null;
        Runnable r = new Runnable() {
            @Override
            public void run() {
                try {
                    Method m = cam.getClass().getMethod("dadaRefreshPreview", Handler.class);
                    m.invoke(cam, h);
                } catch (Throwable t) {
                    Log.w(TAG, "refreshActivePreview err: " + t);
                }
            }
        };
        if (h != null) {
            h.post(r);
        } else {
            r.run();
        }
    }

    /**
     * Hooked into CaptureRequestBuilderProxy.setParameter(Key, Object):
     * Records the user's explicit EV bias (from native Global EV slider or touch-AE slider, including 0 on reset)
     * so onBuildRequest() adds it cleanly on top of our calibrated scene AE baseline (+3/+5/+8) without
     * runaway accumulation on persistent preview builders and without adaptive AE ever overwriting user EV.
     */
    public static void onSetParameter(CaptureRequest.Builder builder, CaptureRequest.Key<?> key, Object val) {
        if (key == null) return;
        if (CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION.equals(key)) {
            int ev = (val instanceof Integer) ? ((Integer) val).intValue() : 0;
            if (ev < -24) ev = -24;
            if (ev > 24) ev = 24;
            sActiveUserEv = ev;
            if (builder != null) {
                synchronized (sBuilderUserEv) {
                    sBuilderUserEv.put(builder, Integer.valueOf(ev));
                }
            }
        }
    }

    private static int resolveUserEvSteps(CaptureRequest.Builder builder) {
        if (builder != null) {
            synchronized (sBuilderUserEv) {
                Integer rec = sBuilderUserEv.get(builder);
                if (rec != null) {
                    return rec.intValue();
                }
            }
        }
        // Never read back builder.get(CONTROL_AE_EXPOSURE_COMPENSATION) on unrecorded/cloned builders:
        // cloned builders already hold our prior finalAe (baseAe + userEv) and would double-count baseAe!
        return sActiveUserEv;
    }

    // Qualcomm Spectra CamX hardware LTM & HDR vendor CaptureRequest keys (Camera 0 static caps)
    private static final CaptureRequest.Key<Float> KEY_LTM_CONTRAST =
            new CaptureRequest.Key<Float>("org.quic.camera.ltmDynamicContrast.ltmDynamicContrastStrength", Float.class);
    private static final CaptureRequest.Key<Float> KEY_LTM_DARK_BOOST =
            new CaptureRequest.Key<Float>("org.quic.camera.ltmDynamicContrast.ltmDarkBoostStrength", Float.class);
    private static final CaptureRequest.Key<Float> KEY_LTM_BRIGHT_SUPPRESS =
            new CaptureRequest.Key<Float>("org.quic.camera.ltmDynamicContrast.ltmBrightSupressStrength", Float.class);
    private static final CaptureRequest.Key<Integer> KEY_ENABLE_AUTO_HDR =
            new CaptureRequest.Key<Integer>("org.codeaurora.qcamera3.sessionParameters.EnableAutoHDR", Integer.class);
    private static final CaptureRequest.Key<Integer> KEY_ENABLE_MFNR =
            new CaptureRequest.Key<Integer>("org.codeaurora.qcamera3.sessionParameters.enableMFNR", Integer.class);
    private static final CaptureRequest.Key<Integer> KEY_ENABLE_ISZ =
            new CaptureRequest.Key<Integer>("org.codeaurora.qcamera3.sessionParameters.EnableInsensorZoom", Integer.class);
    private static final CaptureRequest.Key<Integer> KEY_QCOM_SATURATION =
            new CaptureRequest.Key<Integer>("org.codeaurora.qcamera3.saturation.use_saturation", Integer.class);
    private static final CaptureRequest.Key<Integer> KEY_QCOM_CONTRAST =
            new CaptureRequest.Key<Integer>("org.codeaurora.qcamera3.contrast.level", Integer.class);

    private static void safeSetFloat(CaptureRequest.Builder b, CaptureRequest.Key<Float> k, float v) {
        try { b.set(k, Float.valueOf(v)); } catch (Throwable ignored) {}
    }

    private static void safeSetInt(CaptureRequest.Builder b, CaptureRequest.Key<Integer> k, int v) {
        try { b.set(k, Integer.valueOf(v)); } catch (Throwable ignored) {}
    }

    /**
     * Computes post-RAW-boost-corrected, scene-EV100-invariant AE tier with wide hysteresis
     * calibrated 1:1 against MiuiCamera (matched indoor brightness + strong bright desk-lamp highlight guard):
     *   - Bright / Desk-Lamp (sceneEv >= 5.2): tier 0 ->  0 ( 0.00 EV), LTM dark=12 / bright=82
     *   - Normal Indoor      (2.6 <= ev < 5.2): tier 1 -> +3 (+0.50 EV), LTM dark=38 / bright=72
     *   - Dim Indoor         (0.8 <= ev < 2.6): tier 2 -> +4 (+0.67 EV), LTM dark=44 / bright=64
     *   - Very Dim           (sceneEv < 0.8):   tier 3 -> +5 (+0.83 EV), LTM dark=52 / bright=56
     * Front camera stays at tier 0 (0 EV, dark=18, bright=72) to protect facial highlights.
     */
    private static int resolvePhotoAeTier() {
        if (DadaTelemetry.sIsFrontActive) {
            return 0;
        }
        if (!DadaTelemetry.sHasLiveResult) {
            return 0; // start neutral (0 EV) to prevent bright white flash on open under desk lamps
        }
        double expSec = (double) Math.max(10000L, DadaTelemetry.sLastExposureNs) / 1_000_000_000.0;
        double prbRaw = (double) Math.max(100, DadaTelemetry.sLastPostRawBoost) / 100.0;
        double effIso = (double) Math.max(50, DadaTelemetry.sLastIso) * prbRaw;
        double ap = (double) Math.max(1.2f, DadaTelemetry.sLastAperture);
        // Cancel our own applied AE bias (1/6 EV step on dada) & postRawSensitivityBoost so sceneEv100 is invariant
        double measuredEv100 = (Math.log((ap * ap) / expSec) / Math.log(2.0))
                - (Math.log(effIso / 100.0) / Math.log(2.0));
        double sceneEv100 = measuredEv100 + (sLastAppliedAe / 6.0);
        sLastSceneEv100 = sceneEv100;

        int tier = sCurrentAeTier;
        if (tier == 0) {
            if (sceneEv100 < 0.6) tier = 3;
            else if (sceneEv100 < 2.6) tier = 2;
            else if (sceneEv100 < 4.9) tier = 1;
        } else if (tier == 1) {
            if (sceneEv100 >= 5.6) tier = 0;
            else if (sceneEv100 < 0.6) tier = 3;
            else if (sceneEv100 < 2.6) tier = 2;
        } else if (tier == 2) {
            if (sceneEv100 >= 5.6) tier = 0;
            else if (sceneEv100 >= 3.2) tier = 1;
            else if (sceneEv100 < 0.6) tier = 3;
        } else {
            if (sceneEv100 >= 5.6) tier = 0;
            else if (sceneEv100 >= 3.2) tier = 1;
            else if (sceneEv100 >= 1.2) tier = 2;
        }
        sCurrentAeTier = tier;
        return tier;
    }

    private DadaCameraEnhancer() {}

    public static TonemapCurve getNightCurve() {
        TonemapCurve c = sNightCurve;
        if (c != null) return c;
        final int n = 33;
        float[] r = new float[n * 2];
        float[] g = new float[n * 2];
        float[] b = new float[n * 2];
        for (int i = 0; i < n; i++) {
            double x = (double) i / (double) (n - 1);
            double srgb = (x <= 0.0031308) ? (12.92 * x) : (1.055 * Math.pow(x, 1.0 / 2.4) - 0.055);
            // Smooth low-light shadow lift with protected highlight roll-off
            double lifted = 0.58 * Math.pow(Math.max(0.0, srgb), 0.72) + 0.42 * srgb;
            float y = (float) Math.max(0.0, Math.min(1.0, lifted));
            r[i * 2] = (float) x;
            g[i * 2] = (float) x;
            b[i * 2] = (float) x;
            r[i * 2 + 1] = y;
            g[i * 2 + 1] = y;
            b[i * 2 + 1] = y;
        }
        c = new TonemapCurve(r, g, b);
        sNightCurve = c;
        return c;
    }

    /**
     * Hooked into Camera2Impl.createNewSession():
     * 1. Tracks active Night mode cleanly from CameraSessionEntity.getApsTag().mModeName.
     * 2. Downgrades SESSION_HIGH_SPEED (1) -> SESSION_REGULAR (0) when 4K (3840x2160) is configured
     *    in Slow Motion so Xiaomi 15 CamX opens hardware-locked 4K60 without aborting.
     */
    public static int sanitizeSessionOpMode(Object sessionEntity, int opMode, Map<?, ?> outputMap) {
        String modeName = "";
        String sessionCamType = "";
        try {
            if (sessionEntity != null) {
                Object apsTag = sessionEntity.getClass().getMethod("getApsTag").invoke(sessionEntity);
                if (apsTag != null) {
                    Field f = apsTag.getClass().getField("mModeName");
                    Object mv = f.get(apsTag);
                    if (mv != null) modeName = String.valueOf(mv);
                    try {
                        Field cf = apsTag.getClass().getField("mCameraType");
                        Object cv = cf.get(apsTag);
                        if (cv != null) sessionCamType = String.valueOf(cv);
                    } catch (Throwable ignored) {}
                }
                if (sessionCamType.isEmpty()) {
                    try {
                        Object ct = sessionEntity.getClass().getMethod("getCameraType").invoke(sessionEntity);
                        if (ct != null) sessionCamType = String.valueOf(ct);
                    } catch (Throwable ignored) {}
                }
            }
        } catch (Throwable ignored) {}

        sIsNightMode = "night_mode".equals(modeName);
        sIsVideoMode = modeName.contains("video") || modeName.contains("movie");
        sIsProMode = "professional_mode".equals(modeName) || "master_mode".equals(modeName);
        if (!"photo_mode".equals(modeName) && !"common".equals(modeName) && !"common_mode".equals(modeName)) {
            if (sMacroModeEnabled) {
                sMacroModeEnabled = false;
                setMacroGyroActive(false);
            }
        }
        DadaTelemetry.clearRing();
        boolean isFrontSession = sessionCamType.contains("front");
        if (!isFrontSession && outputMap != null) {
            try {
                for (Object key : outputMap.keySet()) {
                    if (key == null) continue;
                    Object ct = key.getClass().getMethod("getCameraType").invoke(key);
                    if (ct != null && String.valueOf(ct).contains("front")) {
                        isFrontSession = true;
                        sessionCamType = String.valueOf(ct);
                        break;
                    }
                }
            } catch (Throwable ignored) {}
        }
        // CRITICAL: Sync DadaTelemetry.sIsFrontActive BEFORE sessionParameters CaptureRequest is built!
        // Prevents rear-only ISZ/OIS/FPS session params from being injected into Camera 1 (ChiX -38 crash!).
        DadaTelemetry.sIsFrontActive = isFrontSession;
        if (isFrontSession) {
            DadaTelemetry.sIsTeleActive = false;
            DadaTelemetry.sIsUwActive = false;
            DadaTelemetry.sActivePhysicalId = "1";
        }
        sCurrentAeTier = 0;
        sLastAppliedAe = 0;
        sLastTeleVideoAe = 0;
        sLastUwVideoAe = 0;
        sWasTeleVideo = false;
        sLastVideoSig = "";
        sActiveUserEv = 0;
        synchronized (sBuilderUserEv) {
            sBuilderUserEv.clear();
        }
        sLastPhotoSig = "";
        ensureFpsPrefLoaded();

        boolean has4kSurface = false;
        boolean has8000Surface = false;
        if (outputMap != null) {
            try {
                // Strip unsupported RAW10 DOL stream (format=37 / picture_dol) on front camera
                // which fails Xiaomi 15 Camera 1 CamX CreateUsecaseObject (-38)!
                java.util.Iterator<?> it = outputMap.keySet().iterator();
                while (it.hasNext()) {
                    Object key = it.next();
                    if (key == null) continue;
                    String camType = "";
                    String usage = "";
                    int kfmt = -1;
                    try {
                        Object ct = key.getClass().getMethod("getCameraType").invoke(key);
                        if (ct != null) camType = String.valueOf(ct);
                    } catch (Throwable ignored) {}
                    try {
                        Object us = key.getClass().getMethod("getSurfaceUsage").invoke(key);
                        if (us != null) usage = String.valueOf(us);
                    } catch (Throwable ignored) {}
                    try {
                        Object fo = key.getClass().getMethod("getFormat").invoke(key);
                        if (fo instanceof Integer) kfmt = ((Integer) fo).intValue();
                    } catch (Throwable ignored) {}
                    if (camType.contains("front") && (kfmt == ImageFormat.RAW10 || usage.contains("picture_dol") || usage.contains("raw10_dol"))) {
                        Log.i(TAG, "sanitizeSessionOpMode: stripped unsupported front RAW10/DOL stream camType="
                                + camType + " fmt=" + kfmt + " usage=" + usage);
                        it.remove();
                        continue;
                    }
                    try {
                        Object szObj = null;
                        try {
                            szObj = key.getClass().getMethod("getAppSurfaceSize").invoke(key);
                        } catch (Throwable ignored) {}
                        if (szObj == null) {
                            try {
                                szObj = key.getClass().getMethod("getHalSurfaceSize").invoke(key);
                            } catch (Throwable ignored) {}
                        }
                        if (szObj instanceof Size) {
                            Size sz = (Size) szObj;
                            int mx = Math.max(sz.getWidth(), sz.getHeight());
                            if (mx >= HI_RES_MIN_WIDTH) {
                                has8000Surface = true;
                            }
                            if (mx >= 3840 && mx < HI_RES_MIN_WIDTH) {
                                has4kSurface = true;
                            }
                        }
                    } catch (Throwable ignored) {}
                }
            } catch (Throwable ignored) {}
        }

        // Prevent stale 50MP MAX_RES flag from leaking when switching from HASS HI-RES -> NIGHT/PHOTO
        if (!has8000Surface) {
            sActive50MP = false;
        }

        // Resolve Slow Motion target FPS (video_120fps -> 120, video_240fps -> 240)
        int slowFps = 0;
        boolean isSlowMode = "slow_video_mode".equals(modeName) || modeName.contains("slow") || opMode == 1;
        if (isSlowMode && sessionEntity != null) {
            try {
                Object cfg = sessionEntity.getClass().getMethod("getConfig").invoke(sessionEntity);
                if (cfg != null) {
                    Object param = cfg.getClass().getMethod("getConfigureParameter").invoke(cfg);
                    if (param != null) {
                        Class<?> uck = Class.forName("com.oplus.ocs.camera.metadata.UConfigureKeys");
                        Object fpsKey = uck.getField("VIDEO_FPS").get(null);
                        Class<?> rkCls = Class.forName("com.oplus.ocs.camera.metadata.RequestKey");
                        Object fpsVal = param.getClass().getMethod("get", rkCls).invoke(param, fpsKey);
                        String fs = fpsVal != null ? String.valueOf(fpsVal) : "";
                        if ("video_240fps".equals(fs) || "240".equals(fs)) slowFps = 240;
                        else if ("video_120fps".equals(fs) || "120".equals(fs)) slowFps = 120;
                    }
                }
            } catch (Throwable ignored) {}
            if (slowFps == 0 && ("slow_video_mode".equals(modeName) || modeName.contains("slow"))) {
                slowFps = 120;
            }
        }

        if (isSlowMode && slowFps >= 120) {
            sActive4kSlowMo = true;
            sTargetSlowMoFps = 60;
            Log.i(TAG, "sanitizeSessionOpMode: Slow-Mo (" + modeName + " req=" + slowFps
                    + ", 4k=" + has4kSurface + ") -> SESSION_REGULAR(0) + locked 60fps readout (4x/8x PTS stretch)");
            return 0;
        } else {
            sActive4kSlowMo = false;
            sTargetSlowMoFps = 0;
        }
        Log.i(TAG, "sanitizeSessionOpMode[V96]: mode=" + modeName + " opMode=" + opMode
                + " night=" + sIsNightMode + " pro=" + sIsProMode + " hi50=" + sActive50MP + " slowFps=" + sTargetSlowMoFps);
        return opMode;
    }

    /**
     * Hooked into Camera2Impl.setZoomRatio() for front camera:
     * OplusCamera already maps UI 0.8x -> 1.00f (full uncropped OV32B40 wide FOV) and
     * UI 1.0x -> 1.17f (com.oplus.original.zoomRatio), so pass through clamped [1.0f, 10.0f]
     * without double-dividing by 0.8f (1:1 match with DadaPreviewStyle front optical space!).
     */
    public static float mapFrontZoomRatio(float uiZoom) {
        if (uiZoom <= 1.0f) return 1.0f;
        if (uiZoom > 10.0f) return 10.0f;
        return uiZoom;
    }

    public static TonemapCurve getCrispCurve() {
        TonemapCurve c = sCrispVideoCurve;
        if (c != null) return c;
        c = buildTonemapCurve(false);
        sCrispVideoCurve = c;
        return c;
    }

    /**
     * Still-capture tone curve: sRGB OETF (linear sensor radiance -> display encoding) raised to
     * STILL_LIFT_GAMMA. Pins f(0)=0 and f(1)=1 exactly, is monotonic, and amplifies the toe/mids
     * while compressing the shoulder, so it closes the measured gap without highlight clipping.
     */
    public static TonemapCurve getStillToneCurve() {
        TonemapCurve c = sStillToneCurve;
        if (c != null) return c;
        final int n = 33;
        float[] r = new float[n * 2];
        float[] g = new float[n * 2];
        float[] b = new float[n * 2];
        for (int i = 0; i < n; i++) {
            double x = (double) i / (double) (n - 1);
            double srgb = (x <= 0.0031308) ? (12.92 * x) : (1.055 * Math.pow(x, 1.0 / 2.4) - 0.055);
            if (srgb < 0.0) srgb = 0.0;
            if (srgb > 1.0) srgb = 1.0;
            double lifted = Math.pow(srgb, STILL_LIFT_GAMMA);
            float y = (float) Math.max(0.0, Math.min(1.0, lifted));
            r[i * 2] = (float) x;
            g[i * 2] = (float) x;
            b[i * 2] = (float) x;
            r[i * 2 + 1] = y;
            g[i * 2 + 1] = y;
            b[i * 2 + 1] = y;
        }
        c = new TonemapCurve(r, g, b);
        sStillToneCurve = c;
        return c;
    }

    public static TonemapCurve getCrisp60fpsCurve() {
        TonemapCurve c = sCrisp60fpsCurve;
        if (c != null) return c;
        c = buildTonemapCurve(true);
        sCrisp60fpsCurve = c;
        return c;
    }

    /**
     * Calibrated Tele (phys=4, s5kjn5_tele3x_i) Video hardware TonemapCurve (Resection 1):
     * 32-pt Spectra Rec.709/Video curve derived directly from live lit OplusCamera 1x & MiuiCamera 2.6x
     * hardware curves (anchors crisp blacks with zero LOG washout and zero lifted shadows), with a
     * subtle smooth per-channel neutral WB trim (r=y^1.016, g=y, b=y^0.982, pinned 0->0 and 1->1) so
     * S5KJN5 2.6x matches OVX9000 1x/2x neutral white balance with zero yellowish cast at locked 60.0 fps.
     */
    private static final float[] TELE_VID_Y = {
        0.0000f, 0.0980f, 0.1940f, 0.2850f, 0.3670f, 0.4360f, 0.4810f, 0.5240f,
        0.5590f, 0.5950f, 0.6270f, 0.6580f, 0.6860f, 0.7120f, 0.7390f, 0.7620f,
        0.7830f, 0.8040f, 0.8250f, 0.8430f, 0.8610f, 0.8790f, 0.8950f, 0.9100f,
        0.9220f, 0.9330f, 0.9440f, 0.9550f, 0.9650f, 0.9750f, 0.9860f, 1.0000f
    };

    public static TonemapCurve getTeleVideoCurve() {
        return getTeleVideoCurve(false);
    }

    public static TonemapCurve getTeleVideoCurve(boolean dimScene) {
        TonemapCurve c = dimScene ? sTeleVideoCurveDim : sTeleVideoCurve;
        if (c != null) return c;
        final int n = TELE_VID_Y.length;
        float[] r = new float[n * 2];
        float[] g = new float[n * 2];
        float[] b = new float[n * 2];
        for (int i = 0; i < n; i++) {
            float x = (float) i / (float) (n - 1);
            double yg = TELE_VID_Y[i];
            if (dimScene && yg > 0.0 && yg < 1.0) {
                // Smooth low-light midtone lift compensating missing Spectra ADRC under CONTRAST_CURVE
                // while keeping deep shadows (yg < 0.18) anchored crisp (zero LOG washout!)
                double lift = Math.pow(yg, 0.88);
                double w = Math.min(1.0, yg / 0.18);
                yg = Math.max(0.0, Math.min(1.0, yg * (1.0 - w) + lift * w));
            }
            float yr = (yg <= 0.0 || yg >= 1.0) ? (float) yg : (float) Math.max(0.0, Math.min(1.0, Math.pow(yg, 0.978)));
            float yb = (yg <= 0.0 || yg >= 1.0) ? (float) yg : (float) Math.max(0.0, Math.min(1.0, Math.pow(yg, 1.030)));
            r[i * 2] = x;
            g[i * 2] = x;
            b[i * 2] = x;
            r[i * 2 + 1] = yr;
            g[i * 2 + 1] = (float) yg;
            b[i * 2 + 1] = yb;
        }
        c = new TonemapCurve(r, g, b);
        if (dimScene) {
            sTeleVideoCurveDim = c;
        } else {
            sTeleVideoCurve = c;
        }
        return c;
    }

    private static TonemapCurve buildTonemapCurve(boolean highSpeed60) {
        final int n = 33;
        float[] r = new float[n * 2];
        float[] g = new float[n * 2];
        float[] b = new float[n * 2];
        for (int i = 0; i < n; i++) {
            double x = (double) i / (double) (n - 1);
            float y = evalCrispSrgb(x, highSpeed60);
            r[i * 2] = (float) x;
            g[i * 2] = (float) x;
            b[i * 2] = (float) x;
            r[i * 2 + 1] = y;
            g[i * 2 + 1] = y;
            b[i * 2 + 1] = y;
        }
        return new TonemapCurve(r, g, b);
    }

    /**
     * Calibrated IEC 61966-2-1 sRGB OETF + smooth Hermite S-curve.
     * - 30fps / 50MP: clean 0.20 S-curve matching flagship sRGB contrast.
     * - 60fps high-speed: strips CamX 60fps lifted black floor (+9 luma) & highlight compression (-10 luma)
     *   so 720p60/1080p60/4K60 match 30fps and MiuiCamera 60fps 1:1 at locked 60.0 FPS.
     */
    private static float evalCrispSrgb(double x, boolean highSpeed60) {
        if (x <= 0.0) return 0.0f;
        if (x >= 1.0) return 1.0f;
        double y = (x <= 0.0031308) ? (12.92 * x) : (1.055 * Math.pow(x, 1.0 / 2.4) - 0.055);
        if (highSpeed60) {
            // Anchor lifted 60fps black floor cleanly while expanding compressed highlight ceiling
            double u = (y - 0.045) / 0.915;
            if (u < 0.0) u = 0.0;
            if (u > 1.0) u = 1.0;
            u = Math.pow(u, 0.96);
            double s = u * u * (3.0 - 2.0 * u);
            y = 0.78 * u + 0.22 * s;
        } else {
            double s = y * y * (3.0 - 2.0 * y);
            y = 0.80 * y + 0.20 * s;
        }
        if (y < 0.0) y = 0.0;
        if (y > 1.0) y = 1.0;
        return (float) y;
    }

    /**
     * Hooked into HighPixelMode.getSurfaceSize(): drops OPPO-only multi-RAW streams that fail
     * Xiaomi CamX configure (status=-1) and keeps a single clean 8192x6144 capture_raw10_size_200m
     * surface which maybeCreate50MPImageReader upgrades to native hardware ImageFormat.JPEG(256).
     */
    public static List<Pair<Size, Size>> overrideHighPixelSurfaceSize(String surfaceType) {
        if (surfaceType == null) return null;
        if ("capture_raw10_size_200m".equals(surfaceType)) {
            Size s50 = new Size(8192, 6144);
            Log.i(TAG, "overrideHighPixelSurfaceSize: capture_raw10_size_200m -> 8192x6144");
            return Collections.singletonList(new Pair<Size, Size>(s50, s50));
        }
        if ("capture_raw10_fullsize".equals(surfaceType)
                || "capture_raw10_dol".equals(surfaceType)
                || "capture_raw16_cs".equals(surfaceType)
                || "raw_output".equals(surfaceType)
                || "tuning_data_raw".equals(surfaceType)
                || "capture_raw".equals(surfaceType)
                || "raw10_high_output".equals(surfaceType)
                || "raw16_output".equals(surfaceType)) {
            return Collections.emptyList();
        }
        return null;
    }

    /**
     * Hooked into ProfessionalMode.getSurfaceSize(): when PRO Extra HD (50MP) is ON
     * (HSProfessionalCapMode sets an >=8000px picture surface in SdkCameraDeviceConfig),
     * routes capture_yuv -> 8192x6144 (upgraded to JPEG by maybeCreate50MPImageReader)
     * and drops OPPO auxiliary RAW streams so CamX opens a clean 2-stream 50MP session.
     * When Extra HD is OFF, returns null so stock 12.5MP (4096x3072) sizing runs untouched.
     */
    private static ClassLoader getOplusAppClassLoader() {
        Context ctx = getAppContext();
        return (ctx != null && ctx.getClassLoader() != null)
                ? ctx.getClassLoader()
                : DadaCameraEnhancer.class.getClassLoader();
    }

    private static boolean readIsMasterModeActive() {
        try {
            ClassLoader cl = getOplusAppClassLoader();
            Class<?> cfg = Class.forName("com.oplus.camera.configure.DadaCameraConfig", true, cl);
            return cfg.getField("sIsMasterModeActive").getBoolean(null);
        } catch (Throwable ignored) {}
        return false;
    }

    private static void notifyInterceptCaptureCompleted() {
        try {
            WeakReference<Object> pr = sActiveProducerRef;
            Object prod = (pr != null) ? pr.get() : null;
            if (prod != null) {
                try {
                    prod.getClass().getMethod("setApsFinishAddFrame", boolean.class).invoke(prod, Boolean.TRUE);
                } catch (Throwable ignored) {}
                try {
                    prod.getClass().getMethod("setApsFinishProcessFrame", boolean.class).invoke(prod, Boolean.TRUE);
                } catch (Throwable ignored) {}
            }
        } catch (Throwable t) {
            Log.w(TAG, "notifyInterceptCaptureCompleted producer err: " + t);
        }
        try {
            ClassLoader cl = getOplusAppClassLoader();
            Class<?> cfg = Class.forName("com.oplus.camera.configure.DadaCameraConfig", true, cl);
            cfg.getMethod("completeActiveCapture").invoke(null);
        } catch (Throwable t) {
            Log.w(TAG, "notifyInterceptCaptureCompleted err: " + t);
        }
    }

    private static int readMasterRawMode() {
        try {
            ClassLoader cl = getOplusAppClassLoader();
            Class<?> dmCls = Class.forName("com.oplus.camera.data.DataManager", true, cl);
            Object dm = dmCls.getMethod("getInstance").invoke(null);
            if (dm != null) {
                Class<?> p9e = Class.forName("p9.e", true, cl);
                Class<?> dkCls = Class.forName("com.oplus.camera.data.DataKey", true, cl);
                Method getM = dmCls.getMethod("b", dkCls, Object.class);
                // Check pref_super_raw_control_key & pref_raw_control_key across DataKey fields
                Field fKeyName = null;
                try {
                    fKeyName = dkCls.getField("f");
                } catch (Throwable ignored) {}
                for (Field f : p9e.getDeclaredFields()) {
                    if (!dkCls.isAssignableFrom(f.getType())) continue;
                    f.setAccessible(true);
                    Object dk = f.get(null);
                    if (dk == null) continue;
                    String kStr = (fKeyName != null) ? String.valueOf(fKeyName.get(dk)) : String.valueOf(dk);
                    if (kStr.contains("pref_super_raw_control_key") || kStr.contains("pref_raw_control_key")) {
                        Object v = getM.invoke(dm, dk, "off");
                        String sv = (v != null) ? String.valueOf(v).trim().toLowerCase(java.util.Locale.US) : "off";
                        if (sv.contains("super") || sv.contains("hq_raw") || sv.contains("raw_max") || sv.contains("ultra")) {
                            return 2;
                        }
                        if ("on".equals(sv) || "raw".equals(sv)) {
                            return 1;
                        }
                    }
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "readMasterRawMode err: " + t);
        }
        return 0;
    }

    public static List<Pair<Size, Size>> overrideProSurfaceSize(Object sdkCfg, String surfaceType) {
        if (sdkCfg == null || surfaceType == null) return null;
        int rawMode = readMasterRawMode();
        sActiveRawMode = rawMode;
        boolean pro50 = false;
        try {
            Object listObj = sdkCfg.getClass().getMethod("getPictureSurfaces").invoke(sdkCfg);
            if (listObj instanceof List) {
                List<?> list = (List<?>) listObj;
                for (int i = 0; i < list.size(); i++) {
                    Object sw = list.get(i);
                    if (sw == null) continue;
                    Object szObj = sw.getClass().getMethod("getAppSurfaceSize").invoke(sw);
                    if (szObj instanceof Size && ((Size) szObj).getWidth() >= HI_RES_MIN_WIDTH) {
                        pro50 = true;
                        break;
                    }
                    Object halObj = sw.getClass().getMethod("getHalSurfaceSize").invoke(sw);
                    if (halObj instanceof Size && ((Size) halObj).getWidth() >= HI_RES_MIN_WIDTH) {
                        pro50 = true;
                        break;
                    }
                }
            }
        } catch (Throwable ignored) {}

        // Always drop OPPO-only multi-stream auxiliary RAW surfaces that cause Xiaomi CamX configure status=-1
        if ("capture_raw10_dol".equals(surfaceType)
                || "capture_raw10_3dol".equals(surfaceType)
                || "capture_raw_dol".equals(surfaceType)
                || "capture_raw_mfnr".equals(surfaceType)
                || "capture_raw16_cs".equals(surfaceType)
                || "raw12_output".equals(surfaceType)
                || "tuning_data_raw".equals(surfaceType)) {
            return Collections.emptyList();
        }

        if (rawMode > 0) {
            // Master RAW / URAW / 50MP RAW: keep ONE clean still surface (8192x6144 for 50MP RAW, 4096x3072 for 12.5MP RAW)
            if (pro50 && "capture_yuv".equals(surfaceType)) {
                Size s50 = new Size(8192, 6144);
                Log.i(TAG, "overrideProSurfaceSize: MASTER 50MP RAW(mode=" + rawMode + ") capture_yuv -> 8192x6144");
                return Collections.singletonList(new Pair<Size, Size>(s50, s50));
            }
            if ("capture_raw".equals(surfaceType) || "raw_output".equals(surfaceType)
                    || "raw16_output".equals(surfaceType) || "capture_raw10_fullsize".equals(surfaceType)) {
                Size rs = pro50 ? new Size(8192, 6144) : new Size(4096, 3072);
                Log.i(TAG, "overrideProSurfaceSize: MASTER RAW(mode=" + rawMode + ") " + surfaceType + " -> " + rs);
                return Collections.singletonList(new Pair<Size, Size>(rs, rs));
            }
            return null;
        }

        if (!pro50) {
            return null;
        }
        if ("capture_yuv".equals(surfaceType)) {
            Size s50 = new Size(8192, 6144);
            Log.i(TAG, "overrideProSurfaceSize: MASTER 50MP JPG capture_yuv -> 8192x6144");
            return Collections.singletonList(new Pair<Size, Size>(s50, s50));
        }
        if ("capture_raw10_fullsize".equals(surfaceType)
                || "raw_output".equals(surfaceType)
                || "capture_raw".equals(surfaceType)) {
            return Collections.emptyList();
        }
        return null;
    }

    /**
     * Hooked into HighPixelMode.needAddToTarget(): ensures our 8192x6144 JPEG surface
     * (surface_key_capture_full_size_200m) is ALWAYS added as target on before_take_picture.
     * Returns 1 (true), 0 (false), or -1 (fall through to stock).
     */
    public static int overrideHighPixelNeedAddTarget(String stage, Object surfaceKey) {
        if (!"before_take_picture".equals(stage) || surfaceKey == null) return -1;
        try {
            Object uObj = surfaceKey.getClass().getMethod("getUsage").invoke(surfaceKey);
            String usage = (uObj instanceof String) ? (String) uObj : "";
            if ("surface_key_capture_full_size_200m".equals(usage)) {
                Log.i(TAG, "overrideHighPixelNeedAddTarget: forcing target=true for " + usage);
                return 1;
            }
            if (usage.contains("capture_full_size") || usage.contains("picture_dol") || usage.contains("picture_cs")) {
                return 0;
            }
        } catch (Throwable ignored) {}
        return -1;
    }

    private static String getWrapperUsage(Object surfaceWrapper) {
        if (surfaceWrapper == null) return "";
        try {
            Object uObj = surfaceWrapper.getClass().getMethod("getSurfaceUsage").invoke(surfaceWrapper);
            if (uObj instanceof String && !((String) uObj).isEmpty()) {
                return (String) uObj;
            }
        } catch (Throwable ignored) {}
        try {
            Object uObj = surfaceWrapper.getClass().getMethod("getUsage").invoke(surfaceWrapper);
            if (uObj instanceof String && !((String) uObj).isEmpty()) {
                return (String) uObj;
            }
        } catch (Throwable ignored) {}
        return String.valueOf(surfaceWrapper);
    }

    private static boolean isPictureWrapper(String usage, int fmt) {
        return usage.contains("surface_key_picture")
                || usage.contains("picture")
                || usage.contains("capture_raw")
                || fmt == ImageFormat.RAW_SENSOR
                || fmt == ImageFormat.RAW10;
    }

    /**
     * Hooked into SurfacePool.createImageReader() cache hit path:
     * Ensures switching JPG <-> RAW <-> RAW+ (same 4096x3072 or 8192x6144 size, wrapper fmt=35)
     * never reuses a stale YUV/JPEG ImageReader when RAW_SENSOR(32) is requested (or vice versa).
     */
    public static boolean isCachedImageReaderCompatible(Object surfaceWrapper, ImageReader existing, Size size) {
        if (surfaceWrapper == null || existing == null || size == null) return true;
        int w = size.getWidth();
        int fmt = 0;
        try {
            Object fObj = surfaceWrapper.getClass().getMethod("getFormat").invoke(surfaceWrapper);
            if (fObj instanceof Integer) fmt = ((Integer) fObj).intValue();
        } catch (Throwable ignored) {}
        String usage = getWrapperUsage(surfaceWrapper);
        if (!isPictureWrapper(usage, fmt)) {
            return true;
        }
        boolean isProNow = sIsProMode || readIsMasterModeActive();
        int rawMode = isProNow ? readMasterRawMode() : 0;
        sActiveRawMode = rawMode;
        int curFmt = existing.getImageFormat();
        if (w >= HI_RES_MIN_WIDTH) {
            sActive50MP = true;
            int wantFmt = (isProNow && rawMode > 0) ? ImageFormat.RAW_SENSOR : ImageFormat.JPEG;
            if (curFmt != wantFmt) {
                Log.i(TAG, "isCachedImageReaderCompatible: 50MP fmt mismatch cur=" + curFmt
                        + " want=" + wantFmt + " rawMode=" + rawMode + " -> recreating ImageReader");
                return false;
            }
            return true;
        }
        if (w >= 3000) {
            sActive50MP = false;
            int wantFmt = (isProNow && rawMode > 0) ? ImageFormat.RAW_SENSOR : fmt;
            if (wantFmt > 0 && curFmt != wantFmt) {
                Log.i(TAG, "isCachedImageReaderCompatible: 12.5MP fmt mismatch cur=" + curFmt
                        + " want=" + wantFmt + " rawMode=" + rawMode + " -> recreating ImageReader");
                return false;
            }
        }
        return true;
    }

    /**
     * Hooked into SurfacePool.createImageReader(SurfaceWrapper) right before Builder / newInstance.
     * Returns a clean JPEG(256) or RAW_SENSOR(32) ImageReader for 50MP & MASTER RAW still surfaces,
     * or null to let stock SurfacePool handle all other surfaces.
     */
    public static ImageReader maybeCreate50MPImageReader(Object surfaceWrapper, Size size) {
        if (size == null) return null;
        int w = size.getWidth();
        int h = size.getHeight();
        int fmt = 0;
        try {
            Object fObj = surfaceWrapper.getClass().getMethod("getFormat").invoke(surfaceWrapper);
            if (fObj instanceof Integer) {
                fmt = ((Integer) fObj).intValue();
            }
        } catch (Throwable ignored) {}
        String usage = getWrapperUsage(surfaceWrapper);
        boolean isPic = isPictureWrapper(usage, fmt);

        boolean isProNow = sIsProMode || readIsMasterModeActive();
        int rawMode = isProNow ? readMasterRawMode() : 0;
        sActiveRawMode = rawMode;

        if (w >= HI_RES_MIN_WIDTH && (fmt == ImageFormat.RAW_SENSOR || fmt == ImageFormat.RAW10
                || fmt == ImageFormat.YUV_420_888 || fmt == ImageFormat.JPEG || fmt == 34)) {
            sActive50MP = true;
            if (isProNow && rawMode > 0 && isPic) {
                Log.i(TAG, "maybeCreate50MPImageReader: MASTER 50MP RAW(mode=" + rawMode + ") " + w + "x" + h
                        + " fmt=" + fmt + " -> ImageFormat.RAW_SENSOR(32)");
                return ImageReader.newInstance(w, h, ImageFormat.RAW_SENSOR, 2);
            }
            Log.i(TAG, "maybeCreate50MPImageReader: upgrading " + w + "x" + h + " fmt=" + fmt + " -> ImageFormat.JPEG(256)");
            return ImageReader.newInstance(w, h, ImageFormat.JPEG, 2);
        }
        if (isProNow && rawMode > 0 && w >= 3000 && w < HI_RES_MIN_WIDTH && isPic) {
            sActive50MP = false;
            Log.i(TAG, "maybeCreate50MPImageReader: MASTER 12.5MP RAW(mode=" + rawMode + ") " + w + "x" + h
                    + " fmt=" + fmt + " -> ImageFormat.RAW_SENSOR(32)");
            return ImageReader.newInstance(w, h, ImageFormat.RAW_SENSOR, 2);
        }

        // Reset 50MP flag when a standard high-res still capture surface (e.g. 4096x3072 or 3264x2448) is created
        if (w >= 3000 && w < HI_RES_MIN_WIDTH && (fmt == ImageFormat.YUV_420_888 || fmt == ImageFormat.JPEG)) {
            sActive50MP = false;
        }
        return null;
    }

    /**
     * Hooked into CaptureRequestBuilderProxy.build() right before mBuilder.build().
     */
    public static void onBuildRequest(CaptureRequest.Builder builder) {
        if (builder == null) return;
        try {
            Integer intentObj = builder.get(CaptureRequest.CONTROL_CAPTURE_INTENT);
            int intent = (intentObj != null) ? intentObj.intValue() : -1;

            // 1. Slow-Mo & 60fps detection
            Range<Integer> fpsRange = builder.get(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE);
            int targetSlowFps = sTargetSlowMoFps;
            if (targetSlowFps >= 60) {
                fpsRange = new Range<Integer>(Integer.valueOf(targetSlowFps), Integer.valueOf(targetSlowFps));
                builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fpsRange);
            } else if (sActive4kSlowMo && fpsRange != null && fpsRange.getUpper() != null && fpsRange.getUpper().intValue() >= 120) {
                fpsRange = new Range<Integer>(Integer.valueOf(60), Integer.valueOf(60));
                builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fpsRange);
            }
            boolean isVideo = (intent == CaptureRequest.CONTROL_CAPTURE_INTENT_VIDEO_RECORD
                    || intent == CaptureRequest.CONTROL_CAPTURE_INTENT_VIDEO_SNAPSHOT);
            boolean isStill = (intent == CaptureRequest.CONTROL_CAPTURE_INTENT_STILL_CAPTURE);
            // Strictly video- or slow-mo-gated so Photo 60fps viewfinder toggle keeps calibrated V96-ISP HQ + AutoHDR + MFNR + AE!
            boolean is60fps = (targetSlowFps >= 60)
                    || (isVideo && fpsRange != null && fpsRange.getUpper() != null && fpsRange.getUpper().intValue() >= 60);

            if (sIsNightMode) {
                // Genuine low-light Night pipeline: +2 base AE EV lift + additive user EV slider, HQ NR/Edge, shadow-lifting curve
                int userEv = resolveUserEvSteps(builder);
                int nightAe = Math.max(-24, Math.min(24, 2 + userEv));
                builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, Integer.valueOf(nightAe));
                sLastAppliedAe = nightAe;
                builder.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY);
                builder.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_HIGH_QUALITY);
                builder.set(CaptureRequest.TONEMAP_MODE, CaptureRequest.TONEMAP_MODE_CONTRAST_CURVE);
                builder.set(CaptureRequest.TONEMAP_CURVE, getNightCurve());
            } else if (targetSlowFps >= 120) {
                // Slow-Mo (>=120fps): keep lightweight crisp contrast curve for zero frame drops
                builder.set(CaptureRequest.TONEMAP_MODE, CaptureRequest.TONEMAP_MODE_CONTRAST_CURVE);
                builder.set(CaptureRequest.TONEMAP_CURVE, getCrisp60fpsCurve());
            } else if (isVideo || is60fps) {
                // Sprint 22 Section 3: Per-lens Spectra ISP Video tone parity at LOCKED 60.0 fps (EnableAutoHDR=0).
                // - Wide/UW (phys=2/3, 0.6x..2.4x): TONEMAP_MODE_HIGH_QUALITY + EnableAutoHDR=0 + balanced LTM.
                // - Tele (phys=4, >=2.5x): EnableAutoHDR=0 (keeps 60.0fps locked!) + calibrated Tele contrast
                //   TonemapCurve (anchors s5kjn5 lifted LOG black floor & restores crisp contrast/chroma)
                //   + +3 AE (+userEv) + Spectra LTM so 1x, 2x, and 2.6x match 1:1 in preview & recorded MP4s!
                float vidZoom = DadaTelemetry.sResultZoomRatio;
                try {
                    Class<?> uCls = Class.forName("com.oplus.ocs.camera.common.util.Util");
                    float uz = uCls.getField("sDadaLastZoomRatio").getFloat(null);
                    if (uz > 0.5f) vidZoom = Math.max(vidZoom, uz);
                } catch (Throwable ignored) {}
                boolean isTeleVideo = !DadaTelemetry.sIsFrontActive
                        && (DadaTelemetry.sIsTeleActive || vidZoom >= 2.50f);
                boolean isUwVideo = !DadaTelemetry.sIsFrontActive && !isTeleVideo
                        && (DadaTelemetry.sIsUwActive || vidZoom <= 0.72f);
                int userEv = resolveUserEvSteps(builder);
                if (DadaTelemetry.sIsFrontActive) {
                    // Front Camera 1 (OV32B40): keep stock CamX sessionParameters untouched (avoid ChiX -38!)
                    sWasTeleVideo = false;
                    sLastTeleVideoAe = 0;
                    sLastUwVideoAe = 0;
                    builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, Integer.valueOf(userEv));
                    builder.set(CaptureRequest.TONEMAP_MODE, CaptureRequest.TONEMAP_MODE_HIGH_QUALITY);
                    builder.set(CaptureRequest.TONEMAP_CURVE, null);
                } else {
                safeSetInt(builder, KEY_ENABLE_AUTO_HDR, 0);
                if (isTeleVideo) {
                    // Sprint 24 Addendum Resection 1B: Lens-invariant physical EV100 Tele (phys=4 S5KJN5) Video parity
                    // at LOCKED 60.0 fps (EnableAutoHDR=0). Matches Wide 1x/2x brightness & neutral WB 1:1 in BOTH
                    // bright/lit scenes AND dim/dark rooms (fixing -63% underexposure without LOG washout or oversaturation!).
                    sLastUwVideoAe = 0;
                    double expSec = Math.max(1e-6, DadaTelemetry.sLastExposureNs / 1.0e9);
                    double ap = Math.max(1.0, DadaTelemetry.sLastAperture);
                    int curIso = Math.max(50, DadaTelemetry.sLastIso);
                    int effIso = DadaTelemetry.sIsTeleActive ? curIso : (curIso * 2);
                    double ev100 = Math.log((ap * ap) / expSec) / Math.log(2.0)
                            - Math.log(curIso / 100.0) / Math.log(2.0);
                    if (DadaTelemetry.sIsTeleActive && sLastTeleVideoAe > 0) {
                        ev100 += (sLastTeleVideoAe / 6.0);
                    }
                    int teleBaseAe;
                    int teleSat;
                    float darkBoost;
                    boolean dimCurve;
                    if (ev100 >= 6.0) {
                        teleBaseAe = 0;
                        teleSat = 5;
                        darkBoost = 20.0f;
                        dimCurve = false;
                    } else if (ev100 >= 4.2) {
                        teleBaseAe = 1;
                        teleSat = 5;
                        darkBoost = 22.0f;
                        dimCurve = false;
                    } else if (ev100 >= 2.6) {
                        teleBaseAe = 4;
                        teleSat = 6;
                        darkBoost = 28.0f;
                        dimCurve = true;
                    } else {
                        teleBaseAe = 7;
                        teleSat = (effIso >= 6500) ? 7 : 6;
                        darkBoost = 38.0f;
                        dimCurve = true;
                    }
                    int teleAe = Math.max(-24, Math.min(24, teleBaseAe + userEv));
                    sLastTeleVideoAe = teleBaseAe;
                    builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, Integer.valueOf(teleAe));
                    builder.set(CaptureRequest.TONEMAP_MODE, CaptureRequest.TONEMAP_MODE_CONTRAST_CURVE);
                    builder.set(CaptureRequest.TONEMAP_CURVE, getTeleVideoCurve(dimCurve));
                    safeSetInt(builder, KEY_QCOM_SATURATION, teleSat);
                    safeSetInt(builder, KEY_QCOM_CONTRAST, 5);
                    safeSetFloat(builder, KEY_LTM_CONTRAST, 20.0f);
                    safeSetFloat(builder, KEY_LTM_DARK_BOOST, darkBoost);
                    safeSetFloat(builder, KEY_LTM_BRIGHT_SUPPRESS, 55.0f);

                    // One-shot post-switch settle refresh (420ms) strictly on Wide -> Tele entry (zero loops!)
                    if (!sWasTeleVideo) {
                        sWasTeleVideo = true;
                        WeakReference<Handler> hr = sActiveHandlerRef;
                        Handler h = (hr != null) ? hr.get() : null;
                        if (h != null) {
                            h.postDelayed(new Runnable() {
                                @Override
                                public void run() {
                                    if (sIsVideoMode && DadaTelemetry.sIsTeleActive) {
                                        refreshActivePreview();
                                    }
                                }
                            }, 420L);
                        }
                    }
                    String vsig = "tele=true ae=" + teleAe + " sat=" + teleSat + " dim=" + dimCurve
                            + " db=" + (int) darkBoost + " ev=" + (Math.round(ev100 * 10.0) / 10.0);
                    if (!vsig.equals(sLastVideoSig)) {
                        sLastVideoSig = vsig;
                        Log.i(TAG, "onBuildRequest[V99-VideoTone]: " + vsig + " iso=" + curIso + " fps=" + fpsRange);
                    }
                } else if (isUwVideo) {
                    // UW (phys=3 S5KJN1 f/2.2) Video 60fps parity: eliminates -44% darkening vs Wide f/1.62!
                    sWasTeleVideo = false;
                    sLastTeleVideoAe = 0;
                    double expSec = Math.max(1e-6, DadaTelemetry.sLastExposureNs / 1.0e9);
                    double ap = Math.max(1.0, DadaTelemetry.sLastAperture);
                    int curIso = Math.max(50, DadaTelemetry.sLastIso);
                    double ev100 = Math.log((ap * ap) / expSec) / Math.log(2.0)
                            - Math.log(curIso / 100.0) / Math.log(2.0);
                    if (DadaTelemetry.sIsUwActive && sLastUwVideoAe > 0) {
                        ev100 += (sLastUwVideoAe / 6.0);
                    }
                    int uwBaseAe = (ev100 < 2.6) ? 5 : ((ev100 < 4.2) ? 3 : ((ev100 < 5.8) ? 1 : 0));
                    float uwDb = (ev100 < 4.2) ? 30.0f : 22.0f;
                    int uwAe = Math.max(-24, Math.min(24, uwBaseAe + userEv));
                    sLastUwVideoAe = uwBaseAe;
                    builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, Integer.valueOf(uwAe));
                    builder.set(CaptureRequest.TONEMAP_MODE, CaptureRequest.TONEMAP_MODE_HIGH_QUALITY);
                    builder.set(CaptureRequest.TONEMAP_CURVE, null);
                    safeSetInt(builder, KEY_QCOM_SATURATION, 5);
                    safeSetInt(builder, KEY_QCOM_CONTRAST, 5);
                    safeSetFloat(builder, KEY_LTM_CONTRAST, 20.0f);
                    safeSetFloat(builder, KEY_LTM_DARK_BOOST, uwDb);
                    safeSetFloat(builder, KEY_LTM_BRIGHT_SUPPRESS, 55.0f);
                    String vsig = "uw=true ae=" + uwAe + " db=" + (int) uwDb + " ev=" + (Math.round(ev100 * 10.0) / 10.0);
                    if (!vsig.equals(sLastVideoSig)) {
                        sLastVideoSig = vsig;
                        Log.i(TAG, "onBuildRequest[V99-VideoTone]: " + vsig + " iso=" + curIso + " fps=" + fpsRange);
                    }
                } else {
                    sWasTeleVideo = false;
                    sLastTeleVideoAe = 0;
                    sLastUwVideoAe = 0;
                    builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, Integer.valueOf(userEv));
                    builder.set(CaptureRequest.TONEMAP_MODE, CaptureRequest.TONEMAP_MODE_HIGH_QUALITY);
                    builder.set(CaptureRequest.TONEMAP_CURVE, null);
                    safeSetInt(builder, KEY_QCOM_SATURATION, 5);
                    safeSetInt(builder, KEY_QCOM_CONTRAST, 5);
                    safeSetFloat(builder, KEY_LTM_CONTRAST, 20.0f);
                    safeSetFloat(builder, KEY_LTM_DARK_BOOST, 20.0f);
                    safeSetFloat(builder, KEY_LTM_BRIGHT_SUPPRESS, 55.0f);
                    String vsig = "tele=false ae=" + userEv + " tm=HQ";
                    if (!vsig.equals(sLastVideoSig)) {
                        sLastVideoSig = vsig;
                        Log.i(TAG, "onBuildRequest[V99-VideoTone]: " + vsig + " zoom=" + vidZoom + " fps=" + fpsRange);
                    }
                }
                }
            } else if (sIsProMode) {
                // PRO/Master mode: keep RAW/RAW+ pure; enable full multi-frame + AI ISP cleanly on MASTER JPG (12.5MP)
                float curZoom = DadaTelemetry.sResultZoomRatio;
                boolean isTeleStill = (isStill && !DadaTelemetry.sIsFrontActive && !sActive50MP
                        && sActiveRawMode == 0 && (DadaTelemetry.sIsTeleActive || curZoom >= 2.50f));
                if (!isTeleStill) {
                    builder.set(CaptureRequest.TONEMAP_MODE, CaptureRequest.TONEMAP_MODE_HIGH_QUALITY);
                    builder.set(CaptureRequest.TONEMAP_CURVE, null);
                    if (!DadaTelemetry.sIsFrontActive) {
                        safeSetInt(builder, KEY_ENABLE_MFNR, sActiveRawMode > 0 ? 0 : 1);
                    }
                    if (!sActive50MP && !DadaTelemetry.sIsFrontActive && sActiveRawMode == 0) {
                        safeSetInt(builder, KEY_ENABLE_ISZ, 1);
                    }
                    safeSetFloat(builder, KEY_LTM_CONTRAST, 20.0f);
                    safeSetFloat(builder, KEY_LTM_DARK_BOOST, 35.0f);
                    safeSetFloat(builder, KEY_LTM_BRIGHT_SUPPRESS, 25.0f);
                }
                if (!DadaTelemetry.sIsFrontActive && !sActive50MP && !isStill) {
                    try {
                        float reqZoomPro = curZoom;
                        try {
                            Class<?> uCls = Class.forName("com.oplus.ocs.camera.common.util.Util");
                            float uz = uCls.getField("sDadaLastZoomRatio").getFloat(null);
                            if (uz > reqZoomPro) reqZoomPro = uz;
                        } catch (Throwable ignored) {}
                        // Sprint 21: Engage PREVIEW_STABILIZATION (HIS_Preview 1.22x EIS crop) ONLY at high tele (>=5.0x)
                        // so 1x/2x <-> 2.6x optical lens switches have ZERO 250ms HIS init stall & ZERO 1.22x crop jump!
                        // Hardware LENS_OPTICAL_STABILIZATION_MODE_ON stays active across all zoom levels.
                        boolean wantPreviewEis = (reqZoomPro >= 5.00f);
                        builder.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                                Integer.valueOf(wantPreviewEis
                                        ? CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION
                                        : CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF));
                        builder.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                                Integer.valueOf(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON));
                    } catch (Throwable ignored) {}
                }
                if (isStill && sActiveRawMode == 0 && !sActive50MP) {
                    if (!isTeleStill) {
                        builder.set(CaptureRequest.SHADING_MODE, CaptureRequest.SHADING_MODE_HIGH_QUALITY);
                    }
                    if (isTeleStill) {
                        builder.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_OFF);
                        builder.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_MINIMAL);
                        Log.i(TAG, "onBuildRequest[Master-TeleClean]: stock tonemap/shading/hdr/mfnr + EDGE_OFF/NR_MIN zoom=" + curZoom);
                    } else if (isMultiFrameBurstCandidate() && !isIspEngineBusy()) {
                        builder.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_OFF);
                        builder.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_MINIMAL);
                    } else {
                        builder.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_HIGH_QUALITY);
                        builder.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY);
                    }
                    builder.set(CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE,
                            CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE_HIGH_QUALITY);
                    builder.set(CaptureRequest.JPEG_QUALITY, Byte.valueOf((byte) 97));
                }
            } else {
                // Unified Photo / Portrait / Hi-Res Hardware ISP Engine (Preview + Still 1:1):
                // Native Spectra ADRC/LTM/GTM + AutoHDR + MFNR + scene-EV100-adaptive hardware AE + additive user EV slider
                int tier = resolvePhotoAeTier();
                int baseAe;
                float darkBoost;
                float contrast;
                float brightSuppress;
                if (DadaTelemetry.sIsFrontActive) {
                    baseAe = 0;
                    darkBoost = 18.0f;
                    contrast = 18.0f;
                    brightSuppress = 72.0f;
                } else if (tier == 0) {
                    baseAe = 0;
                    darkBoost = 12.0f;
                    contrast = 18.0f;
                    brightSuppress = 82.0f;
                } else if (tier == 1) {
                    baseAe = 3;
                    darkBoost = 38.0f;
                    contrast = 19.0f;
                    brightSuppress = 72.0f;
                } else if (tier == 2) {
                    baseAe = 4;
                    darkBoost = 44.0f;
                    contrast = 20.0f;
                    brightSuppress = 64.0f;
                } else {
                    baseAe = 5;
                    darkBoost = 52.0f;
                    contrast = 20.0f;
                    brightSuppress = 56.0f;
                }

                // Persisted Viewfinder FPS toggle (30fps / 60fps), Action Mode, Macro Shot & Auto HDR (UI stays 120 Hz!)
                ensureFpsPrefLoaded();
                int vfMode = sViewfinderFpsMode;
                boolean autoHdr = sAutoHdrEnabled;
                boolean actionOn = sActionModeEnabled && !sActive50MP && !DadaTelemetry.sIsFrontActive;
                boolean macroOn = sMacroModeEnabled && !sActive50MP && !DadaTelemetry.sIsFrontActive;
                boolean use60Preview = (vfMode >= 60 || actionOn) && !sActive50MP && !DadaTelemetry.sIsFrontActive;

                if (use60Preview) {
                    // Pass-5 60fps EV 0.0 parity across BOTH bright scenes (prb=100, user's 60fps-ev.png!)
                    // AND dim indoor scenes (prb=222..388, CamX linear 60fps high-gain boost):
                    // - Bright / normal (tier 0/1, prb~100): baseAe=-1 -> fixes -0.79 EV darkening in 60fps-ev.png!
                    // - Dim (tier 2/3, prb>150): baseAe=-5 -> cancels CamX +1.15 EV digital boost 1:1 with 30fps!
                    if (tier == 0) {
                        baseAe = -1;
                        darkBoost = 12.0f;
                        brightSuppress = 84.0f;
                    } else if (tier == 1) {
                        baseAe = -1;
                        darkBoost = 24.0f;
                        brightSuppress = 80.0f;
                    } else if (tier == 2) {
                        baseAe = -5;
                        darkBoost = 16.0f;
                        brightSuppress = 84.0f;
                    } else {
                        baseAe = -5;
                        darkBoost = 20.0f;
                        brightSuppress = 84.0f;
                    }
                    if (isStill && DadaTelemetry.sLastPostRawBoost > 150) {
                        // Trim 1 extra stop when dim 60fps still inherits high ISO
                        baseAe = Math.max(-8, baseAe - 2);
                    }
                }

                if (actionOn) {
                    // Action Mode: fast anti-blur sports shutter priority (-2 AE headroom, fast ZSL capture, HW OIS)
                    baseAe = Math.max(-10, baseAe - 2);
                }

                if (macroOn && isStill) {
                    // Phase A Macro Hand-Tremor Anti-Shake: fire shutter at minimum gyro angular velocity trough (<0.14 rad/s)
                    waitForMacroSharpWindow();
                }

                float curZoom = DadaTelemetry.sResultZoomRatio;
                boolean isTeleStill = isStill && !DadaTelemetry.sIsFrontActive
                        && (DadaTelemetry.sIsTeleActive || curZoom >= 2.50f);
                if (!DadaTelemetry.sIsFrontActive && curZoom >= 1.85f && curZoom < 2.50f && !use60Preview) {
                    // Keep 2x preview tone/exposure smooth with 1x and 2.6x (zero +4 -> -4 brightness jump!);
                    // preserve crisp still exposure on STILL_CAPTURE.
                    baseAe = Math.min(9, baseAe + (isStill ? 3 : 1));
                } else if (isTeleStill && curZoom < 5.0f && !use60Preview) {
                    // 2.6x Tele (TeleClean stock tonemap/HDR): +2 AE lift matches MiuiCamera luma (~102) with pure hardware color!
                    baseAe = Math.min(7, baseAe + 2);
                }
                // 5x..30x High-Zoom Tele keeps neutral baseAe (+0 delta -> balanced Y~105 matching MiuiCamera)

                int userEv = resolveUserEvSteps(builder);
                int finalAe = Math.max(-24, Math.min(24, baseAe + userEv));
                builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, Integer.valueOf(finalAe));
                synchronized (sBuilderUserEv) {
                    sBuilderUserEv.put(builder, Integer.valueOf(userEv));
                }
                sLastAppliedAe = finalAe;

                if (!isTeleStill) {
                    builder.set(CaptureRequest.TONEMAP_MODE, CaptureRequest.TONEMAP_MODE_HIGH_QUALITY);
                    builder.set(CaptureRequest.TONEMAP_CURVE, null);
                }
                String fpsTag = (fpsRange != null) ? fpsRange.toString() : "def";
                // CRITICAL: NEVER touch CONTROL_AE_TARGET_FPS_RANGE on STILL_CAPTURE (isStill / intent=2)!
                // Setting [60,60] OR [14,60] on intent=2 breaks Xiaomi 15 CamX still AWB/stride (green tint + black bottom bar).
                if (!isStill && !sActive50MP && !DadaTelemetry.sIsFrontActive) {
                    Range<Integer> targetRange;
                    if (use60Preview) {
                        // [60, 60] is native in Camera 0 aeAvailableTargetFpsRanges ([30, 60] is not!)
                        targetRange = PHOTO_FPS_60;
                        fpsTag = "[60,60]";
                    } else if (macroOn) {
                        // Anti-blur shutter floor for 60mm floating telephoto macro (blocks blurry 1/14s hand-shake!)
                        targetRange = PHOTO_FPS_MACRO;
                        fpsTag = "[25,30]";
                    } else {
                        targetRange = PHOTO_FPS_30;
                        fpsTag = "[14,30]";
                    }
                    builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, targetRange);
                }

                // Always enforce Hardware OIS on ALL rear Photo captures (steadies multi-frame burst & Macro/Action; zero EIS crop)
                if (!DadaTelemetry.sIsFrontActive) {
                    try {
                        // Section 6A: OIS + Preview EIS adaptation on Xiaomi 15 (availableVideoStabilizationModes=[0,1,2], EISOISMode=2)
                        // Enable PREVIEW_STABILIZATION (2) + LENS_OIS_ON (1) on telephoto preview (zoom >= 2.50x) for steady 2.6x..30x framing!
                        float reqZoomNow = Math.max(curZoom, 1.0f);
                        try {
                            Class<?> uCls = Class.forName("com.oplus.ocs.camera.common.util.Util");
                            float uz = uCls.getField("sDadaLastZoomRatio").getFloat(null);
                            if (uz > reqZoomNow) reqZoomNow = uz;
                        } catch (Throwable ignored) {}
                        // Sprint 21: Keep hardware OIS on all rear lenses, engage PREVIEW_STABILIZATION (HIS_Preview 1.22x crop)
                        // only at high telephoto (>= 5.0x) so 1x/2x <-> 2.6x has ZERO HIS init stall & ZERO 1.22x crop jump!
                        boolean wantPreviewEis = (!isStill && !sActive50MP && reqZoomNow >= 5.00f);
                        builder.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                                Integer.valueOf(wantPreviewEis
                                        ? CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION
                                        : CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF));
                        builder.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                                Integer.valueOf(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON));
                        if (wantPreviewEis && !sLoggedPreviewEis) {
                            sLoggedPreviewEis = true;
                            Log.i(TAG, "onBuildRequest[OIS+PreviewEIS]: enabled PREVIEW_STABILIZATION(2) + LENS_OIS_ON(1) at zoom=" + reqZoomNow);
                        }
                    } catch (Throwable ignored) {}
                }

                if (!DadaTelemetry.sIsFrontActive && !sActive50MP) {
                    // Unlock Xiaomi 15 CamX native 50MP Hardware In-Sensor Zoom (supportISZFor3rd=TRUE, role=0x02 OVX9000)
                    // on 2x zoom: true 1:1 4096x3072 sensor readout instead of 2048x1536 digital upscale!
                    safeSetInt(builder, KEY_ENABLE_ISZ, 1);
                }

                if (!isTeleStill && !DadaTelemetry.sIsFrontActive) {
                    if (autoHdr) {
                        safeSetInt(builder, KEY_ENABLE_AUTO_HDR, 1);
                        safeSetFloat(builder, KEY_LTM_DARK_BOOST, darkBoost);
                        safeSetFloat(builder, KEY_LTM_CONTRAST, contrast);
                        safeSetFloat(builder, KEY_LTM_BRIGHT_SUPPRESS, brightSuppress);
                    } else {
                        // Auto HDR OFF: true linear single-exposure output (disables Spectra AutoHDR & LTM highlight/shadow compression)
                        safeSetInt(builder, KEY_ENABLE_AUTO_HDR, 0);
                        safeSetFloat(builder, KEY_LTM_DARK_BOOST, 0.0f);
                        safeSetFloat(builder, KEY_LTM_CONTRAST, 0.0f);
                        safeSetFloat(builder, KEY_LTM_BRIGHT_SUPPRESS, 0.0f);
                    }
                    safeSetInt(builder, KEY_ENABLE_MFNR, 1);
                }

                if (isStill) {
                    if (!isTeleStill) {
                        builder.set(CaptureRequest.SHADING_MODE, CaptureRequest.SHADING_MODE_HIGH_QUALITY);
                    }
                    if (actionOn) {
                        builder.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_FAST);
                        builder.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_FAST);
                        try { builder.set(CaptureRequest.CONTROL_ENABLE_ZSL, Boolean.TRUE); } catch (Throwable ignored) {}
                    } else if (isMultiFrameBurstCandidate() && !isIspEngineBusy() && !isTeleStill) {
                        // 0.6x (UW), 1x (OVX9000), and 2x (46mm crop): NOISE_REDUCTION_MODE_MINIMAL + EDGE_MODE_OFF
                        // prevents CamX artificial sharpening grain (2x rawSig 7.98 -> ~2.9) and feeds 100% clean
                        // optical detail into our 8-frame NEON HDR+ DCT Wiener + Adreno 830 Vulkan AI pipeline!
                        builder.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_OFF);
                        builder.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_MINIMAL);
                    } else if (isTeleStill) {
                        if (curZoom >= 4.50f) {
                            // v9.7 Sprint 6 Section 2 (5x..30x high-zoom tele): match clean live viewfinder
                            // with full Spectra HQ Noise Reduction + Fast Edge instead of NR_MINIMAL raw speckle!
                            builder.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_FAST);
                            builder.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY);
                            Log.i(TAG, "onBuildRequest[HighZoomNR]: HQ_NR + EDGE_FAST zoom=" + curZoom);
                        } else {
                            // 2.6x Tele (s5kjn5_tele3x_i, phys=4): 100% UNCHANGED (zero downgrade on 2.6x!)
                            builder.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_OFF);
                            builder.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_MINIMAL);
                            Log.i(TAG, "onBuildRequest[TeleClean]: stock tonemap/shading/hdr/mfnr + EDGE_OFF/NR_MIN zoom=" + curZoom);
                        }
                    } else {
                        // Rapid-fire single-frame fallback: full hardware Spectra HQ NR + HQ Edge
                        builder.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_HIGH_QUALITY);
                        builder.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY);
                    }
                    builder.set(CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE,
                            CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE_HIGH_QUALITY);
                    builder.set(CaptureRequest.JPEG_QUALITY, Byte.valueOf((byte) 97));
                }

                String sig = "tier=" + tier + " baseAe=" + baseAe + " userEv=" + userEv + " finalAe=" + finalAe
                        + " dark=" + (int) (autoHdr ? darkBoost : 0) + " bSup=" + (int) (autoHdr ? brightSuppress : 0)
                        + " intent=" + intent + " vf=" + vfMode + " fps=" + fpsTag
                        + " hdr=" + (autoHdr ? 1 : 0) + " act=" + (actionOn ? 1 : 0) + " mac=" + (macroOn ? 1 : 0);
                if (!sig.equals(sLastPhotoSig)) {
                    sLastPhotoSig = sig;
                    Log.i(TAG, "onBuildRequest[V96-ISP]: " + sig + " ev100="
                            + (Math.round(sLastSceneEv100 * 10.0) / 10.0)
                            + " tm=HQ AutoHDR=" + (autoHdr ? 1 : 0) + " MFNR=1"
                            + " iso=" + DadaTelemetry.sLastIso
                            + " prb=" + DadaTelemetry.sLastPostRawBoost);
                }
            }

            // 2. True 50MP hardware readout + crisp HQ ISP processing for STILL_CAPTURE when 50MP surface is active
            if (sActive50MP && isStill) {
                builder.set(CaptureRequest.SENSOR_PIXEL_MODE, CaptureRequest.SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION);
                builder.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_HIGH_QUALITY);
                builder.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY);
                builder.set(CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE,
                        CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE_HIGH_QUALITY);
                builder.set(CaptureRequest.JPEG_QUALITY, Byte.valueOf((byte) 97));
                builder.set(CaptureRequest.TONEMAP_MODE, CaptureRequest.TONEMAP_MODE_HIGH_QUALITY);
                builder.set(CaptureRequest.TONEMAP_CURVE, null);
                Log.i(TAG, "onBuildRequest: 50MP STILL_CAPTURE -> SENSOR_PIXEL_MODE=MAX_RES, HQ EDGE/NR/ABERRATION, HQ LTM, Q97");
            }
        } catch (Throwable t) {
            Log.w(TAG, "onBuildRequest err: " + t);
        }
    }

    public static void markNightModeActive() {
        sIsNightMode = true;
    }

    private static byte[] yuv420ToJpeg(Image image) {
        final int w = image.getWidth();
        final int h = image.getHeight();
        Image.Plane[] planes = image.getPlanes();
        if (planes == null || planes.length < 3) return null;
        byte[] nv21 = new byte[w * h * 3 / 2];

        ByteBuffer yBuf = planes[0].getBuffer();
        int yRowStride = planes[0].getRowStride();
        int yPixStride = planes[0].getPixelStride();
        int pos = 0;
        if (yPixStride == 1 && yRowStride == w) {
            yBuf.position(0);
            yBuf.get(nv21, 0, w * h);
            pos = w * h;
        } else {
            byte[] row = new byte[yRowStride];
            for (int r = 0; r < h; r++) {
                yBuf.position(r * yRowStride);
                int len = Math.min(yRowStride, yBuf.remaining());
                yBuf.get(row, 0, len);
                for (int c = 0; c < w; c++) {
                    nv21[pos++] = row[c * yPixStride];
                }
            }
        }

        ByteBuffer uBuf = planes[1].getBuffer();
        ByteBuffer vBuf = planes[2].getBuffer();
        int uRowStride = planes[1].getRowStride();
        int vRowStride = planes[2].getRowStride();
        int uPixStride = planes[1].getPixelStride();
        int vPixStride = planes[2].getPixelStride();
        int cw = w / 2;
        int ch = h / 2;
        byte[] uRow = new byte[uRowStride];
        byte[] vRow = new byte[vRowStride];
        for (int r = 0; r < ch; r++) {
            uBuf.position(r * uRowStride);
            int uLen = Math.min(uRowStride, uBuf.remaining());
            uBuf.get(uRow, 0, uLen);
            vBuf.position(r * vRowStride);
            int vLen = Math.min(vRowStride, vBuf.remaining());
            vBuf.get(vRow, 0, vLen);
            for (int c = 0; c < cw; c++) {
                nv21[pos++] = vRow[c * vPixStride];
                nv21[pos++] = uRow[c * uPixStride];
            }
        }

        YuvImage yuv = new YuvImage(nv21, ImageFormat.NV21, w, h, null);
        ByteArrayOutputStream baos = new ByteArrayOutputStream(w * h / 4);
        yuv.compressToJpeg(new Rect(0, 0, w, h), 96, baos);
        return baos.toByteArray();
    }

    /**
     * Hooked into ConsumerImpl.lambda$pictureProcess$39 right after acquireNextImage().
     * Returns true if a 50MP JPEG or Night JPEG/YUV_420_888 still frame was intercepted &
     * dispatched to DadaJpegSaver (bypassing APS).
     */
    public static boolean interceptJpeg50MP(Image image) {
        if (image == null) return false;
        try {
            final int fmt = image.getFormat();
            final int w = image.getWidth();
            final int h = image.getHeight();

            // Section 6: Native RAW / URAW / 50MP RAW DNG capture via Android DngCreator + DadaRtFix!
            if (fmt == ImageFormat.RAW_SENSOR && w >= 2000) {
                final long ts = image.getTimestamp();
                Image.Plane[] planes = image.getPlanes();
                if (planes == null || planes.length == 0) {
                    image.close();
                    return true;
                }
                final int rowStride = planes[0].getRowStride();
                final int pixStride = planes[0].getPixelStride();
                ByteBuffer buf = planes[0].getBuffer();
                final byte[] rawBytes = new byte[buf.remaining()];
                buf.get(rawBytes);
                image.close();
                final boolean isUltraRaw = (sActiveRawMode >= 2);
                Log.i(TAG, "interceptJpeg50MP[RAW_DNG]: captured RAW_SENSOR " + w + "x" + h
                        + " (" + rawBytes.length + " B, stride=" + rowStride + ", ultraRaw=" + isUltraRaw + ")");
                sSaveExec.execute(() -> {
                    try {
                        Context ctx = getAppContext();
                        if (ctx != null) {
                            Class<?> saverCls = Class.forName(
                                    "com.oplus.camera.util.DadaJpegSaver", true, ctx.getClassLoader());
                            Method m = saverCls.getMethod("saveRawDng",
                                    Context.class, byte[].class, int.class, int.class,
                                    int.class, int.class, boolean.class, long.class);
                            m.invoke(null, ctx, rawBytes, Integer.valueOf(w), Integer.valueOf(h),
                                    Integer.valueOf(rowStride), Integer.valueOf(pixStride),
                                    Boolean.valueOf(isUltraRaw), Long.valueOf(ts));
                        }
                    } catch (Throwable t) {
                        Log.e(TAG, "interceptJpeg50MP[RAW_DNG]: saveRawDng failed", t);
                    }
                });
                notifyInterceptCaptureCompleted();
                return true;
            }

            // v9.7 On-Demand Multi-Frame Computational ISP burst intercept for rear 12MP YUV_420_888 still frames
            if (fmt == ImageFormat.YUV_420_888 && w >= 2500 && w < HI_RES_MIN_WIDTH && isMultiFrameBurstCandidate()) {
                Context ctx = getAppContext();
                if (ctx != null) {
                    ensureIspEngineLoaded(ctx);
                    Method onImgM = sIspOnBurstImage;
                    if (onImgM != null) {
                        Object rcObj = onImgM.invoke(null, ctx, image);
                        int rc = (rcObj instanceof Integer) ? ((Integer) rcObj).intValue() : 0;
                        if (rc == 2) {
                            return true; // frames 1..N-1 copied & closed immediately; bypass APS
                        } else if (rc == 1) {
                            return false; // frame 0 copied untouched; let OplusCamera update thumbnail & shutter!
                        }
                    }
                }
            }

            final boolean isNight = sIsNightMode;
            if (isNight) {
                Log.i(TAG, "interceptJpeg50MP(NIGHT): fmt=" + fmt + " " + w + "x" + h);
            }
            boolean take50m = (fmt == ImageFormat.JPEG && w >= HI_RES_MIN_WIDTH);
            boolean takeNight = (isNight && w >= 1920 && (fmt == ImageFormat.JPEG || fmt == ImageFormat.YUV_420_888));
            if (!take50m && !takeNight) {
                return false;
            }
            final long ts = image.getTimestamp();
            final byte[] jpegBytes;
            int orientDeg = 0;
            if (fmt == ImageFormat.JPEG) {
                Image.Plane[] planes = image.getPlanes();
                if (planes == null || planes.length == 0) {
                    image.close();
                    return true;
                }
                ByteBuffer buf = planes[0].getBuffer();
                jpegBytes = new byte[buf.remaining()];
                buf.get(jpegBytes);
                image.close();
                try {
                    ExifInterface exif = new ExifInterface(new ByteArrayInputStream(jpegBytes));
                    int tag = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
                    if (tag == ExifInterface.ORIENTATION_ROTATE_90) orientDeg = 90;
                    else if (tag == ExifInterface.ORIENTATION_ROTATE_180) orientDeg = 180;
                    else if (tag == ExifInterface.ORIENTATION_ROTATE_270) orientDeg = 270;
                } catch (Throwable ignored) {}
            } else {
                jpegBytes = yuv420ToJpeg(image);
                image.close();
                if (jpegBytes == null || jpegBytes.length == 0) {
                    return true;
                }
                orientDeg = 90;
            }

            final int finalOrient = orientDeg;
            Log.i(TAG, "interceptJpeg50MP: captured " + w + "x" + h + " fmt=" + fmt + " night=" + isNight
                    + " (" + jpegBytes.length + " B, orient=" + finalOrient + "), dispatching to DadaJpegSaver");

            sSaveExec.execute(() -> {
                try {
                    Class<?> atCls = Class.forName("android.app.ActivityThread");
                    Object app = atCls.getMethod("currentApplication").invoke(null);
                    if (app instanceof Context) {
                        Context ctx = (Context) app;
                        Class<?> saverCls = Class.forName(
                                "com.oplus.camera.util.DadaJpegSaver", true, ctx.getClassLoader());
                        Method saveM = saverCls.getMethod("save", Context.class, byte[].class, int.class, long.class);
                        saveM.invoke(null, ctx, jpegBytes, Integer.valueOf(finalOrient), Long.valueOf(ts));
                    } else {
                        Log.e(TAG, "interceptJpeg50MP: currentApplication() returned null");
                    }
                } catch (Throwable t) {
                    Log.e(TAG, "interceptJpeg50MP: DadaJpegSaver.save failed", t);
                }
            });
            notifyInterceptCaptureCompleted();
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "interceptJpeg50MP err", t);
            return false;
        }
    }
}
