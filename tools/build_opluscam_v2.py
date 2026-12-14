#!/usr/bin/env python3
"""
Workstream 2 Builder — OPPO Find X10 Pro Max (PMX110_17.0.1.202) Hasselblad Camera Port for Xiaomi 15 (dada)
Builds:
  1. out/com.oplus.camera.unit.sdk.jar  (DadaTelemetry + 50MP 0x9004 Cam 0<->2 swap)
  2. out/OplusCamera.apk                (Hasselblad UI, Dual Styles, Front 720p/1080p/4K 60fps, 50MP, Instant Gallery, Hasselblad Watermark; 16KB + V1/V2/V3)
  3. out/camera_unit_config             (video_60fps -> 8004 Xiaomi native ISP, high_pixel_mode -> 9004 SuperHD)
  4. out/oplus_camera_config & camera_unit_feature_config.protobuf (from PMX110_17.0.1.202)
"""
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import zipfile
from pathlib import Path

PROJECT = Path("/run/media/low/Local Disk/Project1")
WORK = PROJECT / "work-v90/opluscam_work"
PMX_MNT = PROJECT / "work-v90/pmx202_mnt"
OUT = WORK / "out"
SDK_JAR = PROJECT / "phase3_work/openeuicc/toolchain/sdk/platforms/android-37.0/android.jar"
BUILD_TOOLS = PROJECT / "tools/android-sdk/build-tools-37.0.0"
BAKSMALI = PROJECT / "tools/bin/baksmali"
SMALI = PROJECT / "tools/bin/smali"
D8 = BUILD_TOOLS / "d8"
ZIPALIGN = BUILD_TOOLS / "zipalign"
APKSIGNER_JAR = BUILD_TOOLS / "lib/apksigner.jar"
KEY_P12 = PROJECT / "KEYS/openeuicc-release.p12"
KEY_PASS = (PROJECT / "KEYS/openeuicc.pass").read_text().strip()


def run(cmd, **kw):
    print("  +", " ".join(str(x) for x in cmd[:6]), "...")
    subprocess.run([str(x) for x in cmd], check=True, **kw)


def compile_java_to_smali(java_files, out_smali_dir: Path, name: str, extra_cp=None):
    tmp = WORK / f"jbuild_{name}"
    if tmp.exists():
        shutil.rmtree(tmp)
    (tmp / "obj").mkdir(parents=True)
    (tmp / "dex").mkdir(parents=True)
    cp = str(SDK_JAR) if not extra_cp else f"{SDK_JAR}:{extra_cp}"
    srcs = list(java_files) if isinstance(java_files, (list, tuple)) else [java_files]
    run(["javac", "--release", "17", "-cp", cp, "-d", tmp / "obj", *srcs])
    classes = sorted((tmp / "obj").rglob("*.class"))
    run([D8, "--min-api", "34", "--lib", SDK_JAR, "--output", tmp / "dex", *classes])
    run([BAKSMALI, "d", tmp / "dex/classes.dex", "-o", out_smali_dir])


def patch_sdk():
    print("=== [1/4] Patching com.oplus.camera.unit.sdk.jar ===")
    sdk_dir = WORK / "build_sdk"
    if sdk_dir.exists():
        shutil.rmtree(sdk_dir)
    shutil.copytree(WORK / "sdk_live/smali", sdk_dir / "smali")

    # 1. Compile DadaTelemetry & DadaCameraEnhancer into sdk smali
    compile_java_to_smali(WORK / "src/DadaTelemetry.java", sdk_dir / "smali", "telemetry")
    compile_java_to_smali(WORK / "src/DadaCameraEnhancer.java", sdk_dir / "smali", "enhancer", extra_cp=WORK / "jbuild_telemetry/obj")

    # Section 6: Ensure SurfacePool.createImageReader() cache hits verify format compatibility
    # (prevents reusing stale YUV/JPEG ImageReader when MASTER Format switches JPG <-> RAW <-> RAW+!)
    sp_f = sdk_dir / "smali/com/oplus/ocs/camera/common/surface/SurfacePool.smali"
    sp_txt = sp_f.read_text(encoding="utf-8")
    if "DadaCameraEnhancer;->isCachedImageReaderCompatible" not in sp_txt:
        old_sp_chk = """    invoke-virtual {v4}, Landroid/util/Size;->getHeight()I

    move-result v5

    if-eq v0, v5, :cond_cc"""
        new_sp_chk = """    invoke-virtual {v4}, Landroid/util/Size;->getHeight()I

    move-result v5

    if-ne v0, v5, :cond_5c

    invoke-static {p1, v3, v4}, Lcom/oplus/ocs/camera/common/util/DadaCameraEnhancer;->isCachedImageReaderCompatible(Ljava/lang/Object;Landroid/media/ImageReader;Landroid/util/Size;)Z

    move-result v0

    if-eqz v0, :cond_5c

    goto :cond_cc"""
        assert sp_txt.count(old_sp_chk) == 1, f"SurfacePool.createImageReader cache-check anchor count={sp_txt.count(old_sp_chk)}"
        sp_txt = sp_txt.replace(old_sp_chk, new_sp_chk, 1)
        sp_f.write_text(sp_txt, encoding="utf-8")
        print("  [OK] Hooked DadaCameraEnhancer.isCachedImageReaderCompatible into SurfacePool.createImageReader()")

    # Section 6: Guard missing null check on BaseMode.mPreviewResult at BaseMode.createRequestTag:1538
    # (prevents NPE right after live ModeManager.reconfigureSession() when switching RAW/RAW+/50MP)
    bm_f = sdk_dir / "smali/com/oplus/ocs/camera/producer/mode/BaseMode.smali"
    bm_txt = bm_f.read_text(encoding="utf-8")
    old_bm_npe = """    if-eqz p2, :cond_1c3

    iget-object p2, p0, Lcom/oplus/ocs/camera/producer/mode/BaseMode;->mPreviewResult:Lcom/oplus/ocs/camera/appinterface/CameraPreviewCallbackAdapter$PreviewResult;

    sget-object v5, Lcom/oplus/ocs/camera/common/parameter/apsadapter/ApsDecisionParameter;->KEY_PREVIEW_LIVEPHOTO_ENABLE:Lcom/oplus/ocs/camera/common/parameter/apsadapter/ApsBaseParameter$Key;"""
    new_bm_npe = """    if-eqz p2, :cond_1c3

    iget-object p2, p0, Lcom/oplus/ocs/camera/producer/mode/BaseMode;->mPreviewResult:Lcom/oplus/ocs/camera/appinterface/CameraPreviewCallbackAdapter$PreviewResult;

    if-eqz p2, :cond_1c3

    sget-object v5, Lcom/oplus/ocs/camera/common/parameter/apsadapter/ApsDecisionParameter;->KEY_PREVIEW_LIVEPHOTO_ENABLE:Lcom/oplus/ocs/camera/common/parameter/apsadapter/ApsBaseParameter$Key;"""
    if new_bm_npe not in bm_txt:
        assert bm_txt.count(old_bm_npe) == 1, f"BaseMode.createRequestTag mPreviewResult anchor count={bm_txt.count(old_bm_npe)}"
        bm_txt = bm_txt.replace(old_bm_npe, new_bm_npe, 1)
    old_sel_pr = """    .line 4519
    :try_start_9
    sget-object v4, Lcom/oplus/ocs/camera/metadata/UPreviewKeys;->KEY_FAST_SHOT_VERSION:Lcom/oplus/ocs/camera/metadata/PreviewKey;"""
    new_sel_pr = """    .line 4519
    :try_start_9
    iget-object v4, p0, Lcom/oplus/ocs/camera/producer/mode/BaseMode;->mPreviewResult:Lcom/oplus/ocs/camera/appinterface/CameraPreviewCallbackAdapter$PreviewResult;

    invoke-static {v4}, Lcom/oplus/ocs/camera/common/util/DadaCameraEnhancer;->ensurePreviewResult(Ljava/lang/Object;)Ljava/lang/Object;

    move-result-object v4

    check-cast v4, Lcom/oplus/ocs/camera/appinterface/CameraPreviewCallbackAdapter$PreviewResult;

    iput-object v4, p0, Lcom/oplus/ocs/camera/producer/mode/BaseMode;->mPreviewResult:Lcom/oplus/ocs/camera/appinterface/CameraPreviewCallbackAdapter$PreviewResult;

    sget-object v4, Lcom/oplus/ocs/camera/metadata/UPreviewKeys;->KEY_FAST_SHOT_VERSION:Lcom/oplus/ocs/camera/metadata/PreviewKey;"""
    if "DadaCameraEnhancer;->ensurePreviewResult" not in bm_txt:
        assert bm_txt.count(old_sel_pr) == 1, f"BaseMode.selectTakePicturePreviewResult anchor count={bm_txt.count(old_sel_pr)}"
        bm_txt = bm_txt.replace(old_sel_pr, new_sel_pr, 1)
    bm_f.write_text(bm_txt, encoding="utf-8")
    print("  [OK] Guarded BaseMode.createRequestTag:1538 + hooked ensurePreviewResult() in selectTakePicturePreviewResult()")

    # Section 6: Record active ProducerImpl so intercepted RAW/50MP/Night captures reset mbApsFinishAddFrame=true
    prod_f = sdk_dir / "smali/com/oplus/ocs/camera/producer/ProducerImpl.smali"
    prod_txt = prod_f.read_text(encoding="utf-8")
    old_prod = """.method public setApsFinishAddFrame(Z)V
    .registers 4

    .line 303"""
    new_prod = """.method public setApsFinishAddFrame(Z)V
    .registers 4

    invoke-static {p0}, Lcom/oplus/ocs/camera/common/util/DadaCameraEnhancer;->recordProducer(Ljava/lang/Object;)V

    .line 303"""
    if "DadaCameraEnhancer;->recordProducer" not in prod_txt:
        assert prod_txt.count(old_prod) == 1, f"ProducerImpl.setApsFinishAddFrame anchor count={prod_txt.count(old_prod)}"
        prod_txt = prod_txt.replace(old_prod, new_prod, 1)
        prod_f.write_text(prod_txt, encoding="utf-8")
        print("  [OK] Hooked DadaCameraEnhancer.recordProducer() into ProducerImpl.setApsFinishAddFrame()")

    # 1b. Hook DadaCameraEnhancer.onBuildRequest into CaptureRequestBuilderProxy.build() (zero-haze 60fps video + 50MP MAX_RES)
    crbp = sdk_dir / "smali/com/oplus/ocs/camera/metadata/parameter/CaptureRequestBuilderProxy.smali"
    crbptxt = crbp.read_text(encoding="utf-8")
    old_crbp = """.method public build()Landroid/hardware/camera2/CaptureRequest;
    .registers 2

    .line 79
    iget-object p0, p0, Lcom/oplus/ocs/camera/metadata/parameter/CaptureRequestBuilderProxy;->mBuilder:Landroid/hardware/camera2/CaptureRequest$Builder;"""
    new_crbp = old_crbp + """

    invoke-static {p0}, Lcom/oplus/ocs/camera/common/util/DadaCameraEnhancer;->onBuildRequest(Landroid/hardware/camera2/CaptureRequest$Builder;)V"""
    assert old_crbp in crbptxt, "CaptureRequestBuilderProxy.build() anchor not found!"
    crbptxt = crbptxt.replace(old_crbp, new_crbp, 1)
    old_setp = """    :try_start_0
    iget-object p0, p0, Lcom/oplus/ocs/camera/metadata/parameter/CaptureRequestBuilderProxy;->mBuilder:Landroid/hardware/camera2/CaptureRequest$Builder;"""
    new_setp = """    :try_start_0
    iget-object p0, p0, Lcom/oplus/ocs/camera/metadata/parameter/CaptureRequestBuilderProxy;->mBuilder:Landroid/hardware/camera2/CaptureRequest$Builder;

    invoke-static {p0, p1, p2}, Lcom/oplus/ocs/camera/common/util/DadaCameraEnhancer;->onSetParameter(Landroid/hardware/camera2/CaptureRequest$Builder;Landroid/hardware/camera2/CaptureRequest$Key;Ljava/lang/Object;)V"""
    if "DadaCameraEnhancer;->onSetParameter" not in crbptxt:
        assert old_setp in crbptxt, "CaptureRequestBuilderProxy.setParameter() anchor not found!"
        crbptxt = crbptxt.replace(old_setp, new_setp, 1)
    crbp.write_text(crbptxt, encoding="utf-8")
    print("  [OK] Hooked DadaCameraEnhancer.onBuildRequest + onSetParameter into CaptureRequestBuilderProxy")

    # 1b2. Hook DadaCameraEnhancer.onBuildRequest into Util.smali Constrained High-Speed (60fps video) Builder.build()!
    uf = sdk_dir / "smali/com/oplus/ocs/camera/common/util/Util.smali"
    utxt = uf.read_text(encoding="utf-8")
    old_u6 = "    invoke-virtual {v6}, Landroid/hardware/camera2/CaptureRequest$Builder;->build()Landroid/hardware/camera2/CaptureRequest;"
    new_u6 = "    invoke-static {v6}, Lcom/oplus/ocs/camera/common/util/DadaCameraEnhancer;->onBuildRequest(Landroid/hardware/camera2/CaptureRequest$Builder;)V\n\n" + old_u6
    old_u2 = "    invoke-virtual {v2}, Landroid/hardware/camera2/CaptureRequest$Builder;->build()Landroid/hardware/camera2/CaptureRequest;"
    new_u2 = "    invoke-static {v2}, Lcom/oplus/ocs/camera/common/util/DadaCameraEnhancer;->onBuildRequest(Landroid/hardware/camera2/CaptureRequest$Builder;)V\n\n" + old_u2
    assert old_u6 in utxt and old_u2 in utxt, "Util.smali CHS Builder.build() anchors not found!"
    utxt = utxt.replace(old_u6, new_u6, 1).replace(old_u2, new_u2, 1)
    uf.write_text(utxt, encoding="utf-8")
    print("  [OK] Hooked DadaCameraEnhancer.onBuildRequest into Util.smali (60fps CHS video zero-haze!)")

    # 1c. Hook DadaCameraEnhancer.maybeCreate50MPImageReader into SurfacePool.createImageReader() (8192x6144 YUV->JPEG)
    sp = sdk_dir / "smali/com/oplus/ocs/camera/common/surface/SurfacePool.smali"
    sptxt = sp.read_text(encoding="utf-8")
    old_sp = """    :cond_6b
    invoke-virtual {p1}, Lcom/oplus/ocs/camera/common/surface/SurfaceWrapper;->getDataSpace()I"""
    new_sp = """    :cond_6b
    invoke-static {p1, v4}, Lcom/oplus/ocs/camera/common/util/DadaCameraEnhancer;->maybeCreate50MPImageReader(Ljava/lang/Object;Landroid/util/Size;)Landroid/media/ImageReader;

    move-result-object v0

    if-eqz v0, :cond_dada_sp_orig

    goto :goto_bf

    :cond_dada_sp_orig
    invoke-virtual {p1}, Lcom/oplus/ocs/camera/common/surface/SurfaceWrapper;->getDataSpace()I"""
    assert old_sp in sptxt, "SurfacePool.createImageReader :cond_6b anchor not found!"
    sptxt = sptxt.replace(old_sp, new_sp, 1)
    sp.write_text(sptxt, encoding="utf-8")
    print("  [OK] Hooked DadaCameraEnhancer.maybeCreate50MPImageReader into SurfacePool.createImageReader()")

    # 1d. Hook DadaCameraEnhancer.interceptJpeg50MP into ConsumerImpl.lambda$pictureProcess$39()
    ci = sdk_dir / "smali/com/oplus/ocs/camera/consumer/ConsumerImpl.smali"
    citxt = ci.read_text(encoding="utf-8")
    old_ci = """    invoke-virtual/range {p4 .. p4}, Landroid/media/ImageReader;->acquireNextImage()Landroid/media/Image;

    move-result-object v4

    .line 2404"""
    new_ci = """    invoke-virtual/range {p4 .. p4}, Landroid/media/ImageReader;->acquireNextImage()Landroid/media/Image;

    move-result-object v4

    invoke-static {v4}, Lcom/oplus/ocs/camera/common/util/DadaCameraEnhancer;->interceptJpeg50MP(Landroid/media/Image;)Z

    move-result v5

    if-eqz v5, :cond_dada_not50m

    return-void

    :cond_dada_not50m
    .line 2404"""
    assert old_ci in citxt, "ConsumerImpl.lambda$pictureProcess$39 anchor not found!"
    citxt = citxt.replace(old_ci, new_ci, 1)
    ci.write_text(citxt, encoding="utf-8")
    print("  [OK] Hooked DadaCameraEnhancer.interceptJpeg50MP into ConsumerImpl.lambda$pictureProcess$39()")

    # 1e. Hook HighPixelMode.getSurfaceSize & needAddToTarget for clean 2-stream 8192x6144 JPEG 50MP capture
    #     AND NightMode.getSurfaceSize -> markNightModeActive() + NightMode.createRequestTag() -> super (fixes 3x mPreviewResult.get().intValue() NPE!)
    nm_sdk = sdk_dir / "smali/com/oplus/ocs/camera/producer/mode/NightMode.smali"
    nmtxt = nm_sdk.read_text(encoding="utf-8")
    old_nm = """.method public getSurfaceSize(Lcom/oplus/ocs/camera/common/parameter/SdkCameraDeviceConfig;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;I)Ljava/util/List;
    .registers 33"""
    new_nm = old_nm + """

    invoke-static {}, Lcom/oplus/ocs/camera/common/util/DadaCameraEnhancer;->markNightModeActive()V"""
    assert old_nm in nmtxt, "NightMode.getSurfaceSize anchor not found!"
    nmtxt = nmtxt.replace(old_nm, new_nm, 1)
    old_crt = """.method public createRequestTag(Ljava/lang/String;Ljava/lang/Object;Landroid/os/Handler;Ljava/lang/String;Lcom/oplus/ocs/camera/metadata/parameter/PreviewParameter$Builder;Lcom/oplus/ocs/camera/ProducerConsumerInterfaceContract$ConsumerInterface;)Lcom/oplus/ocs/camera/common/util/CameraRequestTag;
    .registers 8

    .line 506
    invoke-super/range {p0 .. p6}, Lcom/oplus/ocs/camera/producer/mode/PhotoMode;->createRequestTag(Ljava/lang/String;Ljava/lang/Object;Landroid/os/Handler;Ljava/lang/String;Lcom/oplus/ocs/camera/metadata/parameter/PreviewParameter$Builder;Lcom/oplus/ocs/camera/ProducerConsumerInterfaceContract$ConsumerInterface;)Lcom/oplus/ocs/camera/common/util/CameraRequestTag;

    move-result-object p2"""
    new_crt = old_crt + """

    return-object p2"""
    assert old_crt in nmtxt, "NightMode.createRequestTag anchor not found!"
    nm_sdk.write_text(nmtxt.replace(old_crt, new_crt, 1), encoding="utf-8")
    print("  [OK] Hooked NightMode.getSurfaceSize(markNightModeActive) & NightMode.createRequestTag(NPE-free super return)")

    hp = sdk_dir / "smali/com/oplus/ocs/camera/producer/mode/HighPixelMode.smali"
    hptxt = hp.read_text(encoding="utf-8")
    old_hp_sz = """    .line 113
    invoke-virtual {p0, p1, p2, p3, p4}, Lcom/oplus/ocs/camera/producer/mode/HighPixelMode;->getCustomSurfaceSize(Lcom/oplus/ocs/camera/common/parameter/SdkCameraDeviceConfig;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)Ljava/util/List;"""
    new_hp_sz = """    invoke-static {p2}, Lcom/oplus/ocs/camera/common/util/DadaCameraEnhancer;->overrideHighPixelSurfaceSize(Ljava/lang/String;)Ljava/util/List;

    move-result-object v0

    if-eqz v0, :cond_dada_hp_sz_orig

    return-object v0

    :cond_dada_hp_sz_orig
    .line 113
    invoke-virtual {p0, p1, p2, p3, p4}, Lcom/oplus/ocs/camera/producer/mode/HighPixelMode;->getCustomSurfaceSize(Lcom/oplus/ocs/camera/common/parameter/SdkCameraDeviceConfig;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)Ljava/util/List;"""
    assert old_hp_sz in hptxt, "HighPixelMode.getSurfaceSize anchor not found!"
    hptxt = hptxt.replace(old_hp_sz, new_hp_sz, 1)

    old_hp_tgt = """    move-object/from16 v0, p0

    move-object/from16 v1, p5

    const-string v2, "before_take_picture\""""
    new_hp_tgt = """    move-object/from16 v0, p0

    move-object/from16 v1, p5

    invoke-static/range {p2 .. p3}, Lcom/oplus/ocs/camera/common/util/DadaCameraEnhancer;->overrideHighPixelNeedAddTarget(Ljava/lang/String;Ljava/lang/Object;)I

    move-result v2

    if-ltz v2, :cond_dada_hp_tgt_orig

    return v2

    :cond_dada_hp_tgt_orig
    const-string v2, "before_take_picture\""""
    assert old_hp_tgt in hptxt, "HighPixelMode.needAddToTarget anchor not found!"
    hptxt = hptxt.replace(old_hp_tgt, new_hp_tgt, 1)
    hp.write_text(hptxt, encoding="utf-8")
    print("  [OK] Hooked HighPixelMode.getSurfaceSize & needAddToTarget (2-stream 8192x6144 JPEG 50MP)")

    # 1f. Hook ProfessionalMode.getSurfaceSize for clean 2-stream 8192x6144 JPEG when PRO Extra HD (50MP) is ON
    pm = sdk_dir / "smali/com/oplus/ocs/camera/producer/mode/ProfessionalMode.smali"
    pmtxt = pm.read_text(encoding="utf-8")
    old_pm_sz = """    .line 112
    invoke-virtual/range {p0 .. p5}, Lcom/oplus/ocs/camera/producer/mode/ProfessionalMode;->getCustomSurfaceSize(Lcom/oplus/ocs/camera/common/parameter/SdkCameraDeviceConfig;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;I)Ljava/util/List;"""
    new_pm_sz = """    invoke-static/range {p1 .. p2}, Lcom/oplus/ocs/camera/common/util/DadaCameraEnhancer;->overrideProSurfaceSize(Ljava/lang/Object;Ljava/lang/String;)Ljava/util/List;

    move-result-object v4

    if-eqz v4, :cond_dada_pro_sz_orig

    return-object v4

    :cond_dada_pro_sz_orig
    .line 112
    invoke-virtual/range {p0 .. p5}, Lcom/oplus/ocs/camera/producer/mode/ProfessionalMode;->getCustomSurfaceSize(Lcom/oplus/ocs/camera/common/parameter/SdkCameraDeviceConfig;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;I)Ljava/util/List;"""
    assert old_pm_sz in pmtxt, "ProfessionalMode.getSurfaceSize anchor not found!"
    pmtxt = pmtxt.replace(old_pm_sz, new_pm_sz, 1)
    pm.write_text(pmtxt, encoding="utf-8")
    print("  [OK] Hooked ProfessionalMode.getSurfaceSize (PRO 50MP Extra HD 8192x6144 JPEG)")

    # 2. Hook DadaTelemetry.record(p3) into Camera2Impl$CaptureCallback & Camera2Impl$6 onCaptureCompleted
    for rel in (
        "com/oplus/ocs/camera/producer/device/Camera2Impl$CaptureCallback.smali",
        "com/oplus/ocs/camera/producer/device/Camera2Impl$6.smali",
    ):
        p = sdk_dir / "smali" / rel
        txt = p.read_text(encoding="utf-8")
        needle = ".method public onCaptureCompleted(Landroid/hardware/camera2/CameraCaptureSession;Landroid/hardware/camera2/CaptureRequest;Landroid/hardware/camera2/TotalCaptureResult;)V"
        idx = txt.find(needle)
        assert idx != -1, f"onCaptureCompleted not found in {rel}"
        reg_m = re.search(r"\.registers\s+\d+\n", txt[idx : idx + 220])
        assert reg_m, f".registers not found in {rel}"
        ins_pos = idx + reg_m.end()
        hook = "\n    invoke-static {p3}, Lcom/oplus/ocs/camera/common/util/DadaTelemetry;->record(Landroid/hardware/camera2/TotalCaptureResult;)V\n"
        txt = txt[:ins_pos] + hook + txt[ins_pos:]
        p.write_text(txt, encoding="utf-8")
        print(f"  [OK] Hooked DadaTelemetry.record into {rel}")

    # 3. Extend Camera2Impl.createNewSession 0x801d swap to ALSO handle 0x9004 (50MP SuperHD on Camera 2)
    cam2 = sdk_dir / "smali/com/oplus/ocs/camera/producer/device/Camera2Impl.smali"
    c2txt = cam2.read_text(encoding="utf-8")
    old_swap = """    const v8, 0x801d

    if-ne v7, v8, :cond_64"""
    new_swap = """    const v8, 0x801d

    if-eq v7, v8, :cond_dada_cam2

    const v8, 0x9004

    if-ne v7, v8, :cond_64

    :cond_dada_cam2"""
    assert old_swap in c2txt, "Camera2Impl 0x801d swap anchor not found!"
    c2txt = c2txt.replace(old_swap, new_swap, 1)

    # 3b. Hook DadaCameraEnhancer.sanitizeSessionOpMode into Camera2Impl.createNewSession BEFORE mbQcomHighFrameRate & SessionConfiguration!
    old_sess = """    :cond_1cc
    invoke-virtual/range {p1 .. p1}, Lcom/oplus/ocs/camera/producer/device/CameraSessionEntity;->getOperationMode()I

    move-result v3

    const/4 v4, 0x0

    if-ne v10, v3, :cond_1d5

    move v3, v10

    goto :goto_1d6

    :cond_1d5
    move v3, v4

    :goto_1d6
    iput-boolean v3, v0, Lcom/oplus/ocs/camera/producer/device/Camera2Impl;->mbQcomHighFrameRate:Z

    .line 3240
    new-instance v3, Landroid/hardware/camera2/params/SessionConfiguration;

    invoke-virtual/range {p1 .. p1}, Lcom/oplus/ocs/camera/producer/device/CameraSessionEntity;->getOperationMode()I

    move-result v7"""
    new_sess = """    :cond_1cc
    invoke-virtual/range {p1 .. p1}, Lcom/oplus/ocs/camera/producer/device/CameraSessionEntity;->getOperationMode()I

    move-result v7

    iget-object v9, v0, Lcom/oplus/ocs/camera/producer/device/Camera2Impl;->mOutputConfigurationMap:Ljava/util/LinkedHashMap;

    move-object/from16 v11, p1

    invoke-static {v11, v7, v9}, Lcom/oplus/ocs/camera/common/util/DadaCameraEnhancer;->sanitizeSessionOpMode(Ljava/lang/Object;ILjava/util/Map;)I

    move-result v7

    const/4 v4, 0x0

    if-ne v10, v7, :cond_1d5

    move v3, v10

    goto :goto_1d6

    :cond_1d5
    move v3, v4

    :goto_1d6
    iput-boolean v3, v0, Lcom/oplus/ocs/camera/producer/device/Camera2Impl;->mbQcomHighFrameRate:Z

    .line 3240
    new-instance v3, Landroid/hardware/camera2/params/SessionConfiguration;"""
    assert old_sess in c2txt, "Camera2Impl :cond_1cc SessionConfiguration opMode anchor not found!"
    c2txt = c2txt.replace(old_sess, new_sess, 1)

    # 3c. Hook DadaCameraEnhancer.mapFrontZoomRatio into Camera2Impl.setZoomRatio for Front 0.8x (1.0x hw) <-> 1x (1.25x hw)
    old_fzoom = """    const-string v2, "front"

    invoke-virtual {v1, v2}, Ljava/lang/String;->startsWith(Ljava/lang/String;)Z

    move-result v1

    if-eqz v1, :cond_19

    const/high16 v0, 0x3f800000    # 1.0f

    goto :goto_2b"""
    new_fzoom = """    const-string v2, "front"

    invoke-virtual {v1, v2}, Ljava/lang/String;->startsWith(Ljava/lang/String;)Z

    move-result v1

    if-eqz v1, :cond_19

    invoke-static {p2}, Lcom/oplus/ocs/camera/common/util/DadaCameraEnhancer;->mapFrontZoomRatio(F)F

    move-result p2

    const/high16 v0, 0x3f800000    # 1.0f

    goto :goto_2b"""
    assert old_fzoom in c2txt, "Camera2Impl setZoomRatio front branch anchor not found!"
    c2txt = c2txt.replace(old_fzoom, new_fzoom, 1)

    cam2.write_text(c2txt, encoding="utf-8")
    print("  [OK] Patched Camera2Impl (50MP swap + Night/4K-SlowMo sanitizeSessionOpMode + Front 0.8x/1x mapFrontZoomRatio)")

    # 4. Null-guard CameraAlgoSwitchConfigUtil$PreviewConfig.<init>(p1) to prevent NPE on modes without APS PreviewConfig
    pcfg = sdk_dir / "smali/com/oplus/ocs/camera/appinterface/adapter/CameraAlgoSwitchConfigUtil$PreviewConfig.smali"
    ptxt = pcfg.read_text(encoding="utf-8")
    old_pcfg = """    iput-object v0, p0, Lcom/oplus/ocs/camera/appinterface/adapter/CameraAlgoSwitchConfigUtil$PreviewConfig;->mComponentMap:Landroid/util/ArrayMap;

    .line 15"""
    new_pcfg = """    iput-object v0, p0, Lcom/oplus/ocs/camera/appinterface/adapter/CameraAlgoSwitchConfigUtil$PreviewConfig;->mComponentMap:Landroid/util/ArrayMap;

    if-nez p1, :cond_dada_pcfg_ok

    return-void

    :cond_dada_pcfg_ok
    .line 15"""
    assert old_pcfg in ptxt, "CameraAlgoSwitchConfigUtil$PreviewConfig anchor not found!"
    ptxt = ptxt.replace(old_pcfg, new_pcfg, 1)
    pcfg.write_text(ptxt, encoding="utf-8")
    print("  [OK] Added null-guard in CameraAlgoSwitchConfigUtil$PreviewConfig.<init>")

    run([SMALI, "a", "--api", "35", sdk_dir / "smali", "-o", sdk_dir / "classes.dex"])
    out_jar = OUT / "com.oplus.camera.unit.sdk.jar"
    shutil.copyfile(WORK / "live/com.oplus.camera.unit.sdk.jar", out_jar)
    run(["zip", "-q", "-0", "-j", "-u", out_jar, sdk_dir / "classes.dex"])
    print(f"  [OK] Built {out_jar} ({out_jar.stat().st_size:,} B)")


MIKU_CLS = "Lcom/oplus/camera/common/gl/DadaMikuTheme;"


def apply_miku_smali_hooks(apk_dir: Path):
    """v9.8 S4C: theme hooks — overlay install at base-activity onCreate + stock ON gradient literals."""
    a0 = apk_dir / "classes/oa/a0.smali"
    t = a0.read_text(encoding="utf-8")
    head = ".method public final onCreate(Landroid/os/Bundle;)V\n    .registers 7\n"
    assert t.count(head) == 1, "oa/a0.onCreate anchor"
    t = t.replace(head, head + f"\n    invoke-static {{p0}}, {MIKU_CLS}->onActivityCreate(Landroid/app/Activity;)V\n", 1)
    a0.write_text(t, encoding="utf-8")
    grad = re.compile(r"(    const ([pv]\d+), -0x9500\n(?:(?:\s*\.line \d+)?\n)*?    const/16 ([pv]\d+), -0x6cd3\n(?:(?:\s*\.line \d+)?\n)*?)(    filled-new-array \{\2, \3\}, \[I\n)")
    n = 0
    for rel in ("classes/com/oplus/camera/common/view/BottomMenuIcon.smali",
                "classes7/com/oplus/camera/ui/newsetting/container/q3.smali"):
        f = apk_dir / rel
        t = f.read_text(encoding="utf-8")
        def sub(m):
            ra, rb = m.group(2), m.group(3)
            return (m.group(1)
                    + f"    invoke-static {{{ra}}}, {MIKU_CLS}->c(I)I\n    move-result {ra}\n"
                    + f"    invoke-static {{{rb}}}, {MIKU_CLS}->c(I)I\n    move-result {rb}\n"
                    + m.group(4))
        t2, k = grad.subn(sub, t)
        assert k == 1, f"gradient anchor in {rel}: {k}"
        f.write_text(t2, encoding="utf-8")
        n += k
    # Shutter statics (<clinit> parseColor, kept stock) are mapped at every read so runtime toggles work both ways.
    sget_re = re.compile(r"^(\s*)sget ([vp]\d+), Lcom/oplus/camera/control/MainShutterButton;->(d5|e5|E5|F5):I\n", re.M)
    pc_old = "Landroid/graphics/Color;->parseColor(Ljava/lang/String;)I"
    pc_new = f"{MIKU_CLS}->pc(Ljava/lang/String;)I"
    n_sget = n_pc = 0
    for dex in ("classes", "classes2", "classes3", "classes4", "classes7"):
        for f in (apk_dir / dex).rglob("*.smali"):
            if "DadaMikuTheme" in f.name:
                continue
            t = f.read_text(encoding="utf-8")
            if "MainShutterButton;->" not in t and pc_old not in t:
                continue
            t2, k = sget_re.subn(lambda m: m.group(0) + f"{m.group(1)}invoke-static/range {{{m.group(2)} .. {m.group(2)}}}, {MIKU_CLS}->c(I)I\n{m.group(1)}move-result {m.group(2)}\n", t)
            n_sget += k
            if pc_old in t2:
                out, in_clinit = [], False
                for ln in t2.split("\n"):
                    if ln.startswith(".method") and "<clinit>" in ln:
                        in_clinit = True
                    elif ln.startswith(".end method"):
                        in_clinit = False
                    if not in_clinit and pc_old in ln and "invoke-static" in ln:
                        ln = ln.replace(pc_old, pc_new)
                        n_pc += 1
                    out.append(ln)
                t2 = "\n".join(out)
            if t2 != t:
                f.write_text(t2, encoding="utf-8")
    assert n_sget >= 4, f"shutter sget hooks: {n_sget}"
    print(f"  [OK] Miku hooks: oa/a0.onCreate overlay install + {n} stock ON gradient pairs + {n_sget} shutter static reads + {n_pc} parseColor sites via DadaMikuTheme")


def patch_opluscamera_apk():
    print("=== [2/4] Patching OplusCamera.apk (classes, classes2, classes3, classes7) ===")
    apk_dir = WORK / "build_apk"
    if apk_dir.exists():
        shutil.rmtree(apk_dir)
    for dex in ("classes", "classes2", "classes3", "classes4", "classes7"):
        shutil.copytree(WORK / f"live_smali/{dex}", apk_dir / dex)

    # 1. Compile DadaCameraConfig into classes
    compile_java_to_smali(WORK / "src/DadaCameraConfig.java", apk_dir / "classes", "camcfg")

    # Hook DadaCameraConfig.overrideW into CameraConfig.w & overrideY into CameraConfig.y
    cc = apk_dir / "classes/com/oplus/camera/configure/CameraConfig.smali"
    cctxt = cc.read_text(encoding="utf-8")

    w_target = ".method public static w(Ljava/lang/String;Z)Ljava/lang/String;\n    .registers 4\n"
    w_repl = """.method public static w(Ljava/lang/String;Z)Ljava/lang/String;
    .registers 4

    invoke-static {p0}, Lcom/oplus/camera/configure/DadaCameraConfig;->overrideW(Ljava/lang/String;)Ljava/lang/String;

    move-result-object v0

    if-eqz v0, :cond_dada_w_orig

    return-object v0

    :cond_dada_w_orig
"""
    assert w_target in cctxt, "CameraConfig.w anchor not found!"
    cctxt = cctxt.replace(w_target, w_repl, 1)

    y_target = ".method public static y(Ljava/lang/String;Z)Ljava/lang/String;\n    .registers 4\n"
    y_repl = """.method public static y(Ljava/lang/String;Z)Ljava/lang/String;
    .registers 4

    invoke-static {p0}, Lcom/oplus/camera/configure/DadaCameraConfig;->overrideY(Ljava/lang/String;)Ljava/lang/String;

    move-result-object v0

    if-eqz v0, :cond_dada_y_orig

    return-object v0

    :cond_dada_y_orig
"""
    assert y_target in cctxt, "CameraConfig.y anchor not found!"
    cctxt = cctxt.replace(y_target, y_repl, 1)
    cc.write_text(cctxt, encoding="utf-8")
    print("  [OK] Hooked DadaCameraConfig into CameraConfig.w and CameraConfig.y")

    # 1b. Hook DadaCameraConfig.allowPortraitAlgo into classes/j9/a.smali:e(mode, camId, algo)
    j9a = apk_dir / "classes/j9/a.smali"
    j9txt = j9a.read_text(encoding="utf-8")
    old_j9 = ".method public static e(Ljava/lang/String;ILjava/lang/String;)Z\n    .registers 12\n"
    new_j9 = """.method public static e(Ljava/lang/String;ILjava/lang/String;)Z
    .registers 12

    invoke-static {p0, p2}, Lcom/oplus/camera/configure/DadaCameraConfig;->allowPortraitAlgo(Ljava/lang/String;Ljava/lang/String;)Z

    move-result v0

    if-eqz v0, :cond_dada_j9_orig

    const/4 v0, 0x1

    return v0

    :cond_dada_j9_orig
"""
    assert old_j9 in j9txt, "j9/a.smali e() anchor not found!"
    j9txt = j9txt.replace(old_j9, new_j9, 1)
    j9a.write_text(j9txt, encoding="utf-8")
    print("  [OK] Hooked DadaCameraConfig.allowPortraitAlgo into j9/a.e() (Portrait blur/filter/beauty)")

    # 1c. Hook DadaCameraConfig.getProHighResSizeIfEnabled into HSProfessionalCapMode (hm/r.W9) & ProfessionalCapMode (hm/n1.W9)
    for pro_rel in ("classes7/hm/r.smali", "classes7/hm/n1.smali"):
        pf = apk_dir / pro_rel
        ptxt = pf.read_text(encoding="utf-8")
        old_pro = ".method public final W9(Lcb/j1;ZZ)Landroid/util/Size;\n    .registers 7\n"
        new_pro = """.method public final W9(Lcb/j1;ZZ)Landroid/util/Size;
    .registers 7

    invoke-static {}, Lcom/oplus/camera/configure/DadaCameraConfig;->getProHighResSizeIfEnabled()Landroid/util/Size;

    move-result-object v0

    if-eqz v0, :cond_dada_pro_orig

    return-object v0

    :cond_dada_pro_orig
"""
        assert old_pro in ptxt, f"{pro_rel} W9() anchor not found!"
        ptxt = ptxt.replace(old_pro, new_pro, 1)
        pf.write_text(ptxt, encoding="utf-8")
        print(f"  [OK] Hooked DadaCameraConfig.getProHighResSizeIfEnabled into {pro_rel}")

    # 1d. Hook DadaCameraConfig.augmentFeatureSet into classes7/com/oplus/ocs/camera/config/FeatureConfigureAdapter.smali
    fca = apk_dir / "classes7/com/oplus/ocs/camera/config/FeatureConfigureAdapter.smali"
    fcatxt = fca.read_text(encoding="utf-8")
    old_fca_top = """.method public getFeatureInfoList(I)Ljava/util/Set;
    .registers 5
    .annotation system Ldalvik/annotation/Signature;
        value = {
            "(I)",
            "Ljava/util/Set<",
            "Ljava/lang/String;",
            ">;"
        }
    .end annotation

    .line 1
    new-instance v0, Ljava/util/HashSet;"""
    new_fca_top = """.method public getFeatureInfoList(I)Ljava/util/Set;
    .registers 6
    .annotation system Ldalvik/annotation/Signature;
        value = {
            "(I)",
            "Ljava/util/Set<",
            "Ljava/lang/String;",
            ">;"
        }
    .end annotation

    iget-object v3, p0, Lcom/oplus/ocs/camera/config/FeatureConfigureAdapter;->mFeatureConfigure:Lcom/oplus/ocs/camera/configure/ProtobufFeatureConfigureInterface;

    .line 1
    new-instance v0, Ljava/util/HashSet;"""
    assert old_fca_top in fcatxt, "FeatureConfigureAdapter.getFeatureInfoList top anchor not found!"
    fcatxt = fcatxt.replace(old_fca_top, new_fca_top, 1)

    old_fca_ret = """    invoke-interface {p0, p1}, Ljava/util/stream/Stream;->forEach(Ljava/util/function/Consumer;)V

    .line 31
    .line 32
    .line 33
    return-object v0"""
    new_fca_ret = """    invoke-interface {p0, p1}, Ljava/util/stream/Stream;->forEach(Ljava/util/function/Consumer;)V

    invoke-static {v3, v0}, Lcom/oplus/camera/configure/DadaCameraConfig;->augmentFeatureSet(Ljava/lang/Object;Ljava/util/Set;)V

    .line 31
    .line 32
    .line 33
    return-object v0"""
    assert old_fca_ret in fcatxt, "FeatureConfigureAdapter.getFeatureInfoList ret anchor not found!"
    fcatxt = fcatxt.replace(old_fca_ret, new_fca_ret, 1)
    fca.write_text(fcatxt, encoding="utf-8")
    print("  [OK] Hooked DadaCameraConfig.augmentFeatureSet into FeatureConfigureAdapter.getFeatureInfoList()")

    # 1e. Bypass PortraitCapMode (hm/i1.smali) "canCapturePhoto, APS is not init, cannot capture" gates
    i1f = apk_dir / "classes7/hm/i1.smali"
    i1txt = i1f.read_text(encoding="utf-8")
    pat_i1_a = re.compile(
        r"    :cond_1e\n"
        r"    iget-object p0, p0, Lcom/oplus/camera/module/BaseMode;->d1:Lcb/e;\n"
        r"(?:\s*\.line \d+\n|\s*\n)*"
        r"    if-eqz p0, :cond_29\n"
        r"(?:\s*\.line \d+\n|\s*\n)*"
        r"    iget p0, p0, Lcb/e;->q:I\n"
        r"(?:\s*\.line \d+\n|\s*\n)*"
        r"    if-nez p0, :cond_27\n"
        r"(?:\s*\.line \d+\n|\s*\n)*"
        r"    goto :goto_29"
    )
    i1txt, n_a = pat_i1_a.subn("    :cond_1e\n    goto :cond_27", i1txt, count=1)
    assert n_a == 1, "hm/i1.smali APS gate A not found!"

    pat_i1_b = re.compile(
        r"    :try_start_6\n"
        r"    iget-object v1, p0, Lcom/oplus/camera/module/BaseMode;->d1:Lcb/e;\n"
        r"(?:\s*\.line \d+\n|\s*\n)*"
        r"    if-eqz v1, :cond_11\n"
        r"(?:\s*\.line \d+\n|\s*\n)*"
        r"    iget v1, v1, Lcb/e;->q:I\n"
        r"(?:\s*\.line \d+\n|\s*\n)*"
        r"    if-nez v1, :cond_1b\n"
        r"(?:\s*\.line \d+\n|\s*\n)*"
        r"    goto :goto_11"
    )
    i1txt, n_b = pat_i1_b.subn("    :try_start_6\n    goto :cond_1b", i1txt, count=1)
    assert n_b == 1, "hm/i1.smali APS gate B not found!"
    i1f.write_text(i1txt, encoding="utf-8")
    print("  [OK] Bypassed PortraitCapMode APS-not-init capture gates in hm/i1.smali")

    # 1f. Expose native pref_high_resolution_key (12.5MP / 50MP) in PRO SubSet drawer (O(0x8)) in q0.smali
    q0f = apk_dir / "classes7/com/oplus/camera/ui/menu/q0.smali"
    q0txt = q0f.read_text(encoding="utf-8")
    pat_q0_a = re.compile(
        r'(const-string v13, "pref_high_resolution_key".*?invoke-virtual \{v3, v4\}, Lcom/oplus/camera/ui/menu/PreferenceMenuOptionInfo\$a;->E\(I\)V\n)',
        re.S,
    )
    q0txt, n_qa = pat_q0_a.subn(
        r'\1\n    const/16 v4, 0x8\n\n    invoke-virtual {v3, v4}, Lcom/oplus/camera/ui/menu/PreferenceMenuOptionInfo$a;->O(I)V\n',
        q0txt,
        count=1,
    )
    assert n_qa == 1, "q0.smali pref_high_resolution_key block A not found!"

    pat_q0_b = re.compile(
        r'(const-string v10, "pref_high_resolution_key".*?invoke-virtual \{v2, v8\}, Lcom/oplus/camera/ui/menu/PreferenceMenuOptionInfo\$a;->E\(I\)V\n)',
        re.S,
    )
    q0txt, n_qb = pat_q0_b.subn(
        r'\1\n    const/16 v8, 0x8\n\n    invoke-virtual {v2, v8}, Lcom/oplus/camera/ui/menu/PreferenceMenuOptionInfo$a;->O(I)V\n',
        q0txt,
        count=1,
    )
    assert n_qb == 1, "q0.smali pref_high_resolution_key block B not found!"
    q0f.write_text(q0txt, encoding="utf-8")
    print("  [OK] Enabled ColorOS 17 PRO SubSet drawer placement O(0x8) for pref_high_resolution_key (12.5MP/50MP) in q0.smali")

    # 2. Hook instant Gallery URI resolution into CameraManager$e.smali (startGallery)
    cme = apk_dir / "classes/com/oplus/camera/CameraManager$e.smali"
    cmetxt = cme.read_text(encoding="utf-8")
    gal_target = """    invoke-virtual {p2}, Lks/a;->h()Landroid/net/Uri;

    move-result-object v3

    .line 290
    invoke-virtual {p2}, Lks/a;->f()Ljava/lang/String;

    move-result-object v5

    .line 294
    invoke-virtual {p3, v3, v5}, Landroid/content/Intent;->setDataAndType(Landroid/net/Uri;Ljava/lang/String;)Landroid/content/Intent;"""
    gal_repl = """    invoke-virtual {p2}, Lks/a;->h()Landroid/net/Uri;

    move-result-object v3

    invoke-static {v3}, Lcom/oplus/camera/util/DadaJpegSaver;->resolveGalleryUri(Landroid/net/Uri;)Landroid/net/Uri;

    move-result-object v3

    .line 290
    invoke-virtual {p2}, Lks/a;->f()Ljava/lang/String;

    move-result-object v5

    invoke-static {v5}, Lcom/oplus/camera/util/DadaJpegSaver;->resolveGalleryMime(Ljava/lang/String;)Ljava/lang/String;

    move-result-object v5

    .line 294
    invoke-virtual {p3, v3, v5}, Landroid/content/Intent;->setDataAndType(Landroid/net/Uri;Ljava/lang/String;)Landroid/content/Intent;

    const/4 v8, 0x1

    invoke-virtual {p3, v8}, Landroid/content/Intent;->addFlags(I)Landroid/content/Intent;"""
    assert gal_target in cmetxt, "CameraManager$e startGallery anchor not found!"
    cmetxt = cmetxt.replace(gal_target, gal_repl, 1)
    cme.write_text(cmetxt, encoding="utf-8")
    print("  [OK] Hooked DadaJpegSaver instant Gallery URI into CameraManager$e.startGallery")

    # 3. Unlock Front 720p60 in classes3/ke/g.smali & classes3/id/g.smali
    keg = apk_dir / "classes3/ke/g.smali"
    kegtxt = keg.read_text(encoding="utf-8")
    old_keg = """    invoke-static {p3}, Lcb/o;->F(I)Z

    .line 172
    .line 173
    .line 174
    move-result p3

    .line 175
    if-nez p3, :cond_ee

    .line 176
    .line 177
    invoke-static {}, Lka/l0;->w0()Z"""
    new_keg = """    invoke-static {}, Lka/l0;->w0()Z"""
    assert old_keg in kegtxt, "ke/g.smali front 720p60 anchor not found!"
    kegtxt = kegtxt.replace(old_keg, new_keg, 1)
    keg.write_text(kegtxt, encoding="utf-8")

    idg = apk_dir / "classes3/id/g.smali"
    idgtxt = idg.read_text(encoding="utf-8")
    old_idg = """    :cond_143
    invoke-virtual {v2, p1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z

    .line 325
    .line 326
    .line 327
    move-result p1

    .line 328
    if-eqz p1, :cond_150

    .line 329
    .line 330
    const-string p1, "com.oplus.feature.video.front.4k.60fps.support"

    .line 331
    .line 332
    invoke-static {p1}, Lcom/oplus/camera/configure/CameraConfig;->getConfigBooleanValue(Ljava/lang/String;)Z

    .line 333
    .line 334
    .line 335
    move-result p1

    .line 336
    goto :goto_151

    .line 337
    :cond_150
    move p1, v3

    .line 338
    :goto_151"""
    new_idg = """    :cond_143
    invoke-virtual {v2, p1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z

    .line 325
    .line 326
    .line 327
    move-result v0

    .line 328
    if-eqz v0, :cond_150

    .line 329
    .line 330
    const-string p1, "com.oplus.feature.video.front.4k.60fps.support"

    .line 331
    .line 332
    invoke-static {p1}, Lcom/oplus/camera/configure/CameraConfig;->getConfigBooleanValue(Ljava/lang/String;)Z

    .line 333
    .line 334
    .line 335
    move-result p1

    .line 336
    goto :goto_151

    .line 337
    :cond_150
    const-string v0, "video_size_720p"

    invoke-virtual {v0, p1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z

    move-result p1

    .line 338
    :goto_151"""
    assert old_idg in idgtxt, "id/g.smali front 720p60 anchor not found!"
    idgtxt = idgtxt.replace(old_idg, new_idg, 1)
    idg.write_text(idgtxt, encoding="utf-8")
    print("  [OK] Unlocked front 720p60 in ke/g.smali & id/g.smali (all 6 front video modes enabled)")

    # 3b. Compile DadaPunchHoleGlowView + DadaPreviewStyle into classes/ and hook live OES viewfinder grading (y0.h, y0.s, dd/e.G2)
    gl_dir = apk_dir / "classes/com/oplus/camera/common/gl"
    for pat in ("DadaPreviewStyle*.smali", "DadaPunchHoleGlowView*.smali", "DadaMikuTheme*.smali"):
        for old_ps in gl_dir.glob(pat):
            old_ps.unlink()
    compile_java_to_smali(
        [WORK / "src/DadaPunchHoleGlowView.java", WORK / "src/DadaPreviewStyle.java", WORK / "src/DadaMikuTheme.java"],
        apk_dir / "classes",
        "previewstyle",
    )
    apply_miku_smali_hooks(apk_dir)

    y0 = apk_dir / "classes/com/oplus/camera/common/gl/y0.smali"
    y0txt = y0.read_text(encoding="utf-8")
    old_y0h = """    invoke-static {p1}, Lcom/oplus/camera/common/gl/y0;->i(I)Ljava/lang/String;

    .line 2
    .line 3
    .line 4
    move-result-object p1

    .line 5
    invoke-static {p0}, Landroid/opengl/GLES20;->glCreateShader(I)I"""
    new_y0h = """    invoke-static {p1}, Lcom/oplus/camera/common/gl/y0;->i(I)Ljava/lang/String;

    .line 2
    .line 3
    .line 4
    move-result-object p1

    invoke-static {p0, p1}, Lcom/oplus/camera/common/gl/DadaPreviewStyle;->patchShader(ILjava/lang/String;)Ljava/lang/String;

    move-result-object p1

    .line 5
    invoke-static {p0}, Landroid/opengl/GLES20;->glCreateShader(I)I"""
    assert old_y0h in y0txt, "y0.smali h() anchor not found!"
    y0txt = y0txt.replace(old_y0h, new_y0h, 1)

    old_y0s = """.method public final s()V
    .registers 1

    .line 1
    iget p0, p0, Lcom/oplus/camera/common/gl/y0;->a:I

    .line 2
    .line 3
    invoke-static {p0}, Landroid/opengl/GLES20;->glUseProgram(I)V

    .line 4
    .line 5
    .line 6
    return-void"""
    new_y0s = """.method public final s()V
    .registers 1

    .line 1
    iget p0, p0, Lcom/oplus/camera/common/gl/y0;->a:I

    .line 2
    .line 3
    invoke-static {p0}, Landroid/opengl/GLES20;->glUseProgram(I)V

    invoke-static {p0}, Lcom/oplus/camera/common/gl/DadaPreviewStyle;->applyUniform(I)V

    .line 4
    .line 5
    .line 6
    return-void"""
    assert old_y0s in y0txt, "y0.smali s() anchor not found!"
    y0txt = y0txt.replace(old_y0s, new_y0s, 1)

    old_y0n = """.method public final n(Ljava/lang/String;[F)V
    .registers 4

    .line 1
    invoke-virtual {p0, p1}, Lcom/oplus/camera/common/gl/y0;->e(Ljava/lang/String;)I"""
    new_y0n = """.method public final n(Ljava/lang/String;[F)V
    .registers 4

    invoke-static {p1, p2}, Lcom/oplus/camera/common/gl/DadaPreviewStyle;->adjustTextureMatrix(Ljava/lang/String;[F)[F

    move-result-object p2

    .line 1
    invoke-virtual {p0, p1}, Lcom/oplus/camera/common/gl/y0;->e(Ljava/lang/String;)I"""
    assert old_y0n in y0txt, "y0.smali n() anchor not found!"
    y0txt = y0txt.replace(old_y0n, new_y0n, 1)

    old_y0a = """.method public final a()V
    .registers 1

    .line 1
    invoke-virtual {p0}, Lcom/oplus/camera/common/gl/y0;->c()I

    .line 2
    .line 3
    .line 4
    move-result p0

    .line 5
    invoke-static {p0}, Landroid/opengl/GLES20;->glDisableVertexAttribArray(I)V

    .line 6
    .line 7
    .line 8
    return-void"""
    new_y0a = """.method public final a()V
    .registers 2

    .line 1
    invoke-virtual {p0}, Lcom/oplus/camera/common/gl/y0;->c()I

    .line 2
    .line 3
    .line 4
    move-result v0

    .line 5
    invoke-static {v0}, Landroid/opengl/GLES20;->glDisableVertexAttribArray(I)V

    iget v0, p0, Lcom/oplus/camera/common/gl/y0;->a:I

    invoke-static {v0}, Lcom/oplus/camera/common/gl/DadaPreviewStyle;->onAfterGlDraw(I)V

    .line 6
    .line 7
    .line 8
    return-void"""
    assert old_y0a in y0txt, "y0.smali a() anchor not found!"
    y0txt = y0txt.replace(old_y0a, new_y0a, 1)
    y0.write_text(y0txt, encoding="utf-8")

    # 3b1b. Hook ka/t1.c(II)I so DadaPreviewStyle records exact live OES texture ID on every glBindTexture
    t1 = apk_dir / "classes/ka/t1.smali"
    t1txt = t1.read_text(encoding="utf-8")
    old_t1 = """    :cond_1f
    invoke-static {p0, p1}, Landroid/opengl/GLES20;->glBindTexture(II)V"""
    new_t1 = """    :cond_1f
    invoke-static {p0, p1}, Lcom/oplus/camera/common/gl/DadaPreviewStyle;->onBindTexture(II)V

    invoke-static {p0, p1}, Landroid/opengl/GLES20;->glBindTexture(II)V"""
    assert old_t1 in t1txt, "ka/t1.smali c() glBindTexture anchor not found!"
    t1txt = t1txt.replace(old_t1, new_t1, 1)
    t1.write_text(t1txt, encoding="utf-8")

    # 3b2. Hook CameraManager.Z1() so toggling PRO/MASTER RAW (pref_raw/pref_super_raw) or Extra HD 50MP
    # (pref_high_resolution_key) triggers REAL ModeManager.reconfigureSession() (this.R.c1.U()V)!
    cm = apk_dir / "classes/com/oplus/camera/CameraManager.smali"
    cmtxt = cm.read_text(encoding="utf-8")
    old_cm = """    iget-object v2, v1, Lcom/oplus/camera/data/DataKey;->f:Ljava/lang/String;

    const-string v5, "pref_raw_control_key"

    .line 12
    invoke-virtual {v5, v2}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z

    move-result v2

    if-eqz v2, :cond_63"""
    new_cm = """    iget-object v2, v1, Lcom/oplus/camera/data/DataKey;->f:Ljava/lang/String;

    const-string v5, "pref_raw_control_key"

    .line 12
    invoke-virtual {v5, v2}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z

    move-result v5

    if-nez v5, :cond_dada_reconf

    const-string v5, "pref_super_raw_control_key"

    invoke-virtual {v5, v2}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z

    move-result v5

    if-nez v5, :cond_dada_reconf

    const-string v5, "pref_high_resolution_key"

    invoke-virtual {v5, v2}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z

    move-result v5

    if-eqz v5, :cond_63

    :cond_dada_reconf
    iget-object v2, v0, Lcom/oplus/camera/CameraManager;->R:Lfm/k4;

    if-eqz v2, :cond_dada_reconf_h3

    iget-object v2, v2, Lfm/k4;->c1:Lfm/k4$a;

    if-eqz v2, :cond_dada_reconf_h3

    invoke-virtual {v2}, Lfm/k4$a;->U()V

    :cond_dada_reconf_h3"""
    assert old_cm in cmtxt, "CameraManager.Z1 pref_raw_control_key anchor not found!"
    cmtxt = cmtxt.replace(old_cm, new_cm, 1)
    cm.write_text(cmtxt, encoding="utf-8")

    # 3b2a. Sprint 6 Section 3: Hook Camera$o.onOrientationChanged(I)V -> DadaJpegSaver.onRawDeviceOrientationChanged(I)V
    # Feeds live physical device angle (0/90/180/270) at 0 extra sensor cost so landscape (4:3/16:9/1:1/Full)
    # & portrait EXIF + watermark orientation are 100% accurate even with Rotation Lock ON!
    cam_o = apk_dir / "classes/com/oplus/camera/Camera$o.smali"
    cam_o_txt = cam_o.read_text(encoding="utf-8")
    old_cam_o = """.method public final onOrientationChanged(I)V
    .registers 14

    .line 1
    iget-object v0, p0, Lcom/oplus/camera/Camera$o;->e:Lcom/oplus/camera/Camera;"""
    new_cam_o = """.method public final onOrientationChanged(I)V
    .registers 14

    invoke-static {p1}, Lcom/oplus/camera/util/DadaJpegSaver;->onRawDeviceOrientationChanged(I)V

    .line 1
    iget-object v0, p0, Lcom/oplus/camera/Camera$o;->e:Lcom/oplus/camera/Camera;"""
    assert old_cam_o in cam_o_txt, "Camera$o.onOrientationChanged anchor not found!"
    cam_o_txt = cam_o_txt.replace(old_cam_o, new_cam_o, 1)
    cam_o.write_text(cam_o_txt, encoding="utf-8")
    print("  [OK] Hooked Camera$o.onOrientationChanged -> DadaJpegSaver.onRawDeviceOrientationChanged (Sprint 6 Section 3)")

    # 3b2b. Hook CameraManager$e.smali so toggling MASTER Format (pref_super_raw_control_key: JPG/RAW/RAW+)
    # also triggers ModeManager.reconfigureSession() (this.a.R.c1.U()V) cleanly
    cme = apk_dir / "classes/com/oplus/camera/CameraManager$e.smali"
    cmetxt = cme.read_text(encoding="utf-8")
    old_cme = """    const-string p2, "pref_super_raw_control_key"

    .line 453
    .line 454
    invoke-virtual {p2, p1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z

    .line 455
    .line 456
    .line 457
    move-result p2

    .line 458
    if-eqz p2, :cond_1fd

    .line 459
    .line 460
    const-string p2, "com.oplus.feature.professional.super.raw.support\""""
    new_cme = """    const-string p2, "pref_super_raw_control_key"

    .line 453
    .line 454
    invoke-virtual {p2, p1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z

    .line 455
    .line 456
    .line 457
    move-result p2

    .line 458
    if-eqz p2, :cond_1fd

    iget-object p2, p0, Lcom/oplus/camera/CameraManager$e;->a:Lcom/oplus/camera/CameraManager;

    if-eqz p2, :cond_dada_sraw_done

    iget-object p2, p2, Lcom/oplus/camera/CameraManager;->R:Lfm/k4;

    if-eqz p2, :cond_dada_sraw_done

    iget-object p2, p2, Lfm/k4;->c1:Lfm/k4$a;

    if-eqz p2, :cond_dada_sraw_done

    invoke-virtual {p2}, Lfm/k4$a;->U()V

    :cond_dada_sraw_done
    .line 459
    .line 460
    const-string p2, "com.oplus.feature.professional.super.raw.support\""""
    assert old_cme in cmetxt, "CameraManager$e.smali pref_super_raw_control_key anchor not found!"
    cmetxt = cmetxt.replace(old_cme, new_cme, 1)
    cme.write_text(cmetxt, encoding="utf-8")

    # 3b2c. Remove stray 0.0 zoom dot in Master mode (hm/k0.E7 sets y0=true even when second.zoom.point=0.0)
    k0f = apk_dir / "classes7/hm/k0.smali"
    k0txt = k0f.read_text(encoding="utf-8")
    old_k0_zoom = """    iput v2, v0, Ldb/c;->L0:F

    .line 24
    .line 25
    iput-boolean v1, v0, Ldb/c;->y0:Z"""
    new_k0_zoom = """    iput v2, v0, Ldb/c;->L0:F

    .line 24
    .line 25
    const/4 v2, 0x0

    iput-boolean v2, v0, Ldb/c;->y0:Z"""
    assert old_k0_zoom in k0txt, "hm/k0.smali E7() y0 zoom dot anchor not found!"
    k0txt = k0txt.replace(old_k0_zoom, new_k0_zoom, 1)
    k0f.write_text(k0txt, encoding="utf-8")
    print("  [OK] Hooked y0.n()/y0.a() + ka/t1.c() + ModeManager.reconfigureSession() (R.c1.U) + Master zoom bar clean [0.6,1,2,2.6]")

    dde = apk_dir / "classes3/dd/e.smali"
    ddetxt = dde.read_text(encoding="utf-8")
    old_dde = """    sget-object p1, Ldd/d;->a:Lcom/oplus/camera/data/DataKey;

    .line 65
    .line 66
    invoke-virtual {p0, p1, p2}, Lcom/oplus/camera/data/DataManager;->g(Lcom/oplus/camera/data/DataKey;Ljava/lang/Object;)V"""
    new_dde = """    sget-object p1, Ldd/d;->a:Lcom/oplus/camera/data/DataKey;

    .line 65
    .line 66
    invoke-virtual {p0, p1, p2}, Lcom/oplus/camera/data/DataManager;->g(Lcom/oplus/camera/data/DataKey;Ljava/lang/Object;)V

    invoke-static {p2}, Lcom/oplus/camera/common/gl/DadaPreviewStyle;->setActiveStyle(Ljava/lang/String;)V"""
    assert old_dde in ddetxt, "dd/e.smali G2() anchor not found!"
    ddetxt = ddetxt.replace(old_dde, new_dde, 1)
    dde.write_text(ddetxt, encoding="utf-8")

    # 3c. Hook BaseMode.smali (classes7) startup & live dual-style toggle to push Hardware ISP TONEMAP_CURVE
    bm = apk_dir / "classes7/com/oplus/camera/module/BaseMode.smali"
    bmtxt = bm.read_text(encoding="utf-8")
    old_bm_start = """    sget-object v4, Lcb/q;->v:Landroid/hardware/camera2/CaptureRequest$Key;

    .line 628
    .line 629
    invoke-virtual {p0}, Lcom/oplus/camera/module/BaseMode;->i9()I

    .line 630
    .line 631
    .line 632
    move-result v7

    .line 633
    invoke-static {v7}, Ljava/lang/Integer;->valueOf(I)Ljava/lang/Integer;

    .line 634
    .line 635
    .line 636
    move-result-object v7

    .line 637
    invoke-interface {p1, v4, v7}, Lcom/oplus/camera/fg;->b(Landroid/hardware/camera2/CaptureRequest$Key;Ljava/lang/Object;)V"""
    new_bm_start = """    sget-object v4, Lcb/q;->v:Landroid/hardware/camera2/CaptureRequest$Key;

    .line 628
    .line 629
    invoke-virtual {p0}, Lcom/oplus/camera/module/BaseMode;->i9()I

    .line 630
    .line 631
    .line 632
    move-result v7

    .line 633
    invoke-static {v7}, Ljava/lang/Integer;->valueOf(I)Ljava/lang/Integer;

    .line 634
    .line 635
    .line 636
    move-result-object v4

    .line 637
    sget-object v8, Lcb/q;->v:Landroid/hardware/camera2/CaptureRequest$Key;

    invoke-interface {p1, v8, v4}, Lcom/oplus/camera/fg;->b(Landroid/hardware/camera2/CaptureRequest$Key;Ljava/lang/Object;)V

    invoke-static {p1, v7}, Lcom/oplus/camera/common/gl/DadaPreviewStyle;->applyToConfig(Ljava/lang/Object;I)V"""
    assert old_bm_start in bmtxt, "BaseMode.smali startup dual_style anchor not found!"
    # Keep v4/v7 untouched without touching v8 (avoid register pressure): call applyToConfig using i9() again cleanly
    new_bm_start_safe = old_bm_start + """

    invoke-virtual {p0}, Lcom/oplus/camera/module/BaseMode;->i9()I

    move-result v4

    invoke-static {p1, v4}, Lcom/oplus/camera/common/gl/DadaPreviewStyle;->applyToConfig(Ljava/lang/Object;I)V"""
    bmtxt = bmtxt.replace(old_bm_start, new_bm_start_safe, 1)

    old_bm_live = """    iget-object v0, p0, Lcom/oplus/camera/module/BaseMode;->W0:Lcb/a1;

    .line 643
    .line 644
    sget-object v6, Lcb/q;->v:Landroid/hardware/camera2/CaptureRequest$Key;

    .line 645
    .line 646
    invoke-virtual {p0}, Lcom/oplus/camera/module/BaseMode;->i9()I

    .line 647
    .line 648
    .line 649
    move-result v7

    .line 650
    invoke-static {v7}, Ljava/lang/Integer;->valueOf(I)Ljava/lang/Integer;

    .line 651
    .line 652
    .line 653
    move-result-object v7

    .line 654
    const/4 v8, 0x1

    .line 655
    invoke-virtual {v0, v6, v7, v8}, Lcb/a1;->y(Landroid/hardware/camera2/CaptureRequest$Key;Ljava/lang/Object;Z)V"""
    new_bm_live = old_bm_live + """

    invoke-virtual {p0}, Lcom/oplus/camera/module/BaseMode;->i9()I

    move-result v6

    invoke-static {v0, v6}, Lcom/oplus/camera/common/gl/DadaPreviewStyle;->applyToOneCamera(Ljava/lang/Object;I)V"""
    assert old_bm_live in bmtxt, "BaseMode.smali live dual_style anchor not found!"
    bmtxt = bmtxt.replace(old_bm_live, new_bm_live, 1)
    bm.write_text(bmtxt, encoding="utf-8")
    print("  [OK] Hooked DadaPreviewStyle Hardware ISP TONEMAP_CURVE into BaseMode (startup + live toggle) + GL y0.h/y0.s & dd/e.G2")

    # 4. Replace DadaJpegSaver + DadaIspEngine + DadaCustomDeviceName in classes7
    # (v9.7 HDR+ DCT Wiener + Guided Clarity + 100% Native Watermark + Sprint 20 Custom device names)
    for pat in ("DadaJpegSaver*.smali", "DadaIspEngine*.smali", "DadaCustomDeviceName*.smali"):
        for old_f in (apk_dir / "classes7/com/oplus/camera/util").glob(pat):
            old_f.unlink()
    compile_java_to_smali(
        [
            WORK / "src/DadaCustomDeviceName.java",
            WORK / "src/DadaIspEngine.java",
            WORK / "src/DadaJpegSaver.java",
        ],
        apk_dir / "classes7",
        "jpegsaver",
    )
    print("  [OK] Compiled DadaCustomDeviceName + DadaIspEngine + DadaJpegSaver into classes7")

    # 4b. Clamp CaptureProcessor.l() Night burstCapture picture count (CameraRequestTag.A == 0 -> 1)
    cpf = apk_dir / "classes7/com/oplus/camera/module/processor/captureprocessor/CaptureProcessor.smali"
    cptxt = cpf.read_text(encoding="utf-8")
    ws_ln_cp = r"(?:\s*\.line \d+\s*|\s*)*"
    pat_cp = re.compile(
        r'(move-object/from16 v3, v17' + ws_ln_cp
        + r'invoke-direct \{v2, v3\}, Ljava/lang/StringBuilder;-><init>\(Ljava/lang/String;\)V' + ws_ln_cp
        + r'iget v3, v11, Lcom/oplus/camera/device/CameraRequestTag;->A:I)',
        re.S,
    )
    repl_cp = (
        r'\1\n\n'
        r'    if-gtz v3, :cond_dada_pc_ok\n\n'
        r'    const/4 v3, 0x1\n\n'
        r'    iput v3, v11, Lcom/oplus/camera/device/CameraRequestTag;->A:I\n\n'
        r'    :cond_dada_pc_ok'
    )
    cptxt, n_cp = pat_cp.subn(repl_cp, cptxt, count=1)
    assert n_cp == 1, "CaptureProcessor.l() CameraRequestTag.A anchor not found!"
    pat_dec = re.compile(
        r'(:goto_6a' + ws_ln_cp + r'if-eqz v6, :cond_70' + ws_ln_cp + r'iget-object v1, v6, Lcb/e;->e:Ljava/lang/String;)',
        re.S,
    )
    repl_dec = (
        r':goto_6a\n\n'
        r'    invoke-static {v6}, Lcom/oplus/camera/configure/DadaCameraConfig;->ensureDecisionResult(Ljava/lang/Object;)Ljava/lang/Object;\n\n'
        r'    move-result-object v1\n\n'
        r'    check-cast v1, Lcb/e;\n\n'
        r'    move-object v6, v1\n\n'
        r'    if-eqz v6, :cond_70\n\n'
        r'    iget-object v1, v6, Lcb/e;->e:Ljava/lang/String;'
    )
    cptxt, n_dec = pat_dec.subn(repl_dec, cptxt, count=1)
    assert n_dec == 1, "CaptureProcessor.capture() decisionResult :goto_6a anchor not found!"
    pat_rec = re.compile(
        r'(new-instance v15, Lmm/b;' + ws_ln_cp + r'invoke-direct \{v15, v10, v11\}, Lmm/b;-><init>\(J\)V)',
        re.S,
    )
    repl_rec = (
        r'\1\n\n'
        r'    invoke-static {v7, v15}, Lcom/oplus/camera/configure/DadaCameraConfig;->recordActiveCapture(Ljava/lang/Object;Ljava/lang/Object;)V'
    )
    cptxt, n_rec = pat_rec.subn(repl_rec, cptxt, count=1)
    assert n_rec == 1, "CaptureProcessor.capture() recordActiveCapture Lmm/b anchor not found!"
    cpf.write_text(cptxt, encoding="utf-8")
    print("  [OK] Clamped CaptureProcessor.l() + ensureDecisionResult() + recordActiveCapture()/completeActiveCapture()")

    # 4c. Slow Motion 6-mode unlock (720p/1080p/4K @ 120fps/240fps) + real 4x/8x PTS stretch
    # (a) Bypass protobuf conflict table for pref_slow_video_size_key <-> pref_slow_video_rear_fps_v2_key in classes2/hb/j.smali
    # First hook Section 6C: Unlock 30.0x zoom slider in OplusCamera APK central max-zoom resolver classes2/cb/j1.smali:r(Ldb/c;)F
    cbj1 = apk_dir / "classes2/cb/j1.smali"
    cbj1_txt = cbj1.read_text(encoding="utf-8")
    if "DadaPreviewStyle;->adjustApkMaxZoom" not in cbj1_txt:
        old_j1r = ".method public final r(Ldb/c;)F\n    .registers 10\n"
        new_j1r = """.method public final r(Ldb/c;)F
    .registers 4

    invoke-direct {p0, p1}, Lcb/j1;->r_orig(Ldb/c;)F

    move-result v0

    if-eqz p1, :cond_dada_mz

    invoke-virtual {p1}, Ldb/c;->b()Ljava/lang/String;

    move-result-object v1

    invoke-static {v1, v0}, Lcom/oplus/camera/common/gl/DadaPreviewStyle;->adjustApkMaxZoom(Ljava/lang/String;F)F

    move-result v0

    :cond_dada_mz
    return v0
.end method

.method private final r_orig(Ldb/c;)F
    .registers 10
"""
        assert cbj1_txt.count(old_j1r) == 1, f"cb/j1.r(Ldb/c;)F anchor count={cbj1_txt.count(old_j1r)}"
        cbj1_txt = cbj1_txt.replace(old_j1r, new_j1r, 1)
        cbj1.write_text(cbj1_txt, encoding="utf-8")
        print("  [OK] Hooked classes2/cb/j1.r(Ldb/c;)F -> 30.0x zoom unlock on Photo & Master modes (Section 6C)")

    # Also hook ZoomPresenter (classes7/jl/h0.smali) to report live 0.6x..30.0x UI zoom to DadaPreviewStyle.onUiZoomChanged(F)
    jlh0 = apk_dir / "classes7/jl/h0.smali"
    jlh0_txt = jlh0.read_text(encoding="utf-8")
    if "DadaPreviewStyle;->onUiZoomChanged" not in jlh0_txt:
        old_zp = """    const-string v2, "CameraTest change zoom: "

    .line 14
    .line 15
    invoke-direct {v0, v2}, Ljava/lang/StringBuilder;-><init>(Ljava/lang/String;)V

    .line 16
    .line 17
    .line 18
    invoke-virtual {v0, p2}, Ljava/lang/StringBuilder;->append(F)Ljava/lang/StringBuilder;"""
        new_zp = """    invoke-static {p2}, Lcom/oplus/camera/common/gl/DadaPreviewStyle;->onUiZoomChanged(F)V

    const-string v2, "CameraTest change zoom: "

    .line 14
    .line 15
    invoke-direct {v0, v2}, Ljava/lang/StringBuilder;-><init>(Ljava/lang/String;)V

    .line 16
    .line 17
    .line 18
    invoke-virtual {v0, p2}, Ljava/lang/StringBuilder;->append(F)Ljava/lang/StringBuilder;"""
        assert jlh0_txt.count(old_zp) == 1, f"jl/h0 CameraTest change zoom anchor count={jlh0_txt.count(old_zp)}"
        jlh0_txt = jlh0_txt.replace(old_zp, new_zp, 1)
        jlh0.write_text(jlh0_txt, encoding="utf-8")
        print("  [OK] Hooked classes7/jl/h0.smali -> DadaPreviewStyle.onUiZoomChanged(F) for 10.1x..30.0x WYSIWYG + SR")

    hbj = apk_dir / "classes2/hb/j.smali"
    hbjtxt = hbj.read_text(encoding="utf-8")
    old_hbj = ".method public final c(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)Z\n    .registers 7\n"
    new_hbj = """.method public final c(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)Z
    .registers 7

    invoke-static {p3, p4}, Lcom/oplus/camera/configure/DadaCameraConfig;->isSlowMoConflictBypass(Ljava/lang/String;Ljava/lang/String;)Z

    move-result v0

    if-eqz v0, :cond_dada_hbj_orig

    const/4 v0, 0x0

    return v0

    :cond_dada_hbj_orig
"""
    assert old_hbj in hbjtxt, "hb/j.smali c() anchor not found!"
    hbjtxt = hbjtxt.replace(old_hbj, new_hbj, 1)
    old_hbj_b = ".method public final b(Lpa/i;Ljava/lang/String;Ljava/lang/Object;Lhb/h;)Ljava/util/HashMap;\n    .registers 10\n"
    new_hbj_b = """.method public final b(Lpa/i;Ljava/lang/String;Ljava/lang/Object;Lhb/h;)Ljava/util/HashMap;
    .registers 10

    invoke-static {p2}, Lcom/oplus/camera/configure/DadaCameraConfig;->isSlowMoKey(Ljava/lang/String;)Z

    move-result v0

    if-eqz v0, :cond_dada_hbjb_orig

    new-instance v0, Ljava/util/HashMap;

    invoke-direct {v0}, Ljava/util/HashMap;-><init>()V

    return-object v0

    :cond_dada_hbjb_orig
"""
    assert old_hbj_b in hbjtxt, "hb/j.smali b() anchor not found!"
    hbjtxt = hbjtxt.replace(old_hbj_b, new_hbj_b, 1)
    hbj.write_text(hbjtxt, encoding="utf-8")

    # (b) qm/m.smali: expose [120,240] rear FPS list across 720p/1080p/4K and resolve exact captureRate in dk()
    qmm = apk_dir / "classes7/qm/m.smali"
    qmmtxt = qmm.read_text(encoding="utf-8")
    ws_ln = r"(?:\s*\.line \d+\s*|\s*)*"
    pat_ql = re.compile(
        r'(sget-object v3, Lcom/oplus/camera/ig\$c;->s4:Lcom/oplus/camera/ig\$b;.*?invoke-virtual \{p0, v5, v3, v4\}, Lcom/oplus/camera/module/BaseMode;->o9\(Ljava/lang/String;Lcom/oplus/camera/ig\$b;Ljava/lang/Object;\)Ljava/lang/Object;' + ws_ln + r'move-result-object v3' + ws_ln + r'check-cast v3, Ljava/lang/String;)',
        re.S,
    )
    qmmtxt, n_ql = pat_ql.subn(r'\1\n\n    const-string v3, "120,240"', qmmtxt, count=1)
    assert n_ql == 1, "qm/m.smali ql() s4 fps list anchor not found!"

    pat_w0 = re.compile(
        r'(sget-object v3, Lcom/oplus/camera/ig\$c;->s4:Lcom/oplus/camera/ig\$b;.*?invoke-virtual \{p0, v4, v3, v1\}, Lcom/oplus/camera/module/BaseMode;->o9\(Ljava/lang/String;Lcom/oplus/camera/ig\$b;Ljava/lang/Object;\)Ljava/lang/Object;' + ws_ln + r'move-result-object v1' + ws_ln + r'check-cast v1, Ljava/lang/String;)',
        re.S,
    )
    qmmtxt, n_w0 = pat_w0.subn(r'\1\n\n    const-string v1, "120,240"', qmmtxt, count=1)
    assert n_w0 == 1, "qm/m.smali w0() s4 fps list anchor not found!"

    pat_dk = re.compile(
        r'(\.method public final dk\(\)Ljava/lang/Double;.*?invoke-virtual \{p0, v2, v0, v1\}, Lcom/oplus/camera/module/BaseMode;->o9\(Ljava/lang/String;Lcom/oplus/camera/ig\$b;Ljava/lang/Object;\)Ljava/lang/Object;' + ws_ln + r'move-result-object p0' + ws_ln + r'check-cast p0, Ljava/lang/String;)',
        re.S,
    )
    qmmtxt, n_dk = pat_dk.subn(
        r'\1\n\n    invoke-static {p0}, Lcom/oplus/camera/configure/DadaCameraConfig;->resolveSlowMoCaptureRate(Ljava/lang/String;)Ljava/lang/Double;\n\n    move-result-object p0\n\n    return-object p0',
        qmmtxt,
        count=1,
    )
    assert n_dk == 1, "qm/m.smali dk() anchor not found!"
    qmm.write_text(qmmtxt, encoding="utf-8")

    # (c) pm/l0.smali: clamp MediaCodec frame-rate & operating-rate <= 60 for 4K slow-mo (preserving o1=4x/8x!)
    pml0 = apk_dir / "classes7/pm/l0.smali"
    pml0txt = pml0.read_text(encoding="utf-8")
    pat_l0 = re.compile(
        r'(iget-wide v4, v1, Lpm/k\$f;->j:D\s*(?:\.line \d+\s*)*double-to-int v2, v4\s*(?:\.line \d+\s*)*const-string v4, "frame-rate"\s*(?:\.line \d+\s*)*invoke-virtual \{v0, v4, v2\}, Landroid/media/MediaFormat;->setInteger\(Ljava/lang/String;I\)V\s*(?:\.line \d+\s*)*iget-wide v4, v1, Lpm/k\$f;->j:D\s*(?:\.line \d+\s*)*double-to-int v2, v4\s*(?:\.line \d+\s*)*const-string v4, "operating-rate"\s*(?:\.line \d+\s*)*invoke-virtual \{v0, v4, v2\}, Landroid/media/MediaFormat;->setInteger\(Ljava/lang/String;I\)V)',
        re.S,
    )
    repl_l0 = """iget-wide v4, v1, Lpm/k$f;->j:D

    double-to-int v2, v4

    iget v4, v1, Lpm/k$f;->i:I

    invoke-static {v4, v2}, Lcom/oplus/camera/configure/DadaCameraConfig;->clampSlowMoEncoderFps(II)I

    move-result v2

    const-string v4, "frame-rate"

    invoke-virtual {v0, v4, v2}, Landroid/media/MediaFormat;->setInteger(Ljava/lang/String;I)V

    const-string v4, "operating-rate"

    invoke-virtual {v0, v4, v2}, Landroid/media/MediaFormat;->setInteger(Ljava/lang/String;I)V"""
    pml0txt, n_l0 = pat_l0.subn(repl_l0, pml0txt, count=1)
    assert n_l0 == 1, "pm/l0.smali frame-rate/operating-rate anchor not found!"
    pml0.write_text(pml0txt, encoding="utf-8")

    # (d) pm/k$b.smali: raise slow-mo PTS stretch dt threshold to 100ms (0x186a0 us) so 4K60->4K120/240 and HFR jitter always stretch 4x/8x!
    pkb = apk_dir / "classes7/pm/k$b.smali"
    pkbtxt = pkb.read_text(encoding="utf-8")
    pat_kb = re.compile(
        r'const-wide v3, 0x412e848000000000L[^\n]*\n(?:\s*\.line \d+\n|\s*\n)*    iget-wide v5, v2, Lpm/k\$f;->j:D\n(?:\s*\.line \d+\n|\s*\n)*    div-double/2addr v3, v5\n(?:\s*\.line \d+\n|\s*\n)*    double-to-long v2, v3',
        re.S,
    )
    pkbtxt, n_kb = pat_kb.subn("const-wide/32 v2, 0x186a0", pkbtxt, count=1)
    assert n_kb == 1, "pm/k$b.smali PTS threshold anchor not found!"
    pkb.write_text(pkbtxt, encoding="utf-8")
    print("  [OK] Patched Slow Motion 6-mode matrix (hb/j + qm/m + pm/l0 + pm/k$b exact 4x/8x PTS stretch)")

    # 4e. v9.6 Sprint 3: Auto-collapse top-left Dual Style expand capsule on selection (fixes top_expand_touch_mask swallow/freeze)
    etc_c = apk_dir / "classes7/com/oplus/camera/ui/newsetting/container/CameraMenuContainerExpandTopSingle$c.smali"
    etctxt = etc_c.read_text(encoding="utf-8")
    old_etc = """    invoke-virtual {v7, v5, v0}, Lcom/oplus/camera/ui/newsetting/container/CameraMenuContainerExpandTopSingle;->I0(Lho/b;Lcom/oplus/camera/ui/newsetting/container/j3;)V

    .line 519
    .line 520
    .line 521
    return-void"""
    new_etc = """    invoke-virtual {v7, v5, v0}, Lcom/oplus/camera/ui/newsetting/container/CameraMenuContainerExpandTopSingle;->I0(Lho/b;Lcom/oplus/camera/ui/newsetting/container/j3;)V

    invoke-static {v7, v5}, Lcom/oplus/camera/configure/DadaCameraConfig;->maybeAutoCollapseTopExpand(Landroid/view/View;Ljava/lang/Object;)V

    .line 519
    .line 520
    .line 521
    return-void"""
    assert old_etc in etctxt, "CameraMenuContainerExpandTopSingle$c.a() return anchor not found!"
    etc_c.write_text(etctxt.replace(old_etc, new_etc, 1), encoding="utf-8")

    # Also hook CameraMenuContainerExpandTopSingle$d (handles pref_super_raw_control_key Format JPG/RAW/RAW+)
    etc_d = apk_dir / "classes7/com/oplus/camera/ui/newsetting/container/CameraMenuContainerExpandTopSingle$d.smali"
    etcdtxt = etc_d.read_text(encoding="utf-8")
    old_etcd = """    invoke-virtual {p1, p0, p2}, Lcom/oplus/camera/ui/newsetting/container/CameraMenuContainerExpandTopSingle;->I0(Lho/b;Lcom/oplus/camera/ui/newsetting/container/j3;)V

    .line 20
    .line 21
    .line 22
    return-void"""
    new_etcd = """    invoke-virtual {p1, p0, p2}, Lcom/oplus/camera/ui/newsetting/container/CameraMenuContainerExpandTopSingle;->I0(Lho/b;Lcom/oplus/camera/ui/newsetting/container/j3;)V

    invoke-static {p1, p0}, Lcom/oplus/camera/configure/DadaCameraConfig;->maybeAutoCollapseTopExpand(Landroid/view/View;Ljava/lang/Object;)V

    .line 20
    .line 21
    .line 22
    return-void"""
    assert old_etcd in etcdtxt, "CameraMenuContainerExpandTopSingle$d return anchor not found!"
    etc_d.write_text(etcdtxt.replace(old_etcd, new_etcd, 1), encoding="utf-8")
    print("  [OK] Hooked DadaCameraConfig.maybeAutoCollapseTopExpand into CameraMenuContainerExpandTopSingle$c & $d")

    # 4f. v9.6 Sprint 3: Sync active FilterPresenter filterType -> DadaPreviewStyle (3D LUT live preview + 1:1 DadaJpegSaver)
    bgv = apk_dir / "classes4/bg/v.smali"
    bgvtxt = bgv.read_text(encoding="utf-8")
    old_bgv = """    :cond_94
    invoke-interface {v0, p1}, Ljava/util/List;->get(I)Ljava/lang/Object;

    .line 150
    .line 151
    .line 152
    move-result-object p1

    .line 153
    check-cast p1, Ljava/lang/String;"""
    new_bgv = """    :cond_94
    invoke-interface {v0, p1}, Ljava/util/List;->get(I)Ljava/lang/Object;

    .line 150
    .line 151
    .line 152
    move-result-object p1

    .line 153
    check-cast p1, Ljava/lang/String;

    invoke-static {p1}, Lcom/oplus/camera/common/gl/DadaPreviewStyle;->setActiveFilter(Ljava/lang/String;)V"""
    assert old_bgv in bgvtxt, "classes4/bg/v.smali updateFilterParam :cond_94 anchor not found!"
    bgvtxt = bgvtxt.replace(old_bgv, new_bgv, 1)
    # v9.9 Sprint 19/20 Section 4: Sync Photo-mode Soft Light (raw p2 0..3 + type v0) & Style intensity in bg/v.j5()
    ws_ln_bgv = r"(?:\s*\.line \d+\s*|\s*)*"
    pat_bgv_sl = re.compile(
        r'(:cond_b5' + ws_ln_bgv + r'move-object v0, v3' + ws_ln_bgv + r':goto_b6)',
        re.S,
    )
    bgvtxt, n_bgv_sl = pat_bgv_sl.subn(
        r'\1\n\n    invoke-static {v0, p2, p3}, Lcom/oplus/camera/common/gl/DadaPreviewStyle;->onPhotoFilterUpdateEx(Ljava/lang/String;II)V',
        bgvtxt,
        count=1,
    )
    assert n_bgv_sl == 1, f"classes4/bg/v.smali :cond_b5/:goto_b6 softLight anchor count={n_bgv_sl}"

    # Sprint 20 Section 4: Hook FilterPresenter.u4(I)V (universal funnel for Photo SoftLightScaleBar l0.g -> dg/l.q -> t4 -> u4 & resets)
    old_bgv_u4 = ".method public final u4(I)V\n    .registers 19\n"
    new_bgv_u4 = (
        ".method public final u4(I)V\n"
        "    .registers 19\n\n"
        "    invoke-static/range {p1 .. p1}, Lcom/oplus/camera/common/gl/DadaPreviewStyle;->onPhotoSoftLightIndex(I)V\n"
    )
    assert bgvtxt.count(old_bgv_u4) == 1, f"classes4/bg/v.smali u4(I)V anchor count={bgvtxt.count(old_bgv_u4)}"
    bgvtxt = bgvtxt.replace(old_bgv_u4, new_bgv_u4, 1)
    bgv.write_text(bgvtxt, encoding="utf-8")
    print("  [OK] Hooked DadaPreviewStyle.setActiveFilter + onPhotoFilterUpdateEx + onPhotoSoftLightIndex into classes4/bg/v.smali")

    # 4f1a. v9.9 Sprint 19 Section 7: Hook Photo-mode Effects 2D toning pad (Tonality bg/y, Saturation bg/a0)
    #       and Style intensity slider (bg/z) — strictly isolated from Master mode (ff/p$b & if/e1)!
    bgy = apk_dir / "classes4/bg/y.smali"
    bgy_txt = bgy.read_text(encoding="utf-8")
    old_bgy_a = ".method public final a(I)V\n    .registers 4\n"
    new_bgy_a = ".method public final a(I)V\n    .registers 4\n\n    invoke-static {p1}, Lcom/oplus/camera/common/gl/DadaPreviewStyle;->onPhotoPaletteTonality(I)V\n"
    assert bgy_txt.count(old_bgy_a) == 1, f"classes4/bg/y.smali a(I)V count={bgy_txt.count(old_bgy_a)}"
    bgy_txt = bgy_txt.replace(old_bgy_a, new_bgy_a, 1)
    old_bgy_c = ".method public final c(Ljava/lang/String;II)V\n    .registers 6\n"
    new_bgy_c = ".method public final c(Ljava/lang/String;II)V\n    .registers 6\n\n    invoke-static {p2}, Lcom/oplus/camera/common/gl/DadaPreviewStyle;->onPhotoPaletteTonality(I)V\n"
    assert bgy_txt.count(old_bgy_c) == 1, f"classes4/bg/y.smali c(String;II)V count={bgy_txt.count(old_bgy_c)}"
    bgy_txt = bgy_txt.replace(old_bgy_c, new_bgy_c, 1)
    bgy.write_text(bgy_txt, encoding="utf-8")

    bga0 = apk_dir / "classes4/bg/a0.smali"
    bga0_txt = bga0.read_text(encoding="utf-8")
    old_bga0_a = ".method public final a(I)V\n    .registers 4\n"
    new_bga0_a = ".method public final a(I)V\n    .registers 4\n\n    invoke-static {p1}, Lcom/oplus/camera/common/gl/DadaPreviewStyle;->onPhotoPaletteSaturation(I)V\n"
    assert bga0_txt.count(old_bga0_a) == 1, f"classes4/bg/a0.smali a(I)V count={bga0_txt.count(old_bga0_a)}"
    bga0_txt = bga0_txt.replace(old_bga0_a, new_bga0_a, 1)
    old_bga0_c = ".method public final c(Ljava/lang/String;II)V\n    .registers 6\n"
    new_bga0_c = ".method public final c(Ljava/lang/String;II)V\n    .registers 6\n\n    invoke-static {p2}, Lcom/oplus/camera/common/gl/DadaPreviewStyle;->onPhotoPaletteSaturation(I)V\n"
    assert bga0_txt.count(old_bga0_c) == 1, f"classes4/bg/a0.smali c(String;II)V count={bga0_txt.count(old_bga0_c)}"
    bga0_txt = bga0_txt.replace(old_bga0_c, new_bga0_c, 1)
    bga0.write_text(bga0_txt, encoding="utf-8")

    bgz = apk_dir / "classes4/bg/z.smali"
    bgz_txt = bgz.read_text(encoding="utf-8")
    old_bgz_a = ".method public final a(I)V\n    .registers 4\n"
    new_bgz_a = ".method public final a(I)V\n    .registers 4\n\n    invoke-static {p1}, Lcom/oplus/camera/common/gl/DadaPreviewStyle;->onPhotoStyleIntensity(I)V\n"
    assert bgz_txt.count(old_bgz_a) == 1, f"classes4/bg/z.smali a(I)V count={bgz_txt.count(old_bgz_a)}"
    bgz_txt = bgz_txt.replace(old_bgz_a, new_bgz_a, 1)
    bgz.write_text(bgz_txt, encoding="utf-8")
    print("  [OK] Hooked Photo-mode Effects 2D toning pad & Style intensity (bg/y + bg/a0 + bg/z, Master isolated)")

    # 4f1b. v9.7 Sprint 4 Section 5A: Hook CaptureParamPresenter$b (classes4/ff/p$b.smali) ->
    # DadaPreviewStyle.onMasterEffectParamChanged(int val, Object dataKey) for ALL 8 Master fine-tuning controls + Reset
    ffpb = apk_dir / "classes4/ff/p$b.smali"
    ffpb_txt = ffpb.read_text(encoding="utf-8")
    old_ffpb = """.method public final a(ILcom/oplus/camera/data/DataKey;)V
    .registers 14

    .line 1
    iget-object p0, p0, Lff/p$b;->a:Lff/p;"""
    new_ffpb = """.method public final a(ILcom/oplus/camera/data/DataKey;)V
    .registers 14

    invoke-static {p1, p2}, Lcom/oplus/camera/common/gl/DadaPreviewStyle;->onMasterEffectParamChanged(ILjava/lang/Object;)V

    .line 1
    iget-object p0, p0, Lff/p$b;->a:Lff/p;"""
    assert old_ffpb in ffpb_txt, "classes4/ff/p$b.smali a(ILDataKey;) anchor not found!"
    ffpb.write_text(ffpb_txt.replace(old_ffpb, new_ffpb, 1), encoding="utf-8")
    print("  [OK] Hooked DadaPreviewStyle.onMasterEffectParamChanged into classes4/ff/p$b.smali (ALL 8 Master sliders + Reset)")

    # 4f1c. Also sync all 8 Master parameters unconditionally on MasterEffectMenuV2 style load / cold open (if/e1.smali:cond_f9)
    ife1 = apk_dir / "classes4/if/e1.smali"
    ife1_txt = ife1.read_text(encoding="utf-8")
    old_ife1 = """    :cond_f9
    iput v2, v0, Lif/r0;->e:I

    .line 251
    .line 252
    invoke-virtual {p0, v4}, Lif/e1;->M1(I)V"""
    new_ife1 = """    :cond_f9
    iput v2, v0, Lif/r0;->e:I

    invoke-static {v2, v7}, Lcom/oplus/camera/common/gl/DadaPreviewStyle;->onMasterEffectParamChanged(ILjava/lang/Object;)V

    .line 251
    .line 252
    invoke-virtual {p0, v4}, Lif/e1;->M1(I)V"""
    assert old_ife1 in ife1_txt, "classes4/if/e1.smali :cond_f9 anchor not found!"
    ife1.write_text(ife1_txt.replace(old_ife1, new_ife1, 1), encoding="utf-8")
    print("  [OK] Hooked DadaPreviewStyle.onMasterEffectParamChanged into classes4/if/e1.smali (style load/cold-open sync)")

    # 4f2. v9.7 Sprint 3: Fix smali 3.0.x invoke-custom outsSize=0 VerifyError in Java record FilterMaskView$b$a (y0$b$a)
    y0ba = apk_dir / "classes4/com/oplus/camera/feature/filter/view/y0$b$a.smali"
    y0batxt = y0ba.read_text(encoding="utf-8")
    idx_eq = y0batxt.index(".method public final equals(Ljava/lang/Object;)Z")
    y0ba_fixed = y0batxt[:idx_eq] + """.method public final equals(Ljava/lang/Object;)Z
    .registers 6

    const/4 v0, 0x1

    if-ne p0, p1, :cond_4

    return v0

    :cond_4
    instance-of v1, p1, Lcom/oplus/camera/feature/filter/view/y0$b$a;

    const/4 v2, 0x0

    if-nez v1, :cond_a

    return v2

    :cond_a
    check-cast p1, Lcom/oplus/camera/feature/filter/view/y0$b$a;

    iget v1, p0, Lcom/oplus/camera/feature/filter/view/y0$b$a;->a:F

    iget v3, p1, Lcom/oplus/camera/feature/filter/view/y0$b$a;->a:F

    invoke-static {v1, v3}, Ljava/lang/Float;->compare(FF)I

    move-result v1

    if-nez v1, :cond_49

    iget v1, p0, Lcom/oplus/camera/feature/filter/view/y0$b$a;->b:F

    iget v3, p1, Lcom/oplus/camera/feature/filter/view/y0$b$a;->b:F

    invoke-static {v1, v3}, Ljava/lang/Float;->compare(FF)I

    move-result v1

    if-nez v1, :cond_49

    iget v1, p0, Lcom/oplus/camera/feature/filter/view/y0$b$a;->c:F

    iget v3, p1, Lcom/oplus/camera/feature/filter/view/y0$b$a;->c:F

    invoke-static {v1, v3}, Ljava/lang/Float;->compare(FF)I

    move-result v1

    if-nez v1, :cond_49

    iget v1, p0, Lcom/oplus/camera/feature/filter/view/y0$b$a;->d:F

    iget v3, p1, Lcom/oplus/camera/feature/filter/view/y0$b$a;->d:F

    invoke-static {v1, v3}, Ljava/lang/Float;->compare(FF)I

    move-result v1

    if-nez v1, :cond_49

    iget v1, p0, Lcom/oplus/camera/feature/filter/view/y0$b$a;->e:F

    iget v3, p1, Lcom/oplus/camera/feature/filter/view/y0$b$a;->e:F

    invoke-static {v1, v3}, Ljava/lang/Float;->compare(FF)I

    move-result v1

    if-nez v1, :cond_49

    iget v1, p0, Lcom/oplus/camera/feature/filter/view/y0$b$a;->f:F

    iget v3, p1, Lcom/oplus/camera/feature/filter/view/y0$b$a;->f:F

    invoke-static {v1, v3}, Ljava/lang/Float;->compare(FF)I

    move-result v1

    if-nez v1, :cond_49

    return v0

    :cond_49
    return v2
.end method

.method public final hashCode()I
    .registers 3

    iget v0, p0, Lcom/oplus/camera/feature/filter/view/y0$b$a;->a:F

    invoke-static {v0}, Ljava/lang/Float;->floatToIntBits(F)I

    move-result v0

    mul-int/lit8 v0, v0, 0x1f

    iget v1, p0, Lcom/oplus/camera/feature/filter/view/y0$b$a;->b:F

    invoke-static {v1}, Ljava/lang/Float;->floatToIntBits(F)I

    move-result v1

    add-int/2addr v0, v1

    mul-int/lit8 v0, v0, 0x1f

    iget v1, p0, Lcom/oplus/camera/feature/filter/view/y0$b$a;->c:F

    invoke-static {v1}, Ljava/lang/Float;->floatToIntBits(F)I

    move-result v1

    add-int/2addr v0, v1

    mul-int/lit8 v0, v0, 0x1f

    iget v1, p0, Lcom/oplus/camera/feature/filter/view/y0$b$a;->d:F

    invoke-static {v1}, Ljava/lang/Float;->floatToIntBits(F)I

    move-result v1

    add-int/2addr v0, v1

    mul-int/lit8 v0, v0, 0x1f

    iget v1, p0, Lcom/oplus/camera/feature/filter/view/y0$b$a;->e:F

    invoke-static {v1}, Ljava/lang/Float;->floatToIntBits(F)I

    move-result v1

    add-int/2addr v0, v1

    mul-int/lit8 v0, v0, 0x1f

    iget v1, p0, Lcom/oplus/camera/feature/filter/view/y0$b$a;->f:F

    invoke-static {v1}, Ljava/lang/Float;->floatToIntBits(F)I

    move-result v1

    add-int/2addr v0, v1

    return v0
.end method

.method public final toString()Ljava/lang/String;
    .registers 3

    new-instance v0, Ljava/lang/StringBuilder;

    const-string v1, "a["

    invoke-direct {v0, v1}, Ljava/lang/StringBuilder;-><init>(Ljava/lang/String;)V

    iget v1, p0, Lcom/oplus/camera/feature/filter/view/y0$b$a;->a:F

    invoke-virtual {v0, v1}, Ljava/lang/StringBuilder;->append(F)Ljava/lang/StringBuilder;

    const-string v1, ","

    invoke-virtual {v0, v1}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    iget v1, p0, Lcom/oplus/camera/feature/filter/view/y0$b$a;->b:F

    invoke-virtual {v0, v1}, Ljava/lang/StringBuilder;->append(F)Ljava/lang/StringBuilder;

    const-string v1, ","

    invoke-virtual {v0, v1}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    iget v1, p0, Lcom/oplus/camera/feature/filter/view/y0$b$a;->c:F

    invoke-virtual {v0, v1}, Ljava/lang/StringBuilder;->append(F)Ljava/lang/StringBuilder;

    const-string v1, ","

    invoke-virtual {v0, v1}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    iget v1, p0, Lcom/oplus/camera/feature/filter/view/y0$b$a;->d:F

    invoke-virtual {v0, v1}, Ljava/lang/StringBuilder;->append(F)Ljava/lang/StringBuilder;

    const-string v1, ","

    invoke-virtual {v0, v1}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    iget v1, p0, Lcom/oplus/camera/feature/filter/view/y0$b$a;->e:F

    invoke-virtual {v0, v1}, Ljava/lang/StringBuilder;->append(F)Ljava/lang/StringBuilder;

    const-string v1, ","

    invoke-virtual {v0, v1}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    iget v1, p0, Lcom/oplus/camera/feature/filter/view/y0$b$a;->f:F

    invoke-virtual {v0, v1}, Ljava/lang/StringBuilder;->append(F)Ljava/lang/StringBuilder;

    const-string v1, "]"

    invoke-virtual {v0, v1}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    invoke-virtual {v0}, Ljava/lang/StringBuilder;->toString()Ljava/lang/String;

    move-result-object v0

    return-object v0
.end method
"""
    y0ba.write_text(y0ba_fixed, encoding="utf-8")
    print("  [OK] Replaced invoke-custom record methods in classes4/y0$b$a.smali (fixes EffectStyleManager VerifyError)")

    # 4g. v9.6 Sprint 3: Silence per-frame OplusCaptureResult==null warning spam for com.oplus.preview.skip.draw.frame (60fps CPU savings)
    omle = apk_dir / "classes7/om/l$e.smali"
    omletxt = omle.read_text(encoding="utf-8")
    old_omle = "    sget-object v10, Lcb/q;->v1:Landroid/hardware/camera2/CaptureResult$Key;"
    new_omle = "    if-eqz v4, :cond_2af\n\n    sget-object v10, Lcb/q;->v1:Landroid/hardware/camera2/CaptureResult$Key;"
    assert omletxt.count(old_omle) == 1, f"classes7/om/l$e.smali skip.draw.frame anchor count={omletxt.count(old_omle)}"
    omle.write_text(omletxt.replace(old_omle, new_omle, 1), encoding="utf-8")
    print("  [OK] Added OplusCaptureResult null-guard in classes7/om/l$e.smali (zero per-frame skip.draw.frame spam)")

    # 4h. v9.6 Sprint 3: Re-enable top setting bar items (Flash, Dual Style, Global EV, 6-dot submenu) after capture (Hal_captureFail without APS)
    bm_fh = apk_dir / "classes7/com/oplus/camera/module/BaseMode.smali"
    bm_fhtxt = bm_fh.read_text(encoding="utf-8")
    old_fh = """.method public fh(ZZJZ)V
    .registers 6

    .line 1
    iget-object p0, p0, Lcom/oplus/camera/module/BaseMode;->m:Ljava/lang/String;

    .line 2
    .line 3
    const-string p1, "CameraTest Shutter clickable Restart\""""
    new_fh = """.method public fh(ZZJZ)V
    .registers 6

    invoke-static {p0}, Lcom/oplus/camera/configure/DadaCameraConfig;->reenableTopSettingBar(Ljava/lang/Object;)V

    .line 1
    iget-object p0, p0, Lcom/oplus/camera/module/BaseMode;->m:Ljava/lang/String;

    .line 2
    .line 3
    const-string p1, "CameraTest Shutter clickable Restart\""""
    assert bm_fhtxt.count(old_fh) == 1, f"BaseMode.fh anchor count={bm_fhtxt.count(old_fh)}"
    bm_fh.write_text(bm_fhtxt.replace(old_fh, new_fh, 1), encoding="utf-8")
    print("  [OK] Hooked DadaCameraConfig.reenableTopSettingBar into BaseMode.fh()")

    # 4i. v9.6 Sprint 3: Pure-GLES20 live 3D-LUT Filter carousel thumbnail atlas renderer (replaces APS-gated IpuFilterSdk.initThumb)
    ipu_f = apk_dir / "classes7/com/oplus/camera/filter/ipu/IpuFilterSdk.smali"
    iputxt = ipu_f.read_text(encoding="utf-8")

    old_init_thumb = """.method public initThumb(Landroid/content/Context;II)V
    .registers 4

    .line 1
    invoke-virtual {p1}, Landroid/content/Context;->getApplicationContext()Landroid/content/Context;

    .line 2
    .line 3
    .line 4
    move-result-object p2

    .line 5
    iput-object p2, p0, Lcom/oplus/camera/filter/ipu/IpuFilterSdk;->mContext:Landroid/content/Context;

    .line 6
    .line 7
    iget-object p2, p0, Lcom/oplus/camera/filter/ipu/IpuFilterSdk;->mFilterIpuAdapter:Lcom/oplus/camera/filter/ipuadapter/FilterIpuAdapter;

    .line 8
    .line 9
    invoke-virtual {p2, p1}, Lcom/oplus/camera/filter/ipuadapter/FilterIpuAdapter;->createFeature(Landroid/content/Context;)V

    .line 10
    .line 11
    .line 12
    iget-object p1, p0, Lcom/oplus/camera/filter/ipu/IpuFilterSdk;->mFilterIpuAdapter:Lcom/oplus/camera/filter/ipuadapter/FilterIpuAdapter;

    .line 13
    .line 14
    const/4 p2, 0x2

    .line 15
    invoke-virtual {p1, p2}, Lcom/oplus/camera/filter/ipuadapter/FilterIpuAdapter;->init(I)V

    .line 16
    .line 17
    .line 18
    iput p2, p0, Lcom/oplus/camera/filter/ipu/IpuFilterSdk;->mProcessType:I

    .line 19
    .line 20
    return-void"""
    new_init_thumb = """.method public initThumb(Landroid/content/Context;II)V
    .registers 4

    .line 1
    invoke-virtual {p1}, Landroid/content/Context;->getApplicationContext()Landroid/content/Context;

    .line 2
    .line 3
    .line 4
    move-result-object p2

    .line 5
    iput-object p2, p0, Lcom/oplus/camera/filter/ipu/IpuFilterSdk;->mContext:Landroid/content/Context;

    .line 6
    const/4 p2, 0x2

    .line 7
    iput p2, p0, Lcom/oplus/camera/filter/ipu/IpuFilterSdk;->mProcessType:I

    .line 8
    return-void"""
    assert iputxt.count(old_init_thumb) == 1, f"IpuFilterSdk.initThumb anchor count={iputxt.count(old_init_thumb)}"
    iputxt = iputxt.replace(old_init_thumb, new_init_thumb, 1)

    old_is_inited = """.method public isInited()Z
    .registers 2

    .line 1
    iget-object v0, p0, Lcom/oplus/camera/filter/ipu/IpuFilterSdk;->mFilterIpuAdapter:Lcom/oplus/camera/filter/ipuadapter/FilterIpuAdapter;

    .line 2
    .line 3
    iget p0, p0, Lcom/oplus/camera/filter/ipu/IpuFilterSdk;->mProcessType:I

    .line 4
    .line 5
    invoke-virtual {v0, p0}, Lcom/oplus/camera/filter/ipuadapter/FilterIpuAdapter;->isInited(I)Z"""
    new_is_inited = """.method public isInited()Z
    .registers 2

    iget v0, p0, Lcom/oplus/camera/filter/ipu/IpuFilterSdk;->mProcessType:I

    const/4 v1, 0x2

    if-ne v0, v1, :cond_dada_ipu_chk

    const/4 p0, 0x1

    return p0

    :cond_dada_ipu_chk
    .line 1
    iget-object v0, p0, Lcom/oplus/camera/filter/ipu/IpuFilterSdk;->mFilterIpuAdapter:Lcom/oplus/camera/filter/ipuadapter/FilterIpuAdapter;

    .line 2
    .line 3
    iget p0, p0, Lcom/oplus/camera/filter/ipu/IpuFilterSdk;->mProcessType:I

    .line 4
    .line 5
    invoke-virtual {v0, p0}, Lcom/oplus/camera/filter/ipuadapter/FilterIpuAdapter;->isInited(I)Z"""
    # Note: .registers 2 only has v0 and p0; bump to .registers 3 for v1!
    new_is_inited = new_is_inited.replace(".registers 2", ".registers 3", 1)
    assert iputxt.count(old_is_inited) == 1, f"IpuFilterSdk.isInited anchor count={iputxt.count(old_is_inited)}"
    iputxt = iputxt.replace(old_is_inited, new_is_inited, 1)

    old_draw_map = """    .line 1
    iget-object v0, p0, Lcom/oplus/camera/filter/ipu/IpuFilterSdk;->mFilterIpuAdapter:Lcom/oplus/camera/filter/ipuadapter/FilterIpuAdapter;

    .line 2
    .line 3
    iget-object v1, p0, Lcom/oplus/camera/filter/ipu/IpuFilterSdk;->mContext:Landroid/content/Context;

    .line 4
    .line 5
    invoke-virtual {v0, v1}, Lcom/oplus/camera/filter/ipuadapter/FilterIpuAdapter;->createFeature(Landroid/content/Context;)V

    .line 6
    .line 7
    .line 8
    iget-object v0, p0, Lcom/oplus/camera/filter/ipu/IpuFilterSdk;->mFilterIpuAdapter:Lcom/oplus/camera/filter/ipuadapter/FilterIpuAdapter;

    .line 9
    .line 10
    const/4 v1, 0x2

    .line 11
    invoke-virtual {v0, v1}, Lcom/oplus/camera/filter/ipuadapter/FilterIpuAdapter;->init(I)V

    .line 12
    .line 13
    .line 14
    iget-object v2, p0, Lcom/oplus/camera/filter/ipu/IpuFilterSdk;->mFilterIpuAdapter:Lcom/oplus/camera/filter/ipuadapter/FilterIpuAdapter;

    .line 15
    .line 16
    move-object v3, p1

    .line 17
    move v4, p2

    .line 18
    move v5, p3

    .line 19
    move v6, p4

    .line 20
    move v7, p5

    .line 21
    move v8, p6

    .line 22
    invoke-virtual/range {v2 .. v8}, Lcom/oplus/camera/filter/ipuadapter/FilterIpuAdapter;->drawFiltersFrame(Ljava/util/List;IIIFF)V

    .line 23
    .line 24
    .line 25
    return-void"""
    new_draw_map = """    .line 1
    iget-object p0, p0, Lcom/oplus/camera/filter/ipu/IpuFilterSdk;->mContext:Landroid/content/Context;

    invoke-static/range {p0 .. p6}, Lcom/oplus/camera/common/gl/DadaPreviewStyle;->drawFilterMenuThumbs(Landroid/content/Context;Ljava/util/List;IIIFF)V

    return-void"""
    assert iputxt.count(old_draw_map) == 1, f"IpuFilterSdk.drawFiltersFrameMap anchor count={iputxt.count(old_draw_map)}"
    iputxt = iputxt.replace(old_draw_map, new_draw_map, 1)

    ipu_f.write_text(iputxt, encoding="utf-8")
    print("  [OK] Hooked DadaPreviewStyle.drawFilterMenuThumbs into IpuFilterSdk (initThumb/isInited/drawFiltersFrameMap)")

    # 4j. v9.6 Sprint 3: Short-circuit APS-gated FilterTexturePreview.process() (cg/b.smali) & IpuFilterSdk.init(1)
    #     DadaPreviewStyle already applies all 157 3D LUTs directly in the main OES preview shader with zero extra FBO pass;
    #     skipping APS init(1) eliminates BaseProcessUnitSDK.init client-is-null & AbstractFilterSdk.setGrainAmount NPE crash!
    old_init_prev = """.method public init(Landroid/content/Context;IIZ)V
    .registers 5

    .line 1
    iput-object p1, p0, Lcom/oplus/camera/filter/ipu/IpuFilterSdk;->mContext:Landroid/content/Context;

    .line 2
    .line 3
    iput p2, p0, Lcom/oplus/camera/filter/ipu/IpuFilterSdk;->mWidth:I

    .line 4
    .line 5
    iput p3, p0, Lcom/oplus/camera/filter/ipu/IpuFilterSdk;->mHeight:I

    .line 6
    .line 7
    iget-object p2, p0, Lcom/oplus/camera/filter/ipu/IpuFilterSdk;->mFilterIpuAdapter:Lcom/oplus/camera/filter/ipuadapter/FilterIpuAdapter;

    .line 8
    .line 9
    invoke-virtual {p2, p1}, Lcom/oplus/camera/filter/ipuadapter/FilterIpuAdapter;->createFeature(Landroid/content/Context;)V

    .line 10
    .line 11
    .line 12
    iget-object p1, p0, Lcom/oplus/camera/filter/ipu/IpuFilterSdk;->mFilterIpuAdapter:Lcom/oplus/camera/filter/ipuadapter/FilterIpuAdapter;

    .line 13
    .line 14
    const/4 p2, 0x1

    .line 15
    invoke-virtual {p1, p2}, Lcom/oplus/camera/filter/ipuadapter/FilterIpuAdapter;->init(I)V

    .line 16
    .line 17
    .line 18
    iput p2, p0, Lcom/oplus/camera/filter/ipu/IpuFilterSdk;->mProcessType:I

    .line 19
    .line 20
    return-void"""
    new_init_prev = """.method public init(Landroid/content/Context;IIZ)V
    .registers 5

    .line 1
    iput-object p1, p0, Lcom/oplus/camera/filter/ipu/IpuFilterSdk;->mContext:Landroid/content/Context;

    iput p2, p0, Lcom/oplus/camera/filter/ipu/IpuFilterSdk;->mWidth:I

    iput p3, p0, Lcom/oplus/camera/filter/ipu/IpuFilterSdk;->mHeight:I

    const/4 p1, 0x1

    iput p1, p0, Lcom/oplus/camera/filter/ipu/IpuFilterSdk;->mProcessType:I

    return-void"""
    assert iputxt.count(old_init_prev) == 1, f"IpuFilterSdk.init anchor count={iputxt.count(old_init_prev)}"
    ipu_f.write_text(iputxt.replace(old_init_prev, new_init_prev, 1), encoding="utf-8")

    cgb = apk_dir / "classes4/cg/b.smali"
    cgbtxt = cgb.read_text(encoding="utf-8")
    old_cgb = """.method public final process(Lcom/oplus/camera/filter/texturepreview/FrameInfo;)Z
    .registers 40"""
    new_cgb = """.method public final process(Lcom/oplus/camera/filter/texturepreview/FrameInfo;)Z
    .registers 40

    const/4 v0, 0x0

    return v0"""
    assert cgbtxt.count(old_cgb) == 1, f"classes4/cg/b.smali process anchor count={cgbtxt.count(old_cgb)}"
    cgb.write_text(cgbtxt.replace(old_cgb, new_cgb, 1), encoding="utf-8")
    print("  [OK] Short-circuited APS FilterTexturePreview.process() (cg/b.smali) & IpuFilterSdk.init(1) (0 NPE)")

    # 4j. v9.6 Sprint 4: Inject always-ON "Viewfinder FPS" (30fps/60fps) Liquid Glass tile into swipe-up/6-dot drawer
    cmcb = apk_dir / "classes7/com/oplus/camera/ui/newsetting/container/CameraMenuContainerBottom.smali"
    cmcbtxt = cmcb.read_text(encoding="utf-8")
    old_cmcb = """    goto/16 :goto_15

    .line 730
    .line 731
    :cond_2da
    invoke-virtual/range {p0 .. p0}, Landroid/view/View;->requestLayout()V

    .line 732
    .line 733
    .line 734
    return-void"""
    new_cmcb = """    goto/16 :goto_15

    .line 730
    .line 731
    :cond_2da
    iget-object v0, v9, Lcom/oplus/camera/ui/newsetting/container/CameraMenuContainerBottom;->j:Landroid/widget/GridLayout;

    invoke-static {v9, v0}, Lcom/oplus/camera/common/gl/DadaPreviewStyle;->ensureViewfinderFpsTile(Landroid/view/View;Landroid/widget/GridLayout;)V

    invoke-virtual/range {p0 .. p0}, Landroid/view/View;->requestLayout()V

    .line 732
    .line 733
    .line 734
    return-void"""
    assert cmcbtxt.count(old_cmcb) == 1, f"CameraMenuContainerBottom.L0 :cond_2da anchor count={cmcbtxt.count(old_cmcb)}"
    cmcb.write_text(cmcbtxt.replace(old_cmcb, new_cmcb, 1), encoding="utf-8")
    print("  [OK] Hooked DadaPreviewStyle.ensureViewfinderFpsTile into CameraMenuContainerBottom.L0()")

    # 4j-2. v9.7 Sprint 4 Section 4: Fix Timer/submenu vanishing Row 0 & jumping highlight bug.
    # n1.smali captured pre-reorder row index `this.a` (0 for Timer before ensureViewfinderFpsTile moved it to Row 1),
    # causing f0(0) to hide Row 0 & expand submenu onto Row 0 while collapse Q() read live ID_TAG_ROW=1 leaving Row 0 invisible.
    n1_f = apk_dir / "classes7/com/oplus/camera/ui/newsetting/container/n1.smali"
    n1_txt = n1_f.read_text(encoding="utf-8")
    old_n1 = """    :cond_50
    iget v1, p0, Lcom/oplus/camera/ui/newsetting/container/n1;->a:I

    .line 82
    .line 83
    invoke-virtual {p1, v1, v0}, Lcom/oplus/camera/ui/newsetting/container/CameraMenuContainerBottom;->f0(IZ)V

    .line 84
    .line 85
    .line 86
    iget-object p0, p0, Lcom/oplus/camera/ui/newsetting/container/n1;->b:Lcq/a;"""
    new_n1 = """    :cond_50
    iget-object v1, p0, Lcom/oplus/camera/ui/newsetting/container/n1;->b:Lcq/a;

    iget-object v1, v1, Lcq/a;->C:Landroid/widget/LinearLayout;

    invoke-static {v1}, Lcom/oplus/camera/ui/newsetting/container/CameraMenuContainerBottom;->Y(Landroid/view/View;)I

    move-result v1

    if-gez v1, :cond_dada_row

    iget v1, p0, Lcom/oplus/camera/ui/newsetting/container/n1;->a:I

    :cond_dada_row
    .line 82
    .line 83
    invoke-virtual {p1, v1, v0}, Lcom/oplus/camera/ui/newsetting/container/CameraMenuContainerBottom;->f0(IZ)V

    .line 84
    .line 85
    .line 86
    iget-object p0, p0, Lcom/oplus/camera/ui/newsetting/container/n1;->b:Lcq/a;"""
    assert n1_txt.count(old_n1) == 1, f"n1.smali :cond_50 anchor count={n1_txt.count(old_n1)}"
    n1_f.write_text(n1_txt.replace(old_n1, new_n1, 1), encoding="utf-8")

    # Compensate expanded submenu Y for DadaDrawerScrollView scroll offset in scrolled Master mode
    h_f = apk_dir / "classes7/com/oplus/camera/ui/newsetting/container/h.smali"
    h_txt = h_f.read_text(encoding="utf-8")
    old_h = """    add-int v7, v3, v8

    int-to-float v2, v6

    .line 27
    invoke-virtual {p0, v2}, Landroid/view/View;->setTranslationX(F)V

    int-to-float v2, v7

    .line 28
    invoke-virtual {p0, v2}, Landroid/view/View;->setY(F)V"""
    new_h = """    add-int v7, v3, v8

    invoke-static {v1, v7}, Lcom/oplus/camera/common/gl/DadaPreviewStyle;->adjustExpandedMenuY(Landroid/view/View;I)I

    move-result v7

    int-to-float v2, v6

    .line 27
    invoke-virtual {p0, v2}, Landroid/view/View;->setTranslationX(F)V

    int-to-float v2, v7

    .line 28
    invoke-virtual {p0, v2}, Landroid/view/View;->setY(F)V"""
    assert h_txt.count(old_h) == 1, f"h.smali setY anchor count={h_txt.count(old_h)}"
    h_f.write_text(h_txt.replace(old_h, new_h, 1), encoding="utf-8")
    print("  [OK] Fixed n1.smali dynamic post-reorder row index & h.smali scrolled submenu Y (Sprint 4 Section 4)")

    # 4k. v9.6 Sprint 5 Pass 2: Hook HardwareBuffer + SurfaceTexture frame timestamp (Lmn/f1;->R:J)
    # for exact nanosecond SENSOR_TIMESTAMP-synced zoom across Photo (30/60fps) & Video!
    mnf1 = apk_dir / "classes7/mn/f1.smali"
    mnf1_txt = mnf1.read_text(encoding="utf-8")
    old_mn1 = """.method public final getTransformMatrix([F)V
    .registers 5

    .line 1
    iget-object v0, p0, Lmn/f1;->H0:Landroid/graphics/SurfaceTexture;

    .line 2
    .line 3
    if-eqz v0, :cond_8

    .line 4
    .line 5
    invoke-virtual {v0, p1}, Landroid/graphics/SurfaceTexture;->getTransformMatrix([F)V"""
    new_mn1 = """.method public final getTransformMatrix([F)V
    .registers 5

    iget-wide v0, p0, Lmn/f1;->R:J

    invoke-static {v0, v1}, Lcom/oplus/camera/common/gl/DadaPreviewStyle;->onFrameTimestamp(J)V

    .line 1
    iget-object v0, p0, Lmn/f1;->H0:Landroid/graphics/SurfaceTexture;

    .line 2
    .line 3
    if-eqz v0, :cond_8

    invoke-static {v0}, Lcom/oplus/camera/common/gl/DadaPreviewStyle;->onSurfaceTextureBound(Landroid/graphics/SurfaceTexture;)V

    .line 4
    .line 5
    invoke-virtual {v0, p1}, Landroid/graphics/SurfaceTexture;->getTransformMatrix([F)V"""
    assert mnf1_txt.count(old_mn1) == 1, f"mn/f1.smali getTransformMatrix #1 anchor count={mnf1_txt.count(old_mn1)}"
    mnf1_txt = mnf1_txt.replace(old_mn1, new_mn1, 1)

    old_mn2 = """    .line 30
    .line 31
    .line 32
    iget-object v0, p0, Lmn/f1;->H0:Landroid/graphics/SurfaceTexture;

    .line 33
    .line 34
    iget-object v1, p0, Lmn/f1;->Z:[F

    .line 35
    .line 36
    invoke-virtual {v0, v1}, Landroid/graphics/SurfaceTexture;->getTransformMatrix([F)V"""
    new_mn2 = """    .line 30
    .line 31
    .line 32
    iget-object v0, p0, Lmn/f1;->H0:Landroid/graphics/SurfaceTexture;

    invoke-static {v0}, Lcom/oplus/camera/common/gl/DadaPreviewStyle;->onSurfaceTextureBound(Landroid/graphics/SurfaceTexture;)V

    .line 33
    .line 34
    iget-object v1, p0, Lmn/f1;->Z:[F

    .line 35
    .line 36
    invoke-virtual {v0, v1}, Landroid/graphics/SurfaceTexture;->getTransformMatrix([F)V"""
    assert mnf1_txt.count(old_mn2) == 1, f"mn/f1.smali getTransformMatrix #2 anchor count={mnf1_txt.count(old_mn2)}"
    mnf1_txt = mnf1_txt.replace(old_mn2, new_mn2, 1)

    old_mn3 = """    iget-wide v3, v1, Lmn/f1;->R:J

    .line 75
    iput-wide v3, v2, Lcom/oplus/camera/common/gl/c;->i:J"""
    new_mn3 = """    iget-wide v3, v1, Lmn/f1;->R:J

    invoke-static {v3, v4}, Lcom/oplus/camera/common/gl/DadaPreviewStyle;->onFrameTimestamp(J)V

    .line 75
    iput-wide v3, v2, Lcom/oplus/camera/common/gl/c;->i:J"""
    assert mnf1_txt.count(old_mn3) == 1, f"mn/f1.smali drawNormalPreview R:J anchor count={mnf1_txt.count(old_mn3)}"
    mnf1_txt = mnf1_txt.replace(old_mn3, new_mn3, 1)

    old_mn4 = """    :goto_98
    iput-wide v2, v7, Lmn/f1;->R:J

    .line 154
    .line 155
    invoke-virtual {v7, v0, v1}, Lmn/f1;->e(Lcom/oplus/camera/common/gl/j;Lcom/oplus/camera/common/gl/t0;)V"""
    new_mn4 = """    :goto_98
    iput-wide v2, v7, Lmn/f1;->R:J

    invoke-static {v2, v3}, Lcom/oplus/camera/common/gl/DadaPreviewStyle;->onFrameTimestamp(J)V

    .line 154
    .line 155
    invoke-virtual {v7, v0, v1}, Lmn/f1;->e(Lcom/oplus/camera/common/gl/j;Lcom/oplus/camera/common/gl/t0;)V"""
    assert mnf1_txt.count(old_mn4) == 1, f"mn/f1.smali s2dLatency R:J anchor count={mnf1_txt.count(old_mn4)}"
    mnf1_txt = mnf1_txt.replace(old_mn4, new_mn4, 1)

    old_mn5 = """    .line 64
    iput-wide v5, v0, Lmn/f1;->R:J

    .line 65
    .line 66
    goto :goto_4d"""
    new_mn5 = """    .line 64
    iput-wide v5, v0, Lmn/f1;->R:J

    invoke-static {v5, v6}, Lcom/oplus/camera/common/gl/DadaPreviewStyle;->onFrameTimestamp(J)V

    .line 65
    .line 66
    goto :goto_4d"""
    assert mnf1_txt.count(old_mn5) == 1, f"mn/f1.smali prepareNextTexture R:J anchor count={mnf1_txt.count(old_mn5)}"
    mnf1_txt = mnf1_txt.replace(old_mn5, new_mn5, 1)

    mnf1.write_text(mnf1_txt, encoding="utf-8")
    print("  [OK] Hooked DadaPreviewStyle.onFrameTimestamp(J) on Lmn/f1;->R:J (HardwareBuffer + SurfaceTexture exact SENSOR_TIMESTAMP sync)")

    # 4l. v9.6 Sprint 5: Fix "0 mm" / blank focal-length pill via exact Xiaomi 15 Leica focal mapping in ll/h.b(F)F
    llh = apk_dir / "classes7/ll/h.smali"
    llh_txt = llh.read_text(encoding="utf-8")
    old_llh = """.method public final b(F)F
    .registers 18

    .line 1
    move-object/from16 v0, p0"""
    new_llh = """.method public final b(F)F
    .registers 18

    invoke-static/range {p1 .. p1}, Lcom/oplus/camera/common/gl/DadaPreviewStyle;->mapZoomToFocalMm(F)F

    move-result v0

    return v0

    .line 1
    move-object/from16 v0, p0"""
    assert llh_txt.count(old_llh) == 1, f"ll/h.smali b(F)F anchor count={llh_txt.count(old_llh)}"
    llh.write_text(llh_txt.replace(old_llh, new_llh, 1), encoding="utf-8")
    print("  [OK] Hooked DadaPreviewStyle.mapZoomToFocalMm into ZoomStreetFocalLengthUnit (ll/h.b -> 14/23/46/60mm, 0mm eliminated)")

    # 4m. v9.7 Sprint 2 (Section 3): Bypass BaseMode CF_AF_STATE_CHECK capture refusal when shaking/handheld!
    bm_f = apk_dir / "classes7/com/oplus/camera/module/BaseMode.smali"
    bm_txt = bm_f.read_text(encoding="utf-8")
    old_af_gate = """    if-eqz v2, :cond_77

    .line 101
    .line 102
    iget-object v0, p0, Lcom/oplus/camera/module/BaseMode;->m:Ljava/lang/String;

    .line 103
    .line 104
    const-string v1, "capture, checkStateBeforeCapture true, so return\""""
    new_af_gate = """    const/4 v2, 0x0

    if-eqz v2, :cond_77

    .line 101
    .line 102
    iget-object v0, p0, Lcom/oplus/camera/module/BaseMode;->m:Ljava/lang/String;

    .line 103
    .line 104
    const-string v1, "capture, checkStateBeforeCapture true, so return\""""
    assert bm_txt.count(old_af_gate) == 1, f"BaseMode CF_AF_STATE_CHECK anchor count={bm_txt.count(old_af_gate)}"
    bm_txt = bm_txt.replace(old_af_gate, new_af_gate, 1)

    # 4n. v9.7 Sprint 5 (Section 1C): Eliminate ALL remaining shaky-hand shutter refusals (especially 1x):
    #     (a) BaseMode.jc(ZZ)Z (CF_WAIT_FALLBACK) -> never refuse capture while handheld motion shifts fallback state
    old_fb_gate = """.method public final jc(ZZ)Z
    .registers 9

    .line 1
    invoke-virtual {p0}, Lcom/oplus/camera/module/BaseMode;->kc()Z"""
    new_fb_gate = """.method public final jc(ZZ)Z
    .registers 9

    const/4 v0, 0x1

    return v0

    .line 1
    invoke-virtual {p0}, Lcom/oplus/camera/module/BaseMode;->kc()Z"""
    assert bm_txt.count(old_fb_gate) == 1, f"BaseMode.jc CF_WAIT_FALLBACK anchor count={bm_txt.count(old_fb_gate)}"
    bm_txt = bm_txt.replace(old_fb_gate, new_fb_gate, 1)
    bm_f.write_text(bm_txt, encoding="utf-8")

    #     (b) FocusExposurePresenter.L1() ("onCheckForCapture, wait for AF") -> never block 1x capture while AF is hunting!
    hgi_f = apk_dir / "classes4/hg/i0.smali"
    hgi_txt = hgi_f.read_text(encoding="utf-8")
    old_hgi_l1 = """.method public final L1(Lcom/oplus/camera/protocal/event/message/deviceProtocol/deviceControlRequest/EventMessageCaptureRequestStage;)Z
    .registers 2

    .line 1
    invoke-virtual {p0}, Lhg/i0;->O2()Lhg/b2;"""
    new_hgi_l1 = """.method public final L1(Lcom/oplus/camera/protocal/event/message/deviceProtocol/deviceControlRequest/EventMessageCaptureRequestStage;)Z
    .registers 2

    const/4 p0, 0x1

    return p0

    .line 1
    invoke-virtual {p0}, Lhg/i0;->O2()Lhg/b2;"""
    assert hgi_txt.count(old_hgi_l1) == 1, f"hg/i0.L1 onCheckForCapture anchor count={hgi_txt.count(old_hgi_l1)}"
    hgi_f.write_text(hgi_txt.replace(old_hgi_l1, new_hgi_l1, 1), encoding="utf-8")
    print("  [OK] Bypassed BaseMode CF_AF_STATE_CHECK + CF_WAIT_FALLBACK + FocusExposurePresenter wait-for-AF (0 shaky-hand shutter drops!)")

    # 4o. v9.9 Sprint 19 Section 5: Rootless native Photo-mode smooth zoom handoff (credit: @naten_e_mire)
    zoom_ui_dir = apk_dir / "classes7/com/oplus/camera/feature/zoom/ui"
    for old_sz in zoom_ui_dir.glob("DadaSmoothZoom*.smali"):
        old_sz.unlink()
    compile_java_to_smali(WORK / "src/DadaSmoothZoom.java", apk_dir / "classes7", "smoothzoom")

    # Hook ZoomUIManager (m2.a0(FZ)Z -> DadaSmoothZoom.interceptZoomClick with a0_orig fallback)
    m2_f = zoom_ui_dir / "m2.smali"
    m2_txt = m2_f.read_text(encoding="utf-8")
    old_m2_a0 = ".method public final a0(FZ)Z\n    .registers 13\n"
    new_m2_a0 = """.method public final a0(FZ)Z
    .registers 4

    invoke-static {p0, p1, p2}, Lcom/oplus/camera/feature/zoom/ui/DadaSmoothZoom;->interceptZoomClick(Ljava/lang/Object;FZ)Z

    move-result v0

    if-eqz v0, :cond_dada_sz_orig

    return v0

    :cond_dada_sz_orig
    invoke-direct {p0, p1, p2}, Lcom/oplus/camera/feature/zoom/ui/m2;->a0_orig(FZ)Z

    move-result v0

    return v0
.end method

.method private final a0_orig(FZ)Z
    .registers 13
"""
    assert m2_txt.count(old_m2_a0) == 1, f"m2.smali a0(FZ)Z anchor count={m2_txt.count(old_m2_a0)}"
    m2_f.write_text(m2_txt.replace(old_m2_a0, new_m2_a0, 1), encoding="utf-8")

    # Hook ZoomAnimatorUtil (w.a(FFZZ)V): bump .registers 10->12 to preserve target(p1->v5) & start(p2->v6)
    # across the w.c==null branch (which clobbers p1/p2), then invoke DadaSmoothZoom.prepareAnimUtil before w.c.start()!
    w_f = zoom_ui_dir / "w.smali"
    w_txt = w_f.read_text(encoding="utf-8")
    old_w_hdr = ".method public final a(FFZZ)V\n    .registers 10\n"
    new_w_hdr = """.method public final a(FFZZ)V
    .registers 12

    move v5, p1

    move v6, p2
"""
    assert w_txt.count(old_w_hdr) == 1, f"w.smali a(FFZZ)V header anchor count={w_txt.count(old_w_hdr)}"
    w_txt = w_txt.replace(old_w_hdr, new_w_hdr, 1)

    old_w_start = """    :goto_1b8
    if-eqz v2, :cond_1bf

    .line 442
    .line 443
    iget-object p0, p0, Lcom/oplus/camera/feature/zoom/ui/w;->c:Landroid/animation/ValueAnimator;

    .line 444
    .line 445
    invoke-virtual {p0}, Landroid/animation/ValueAnimator;->start()V"""
    new_w_start = """    :goto_1b8
    if-eqz v2, :cond_1bf

    invoke-static {p0, v6, v5}, Lcom/oplus/camera/feature/zoom/ui/DadaSmoothZoom;->prepareAnimUtil(Ljava/lang/Object;FF)V

    .line 442
    .line 443
    iget-object p0, p0, Lcom/oplus/camera/feature/zoom/ui/w;->c:Landroid/animation/ValueAnimator;

    .line 444
    .line 445
    invoke-virtual {p0}, Landroid/animation/ValueAnimator;->start()V"""
    assert w_txt.count(old_w_start) == 1, f"w.smali :goto_1b8 start anchor count={w_txt.count(old_w_start)}"
    w_txt = w_txt.replace(old_w_start, new_w_start, 1)
    w_f.write_text(w_txt, encoding="utf-8")
    print("  [OK] Compiled DadaSmoothZoom & hooked m2.a0 + w.a (OFlow Photo-mode smooth zoom, credit: @naten_e_mire)")

    # 4p. v9.9 Sprint 19 Section 6: Keep rear Video (720p/1080p/4K <=60fps) in unified Camera 0 SAT mode
    # so ZoomUIManager.C0() preserves mCameraMinZoomValue=0.6f and never locks out 0.6x during recording!
    moda = apk_dir / "classes7/com/oplus/camera/module/a.smali"
    moda_txt = moda.read_text(encoding="utf-8")
    pat_moda = re.compile(
        r'(iput-boolean v9, v1, Ldb/c;->y0:Z' + ws_ln + r':cond_4a6' + ws_ln + r')(return-object v1)',
        re.S,
    )
    moda_txt, n_moda = pat_moda.subn(
        r'\1invoke-static {v1}, Lcom/oplus/camera/configure/DadaCameraConfig;->fixVideoSatZoomConfig(Ljava/lang/Object;)V\n\n    \2',
        moda_txt,
        count=1,
    )
    assert n_moda == 1, f"module/a.smali E7() :cond_4a6 anchor count={n_moda}"
    moda.write_text(moda_txt, encoding="utf-8")
    print("  [OK] Hooked DadaCameraConfig.fixVideoSatZoomConfig into classes7/com/oplus/camera/module/a.smali E7() (1080p60 0.6x SAT)")

    # 4q. v9.9 Sprint 20 Section 7: "Custom device names" dynamic watermark setting
    #     1) Hook MarketNameInfo (classes7/dt/d.smali a/b/c/d/e) -> DadaCustomDeviceName.resolveMarketName()
    dtd_f = apk_dir / "classes7/dt/d.smali"
    dtd_txt = dtd_f.read_text(encoding="utf-8")
    dtd_txt, n_dtd_p0 = re.subn(
        r'(    return-object p0)',
        r'    invoke-static {p0}, Lcom/oplus/camera/util/DadaCustomDeviceName;->resolveMarketName(Ljava/lang/String;)Ljava/lang/String;\n\n    move-result-object p0\n\n\1',
        dtd_txt,
    )
    dtd_txt, n_dtd_v0 = re.subn(
        r'(    return-object v0)',
        r'    invoke-static {v0}, Lcom/oplus/camera/util/DadaCustomDeviceName;->resolveMarketName(Ljava/lang/String;)Ljava/lang/String;\n\n    move-result-object v0\n\n\1',
        dtd_txt,
    )
    assert n_dtd_p0 >= 1 and n_dtd_v0 >= 6, f"classes7/dt/d.smali return-object counts unexpected: p0={n_dtd_p0}, v0={n_dtd_v0}"
    dtd_f.write_text(dtd_txt, encoding="utf-8")

    #     2) Hook WatermarkProcessParameter.covertToWatermarkYuvInfo -> DadaCustomDeviceName.applyToYuvInfo(v0)
    wpp_f = apk_dir / "classes7/com/oplus/ocs/camera/ipuapi/process/watermark/entity/WatermarkProcessParameter.smali"
    wpp_txt = wpp_f.read_text(encoding="utf-8")
    old_wpp_b = "    iput-object v1, v0, Lzs/g;->B:Ljava/lang/String;\n"
    new_wpp_b = (
        "    iput-object v1, v0, Lzs/g;->B:Ljava/lang/String;\n\n"
        "    invoke-static {v0}, Lcom/oplus/camera/util/DadaCustomDeviceName;->applyToYuvInfo(Ljava/lang/Object;)V\n"
    )
    assert wpp_txt.count(old_wpp_b) == 1, f"WatermarkProcessParameter Lzs/g;->B anchor count={wpp_txt.count(old_wpp_b)}"
    wpp_f.write_text(wpp_txt.replace(old_wpp_b, new_wpp_b, 1), encoding="utf-8")

    #     3) Protect "pref_dada_custom_device_name" from CameraSettingActivityFragment.Y() key-whitelist removal
    #        AND inject directly above M1 ("pref_about_key") inside K1 (same grouped card) right after Y(K1) + M1 init!
    csaf_f = apk_dir / "classes7/com/oplus/camera/setting/CameraSettingActivityFragment.smali"
    csaf_txt = csaf_f.read_text(encoding="utf-8")
    ws_ln_csaf = r"(?:\s*\.line \d+\s*|\s*)*"
    pat_csaf_y = re.compile(
        r'(invoke-static \{v2\}, Lcom/oplus/camera/common/config/CameraSettingsConfig;->getSupportSettingMenuKey\(Ljava/lang/String;\)Z'
        + ws_ln_csaf + r'move-result v2'
        + ws_ln_csaf + r'if-nez v2, :cond_1e)',
        re.S,
    )
    csaf_txt, n_csaf_y = pat_csaf_y.subn(
        r'invoke-static {v2}, Lcom/oplus/camera/util/DadaCustomDeviceName;->isProtectedSettingKey(Ljava/lang/String;)Z\n\n'
        r'    move-result v3\n\n'
        r'    if-nez v3, :cond_1e\n\n'
        r'\1',
        csaf_txt,
        count=1,
    )
    assert n_csaf_y == 1, f"CameraSettingActivityFragment.Y() whitelist anchor count={n_csaf_y}"
    # Bump .registers 4 -> 5 in Y(COUIPreferenceCategory)V since we used v3 (p0 is last reg)
    old_y_hdr = ".method public static Y(Lcom/coui/appcompat/preference/COUIPreferenceCategory;)V\n    .registers 4\n"
    new_y_hdr = ".method public static Y(Lcom/coui/appcompat/preference/COUIPreferenceCategory;)V\n    .registers 5\n"
    assert csaf_txt.count(old_y_hdr) == 1, f"CameraSettingActivityFragment.Y() header count={csaf_txt.count(old_y_hdr)}"
    csaf_txt = csaf_txt.replace(old_y_hdr, new_y_hdr, 1)

    pat_csaf_m1 = re.compile(
        r'(iget-object v8, v0, Lcom/oplus/camera/setting/CameraSettingActivityFragment;->M1:Lcom/coui/appcompat/preference/COUIJumpPreference;'
        + ws_ln_csaf + r'if-eqz v8, :cond_707'
        + ws_ln_csaf + r'new-instance v12, Lcom/oplus/camera/setting/w0;'
        + ws_ln_csaf + r'invoke-direct \{v12, v0, v2\}, Lcom/oplus/camera/setting/w0;-><init>\(Lcom/oplus/camera/setting/CameraSettingActivityFragment;I\)V'
        + ws_ln_csaf + r'iput-object v12, v8, Landroidx/preference/Preference;->f:Landroidx/preference/Preference\$d;)',
        re.S,
    )
    csaf_txt, n_csaf_m1 = pat_csaf_m1.subn(
        r'\1\n\n    invoke-static {v0, v8}, Lcom/oplus/camera/util/DadaCustomDeviceName;->injectSettingsRow(Ljava/lang/Object;Ljava/lang/Object;)V',
        csaf_txt,
        count=1,
    )
    assert n_csaf_m1 == 1, f"CameraSettingActivityFragment M1 anchor count={n_csaf_m1}"
    csaf_f.write_text(csaf_txt, encoding="utf-8")
    print(f"  [OK] Hooked DadaCustomDeviceName (dt/d p0={n_dtd_p0} v0={n_dtd_v0}, WPP.covertToWatermarkYuvInfo, CSAF.Y + M1)")

    # 5. Reassemble classes.dex, classes2.dex, classes3.dex, classes4.dex, classes7.dex and repack OplusCamera.apk
    for dex in ("classes", "classes2", "classes3", "classes4", "classes7"):
        run([SMALI, "a", "--api", "35", apk_dir / dex, "-o", apk_dir / f"{dex}.dex"])

    repack = apk_dir / "OplusCamera_repack.apk"
    shutil.copyfile(WORK / "live/OplusCamera.apk", repack)
    # Strip old signature files before zipalign+apksigner, preserving all non-sig META-INF/*
    # Attenuate all 11 shutter OGG assets cleanly to 70% amplitude (-3.1 dB, volume=0.7)
    shutter_oggs = {
        "res/0pb.ogg", "res/f00.ogg", "res/kEx.ogg", "res/uxw.ogg",
        "res/xuw.ogg", "res/FPo.ogg", "res/93b.ogg", "res/upT.ogg",
        "res/_4N.ogg", "res/7UM.ogg", "res/QaF.ogg",
    }
    attenuated_oggs: dict[str, bytes] = {}
    ogg_work = apk_dir / "shutter_ogg_70"
    if ogg_work.exists():
        shutil.rmtree(ogg_work)
    ogg_work.mkdir(parents=True)
    with zipfile.ZipFile(WORK / "live/OplusCamera.apk", "r") as zin_ogg:
        for fn in sorted(shutter_oggs):
            if fn not in zin_ogg.namelist():
                continue
            src_p = ogg_work / ("in_" + fn.replace("/", "_"))
            dst_p = ogg_work / ("out_" + fn.replace("/", "_"))
            src_p.write_bytes(zin_ogg.read(fn))
            info = subprocess.run(
                ["ffprobe", "-v", "error", "-select_streams", "a:0",
                 "-show_entries", "stream=sample_rate,channels,bit_rate",
                 "-of", "csv=p=0", str(src_p)],
                capture_output=True, text=True, check=True,
            ).stdout.strip().split(",")
            sr = info[0] if len(info) > 0 and info[0].isdigit() else "48000"
            ch = info[1] if len(info) > 1 and info[1].isdigit() else "1"
            br = info[2] if len(info) > 2 and info[2].isdigit() else "128000"
            subprocess.run(
                ["ffmpeg", "-y", "-v", "error", "-i", str(src_p),
                 "-af", "volume=0.7", "-c:a", "libvorbis", "-ar", sr, "-ac", ch, "-b:a", br,
                 str(dst_p)],
                check=True,
            )
            attenuated_oggs[fn] = dst_p.read_bytes()
    print(f"  [OK] Attenuated {len(attenuated_oggs)} shutter OGG assets to 70% (-3.1 dB)")

    lut_src = PROJECT / "tmp/v96/pmx_luts"
    if not lut_src.is_dir():
        lut_src = WORK / "dada_luts"
    with zipfile.ZipFile(WORK / "live/OplusCamera.apk", "r") as zin, \
         zipfile.ZipFile(repack, "w", compression=zipfile.ZIP_DEFLATED) as zout:
        replace_dex = {f"{d}.dex": (apk_dir / f"{d}.dex").read_bytes() for d in ("classes", "classes2", "classes3", "classes4", "classes7")}
        for info in zin.infolist():
            fn = info.filename
            if fn.startswith("META-INF/") and (fn.endswith(".SF") or fn.endswith(".RSA") or fn.endswith(".DSA") or fn.endswith(".EC") or fn == "META-INF/MANIFEST.MF"):
                continue
            if fn.startswith("assets/dada_luts/") or fn.startswith("assets/dada_ncnn/") or fn.startswith("assets/dada_miku/"):
                continue
            if fn in ("lib/arm64-v8a/libdada_isp.so", "lib/arm64-v8a/libdada_ncnn.so"):
                continue
            if fn in replace_dex:
                zi = zipfile.ZipInfo(fn, date_time=(2009, 1, 1, 0, 0, 0))
                zi.compress_type = zipfile.ZIP_STORED
                zout.writestr(zi, replace_dex[fn])
            elif fn in attenuated_oggs:
                zi = zipfile.ZipInfo(fn, date_time=(2009, 1, 1, 0, 0, 0))
                zi.compress_type = zipfile.ZIP_STORED
                zout.writestr(zi, attenuated_oggs[fn])
            else:
                zi = zipfile.ZipInfo(fn, date_time=info.date_time)
                zi.compress_type = info.compress_type
                zi.external_attr = info.external_attr
                zout.writestr(zi, zin.read(fn))
        for so_name in ("libdada_isp.so", "libdada_ncnn.so"):
            native_so = WORK / "native" / so_name
            assert native_so.is_file(), f"Missing compiled native library: {native_so}"
            zi_so = zipfile.ZipInfo(f"lib/arm64-v8a/{so_name}", date_time=(2009, 1, 1, 0, 0, 0))
            zi_so.compress_type = zipfile.ZIP_STORED
            zout.writestr(zi_so, native_so.read_bytes())
            print(f"  [OK] Bundled uncompressed lib/arm64-v8a/{so_name} ({native_so.stat().st_size:,} B)")
        ncnn_dir = WORK / "dada_ncnn"
        ncnn_added = 0
        if ncnn_dir.is_dir():
            for mp in sorted(ncnn_dir.iterdir()):
                if mp.is_file() and (mp.name.endswith(".param") or mp.name.endswith(".bin")):
                    zi = zipfile.ZipInfo(f"assets/dada_ncnn/{mp.name}", date_time=(2009, 1, 1, 0, 0, 0))
                    zi.compress_type = zipfile.ZIP_STORED
                    zout.writestr(zi, mp.read_bytes())
                    ncnn_added += 1
        print(f"  [OK] Bundled {ncnn_added} uncompressed ncnn Vulkan AI model files into assets/dada_ncnn/")
        lut_added = 0
        if lut_src.is_dir():
            for lp in sorted(lut_src.iterdir()):
                if lp.is_file() and lp.stat().st_size in (16384, 131072):
                    zi = zipfile.ZipInfo(f"assets/dada_luts/{lp.name}", date_time=(2009, 1, 1, 0, 0, 0))
                    zi.compress_type = zipfile.ZIP_DEFLATED
                    zout.writestr(zi, lp.read_bytes())
                    lut_added += 1
        print(f"  [OK] Bundled {lut_added} authentic 3D LUT binaries into assets/dada_luts/")
        miku_added = 0
        for mp in sorted((WORK / "dada_miku").iterdir()):
            if mp.is_file():
                zi = zipfile.ZipInfo(f"assets/dada_miku/{mp.name}", date_time=(2009, 1, 1, 0, 0, 0))
                zi.compress_type = zipfile.ZIP_STORED   # openFd() needs STORED (arsc + mp3)
                zout.writestr(zi, mp.read_bytes())
                miku_added += 1
        assert miku_added == 3, f"dada_miku assets: {miku_added}"
        print(f"  [OK] Bundled {miku_added} uncompressed Miku theme assets into assets/dada_miku/")

    aligned = apk_dir / "OplusCamera_aligned.apk"
    out_apk = OUT / "OplusCamera.apk"
    tmp_v97 = PROJECT / "tmp/v97"
    tmp_v97.mkdir(parents=True, exist_ok=True)
    run([ZIPALIGN, "-f", "-P", "16", "4", repack, aligned])
    run([
        "java", "-Xmx1024M", f"-Djava.io.tmpdir={tmp_v97}",
        "-jar", APKSIGNER_JAR, "sign",
        "--ks", KEY_P12,
        "--ks-type", "PKCS12",
        "--ks-pass", f"pass:{KEY_PASS}",
        "--min-sdk-version", "23",
        "--v1-signing-enabled", "true",
        "--v2-signing-enabled", "true",
        "--v3-signing-enabled", "true",
        "--v4-signing-enabled", "false",
        "--out", out_apk,
        aligned,
    ])
    run([ZIPALIGN, "-c", "-P", "16", "4", out_apk])
    v = subprocess.run([
        "java", "-Xmx1024M", f"-Djava.io.tmpdir={tmp_v97}",
        "-jar", str(APKSIGNER_JAR), "verify", "--min-sdk-version", "21", "--verbose", str(out_apk)
    ], capture_output=True, text=True, check=True)
    assert "Verified using v1 scheme (JAR signing): true" in v.stdout
    assert "Verified using v2 scheme (APK Signature Scheme v2): true" in v.stdout
    assert "Verified using v3 scheme (APK Signature Scheme v3): true" in v.stdout
    print(f"  [OK] Built & verified {out_apk} ({out_apk.stat().st_size:,} B, 16KB + V1/V2/V3)")


def patch_configs():
    print("=== [3/4] Updating camera_unit_config & Staging PMX110_17.0.1.202 Configs ===")
    cfg = json.loads((WORK / "live/camera_unit_config").read_text(encoding="utf-8"))

    # Keep cameraUser=0 Xiaomi HAL safe opMode "0" for 60fps video and 50MP high_pixel_mode
    # (Xiaomi libmicamera_hal_policy aborts on OPPO 8001 or MIUI-only 8004/9004 for cameraUser=0!)
    fom = cfg.get("feature_operation_mode", {})
    for vmode in ("video_mode", "telephoto_video_mode", "master_video_mode"):
        if vmode in fom and "fps" in fom[vmode]:
            fom[vmode]["fps"]["video_60fps"] = "0"
    if "high_pixel_mode" in fom and "aiHighPixel" in fom["high_pixel_mode"]:
        fom["high_pixel_mode"]["aiHighPixel"]["on"] = "0"

    mom = cfg.get("mode_operation_mode", {})
    for safe_zero in (
        "high_pixel_mode",
        "ultraHD_mode",
        "super_text_mode",
        "microscope_capture_mode",
        "telephoto_capture_mode",
        "xpan_mode",
        "night_mode",
        "panorama_mode",
        "id_photo_mode",
        "long_exposure_mode",
        "macro_mode",
        "movie_mode",
        "multi_camera_mode",
        "sticker_mode",
        "under_water_mode",
    ):
        if safe_zero in mom:
            mom[safe_zero] = "0"

    assert fom["video_mode"]["fps"]["video_60fps"] == "0"
    assert mom["high_pixel_mode"] == "0"
    assert mom["night_mode"] == "0"
    assert mom["panorama_mode"] == "0"

    # Ensure Night mode usecases configure a standard hardware JPEG capture surface ("capture")
    # instead of OPPO-only RAW-only surfaces (which Xiaomi CamX drops -> zero capture targets!).
    ui = cfg.get("usecase_info", {})
    if "none_sat_night_case" in ui:
        ui["none_sat_night_case"] = [
            {"preview": "var_camera"},
            {"capture": "var_camera"},
        ]
    if "front_night_case" in ui:
        ui["front_night_case"] = [
            {"preview": "front_main"},
            {"capture": "front_main"},
        ]

    out_cuc = OUT / "camera_unit_config"
    out_cuc.write_text(json.dumps(cfg, indent=2) + "\n", encoding="utf-8")

    # Generate clean plaintext oplus_camera_config (native UpdateHelper.getConfigString UTF-8 JSON)
    # so OppoGallery2's CameraConfigInitializer natively enables Hasselblad + ColorOS watermark
    # families WITHOUT requiring libOplusSecurity.so (which would otherwise decrypt MTK PMX110
    # oplus_camera_algo_switch_config inside OplusCamera and break Xiaomi SM8750 capture).
    plain_cam_cfg = {
        "file_version": "20261214.0",
        "file_data": [
            {"VendorTag": "com.oplus.camera.support.custom.hasselblad.watermark", "Value": "1"},
            {"VendorTag": "com.oplus.use.hasselblad.style.support", "Value": "1"},
            {"VendorTag": "com.oplus.watermark.is.new.project.behavior", "Value": "1"},
            {"VendorTag": "com.oplus.camera.support.custom.color.watermark", "Value": "1"},
            {"VendorTag": "com.oplus.camera.capture.hdr.support", "Value": "1"},
            {"VendorTag": "com.oplus.camera.hasselblad.super.definition.support", "Value": "1"},
            {"VendorTag": "com.oplus.feature.video.hlg10.support", "Value": "1"},
            {"VendorTag": "com.oplus.feature.video.dv.support", "Value": "1"},
            {"VendorTag": "com.oplus.feature.video.8k.support", "Value": "1"},
            {"VendorTag": "com.oplus.feature.color.palette.support", "Value": "1"},
        ],
    }
    (OUT / "oplus_camera_config").write_text(json.dumps(plain_cam_cfg, indent=2) + "\n", encoding="utf-8")

    # Stage PMX110_17.0.1.202 camera_unit_feature_config.protobuf
    src_p = PMX_MNT / "odm/etc/camera/config/camera_unit_feature_config.protobuf"
    dst_p = OUT / "camera_unit_feature_config.protobuf"
    if src_p.is_file():
        shutil.copyfile(src_p, dst_p)
    else:
        assert dst_p.is_file(), f"Missing {dst_p} (and {src_p} not mounted)"
    print("  [OK] Wrote out/camera_unit_config + plaintext out/oplus_camera_config (native Hasselblad watermarks) + protobuf")


def patch_sdk_rebase():
    """Refresh only the compiled Java classes on the jar that actually ships on the device.

    The port's jar moved past the `live/` snapshot: `live/com.oplus.camera.unit.sdk.jar`
    (ff4fee9a...) already carries every hook site (onBuildRequest in CaptureRequestBuilderProxy
    and the two Util.smali CHS builders, maybeCreate50MPImageReader in SurfacePool,
    interceptJpeg50MP in ConsumerImpl) because it is an earlier build of this same script.
    Re-running patch_sdk() against it would insert the hooks a second time, so this path keeps the
    shipping smali tree byte-identical and only swaps DadaTelemetry / DadaCameraEnhancer.
    """
    print("=== [sdk-rebase] Refreshing DadaCameraEnhancer on the shipping jar ===")
    base_jar = WORK / "live/com.oplus.camera.unit.sdk.jar"
    base_md5 = hashlib.md5(base_jar.read_bytes()).hexdigest()
    sdk_dir = WORK / "build_sdk_rebase"
    if sdk_dir.exists():
        shutil.rmtree(sdk_dir)

    (sdk_dir / "dex").mkdir(parents=True)
    with zipfile.ZipFile(base_jar) as z:
        (sdk_dir / "dex/classes.dex").write_bytes(z.read("classes.dex"))
    run([BAKSMALI, "d", sdk_dir / "dex/classes.dex", "-o", sdk_dir / "smali", "--api", "35"])

    hook_probe = sdk_dir / "smali/com/oplus/ocs/camera/metadata/parameter/CaptureRequestBuilderProxy.smali"
    crbptxt = hook_probe.read_text(encoding="utf-8")
    assert "DadaCameraEnhancer;->onBuildRequest" in crbptxt, (
        "base jar has no onBuildRequest hook site — it is not the shipping (patched) jar")
    if "DadaCameraEnhancer;->onSetParameter" not in crbptxt:
        old_setp = """    :try_start_0
    iget-object p0, p0, Lcom/oplus/ocs/camera/metadata/parameter/CaptureRequestBuilderProxy;->mBuilder:Landroid/hardware/camera2/CaptureRequest$Builder;"""
        new_setp = """    :try_start_0
    iget-object p0, p0, Lcom/oplus/ocs/camera/metadata/parameter/CaptureRequestBuilderProxy;->mBuilder:Landroid/hardware/camera2/CaptureRequest$Builder;

    invoke-static {p0, p1, p2}, Lcom/oplus/ocs/camera/common/util/DadaCameraEnhancer;->onSetParameter(Landroid/hardware/camera2/CaptureRequest$Builder;Landroid/hardware/camera2/CaptureRequest$Key;Ljava/lang/Object;)V"""
        assert old_setp in crbptxt, "CaptureRequestBuilderProxy.setParameter() anchor not found in rebase jar!"
        crbptxt = crbptxt.replace(old_setp, new_setp, 1)
        hook_probe.write_text(crbptxt, encoding="utf-8")
        print("  [OK] Hooked DadaCameraEnhancer.onSetParameter into CaptureRequestBuilderProxy.setParameter()")

    util_dir = sdk_dir / "smali/com/oplus/ocs/camera/common/util"
    stale = sorted(util_dir.glob("DadaCameraEnhancer*.smali")) + sorted(util_dir.glob("DadaTelemetry*.smali"))
    assert stale, "base jar has no prebuilt DadaCameraEnhancer/DadaTelemetry classes"
    for p in stale:
        p.unlink()
    compile_java_to_smali(WORK / "src/DadaTelemetry.java", sdk_dir / "smali", "telemetry")
    compile_java_to_smali(WORK / "src/DadaCameraEnhancer.java", sdk_dir / "smali", "enhancer", extra_cp=WORK / "jbuild_telemetry/obj")

    # Section 6: Ensure SurfacePool.createImageReader() cache hits verify format compatibility
    # (prevents reusing stale YUV/JPEG ImageReader when MASTER Format switches JPG <-> RAW <-> RAW+!)
    sp_f = sdk_dir / "smali/com/oplus/ocs/camera/common/surface/SurfacePool.smali"
    sp_txt = sp_f.read_text(encoding="utf-8")
    if "DadaCameraEnhancer;->isCachedImageReaderCompatible" not in sp_txt:
        old_sp_chk = """    invoke-virtual {v4}, Landroid/util/Size;->getHeight()I

    move-result v5

    if-eq v0, v5, :cond_cc"""
        new_sp_chk = """    invoke-virtual {v4}, Landroid/util/Size;->getHeight()I

    move-result v5

    if-ne v0, v5, :cond_5c

    invoke-static {p1, v3, v4}, Lcom/oplus/ocs/camera/common/util/DadaCameraEnhancer;->isCachedImageReaderCompatible(Ljava/lang/Object;Landroid/media/ImageReader;Landroid/util/Size;)Z

    move-result v0

    if-eqz v0, :cond_5c

    goto :cond_cc"""
        assert sp_txt.count(old_sp_chk) == 1, f"SurfacePool.createImageReader cache-check anchor count={sp_txt.count(old_sp_chk)}"
        sp_txt = sp_txt.replace(old_sp_chk, new_sp_chk, 1)
        sp_f.write_text(sp_txt, encoding="utf-8")
        print("  [OK] Hooked DadaCameraEnhancer.isCachedImageReaderCompatible into SurfacePool.createImageReader()")

    # Section 6: Guard missing null check on BaseMode.mPreviewResult at BaseMode.createRequestTag:1538
    # (prevents NPE right after live ModeManager.reconfigureSession() when switching RAW/RAW+/50MP)
    bm_f = sdk_dir / "smali/com/oplus/ocs/camera/producer/mode/BaseMode.smali"
    bm_txt = bm_f.read_text(encoding="utf-8")
    old_bm_npe = """    if-eqz p2, :cond_1c3

    iget-object p2, p0, Lcom/oplus/ocs/camera/producer/mode/BaseMode;->mPreviewResult:Lcom/oplus/ocs/camera/appinterface/CameraPreviewCallbackAdapter$PreviewResult;

    sget-object v5, Lcom/oplus/ocs/camera/common/parameter/apsadapter/ApsDecisionParameter;->KEY_PREVIEW_LIVEPHOTO_ENABLE:Lcom/oplus/ocs/camera/common/parameter/apsadapter/ApsBaseParameter$Key;"""
    new_bm_npe = """    if-eqz p2, :cond_1c3

    iget-object p2, p0, Lcom/oplus/ocs/camera/producer/mode/BaseMode;->mPreviewResult:Lcom/oplus/ocs/camera/appinterface/CameraPreviewCallbackAdapter$PreviewResult;

    if-eqz p2, :cond_1c3

    sget-object v5, Lcom/oplus/ocs/camera/common/parameter/apsadapter/ApsDecisionParameter;->KEY_PREVIEW_LIVEPHOTO_ENABLE:Lcom/oplus/ocs/camera/common/parameter/apsadapter/ApsBaseParameter$Key;"""
    if new_bm_npe not in bm_txt:
        assert bm_txt.count(old_bm_npe) == 1, f"BaseMode.createRequestTag mPreviewResult anchor count={bm_txt.count(old_bm_npe)}"
        bm_txt = bm_txt.replace(old_bm_npe, new_bm_npe, 1)
    old_sel_pr = """    .line 4519
    :try_start_9
    sget-object v4, Lcom/oplus/ocs/camera/metadata/UPreviewKeys;->KEY_FAST_SHOT_VERSION:Lcom/oplus/ocs/camera/metadata/PreviewKey;"""
    new_sel_pr = """    .line 4519
    :try_start_9
    iget-object v4, p0, Lcom/oplus/ocs/camera/producer/mode/BaseMode;->mPreviewResult:Lcom/oplus/ocs/camera/appinterface/CameraPreviewCallbackAdapter$PreviewResult;

    invoke-static {v4}, Lcom/oplus/ocs/camera/common/util/DadaCameraEnhancer;->ensurePreviewResult(Ljava/lang/Object;)Ljava/lang/Object;

    move-result-object v4

    check-cast v4, Lcom/oplus/ocs/camera/appinterface/CameraPreviewCallbackAdapter$PreviewResult;

    iput-object v4, p0, Lcom/oplus/ocs/camera/producer/mode/BaseMode;->mPreviewResult:Lcom/oplus/ocs/camera/appinterface/CameraPreviewCallbackAdapter$PreviewResult;

    sget-object v4, Lcom/oplus/ocs/camera/metadata/UPreviewKeys;->KEY_FAST_SHOT_VERSION:Lcom/oplus/ocs/camera/metadata/PreviewKey;"""
    if "DadaCameraEnhancer;->ensurePreviewResult" not in bm_txt:
        assert bm_txt.count(old_sel_pr) == 1, f"BaseMode.selectTakePicturePreviewResult anchor count={bm_txt.count(old_sel_pr)}"
        bm_txt = bm_txt.replace(old_sel_pr, new_sel_pr, 1)
    bm_f.write_text(bm_txt, encoding="utf-8")
    print("  [OK] Guarded BaseMode.createRequestTag:1538 + hooked ensurePreviewResult() in selectTakePicturePreviewResult()")

    # Section 6: Record active ProducerImpl so intercepted RAW/50MP/Night captures reset mbApsFinishAddFrame=true
    prod_f = sdk_dir / "smali/com/oplus/ocs/camera/producer/ProducerImpl.smali"
    prod_txt = prod_f.read_text(encoding="utf-8")
    old_prod = """.method public setApsFinishAddFrame(Z)V
    .registers 4

    .line 303"""
    new_prod = """.method public setApsFinishAddFrame(Z)V
    .registers 4

    invoke-static {p0}, Lcom/oplus/ocs/camera/common/util/DadaCameraEnhancer;->recordProducer(Ljava/lang/Object;)V

    .line 303"""
    if "DadaCameraEnhancer;->recordProducer" not in prod_txt:
        assert prod_txt.count(old_prod) == 1, f"ProducerImpl.setApsFinishAddFrame anchor count={prod_txt.count(old_prod)}"
        prod_txt = prod_txt.replace(old_prod, new_prod, 1)
        prod_f.write_text(prod_txt, encoding="utf-8")
        print("  [OK] Hooked DadaCameraEnhancer.recordProducer() into ProducerImpl.setApsFinishAddFrame()")

    # v9.6 Sprint 4: Hook Camera2Impl.requestRepeating() -> recordActiveCamera() + add dadaRefreshPreview()
    # and refresh DadaZoomAnimator (zero-lag 120Hz GPU-synced displayZoom + zoom-out early HAL lead).
    cam2_f = sdk_dir / "smali/com/oplus/ocs/camera/producer/device/Camera2Impl.smali"
    cam2_txt = cam2_f.read_text(encoding="utf-8")
    if "DadaCameraEnhancer;->recordActiveCamera" not in cam2_txt:
        old_rr = """.method private requestRepeating(Landroid/os/Handler;)V
    .registers 6

    const-string v0, "Camera2Impl" """.rstrip()
        new_rr = """.method private requestRepeating(Landroid/os/Handler;)V
    .registers 6

    invoke-static {p0, p1}, Lcom/oplus/ocs/camera/common/util/DadaCameraEnhancer;->recordActiveCamera(Ljava/lang/Object;Landroid/os/Handler;)V

    const-string v0, "Camera2Impl" """.rstrip()
        assert cam2_txt.count(old_rr) == 1, f"Camera2Impl.requestRepeating anchor count={cam2_txt.count(old_rr)}"
        cam2_txt = cam2_txt.replace(old_rr, new_rr, 1)
    old_sp = """    move-object/from16 v10, p3

    const-string v11, "CameraUnit.CameraStartupPerformance.setRepeatingRequest" """.rstrip()
    new_sp = """    move-object/from16 v10, p3

    invoke-static {v8, v10}, Lcom/oplus/ocs/camera/common/util/DadaCameraEnhancer;->recordActiveCamera(Ljava/lang/Object;Landroid/os/Handler;)V

    const-string v11, "CameraUnit.CameraStartupPerformance.setRepeatingRequest" """.rstrip()
    if "invoke-static {v8, v10}, Lcom/oplus/ocs/camera/common/util/DadaCameraEnhancer;->recordActiveCamera" not in cam2_txt:
        assert cam2_txt.count(old_sp) == 1, f"Camera2Impl.startPreview anchor count={cam2_txt.count(old_sp)}"
        cam2_txt = cam2_txt.replace(old_sp, new_sp, 1)
    if ".method public dadaRefreshPreview(" not in cam2_txt:
        old_daz = ".method public dadaCanAnimateZoom()Z"
        add_drp = """.method public dadaRefreshPreview(Landroid/os/Handler;)V
    .registers 3

    iget-object v0, p0, Lcom/oplus/ocs/camera/producer/device/Camera2Impl;->mbIsPreviewing:Ljava/util/concurrent/atomic/AtomicBoolean;

    if-eqz v0, :cond_10

    invoke-virtual {v0}, Ljava/util/concurrent/atomic/AtomicBoolean;->get()Z

    move-result v0

    if-eqz v0, :cond_10

    invoke-direct {p0, p1}, Lcom/oplus/ocs/camera/producer/device/Camera2Impl;->requestRepeating(Landroid/os/Handler;)V

    :cond_10
    return-void
.end method

.method public dadaCanAnimateZoom()Z"""
        assert cam2_txt.count(old_daz) == 1, f"Camera2Impl.dadaCanAnimateZoom anchor count={cam2_txt.count(old_daz)}"
        cam2_txt = cam2_txt.replace(old_daz, add_drp, 1)
    if "DadaCameraEnhancer;->expandBurstRequests" not in cam2_txt:
        old_cb = """    :cond_6b1
    if-eqz v4, :cond_6bb"""
        new_cb = """    :cond_6b1
    invoke-static {v2, v9}, Lcom/oplus/ocs/camera/common/util/DadaCameraEnhancer;->expandBurstRequests(Ljava/util/List;Ljava/lang/Object;)Ljava/util/List;

    move-result-object v2

    if-eqz v4, :cond_6bb"""
        assert cam2_txt.count(old_cb) == 1, f"Camera2Impl captureBurst :cond_6b1 anchor count={cam2_txt.count(old_cb)}"
        cam2_txt = cam2_txt.replace(old_cb, new_cb, 1)

    # v9.7 Sprint 4 Section 6C: Unlock 30.0x Photo/Master zoom while keeping CamX HAL CONTROL_ZOOM_RATIO clamped <= 10.0f
    old_c2_z10 = """    const/high16 v0, 0x41200000    # 10.0f

    cmpl-float v1, p2, v0

    if-lez v1, :cond_3b

    move p2, v0

    :cond_3b
    sget v0, Lcom/oplus/ocs/camera/common/util/Util;->sDadaLastZoomRatio:F"""
    new_c2_z30 = """    const/high16 v0, 0x41f00000    # 30.0f

    cmpl-float v1, p2, v0

    if-lez v1, :cond_3b

    move p2, v0

    :cond_3b
    sget v0, Lcom/oplus/ocs/camera/common/util/Util;->sDadaLastZoomRatio:F"""
    if old_c2_z10 in cam2_txt:
        cam2_txt = cam2_txt.replace(old_c2_z10, new_c2_z30, 1)
    old_c2_halz = """    sget-object v0, Landroid/hardware/camera2/CaptureRequest;->CONTROL_ZOOM_RATIO:Landroid/hardware/camera2/CaptureRequest$Key;

    invoke-static {p2}, Ljava/lang/Float;->valueOf(F)Ljava/lang/Float;

    move-result-object v1"""
    new_c2_halz = """    sget-object v0, Landroid/hardware/camera2/CaptureRequest;->CONTROL_ZOOM_RATIO:Landroid/hardware/camera2/CaptureRequest$Key;

    invoke-static {p2}, Lcom/oplus/ocs/camera/common/util/DadaCameraEnhancer;->clampHalZoomRatio(F)F

    move-result v1

    invoke-static {v1}, Ljava/lang/Float;->valueOf(F)Ljava/lang/Float;

    move-result-object v1"""
    if "DadaCameraEnhancer;->clampHalZoomRatio" not in cam2_txt:
        assert cam2_txt.count(old_c2_halz) == 1, f"Camera2Impl CONTROL_ZOOM_RATIO anchor count={cam2_txt.count(old_c2_halz)}"
        cam2_txt = cam2_txt.replace(old_c2_halz, new_c2_halz, 1)
    cam2_f.write_text(cam2_txt, encoding="utf-8")
    print("  [OK] Hooked Camera2Impl.requestRepeating + dadaRefreshPreview + expandBurstRequests + 30x Super-Zoom HAL clamp")

    # Section 6C: Lift ZoomHelper max zoom 10.0x -> 30.0x on rear SAT/main photo & master modes
    zh_f = sdk_dir / "smali/com/oplus/ocs/camera/producer/mode/ZoomHelper.smali"
    zh_txt = zh_f.read_text(encoding="utf-8")
    if "DadaCameraEnhancer;->adjustMaxZoomValue" not in zh_txt:
        old_zh = """    invoke-virtual {p0}, Ljava/lang/Float;->floatValue()F

    move-result p0

    return p0
.end method

.method private getConfigFeatureZoomRange"""
        new_zh = """    invoke-virtual {p0}, Ljava/lang/Float;->floatValue()F

    move-result v0

    return v0
.end method

.method private getConfigFeatureZoomRange"""
        # Hook cleanly inside getAvailableMaxDigitalZoom() preserving p0 = this!
        old_zh_full = """.method private getAvailableMaxDigitalZoom()F
    .registers 2

    .line 154
    iget-object p0, p0, Lcom/oplus/ocs/camera/producer/mode/ZoomHelper;->mCameraType:Ljava/lang/String;

    invoke-static {p0}, Lcom/oplus/ocs/camera/producer/info/CameraCharacteristicsHelper;->getCameraCharacteristicsWrapper(Ljava/lang/String;)Lcom/oplus/ocs/camera/producer/info/CameraCharacteristicsWrapper;

    move-result-object p0

    sget-object v0, Landroid/hardware/camera2/CameraCharacteristics;->SCALER_AVAILABLE_MAX_DIGITAL_ZOOM:Landroid/hardware/camera2/CameraCharacteristics$Key;

    .line 155
    invoke-virtual {p0, v0}, Lcom/oplus/ocs/camera/producer/info/CameraCharacteristicsWrapper;->get(Landroid/hardware/camera2/CameraCharacteristics$Key;)Ljava/lang/Object;

    move-result-object p0

    check-cast p0, Ljava/lang/Float;

    invoke-virtual {p0}, Ljava/lang/Float;->floatValue()F

    move-result p0

    return p0
.end method"""
        new_zh_full = """.method private getAvailableMaxDigitalZoom()F
    .registers 3

    .line 154
    iget-object v1, p0, Lcom/oplus/ocs/camera/producer/mode/ZoomHelper;->mCameraType:Ljava/lang/String;

    invoke-static {v1}, Lcom/oplus/ocs/camera/producer/info/CameraCharacteristicsHelper;->getCameraCharacteristicsWrapper(Ljava/lang/String;)Lcom/oplus/ocs/camera/producer/info/CameraCharacteristicsWrapper;

    move-result-object p0

    sget-object v0, Landroid/hardware/camera2/CameraCharacteristics;->SCALER_AVAILABLE_MAX_DIGITAL_ZOOM:Landroid/hardware/camera2/CameraCharacteristics$Key;

    .line 155
    invoke-virtual {p0, v0}, Lcom/oplus/ocs/camera/producer/info/CameraCharacteristicsWrapper;->get(Landroid/hardware/camera2/CameraCharacteristics$Key;)Ljava/lang/Object;

    move-result-object p0

    check-cast p0, Ljava/lang/Float;

    invoke-virtual {p0}, Ljava/lang/Float;->floatValue()F

    move-result v0

    invoke-static {v1, v0}, Lcom/oplus/ocs/camera/common/util/DadaCameraEnhancer;->adjustMaxZoomValue(Ljava/lang/String;F)F

    move-result v0

    return v0
.end method"""
        assert zh_txt.count(old_zh_full) == 1, f"ZoomHelper.getAvailableMaxDigitalZoom anchor count={zh_txt.count(old_zh_full)}"
        zh_txt = zh_txt.replace(old_zh_full, new_zh_full, 1)
        # Also hook getMaxZoomValue() & getExpertMaxZoomValue() return values if getSupportedZoomRange() returned non-null!
        old_zmax = """    const/4 p0, 0x1

    .line 113
    aget p0, v0, p0

    return p0"""
        new_zmax = """    const/4 v1, 0x1

    .line 113
    aget v0, v0, v1

    iget-object p0, p0, Lcom/oplus/ocs/camera/producer/mode/ZoomHelper;->mCameraType:Ljava/lang/String;

    invoke-static {p0, v0}, Lcom/oplus/ocs/camera/common/util/DadaCameraEnhancer;->adjustMaxZoomValue(Ljava/lang/String;F)F

    move-result p0

    return p0"""
        if zh_txt.count(old_zmax) == 1:
            zh_txt = zh_txt.replace(old_zmax, new_zmax, 1)
        old_zexp = """    const/4 p0, 0x1

    .line 133
    aget p0, v0, p0

    return p0"""
        new_zexp = """    const/4 v1, 0x1

    .line 133
    aget v0, v0, v1

    iget-object p0, p0, Lcom/oplus/ocs/camera/producer/mode/ZoomHelper;->mCameraType:Ljava/lang/String;

    invoke-static {p0, v0}, Lcom/oplus/ocs/camera/common/util/DadaCameraEnhancer;->adjustMaxZoomValue(Ljava/lang/String;F)F

    move-result p0

    return p0"""
        if zh_txt.count(old_zexp) == 1:
            zh_txt = zh_txt.replace(old_zexp, new_zexp, 1)
        zh_f.write_text(zh_txt, encoding="utf-8")
        print("  [OK] Hooked ZoomHelper max zoom -> 30.0x via DadaCameraEnhancer.adjustMaxZoomValue()")

    za_java = WORK / "src/DadaZoomAnimator.java"
    if za_java.is_file():
        stub_dir = PROJECT / "tmp/v97/jstub_cam2"
        if stub_dir.exists():
            shutil.rmtree(stub_dir)
        pkg_dir = stub_dir / "src/com/oplus/ocs/camera/producer/device"
        pkg_dir.mkdir(parents=True)
        (stub_dir / "obj").mkdir(parents=True)
        (pkg_dir / "Camera2Impl.java").write_text(
            "package com.oplus.ocs.camera.producer.device;\n"
            "import android.os.Handler;\n"
            "public class Camera2Impl {\n"
            "    public boolean dadaCanAnimateZoom() { return false; }\n"
            "    public boolean dadaApplyAnimatedZoom(float r, Handler h) { return false; }\n"
            "}\n",
            encoding="utf-8",
        )
        run(["javac", "--release", "17", "-cp", str(SDK_JAR), "-d", stub_dir / "obj", pkg_dir / "Camera2Impl.java"])
        dev_dir = sdk_dir / "smali/com/oplus/ocs/camera/producer/device"
        for old_za in dev_dir.glob("DadaZoomAnimator*.smali"):
            old_za.unlink()
        compile_java_to_smali(za_java, sdk_dir / "smali", "zoomanim", extra_cp=f"{stub_dir / 'obj'}:{WORK / 'jbuild_enhancer/obj'}")
        print("  [OK] Compiled upgraded DadaZoomAnimator (timestamp-synced Photo+Video zoom) into unit.sdk.jar")

    run([SMALI, "a", "--api", "35", sdk_dir / "smali", "-o", sdk_dir / "classes.dex"])
    out_jar = OUT / "com.oplus.camera.unit.sdk.jar"
    tmp_jar = sdk_dir / "unit_unaligned.jar"
    shutil.copyfile(base_jar, tmp_jar)
    run(["zip", "-q", "-0", "-j", "-u", tmp_jar, sdk_dir / "classes.dex"])
    run([ZIPALIGN, "-f", "-P", "16", "4", tmp_jar, out_jar])
    run([ZIPALIGN, "-c", "-P", "16", "4", out_jar])

    with zipfile.ZipFile(out_jar) as z:
        dex = z.read("classes.dex")
    for needle, want in ((b"onBuildRequest", 4), (b"maybeCreate50MPImageReader", 2), (b"expandBurstRequests", 1)):
        got = dex.count(needle)
        assert got >= want, f"rebase dex: {needle.decode()} count {got} < {want}"
    out_md5 = hashlib.md5(out_jar.read_bytes()).hexdigest()
    print(f"  [OK] Built {out_jar} ({out_jar.stat().st_size:,} B) from base md5 {base_md5}")
    print(f"  [OK] rebased jar md5 {out_md5}")


def main():
    OUT.mkdir(parents=True, exist_ok=True)
    if "--sdk-rebase" in sys.argv:
        patch_sdk_rebase()
        return
    if "--v96-build" in sys.argv:
        patch_sdk_rebase()
        patch_opluscamera_apk()
        return
    patch_sdk()
    patch_opluscamera_apk()
    patch_configs()
    print("=== [4/4] Output Hashes ===")
    for p in sorted(OUT.iterdir()):
        h = hashlib.sha256(p.read_bytes()).hexdigest()
        print(f"  {p.name:42s} {p.stat().st_size:12,d} B  sha256={h[:16]}...")


if __name__ == "__main__":
    main()
