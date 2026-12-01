package com.oplus.camera.configure;

import java.util.HashMap;

/**
 * Central feature override table for OPPO Find X10 Pro Max (PMX110) Hasselblad Camera Port on Xiaomi 15 (dada).
 * Zero loops, O(1) HashMap lookup.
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
        W_OVERRIDES.put("com.oplus.hasselblad.portrait.calibration", "true");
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
        W_OVERRIDES.put("com.oplus.feature.video.front.1080p.60fps.support", "true");
        W_OVERRIDES.put("com.oplus.feature.video.front.4k.60fps.support", "true");

        // 5. 50MP & High-Res Modes (use HAL-supported 4096x3072 on cameraUser=0 opMode=0 so createCaptureSession succeeds cleanly)
        W_OVERRIDES.put("com.oplus.feature.high.pixel.support", "true");
        W_OVERRIDES.put("com.oplus.feature.ai.scenery.mode.high.pixel.support", "true");
        W_OVERRIDES.put("com.oplus.high.picturesize.upscale.50m", "true");
        W_OVERRIDES.put("com.oplus.camera.high_pixel.50m.support", "true");
        W_OVERRIDES.put("com.oplus.high.picturesize", "4096x3072");
        W_OVERRIDES.put("com.oplus.high.picturesize.name", "50");
        W_OVERRIDES.put("com.oplus.front.high.picturesize", "3264x2448");
        W_OVERRIDES.put("com.oplus.feature.video.front.720p.60fps.support", "true");
    }

    private DadaCameraConfig() {}

    public static String overrideW(String key) {
        return key != null ? W_OVERRIDES.get(key) : null;
    }

    public static String overrideY(String key) {
        return key != null ? Y_OVERRIDES.get(key) : null;
    }
}
