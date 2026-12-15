package com.oplus.camera.feature.zoom.ui;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.TimeInterpolator;
import android.animation.ValueAnimator;
import android.os.SystemClock;
import android.util.Log;

import com.oplus.camera.common.gl.DadaPreviewStyle;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Locale;
import java.util.WeakHashMap;

/**
 * Rootless native Photo + Video zero-delay 120 Hz GPU-bridged smooth zoom handoff for
 * OplusCamera on Xiaomi 15 (dada).
 *
 * Credit: Original OFlow Photo-mode smooth zoom curve & ZoomUIManager (m2.a0) /
 * ZoomAnimatorUtil (w.a) hook architecture by @naten_e_mire (yamada-oplus-zoom-handoff).
 *
 * v9.9 Sprint 24 overhaul:
 * - Zero tap-to-zoom delay & 120 Hz silky transitions: on every pill tap, arms
 *   DadaPreviewStyle.startGpuZoom() immediately at t=0ms with an on-demand Choreographer
 *   GLRootView repaint pump (0% idle cost), interpolating GPU uTextureMatrix at 120 Hz
 *   even when CamX photo AE runs at 15-30 fps indoors.
 * - Zero framing jumps across ALL lens switches (0.6x <-> 1x <-> 2x <-> 2.6x, 0.6x <-> 2.6x):
 *   unified optical scale continuity (UW 1.095x -> Wide 1.0x -> Tele 1.11x) locked to exact
 *   SENSOR_TIMESTAMP frames in DadaPreviewStyle.adjustTextureMatrix().
 * - Instant HAL target pre-wake on non-recording zoom-outs (t=0ms) so CamX delivers wider FOV
 *   immediately while GPU un-crops smoothly at 120 Hz; early boundary triggers on zoom-ins
 *   (0.6x->1x, 0.6x->2.6x, 1x/2x->2.6x) eliminating 350-540ms stalls & late snaps.
 * - Active Video recording (DadaTelemetry.sIsVideoRecording == true) preserves smooth 60 Hz
 *   hardware CONTROL_ZOOM_RATIO steps so recorded 60.0 fps MP4 video has zero jumps.
 */
public final class DadaSmoothZoom {
    private static final String TAG = "DadaSmoothZoom";
    private static final String PHOTO_MODE = "common";
    private static final String VIDEO_MODE = "commonVideo";

    private static final WeakHashMap<ValueAnimator, StockSpec> sStockSpecs = new WeakHashMap<ValueAnimator, StockSpec>();
    private static final WeakHashMap<ValueAnimator, Boolean> sHookedUtilAnims = new WeakHashMap<ValueAnimator, Boolean>();
    private static final WeakHashMap<Object, ValueAnimator> sActiveAnimators = new WeakHashMap<Object, ValueAnimator>();
    private static final WeakHashMap<Object, Float> sActiveRatios = new WeakHashMap<Object, Float>();
    private static final ThreadLocal<Boolean> sBypassA0 = new ThreadLocal<Boolean>() {
        @Override
        protected Boolean initialValue() {
            return Boolean.FALSE;
        }
    };

    private static volatile boolean sReflectInit = false;
    private static Field sCallbackField;
    private static Field sAnimatorField;
    private static Field sUiManagerField;
    private static Field sPresenterField;
    private static Field sCurrentZoomField;
    private static Method sModeNameMethod;
    private static Method sA0Method;
    private static Method sQMethod;
    private static Method sOverrideDurationScaleMethod;
    private static volatile boolean sExtInit = false;
    private static Method sSetExternalActiveMethod;
    private static Field sVideoRecField;
    private static int sExternalActiveCount = 0;

    private static final LinearTimeInterpolator LINEAR_INTERPOLATOR = new LinearTimeInterpolator();

    private DadaSmoothZoom() {}

    private static final class StockSpec {
        final long durationMs;
        final TimeInterpolator interpolator;

        StockSpec(long durationMs, TimeInterpolator interpolator) {
            this.durationMs = durationMs;
            this.interpolator = interpolator;
        }
    }

    private static final class LinearTimeInterpolator implements TimeInterpolator {
        @Override
        public float getInterpolation(float input) {
            return input;
        }
    }

    private static final class DadaLogInterpolator implements TimeInterpolator {
        private final double start;
        private final double target;

        DadaLogInterpolator(double start, double target) {
            this.start = start;
            this.target = target;
        }

        @Override
        public float getInterpolation(float input) {
            return (float) smoothLogFraction(input, start, target);
        }
    }

    private static final class ExternalZoomSyncListener extends AnimatorListenerAdapter {
        private boolean mAcquired = false;

        @Override
        public void onAnimationStart(Animator animation) {
            if (animation instanceof ValueAnimator) {
                ValueAnimator va = (ValueAnimator) animation;
                if (va.getInterpolator() instanceof DadaLogInterpolator) {
                    if (!mAcquired) {
                        mAcquired = true;
                        acquireExternal();
                    }
                }
            }
        }

        @Override
        public void onAnimationCancel(Animator animation) {
            if (mAcquired) {
                mAcquired = false;
                releaseExternal();
            }
        }

        @Override
        public void onAnimationEnd(Animator animation) {
            if (mAcquired) {
                mAcquired = false;
                releaseExternal();
            }
        }
    }

    private static void ensureReflect(Object uiOrUtil) {
        if (sReflectInit) return;
        synchronized (DadaSmoothZoom.class) {
            if (sReflectInit) return;
            try {
                ClassLoader cl = (uiOrUtil != null)
                        ? uiOrUtil.getClass().getClassLoader()
                        : DadaSmoothZoom.class.getClassLoader();
                Class<?> animUtilClass = Class.forName("com.oplus.camera.feature.zoom.ui.w", false, cl);
                Class<?> callbackClass = Class.forName("com.oplus.camera.feature.zoom.ui.e2", false, cl);
                Class<?> uiManagerClass = Class.forName("com.oplus.camera.feature.zoom.ui.m2", false, cl);
                Class<?> presenterClass = Class.forName("jl.h0", false, cl);

                sCallbackField = animUtilClass.getDeclaredField("b");
                sCallbackField.setAccessible(true);
                sAnimatorField = animUtilClass.getDeclaredField("c");
                sAnimatorField.setAccessible(true);

                sUiManagerField = callbackClass.getDeclaredField("a");
                sUiManagerField.setAccessible(true);
                sPresenterField = uiManagerClass.getDeclaredField("F0");
                sPresenterField.setAccessible(true);
                sCurrentZoomField = uiManagerClass.getDeclaredField("k");
                sCurrentZoomField.setAccessible(true);

                sModeNameMethod = findMethod(presenterClass, "k");
                sA0Method = uiManagerClass.getDeclaredMethod("a0", float.class, boolean.class);
                sA0Method.setAccessible(true);
                sQMethod = uiManagerClass.getDeclaredMethod(
                        "q", float.class, float.class, boolean.class, boolean.class, boolean.class, boolean.class);
                sQMethod.setAccessible(true);

                try {
                    sOverrideDurationScaleMethod = ValueAnimator.class.getMethod("overrideDurationScale", float.class);
                    sOverrideDurationScaleMethod.setAccessible(true);
                } catch (Throwable ignored) {
                    sOverrideDurationScaleMethod = null;
                }
                sReflectInit = true;
                Log.i(TAG, "DadaSmoothZoom Sprint24 120Hz GPU-bridged reflection initialized");
            } catch (Throwable t) {
                Log.w(TAG, "ensureReflect failed: " + t);
            }
        }
    }

    private static void ensureExternalLinks() {
        if (sExtInit) return;
        sExtInit = true;
        try {
            Class<?> za = Class.forName("com.oplus.ocs.camera.producer.device.DadaZoomAnimator");
            Method m = za.getMethod("setExternalSmoothZoomActive", boolean.class);
            m.setAccessible(true);
            sSetExternalActiveMethod = m;
        } catch (Throwable t) {
            Log.w(TAG, "DadaZoomAnimator coordination unavailable: " + t);
        }
        try {
            Class<?> tel = Class.forName("com.oplus.ocs.camera.common.util.DadaTelemetry");
            sVideoRecField = tel.getField("sIsVideoRecording");
        } catch (Throwable ignored) {}
    }

    private static boolean isActiveVideoRecording(boolean isVideoMode) {
        if (!isVideoMode) return false;
        ensureExternalLinks();
        if (sVideoRecField != null) {
            try {
                return sVideoRecField.getBoolean(null);
            } catch (Throwable ignored) {}
        }
        return true; // safe fallback when in Video mode
    }

    private static synchronized void acquireExternal() {
        sExternalActiveCount++;
        if (sExternalActiveCount == 1) {
            setExternalZoomAnimatorFlag(true);
        }
    }

    private static synchronized void releaseExternal() {
        if (sExternalActiveCount > 0) {
            sExternalActiveCount--;
            if (sExternalActiveCount == 0) {
                setExternalZoomAnimatorFlag(false);
            }
        }
    }

    private static void setExternalZoomAnimatorFlag(boolean active) {
        ensureExternalLinks();
        if (sSetExternalActiveMethod != null) {
            try {
                sSetExternalActiveMethod.invoke(null, Boolean.valueOf(active));
            } catch (Throwable ignored) {}
        }
    }

    /**
     * Hooked into ZoomUIManager (m2.a0(FZ)Z):
     * Fires 120 Hz GPU zoom interpolation at t=0ms with early HAL physical-lens wake.
     */
    public static boolean interceptZoomClick(final Object uiManager, final float target, final boolean fromClickView) {
        if (uiManager == null || Boolean.TRUE.equals(sBypassA0.get())) {
            return false;
        }
        ensureReflect(uiManager);
        if (!sReflectInit) {
            return false;
        }
        final String mode = getUiManagerMode(uiManager);
        final boolean isPhoto = PHOTO_MODE.equals(mode);
        final boolean isVideo = VIDEO_MODE.equals(mode);
        if (!isPhoto && !isVideo) {
            return false;
        }
        try {
            ValueAnimator prevAnim = sActiveAnimators.remove(uiManager);
            if (prevAnim != null && prevAnim.isRunning()) {
                prevAnim.cancel();
            }

            float start = sCurrentZoomField.getFloat(uiManager);
            float visNow = DadaPreviewStyle.getCurrentVisualZoom();
            if (visNow >= 0.55f) {
                start = visNow;
            } else {
                Float inFlight = sActiveRatios.get(uiManager);
                if (inFlight != null && inFlight.floatValue() > 0f) {
                    start = inFlight.floatValue();
                }
            }
            if (start <= 0f || target <= 0f || Math.abs(target - start) < 0.001f) {
                return false;
            }

            final boolean isVideoRec = isActiveVideoRecording(isVideo);
            final boolean isZoomOut = (target < start);
            final boolean isWideToTele = (start < 2.50f && target >= 2.52f);
            final boolean isTeleToWide = (start >= 2.50f && target < 2.50f);
            final boolean isUwToHigher = (start <= 0.68f && target >= 0.95f);

            final long durMs = computeDurationMs(start, target, isVideoRec);
            final long minStepIntervalMs = 16L; // 60Hz HAL dispatch cap

            // 1. Start 120 Hz GPU smooth zoom IMMEDIATELY at t=0ms (0ms tap delay!)
            //    When NOT actively recording video, GPU handles smooth 120Hz un-crop on zoom-out
            //    and bridges every 8.3ms VSYNC on zoom-in!
            if (!isVideoRec) {
                DadaPreviewStyle.startGpuZoom(start, target, durMs);
            } else {
                DadaPreviewStyle.cancelGpuZoom();
            }

            // 2. Photo / Idle Video Preview FAST 120Hz GPU-BRIDGED PATH (both Zoom-OUT and Zoom-IN):
            //    Eliminates CamX intermediate-step CaptureResult/HardwareBuffer pipeline skew!
            //    - Zoom-OUT: send target at t=0ms so wider lens wakes immediately while GPU un-crops at 120Hz.
            //    - Zoom-IN from UW (0.6x -> 1x/2x/2.6x): send 1.00f at t=0ms (wakes uncropped Wide 1x!), then commit target.
            //    - Zoom-IN on Wide (1x -> 2x/2.6x, 2x -> 2.6x): hold uncropped Wide while GPU glides at 120Hz, then commit target
            //      early enough (t=0.25 for Tele, t=0.80 for Wide 2x) so hardware lands cleanly RIGHT at GPU end!
            if (!isVideoRec) {
                final ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
                anim.setDuration(durMs);
                anim.setInterpolator(LINEAR_INTERPOLATOR);
                overrideDurationScale(anim);

                final boolean needPreWide = (!isZoomOut && isUwToHigher && target > 1.05f);
                final float commitFrac;
                if (isZoomOut) {
                    commitFrac = 0.0f;
                } else if (isUwToHigher && target <= 1.05f) {
                    commitFrac = 0.0f;  // 0.6x -> 1.0x: wake Wide immediately at t=0ms!
                } else if (isWideToTele) {
                    commitFrac = isUwToHigher ? 0.45f : 0.25f; // Wake Tele early so it lands right as 120Hz GPU finishes!
                } else {
                    commitFrac = 0.78f; // 0.6x/1x -> 2x: let 120Hz GPU glide cleanly on 1.0x Wide, then lock 2.0x ISZ!
                }

                final boolean[] sentPreWide = new boolean[] { false };
                final boolean[] sentTarget = new boolean[] { false };
                anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                    @Override
                    public void onAnimationUpdate(ValueAnimator a) {
                        float t = ((Float) a.getAnimatedValue()).floatValue();
                        if (needPreWide && !sentPreWide[0]) {
                            sentPreWide[0] = true;
                            sActiveRatios.put(uiManager, Float.valueOf(1.0f));
                            try {
                                sQMethod.invoke(uiManager, Float.valueOf(1.0f), Float.valueOf(1.0f),
                                        Boolean.TRUE, Boolean.TRUE, Boolean.TRUE, Boolean.TRUE);
                            } catch (Throwable err) {
                                Log.w(TAG, "m2.q preWide invoke failed", err);
                            }
                        }
                        if (!sentTarget[0] && t >= commitFrac) {
                            sentTarget[0] = true;
                            sActiveRatios.put(uiManager, Float.valueOf(target));
                            try {
                                sQMethod.invoke(uiManager, Float.valueOf(target), Float.valueOf(target),
                                        Boolean.TRUE, Boolean.TRUE, Boolean.TRUE, Boolean.TRUE);
                            } catch (Throwable err) {
                                Log.w(TAG, "m2.q commit target invoke failed", err);
                            }
                        }
                    }
                });
                anim.addListener(new AnimatorListenerAdapter() {
                    private boolean mCancelled = false;
                    private boolean mAcquired = false;

                    @Override
                    public void onAnimationStart(Animator animation) {
                        if (!mAcquired) {
                            mAcquired = true;
                            acquireExternal();
                        }
                    }

                    @Override
                    public void onAnimationCancel(Animator animation) {
                        mCancelled = true;
                        sActiveRatios.remove(uiManager);
                        if (sActiveAnimators.get(uiManager) == anim) sActiveAnimators.remove(uiManager);
                        if (mAcquired) { mAcquired = false; releaseExternal(); }
                    }

                    @Override
                    public void onAnimationEnd(Animator animation) {
                        sActiveRatios.remove(uiManager);
                        if (sActiveAnimators.get(uiManager) == anim) sActiveAnimators.remove(uiManager);
                        if (mAcquired) { mAcquired = false; releaseExternal(); }
                        if (!mCancelled) {
                            Boolean prev = sBypassA0.get();
                            sBypassA0.set(Boolean.TRUE);
                            try {
                                sA0Method.invoke(uiManager, Float.valueOf(target), Boolean.valueOf(fromClickView));
                            } catch (Throwable err) {
                                Log.w(TAG, "m2.a0 final invoke failed", err);
                            } finally {
                                sBypassA0.set(prev);
                            }
                        }
                    }
                });

                sActiveAnimators.put(uiManager, anim);
                anim.start();
                Log.i(TAG, "Sprint24 m2.a0 " + mode + (isZoomOut ? " zoom-out[120Hz-GPU]: " : " zoom-in[120Hz-GPU]: ")
                        + String.format(Locale.US, "%.2f->%.2f", start, target)
                        + " (dur=" + durMs + "ms preWide=" + needPreWide + " commitAt=" + commitFrac + ")");
                return true;
            }

            // 3. Active Video Recording ONLY (smooth 60 Hz HW CONTROL_ZOOM_RATIO ramp so recorded MP4 is smooth):
            final double kickRatio;
            if (isTeleToWide) {
                kickRatio = Math.max((double) target, 2.22d);
            } else if (isUwToHigher && target >= 1.80f && !isVideoRec) {
                // 0.6x -> 2.6x / 2.0x: wake Wide ("2") immediately at t=0ms while GPU zooms UW smoothly!
                kickRatio = 1.02d;
            } else if (isUwToHigher) {
                kickRatio = Math.min((double) target, 0.86d);
            } else if (isWideToTele && start >= 1.85f) {
                kickRatio = Math.max((double) start, 2.12d);
            } else {
                kickRatio = (double) start;
            }

            final boolean useTeleOutShoulder = isVideoRec && isTeleToWide && target < 1.85f;
            final double shoulderEndRatio = useTeleOutShoulder ? 2.06d : kickRatio;
            final float shoulderFrac = useTeleOutShoulder ? 0.25f : 0.0f;

            final ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
            anim.setDuration(durMs);
            anim.setInterpolator(LINEAR_INTERPOLATOR);
            overrideDurationScale(anim);

            final long[] lastDispatchMs = new long[] { 0L };
            final float[] lastSentRatio = new float[] { -1f };
            final boolean[] lockedTarget = new boolean[] { false };
            final float fStart = start;

            anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override
                public void onAnimationUpdate(ValueAnimator a) {
                    if (lockedTarget[0]) {
                        return;
                    }
                    float t = ((Float) a.getAnimatedValue()).floatValue();
                    long now = SystemClock.uptimeMillis();
                    boolean isFirst = (lastDispatchMs[0] == 0L);
                    boolean isFinal = (t >= 0.992f);
                    if (!isFirst && !isFinal && (now - lastDispatchMs[0]) < minStepIntervalMs) {
                        return;
                    }

                    float ratio;
                    if (isFinal) {
                        ratio = target;
                    } else if (isFirst) {
                        ratio = (float) kickRatio;
                    } else if (useTeleOutShoulder && t < shoulderFrac) {
                        float u = t / shoulderFrac;
                        ratio = (float) (kickRatio * Math.pow(shoulderEndRatio / kickRatio, u));
                    } else {
                        float segT = useTeleOutShoulder
                                ? ((t - shoulderFrac) / (1.0f - shoulderFrac))
                                : t;
                        double segStart = useTeleOutShoulder ? shoulderEndRatio : (isVideoRec ? kickRatio : (double) fStart);
                        double eased = isVideoRec ? crispEase(segT) : fastStartEase(segT);
                        ratio = (float) (segStart * Math.pow((double) target / segStart, eased));
                        if (!isVideoRec && isUwToHigher && target >= 1.80f && ratio < 1.02f) {
                            ratio = 1.02f;
                        }
                    }

                    // Early physical lens boundary commit so CamX wakes Wide/Tele IN PARALLEL with GPU glide:
                    if (!isVideoRec && isUwToHigher && target <= 1.05f && t >= 0.28f) {
                        // 0.6x -> 1.0x: commit 1.00x at ~62ms so Wide wakes ~220ms earlier and lands right at GPU end!
                        ratio = target;
                        lockedTarget[0] = true;
                    } else if (isWideToTele && ratio >= target - 0.10f) {
                        // Wide -> Tele: commit exact 2.60x once >= 2.50x so CamX SAT locks Tele promptly!
                        ratio = target;
                        lockedTarget[0] = true;
                    } else if (isUwToHigher && target <= 1.05f && ratio >= target - 0.02f) {
                        ratio = target;
                        lockedTarget[0] = true;
                    }

                    // Strict monotonicity guard
                    if (lastSentRatio[0] > 0f) {
                        if (target > fStart && ratio < lastSentRatio[0]) ratio = lastSentRatio[0];
                        else if (target < fStart && ratio > lastSentRatio[0]) ratio = lastSentRatio[0];
                        if (!isFinal && !lockedTarget[0] && Math.abs(ratio - lastSentRatio[0]) < 0.008f) {
                            return;
                        }
                    }

                    lastDispatchMs[0] = now;
                    lastSentRatio[0] = ratio;
                    sActiveRatios.put(uiManager, Float.valueOf(ratio));
                    try {
                        sQMethod.invoke(uiManager, Float.valueOf(ratio), Float.valueOf(ratio),
                                Boolean.TRUE, Boolean.TRUE, Boolean.TRUE, Boolean.TRUE);
                    } catch (Throwable err) {
                        Log.w(TAG, "m2.q invoke failed", err);
                    }
                }
            });

            anim.addListener(new AnimatorListenerAdapter() {
                private boolean mCancelled = false;
                private boolean mAcquired = false;

                @Override
                public void onAnimationStart(Animator animation) {
                    if (!mAcquired) {
                        mAcquired = true;
                        acquireExternal();
                    }
                }

                @Override
                public void onAnimationCancel(Animator animation) {
                    mCancelled = true;
                    sActiveRatios.remove(uiManager);
                    if (sActiveAnimators.get(uiManager) == anim) {
                        sActiveAnimators.remove(uiManager);
                    }
                    if (mAcquired) {
                        mAcquired = false;
                        releaseExternal();
                    }
                }

                @Override
                public void onAnimationEnd(Animator animation) {
                    sActiveRatios.remove(uiManager);
                    if (sActiveAnimators.get(uiManager) == anim) {
                        sActiveAnimators.remove(uiManager);
                    }
                    if (mAcquired) {
                        mAcquired = false;
                        releaseExternal();
                    }
                    if (!mCancelled) {
                        Boolean prev = sBypassA0.get();
                        sBypassA0.set(Boolean.TRUE);
                        try {
                            sA0Method.invoke(uiManager, Float.valueOf(target), Boolean.valueOf(fromClickView));
                        } catch (Throwable err) {
                            Log.w(TAG, "m2.a0 final invoke failed", err);
                        } finally {
                            sBypassA0.set(prev);
                        }
                    }
                }
            });

            sActiveAnimators.put(uiManager, anim);
            anim.start();
            Log.i(TAG, "Sprint24 m2.a0 " + mode + (isVideoRec ? "[REC-60Hz-HW]" : "[120Hz-GPU]") + " zoom: "
                    + String.format(Locale.US, "%.2f->%.2f", start, target)
                    + " (dur=" + durMs + "ms kick=" + String.format(Locale.US, "%.2f", kickRatio) + ")");
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "interceptZoomClick err: " + t);
            return false;
        }
    }

    /**
     * Hooked into ZoomAnimatorUtil (w.a(FFZZ)V) immediately before w.c.start():
     * Also arms 120 Hz GPU smooth zoom for any click/button transitions dispatched through w.a!
     */
    public static void prepareAnimUtil(Object zoomAnimUtil, float start, float target) {
        if (zoomAnimUtil == null) return;
        ensureReflect(zoomAnimUtil);
        if (!sReflectInit) return;
        try {
            Object animObj = sAnimatorField.get(zoomAnimUtil);
            if (!(animObj instanceof ValueAnimator)) return;
            ValueAnimator anim = (ValueAnimator) animObj;

            Object uiManager = getUiManagerFromAnimUtil(zoomAnimUtil);
            if (uiManager != null) {
                ValueAnimator prevClick = sActiveAnimators.remove(uiManager);
                if (prevClick != null && prevClick.isRunning()) {
                    prevClick.cancel();
                }
            }

            if (!Boolean.TRUE.equals(sHookedUtilAnims.get(anim))) {
                sHookedUtilAnims.put(anim, Boolean.TRUE);
                anim.addListener(new ExternalZoomSyncListener());
            }

            StockSpec stock = sStockSpecs.get(anim);
            if (stock == null && !(anim.getInterpolator() instanceof DadaLogInterpolator)) {
                stock = new StockSpec(anim.getDuration(), anim.getInterpolator());
                sStockSpecs.put(anim, stock);
            }

            String mode = getUiManagerMode(uiManager);
            boolean isVideo = VIDEO_MODE.equals(mode);
            boolean supported = PHOTO_MODE.equals(mode) || isVideo;
            if (supported && start > 0f && target > 0f && Math.abs(target - start) >= 0.001f) {
                boolean isRec = isActiveVideoRecording(isVideo);
                long durMs = computeDurationMs(start, target, isRec);
                if (!isRec && Math.abs(target - start) >= 0.08f) {
                    DadaPreviewStyle.startGpuZoom(start, target, durMs);
                }
                anim.setDuration(durMs);
                anim.setInterpolator(new DadaLogInterpolator(start, target));
                overrideDurationScale(anim);
                Log.i(TAG, "Sprint24 w.a " + mode + " zoom: " + start + " -> " + target + " (" + durMs + "ms)");
            } else if (stock != null && anim.getInterpolator() instanceof DadaLogInterpolator) {
                anim.setDuration(stock.durationMs);
                anim.setInterpolator(stock.interpolator);
            }
        } catch (Throwable t) {
            Log.w(TAG, "prepareAnimUtil err: " + t);
        }
    }

    private static Method findMethod(Class<?> cls, String name, Class<?>... params) throws NoSuchMethodException {
        for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
            try {
                Method m = c.getDeclaredMethod(name, params);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) {}
        }
        throw new NoSuchMethodException(name + " in " + cls.getName());
    }

    private static Object getUiManagerFromAnimUtil(Object zoomAnimUtil) {
        try {
            Object cb = sCallbackField.get(zoomAnimUtil);
            if (cb == null) return null;
            return sUiManagerField.get(cb);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String getUiManagerMode(Object uiManager) {
        try {
            if (uiManager == null) return null;
            Object presenter = sPresenterField.get(uiManager);
            if (presenter == null) return null;
            Object res = sModeNameMethod.invoke(presenter);
            return (res instanceof String) ? (String) res : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void overrideDurationScale(ValueAnimator anim) {
        if (sOverrideDurationScaleMethod != null && anim != null) {
            try {
                sOverrideDurationScaleMethod.invoke(anim, Float.valueOf(1.0f));
            } catch (Throwable ignored) {}
        }
    }

    /** Fast-start power-2.65 easeOut matching DadaPreviewStyle GPU curve (0ms perceived hesitation!). */
    private static double fastStartEase(double t) {
        if (Double.isNaN(t) || t <= 0.0d) return 0.0d;
        if (t >= 1.0d) return 1.0d;
        return clamp01(1.0d - Math.pow(1.0d - t, 2.65d));
    }

    /** Smooth cinematic curve for active 60fps Video recording HW zoom. */
    private static double crispEase(double t) {
        if (Double.isNaN(t) || t <= 0.0d) return 0.0d;
        if (t >= 1.0d) return 1.0d;
        double inv = 1.0d - t;
        double cubicOut = 1.0d - (inv * inv * inv);
        double sCurve = 0.5d * (1.0d - Math.cos(Math.PI * t));
        return clamp01(0.50d * cubicOut + 0.50d * sCurve);
    }

    private static long computeDurationMs(double start, double target, boolean isVideoRec) {
        double absLog = Math.abs(Math.log(target / start));
        long ms;
        if (isVideoRec) {
            if (absLog <= 0.35d) ms = 240L;
            else if (absLog <= 0.75d) ms = 300L;
            else if (absLog <= 1.05d) ms = 360L;
            else ms = 420L;
        } else {
            // Snappy flagship 120Hz durations (zero sluggishness!)
            if (absLog <= 0.35d) ms = 195L;       // 2x <-> 2.6x
            else if (absLog <= 0.75d) ms = 220L;  // 0.6x <-> 1x, 1x <-> 2x
            else if (absLog <= 1.05d) ms = 250L;  // 1x <-> 2.6x
            else ms = 290L;                       // 0.6x <-> 2.6x
        }
        return Math.max(120L, ms);
    }

    private static double smoothLogFraction(double progress, double start, double target) {
        double eased = fastStartEase(progress);
        if (eased <= 0.0d) return 0.0d;
        if (eased >= 1.0d) return 1.0d;
        double span = target - start;
        if (start <= 0.0d || target <= 0.0d || Math.abs(span) < 1.0e-9d) {
            return eased;
        }
        double ratio = Math.exp(Math.log(start) + ((Math.log(target) - Math.log(start)) * eased));
        return clamp01((ratio - start) / span);
    }

    private static double clamp01(double v) {
        return Math.max(0.0d, Math.min(1.0d, v));
    }
}
