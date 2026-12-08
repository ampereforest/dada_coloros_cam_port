package com.oplus.camera.configure;

import android.util.Log;
import android.util.Size;

import java.lang.reflect.Field;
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
    }

    private DadaCameraConfig() {}

    public static String overrideW(String key) {
        return key != null ? W_OVERRIDES.get(key) : null;
    }

    public static String overrideY(String key) {
        return key != null ? Y_OVERRIDES.get(key) : null;
    }

    /**
     * Hooked into j9/a.e(mode, camId, algo): unlocks native Portrait bokeh blur slider,
     * portrait filters, and retouch/beauty controls without requiring OPPO dual-cam APS table entries.
     */
    public static boolean allowPortraitAlgo(String mode, String algo) {
        if (mode == null || algo == null) return false;
        if (!"portrait".equals(mode)) return false;
        return algo.contains("bokeh")
                || algo.contains("blur")
                || algo.contains("portrait")
                || algo.contains("filter")
                || algo.contains("beauty");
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
                Log.i("DadaCameraConfig", "augmentFeatureSet(" + mode + "): added high_resolution+zoom");
            } else if ("night_mode".equals(mode)) {
                out.add("com.oplus.camera.feature.zoom");
                out.add("com.oplus.camera.feature.night_tripod");
                out.add("com.oplus.camera.feature.night_pro");
                out.add("com.oplus.camera.feature.filter");
                out.add("com.oplus.camera.feature.dual_style_chose");
                out.add("com.oplus.camera.feature.timer_shutter");
                out.add("com.oplus.camera.feature.picture_ratio");
                Log.i("DadaCameraConfig", "augmentFeatureSet(night_mode): added zoom+tripod+pro+filter+style+timer+ratio");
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
}
