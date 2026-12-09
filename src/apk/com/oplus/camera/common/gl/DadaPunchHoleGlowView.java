package com.oplus.camera.common.gl;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.SweepGradient;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.DisplayCutout;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.animation.LinearInterpolator;
import android.widget.FrameLayout;

import java.lang.ref.WeakReference;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.List;

/**
 * v9.7 Sprint 2 Section 2: On-Demand Punch-Hole Post-Processing Glow & Rotating Loading Ring.
 *
 * Inspired by 7Ds7/AODLed — implemented natively inside OplusCamera's own Window DecorView:
 *  - Dynamically anchors around Xiaomi 15's front punch-hole via WindowInsets.getDisplayCutout()
 *    (handles portrait & landscape rotations automatically).
 *  - Wired directly to DadaIspEngine.setProcessingListener() (activeCount > 0 -> show & rotate;
 *    activeCount == 0 -> immediately fade out, cancel ValueAnimator, set View.GONE).
 *  - Zero background services, zero wakelocks, zero BlurMaskFilter software fallbacks, 0% idle cost.
 */
public final class DadaPunchHoleGlowView extends View {
    private static final String TAG = "DadaPunchHoleGlow";
    private static final String VIEW_TAG = "dada_punch_hole_glow_overlay";

    private static final Handler sMainHandler = new Handler(Looper.getMainLooper());
    private static WeakReference<DadaPunchHoleGlowView> sActiveViewRef = null;
    private static volatile boolean sListenerWired = false;
    private static volatile int sLastActiveCount = 0;

    private final float mDensity;
    private final Paint mAuraOuterPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mAuraMidPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mAuraInnerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mRingPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Matrix mShaderMat = new Matrix();

    private SweepGradient mSweepGradient = null;
    private float mCx = -1f;
    private float mCy = -1f;
    private float mCutoutRadius = 0f;
    private float mAngleDeg = 0f;
    private boolean mAnimating = false;
    private ValueAnimator mAnimator = null;
    private boolean mLoggedBounds = false;

    public DadaPunchHoleGlowView(Context ctx) {
        super(ctx);
        mDensity = ctx.getResources().getDisplayMetrics().density;
        setTag(VIEW_TAG);
        setClickable(false);
        setFocusable(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        setElevation(999f);
        setVisibility(GONE);
        setAlpha(0f);

        mAuraOuterPaint.setStyle(Paint.Style.STROKE);
        mAuraOuterPaint.setColor(0x28FF9E2C);
        mAuraOuterPaint.setStrokeWidth(9.5f * mDensity);

        mAuraMidPaint.setStyle(Paint.Style.STROKE);
        mAuraMidPaint.setColor(0x4AFFA73B);
        mAuraMidPaint.setStrokeWidth(6.0f * mDensity);

        mAuraInnerPaint.setStyle(Paint.Style.STROKE);
        mAuraInnerPaint.setColor(0x78FFC56B);
        mAuraInnerPaint.setStrokeWidth(3.6f * mDensity);

        mRingPaint.setStyle(Paint.Style.STROKE);
        mRingPaint.setStrokeCap(Paint.Cap.ROUND);
        mRingPaint.setStrokeWidth(2.8f * mDensity);
    }

    public static void attachToActivity(Activity act) {
        if (act == null || act.isFinishing() || act.isDestroyed()) return;
        Window win = act.getWindow();
        if (win == null) return;
        View decor = win.getDecorView();
        if (!(decor instanceof ViewGroup)) return;
        ViewGroup root = (ViewGroup) decor;

        DadaPunchHoleGlowView existing = root.findViewWithTag(VIEW_TAG);
        if (existing == null) {
            existing = new DadaPunchHoleGlowView(act);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT);
            root.addView(existing, lp);
            Log.i(TAG, "attachToActivity: attached punch-hole glow overlay to " + act.getClass().getSimpleName());
        }
        sActiveViewRef = new WeakReference<DadaPunchHoleGlowView>(existing);
        ensureIspListenerWired(act.getApplicationContext());
        if (sLastActiveCount > 0) {
            existing.setProcessingActive(true);
        }
    }

    private static void ensureIspListenerWired(Context appCtx) {
        if (sListenerWired || appCtx == null) return;
        synchronized (DadaPunchHoleGlowView.class) {
            if (sListenerWired) return;
            try {
                ClassLoader cl = appCtx.getClassLoader();
                Class<?> ispCls = Class.forName("com.oplus.camera.util.DadaIspEngine", true, cl);
                Class<?> iface = Class.forName("com.oplus.camera.util.DadaIspEngine$ProcessingListener", true, cl);
                Object proxy = Proxy.newProxyInstance(cl, new Class<?>[] { iface }, new InvocationHandler() {
                    @Override
                    public Object invoke(Object p, Method method, Object[] args) {
                        if (method != null && "onProcessingStateChanged".equals(method.getName())
                                && args != null && args.length == 1 && args[0] instanceof Integer) {
                            final int count = ((Integer) args[0]).intValue();
                            sLastActiveCount = count;
                            sMainHandler.post(new Runnable() {
                                @Override
                                public void run() {
                                    WeakReference<DadaPunchHoleGlowView> ref = sActiveViewRef;
                                    DadaPunchHoleGlowView v = (ref != null) ? ref.get() : null;
                                    if (v != null && v.isAttachedToWindow()) {
                                        v.setProcessingActive(count > 0);
                                    }
                                }
                            });
                        }
                        return null;
                    }
                });
                Method setM = ispCls.getMethod("setProcessingListener", iface);
                setM.invoke(null, proxy);
                sListenerWired = true;
                Log.i(TAG, "ensureIspListenerWired: linked DadaIspEngine.ProcessingListener (0% idle)");
            } catch (Throwable t) {
                Log.w(TAG, "ensureIspListenerWired deferred: " + t);
            }
        }
    }

    private void updateCutoutGeometry(WindowInsets insets) {
        int vw = getWidth();
        int vh = getHeight();
        if (vw <= 0 || vh <= 0) return;

        Rect best = null;
        try {
            WindowInsets wi = (insets != null) ? insets : getRootWindowInsets();
            DisplayCutout dc = (wi != null) ? wi.getDisplayCutout() : null;
            if (dc == null) {
                WindowManager wm = (WindowManager) getContext().getSystemService(Context.WINDOW_SERVICE);
                if (wm != null && wm.getCurrentWindowMetrics() != null) {
                    dc = wm.getCurrentWindowMetrics().getWindowInsets().getDisplayCutout();
                }
            }
            if (dc != null) {
                List<Rect> rects = dc.getBoundingRects();
                if (rects != null) {
                    int minArea = Integer.MAX_VALUE;
                    for (int i = 0; i < rects.size(); i++) {
                        Rect r = rects.get(i);
                        if (r != null && !r.isEmpty()) {
                            int area = r.width() * r.height();
                            if (area < minArea) {
                                minArea = area;
                                best = r;
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}

        float cx;
        float cy;
        float radius;
        if (best != null) {
            // Punch-hole bounding rect starts at the top/side screen edge; the circular camera lens sits
            // toward the inner end of the cutout rect with diameter ~ min(width, height) clamped cleanly.
            int bw = best.width();
            int bh = best.height();
            float dia = Math.min(bw, bh);
            if (dia < 14f * mDensity) dia = 18f * mDensity;
            if (dia > 34f * mDensity) dia = 26f * mDensity;
            radius = dia * 0.5f;
            cx = best.exactCenterX();
            cy = best.exactCenterY();
            if (best.top == 0 && bh > bw * 1.15f) {
                // Portrait top cutout rect extends from y=0 to bottom of hole
                cy = best.bottom - radius - 2.0f * mDensity;
            } else if (best.left == 0 && bw > bh * 1.15f) {
                // ROTATION_90 left cutout rect extends from x=0 to right edge of hole
                cx = best.right - radius - 2.0f * mDensity;
            } else if (best.right >= vw - 2 && bw > bh * 1.15f) {
                // ROTATION_270 right cutout rect
                cx = best.left + radius + 2.0f * mDensity;
            }
        } else {
            // Xiaomi 15 fallback if DisplayCutout insets are transiently null
            radius = 10.5f * mDensity;
            if (vw > vh) {
                cx = 23.0f * mDensity;
                cy = vh * 0.5f;
            } else {
                cx = vw * 0.5f;
                cy = 23.0f * mDensity;
            }
        }

        boolean changed = Math.abs(cx - mCx) > 0.5f || Math.abs(cy - mCy) > 0.5f
                || Math.abs(radius - mCutoutRadius) > 0.5f;
        mCx = cx;
        mCy = cy;
        mCutoutRadius = radius;
        if (changed || mSweepGradient == null) {
            // Luminous Hasselblad amber-gold -> pearl-white rotating comet sweep
            int[] colors = new int[] {
                    0x00FF8C1A,
                    0x44FF9E2C,
                    0xCCFFB85C,
                    0xFFFFF4DC,
                    0xFFFFFFFF,
                    0xEEFFC46B,
                    0x33FF8C1A,
                    0x00FF8C1A
            };
            float[] stops = new float[] {
                    0.00f, 0.25f, 0.56f, 0.74f, 0.80f, 0.86f, 0.94f, 1.00f
            };
            mSweepGradient = new SweepGradient(mCx, mCy, colors, stops);
            mRingPaint.setShader(mSweepGradient);
            if (!mLoggedBounds) {
                mLoggedBounds = true;
                Log.i(TAG, "cutout resolved: rect=" + best + " center=(" + Math.round(mCx)
                        + "," + Math.round(mCy) + ") r=" + Math.round(mCutoutRadius)
                        + " view=" + vw + "x" + vh);
            }
        }
    }

    @Override
    public WindowInsets onApplyWindowInsets(WindowInsets insets) {
        updateCutoutGeometry(insets);
        return super.onApplyWindowInsets(insets);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        updateCutoutGeometry(null);
    }

    public void setProcessingActive(boolean active) {
        if (active) {
            updateCutoutGeometry(null);
            animate().cancel();
            setVisibility(VISIBLE);
            setAlpha(1.0f);
            if (!mAnimating) {
                mAnimating = true;
                if (mAnimator == null) {
                    mAnimator = ValueAnimator.ofFloat(0f, 360f);
                    mAnimator.setDuration(1150L);
                    mAnimator.setRepeatCount(ValueAnimator.INFINITE);
                    mAnimator.setRepeatMode(ValueAnimator.RESTART);
                    mAnimator.setInterpolator(new LinearInterpolator());
                    mAnimator.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                        @Override
                        public void onAnimationUpdate(ValueAnimator animation) {
                            mAngleDeg = ((Float) animation.getAnimatedValue()).floatValue();
                            invalidate();
                        }
                    });
                }
                if (!mAnimator.isRunning()) {
                    mAnimator.start();
                }
                Log.i(TAG, "glowRing: ACTIVE around punch-hole (" + Math.round(mCx) + "," + Math.round(mCy) + ")");
            }
        } else {
            if (!mAnimating && getVisibility() == GONE) return;
            mAnimating = false;
            animate().cancel();
            animate().alpha(0f).setDuration(180L).setListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(Animator animation) {
                    if (!mAnimating) {
                        stopAnimatorImmediate();
                        setVisibility(GONE);
                        Log.i(TAG, "glowRing: GONE (0% idle)");
                    }
                }
            }).start();
        }
    }

    private void stopAnimatorImmediate() {
        if (mAnimator != null) {
            mAnimator.cancel();
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        mAnimating = false;
        animate().cancel();
        stopAnimatorImmediate();
        setVisibility(GONE);
    }

    @Override
    protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        if (visibility != VISIBLE && !mAnimating) {
            stopAnimatorImmediate();
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (mCx < 0f || mCy < 0f || mCutoutRadius <= 0f || mSweepGradient == null) return;
        float ringR = mCutoutRadius + 3.4f * mDensity;
        // Subtle 120 Hz breathing aura synchronized to rotation angle (zero extra timers!)
        float pulse = 0.80f + 0.20f * (float) Math.sin(Math.toRadians(mAngleDeg * 2.0));
        mAuraOuterPaint.setAlpha(Math.round(40 * pulse));
        mAuraMidPaint.setAlpha(Math.round(74 * pulse));
        mAuraInnerPaint.setAlpha(Math.round(118 * pulse));

        canvas.drawCircle(mCx, mCy, ringR, mAuraOuterPaint);
        canvas.drawCircle(mCx, mCy, ringR, mAuraMidPaint);
        canvas.drawCircle(mCx, mCy, ringR, mAuraInnerPaint);

        mShaderMat.setRotate(mAngleDeg, mCx, mCy);
        mSweepGradient.setLocalMatrix(mShaderMat);
        canvas.drawCircle(mCx, mCy, ringR, mRingPaint);
    }
}
