package com.oplus.camera.feature.zoom.ui;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.TimeInterpolator;
import android.animation.ValueAnimator;
import android.os.SystemClock;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.WeakHashMap;

/**
 * Rootless native Photo-mode smooth zoom handoff for OplusCamera on Xiaomi 15 (dada).
 *
 * Credit: Original OFlow Photo-mode smooth zoom curve (Bezier(0.18, 0.0, 0.06, 1.0) +
 * logarithmic zoom mapping + adaptive 280-720ms log-distance duration) and ZoomUIManager
 * (m2.a0) / ZoomAnimatorUtil (w.a) hook architecture by @naten_e_mire
 * (yamada-oplus-zoom-handoff / OplusCameraZoomHook).
 *
 * Ported 100% natively and rootlessly into OplusCamera.apk with zero Xposed/LSPosed
 * runtime dependencies, zero background threads, zero polling loops, and refcounted
 * coordination with DadaZoomAnimator so Video/Master/Portrait zoom stays untouched.
 */
public final class DadaSmoothZoom {
    private static final String TAG = "DadaSmoothZoom";
    private static final String PHOTO_MODE = "common";

    private static final double BEZIER_X1 = 0.18d;
    private static final double BEZIER_X2 = 0.06d;
    private static final double SHORT_DURATION_S = 0.28d;
    private static final double DEFAULT_DURATION_S = 0.50d;
    private static final double LONG_DURATION_S = 0.72d;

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
    private static int sExternalActiveCount = 0;

    private static final OFlowEaseInterpolator EASE_INTERPOLATOR = new OFlowEaseInterpolator();

    private DadaSmoothZoom() {}

    private static final class StockSpec {
        final long durationMs;
        final TimeInterpolator interpolator;

        StockSpec(long durationMs, TimeInterpolator interpolator) {
            this.durationMs = durationMs;
            this.interpolator = interpolator;
        }
    }

    private static final class OFlowLogInterpolator implements TimeInterpolator {
        private final double start;
        private final double target;

        OFlowLogInterpolator(double start, double target) {
            this.start = start;
            this.target = target;
        }

        @Override
        public float getInterpolation(float input) {
            return (float) photoZoomLogFraction(input, start, target);
        }
    }

    private static final class OFlowEaseInterpolator implements TimeInterpolator {
        @Override
        public float getInterpolation(float input) {
            return (float) photoZoomEase(input);
        }
    }

    private static final class ExternalZoomSyncListener extends AnimatorListenerAdapter {
        private boolean mAcquired = false;

        @Override
        public void onAnimationStart(Animator animation) {
            if (animation instanceof ValueAnimator) {
                ValueAnimator va = (ValueAnimator) animation;
                if (va.getInterpolator() instanceof OFlowLogInterpolator) {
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
                Log.i(TAG, "DadaSmoothZoom native reflection initialized (credit: @naten_e_mire)");
            } catch (Throwable t) {
                Log.w(TAG, "ensureReflect failed: " + t);
            }
        }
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
        if (!sExtInit) {
            sExtInit = true;
            try {
                Class<?> za = Class.forName("com.oplus.ocs.camera.producer.device.DadaZoomAnimator");
                Method m = za.getMethod("setExternalSmoothZoomActive", boolean.class);
                m.setAccessible(true);
                sSetExternalActiveMethod = m;
            } catch (Throwable t) {
                Log.w(TAG, "DadaZoomAnimator coordination unavailable: " + t);
            }
        }
        if (sSetExternalActiveMethod != null) {
            try {
                sSetExternalActiveMethod.invoke(null, Boolean.valueOf(active));
            } catch (Throwable ignored) {}
        }
    }

    /**
     * Hooked into ZoomUIManager (m2.a0(FZ)Z):
     * Intercepts Photo-mode ("common") zoom clicks to drive a logarithmic Bezier(0.18, 0, 0.06, 1)
     * 120Hz handoff, then commits the final target cleanly via a0_orig on completion.
     * Returns true if intercepted; false to fall through directly to stock m2.a0_orig.
     */
    public static boolean interceptZoomClick(final Object uiManager, final float target, final boolean fromClickView) {
        if (uiManager == null || Boolean.TRUE.equals(sBypassA0.get())) {
            return false;
        }
        ensureReflect(uiManager);
        if (!sReflectInit || !isUiManagerPhotoMode(uiManager)) {
            return false;
        }
        try {
            ValueAnimator prevAnim = sActiveAnimators.remove(uiManager);
            if (prevAnim != null && prevAnim.isRunning()) {
                prevAnim.cancel();
            }

            float start = sCurrentZoomField.getFloat(uiManager);
            Float inFlight = sActiveRatios.get(uiManager);
            if (inFlight != null && inFlight.floatValue() > 0f) {
                start = inFlight.floatValue();
            }
            if (start <= 0f || target <= 0f || Math.abs(target - start) < 0.001f) {
                return false;
            }

            final long durMs = photoZoomDurationMs(start, target);
            final ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
            anim.setDuration(durMs);
            anim.setInterpolator(EASE_INTERPOLATOR);
            overrideDurationScale(anim);

            // Sprint 20 Section 5: Eliminate 120Hz (~8ms) CamX setRepeatingRequest queue flood
            // (+250ms backlog & CHISAT OFE drops on 2x <-> 2.6x physical Wide<->Tele handoff!).
            // Pace HAL dispatches to CamX's real 30fps cadence (~30ms) + kick partner lens wakeup
            // immediately at t=0 (2.06x for W->T, 2.52x for T->W) while preserving monotonic glide.
            final boolean isWideToTeleHop = (start >= 1.85f && start < 2.45f && target >= 2.50f);
            final boolean isTeleToWideHop = (start >= 2.45f && target <= 2.15f && target >= 1.85f);
            final long minStepIntervalMs = (isWideToTeleHop || isTeleToWideHop) ? 30L : 26L;
            final double startRatio = isWideToTeleHop
                    ? Math.max((double) start, 2.06d)
                    : (isTeleToWideHop ? Math.min((double) start, 2.52d) : (double) start);
            final double ratioFactor = target / startRatio;
            final long[] lastDispatchMs = new long[] { 0L };
            final float[] lastSentRatio = new float[] { -1f };
            anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override
                public void onAnimationUpdate(ValueAnimator a) {
                    float eased = ((Float) a.getAnimatedValue()).floatValue();
                    long now = SystemClock.uptimeMillis();
                    boolean isFirst = (lastDispatchMs[0] == 0L);
                    boolean isFinal = (eased >= 0.998f);
                    if (!isFirst && !isFinal && (now - lastDispatchMs[0]) < minStepIntervalMs) {
                        return;
                    }
                    float ratio = isFinal ? target : (float) (startRatio * Math.pow(ratioFactor, eased));
                    // Enforce strict monotonicity so HAL never receives a jitter/backward delta
                    if (lastSentRatio[0] > 0f) {
                        if (target > startRatio && ratio < lastSentRatio[0]) ratio = lastSentRatio[0];
                        else if (target < startRatio && ratio > lastSentRatio[0]) ratio = lastSentRatio[0];
                        if (!isFinal && Math.abs(ratio - lastSentRatio[0]) < 0.004f) {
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
            Log.i(TAG, "OFlow m2.a0 photo zoom: " + start + " -> " + target + " (" + durMs + "ms)");
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "interceptZoomClick err: " + t);
            return false;
        }
    }

    /**
     * Hooked into ZoomAnimatorUtil (w.a(FFZZ)V) immediately before w.c.start():
     * Applies OFlow logarithmic Bezier(0.18, 0, 0.06, 1) duration & interpolator in Photo ("common")
     * mode, and restores stock animator settings in Video/Master/Portrait modes.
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
            if (stock == null && !(anim.getInterpolator() instanceof OFlowLogInterpolator)) {
                stock = new StockSpec(anim.getDuration(), anim.getInterpolator());
                sStockSpecs.put(anim, stock);
            }

            boolean photoMode = isUiManagerPhotoMode(uiManager);
            if (photoMode && start > 0f && target > 0f && Math.abs(target - start) >= 0.001f) {
                long durMs = photoZoomDurationMs(start, target);
                anim.setDuration(durMs);
                anim.setInterpolator(new OFlowLogInterpolator(start, target));
                overrideDurationScale(anim);
                Log.i(TAG, "OFlow w.a photo zoom: " + start + " -> " + target + " (" + durMs + "ms)");
            } else if (stock != null && anim.getInterpolator() instanceof OFlowLogInterpolator) {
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

    private static boolean isUiManagerPhotoMode(Object uiManager) {
        try {
            if (uiManager == null) return false;
            Object presenter = sPresenterField.get(uiManager);
            if (presenter == null) return false;
            return PHOTO_MODE.equals(sModeNameMethod.invoke(presenter));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void overrideDurationScale(ValueAnimator anim) {
        if (sOverrideDurationScaleMethod != null && anim != null) {
            try {
                sOverrideDurationScaleMethod.invoke(anim, Float.valueOf(1.0f));
            } catch (Throwable ignored) {}
        }
    }

    private static double cubicBezierCoord(double u, double p1, double p2) {
        double inv = 1.0d - u;
        double inv3 = 3.0d * inv;
        return (inv * inv3 * u * p1) + (inv3 * u * u * p2) + (u * u * u);
    }

    private static double cubicBezierSlope(double u, double p1, double p2) {
        double inv = 1.0d - u;
        return (inv * 3.0d * inv * p1) + (inv * 6.0d * u * (p2 - p1)) + (3.0d * u * u * (1.0d - p2));
    }

    // Bezier(0.18, 0.0, 0.06, 1.0) solver ported from OFlow PhotoZoomAnimationKt (credit: @naten_e_mire)
    private static double photoZoomEase(double progress) {
        if (Double.isNaN(progress) || progress <= 0.0d) return 0.0d;
        if (progress >= 1.0d) return 1.0d;
        double u = progress;
        double lo = 0.0d;
        double hi = 1.0d;
        for (int i = 0; i < 6; i++) {
            double err = cubicBezierCoord(u, BEZIER_X1, BEZIER_X2) - progress;
            if (Math.abs(err) < 1.0e-7d) {
                return clamp01(cubicBezierCoord(u, 0.0d, 1.0d));
            }
            if (err < 0.0d) lo = u;
            else hi = u;
            double slope = cubicBezierSlope(u, BEZIER_X1, BEZIER_X2);
            if (Math.abs(slope) > 1.0e-6d) {
                u -= err / slope;
                if (u <= lo || u >= hi) u = 0.5d * (lo + hi);
            } else {
                u = 0.5d * (lo + hi);
            }
        }
        for (int i = 0; i < 24; i++) {
            double err = cubicBezierCoord(u, BEZIER_X1, BEZIER_X2) - progress;
            if (Math.abs(err) < 1.0e-7d) break;
            if (err < 0.0d) lo = u;
            else hi = u;
            u = 0.5d * (lo + hi);
        }
        return clamp01(cubicBezierCoord(u, 0.0d, 1.0d));
    }

    private static long photoZoomDurationMs(double start, double target) {
        double absLog = Math.abs(Math.log(target / start));
        double seconds;
        if (absLog <= 0.2d) {
            seconds = SHORT_DURATION_S;
        } else if (absLog < 0.48d) {
            seconds = SHORT_DURATION_S + ((absLog - 0.2d) / 0.28d) * (DEFAULT_DURATION_S - SHORT_DURATION_S);
        } else if (absLog <= 1.2d) {
            seconds = DEFAULT_DURATION_S;
        } else if (absLog < 2.35d) {
            seconds = DEFAULT_DURATION_S + ((absLog - 1.2d) / 1.15d) * (LONG_DURATION_S - DEFAULT_DURATION_S);
        } else {
            seconds = LONG_DURATION_S;
        }
        return Math.max(1L, Math.round(seconds * 1000.0d));
    }

    private static double photoZoomLogFraction(double progress, double start, double target) {
        double eased = photoZoomEase(progress);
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
