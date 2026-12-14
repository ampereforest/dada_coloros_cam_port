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
 * Rootless native Photo + Video smooth zoom handoff for OplusCamera on Xiaomi 15 (dada).
 *
 * Credit: Original OFlow Photo-mode smooth zoom curve & ZoomUIManager (m2.a0) /
 * ZoomAnimatorUtil (w.a) hook architecture by @naten_e_mire (yamada-oplus-zoom-handoff).
 *
 * v9.9 Sprint 21 enhancements:
 * - Extends smooth logarithmic lens-switch handoff to BOTH Photo ("common") and Video
 *   ("commonVideo", preview + active 1080p60/4K60 recording) with framerate-matched HAL pacing
 *   (15ms 60Hz for Video, 28ms 30Hz for Photo).
 * - Wide->Tele zoom-in (1x->2.6x, 2x->2.6x): crisp cubic/sine arrival curve (220-300ms) with
 *   decisive 2.60x lock-in (eliminates the 300ms asymptotic micro-creep below 2.60x that
 *   repeatedly reset CamX SAT's Tele switch timer and caused a 550ms late snap).
 * - Tele->Wide zoom-out (2.6x->2x, 2.6x->1x, 2.6x->0.6x): immediate t=0 2.22x kick to trigger
 *   CamX SAT Tele->Wide handoff on frame 0, followed by a brief wake-shoulder and silky
 *   logarithmic glide to target (eliminates the 413ms frozen-Tele stall & sudden teleport).
 * - Zero Xposed/LSPosed dependencies, zero background threads, zero polling loops.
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
                Log.i(TAG, "DadaSmoothZoom Sprint21 Photo+Video reflection initialized");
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
     * Intercepts Photo ("common") and Video ("commonVideo") zoom clicks to drive a hardware-aligned
     * monotonic logarithmic curve with immediate partner-lens triggers & decisive target lock-in.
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
            Float inFlight = sActiveRatios.get(uiManager);
            if (inFlight != null && inFlight.floatValue() > 0f) {
                start = inFlight.floatValue();
            }
            if (start <= 0f || target <= 0f || Math.abs(target - start) < 0.001f) {
                return false;
            }

            // Classify physical lens transitions on Xiaomi 15 (dada) CamX SAT:
            // UW("3"): <1.0x | Wide("2"): 1.0x..2.55x | Tele("4"): >=2.60x
            final boolean isWideToTele = (start < 2.50f && target >= 2.52f);
            final boolean isTeleToWide = (start >= 2.50f && target < 2.50f);
            final boolean isUwToHigher = (start <= 0.68f && target >= 0.95f);

            final long durMs = computeDurationMs(start, target, isVideo);
            // Frame-rate matched HAL dispatch: 18ms for 60fps Video, 28ms for 30fps Photo
            final long minStepIntervalMs = isVideo ? 18L : 28L;

            // Immediate partner-lens early wake kick at t=0:
            // - Tele -> Wide (2.6->2.0/1.0/0.6): kick immediately to 2.22x (below 2.26x CamX T->W
            //   threshold) so Wide wakes on frame 0 instead of stalling 400ms on frozen Tele!
            // - UW -> Wide (0.6->1.0+): kick immediately to 0.72x so UW->Wide ramp starts crisp.
            // - Wide -> Tele (2.0->2.6): kick to 2.08x at t=0 for immediate visual motion.
            final double kickRatio;
            if (isTeleToWide) {
                kickRatio = Math.max((double) target, 2.22d);
            } else if (isUwToHigher) {
                kickRatio = Math.min((double) target, 0.72d);
            } else if (isWideToTele && start >= 1.85f) {
                kickRatio = Math.max((double) start, 2.08d);
            } else {
                kickRatio = (double) start;
            }

            // For multi-stop Tele->Wide (2.6->1.0 or 2.6->0.6), add a subtle 28% wake shoulder
            // around 2.22->2.06 so Wide delivers its first live frame near ~2.1x before gliding
            // smoothly down to 1.0x/0.6x (zero frozen Tele -> sudden 1.0x snap!).
            final boolean useTeleOutShoulder = isTeleToWide && target < 1.85f;
            final double shoulderEndRatio = useTeleOutShoulder ? 2.06d : kickRatio;
            final float shoulderFrac = useTeleOutShoulder ? 0.28f : 0.0f;

            final ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
            anim.setDuration(durMs);
            anim.setInterpolator(LINEAR_INTERPOLATOR);
            overrideDurationScale(anim);

            final long[] lastDispatchMs = new long[] { 0L };
            final float[] lastSentRatio = new float[] { -1f };
            final boolean[] lockedTarget = new boolean[] { false };

            anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override
                public void onAnimationUpdate(ValueAnimator a) {
                    if (lockedTarget[0]) {
                        return;
                    }
                    float t = ((Float) a.getAnimatedValue()).floatValue();
                    long now = SystemClock.uptimeMillis();
                    boolean isFirst = (lastDispatchMs[0] == 0L);
                    boolean isFinal = (t >= 0.995f);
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
                        double segStart = useTeleOutShoulder ? shoulderEndRatio : kickRatio;
                        double eased = crispEase(segT);
                        ratio = (float) (segStart * Math.pow((double) target / segStart, eased));
                    }

                    // For Wide->Tele zoom-in, commit exact target (2.60x) once within 0.025x
                    // and hold steady so CamX SAT's Tele switch timer starts immediately without reset!
                    if (isWideToTele && ratio >= target - 0.025f) {
                        ratio = target;
                        lockedTarget[0] = true;
                    } else if (isUwToHigher && target <= 1.05f && ratio >= target - 0.015f) {
                        ratio = target;
                        lockedTarget[0] = true;
                    }

                    // Strict monotonicity guard
                    if (lastSentRatio[0] > 0f) {
                        if (target > kickRatio && ratio < lastSentRatio[0]) ratio = lastSentRatio[0];
                        else if (target < kickRatio && ratio > lastSentRatio[0]) ratio = lastSentRatio[0];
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
            Log.i(TAG, "Sprint21 m2.a0 " + mode + " zoom: " + start + " -> " + target
                    + " (dur=" + durMs + "ms kick=" + String.format(java.util.Locale.US, "%.2f", kickRatio)
                    + " step=" + minStepIntervalMs + "ms)");
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "interceptZoomClick err: " + t);
            return false;
        }
    }

    /**
     * Hooked into ZoomAnimatorUtil (w.a(FFZZ)V) immediately before w.c.start():
     * Applies smooth logarithmic duration & interpolator in BOTH Photo ("common") and
     * Video ("commonVideo") modes.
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
            boolean supported = PHOTO_MODE.equals(mode) || VIDEO_MODE.equals(mode);
            if (supported && start > 0f && target > 0f && Math.abs(target - start) >= 0.001f) {
                long durMs = computeDurationMs(start, target, VIDEO_MODE.equals(mode));
                anim.setDuration(durMs);
                anim.setInterpolator(new DadaLogInterpolator(start, target));
                overrideDurationScale(anim);
                Log.i(TAG, "Sprint21 w.a " + mode + " zoom: " + start + " -> " + target + " (" + durMs + "ms)");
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

    /**
     * Smooth, decisive ease curve without an overly long flat asymptotic tail:
     * blends EaseOutCubic (50%) + Cosine S-curve (50%) for silky launch and clean lock-in.
     */
    private static double crispEase(double t) {
        if (Double.isNaN(t) || t <= 0.0d) return 0.0d;
        if (t >= 1.0d) return 1.0d;
        double inv = 1.0d - t;
        double cubicOut = 1.0d - (inv * inv * inv);
        double sCurve = 0.5d * (1.0d - Math.cos(Math.PI * t));
        return clamp01(0.50d * cubicOut + 0.50d * sCurve);
    }

    private static long computeDurationMs(double start, double target, boolean isVideo) {
        double absLog = Math.abs(Math.log(target / start));
        boolean wideToTele = (start < 2.50d && target >= 2.52d);
        boolean teleToWide = (start >= 2.50d && target < 2.50d);

        long ms;
        if (wideToTele) {
            // Crisp arrival into 2.60x so CamX SAT locks Tele promptly
            if (absLog <= 0.35d) ms = 220L;       // 2x -> 2.6x
            else if (absLog <= 1.05d) ms = 300L;  // 1x -> 2.6x
            else ms = 360L;                       // 0.6x -> 2.6x
        } else if (teleToWide) {
            // Give Wide ~110ms wake headroom then glide smoothly to target
            if (target >= 1.85d) ms = 250L;       // 2.6x -> 2x
            else if (target >= 0.90d) ms = 380L;  // 2.6x -> 1x
            else ms = 420L;                       // 2.6x -> 0.6x
        } else {
            // Pure same-lens or UW<->Wide hops (0.6x<->1x, 1x<->2x, etc.)
            if (absLog <= 0.30d) ms = 240L;
            else if (absLog <= 0.75d) ms = 290L;
            else ms = 360L;
        }
        // Video 60fps feels extra cinematic & smooth with ~10% slightly gentler glide
        if (isVideo) {
            ms = Math.round(ms * 1.08d);
        }
        return Math.max(120L, ms);
    }

    private static double smoothLogFraction(double progress, double start, double target) {
        double eased = crispEase(progress);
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
