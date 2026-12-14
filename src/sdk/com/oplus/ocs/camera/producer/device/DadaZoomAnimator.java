package com.oplus.ocs.camera.producer.device;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

/**
 * Strictly monotonic, zero-bounce 60 Hz hardware CONTROL_ZOOM_RATIO interpolator
 * for Xiaomi 15 (dada) CamX SAT logical camera 0 across Photo (30fps & 60fps) AND Video modes.
 *
 * v9.6 Sprint 5 Pass 3:
 * - Zero GPU zoomScale = dispZoom/resZoom division (CamX stamps CaptureResult.CONTROL_ZOOM_RATIO
 *   1-2 frames ahead of BPS/IFE crop output -> GPU division caused 1-frame bounce-back on zoom-in
 *   and 1-frame 4x over-zoom on zoom-out).
 * - Pure strictly monotonic hardware CONTROL_ZOOM_RATIO easing (100% smooth in Photo 30fps,
 *   Photo 60fps, AND Video preview + recorded MP4, mathematically incapable of bouncing back!).
 * - Instant optical lens trigger at t=0 for direct cross-lens hops (2x<->2.6x, 1x<->0.6x, 2.6x->0.6x)
 *   and smart 2-phase glide for multi-stop cross-lens hops (2.6x->1x triggers 2.0x at t=0 then glides 2.0->1.0).
 * - Zero extra threads, zero polling loops.
 */
public final class DadaZoomAnimator {
    private static final String TAG = "DadaZoomAnim";
    private static final long FRAME_MS = 16L;

    private static Handler sAnimHandler;
    private static Runnable sPendingStep;
    private static volatile boolean sAnimating = false;
    private static volatile boolean sExternalSmoothZoom = false;

    private static volatile float sStartRatio = 1.0f;
    private static volatile float sCurrentRatio = 1.0f;
    private static volatile float sTargetRatio = 1.0f;
    private static volatile float sLastHalRatio = 1.0f;
    private static volatile long sStartTimeMs = 0L;
    private static volatile long sDurationMs = 185L;

    private static long sNextTickMs = 0L;
    private static long sLastRequestMs = 0L;
    private static Camera2Impl sActiveCam = null;
    private static Handler sCallbackHandler = null;
    private static int sStepCount = 0;

    private DadaZoomAnimator() {}

    public static boolean isAnimating() {
        return sAnimating;
    }

    /**
     * Coordinated with DadaSmoothZoom (OFlow Photo-mode Bezier-log handoff, credit @naten_e_mire):
     * while external UI-driven 120Hz smooth zoom is active, pass every zoom step straight to HAL
     * without double-easing. Video/Master/Portrait remain driven by DadaZoomAnimator untouched.
     */
    public static void setExternalSmoothZoomActive(boolean active) {
        sExternalSmoothZoom = active;
        if (active) {
            cancel();
        }
    }

    /**
     * Always false in Sprint 5 Pass 3: never apply unsynchronized GPU zoomScale = dispZoom/resZoom
     * on top of CamX hardware frames. DadaPreviewStyle still keeps exact SENSOR_TIMESTAMP-synced
     * TELE_PARALLAX_SCALE alignment for Tele ("4") frames.
     */
    public static boolean isGpuZoomActive() {
        return false;
    }

    public static float getDisplayZoomRatio() {
        return sCurrentRatio;
    }

    public static float getDisplayZoomRatioForRes(float resZoom) {
        return (resZoom > 0.50f) ? resZoom : sCurrentRatio;
    }

    public static void cancel() {
        if (sAnimHandler != null && sPendingStep != null) {
            sAnimHandler.removeCallbacks(sPendingStep);
        }
        sPendingStep = null;
        sAnimating = false;
        sActiveCam = null;
        sCallbackHandler = null;
    }

    public static void reset() {
        cancel();
        sStartRatio = 1.0f;
        sCurrentRatio = 1.0f;
        sTargetRatio = 1.0f;
        sLastHalRatio = 1.0f;
        sLastRequestMs = 0L;
    }

    public static float onStillCaptureZoom(float rawTarget) {
        if (sAnimating) {
            float finalTarget = (rawTarget > 0.0f) ? rawTarget : sTargetRatio;
            cancel();
            sCurrentRatio = finalTarget;
            sTargetRatio = finalTarget;
            sLastHalRatio = finalTarget;
            return finalTarget;
        }
        return rawTarget;
    }

    public static float onPreviewZoomRequest(Camera2Impl cam, float rawTarget, Handler cbHandler) {
        if (cam == null || !cam.dadaCanAnimateZoom()) {
            cancel();
            if (rawTarget > 0.0f) {
                sCurrentRatio = rawTarget;
                sTargetRatio = rawTarget;
                sLastHalRatio = rawTarget;
            }
            return rawTarget;
        }

        float target = clampZoom(rawTarget);
        long now = SystemClock.uptimeMillis();
        long dtReq = now - sLastRequestMs;
        sLastRequestMs = now;

        // Pass 120Hz OFlow Photo-mode smooth zoom frames directly to HAL (zero double-easing)
        if (sExternalSmoothZoom) {
            cancel();
            sCurrentRatio = target;
            sTargetRatio = target;
            sLastHalRatio = target;
            return target;
        }

        // Ignore duplicate/trailing AE/AF/UI requests for the exact same in-flight target
        if (sAnimating && sActiveCam == cam && Math.abs(target - sTargetRatio) < 0.002f) {
            return sLastHalRatio;
        }

        float cur = sCurrentRatio;
        if (cur < 0.6f || cur > 30.0f) {
            cur = 1.0f;
        }
        float diff = Math.abs(target - cur);

        // Tiny delta or continuous pinch/wheel scrub stream: apply directly (0ms scrub lag)
        if (diff < 0.015f || (diff < 0.12f && dtReq <= 60L)) {
            cancel();
            sCurrentRatio = target;
            sTargetRatio = target;
            sLastHalRatio = target;
            return target;
        }

        Looper looper = Looper.myLooper();
        if (looper == null) {
            cancel();
            sCurrentRatio = target;
            sTargetRatio = target;
            sLastHalRatio = target;
            return target;
        }

        if (sAnimHandler == null || sAnimHandler.getLooper() != looper) {
            cancel();
            sAnimHandler = new Handler(looper);
        } else if (sPendingStep != null) {
            sAnimHandler.removeCallbacks(sPendingStep);
            sPendingStep = null;
        }

        // Direct single-hop cross-lens transitions (instant 0ms optical handoff, zero bounce):
        // - 2.0x <-> 2.6x (Main <-> Tele)
        // - 1.0x <-> 0.6x (Main <-> UW)
        // - 2.6x -> 0.6x (Tele -> UW)
        boolean directOpticalHop =
                (cur >= 1.90f && cur < 2.50f && target >= 2.50f && target <= 2.75f)
                || (cur >= 2.50f && target >= 1.90f && target < 2.50f)
                || (cur <= 1.05f && cur >= 0.95f && target <= 0.65f)
                || (cur <= 0.65f && target >= 0.95f && target <= 1.05f)
                || (cur >= 2.50f && target <= 0.65f);

        if (directOpticalHop) {
            cancel();
            sCurrentRatio = target;
            sTargetRatio = target;
            sLastHalRatio = target;
            Log.i(TAG, "direct-optical " + round3(cur) + " -> " + round3(target));
            return target;
        }

        // Multi-stop smooth monotonic hardware interpolation (60 Hz paced HAL steps):
        // - 1x <-> 2x: pure smooth hardware curve over 185ms
        // - 1x -> 2.6x: smooth hardware curve 1.0 -> 2.6 over 200ms (Tele hands off smoothly at ~2.5x)
        // - 2.6x -> 1x: starts at 2.0x on tick 0 (triggers Tele->Main immediately) then eases 2.0 -> 1.0 over 185ms
        // - 0.6x -> 2.0x/2.6x: starts at 1.0x on tick 0 (triggers UW->Main immediately) then eases 1.0 -> target
        float animStart = cur;
        if (cur >= 2.50f && target < 1.90f) {
            animStart = 2.0f;
        } else if (cur <= 0.65f && target > 1.05f) {
            animStart = 1.0f;
        }

        float animDiff = Math.abs(target - animStart);
        long dur = (animDiff >= 1.2f) ? 200L : ((animDiff >= 0.40f) ? 185L : 120L);

        sActiveCam = cam;
        sCallbackHandler = cbHandler;
        sStartRatio = animStart;
        sTargetRatio = target;
        sDurationMs = dur;
        sStartTimeMs = now;
        sAnimating = true;
        sNextTickMs = now + FRAME_MS;
        sStepCount = 1;

        float firstHal = (animStart != cur) ? animStart : interpSmoothLog(animStart, target, 0.14f);
        sCurrentRatio = firstHal;
        sLastHalRatio = firstHal;

        Log.i(TAG, "start " + round3(cur) + " -> " + round3(target) + " dur=" + dur
                + "ms firstHal=" + round3(firstHal) + " [monotonic-hw]");

        final Runnable stepRunnable = new Runnable() {
            @Override
            public void run() {
                if (!sAnimating || sActiveCam == null) {
                    return;
                }
                long nowMs = SystemClock.uptimeMillis();
                long elapsed = nowMs - sStartTimeMs;
                if (elapsed >= sDurationMs) {
                    float finalVal = sTargetRatio;
                    Camera2Impl targetCam = sActiveCam;
                    Handler targetCb = sCallbackHandler;
                    boolean needFinalHal = Math.abs(sLastHalRatio - finalVal) > 0.002f;
                    int steps = sStepCount + (needFinalHal ? 1 : 0);
                    sCurrentRatio = finalVal;
                    sLastHalRatio = finalVal;
                    sAnimating = false;
                    sPendingStep = null;
                    if (needFinalHal) {
                        targetCam.dadaApplyAnimatedZoom(finalVal, targetCb);
                    }
                    Log.i(TAG, "done target=" + round3(finalVal) + " halSteps=" + steps);
                    return;
                }
                float t = (float) elapsed / (float) sDurationMs;
                if (t < 0.0f) t = 0.0f;
                if (t > 1.0f) t = 1.0f;
                float halVal = interpSmoothLog(sStartRatio, sTargetRatio, t);
                // Enforce strict monotonicity so hardware zoom can never jitter backward by even 0.001x
                if (sTargetRatio > sStartRatio && halVal < sLastHalRatio) {
                    halVal = sLastHalRatio;
                } else if (sTargetRatio < sStartRatio && halVal > sLastHalRatio) {
                    halVal = sLastHalRatio;
                }
                if (Math.abs(halVal - sLastHalRatio) >= 0.012f) {
                    sCurrentRatio = halVal;
                    sLastHalRatio = halVal;
                    sStepCount++;
                    if (!sActiveCam.dadaApplyAnimatedZoom(halVal, sCallbackHandler)) {
                        cancel();
                        return;
                    }
                }

                if (sAnimHandler != null && sAnimating) {
                    sNextTickMs += FRAME_MS;
                    if (sNextTickMs <= nowMs) {
                        sNextTickMs = nowMs + FRAME_MS;
                    }
                    sAnimHandler.postAtTime(this, sNextTickMs);
                }
            }
        };
        sPendingStep = stepRunnable;
        sAnimHandler.postAtTime(stepRunnable, sNextTickMs);
        return firstHal;
    }

    private static float clampZoom(float v) {
        if (v < 0.6f) return 0.6f;
        if (v > 30.0f) return 30.0f;
        return v;
    }

    private static float interpSmoothLog(float start, float end, float t) {
        double td = (double) t;
        double inv = 1.0 - td;
        double cubicOut = 1.0 - inv * inv * inv;
        double sCurve = 0.5 * (1.0 - Math.cos(Math.PI * td));
        double eased = 0.65 * cubicOut + 0.35 * sCurve;
        double ratio = (double) start * Math.pow((double) end / (double) start, eased);
        return clampZoom((float) ratio);
    }

    private static float round3(float v) {
        return Math.round(v * 1000.0f) / 1000.0f;
    }
}
