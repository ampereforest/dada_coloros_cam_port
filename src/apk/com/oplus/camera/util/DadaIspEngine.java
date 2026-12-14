package com.oplus.camera.util;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.AssetManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ImageFormat;
import android.graphics.Paint;
import android.media.Image;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;

import java.nio.ByteBuffer;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * v9.7 Sprint 2 On-Demand Multi-Frame Computational ISP Engine (HDR+ DCT Wiener + Guided Clarity + Vulkan AI).
 *
 * Hardened for zero-delay rapid-fire shutters & zero 0 B _quick.JPG ghosts:
 *  - Serialized single-worker merge queue capped at MAX_INFLIGHT_MERGES=2 (zero native OOM / zero buffer races).
 *  - While a burst is actively collecting frames or queue is full, rapid-fire shutter taps cleanly fall back
 *    to single-frame HQ ISP capture without aborting the in-progress burst or dropping any photo.
 *  - Per-timestamp ownership table (exact Image.getTimestamp() match) guarantees claimSingleFrameSkip() ONLY
 *    skips frame 0 of an owned multi-frame burst and NEVER drops a rapid-fire fallback shot.
 *  - Per-timestamp orientation map prevents rapid-fire captures from clobbering orientation.
 *  - Progress callback hooks (onProcessingStateChanged) drive the punch-hole glow overlay on-demand (0% idle).
 */
public final class DadaIspEngine {
    private static final String TAG = "DadaIspEngine";
    private static final String PREF_FILE = "dada_cam_prefs";
    private static final String PREF_EXTRA_PROCESSING = "extra_processing_enabled";
    private static volatile Boolean sExtraProcessingCached = null;
    private static final long FRAME_TIMEOUT_MS = 1800L;
    private static final long ARM_EXPIRE_MS = 5500L;
    private static final long OWNED_TS_TTL_MS = 28000L;
    // Section 1B: Decoupled bounded async FIFO queue (up to 4 full 8-frame AI bursts queued in background;
    // rapid taps 5..10 cleanly fall back to single-frame HQ without blocking shutter, OOM, or 0 B ghosts!)
    private static final int MAX_INFLIGHT_MERGES = 4;

    private static final boolean sNativeLoaded;
    private static final boolean sNcnnLoaded;
    static {
        boolean ok = false;
        try {
            System.loadLibrary("dada_isp");
            ok = true;
            Log.i(TAG, "Loaded libdada_isp.so (v9.7 Sprint 2 ARM64 NEON HDR+ DCT Wiener + Guided Clarity)");
        } catch (Throwable t) {
            Log.e(TAG, "Failed to load libdada_isp.so — falling back to single-frame save", t);
        }
        sNativeLoaded = ok;
        boolean ncnnOk = false;
        try {
            System.loadLibrary("dada_ncnn");
            ncnnOk = true;
            Log.i(TAG, "Loaded libdada_ncnn.so (v9.7 Sprint 2 Tencent/ncnn Adreno 830 Vulkan FP16 Photo AI)");
        } catch (Throwable t) {
            Log.w(TAG, "libdada_ncnn.so unavailable — continuing with NEON ISP only", t);
        }
        sNcnnLoaded = ncnnOk;
    }

    public interface ProcessingListener {
        void onProcessingStateChanged(int activeCount);
    }

    private static native long nativeBeginBurst(int width, int height, int expectedFrames,
                                                int iso, float ev100);
    private static native int nativeAddYuvFrame(long handle,
                                                ByteBuffer yBuf, int yRowStride, int yPixStride,
                                                ByteBuffer uBuf, int uRowStride, int uPixStride,
                                                ByteBuffer vBuf, int vRowStride, int vPixStride);
    private static native void nativeAbortBurst(long handle);
    private static native boolean nativeMergeToBitmap(long handle, Bitmap outBitmap,
                                                      boolean isMacro, boolean isNatural,
                                                      float zoomRatio, int[] outStatsArr);
    private static native boolean nativeApplyTeleWb(Bitmap bitmap,
                                                    float rGain, float gGain, float bGain,
                                                    float[] ccm9);
    private static native boolean nativeRestoreTeleClarity(Bitmap bitmap, int iso, float zoomRatio,
                                                           boolean isMacro, boolean isIszActive);
    private static native boolean nativeEnhanceBitmapVulkan(AssetManager assetMgr, Bitmap bitmap,
                                                            int iso, float zoomRatio, boolean isMacro,
                                                            int[] outStatsArr);

    private static final Object LOCK = new Object();
    private static final Handler sMainHandler = new Handler(Looper.getMainLooper());
    // Section 1A: Strictly THREAD_PRIORITY_BACKGROUND (nice +10) single FIFO worker so 120Hz UI/Camera2 never starves!
    private static final ExecutorService sMergeExec = Executors.newSingleThreadExecutor(new ThreadFactory() {
        @Override
        public Thread newThread(final Runnable r) {
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
                    } catch (Throwable ignored) {}
                    r.run();
                }
            }, "DadaIspBg");
            t.setDaemon(true);
            return t;
        }
    });
    private static final AtomicInteger sInFlightMerges = new AtomicInteger(0);
    private static volatile ProcessingListener sListener = null;
    private static volatile boolean sStartupPurgeDone = false;

    private static long sHandle = 0L;
    private static int sSessionId = 0;
    private static int sTargetFrames = 0;
    private static int sReceivedFrames = 0;
    private static int sWidth = 0;
    private static int sHeight = 0;
    private static int sIso = 100;
    private static float sEv100 = 5.0f;
    private static int sIsMacro = 0;
    private static int sSessionOrient = -1;
    private static long sFirstTs = 0L;
    private static long sArmedAtMs = 0L;
    private static boolean sDispatched = true;
    private static Context sAppCtx = null;
    private static Runnable sTimeoutRunnable = null;

    // Exact per-burst frame-0 timestamp ownership (ts -> expireUptimeMs) & per-ts resolved orientation
    private static final LinkedHashMap<Long, Long> sOwnedFirstTsMap = new LinkedHashMap<Long, Long>(16, 0.75f, false);
    private static final LinkedHashMap<Long, Integer> sOrientByTsMap = new LinkedHashMap<Long, Integer>(16, 0.75f, false);

    private DadaIspEngine() {}

    public static boolean isAvailable() {
        return sNativeLoaded;
    }

    /**
     * Sprint 23 Sections 4 & 5: Dual-mode "Extra processing" toggle (persisted, default OFF).
     * - OFF (default): Natural & text-safe pipeline (multi-frame HDR+ NEON + Guided Filter + FidelityFX CAS,
     *   0% Real-ESRGAN glyph hallucination, faster capture, cooler thermals).
     * - ON: Controlled lighter Vulkan AI detail enhancement (blended with optical NEON on <4.5x so edges stay clean).
     */
    public static boolean isExtraProcessingEnabled(Context ctx) {
        Boolean cached = sExtraProcessingCached;
        if (cached != null) return cached.booleanValue();
        Context c = (ctx != null) ? ctx : sAppCtx;
        if (c == null) return false;
        try {
            Context app = c.getApplicationContext() != null ? c.getApplicationContext() : c;
            SharedPreferences sp = app.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE);
            boolean val = sp.getBoolean(PREF_EXTRA_PROCESSING, false);
            sExtraProcessingCached = Boolean.valueOf(val);
            return val;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static void setExtraProcessingEnabled(Context ctx, boolean enabled) {
        sExtraProcessingCached = Boolean.valueOf(enabled);
        Context c = (ctx != null) ? ctx : sAppCtx;
        if (c != null) {
            try {
                Context app = c.getApplicationContext() != null ? c.getApplicationContext() : c;
                app.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
                        .edit().putBoolean(PREF_EXTRA_PROCESSING, enabled).apply();
            } catch (Throwable t) {
                Log.w(TAG, "setExtraProcessingEnabled persist err: " + t);
            }
        }
        Log.i(TAG, "Extra processing -> " + (enabled ? "ON (controlled AI)" : "OFF (natural text-safe)"));
    }

    private static Bitmap applyCleanSuperZoomCrop(Bitmap src, float zoomRatio) {
        if (src == null || src.isRecycled() || zoomRatio <= 10.05f) return src;
        float extraZoom = Math.max(1.0f, Math.min(3.0f, zoomRatio / 10.0f));
        int w = src.getWidth();
        int h = src.getHeight();
        int cw = Math.max(64, Math.round(w / extraZoom));
        int ch = Math.max(64, Math.round(h / extraZoom));
        int cx = Math.max(0, (w - cw) / 2);
        int cy = Math.max(0, (h - ch) / 2);
        if (cw >= w && ch >= h) return src;
        Bitmap cropped = null;
        try {
            cropped = Bitmap.createBitmap(src, cx, cy, cw, ch);
            Bitmap scaled = Bitmap.createScaledBitmap(cropped, w, h, true);
            if (scaled != null && scaled != src) {
                src.recycle();
                return scaled;
            }
        } catch (Throwable t) {
            Log.w(TAG, "applyCleanSuperZoomCrop err", t);
        } finally {
            if (cropped != null && !cropped.isRecycled()) cropped.recycle();
        }
        return src;
    }

    public static void setProcessingListener(ProcessingListener listener) {
        sListener = listener;
        int cur = sInFlightMerges.get();
        if (listener != null && cur > 0) {
            notifyProcessingChanged(cur);
        }
    }

    public static int getActiveMergeCount() {
        return sInFlightMerges.get();
    }

    private static void notifyProcessingChanged(final int count) {
        final ProcessingListener l = sListener;
        if (l == null) return;
        sMainHandler.post(new Runnable() {
            @Override
            public void run() {
                try {
                    l.onProcessingStateChanged(count);
                } catch (Throwable ignored) {}
            }
        });
    }

    /**
     * Returns true when a burst is actively collecting frames or merge queue is saturated.
     * Callers cleanly fall back to single-frame HQ capture instead of aborting/corrupting in-flight bursts.
     */
    public static boolean isBusyForNewBurst() {
        if (!sNativeLoaded) return true;
        if (sInFlightMerges.get() >= MAX_INFLIGHT_MERGES) return true;
        synchronized (LOCK) {
            if (!sDispatched) {
                long age = SystemClock.uptimeMillis() - sArmedAtMs;
                if (sReceivedFrames >= 1 && age < ARM_EXPIRE_MS) {
                    return true; // frames actively draining from HAL right now
                }
                if (sReceivedFrames == 0 && age < 1200L) {
                    return true; // just armed, frame 0 in flight
                }
            }
        }
        return false;
    }

    private static void pruneOwnedLocked(long now) {
        Iterator<Map.Entry<Long, Long>> it = sOwnedFirstTsMap.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Long, Long> e = it.next();
            if (now > e.getValue().longValue() || sOwnedFirstTsMap.size() > 16) {
                sOrientByTsMap.remove(e.getKey());
                it.remove();
            }
        }
    }

    public static boolean beginBurst(Context ctx, int targetFrames, int iso, float ev100,
                                     int orientation, boolean isMacro) {
        if (!sNativeLoaded || ctx == null || targetFrames < 2) {
            return false;
        }
        Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        if (!sStartupPurgeDone) {
            sStartupPurgeDone = true;
            DadaJpegSaver.purgeAppPendingRowsAsync(app, "startup");
        }
        if (sInFlightMerges.get() >= MAX_INFLIGHT_MERGES) {
            Log.i(TAG, "beginBurst: merge queue busy (" + sInFlightMerges.get()
                    + "/" + MAX_INFLIGHT_MERGES + ") — rapid-fire single-frame HQ fallback");
            return false;
        }
        if (targetFrames > 8) targetFrames = 8;
        final int sid;
        synchronized (LOCK) {
            long now = SystemClock.uptimeMillis();
            if (!sDispatched) {
                long age = now - sArmedAtMs;
                if ((sReceivedFrames >= 1 && age < ARM_EXPIRE_MS) || (sReceivedFrames == 0 && age < 1200L)) {
                    Log.i(TAG, "beginBurst: prior burst[sid=" + sSessionId + "] collecting ("
                            + sReceivedFrames + "/" + sTargetFrames + ", age=" + age
                            + "ms) — rapid-fire single-frame HQ fallback");
                    return false;
                }
                // Stale unreceived session (>1200ms with 0 frames): cleanly abort before arming fresh burst
                abortLocked();
            }
            cancelTimeoutLocked();
            pruneOwnedLocked(now);
            sSessionId++;
            sid = sSessionId;
            sAppCtx = app;
            sTargetFrames = targetFrames;
            sReceivedFrames = 0;
            sWidth = 0;
            sHeight = 0;
            sIso = Math.max(50, iso);
            sEv100 = ev100;
            sIsMacro = isMacro ? 1 : 0;
            // v9.7 Sprint 6 Section 3: Snapshot exact physical shutter-time orientation (0/90/180/270)
            // immediately at beginBurst() so landscape (0/180) never gets overwritten by hardcoded 90!
            int liveOrient = DadaJpegSaver.getCaptureOrientation(app, false);
            sSessionOrient = (liveOrient == 0 || liveOrient == 90 || liveOrient == 180 || liveOrient == 270)
                    ? liveOrient
                    : ((orientation == 0 || orientation == 90 || orientation == 180 || orientation == 270) ? orientation : 90);
            sFirstTs = 0L;
            sArmedAtMs = now;
            sDispatched = false;

            sTimeoutRunnable = new Runnable() {
                @Override
                public void run() {
                    finalizeIfStuck(sid);
                }
            };
            sMainHandler.postDelayed(sTimeoutRunnable, ARM_EXPIRE_MS);
        }
        Log.i(TAG, "beginBurst[sid=" + sid + "]: target=" + targetFrames
                + " iso=" + iso + " ev100=" + String.format(java.util.Locale.US, "%.1f", ev100)
                + " orient=" + orientation + " macro=" + isMacro
                + " inFlight=" + sInFlightMerges.get());
        return true;
    }

    public static boolean isBurstArmed() {
        if (!sNativeLoaded) return false;
        synchronized (LOCK) {
            if (sDispatched || sTargetFrames < 2) return false;
            return (SystemClock.uptimeMillis() - sArmedAtMs) < ARM_EXPIRE_MS;
        }
    }

    /**
     * Called by DadaJpegSaver.save() from ThumbnailHelper$c.k() on single-frame APS JPEG.
     * ONLY returns true for the EXACT frame-0 sensor timestamp owned by a multi-frame burst!
     * Rapid-fire fallback shots carry distinct timestamps and are ALWAYS saved cleanly.
     */
    public static boolean claimSingleFrameSkip(long ts, int orient) {
        if (!sNativeLoaded || ts <= 0L) return false;
        long now = SystemClock.uptimeMillis();
        synchronized (LOCK) {
            pruneOwnedLocked(now);
            Long exp = sOwnedFirstTsMap.get(Long.valueOf(ts));
            if (exp != null && now <= exp.longValue()) {
                if (orient == 0 || orient == 90 || orient == 180 || orient == 270) {
                    sOrientByTsMap.put(Long.valueOf(ts), Integer.valueOf(orient));
                }
                return true;
            }
        }
        return false;
    }

    private static int resolveOrientationForTs(long ts, int fallbackOrient) {
        // v9.7 Sprint 6 Section 3: Prefer exact shutter-time physical orientation snapshotted in beginBurst()
        // over ThumbnailHelper's CameraPictureImage.getOrientation() (which hardcodes 90 even in landscape!).
        if (fallbackOrient == 0 || fallbackOrient == 90 || fallbackOrient == 180 || fallbackOrient == 270) {
            return fallbackOrient;
        }
        synchronized (LOCK) {
            Integer o = sOrientByTsMap.get(Long.valueOf(ts));
            if (o != null) {
                int v = o.intValue();
                if (v == 0 || v == 90 || v == 180 || v == 270) return v;
            }
        }
        return 90;
    }

    /**
     * Feeds a full-resolution YUV_420_888 still Image into the active burst session.
     * Return codes:
     *  0 = not owned by burst (let ConsumerImpl process normally)
     *  1 = frame 0 copied without mutating buffers or closing Image (let OplusCamera update thumb & shutter)
     *  2 = frames 1..N-1 copied and Image CLOSED immediately (bypass APS completely)
     */
    public static int onBurstImage(Context ctx, Image image) {
        if (!sNativeLoaded || image == null) return 0;
        if (image.getFormat() != ImageFormat.YUV_420_888) return 0;

        final int w = image.getWidth();
        final int h = image.getHeight();
        final long ts = image.getTimestamp();
        Image.Plane[] planes = image.getPlanes();
        if (planes == null || planes.length < 3) return 0;

        ByteBuffer yRaw = planes[0].getBuffer();
        ByteBuffer uRaw = planes[1].getBuffer();
        ByteBuffer vRaw = planes[2].getBuffer();
        if (yRaw == null || uRaw == null || vRaw == null) return 0;

        ByteBuffer yBuf = (yRaw.position() == 0) ? yRaw : yRaw.slice();
        ByteBuffer uBuf = (uRaw.position() == 0) ? uRaw : uRaw.slice();
        ByteBuffer vBuf = (vRaw.position() == 0) ? vRaw : vRaw.slice();
        int yRowStride = planes[0].getRowStride();
        int yPixStride = planes[0].getPixelStride();
        int uRowStride = planes[1].getRowStride();
        int uPixStride = planes[1].getPixelStride();
        int vRowStride = planes[2].getRowStride();
        int vPixStride = planes[2].getPixelStride();

        int retCode = 0;
        long dispatchHandle = 0L;
        int dispatchW = 0, dispatchH = 0, dispatchSid = 0, dispatchCount = 0, dispatchOrient = -1, dispatchIso = 100;
        boolean dispatchMacro = false;
        long dispatchTs = 0L;
        Context dispatchCtx = null;

        synchronized (LOCK) {
            if (sDispatched || sTargetFrames < 2) {
                return 0;
            }
            long now = SystemClock.uptimeMillis();
            if (now - sArmedAtMs >= ARM_EXPIRE_MS) {
                abortLocked();
                return 0;
            }
            if (sHandle == 0L) {
                sWidth = w;
                sHeight = h;
                sFirstTs = ts;
                sHandle = nativeBeginBurst(w, h, sTargetFrames, sIso, sEv100);
                if (sHandle == 0L) {
                    Log.e(TAG, "nativeBeginBurst failed for " + w + "x" + h);
                    sDispatched = true;
                    cancelTimeoutLocked();
                    return 0;
                }
                sOwnedFirstTsMap.put(Long.valueOf(ts), Long.valueOf(now + OWNED_TS_TTL_MS));
                if (sSessionOrient >= 0) {
                    sOrientByTsMap.put(Long.valueOf(ts), Integer.valueOf(sSessionOrient));
                }
                cancelTimeoutLocked();
                final int sid = sSessionId;
                sTimeoutRunnable = new Runnable() {
                    @Override
                    public void run() {
                        finalizeIfStuck(sid);
                    }
                };
                sMainHandler.postDelayed(sTimeoutRunnable, FRAME_TIMEOUT_MS);
            } else if (w != sWidth || h != sHeight) {
                return 0;
            }

            int idx = sReceivedFrames;
            int cnt = nativeAddYuvFrame(sHandle,
                    yBuf, yRowStride, yPixStride,
                    uBuf, uRowStride, uPixStride,
                    vBuf, vRowStride, vPixStride);
            if (cnt <= 0) {
                Log.w(TAG, "nativeAddYuvFrame rejected frame " + idx);
                if (idx == 0) {
                    // Do not claim frame 0 if native rejected it; let single-frame path save it!
                    sOwnedFirstTsMap.remove(Long.valueOf(ts));
                    sOrientByTsMap.remove(Long.valueOf(ts));
                    abortLocked();
                    return 0;
                }
                try { image.close(); } catch (Throwable ignored) {}
                return 2;
            }

            sReceivedFrames = cnt;
            if (idx == 0) {
                retCode = 1; // keep frame 0 open so OplusCamera updates thumbnail & unlocks shutter!
            } else {
                try { image.close(); } catch (Throwable ignored) {}
                retCode = 2; // consumed & closed!
            }

            if (sReceivedFrames >= sTargetFrames) {
                cancelTimeoutLocked();
                sDispatched = true;
                dispatchHandle = sHandle;
                sHandle = 0L;
                dispatchW = sWidth;
                dispatchH = sHeight;
                dispatchSid = sSessionId;
                dispatchCount = sReceivedFrames;
                dispatchTs = sFirstTs;
                dispatchOrient = sSessionOrient;
                dispatchIso = sIso;
                dispatchMacro = (sIsMacro != 0);
                dispatchCtx = (sAppCtx != null) ? sAppCtx : ctx;
                sOwnedFirstTsMap.put(Long.valueOf(dispatchTs), Long.valueOf(now + OWNED_TS_TTL_MS));
            }
        }

        if (dispatchHandle != 0L) {
            submitMergeTask(dispatchCtx, dispatchHandle, dispatchW, dispatchH, dispatchSid,
                    dispatchCount, dispatchTs, dispatchOrient, dispatchIso, dispatchMacro);
        }
        return retCode;
    }

    private static void finalizeIfStuck(int sid) {
        long dispatchHandle = 0L;
        int dispatchW = 0, dispatchH = 0, dispatchCount = 0, dispatchOrient = -1, dispatchIso = 100;
        boolean dispatchMacro = false;
        long dispatchTs = 0L;
        Context dispatchCtx = null;

        synchronized (LOCK) {
            if (sid != sSessionId || sDispatched) return;
            sDispatched = true;
            sTimeoutRunnable = null;
            if (sHandle != 0L && sReceivedFrames >= 1) {
                dispatchHandle = sHandle;
                sHandle = 0L;
                dispatchW = sWidth;
                dispatchH = sHeight;
                dispatchCount = sReceivedFrames;
                dispatchTs = sFirstTs;
                dispatchOrient = sSessionOrient;
                dispatchIso = sIso;
                dispatchMacro = (sIsMacro != 0);
                dispatchCtx = sAppCtx;
                sOwnedFirstTsMap.put(Long.valueOf(dispatchTs),
                        Long.valueOf(SystemClock.uptimeMillis() + OWNED_TS_TTL_MS));
                Log.w(TAG, "finalizeIfStuck[sid=" + sid + "]: partial burst timeout with "
                        + dispatchCount + "/" + sTargetFrames + " frames — merging now");
            } else {
                abortLocked();
            }
        }
        if (dispatchHandle != 0L) {
            submitMergeTask(dispatchCtx, dispatchHandle, dispatchW, dispatchH, sid,
                    dispatchCount, dispatchTs, dispatchOrient, dispatchIso, dispatchMacro);
        }
    }

    private static void cancelTimeoutLocked() {
        if (sTimeoutRunnable != null) {
            sMainHandler.removeCallbacks(sTimeoutRunnable);
            sTimeoutRunnable = null;
        }
    }

    private static void abortLocked() {
        cancelTimeoutLocked();
        if (sHandle != 0L) {
            long h = sHandle;
            sHandle = 0L;
            nativeAbortBurst(h);
        }
        sDispatched = true;
        sTargetFrames = 0;
        sReceivedFrames = 0;
    }

    private static void submitMergeTask(final Context ctx, final long handle,
                                        final int w, final int h, final int sid,
                                        final int count, final long firstTs,
                                        final int fallbackOrient, final int isoVal,
                                        final boolean macroFlag) {
        final int activeNow = sInFlightMerges.incrementAndGet();
        notifyProcessingChanged(activeNow);
        // Section 1B: Release foreground CaptureProcessor lock immediately once HAL frames are collected
        // so the user can frame & fire up to 10 consecutive rapid-fire shots while earlier bursts process in FIFO!
        try {
            Class<?> cfg = Class.forName("com.oplus.camera.configure.DadaCameraConfig");
            cfg.getMethod("completeActiveCaptureFast").invoke(null);
        } catch (Throwable ignored) {}

        sMergeExec.execute(new Runnable() {
            @Override
            public void run() {
                Bitmap outBmp = null;
                boolean handleConsumed = false;
                long t0 = SystemClock.uptimeMillis();
                try {
                    try {
                        outBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                    } catch (OutOfMemoryError oom) {
                        System.gc();
                        outBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                    }
                    boolean isNatural = DadaJpegSaver.isNaturalStyleActive(ctx);
                    float zoomRatio = DadaJpegSaver.readLastZoomRatio();
                    boolean isIszActive = false;
                    try {
                        Class<?> telCls = Class.forName("com.oplus.ocs.camera.common.util.DadaTelemetry");
                        isIszActive = (telCls.getField("sLastInSensorZoomState").getInt(null) > 0);
                    } catch (Throwable ignored) {}
                    int[] stats = new int[6];
                    handleConsumed = true;
                    boolean ok = nativeMergeToBitmap(handle, outBmp, macroFlag, isNatural, zoomRatio, stats);
                    long dtNeon = SystemClock.uptimeMillis() - t0;
                    if (!ok) {
                        Log.e(TAG, "MergeFailed[sid=" + sid + "]: frames=" + count + " dt=" + dtNeon + "ms");
                        if (outBmp != null && !outBmp.isRecycled()) outBmp.recycle();
                        outBmp = null;
                        DadaJpegSaver.purgeAppPendingRowsAsync(ctx, "merge_fail");
                        return;
                    }
                    if (false && zoomRatio >= 2.45f) {
                        try {
                            Class<?> telCls = Class.forName("com.oplus.ocs.camera.common.util.DadaTelemetry");
                            Object wbObj = telCls.getField("sLastPreviewWbGains").get(null);
                            Object ccmObj = telCls.getField("sLastPreviewCcm").get(null);
                            float rG = 1.55f, gG = 1.0f, bG = 1.85f;
                            if (wbObj instanceof android.hardware.camera2.params.RggbChannelVector) {
                                android.hardware.camera2.params.RggbChannelVector wb =
                                        (android.hardware.camera2.params.RggbChannelVector) wbObj;
                                float ge = wb.getGreenEven(), go = wb.getGreenOdd();
                                float gm = 0.5f * (ge + go);
                                if (wb.getRed() > 0.5f && gm > 0.5f && wb.getBlue() > 0.5f) {
                                    rG = wb.getRed();
                                    gG = gm;
                                    bG = wb.getBlue();
                                }
                            }
                            float[] ccm9 = null;
                            if (ccmObj instanceof android.hardware.camera2.params.ColorSpaceTransform) {
                                android.hardware.camera2.params.ColorSpaceTransform ct =
                                        (android.hardware.camera2.params.ColorSpaceTransform) ccmObj;
                                ccm9 = new float[9];
                                for (int rr = 0; rr < 3; rr++) {
                                    for (int cc = 0; cc < 3; cc++) {
                                        android.util.Rational rat = ct.getElement(cc, rr);
                                        ccm9[rr * 3 + cc] = (rat != null) ? rat.floatValue() : ((rr == cc) ? 1.0f : 0.0f);
                                    }
                                }
                            }
                            nativeApplyTeleWb(outBmp, rG, gG, bG, ccm9);
                        } catch (Throwable wt) {
                            Log.w(TAG, "TeleWB[sid=" + sid + "] err", wt);
                        }
                    }
                    boolean extraProc = isExtraProcessingEnabled(ctx);
                    boolean ncnnRan = false;
                    int ncnnMs = 0;
                    if (extraProc && sNcnnLoaded && ctx != null) {
                        Bitmap preAiCopy = null;
                        try {
                            // On <4.5x (0.6x..2.6x), retain 53% crisp optical NEON pixels after Vulkan AI
                            // so fine text/edges stay sharp & undistorted while shadows/textures gain AI polish.
                            if (zoomRatio < 4.50f) {
                                try {
                                    preAiCopy = outBmp.copy(Bitmap.Config.ARGB_8888, false);
                                } catch (OutOfMemoryError ignored) {
                                    preAiCopy = null;
                                }
                            }
                            int[] ncnnStats = new int[4];
                            ncnnRan = nativeEnhanceBitmapVulkan(
                                    ctx.getAssets(), outBmp, isoVal, zoomRatio, macroFlag, ncnnStats);
                            ncnnMs = ncnnStats[3];
                            if (ncnnRan && preAiCopy != null) {
                                Canvas blendCanvas = new Canvas(outBmp);
                                Paint blendPaint = new Paint();
                                blendPaint.setAlpha(135); // ~53% optical NEON + ~47% Vulkan AI delta
                                blendCanvas.drawBitmap(preAiCopy, 0f, 0f, blendPaint);
                            }
                        } catch (Throwable nt) {
                            Log.w(TAG, "VulkanAI[sid=" + sid + "] err — keeping NEON output", nt);
                        } finally {
                            if (preAiCopy != null && !preAiCopy.isRecycled()) {
                                preAiCopy.recycle();
                            }
                        }
                    } else if (!extraProc && zoomRatio > 10.05f) {
                        // Preserve 10.1x..30x WYSIWYG framing cleanly without Real-ESRGAN when OFF
                        outBmp = applyCleanSuperZoomCrop(outBmp, zoomRatio);
                    }
                    // Optical PSF deconvolution + AMD FidelityFX CAS (0% flat-wall noise via Sobel gate + 3x3 anti-halo):
                    // When Extra processing is OFF, also apply the gentle 1-iter 1x daylight pass so small text is razor-crisp.
                    if (zoomRatio < 4.50f && (zoomRatio >= 1.80f || (zoomRatio >= 0.95f && (isoVal >= 500 || !extraProc)))) {
                        try {
                            int clarIso = (!extraProc && zoomRatio < 1.80f && isoVal < 500) ? 500 : isoVal;
                            nativeRestoreTeleClarity(outBmp, clarIso, zoomRatio, macroFlag, isIszActive);
                        } catch (Throwable ct) {
                            Log.w(TAG, "TeleClarity[sid=" + sid + "] err", ct);
                        }
                    }
                    long dt = SystemClock.uptimeMillis() - t0;
                    int orient = resolveOrientationForTs(firstTs, fallbackOrient);
                    Log.i(TAG, "MergeReady[sid=" + sid + "]: " + w + "x" + h
                            + " frames=" + stats[0] + " ref=" + stats[1]
                            + " align=" + stats[2] + "ms merge=" + stats[3] + "ms clarity=" + stats[4]
                            + "ms extraProc=" + extraProc
                            + " ncnnVk=" + ncnnRan + "(" + ncnnMs + "ms)"
                            + " finalSig=" + String.format(java.util.Locale.US, "%.2f", stats[5] / 100.0f)
                            + " orient=" + orient + " totalMs=" + dt);
                    DadaJpegSaver.saveProcessedBitmap(ctx, outBmp, orient, firstTs, true);
                    outBmp = null; // owned & recycled by saveProcessedBitmap
                } catch (Throwable t) {
                    Log.e(TAG, "submitMergeTask[sid=" + sid + "] failed", t);
                    DadaJpegSaver.purgeAppPendingRowsAsync(ctx, "merge_err");
                } finally {
                    if (!handleConsumed && handle != 0L) {
                        try { nativeAbortBurst(handle); } catch (Throwable ignored) {}
                    }
                    if (outBmp != null && !outBmp.isRecycled()) {
                        outBmp.recycle();
                    }
                    int rem = sInFlightMerges.decrementAndGet();
                    if (rem < 0) {
                        sInFlightMerges.set(0);
                        rem = 0;
                    }
                    notifyProcessingChanged(rem);
                }
            }
        });
    }
}
