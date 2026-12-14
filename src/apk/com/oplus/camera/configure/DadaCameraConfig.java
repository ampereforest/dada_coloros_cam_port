package com.oplus.camera.configure;

import android.app.Activity;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.util.Size;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Set;

/**
 * Central feature override table for OPPO Find X10 Pro Max (PMX110) Hasselblad Camera Port on Xiaomi 15 (dada).
 * Zero loops, O(1) HashMap lookup.
 * Also hosts lightweight Portrait APS algo gate helper and PRO 12.5MP / 50MP resolution resolver.
 */
public final class DadaCameraConfig {
    private static final HashMap<String, String> W_OVERRIDES = new HashMap<>();
    private static final HashMap<String, String> Y_OVERRIDES = new HashMap<>();
    public static volatile boolean sIsMasterModeActive = false;
    public static volatile boolean sIsVideoModeActive = false;
    private static volatile Object sLastDecisionResult = null;
    private static volatile java.lang.ref.WeakReference<Object> sActiveCaptureProcRef = null;
    private static volatile java.lang.ref.WeakReference<Object> sActiveCaptureInfoRef = null;

    public static void recordActiveCapture(Object captureProc, Object captureInfo) {
        if (captureProc != null && captureInfo != null) {
            sActiveCaptureProcRef = new java.lang.ref.WeakReference<>(captureProc);
            sActiveCaptureInfoRef = new java.lang.ref.WeakReference<>(captureInfo);
        }
    }

    /**
     * One-shot unlock called when DadaCameraEnhancer.interceptJpeg50MP() intercepts a RAW_SENSOR,
     * 50MP JPEG, or Night capture (bypassing APS). Invokes CaptureProcessor.v(info, true) on the
     * main thread after a single 90ms settle post so mForegroundCaptureId resets to -1 and top bar,
     * Format pill, Extra HD submenu, zoom, shutter, and mode switch unlock cleanly. Zero loops.
     */
    public static void completeActiveCapture() {
        completeActiveCaptureDelayed(90L);
    }

    /**
     * Section 1B: Fast 20ms foreground CaptureProcessor unlock once HAL burst frames are handed off
     * to DadaIspEngine's background FIFO queue, enabling fluid 10x rapid-fire shutter taps.
     */
    public static void completeActiveCaptureFast() {
        completeActiveCaptureDelayed(20L);
    }

    private static void completeActiveCaptureDelayed(long delayMs) {
        java.lang.ref.WeakReference<Object> pr = sActiveCaptureProcRef;
        java.lang.ref.WeakReference<Object> ir = sActiveCaptureInfoRef;
        final Object proc = (pr != null) ? pr.get() : null;
        final Object info = (ir != null) ? ir.get() : null;
        if (proc == null || info == null) return;
        new android.os.Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    Method m = proc.getClass().getMethod("v", info.getClass(), boolean.class);
                    m.invoke(proc, info, Boolean.TRUE);
                    Log.i("DadaCameraConfig", "completeActiveCapture: CaptureProcessor.v(info, true) unlocked UI cleanly");
                } catch (Throwable t) {
                    Log.w("DadaCameraConfig", "completeActiveCapture err: " + t);
                }
            }
        }, delayMs);
    }

    /**
     * Hooked into CaptureProcessor.capture() right after fetching decisionResult (Lcb/e;).
     * Caches valid non-null decisionResults and provides a safe fallback (cached Lcb/e or fresh
     * default Lcb/e with a=true, f=1, e=null) when mid-session ModeManager.reconfigureSession()
     * (e.g. MASTER 50MP / RAW toggle) clears CaptureProcessor.A before APS posts a new decision.
     */
    public static Object ensureDecisionResult(Object cur) {
        if (cur != null) {
            sLastDecisionResult = cur;
            return cur;
        }
        Object cached = sLastDecisionResult;
        if (cached != null) {
            try {
                Field fErr = cached.getClass().getField("e");
                if (fErr.get(cached) == null) {
                    Field fAllow = cached.getClass().getField("a");
                    fAllow.setBoolean(cached, true);
                    Field fCnt = cached.getClass().getField("f");
                    if (fCnt.getInt(cached) <= 0) {
                        fCnt.setInt(cached, 1);
                    }
                    Log.i("DadaCameraConfig", "ensureDecisionResult: reusing cached Lcb/e after session reconfigure");
                    return cached;
                }
            } catch (Throwable ignored) {}
        }
        try {
            Class<?> cls = Class.forName("cb.e");
            Object fresh = cls.getDeclaredConstructor().newInstance();
            Log.i("DadaCameraConfig", "ensureDecisionResult: created fresh default Lcb/e after session reconfigure");
            return fresh;
        } catch (Throwable t) {
            Log.w("DadaCameraConfig", "ensureDecisionResult err: " + t);
            return null;
        }
    }

    static {
        // 1. Authentic Hasselblad UI & Branding
        Y_OVERRIDES.put("com.oplus.use.hasselblad.style.support", "1");
        W_OVERRIDES.put("com.oplus.use.hasselblad.style.support", "true");
        W_OVERRIDES.put("com.oplus.professional.use.hasselblad.style.support", "true");
        W_OVERRIDES.put("com.oplus.camera.hasselblad.super.definition.support", "true");
        W_OVERRIDES.put("com.oplus.camera.hasselblad.super.definition.4k.live.support", "true");
        W_OVERRIDES.put("com.oplus.camera.feature.xpan", "true");

        // 2. Hasselblad Dual Picture Styles (Vibrant vs Natural)
        String styleModes = "common,portrait,night,professional";
        W_OVERRIDES.put("com.oplus.dual.style.new.support", styleModes);
        W_OVERRIDES.put("com.oplus.dual.style.support", styleModes);

        // 3. Hasselblad Watermark & Frame Watermark Settings
        W_OVERRIDES.put("com.oplus.camera.support.custom.hasselblad.watermark", "true");
        W_OVERRIDES.put("com.oplus.watermark.master.enable", "true");
        W_OVERRIDES.put("com.oplus.support.new.master.watermark", "true");
        W_OVERRIDES.put("com.oplus.camera.watermark.capture.enable", "true");
        W_OVERRIDES.put("com.oplus.hasselblad.watermark.edit.enable", "true");
        W_OVERRIDES.put("com.oplus.camera.support.frame.watermark", "true");
        W_OVERRIDES.put("com.oplus.camera.support.ai.master.watermark", "true");
        W_OVERRIDES.put("com.oplus.camera.support.custom.color.watermark", "true");

        // 4. Full Rear & Front Video Resolution + 60fps Matrix
        W_OVERRIDES.put("com.oplus.feature.video.4k.support", "true");
        W_OVERRIDES.put("com.oplus.feature.video.8k.support", "true");
        W_OVERRIDES.put("com.oplus.feature.video.720p.60fps.support", "true");
        W_OVERRIDES.put("com.oplus.feature.video.1080p.60fps.support", "true");
        W_OVERRIDES.put("com.oplus.feature.video.4k.60fps.support", "true");
        W_OVERRIDES.put("com.oplus.feature.video.4g.720p.60fps.support", "true");
        W_OVERRIDES.put("com.oplus.feature.video.4g.1080p.60fps.support", "true");
        W_OVERRIDES.put("com.oplus.feature.video.8k.hevc.support.only", "true");
        W_OVERRIDES.put("com.oplus.feature.video.4k30fps.tele.support", "true");
        W_OVERRIDES.put("com.oplus.feature.video.4k60fps.tele.support", "true");
        W_OVERRIDES.put("com.oplus.feature.video.1080p60fps.tele.support", "true");
        W_OVERRIDES.put("com.oplus.feature.video.720p60fps.tele.support", "true");
        W_OVERRIDES.put("com.oplus.feature.video.4k60fps.ultrawide.support", "true");
        // Video SAT 60fps & 4K60 seamless lens switching (unlocks 0.6x ultrawide during 1080p60/4K60 recording)
        W_OVERRIDES.put("com.oplus.feature.video.sat.support", "true");
        W_OVERRIDES.put("com.oplus.feature.video.sat.mask", "7");
        W_OVERRIDES.put("com.oplus.feature.sat.60fps.hide.ultra.wide.icon", "false");
        W_OVERRIDES.put("com.oplus.feature.sat.hide.ultra.wide.icon", "false");
        W_OVERRIDES.put("com.oplus.ultra.wide.4K.or.60fps.support", "true");
        W_OVERRIDES.put("com.oplus.video.sat.60fps.main.zoom.range", "0.6,10.0");
        W_OVERRIDES.put("com.oplus.feature.video.super.eis.sat.support", "true");
        W_OVERRIDES.put("com.oplus.camera.video.60fps.super.eis.force_nonsat", "false");
        W_OVERRIDES.put("com.oplus.feature.master.video.24fps.support", "true");
        W_OVERRIDES.put("com.oplus.feature.master.video.8k.support", "true");
        // Front selfie video: 720p30/60, 1080p30/60, 4K30/60
        W_OVERRIDES.put("com.oplus.feature.front.video.4k.support", "true");
        W_OVERRIDES.put("com.oplus.feature.video.front.720p.60fps.support", "true");
        W_OVERRIDES.put("com.oplus.feature.video.front.1080p.60fps.support", "true");
        W_OVERRIDES.put("com.oplus.feature.video.front.4k.60fps.support", "true");

        // 5. True Hardware 50MP (8192x6144) HASSELBLAD HI-RES & PRO 12.5MP / 50MP Switcher
        W_OVERRIDES.put("com.oplus.feature.high.pixel.support", "true");
        W_OVERRIDES.put("com.oplus.feature.ai.scenery.mode.high.pixel.support", "true");
        W_OVERRIDES.put("com.oplus.camera.high_pixel.50m.support", "true");
        W_OVERRIDES.put("com.oplus.high.picturesize", "8192x6144");
        W_OVERRIDES.put("com.oplus.high.picturesize.name", "5000");
        W_OVERRIDES.put("com.oplus.high.picturesize.upscale.50m", "false");
        W_OVERRIDES.put("com.oplus.high.picturesize.upscale.support", "false");
        W_OVERRIDES.put("com.oplus.front.high.picturesize", "3264x2448");
        // PRO mode native 12.5MP <-> 50MP resolution toggle (pref_high_resolution_key)
        W_OVERRIDES.put("com.oplus.high.resolution.support", "true");
        W_OVERRIDES.put("com.oplus.highpicture.pro.support", "true");
        W_OVERRIDES.put("com.oplus.hsprofessional.watermark.ultrapicturesize.support", "true");

        // 6. PORTRAIT Mode: 1x (23mm) & 2.6x (60mm) lens switching + Bokeh Blur Slider + Filters + Retouch
        W_OVERRIDES.put("com.oplus.portrait.half.body.support", "true");
        W_OVERRIDES.put("com.oplus.rear.portrait.zoom.support", "true");
        W_OVERRIDES.put("com.oplus.available.none.sat.portrait.all.zoomvalues", "1.0,2.6");
        W_OVERRIDES.put("com.oplus.available.none.sat.portrait.lens.focal.length", "23,60");
        W_OVERRIDES.put("com.oplus.portrait.zoom.value.default", "1.0");
        W_OVERRIDES.put("com.oplus.portrait.zoom.focal.length.change.type", "2");
        W_OVERRIDES.put("com.oplus.portrait.max.zoom.value", "2.6");
        W_OVERRIDES.put("com.oplus.switch.lens.focal.length.support", "true");
        // Single-bokeh keeps Xiaomi Camera 0 single-stream session clean while enabling blur slider, filters & beauty
        W_OVERRIDES.put("com.oplus.rear.single.bokeh.support", "true");
        W_OVERRIDES.put("com.oplus.single.portrait.support", "true");
        W_OVERRIDES.put("com.oplus.camera.feature.portrait.blur", "true");
        W_OVERRIDES.put("com.oplus.portrait.blur.level.enable", "true");
        W_OVERRIDES.put("com.oplus.blur.new.design", "true");
        W_OVERRIDES.put("com.oplus.bokeh.beauty.support", "true");
        W_OVERRIDES.put("com.oplus.feature.custom.beauty.back.camera.support", "true");
        W_OVERRIDES.put("com.oplus.feature.face.beauty.custom.menu.support", "true");
        // Use built-in populated ColorOS/Hasselblad Filter carousel instead of online-only portrait_new_style
        W_OVERRIDES.put("com.oplus.feature.portrait.new.style.support", "false");

        // 7. NIGHT Mode: Native Night UI controls (Tripod, Pro Night, Countdown, Multi-Lens)
        W_OVERRIDES.put("com.oplus.feature.suppernight.support", "true");
        W_OVERRIDES.put("com.oplus.yuv.night.support", "true");
        W_OVERRIDES.put("com.oplus.night.tripod.support", "true");
        W_OVERRIDES.put("com.oplus.night.pro.support", "true");
        W_OVERRIDES.put("com.oplus.night.mode.shutter.countdown.support", "true");
        W_OVERRIDES.put("com.oplus.nightmode.support.more.lens.focal", "true");
        W_OVERRIDES.put("com.oplus.night.mode.max.zoom.support", "true");
        W_OVERRIDES.put("com.oplus.feature.night.pro.none.sat.tele.support", "true");
        W_OVERRIDES.put("com.oplus.feature.night.pro.none.sat.wide.support", "true");

        // 8. SLOW MOTION: All 6 Clean Modes (720p/1080p/4K @ 120fps/240fps), zero APS AI interpolation
        W_OVERRIDES.put("com.oplus.feature.slowvideo.720p.support", "true");
        W_OVERRIDES.put("com.oplus.feature.slowvideo.1080p.support", "true");
        W_OVERRIDES.put("com.oplus.feature.slowvideo.4k.support", "true");
        W_OVERRIDES.put("com.oplus.tunning.4k.hfr.fps", "120");
        W_OVERRIDES.put("com.oplus.slow.video.720p.default.value", "240");
        W_OVERRIDES.put("com.oplus.slow.video.1080p.default.value", "240");
        W_OVERRIDES.put("com.oplus.slow.video.hfr.120fps.videotype", "video_120fps");
        W_OVERRIDES.put("com.oplus.slow.video.hfr.240fps.videotype", "video_240fps");
        W_OVERRIDES.put("com.oplus.slow.video.intelligent.high.frame.enable", "false");
        W_OVERRIDES.put("com.oplus.feature.intelligent.high.frame.support", "false");

        // 9. FRONT SELFIE 0.8x (Full Wide FOV) & 1x Lens/FOV Switch
        W_OVERRIDES.put("com.oplus.feature.front.camera.auto.zoom.support", "true");
        W_OVERRIDES.put("com.oplus.camera.front.wide.zoom.min.value", "0.8");
        W_OVERRIDES.put("com.oplus.feature.front.zoom.force.in.hal", "true");
        W_OVERRIDES.put("com.oplus.common.video.default.front.zoom.value", "1.0");

        // 10. Native Find X9/X10 Global EV Top-Bar Toggle ("EV 0.0") & Bottom "Exposure setting" Slider (-2.0..+2.0)
        W_OVERRIDES.put("com.oplus.global.ev.support", "true");
        W_OVERRIDES.put("com.oplus.video.global.ev.support", "true");
        W_OVERRIDES.put("com.oplus.portrait.global.ev.support", "true");
        W_OVERRIDES.put("com.oplus.high_pixel.global.ev.support", "true");
        W_OVERRIDES.put("com.oplus.street.global.ev.support", "true");

        // 11. Authentic Find X9/X10 COUI Liquid Glass (cross-window frosted blur + dark-glass shutter ring + inner specular shadow)
        W_OVERRIDES.put("com.oplus.camera.support.cross.window.blur", "true");

        // 12. Native Photo (common) mode Filter (right of zoom bar) & Beautify (left of zoom bar) controls
        W_OVERRIDES.put("com.oplus.feature.face.beauty.custom.menu.refinement.support", "true");
        W_OVERRIDES.put("com.oplus.feature.custom.beauty.support", "true");
        W_OVERRIDES.put("com.oplus.feature.filter.support", "true");
        W_OVERRIDES.put("com.oplus.common.filter.support", "true");
        W_OVERRIDES.put("com.oplus.hasselblad.filter.support", "true");
        W_OVERRIDES.put("com.oplus.master.filter.support", "true");

        // 13. Section 6: Native Find X9/X10 Hasselblad MASTER Mode (renames PRO -> MASTER, Auto/Pro toggle,
        //     Master Effect tone sliders [Contrast/Warmth/Cyan-Magenta/Vignette], and JPG/JPG MAX/RAW/RAW MAX [URAW])
        W_OVERRIDES.put("com.oplus.feature.master.mode.version", "2.1");
        W_OVERRIDES.put("com.oplus.camera.master.captureparam.version", "2");
        W_OVERRIDES.put("com.oplus.feature.effect.style.support", "true");
        W_OVERRIDES.put("com.oplus.feature.master.mode.sat.support", "true");
        W_OVERRIDES.put("com.oplus.feature.master.mode.guide", "false");
        W_OVERRIDES.put("com.oplus.feature.master.film.filter.label.enable", "true");
        W_OVERRIDES.put("com.oplus.feature.professional.raw.support", "false");
        W_OVERRIDES.put("com.oplus.feature.professional.super.raw.support", "true");
        W_OVERRIDES.put("com.oplus.feature.master.hq.raw.support", "true");
        W_OVERRIDES.put("com.oplus.feature.master.jpg.max.support", "true");
        W_OVERRIDES.put("com.oplus.feature.capture.mode.raw.support", "true");
        W_OVERRIDES.put("com.oplus.feature.professional.multi.picturesize.raw", "true");
        W_OVERRIDES.put("com.oplus.feature.professional.dng.encode.inAps", "false");
        W_OVERRIDES.put("com.oplus.disable.raw", "false");
        W_OVERRIDES.put("com.oplus.feature.raw.camera.type.support", "rear_main,rear_wide,rear_tele,rear_sat");
    }

    private DadaCameraConfig() {}

    public static String overrideW(String key) {
        return key != null ? W_OVERRIDES.get(key) : null;
    }

    public static String overrideY(String key) {
        return key != null ? Y_OVERRIDES.get(key) : null;
    }

    /**
     * Hooked at exit of CommonVideoMode (module/a.E7):
     * Keeps rear Video (720p/1080p/4K @ 30fps & 60fps) in unified Camera 0 SAT mode so
     * ZoomUIManager.C0() preserves mCameraMinZoomValue=0.6f and never disables 0.6x during recording.
     * Leaves Front camera, 8K, and 120fps untouched.
     */
    public static void fixVideoSatZoomConfig(Object cfg) {
        if (cfg == null) return;
        try {
            Class<?> cls = cfg.getClass();
            boolean front = cls.getField("C").getBoolean(cfg);
            boolean sat = cls.getField("e").getBoolean(cfg);
            boolean m = cls.getField("m").getBoolean(cfg);
            boolean n = cls.getField("n").getBoolean(cfg);
            boolean hideUw = cls.getField("K").getBoolean(cfg);
            float fps = cls.getField("H0").getFloat(cfg);
            String size = (String) cls.getField("I0").get(cfg);
            if (!front && !"video_size_8k".equals(size) && fps <= 60.5f) {
                cls.getField("e").setBoolean(cfg, true);
                cls.getField("m").setBoolean(cfg, false);
                cls.getField("n").setBoolean(cfg, false);
                cls.getField("K").setBoolean(cfg, false);
                Log.i("DadaCameraConfig", "fixVideoSatZoomConfig: unlocked rear SAT 0.6x (size="
                        + size + " fps=" + fps + " prev sat=" + sat + " m=" + m + " n=" + n + " K=" + hideUw + ")");
            }
        } catch (Throwable t) {
            Log.w("DadaCameraConfig", "fixVideoSatZoomConfig err: " + t);
        }
    }

    /**
     * Hooked into j9/a.e(mode, camId, algo): unlocks native Portrait bokeh blur slider,
     * portrait filters, and retouch/beauty controls without requiring OPPO dual-cam APS table entries.
     */
    public static boolean allowPortraitAlgo(String mode, String algo) {
        if (mode == null || algo == null) return false;
        if ("portrait".equals(mode)) {
            return algo.contains("bokeh")
                    || algo.contains("blur")
                    || algo.contains("portrait")
                    || algo.contains("filter")
                    || algo.contains("beauty");
        }
        if ("common".equals(mode) || "photo".equals(mode) || "common_mode".equals(mode) || "photo_mode".equals(mode)) {
            return algo.contains("filter")
                    || algo.contains("beauty")
                    || algo.contains("face_beauty");
        }
        return false;
    }

    /**
     * Hooked into FeatureConfigureAdapter.getFeatureInfoList(I):
     * PMX110's protobuf defines Portrait features under rear_portrait/rear_sat rather than rear_main,
     * and omits high_resolution on some Pro entries. Augment the Set cleanly so Portrait unlocks
     * 1x/2.6x zoom, bokeh blur slider, filters & beauty, and PRO unlocks 12.5MP/50MP high_resolution.
     */
    public static void augmentFeatureSet(Object protoCfg, Set<String> out) {
        if (protoCfg == null || out == null) return;
        try {
            Field fMode = protoCfg.getClass().getDeclaredField("mModeName");
            fMode.setAccessible(true);
            String mode = (String) fMode.get(protoCfg);
            sIsMasterModeActive = ("professional_mode".equals(mode) || "master_mode".equals(mode));
            sIsVideoModeActive = (mode != null && (mode.contains("video") || mode.contains("Video") || "movie_mode".equals(mode)));
            if ("portrait_mode".equals(mode)) {
                out.add("com.oplus.camera.feature.zoom");
                out.add("com.oplus.camera.feature.portrait.blur");
                out.add("com.oplus.camera.feature.filter");
                out.add("com.oplus.camera.feature.beauty");
                out.add("com.oplus.camera.feature.face_detect");
                out.add("com.oplus.camera.feature.dual_style_chose");
                Log.i("DadaCameraConfig", "augmentFeatureSet(portrait_mode): added zoom+portrait.blur+filter+beauty+face_detect");
            } else if ("professional_mode".equals(mode) || "master_mode".equals(mode)) {
                out.add("com.oplus.camera.feature.high_resolution");
                out.add("com.oplus.camera.feature.zoom");
                out.add("com.oplus.camera.feature.raw");
                out.add("com.oplus.camera.feature.master_effect");
                out.add("com.oplus.camera.feature.filter");
                Log.i("DadaCameraConfig", "augmentFeatureSet(" + mode + "): added high_resolution+zoom+raw+master_effect+filter");
            } else if ("night_mode".equals(mode)) {
                out.add("com.oplus.camera.feature.zoom");
                out.add("com.oplus.camera.feature.night_tripod");
                out.add("com.oplus.camera.feature.night_pro");
                out.add("com.oplus.camera.feature.filter");
                out.add("com.oplus.camera.feature.dual_style_chose");
                out.add("com.oplus.camera.feature.timer_shutter");
                out.add("com.oplus.camera.feature.picture_ratio");
                Log.i("DadaCameraConfig", "augmentFeatureSet(night_mode): added zoom+tripod+pro+filter+style+timer+ratio");
            } else if ("common".equals(mode) || "common_mode".equals(mode) || "photo_mode".equals(mode) || "photo".equals(mode)) {
                out.add("com.oplus.camera.feature.filter");
                out.add("com.oplus.camera.feature.beauty");
                out.add("com.oplus.camera.feature.face_detect");
                out.add("com.oplus.camera.feature.dual_style_chose");
                Log.i("DadaCameraConfig", "augmentFeatureSet(" + mode + "): added filter+beauty+face_detect+dual_style_chose");
            }
            // Ensure Front Selfie 0.8x / 1x zoom pills are present on front_main
            try {
                Field fCam = protoCfg.getClass().getDeclaredField("mCameraType");
                fCam.setAccessible(true);
                Object camObj = fCam.get(protoCfg);
                if (camObj != null && String.valueOf(camObj).startsWith("front")) {
                    out.add("com.oplus.camera.feature.zoom");
                }
            } catch (Throwable ignored) {}
        } catch (Throwable t) {
            Log.w("DadaCameraConfig", "augmentFeatureSet err: " + t);
        }
    }

    public static boolean isSlowMoKey(String key) {
        return key != null && key.contains("slow_video");
    }

    /**
     * Hooked into hb/j.c() & hb/j.b(): allows all 6 Slow-Mo combinations (720p/1080p/4K x 120/240fps)
     * without PMX110 protobuf conflict table downgrading 4K240 -> 1080p or 720p120 -> 240fps.
     */
    public static boolean isSlowMoConflictBypass(String keyA, String keyB) {
        return isSlowMoKey(keyA) && isSlowMoKey(keyB);
    }

    /**
     * Hooked into qm/m.dk(): resolves exact Slow-Mo capture rate (120.0 or 240.0) so MediaCodec
     * and pm/k$b PTS stretcher always apply exact 4x (120fps) or 8x (240fps) slow-motion stretch.
     */
    public static Double resolveSlowMoCaptureRate(String orig) {
        try {
            Class<?> dmCls = Class.forName("com.oplus.camera.data.DataManager");
            Object dm = dmCls.getMethod("getInstance").invoke(null);
            if (dm != null) {
                Class<?> jda = Class.forName("jd.a");
                Class<?> dkCls = Class.forName("com.oplus.camera.data.DataKey");
                // jd.a.f is pref_slow_video_rear_fps_v2_key
                Object fpsKey = jda.getField("f").get(null);
                Object val = dmCls.getMethod("b", dkCls, Object.class).invoke(dm, fpsKey, "");
                if (val != null) {
                    String s = String.valueOf(val).trim();
                    if ("120".equals(s) || "240".equals(s)) {
                        return Double.valueOf(Double.parseDouble(s));
                    }
                }
            }
        } catch (Throwable ignored) {}
        if (orig != null && !orig.isEmpty()) {
            try {
                double d = Double.parseDouble(orig);
                if (d > 0.0) return Double.valueOf(d);
            } catch (Throwable ignored) {}
        }
        return Double.valueOf(240.0);
    }

    /**
     * Hooked into pm/l0.smali MediaFormat setup: keeps SM8750 QTI hardware video encoder
     * synced to locked 60fps SESSION_REGULAR readout across 720p/1080p/4K while preserving o1=4x/8x PTS stretch.
     */
    public static int clampSlowMoEncoderFps(int width, int fps) {
        if (fps > 60) {
            return 60;
        }
        return fps;
    }

    /**
     * Hooked into HSProfessionalCapMode (hm/r.W9) & ProfessionalCapMode (hm/n1.W9):
     * returns true hardware 50MP (8192x6144) when pref_high_resolution_key is "on" on main lens,
     * otherwise returns null so stock 12.5MP (4096x3072) sizing runs untouched.
     */
    public static Size getProHighResSizeIfEnabled() {
        try {
            Class<?> dmCls = Class.forName("com.oplus.camera.data.DataManager");
            Object dm = dmCls.getMethod("getInstance").invoke(null);
            if (dm != null) {
                Class<?> p9e = Class.forName("p9.e");
                Class<?> dkCls = Class.forName("com.oplus.camera.data.DataKey");
                Object hiKey = p9e.getField("t").get(null);
                Object hiVal = dmCls.getMethod("b", dkCls, Object.class).invoke(dm, hiKey, "off");
                if ("on".equals(String.valueOf(hiVal))) {
                    Object lensKey = p9e.getField("w").get(null);
                    Object lensVal = dmCls.getMethod("b", dkCls, Object.class).invoke(dm, lensKey, "camera_main");
                    String lens = lensVal != null ? String.valueOf(lensVal) : "camera_main";
                    if ("camera_main".equals(lens) || lens.isEmpty()) {
                        return new Size(8192, 6144);
                    }
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    /**
     * Hooked into CameraMenuContainerExpandTopSingle$c.a(II):
     * After picking Vibrant / Natural (pref_dual_style_key), auto-collapse the expanded top-left capsule
     * cleanly via Lbq/h;->U()V (or top_expand_touch_mask touch dispatch) so the full-screen
     * top_expand_touch_mask (0x7f0907ac) never lingers and swallows subsequent shutter / EV / Flash taps.
     * Strictly one-shot delayed UI posts — zero polling loops.
     */
    public static void maybeAutoCollapseTopExpand(final View expandView, Object optionInfo) {
        if (expandView == null || optionInfo == null) return;
        try {
            Method mKey = optionInfo.getClass().getMethod("getOptionKey");
            Object kObj = mKey.invoke(optionInfo);
            String key = (kObj instanceof String) ? (String) kObj : "";
            if (!"pref_dual_style_key".equals(key) && !"pref_super_raw_control_key".equals(key)) return;

            Log.i("DadaCameraConfig", "maybeAutoCollapseTopExpand: scheduling collapse for " + key);
            expandView.postDelayed(new Runnable() {
                @Override
                public void run() {
                    boolean invoked = false;
                    try {
                        Field fc = expandView.getClass().getField("c");
                        Object cb = fc.get(expandView);
                        if (cb != null) {
                            try {
                                Method mu = cb.getClass().getMethod("U");
                                mu.invoke(cb);
                                invoked = true;
                                Log.i("DadaCameraConfig", "maybeAutoCollapseTopExpand: collapsed via c.U()");
                            } catch (NoSuchMethodException ignored) {}
                        }
                    } catch (Throwable ignored) {}

                    if (!invoked) {
                        try {
                            View root = expandView.getRootView();
                            if (root != null) {
                                int maskId = expandView.getResources().getIdentifier(
                                        "top_expand_touch_mask", "id", expandView.getContext().getPackageName());
                                if (maskId == 0) maskId = 0x7f0907ac;
                                View mask = root.findViewById(maskId);
                                if (mask != null && mask.getVisibility() == View.VISIBLE) {
                                    long now = SystemClock.uptimeMillis();
                                    MotionEvent down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 16f, 16f, 0);
                                    MotionEvent up = MotionEvent.obtain(now, now + 10L, MotionEvent.ACTION_UP, 16f, 16f, 0);
                                    mask.dispatchTouchEvent(down);
                                    mask.dispatchTouchEvent(up);
                                    down.recycle();
                                    up.recycle();
                                    invoked = true;
                                    Log.i("DadaCameraConfig", "maybeAutoCollapseTopExpand: collapsed via top_expand_touch_mask");
                                }
                            }
                        } catch (Throwable t) {
                            Log.w("DadaCameraConfig", "maybeAutoCollapseTopExpand mask err: " + t);
                        }
                    }
                }
            }, 140L);

            // One-shot safety check after collapse animation finishes (~400ms): ensure mask cannot stay stuck
            expandView.postDelayed(new Runnable() {
                @Override
                public void run() {
                    try {
                        View root = expandView.getRootView();
                        if (root == null) return;
                        String pkg = expandView.getContext().getPackageName();
                        int maskId = expandView.getResources().getIdentifier("top_expand_touch_mask", "id", pkg);
                        if (maskId == 0) maskId = 0x7f0907ac;
                        View mask = root.findViewById(maskId);
                        if (mask != null && mask.getVisibility() == View.VISIBLE
                                && (expandView.getVisibility() != View.VISIBLE || expandView.getAlpha() < 0.05f)) {
                            mask.setVisibility(View.GONE);
                            Log.w("DadaCameraConfig", "maybeAutoCollapseTopExpand: cleared stale top_expand_touch_mask");
                        }
                        for (String barName : new String[]{"oplus_setting_bar_left", "oplus_setting_bar_right"}) {
                            int barId = expandView.getResources().getIdentifier(barName, "id", pkg);
                            View bar = (barId != 0) ? root.findViewById(barId) : null;
                            if (bar != null && expandView.getVisibility() != View.VISIBLE) {
                                restoreSettingBarContainer(bar);
                            }
                        }
                    } catch (Throwable ignored) {}
                }
            }, 520L);
        } catch (Throwable t) {
            Log.w("DadaCameraConfig", "maybeAutoCollapseTopExpand err: " + t);
        }
    }

    private static int restoreSettingBarContainer(View bar) {
        int count = 0;
        if (bar == null) return 0;
        if (!bar.isEnabled()) {
            bar.setEnabled(true);
            count++;
        }
        if (bar.getVisibility() == View.VISIBLE && bar.getAlpha() < 0.99f) {
            bar.setAlpha(1.0f);
        }
        if (bar instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) bar;
            for (int i = 0; i < vg.getChildCount(); i++) {
                View ch = vg.getChildAt(i);
                if (ch == null) continue;
                boolean changed = false;
                if (!ch.isEnabled()) {
                    ch.setEnabled(true);
                    changed = true;
                }
                if (!ch.isClickable()) {
                    ch.setClickable(true);
                    changed = true;
                }
                if (ch.getVisibility() == View.VISIBLE && ch.getAlpha() < 0.99f) {
                    ch.setAlpha(1.0f);
                }
                if (ch instanceof ViewGroup) {
                    ViewGroup sub = (ViewGroup) ch;
                    for (int j = 0; j < sub.getChildCount(); j++) {
                        View sc = sub.getChildAt(j);
                        if (sc != null && !sc.isEnabled()) {
                            sc.setEnabled(true);
                        }
                    }
                }
                if (changed) count++;
            }
        }
        return count;
    }

    private static boolean hasVisibleExpandMenu(View v) {
        if (v == null || v.getVisibility() != View.VISIBLE || v.getAlpha() < 0.05f) return false;
        String cn = v.getClass().getName();
        if (cn.contains("CameraMenuContainerExpandTop")) {
            return true;
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                if (hasVisibleExpandMenu(vg.getChildAt(i))) return true;
            }
        }
        return false;
    }

    private static void restoreTopBarViews(Activity act, String phase) {
        if (act == null || act.isFinishing() || act.isDestroyed()) return;
        try {
            Window win = act.getWindow();
            if (win == null) return;
            View root = win.getDecorView();
            if (root == null) return;
            String pkg = act.getPackageName();
            boolean expandVisible = hasVisibleExpandMenu(root);
            int restored = 0;
            if (!expandVisible) {
                int maskId = act.getResources().getIdentifier("top_expand_touch_mask", "id", pkg);
                if (maskId == 0) maskId = 0x7f0907ac;
                View mask = root.findViewById(maskId);
                if (mask != null && mask.getVisibility() == View.VISIBLE) {
                    mask.setVisibility(View.GONE);
                    restored++;
                }
                for (String barName : new String[]{"oplus_setting_bar_left", "oplus_setting_bar_middle", "oplus_setting_bar_right"}) {
                    int barId = act.getResources().getIdentifier(barName, "id", pkg);
                    if (barId != 0) {
                        restored += restoreSettingBarContainer(root.findViewById(barId));
                    }
                }
            }
            if (restored > 0) {
                Log.i("DadaCameraConfig", "reenableTopSettingBar(" + phase + "): restored " + restored + " items");
            }
        } catch (Throwable t) {
            Log.w("DadaCameraConfig", "reenableTopSettingBar err: " + t);
        }
    }

    /**
     * Hooked into BaseMode.fh(ZZJZ)V ("CameraTest Shutter clickable Restart"):
     * Without OPPO APS, stock Hal_captureFail re-enables the shutter/beauty/filter buttons but leaves
     * oplus_setting_bar_left (Flash, Dual Style, Global EV) and oplus_setting_bar_right (6-dot submenu)
     * stuck at enabled=false, clickable=false. Restore them immediately plus two one-shot posts
     * (150ms, 420ms) after trailing capture callbacks settle — zero loops.
     */
    public static void reenableTopSettingBar(Object baseMode) {
        if (baseMode == null) return;
        try {
            Activity act = null;
            Class<?> cls = baseMode.getClass();
            while (cls != null && act == null) {
                try {
                    Field f = cls.getDeclaredField("Z0");
                    f.setAccessible(true);
                    Object o = f.get(baseMode);
                    if (o instanceof Activity) {
                        act = (Activity) o;
                        break;
                    }
                } catch (NoSuchFieldException ignored) {}
                cls = cls.getSuperclass();
            }
            if (act == null) return;
            final Activity fAct = act;
            Runnable immediate = new Runnable() {
                @Override
                public void run() {
                    restoreTopBarViews(fAct, "now");
                    Window w = fAct.getWindow();
                    View d = (w != null) ? w.getDecorView() : null;
                    if (d != null) {
                        d.postDelayed(new Runnable() {
                            @Override
                            public void run() {
                                restoreTopBarViews(fAct, "150ms");
                            }
                        }, 150L);
                        d.postDelayed(new Runnable() {
                            @Override
                            public void run() {
                                restoreTopBarViews(fAct, "420ms");
                            }
                        }, 420L);
                    }
                }
            };
            if (Looper.myLooper() == Looper.getMainLooper()) {
                immediate.run();
            } else {
                fAct.runOnUiThread(immediate);
            }
        } catch (Throwable t) {
            Log.w("DadaCameraConfig", "reenableTopSettingBar lookup err: " + t);
        }
    }
}
