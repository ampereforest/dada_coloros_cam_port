package com.oplus.camera.common.gl;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.AnimatorSet;
import android.animation.ObjectAnimator;
import android.animation.PropertyValuesHolder;
import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.AssetFileDescriptor;
import android.content.res.Resources;
import android.content.res.loader.ResourcesLoader;
import android.content.res.loader.ResourcesProvider;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * v9.8 S4: Hatsune Miku camera theme.
 * - Colors: build-time overlay table (same 0x7f06xxxx IDs, stock-OPPO-delta Miku values) applied with
 *   Resources.addLoaders() before any view inflates; literal oranges in smali go through c(int).
 * - Toggle: audio (MediaPlayer, released on completion) + immersive backdrop with a centered 25%-width
 *   icon bounce; the activity is recreated under the opaque hold so 100% of inflated UI picks up the theme.
 */
public final class DadaMikuTheme {
    private static final String TAG = "DadaMiku";
    private static final String PREF_FILE = "dada_miku_v98";
    private static final String KEY_ON = "miku_on";
    private static final String ASSET_ARSC = "dada_miku/miku_colors.arsc";
    private static final String ASSET_AUDIO = "dada_miku/seka.mp3";
    private static final String ASSET_ICON = "dada_miku/miku_icon.png";
    private static final String TAG_OVERLAY = "dada_miku_transition";

    // Stock OPPO ON gradient #FF6B00 -> #FF932D (dH=+3.9, dS=0, dL=+8.8) re-based on #57BCB8.
    public static final int MIKU_BASE = 0xFF57BCB8;
    public static final int MIKU_STOP1 = 0xFF76C9CA;
    private static final float MIKU_H = 177.6f, MIKU_S = 0.430f, MIKU_L = 0.539f;
    private static final float STOCK_H = 25.2f, STOCK_L = 0.500f;

    private static final long T_FADE_IN = 320L;
    private static final long T_ICON_IN = 420L;
    private static final long T_HOLD_BEFORE_RECREATE = 520L;
    private static final long T_HOLD_AFTER_RECREATE = 380L;
    private static final long T_ICON_OUT = 300L;
    private static final long T_FADE_OUT = 320L;

    private static volatile Boolean sOn = null;
    private static Context sApp = null;
    private static ResourcesLoader sLoader = null;
    private static boolean sCallbacksInstalled = false;
    private static volatile boolean sBusy = false;
    private static volatile boolean sPendingReveal = false;
    private static boolean sPendingTargetOn = false;
    private static boolean sNavWasVisible = true;
    private static boolean sStatusWasVisible = false;
    private static MediaPlayer sPlayer = null;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private DadaMikuTheme() {}

    // ---------------------------------------------------------------- state

    public static boolean isOn(Context ctx) {
        Boolean v = sOn;
        if (v != null) return v.booleanValue();
        Context c = (ctx != null) ? ctx : sApp;
        if (c == null) return false;
        try {
            boolean on = c.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE).getBoolean(KEY_ON, false);
            sOn = Boolean.valueOf(on);
            return on;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void persist(Context ctx, boolean on) {
        sOn = Boolean.valueOf(on);
        try {
            ctx.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE).edit().putBoolean(KEY_ON, on).commit();
        } catch (Throwable t) {
            Log.w(TAG, "persist err: " + t);
        }
    }

    // ---------------------------------------------------------------- colors

    /** Smali hook for hardcoded orange literals: returns the Miku equivalent when the theme is on. */
    public static int c(int argb) {
        Boolean v = sOn;
        if (v == null || !v.booleanValue()) return argb;
        return mapOrange(argb);
    }

    /** Punch-hole glow ring: Miku teal + pearl-cyan core; maps RGB even for fully transparent stops. */
    public static int glow(int argb) {
        if (!isOn(null)) return argb;
        if ((argb & 0xFFFFFF) == 0xFFF4DC) return (argb & 0xFF000000) | 0xE4FAF8;
        return (argb & 0xFF000000) | (mapOrange(argb | 0xFF000000) & 0xFFFFFF);
    }

    /** Smali hook replacing Color.parseColor outside static initialisers. */
    public static int pc(String hex) {
        return c(android.graphics.Color.parseColor(hex));
    }

    public static int mapOrange(int argb) {
        int a = (argb >>> 24) & 0xFF;
        float r = ((argb >> 16) & 0xFF) / 255f, g = ((argb >> 8) & 0xFF) / 255f, b = (argb & 0xFF) / 255f;
        float max = Math.max(r, Math.max(g, b)), min = Math.min(r, Math.min(g, b));
        float l = (max + min) / 2f, d = max - min;
        if (a == 0 || d < 1e-4f) return argb;
        float s = (l > 0.5f) ? d / (2f - max - min) : d / (max + min);
        float h;
        if (max == r) h = ((g - b) / d) % 6f;
        else if (max == g) h = (b - r) / d + 2f;
        else h = (r - g) / d + 4f;
        h *= 60f;
        if (h < 0) h += 360f;
        if (h < 12f || h > 38f || s <= 0.55f || l <= 0.30f || l >= 0.82f) return argb;
        float nh = (MIKU_H + (h - STOCK_H)) % 360f;
        if (nh < 0) nh += 360f;
        float ns = Math.min(1f, MIKU_S * s);
        float nl = Math.min(0.95f, Math.max(0.05f, MIKU_L + (l - STOCK_L)));
        return (a << 24) | hslToRgb(nh, ns, nl);
    }

    private static int hslToRgb(float h, float s, float l) {
        float c = (1f - Math.abs(2f * l - 1f)) * s;
        float x = c * (1f - Math.abs((h / 60f) % 2f - 1f));
        float m = l - c / 2f, r, g, b;
        if (h < 60) { r = c; g = x; b = 0; }
        else if (h < 120) { r = x; g = c; b = 0; }
        else if (h < 180) { r = 0; g = c; b = x; }
        else if (h < 240) { r = 0; g = x; b = c; }
        else if (h < 300) { r = x; g = 0; b = c; }
        else { r = c; g = 0; b = x; }
        return (Math.round((r + m) * 255f) << 16) | (Math.round((g + m) * 255f) << 8) | Math.round((b + m) * 255f);
    }

    // ---------------------------------------------------------------- resources

    private static ResourcesLoader loader(Context ctx) {
        if (sLoader != null) return sLoader;
        try {
            File f = new File(ctx.getNoBackupFilesDir(), "dada_miku_colors_v98.arsc");
            long want;
            try (AssetFileDescriptor afd = ctx.getAssets().openFd(ASSET_ARSC)) {
                want = afd.getLength();
            }
            if (!f.isFile() || f.length() != want) {
                File tmp = new File(f.getPath() + ".tmp");
                try (InputStream in = ctx.getAssets().open(ASSET_ARSC); OutputStream out = new FileOutputStream(tmp)) {
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                }
                if (!tmp.renameTo(f)) throw new IllegalStateException("rename failed");
            }
            ResourcesProvider provider;
            try (ParcelFileDescriptor pfd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)) {
                provider = ResourcesProvider.loadFromTable(pfd, null);
            }
            ResourcesLoader l = new ResourcesLoader();
            l.addProvider(provider);
            sLoader = l;
            return l;
        } catch (Throwable t) {
            Log.w(TAG, "overlay load err: " + t);
            return null;
        }
    }

    private static void applyResources(Resources res, Context ctx, boolean on) {
        if (res == null) return;
        try {
            if (on) {
                ResourcesLoader l = loader(ctx);
                if (l != null) res.addLoaders(l);   // idempotent
            } else if (sLoader != null) {   // removeLoaders ignores absent loaders
                res.removeLoaders(sLoader);
            }
        } catch (Throwable t) {
            Log.w(TAG, "applyResources err: " + t);
        }
    }

    /** Smali hook at the top of the base activity onCreate (oa/a0). */
    public static void onActivityCreate(Activity a) {
        if (a == null) return;
        try {
            Context app = a.getApplicationContext();
            if (sApp == null) sApp = app;
            boolean on = isOn(app);
            applyResources(app.getResources(), app, on);
            applyResources(a.getResources(), app, on);
            installCallbacks(a.getApplication());
        } catch (Throwable t) {
            Log.w(TAG, "onActivityCreate err: " + t);
        }
    }

    private static void installCallbacks(Application app) {
        if (app == null || sCallbacksInstalled) return;
        sCallbacksInstalled = true;
        app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityPreCreated(Activity a, Bundle b) {
                Context ctx = a.getApplicationContext();
                applyResources(a.getResources(), ctx, isOn(ctx));
            }
            @Override public void onActivityPostCreated(Activity a, Bundle b) {
                if (sPendingReveal && "com.oplus.camera.Camera".equals(a.getClass().getName())) {
                    sPendingReveal = false;
                    revealPhase(a);
                }
            }
            @Override public void onActivityCreated(Activity a, Bundle b) {}
            @Override public void onActivityStarted(Activity a) {}
            @Override public void onActivityResumed(Activity a) {}
            @Override public void onActivityPaused(Activity a) {}
            @Override public void onActivityStopped(Activity a) {}
            @Override public void onActivitySaveInstanceState(Activity a, Bundle b) {}
            @Override public void onActivityDestroyed(Activity a) {}
        });
    }

    // ---------------------------------------------------------------- icon

    /** Filled single eighth note (♪), drawn as a Path; honours setColorFilter like the native glyphs. */
    public static Drawable noteDrawable(Context ctx) {
        final float dp = ctx.getResources().getDisplayMetrics().density;
        return new Drawable() {
            private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Path mUnit = buildNotePath();
            private final Path mScaled = new Path();
            private final Matrix mM = new Matrix();

            { mPaint.setStyle(Paint.Style.FILL); mPaint.setColor(0xFFFFFFFF); }

            @Override public void draw(Canvas canvas) {
                android.graphics.Rect b = getBounds();
                float s = Math.min(b.width(), b.height()) / 24f;
                mM.setScale(s, s);
                mM.postTranslate(b.left + (b.width() - 24f * s) / 2f, b.top + (b.height() - 24f * s) / 2f);
                mUnit.transform(mM, mScaled);
                canvas.drawPath(mScaled, mPaint);
            }
            @Override public void setAlpha(int alpha) { mPaint.setAlpha(alpha); invalidateSelf(); }
            @Override public void setColorFilter(ColorFilter cf) { mPaint.setColorFilter(cf); invalidateSelf(); }
            @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
            @Override public int getIntrinsicWidth() { return Math.round(24f * dp); }
            @Override public int getIntrinsicHeight() { return Math.round(24f * dp); }
        };
    }

    private static Path buildNotePath() {
        Path p = new Path();
        p.setFillType(Path.FillType.WINDING);
        // Note head: ellipse tilted -22deg around (9.0, 17.2)
        Path head = new Path();
        head.addOval(new RectF(5.0f, 14.6f, 13.0f, 19.8f), Path.Direction.CW);
        Matrix rot = new Matrix();
        rot.setRotate(-22f, 9.0f, 17.2f);
        head.transform(rot);
        p.addPath(head);
        // Stem
        p.addRect(new RectF(11.35f, 3.4f, 13.05f, 17.0f), Path.Direction.CW);
        // Flag
        Path flag = new Path();
        flag.moveTo(11.9f, 3.4f);
        flag.cubicTo(13.0f, 6.0f, 16.7f, 7.0f, 18.1f, 10.1f);
        flag.cubicTo(18.9f, 11.9f, 18.5f, 13.8f, 17.4f, 15.2f);
        flag.cubicTo(17.7f, 13.4f, 17.3f, 11.8f, 15.9f, 10.6f);
        flag.cubicTo(15.0f, 9.8f, 13.9f, 9.4f, 13.05f, 9.3f);
        flag.lineTo(13.05f, 3.4f);
        flag.close();
        p.addPath(flag);
        return p;
    }

    // ---------------------------------------------------------------- toggle + transition

    public static void toggle(final Activity a) {
        if (a == null || sBusy || a.isFinishing()) return;
        sBusy = true;
        final Context app = a.getApplicationContext();
        if (sApp == null) sApp = app;
        final boolean next = !isOn(app);
        persist(app, next);
        sPendingTargetOn = next;
        if (next) playAudio(app);
        Log.i(TAG, "toggle -> " + (next ? "ON" : "OFF"));
        MAIN.postDelayed(new Runnable() {   // watchdog: never leave the UI stuck
            @Override public void run() {
                if (sBusy) { sBusy = false; sPendingReveal = false; Log.w(TAG, "transition watchdog reset"); }
            }
        }, 4000L);

        WindowInsets wi = a.getWindow().getDecorView().getRootWindowInsets();
        if (wi != null) {
            sNavWasVisible = wi.isVisible(WindowInsets.Type.navigationBars());
            sStatusWasVisible = wi.isVisible(WindowInsets.Type.statusBars());
        }
        hideBars(a);
        final FrameLayout ov = buildOverlay(a, next, 0f);
        final View icon = ov.getChildAt(0);
        ObjectAnimator bg = ObjectAnimator.ofFloat(ov, View.ALPHA, 0f, 1f).setDuration(T_FADE_IN);
        bg.setInterpolator(new PathInterpolator(0.33f, 0f, 0.2f, 1f));
        ObjectAnimator in = ObjectAnimator.ofPropertyValuesHolder(icon,
                PropertyValuesHolder.ofFloat(View.SCALE_X, 0f, 1f),
                PropertyValuesHolder.ofFloat(View.SCALE_Y, 0f, 1f),
                PropertyValuesHolder.ofFloat(View.ALPHA, 0f, 1f)).setDuration(T_ICON_IN);
        in.setInterpolator(new OvershootInterpolator(2.2f));   // peaks at ~1.08
        in.setStartDelay(120L);
        AnimatorSet set = new AnimatorSet();
        set.playTogether(bg, in);
        set.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) {
                MAIN.postDelayed(new Runnable() {
                    @Override public void run() {
                        if (a.isFinishing() || a.isDestroyed()) { sBusy = false; return; }
                        applyResources(app.getResources(), app, next);
                        applyResources(a.getResources(), app, next);
                        sPendingReveal = true;
                        relaunch(a);
                    }
                }, Math.max(0L, T_HOLD_BEFORE_RECREATE - T_ICON_IN));
            }
        });
        set.start();
    }

    private static void revealPhase(final Activity a) {
        hideBars(a);
        final FrameLayout ov = buildOverlay(a, sPendingTargetOn, 1f);
        final View icon = ov.getChildAt(0);
        icon.setScaleX(1f); icon.setScaleY(1f); icon.setAlpha(1f);
        MAIN.postDelayed(new Runnable() {
            @Override public void run() {
                ObjectAnimator pop = ObjectAnimator.ofPropertyValuesHolder(icon,
                        PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 1.06f),
                        PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 1.06f)).setDuration(T_ICON_OUT / 3);
                pop.setInterpolator(new DecelerateInterpolator());
                ObjectAnimator out = ObjectAnimator.ofPropertyValuesHolder(icon,
                        PropertyValuesHolder.ofFloat(View.SCALE_X, 1.06f, 0f),
                        PropertyValuesHolder.ofFloat(View.SCALE_Y, 1.06f, 0f),
                        PropertyValuesHolder.ofFloat(View.ALPHA, 1f, 0f)).setDuration(T_ICON_OUT * 2 / 3);
                out.setInterpolator(new AccelerateInterpolator(1.4f));
                ObjectAnimator bg = ObjectAnimator.ofFloat(ov, View.ALPHA, 1f, 0f).setDuration(T_FADE_OUT);
                bg.setInterpolator(new PathInterpolator(0.33f, 0f, 0.2f, 1f));
                AnimatorSet set = new AnimatorSet();
                set.playSequentially(pop, out, bg);
                set.addListener(new AnimatorListenerAdapter() {
                    @Override public void onAnimationEnd(Animator animation) {
                        ViewGroup p = (ViewGroup) ov.getParent();
                        if (p != null) p.removeView(ov);
                        restoreBars(a);
                        sBusy = false;
                    }
                });
                set.start();
            }
        }, T_HOLD_AFTER_RECREATE);
    }

    /** Fresh instance under the opaque hold. recreate() reuses the window and comes back with
     *  rotated camera chrome; finish + relaunch behaves like a normal same-process launch. */
    private static void relaunch(Activity a) {
        try {
            android.content.Intent i = new android.content.Intent(a.getIntent());
            i.addFlags(android.content.Intent.FLAG_ACTIVITY_NO_ANIMATION);
            a.finish();
            a.overridePendingTransition(0, 0);
            a.startActivity(i);
            a.overridePendingTransition(0, 0);
        } catch (Throwable t) {
            Log.w(TAG, "relaunch err, falling back to recreate: " + t);
            if (!a.isDestroyed()) a.recreate();
        }
    }

    private static FrameLayout buildOverlay(Activity a, boolean miku, float alpha) {
        ViewGroup decor = (ViewGroup) a.getWindow().getDecorView();
        View old = decor.findViewWithTag(TAG_OVERLAY);
        if (old != null) decor.removeView(old);
        FrameLayout ov = new FrameLayout(a);
        ov.setTag(TAG_OVERLAY);
        ov.setClickable(true);   // swallow touches during the transition
        ov.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, miku
                ? new int[] { 0xFF0C2423, 0xFF17403E, 0xFF0C2423 }
                : new int[] { 0xFF1B130D, 0xFF2B1D12, 0xFF1B130D }));
        ov.setAlpha(alpha);
        ov.setElevation(10000f);
        ImageView iv = new ImageView(a);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        try (InputStream in = a.getAssets().open(ASSET_ICON)) {
            Bitmap bm = BitmapFactory.decodeStream(in);
            BitmapDrawable bd = new BitmapDrawable(a.getResources(), bm);
            bd.setFilterBitmap(true);
            iv.setImageDrawable(bd);
        } catch (Throwable t) {
            Log.w(TAG, "icon load err: " + t);
        }
        android.util.DisplayMetrics dm = a.getResources().getDisplayMetrics();
        int side = Math.round(0.25f * Math.min(dm.widthPixels, dm.heightPixels));   // 25% of the natural screen width
        iv.setScaleX(0f); iv.setScaleY(0f); iv.setAlpha(0f);
        ov.addView(iv, new FrameLayout.LayoutParams(side, side, Gravity.CENTER));
        decor.addView(ov, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return ov;
    }

    private static void hideBars(Activity a) {
        try {
            WindowInsetsController c = a.getWindow().getInsetsController();
            if (c != null) {
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                c.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
            }
        } catch (Throwable ignored) {}
    }

    private static void restoreBars(Activity a) {
        try {
            WindowInsetsController c = a.getWindow().getInsetsController();
            if (c == null) return;
            int show = (sNavWasVisible ? WindowInsets.Type.navigationBars() : 0)
                    | (sStatusWasVisible ? WindowInsets.Type.statusBars() : 0);
            if (show != 0) c.show(show);
        } catch (Throwable ignored) {}
    }

    private static void playAudio(Context app) {
        releasePlayer();
        try {
            final MediaPlayer mp = new MediaPlayer();
            try (AssetFileDescriptor afd = app.getAssets().openFd(ASSET_AUDIO)) {
                mp.setDataSource(afd.getFileDescriptor(), afd.getStartOffset(), afd.getLength());
            }
            mp.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build());
            mp.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                @Override public void onCompletion(MediaPlayer p) { releasePlayer(); }
            });
            mp.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                @Override public boolean onError(MediaPlayer p, int w, int e) { releasePlayer(); return true; }
            });
            mp.prepare();
            sPlayer = mp;
            mp.start();
            MAIN.postDelayed(new Runnable() {   // hard cap: clip is ~1.4 s
                @Override public void run() { releasePlayer(); }
            }, 6000L);
        } catch (Throwable t) {
            Log.w(TAG, "audio err: " + t);
            releasePlayer();
        }
    }

    private static void releasePlayer() {
        MediaPlayer p = sPlayer;
        sPlayer = null;
        if (p != null) {
            try { p.release(); } catch (Throwable ignored) {}
            Log.i(TAG, "audio released");
        }
    }
}
