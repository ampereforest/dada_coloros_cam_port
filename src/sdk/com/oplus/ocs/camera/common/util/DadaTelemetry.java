package com.oplus.ocs.camera.common.util;

import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.CaptureResult;
import android.hardware.camera2.TotalCaptureResult;
import android.hardware.camera2.params.ColorSpaceTransform;
import android.hardware.camera2.params.RggbChannelVector;
import android.util.Log;

/**
 * Zero-overhead, zero-loop live hardware EXIF, active-lens, and SENSOR_TIMESTAMP-synced
 * zoom/lens ring-buffer telemetry collector for Xiaomi 15 (dada).
 * Populated directly from Camera2 TotalCaptureResult callbacks (onCaptureCompleted).
 * Xiaomi 15 logical Camera 0 physicalIds: "3"=2.16mm (0.6x UW), "2"=6.55mm (1x Wide), "4"=9.00mm (2.6x Tele).
 */
public final class DadaTelemetry {
    private static final String TAG = "DadaTelemetry";
    private static final int RING_SIZE = 64;
    private static final int RING_MASK = RING_SIZE - 1;
    private static final long EXACT_TOLERANCE_NS = 4_000_000L; // 4 ms

    public static volatile int sLastIso = 100;
    public static volatile long sLastExposureNs = 10000000L; // 1/100s fallback
    public static volatile float sLastAperture = 1.62f;
    public static volatile float sLastFocalMm = 6.55f;
    public static volatile String sActivePhysicalId = "2";
    public static volatile float sResultZoomRatio = 1.0f;
    public static volatile boolean sIsTeleActive = false;
    public static volatile boolean sIsUwActive = false;
    public static volatile boolean sIsFrontActive = false;
    public static volatile boolean sIsVideoRecording = false;
    public static volatile boolean sHasLiveResult = false;
    public static volatile int sLastPostRawBoost = 100;
    public static volatile int sLastInSensorZoomState = 0;
    public static volatile long sLastSensorTimestampNs = 0L;
    private static final CaptureResult.Key<Integer> KEY_ISZ_STATE =
            new CaptureResult.Key<Integer>("org.quic.camera.inSensorZoom.InSensorZoomState", Integer.class);
    // Live preview-calibrated hardware AWB gains & 3x3 CCM (replayed on 2.6x Tele still captures
    // where s5kjn5_tele3x_i lacks awbSnapshotWbgainV1 in opMode=0 default scenario!)
    public static volatile RggbChannelVector sLastPreviewWbGains = null;
    public static volatile ColorSpaceTransform sLastPreviewCcm = null;
    public static volatile String sLastPreviewWbPid = "";
    public static volatile TotalCaptureResult sLastTotalResult = null;

    // 32-slot ring buffer mapping hardware SENSOR_TIMESTAMP -> (resZoom, isTele, isFront)
    // Eliminates CaptureResult-vs-SurfaceTexture BufferQueue phase skew (1-4 frames at 30/60fps & Video).
    private static final Object sRingLock = new Object();
    private static final long[] sTsRing = new long[RING_SIZE];
    private static final float[] sZoomRing = new float[RING_SIZE];
    private static final boolean[] sTeleRing = new boolean[RING_SIZE];
    private static final boolean[] sFrontRing = new boolean[RING_SIZE];
    private static final boolean[] sUwRing = new boolean[RING_SIZE];
    private static int sRingHead = 0;

    private DadaTelemetry() {}

    public static void clearRing() {
        sIsVideoRecording = false;
        synchronized (sRingLock) {
            for (int i = 0; i < RING_SIZE; i++) {
                sTsRing[i] = 0L;
            }
            sRingHead = 0;
        }
    }

    /**
     * Looks up the exact (resZoom, isTele, isFront) matching the GL SurfaceTexture's
     * hardware timestamp (nanoseconds).
     * out[0] = resZoom, out[1] = isTele (1f/0f), out[2] = isFront (1f/0f), out[3] = matchKind
     * (1f=exact ts match, 2f=nearest <= glTs, 0f=latest fallback).
     */
    public static int lookupForTimestamp(long glTsNs, float[] out) {
        if (out == null || out.length < 4) return 0;
        float fallbackZoom = sResultZoomRatio;
        float fallbackTele = sIsTeleActive ? 1.0f : 0.0f;
        float fallbackFront = sIsFrontActive ? 1.0f : 0.0f;
        float fallbackUw = sIsUwActive ? 1.0f : 0.0f;
        if (glTsNs <= 0L) {
            out[0] = fallbackZoom;
            out[1] = fallbackTele;
            out[2] = fallbackFront;
            out[3] = 0.0f;
            if (out.length >= 5) out[4] = fallbackUw;
            return 0;
        }

        int exactIdx = -1;
        long exactDiff = Long.MAX_VALUE;
        int prevIdx = -1;
        long prevTs = Long.MIN_VALUE;

        synchronized (sRingLock) {
            for (int i = 0; i < RING_SIZE; i++) {
                long ts = sTsRing[i];
                if (ts <= 0L) continue;
                long diff = Math.abs(ts - glTsNs);
                if (diff <= EXACT_TOLERANCE_NS && diff < exactDiff) {
                    exactDiff = diff;
                    exactIdx = i;
                }
                if (ts <= glTsNs && ts > prevTs) {
                    prevTs = ts;
                    prevIdx = i;
                }
            }
            if (exactIdx >= 0) {
                out[0] = sZoomRing[exactIdx];
                out[1] = sTeleRing[exactIdx] ? 1.0f : 0.0f;
                out[2] = sFrontRing[exactIdx] ? 1.0f : 0.0f;
                out[3] = 1.0f;
                if (out.length >= 5) out[4] = sUwRing[exactIdx] ? 1.0f : 0.0f;
                return 1;
            }
            if (prevIdx >= 0 && (glTsNs - prevTs) <= 600_000_000L) {
                out[0] = sZoomRing[prevIdx];
                out[1] = sTeleRing[prevIdx] ? 1.0f : 0.0f;
                out[2] = sFrontRing[prevIdx] ? 1.0f : 0.0f;
                out[3] = 2.0f;
                if (out.length >= 5) out[4] = sUwRing[prevIdx] ? 1.0f : 0.0f;
                return 2;
            }
        }

        out[0] = fallbackZoom;
        out[1] = fallbackTele;
        out[2] = fallbackFront;
        out[3] = 0.0f;
        if (out.length >= 5) out[4] = fallbackUw;
        return 0;
    }

    public static void record(TotalCaptureResult result) {
        if (result == null) return;
        sLastTotalResult = result;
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
            float curZoom = sResultZoomRatio;
            if (zr != null && zr > 0.0f) {
                curZoom = zr;
                sResultZoomRatio = zr;
            }
            String pid = null;
            try {
                pid = result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID);
            } catch (Throwable ignored) {}
            boolean isTele;
            boolean isFront;
            boolean isUw;
            if (pid != null && !pid.isEmpty()) {
                if (!pid.equals(sActivePhysicalId)) {
                    Log.i(TAG, "lens switch: phys=" + sActivePhysicalId + " -> " + pid
                            + " fl=" + sLastFocalMm + "mm zoom=" + curZoom);
                    sActivePhysicalId = pid;
                }
                isTele = "4".equals(pid);
                isFront = "1".equals(pid);
                isUw = "3".equals(pid);
            } else {
                // Single-camera session fallback (e.g. Front cam 1 or direct Tele/Wide)
                isFront = (sLastFocalMm > 2.5f && sLastFocalMm < 3.2f);
                isTele = (sLastFocalMm >= 8.0f);
                isUw = (!isFront && sLastFocalMm > 0.5f && sLastFocalMm < 2.5f);
            }
            sIsTeleActive = isTele;
            sIsFrontActive = isFront;
            sIsUwActive = isUw;

            try {
                Integer isz = result.get(KEY_ISZ_STATE);
                int iszVal = (isz != null) ? isz.intValue() : 0;
                if (iszVal != sLastInSensorZoomState) {
                    Log.i(TAG, "ISZ state change: " + sLastInSensorZoomState + " -> " + iszVal
                            + " pid=" + pid + " zoom=" + curZoom + " iso=" + sLastIso);
                    sLastInSensorZoomState = iszVal;
                }
            } catch (Throwable ignored) {}

            // Record calibrated preview AWB gains & CCM (strictly from PREVIEW frames so snapshot never poisons them!)
            try {
                CaptureRequest req = result.getRequest();
                Integer reqIntent = (req != null) ? req.get(CaptureRequest.CONTROL_CAPTURE_INTENT) : null;
                if (reqIntent != null) {
                    int ri = reqIntent.intValue();
                    if (ri == CaptureRequest.CONTROL_CAPTURE_INTENT_VIDEO_RECORD) {
                        sIsVideoRecording = true;
                    } else if (ri == CaptureRequest.CONTROL_CAPTURE_INTENT_PREVIEW) {
                        sIsVideoRecording = false;
                    }
                }
                if (reqIntent == null || reqIntent.intValue() == CaptureRequest.CONTROL_CAPTURE_INTENT_PREVIEW) {
                    RggbChannelVector gains = result.get(CaptureResult.COLOR_CORRECTION_GAINS);
                    ColorSpaceTransform ccm = result.get(CaptureResult.COLOR_CORRECTION_TRANSFORM);
                    if (gains != null && gains.getRed() > 0.5f && gains.getBlue() > 0.5f) {
                        sLastPreviewWbGains = gains;
                        if (ccm != null) sLastPreviewCcm = ccm;
                        sLastPreviewWbPid = (pid != null) ? pid : "";
                    }
                } else if (isTele && reqIntent.intValue() == CaptureRequest.CONTROL_CAPTURE_INTENT_STILL_CAPTURE) {
                    RggbChannelVector sg = result.get(CaptureResult.COLOR_CORRECTION_GAINS);
                    Integer awbSt = result.get(CaptureResult.CONTROL_AWB_STATE);
                    Integer awbMd = result.get(CaptureResult.CONTROL_AWB_MODE);
                    Log.i(TAG, "TeleStillResult: intent=" + reqIntent + " pid=" + pid
                            + " awbMode=" + awbMd + " awbState=" + awbSt
                            + " gains=" + (sg != null ? String.format(java.util.Locale.US, "[%.2f,%.2f,%.2f,%.2f]",
                            sg.getRed(), sg.getGreenEven(), sg.getGreenOdd(), sg.getBlue()) : "null"));
                }
            } catch (Throwable ignored) {}

            Long tsObj = result.get(CaptureResult.SENSOR_TIMESTAMP);
            if (tsObj != null && tsObj.longValue() > 0L) {
                long ts = tsObj.longValue();
                sLastSensorTimestampNs = ts;
                synchronized (sRingLock) {
                    int idx = sRingHead;
                    sTsRing[idx] = ts;
                    sZoomRing[idx] = curZoom;
                    sTeleRing[idx] = isTele;
                    sFrontRing[idx] = isFront;
                    sUwRing[idx] = isUw;
                    sRingHead = (idx + 1) & RING_MASK;
                }
            }
        } catch (Throwable ignored) {}
    }
}
