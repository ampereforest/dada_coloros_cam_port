package com.oplus.ocs.camera.producer.device;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

/**
 * Strictly monotonic, zero-bounce 60 Hz hardware CONTROL_ZOOM_RATIO interpolator
 * for Xiaomi 15 (dada) CamX SAT logical camera 0 across Photo (30fps & 60fps) AND Video modes.
 *
 * v9.9 Sprint 21:
 * - Removed directOpticalHop instant 0ms teleports so Video & fallback zoom switches across
 *   0.6x <-> 1x <-> 2x <-> 2.6x ALWAYS interpolate smoothly with zero instant jump!
 * - Tele->Wide zoom-out (start >= 2.50, target < 2.50) kicks immediately to max(target, 2.22x)
 *   at t=0 so CamX SAT wakes Wide immediately, then eases smoothly to target.
 * - Wide->Tele zoom-in (start < 2.50, target >= 2.52) glides smoothly and commits exact target
 *   once within 0.025x so CamX SAT locks Tele promptly without resetting its switch timer.
 * - Coordinates with DadaSmoothZoom (pass-through when UI smooth zoom is active).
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
    private static volatile long sDurationMs = 260L;

    private static long sNextTickMs = 0L;
    private static long sLastRequestMs = 0L;
    private static Camera2Impl sActiveCam = null;
    private static Handler sCallbackHandler = null;
    private static int sStepCount = 0;

    private DadaZoomAnimator() {}

    public static boolean isAnimating() {
        return sAnimating;
    }

    public static void setExternalSmoothZoomActive(boolean active) {
        sExternalSmoothZoom = active;
        if (active) {
            cancel();
        }
    }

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

        // Pass UI-driven DadaSmoothZoom frames directly to HAL (zero double-easing)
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

        // Smooth hardware interpolation across ALL lens switches (0.6x <-> 1x <-> 2x <-> 2.6x):
        // - Tele -> Wide (start >= 2.50, target < 2.50): kick to max(target, 2.22x) at t=0
        //   to immediately wake Wide, then glide smoothly to target.
        // - UW -> Wide (start <= 0.68, target >= 0.95): start from min(target, 0.72x) at t=0.
        // - Wide -> Tele (start < 2.50, target >= 2.52): glide smoothly to 2.60x with decisive lock-in.
        final boolean isTeleToWide = (cur >= 2.50f && target < 2.50f);
        final boolean isWideToTele = (cur < 2.50f && target >= 2.52f);
        final boolean isUwToHigher = (cur <= 0.68f && target >= 0.95f);

        float animStart = cur;
        if (isTeleToWide) {
            animStart = Math.max(target, 2.22f);
        } else if (isUwToHigher) {
            animStart = Math.min(target, 0.72f);
        }

        double absLog = Math.abs(Math.log((double) target / (double) Math.max(0.6f, cur)));
        long dur;
        if (isWideToTele) {
            dur = (absLog <= 0.35d) ? 220L : ((absLog <= 1.05d) ? 290L : 340L);
        } else if (isTeleToWide) {
            dur = (target >= 1.85f) ? 240L : ((target >= 0.90f) ? 350L : 390L);
        } else {
            dur = (absLog <= 0.35d) ? 230L : ((absLog <= 0.80d) ? 280L : 340L);
        }

        sActiveCam = cam;
        sCallbackHandler = cbHandler;
        sStartRatio = animStart;
        sTargetRatio = target;
        sDurationMs = dur;
        sStartTimeMs = now;
        sAnimating = true;
        sNextTickMs = now + FRAME_MS;
        sStepCount = 1;

        float firstHal = (animStart != cur) ? animStart : interpSmoothLog(animStart, target, 0.12f);
        sCurrentRatio = firstHal;
        sLastHalRatio = firstHal;

        Log.i(TAG, "start " + round3(cur) + " -> " + round3(target) + " dur=" + dur
                + "ms firstHal=" + round3(firstHal) + " [smooth-hw-all]");

        final Runnable stepRunnable = new Runnable() {
            @Override
            public void run() {
                if (!sAnimating || sActiveCam == null) {
                    return;
                }
                long nowMs = SystemClock.uptimeMillis();
                long elapsed = nowMs - sStartTimeMs;
                if (elapsed >= sDurationMs) {
                    finishAnim();
                    return;
                }
                float t = (float) elapsed / (float) sDurationMs;
                if (t < 0.0f) t = 0.0f;
                if (t > 1.0f) t = 1.0f;
                float halVal = interpSmoothLog(sStartRatio, sTargetRatio, t);

                // Decisive Wide->Tele target lock-in so CamX SAT doesn't reset its switch timer
                if (isWideToTele && halVal >= sTargetRatio - 0.025f) {
                    finishAnim();
                    return;
                }

                // Enforce strict monotonicity
                if (sTargetRatio > sStartRatio && halVal < sLastHalRatio) {
                    halVal = sLastHalRatio;
                } else if (sTargetRatio < sStartRatio && halVal > sLastHalRatio) {
                    halVal = sLastHalRatio;
                }
                if (Math.abs(halVal - sLastHalRatio) >= 0.010f) {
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

            private void finishAnim() {
                float finalVal = sTargetRatio;
                Camera2Impl targetCam = sActiveCam;
                Handler targetCb = sCallbackHandler;
                boolean needFinalHal = Math.abs(sLastHalRatio - finalVal) > 0.002f;
                int steps = sStepCount + (needFinalHal ? 1 : 0);
                sCurrentRatio = finalVal;
                sLastHalRatio = finalVal;
                sAnimating = false;
                sPendingStep = null;
                if (needFinalHal && targetCam != null) {
                    targetCam.dadaApplyAnimatedZoom(finalVal, targetCb);
                }
                Log.i(TAG, "done target=" + round3(finalVal) + " halSteps=" + steps);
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
        double eased = 0.50 * cubicOut + 0.50 * sCurve;
        double ratio = (double) start * Math.pow((double) end / (double) start, eased);
        return clampZoom((float) ratio);
    }

    private static float round3(float v) {
        return Math.round(v * 1000.0f) / 1000.0f;
    }
}
