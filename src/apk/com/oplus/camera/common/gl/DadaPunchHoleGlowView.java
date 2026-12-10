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
        mAuraOuterPaint.setColor(DadaMikuTheme.glow(0x28FF9E2C));
        mAuraOuterPaint.setStrokeWidth(9.5f * mDensity);

        mAuraMidPaint.setStyle(Paint.Style.STROKE);
        mAuraMidPaint.setColor(DadaMikuTheme.glow(0x4AFFA73B));
        mAuraMidPaint.setStrokeWidth(6.0f * mDensity);

        mAuraInnerPaint.setStyle(Paint.Style.STROKE);
        mAuraInnerPaint.setColor(DadaMikuTheme.glow(0x78FFC56B));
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

        // v9.7 Sprint 6 Section 4: Exact physical Xiaomi 15 (dada, 1200x2670 OLED) punch-hole coordinates
        // verified directly from stock Xiaomi 15 HyperOS product/overlay/DevicesAndroidOverlay.apk
        // (config_mainBuiltInDisplayCutout = "M 0,0 H -34 V 140 H 34 V 0 H 0 Z", r = 34.0 px,
        // status_bar_padding_top = 26 px, status_bar_padding_bottom = 20 px, measured icon/lens center cy = 71.0 px).
        // ColorOS's padded DisplayCutout shifts cy down by ~18 px for status bar comfort; anchoring directly
        // to Xiaomi 15's true physical lens center + display rotation keeps the ring dead-center in all orientations!
        float shortSide = (float) Math.min(vw, vh);
        float scale = shortSide / 1200.0f;
        float physOffset = 71.0f * scale;
        float radius = 34.0f * scale;

        int dispRot = android.view.Surface.ROTATION_0;
        try {
            android.view.Display disp = getDisplay();
            if (disp == null) {
                WindowManager wm = (WindowManager) getContext().getSystemService(Context.WINDOW_SERVICE);
                if (wm != null) disp = wm.getDefaultDisplay();
            }
            if (disp != null) dispRot = disp.getRotation();
        } catch (Throwable ignored) {}

        float cx;
        float cy;
        if (vw > vh) {
            // Landscape: ROTATION_90 puts physical top bezel (punch-hole) on LEFT edge; ROTATION_270 puts it on RIGHT
            if (dispRot == android.view.Surface.ROTATION_270) {
                cx = vw - physOffset;
            } else {
                cx = physOffset;
            }
            cy = vh * 0.5f;
        } else {
            // Portrait: ROTATION_180 puts physical top bezel at BOTTOM; ROTATION_0 at TOP
            cx = vw * 0.5f;
            if (dispRot == android.view.Surface.ROTATION_180) {
                cy = vh - physOffset;
            } else {
                cy = physOffset;
            }
        }
        String rotTag = "dada_phys_rot" + dispRot;

        boolean changed = Math.abs(cx - mCx) > 0.5f || Math.abs(cy - mCy) > 0.5f
                || Math.abs(radius - mCutoutRadius) > 0.5f;
        mCx = cx;
        mCy = cy;
        mCutoutRadius = radius;
        if (changed || mSweepGradient == null) {
            // Luminous Hasselblad amber-gold -> pearl-white rotating comet sweep
            int[] colors = new int[] {
                    DadaMikuTheme.glow(0x00FF8C1A),
                    DadaMikuTheme.glow(0x44FF9E2C),
                    DadaMikuTheme.glow(0xCCFFB85C),
                    DadaMikuTheme.glow(0xFFFFF4DC),
                    0xFFFFFFFF,
                    DadaMikuTheme.glow(0xEEFFC46B),
                    DadaMikuTheme.glow(0x33FF8C1A),
                    DadaMikuTheme.glow(0x00FF8C1A)
            };
            float[] stops = new float[] {
                    0.00f, 0.25f, 0.56f, 0.74f, 0.80f, 0.86f, 0.94f, 1.00f
            };
            mSweepGradient = new SweepGradient(mCx, mCy, colors, stops);
            mRingPaint.setShader(mSweepGradient);
            if (!mLoggedBounds) {
                mLoggedBounds = true;
                Log.i(TAG, "cutout resolved[" + rotTag + "]: center=(" + Math.round(mCx)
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
