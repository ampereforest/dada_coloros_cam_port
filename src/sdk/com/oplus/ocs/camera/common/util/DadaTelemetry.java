package com.oplus.ocs.camera.common.util;

import android.hardware.camera2.CaptureResult;
import android.hardware.camera2.TotalCaptureResult;

/**
 * Zero-overhead, zero-loop live hardware EXIF telemetry collector for Xiaomi 15 (dada).
 * Populated directly from Camera2 TotalCaptureResult callbacks (onCaptureCompleted).
 */
public final class DadaTelemetry {
    public static volatile int sLastIso = 100;
    public static volatile long sLastExposureNs = 10000000L; // 1/100s fallback
    public static volatile float sLastAperture = 1.62f;
    public static volatile float sLastFocalMm = 6.55f;

    private DadaTelemetry() {}

    public static void record(TotalCaptureResult result) {
        if (result == null) return;
        try {
            Integer iso = result.get(CaptureResult.SENSOR_SENSITIVITY);
            if (iso != null && iso > 0) {
                sLastIso = iso;
            }
            Long exp = result.get(CaptureResult.SENSOR_EXPOSURE_TIME);
            if (exp != null && exp > 0L) {
                sLastExposureNs = exp;
            }
            Float ap = result.get(CaptureResult.LENS_APERTURE);
            if (ap != null && ap > 0.5f) {
                sLastAperture = ap;
            }
            Float fl = result.get(CaptureResult.LENS_FOCAL_LENGTH);
            if (fl != null && fl > 0.5f) {
                sLastFocalMm = fl;
            }
        } catch (Throwable ignored) {}
    }
}
