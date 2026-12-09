package com.oplus.camera.util;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.ImageFormat;
import android.media.Image;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.nio.ByteBuffer;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * v9.7 On-Demand Multi-Frame Computational ISP Engine (HDR+/PhotonCamera DCT Wiener + Guided Clarity).
 *
 * Lifecycle (strictly on-demand, 0% idle CPU/memory cost):
 *  1. DadaCameraEnhancer.expandBurstRequests() calls beginBurst(...) when rear 12MP Photo fires.
 *  2. ConsumerImpl -> interceptJpeg50MP() feeds frames 0..N-1 into onBurstImage(...):
 *     - Frame 0 is copied zero-mutation (positions preserved) and returns 1 so OplusCamera natively
 *       updates its bottom-left thumbnail animation and re-enables the shutter; DadaJpegSaver.save()
 *       calls claimSingleFrameSkip() to skip committing the noisy single-frame APS JPEG.
 *     - Frames 1..N-1 are copied in ~3ms, closed immediately, and return 2 (bypassing APS).
 *  3. Once N frames arrive (or 1800ms failsafe timeout fires), a single background merge task runs
 *     nativeMergeToBitmap() in libdada_isp.so (which immediately frees all burst buffers via RAII)
 *     and commits the crisp, noise-free Bitmap directly via DadaJpegSaver.saveProcessedBitmap()
 *     (eliminating double-JPEG compression completely!).
 */
public final class DadaIspEngine {
    private static final String TAG = "DadaIspEngine";
    private static final long FRAME_TIMEOUT_MS = 1800L;
    private static final long ARM_EXPIRE_MS = 5500L;

    private static final boolean sNativeLoaded;
    static {
        boolean ok = false;
        try {
            System.loadLibrary("dada_isp");
            ok = true;
            Log.i(TAG, "Loaded libdada_isp.so (v9.7 ARM64 NEON HDR+ DCT Wiener + Guided Clarity)");
        } catch (Throwable t) {
            Log.e(TAG, "Failed to load libdada_isp.so — falling back to single-frame save", t);
        }
        sNativeLoaded = ok;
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
                                                      int[] outStatsArr);

    private static final Object LOCK = new Object();
    private static final Handler sMainHandler = new Handler(Looper.getMainLooper());
    private static final ExecutorService sMergeExec = Executors.newSingleThreadExecutor();

    private static long sHandle = 0L;
    private static int sSessionId = 0;
    private static int sTargetFrames = 0;
    private static int sReceivedFrames = 0;
    private static int sWidth = 0;
    private static int sHeight = 0;
    private static int sIso = 100;
    private static float sEv100 = 5.0f;
    private static int sIsMacro = 0;
    private static volatile int sOrientation = 90;
    private static long sFirstTs = 0L;
    private static long sArmedAtMs = 0L;
    private static boolean sDispatched = true;
    private static Context sAppCtx = null;
    private static Runnable sTimeoutRunnable = null;

    // Track recently owned burst timestamp so ThumbnailHelper's delayed single-frame callback skips cleanly
    private static volatile long sOwnedFirstTs = -1L;
    private static volatile long sOwnedUntilMs = 0L;

    private DadaIspEngine() {}

    public static boolean isAvailable() {
        return sNativeLoaded;
    }

    public static boolean beginBurst(Context ctx, int targetFrames, int iso, float ev100,
                                     int orientation, boolean isMacro) {
        if (!sNativeLoaded || ctx == null || targetFrames < 2) {
            return false;
        }
        if (targetFrames > 8) targetFrames = 8;
        final int sid;
        synchronized (LOCK) {
            cancelTimeoutLocked();
            if (sHandle != 0L && !sDispatched) {
                long oldH = sHandle;
                sHandle = 0L;
                nativeAbortBurst(oldH);
            }
            sSessionId++;
            sid = sSessionId;
            sAppCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
            sTargetFrames = targetFrames;
            sReceivedFrames = 0;
            sWidth = 0;
            sHeight = 0;
            sIso = Math.max(50, iso);
            sEv100 = ev100;
            sIsMacro = isMacro ? 1 : 0;
            sOrientation = (orientation >= 0) ? orientation : -1;
            sFirstTs = 0L;
            sArmedAtMs = SystemClock.uptimeMillis();
            sDispatched = false;
            sOwnedFirstTs = -1L;
            sOwnedUntilMs = sArmedAtMs + ARM_EXPIRE_MS;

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
                + " orient=" + orientation + " macro=" + isMacro);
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
     * Called by DadaJpegSaver.save() from ThumbnailHelper$c.k() on frame 0's single-frame APS JPEG.
     * Returns true to skip committing the redundant noisy single-frame JPEG while our native burst
     * merge owns this shutter press.
     */
    public static boolean claimSingleFrameSkip(long ts, int orient) {
        if (!sNativeLoaded) return false;
        long now = SystemClock.uptimeMillis();
        if (now > sOwnedUntilMs) return false;
        synchronized (LOCK) {
            boolean matchTs = (sOwnedFirstTs > 0L && ts == sOwnedFirstTs);
            boolean activeWindow = (now <= sOwnedUntilMs) && (!sDispatched || sReceivedFrames >= 1);
            if (matchTs || activeWindow) {
                if (orient == 0 || orient == 90 || orient == 180 || orient == 270) {
                    sOrientation = orient;
                }
                return true;
            }
        }
        return false;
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

        // Zero-copy direct view with base at current position; never mutates original buffer positions!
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
        int dispatchW = 0, dispatchH = 0, dispatchSid = 0, dispatchCount = 0;
        long dispatchTs = 0L;
        Context dispatchCtx = null;

        synchronized (LOCK) {
            if (sDispatched || sTargetFrames < 2) {
                return 0;
            }
            if (SystemClock.uptimeMillis() - sArmedAtMs >= ARM_EXPIRE_MS) {
                abortLocked();
                return 0;
            }
            if (sHandle == 0L) {
                sWidth = w;
                sHeight = h;
                sFirstTs = ts;
                sOwnedFirstTs = ts;
                sOwnedUntilMs = SystemClock.uptimeMillis() + 5000L;
                sHandle = nativeBeginBurst(w, h, sTargetFrames, sIso, sEv100);
                if (sHandle == 0L) {
                    Log.e(TAG, "nativeBeginBurst failed for " + w + "x" + h);
                    sDispatched = true;
                    sOwnedUntilMs = 0L;
                    cancelTimeoutLocked();
                    return 0;
                }
                // Re-arm tighter timeout starting from frame 0 arrival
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
                if (idx > 0) {
                    try { image.close(); } catch (Throwable ignored) {}
                    return 2;
                }
                return 0;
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
                dispatchCtx = (sAppCtx != null) ? sAppCtx : ctx;
                sOwnedUntilMs = SystemClock.uptimeMillis() + 4000L;
            }
        }

        if (dispatchHandle != 0L) {
            submitMergeTask(dispatchCtx, dispatchHandle, dispatchW, dispatchH, dispatchSid, dispatchCount, dispatchTs);
        }
        return retCode;
    }

    private static void finalizeIfStuck(int sid) {
        long dispatchHandle = 0L;
        int dispatchW = 0, dispatchH = 0, dispatchCount = 0;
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
                dispatchCtx = sAppCtx;
                sOwnedUntilMs = SystemClock.uptimeMillis() + 4000L;
                Log.w(TAG, "finalizeIfStuck[sid=" + sid + "]: partial burst timeout with "
                        + dispatchCount + "/" + sTargetFrames + " frames — merging now");
            } else {
                abortLocked();
            }
        }
        if (dispatchHandle != 0L) {
            submitMergeTask(dispatchCtx, dispatchHandle, dispatchW, dispatchH, sid, dispatchCount, dispatchTs);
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
        sOwnedUntilMs = 0L;
    }

    private static void submitMergeTask(final Context ctx, final long handle,
                                        final int w, final int h, final int sid,
                                        final int count, final long firstTs) {
        final boolean macroFlag = (sIsMacro != 0);
        sMergeExec.execute(new Runnable() {
            @Override
            public void run() {
                Bitmap outBmp = null;
                long t0 = SystemClock.uptimeMillis();
                try {
                    outBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                    boolean isNatural = DadaJpegSaver.isNaturalStyleActive(ctx);
                    int[] stats = new int[6];
                    boolean ok = nativeMergeToBitmap(handle, outBmp, macroFlag, isNatural, stats);
                    long dt = SystemClock.uptimeMillis() - t0;
                    if (!ok) {
                        Log.e(TAG, "MergeFailed[sid=" + sid + "]: frames=" + count + " dt=" + dt + "ms");
                        outBmp.recycle();
                        return;
                    }
                    int orient = (sOrientation >= 0) ? sOrientation : 90;
                    Log.i(TAG, "MergeReady[sid=" + sid + "]: " + w + "x" + h
                            + " frames=" + stats[0] + " ref=" + stats[1]
                            + " align=" + stats[2] + "ms merge=" + stats[3] + "ms clarity=" + stats[4]
                            + "ms finalSig=" + String.format(java.util.Locale.US, "%.2f", stats[5] / 100.0f)
                            + " orient=" + orient + " totalMs=" + dt);
                    DadaJpegSaver.saveProcessedBitmap(ctx, outBmp, orient, firstTs, true);
                    outBmp = null; // owned & recycled by saveProcessedBitmap
                } catch (Throwable t) {
                    Log.e(TAG, "submitMergeTask[sid=" + sid + "] failed", t);
                } finally {
                    if (outBmp != null && !outBmp.isRecycled()) {
                        outBmp.recycle();
                    }
                }
            }
        });
    }
}
