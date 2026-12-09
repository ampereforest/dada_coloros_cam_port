package com.oplus.ocs.camera.producer.device;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

/**
 * Zero-lag resZoom-synced GPU log-space CONTROL_ZOOM_RATIO interpolator for Xiaomi 15 (dada)
 * CamX SAT logical camera 0 across both 30fps and 60fps Viewfinder FPS modes.
 *
 * - Cross-lens transitions (UW 0.6x <-> Main 1x/2x <-> Tele 2.6x) send target zoom to HAL
 *   immediately at t=0 (eliminates ~230-300ms HAL ramp delay before CamX starts physical switch).
 * - Zoom-IN: GPU crops immediately at t=0ms (0ms perceived delay) and HOLDS dispZoom=target
 *   until CamX resZoom actually converges (>= target*0.97, up to 850ms cap) -> zero jump-back!
 * - Zoom-OUT: arms pending un-crop and latches sUncropStartMs on the EXACT GL frame when the
 *   first wider HAL frame (resZoom < start*0.95) arrives, then smoothly eases scale down to 1.000x
 *   over ~195ms -> zero 1-frame snap even across 400-600ms Tele->Main physical switches!
 * - Zero extra threads, zero polling loops.
 */
public final class DadaZoomAnimator {
    private static final String TAG = "DadaZoomAnim";
    private static final long FRAME_MS = 16L;
    private static final long ZOOM_IN_HOLD_MAX_MS = 850L;
    private static final long ZOOM_OUT_WAIT_MAX_MS = 950L;

    private static Handler sAnimHandler;
    private static Runnable sPendingStep;
    private static volatile boolean sAnimating = false;
    private static volatile boolean sZoomInHold = false;
    private static volatile boolean sPendingUncrop = false;

    private static volatile float sStartRatio = 1.0f;
    private static volatile float sCurrentRatio = 1.0f;
    private static volatile float sTargetRatio = 1.0f;
    private static volatile float sLastHalRatio = 1.0f;
    private static volatile long sStartTimeMs = 0L;
    private static volatile long sDurationMs = 195L;
    private static volatile long sHoldUntilMs = 0L;

    // resZoom-synced zoom-OUT un-crop state (latched on GL thread when first wider HAL frame lands)
    private static volatile float sUncropFrom = 1.0f;
    private static volatile float sUncropTarget = 1.0f;
    private static volatile long sUncropArmedMs = 0L;
    private static volatile long sUncropStartMs = 0L;
    private static volatile long sUncropDurMs = 195L;

    private static long sNextTickMs = 0L;
    private static long sLastRequestMs = 0L;
    private static Camera2Impl sActiveCam = null;
    private static Handler sCallbackHandler = null;
    private static int sStepCount = 0;

    private DadaZoomAnimator() {}

    public static boolean isAnimating() {
        return sAnimating;
    }

    public static boolean isGpuZoomActive() {
        long now = SystemClock.uptimeMillis();
        if (sAnimating) return true;
        if (sZoomInHold) {
            if (now <= sHoldUntilMs) return true;
            sZoomInHold = false;
        }
        if (sPendingUncrop) {
            long st = sUncropStartMs;
            if (st == 0L) {
                if ((now - sUncropArmedMs) <= ZOOM_OUT_WAIT_MAX_MS) return true;
                sPendingUncrop = false;
            } else {
                if ((now - st) <= sUncropDurMs) return true;
                sPendingUncrop = false;
            }
        }
        return false;
    }

    public static float getDisplayZoomRatio() {
        return getDisplayZoomRatioForRes(-1.0f);
    }

    /**
     * Lock-free continuous log-space display zoom ratio synchronized against the actual
     * hardware frame's resZoom (reported by CaptureResult on the GL render thread).
     */
    public static float getDisplayZoomRatioForRes(float resZoom) {
        long now = SystemClock.uptimeMillis();

        if (sPendingUncrop) {
            float from = sUncropFrom;
            float to = sUncropTarget;
            long st = sUncropStartMs;
            if (st == 0L) {
                if ((now - sUncropArmedMs) > ZOOM_OUT_WAIT_MAX_MS) {
                    sPendingUncrop = false;
                    return to;
                }
                // Wait for the EXACT first wider HAL frame before starting un-crop ease!
                if (resZoom > 0.50f && resZoom < from * 0.955f) {
                    sUncropStartMs = now;
                    Log.i(TAG, "uncrop latch: resZoom=" + round3(resZoom) + " easing " + round3(from)
                            + " -> " + round3(to) + " over " + sUncropDurMs + "ms (wait="
                            + (now - sUncropArmedMs) + "ms)");
                    return from;
                }
                return (resZoom > 0.50f) ? resZoom : from;
            }
            long el = now - st;
            long dur = sUncropDurMs;
            if (dur <= 0L || el >= dur) {
                sPendingUncrop = false;
                return to;
            }
            float t = (float) el / (float) dur;
            return interpSmoothLog(from, to, t);
        }

        if (sAnimating) {
            long dur = sDurationMs;
            if (dur <= 0L) return sTargetRatio;
            long elapsed = now - sStartTimeMs;
            if (elapsed <= 0L) return sStartRatio;
            if (elapsed >= dur) return sTargetRatio;
            float t = (float) elapsed / (float) dur;
            return interpSmoothLog(sStartRatio, sTargetRatio, t);
        }

        if (sZoomInHold) {
            float tgt = sTargetRatio;
            if (now > sHoldUntilMs || (resZoom > 0.50f && resZoom >= tgt * 0.975f)) {
                sZoomInHold = false;
                return tgt;
            }
            return tgt;
        }

        return sTargetRatio;
    }

    public static void cancel() {
        if (sAnimHandler != null && sPendingStep != null) {
            sAnimHandler.removeCallbacks(sPendingStep);
        }
        sPendingStep = null;
        sAnimating = false;
        sZoomInHold = false;
        sPendingUncrop = false;
        sUncropStartMs = 0L;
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
        sHoldUntilMs = 0L;
    }

    public static float onStillCaptureZoom(float rawTarget) {
        if (sAnimating || sZoomInHold || sPendingUncrop) {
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

        // If already animating / waiting on this exact same target (e.g. AE/AF refresh), keep running!
        if ((sAnimating || sPendingUncrop) && sActiveCam == cam && Math.abs(target - sTargetRatio) < 0.002f) {
            return sLastHalRatio;
        }

        float cur = (sAnimating || sPendingUncrop) ? getDisplayZoomRatio() : sCurrentRatio;
        if (cur < 0.6f || cur > 10.0f) {
            cur = 1.0f;
        }
        float diff = Math.abs(target - cur);

        // Tiny delta or continuous pinch/wheel drag stream: apply immediately (zero scrub lag)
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

        boolean zoomOut = target < cur;
        boolean upToTele = (cur < 2.25f && target >= 2.50f);
        boolean downFromTele = (cur >= 2.50f && target < 2.25f);
        boolean crossUw = (cur < 0.95f && target >= 0.95f) || (cur >= 0.95f && target < 0.95f);
        boolean crossLens = upToTele || downFromTele || crossUw;

        long dur;
        if (upToTele) {
            dur = (diff >= 1.2f) ? 235L : 195L;
        } else if (downFromTele) {
            dur = (diff >= 1.2f) ? 225L : 195L;
        } else if (crossUw) {
            dur = (diff >= 1.2f) ? 235L : 200L;
        } else if (diff >= 0.40f) {
            dur = 185L;
        } else {
            dur = 120L;
        }

        sActiveCam = cam;
        sCallbackHandler = cbHandler;
        sStartRatio = cur;
        sTargetRatio = target;
        sDurationMs = dur;
        sStartTimeMs = now;
        sZoomInHold = false;
        sPendingUncrop = false;
        sUncropStartMs = 0L;

        // CASE 1: Zoom-OUT (2.6x->2x, 2.6x->1x, 2x->1x, 2x->0.6x, 1x->0.6x)
        // Send target IMMEDIATELY to HAL on millisecond 0 (1 single HAL commit!) and arm resZoom-synced
        // GPU un-crop so the smooth ease begins on the EXACT frame the wider sensor/crop lands!
        if (zoomOut && (cur / target <= 3.5f)) {
            sAnimating = false;
            sPendingUncrop = true;
            sUncropFrom = cur;
            sUncropTarget = target;
            sUncropArmedMs = now;
            sUncropStartMs = 0L;
            sUncropDurMs = dur;
            sCurrentRatio = target;
            sLastHalRatio = target;
            Log.i(TAG, "start " + round3(cur) + " -> " + round3(target) + " dur=" + dur
                    + "ms firstHal=" + round3(target) + " [synced-uncrop]");
            return target;
        }

        // CASE 2: Zoom-IN across physical lens boundary (1x->2.6x, 2x->2.6x, 0.6x->1x, 0.6x->2x)
        // Send target IMMEDIATELY to HAL on tick 0 so Tele/Main switch starts ~230ms sooner while GPU
        // immediately eases cur -> target and HOLDS target until CamX resZoom converges!
        if (!zoomOut && crossLens) {
            sAnimating = true;
            sZoomInHold = true;
            sHoldUntilMs = now + dur + ZOOM_IN_HOLD_MAX_MS;
            sCurrentRatio = target;
            sLastHalRatio = target;
            sStepCount = 1;
            Log.i(TAG, "start " + round3(cur) + " -> " + round3(target) + " dur=" + dur
                    + "ms firstHal=" + round3(target) + " [direct-cross-in+hold]");
            final Runnable endMarker = new Runnable() {
                @Override
                public void run() {
                    sAnimating = false;
                    sPendingStep = null;
                    Log.i(TAG, "done target=" + round3(sTargetRatio) + " halSteps=1 [holding-until-resZoom]");
                }
            };
            sPendingStep = endMarker;
            sAnimHandler.postAtTime(endMarker, now + dur);
            return target;
        }

        // CASE 3: Same-lens Zoom-IN (e.g. 1x -> 2x) or huge zoom-OUT (>3.5x)
        // Immediate 0ms GPU curve + 60Hz paced HAL commit + brief resZoom hold for crisp handoff.
        sAnimating = true;
        sZoomInHold = !zoomOut;
        sHoldUntilMs = now + dur + 260L;
        sNextTickMs = now + FRAME_MS;
        sStepCount = 1;
        float firstHal = interpSmoothLog(cur, target, zoomOut ? 0.45f : 0.20f);
        sCurrentRatio = cur;
        sLastHalRatio = firstHal;

        Log.i(TAG, "start " + round3(cur) + " -> " + round3(target) + " dur=" + dur
                + "ms firstHal=" + round3(firstHal));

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
                float disp = interpSmoothLog(sStartRatio, sTargetRatio, t);
                sCurrentRatio = disp;

                float tHal = (sTargetRatio < sStartRatio)
                        ? Math.min(1.0f, t * 1.55f + 0.35f)
                        : Math.min(1.0f, t * 1.10f + 0.10f);
                float halVal = interpSmoothLog(sStartRatio, sTargetRatio, tHal);
                if (Math.abs(halVal - sLastHalRatio) >= 0.012f) {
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
        if (v > 10.0f) return 10.0f;
        return v;
    }

    private static float interpSmoothLog(float start, float end, float t) {
        double td = (double) t;
        double inv = 1.0 - td;
        double cubicOut = 1.0 - inv * inv * inv;
        double sCurve = 0.5 * (1.0 - Math.cos(Math.PI * td));
        double eased = 0.72 * cubicOut + 0.28 * sCurve;
        double ratio = (double) start * Math.pow((double) end / (double) start, eased);
        return clampZoom((float) ratio);
    }

    private static float round3(float v) {
        return Math.round(v * 1000.0f) / 1000.0f;
    }
}
