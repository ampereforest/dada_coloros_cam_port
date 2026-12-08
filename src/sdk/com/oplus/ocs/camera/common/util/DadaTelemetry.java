package com.oplus.ocs.camera.common.util;

import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.CaptureResult;
import android.hardware.camera2.TotalCaptureResult;
import android.util.Log;

/**
 * Zero-overhead, zero-loop live hardware EXIF & active-lens telemetry collector for Xiaomi 15 (dada).
 * Populated directly from Camera2 TotalCaptureResult callbacks (onCaptureCompleted).
 * Xiaomi 15 logical Camera 0 physicalIds: "3"=2.16mm (0.6x UW), "2"=6.55mm (1x Wide), "4"=9.00mm (2.6x Tele).
 */
public final class DadaTelemetry {
    private static final String TAG = "DadaTelemetry";
    public static volatile int sLastIso = 100;
    public static volatile long sLastExposureNs = 10000000L; // 1/100s fallback
    public static volatile float sLastAperture = 1.62f;
    public static volatile float sLastFocalMm = 6.55f;
    public static volatile String sActivePhysicalId = "2";
    public static volatile float sResultZoomRatio = 1.0f;
    public static volatile boolean sIsTeleActive = false;
    public static volatile boolean sIsFrontActive = false;
    public static volatile boolean sHasLiveResult = false;
    public static volatile int sLastPostRawBoost = 100;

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
            Integer prb = result.get(CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST);
            if (prb != null && prb >= 100) {
                sLastPostRawBoost = prb;
            }
            if (iso != null && iso > 0 && exp != null && exp > 0L) {
                sHasLiveResult = true;
            }
            Float fl = result.get(CaptureResult.LENS_FOCAL_LENGTH);
            if (fl != null && fl > 0.5f) {
                sLastFocalMm = fl;
            }
            Float zr = result.get(CaptureResult.CONTROL_ZOOM_RATIO);
            if (zr != null && zr > 0.0f) {
                sResultZoomRatio = zr;
            }
            String pid = null;
            try {
                pid = result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID);
            } catch (Throwable ignored) {}
            if (pid != null && !pid.isEmpty()) {
                if (!pid.equals(sActivePhysicalId)) {
                    Log.i(TAG, "lens switch: phys=" + sActivePhysicalId + " -> " + pid
                            + " fl=" + sLastFocalMm + "mm zoom=" + sResultZoomRatio);
                    sActivePhysicalId = pid;
                }
                sIsTeleActive = "4".equals(pid);
                sIsFrontActive = "1".equals(pid);
            } else {
                // Single-camera session fallback (e.g. Front cam 1 or direct Tele/Wide)
                sIsFrontActive = (sLastFocalMm > 2.5f && sLastFocalMm < 3.2f);
                sIsTeleActive = (sLastFocalMm >= 8.0f);
            }
        } catch (Throwable ignored) {}
    }
}
