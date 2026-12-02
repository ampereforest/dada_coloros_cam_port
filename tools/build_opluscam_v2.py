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
APKSIGNER = BUILD_TOOLS / "apksigner"
KEY_P12 = PROJECT / "KEYS/openeuicc-release.p12"
KEY_PASS = (PROJECT / "KEYS/openeuicc.pass").read_text().strip()


def run(cmd, **kw):
    print("  +", " ".join(str(x) for x in cmd[:6]), "...")
    subprocess.run([str(x) for x in cmd], check=True, **kw)


def compile_java_to_smali(java_file: Path, out_smali_dir: Path, name: str):
    tmp = WORK / f"jbuild_{name}"
    if tmp.exists():
        shutil.rmtree(tmp)
    (tmp / "obj").mkdir(parents=True)
    (tmp / "dex").mkdir(parents=True)
    run(["javac", "--release", "17", "-cp", SDK_JAR, "-d", tmp / "obj", java_file])
    classes = sorted((tmp / "obj").rglob("*.class"))
    run([D8, "--min-api", "34", "--lib", SDK_JAR, "--output", tmp / "dex", *classes])
    run([BAKSMALI, "d", tmp / "dex/classes.dex", "-o", out_smali_dir])


def patch_sdk():
    print("=== [1/4] Patching com.oplus.camera.unit.sdk.jar ===")
    sdk_dir = WORK / "build_sdk"
    if sdk_dir.exists():
        shutil.rmtree(sdk_dir)
    shutil.copytree(WORK / "sdk_live/smali", sdk_dir / "smali")

    # 1. Compile DadaTelemetry into sdk smali
    compile_java_to_smali(WORK / "src/DadaTelemetry.java", sdk_dir / "smali", "telemetry")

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
    cam2.write_text(c2txt, encoding="utf-8")
    print("  [OK] Extended Camera2Impl Camera 0<->2 swap to 0x801d (8K) + 0x9004 (50MP SuperHD)")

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


def patch_opluscamera_apk():
    print("=== [2/4] Patching OplusCamera.apk (classes, classes3, classes7) ===")
    apk_dir = WORK / "build_apk"
    if apk_dir.exists():
        shutil.rmtree(apk_dir)
    for dex in ("classes", "classes3", "classes7"):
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

    # 3b. Compile DadaPreviewStyle into classes/ and hook live OES viewfinder grading (y0.h, y0.s, dd/e.G2)
    compile_java_to_smali(WORK / "src/DadaPreviewStyle.java", apk_dir / "classes", "previewstyle")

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
    y0.write_text(y0txt, encoding="utf-8")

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

    # 4. Replace DadaJpegSaver in classes7 with v6 (1:1 styles + EXIF telemetry + native MasterWatermarkCreator + instant gallery)
    for old_f in (apk_dir / "classes7/com/oplus/camera/util").glob("DadaJpegSaver*.smali"):
        old_f.unlink()
    compile_java_to_smali(WORK / "src/DadaJpegSaver.java", apk_dir / "classes7", "jpegsaver")
    print("  [OK] Compiled upgraded DadaJpegSaver v2 into classes7")

    # 5. Reassemble classes.dex, classes3.dex, classes7.dex and repack OplusCamera.apk
    for dex in ("classes", "classes3", "classes7"):
        run([SMALI, "a", "--api", "35", apk_dir / dex, "-o", apk_dir / f"{dex}.dex"])

    repack = apk_dir / "OplusCamera_repack.apk"
    shutil.copyfile(WORK / "live/OplusCamera.apk", repack)
    # Strip old signature files before zipalign+apksigner, preserving all non-sig META-INF/*
    with zipfile.ZipFile(WORK / "live/OplusCamera.apk", "r") as zin, \
         zipfile.ZipFile(repack, "w", compression=zipfile.ZIP_DEFLATED) as zout:
        replace_dex = {f"{d}.dex": (apk_dir / f"{d}.dex").read_bytes() for d in ("classes", "classes3", "classes7")}
        for info in zin.infolist():
            fn = info.filename
            if fn.startswith("META-INF/") and (fn.endswith(".SF") or fn.endswith(".RSA") or fn.endswith(".DSA") or fn.endswith(".EC") or fn == "META-INF/MANIFEST.MF"):
                continue
            if fn in replace_dex:
                zi = zipfile.ZipInfo(fn, date_time=(2009, 1, 1, 0, 0, 0))
                zi.compress_type = zipfile.ZIP_STORED
                zout.writestr(zi, replace_dex[fn])
            else:
                zi = zipfile.ZipInfo(fn, date_time=info.date_time)
                zi.compress_type = info.compress_type
                zi.external_attr = info.external_attr
                zout.writestr(zi, zin.read(fn))

    aligned = apk_dir / "OplusCamera_aligned.apk"
    out_apk = OUT / "OplusCamera.apk"
    run([ZIPALIGN, "-f", "-P", "16", "4", repack, aligned])
    run([
        APKSIGNER, "sign",
        "--ks", KEY_P12,
        "--ks-type", "PKCS12",
        "--ks-pass", f"pass:{KEY_PASS}",
        "--v1-signing-enabled", "true",
        "--v2-signing-enabled", "true",
        "--v3-signing-enabled", "true",
        "--v4-signing-enabled", "false",
        "--out", out_apk,
        aligned,
    ])
    run([ZIPALIGN, "-c", "-P", "16", "4", out_apk])
    v = subprocess.run([str(APKSIGNER), "verify", "--min-sdk-version", "21", "--verbose", str(out_apk)],
                       capture_output=True, text=True, check=True)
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
    ):
        if safe_zero in mom:
            mom[safe_zero] = "0"

    assert fom["video_mode"]["fps"]["video_60fps"] == "0"
    assert mom["high_pixel_mode"] == "0"

    out_cuc = OUT / "camera_unit_config"
    out_cuc.write_text(json.dumps(cfg, indent=2) + "\n", encoding="utf-8")

    # Stage PMX110_17.0.1.202 oplus_camera_config & camera_unit_feature_config.protobuf
    for fn in ("oplus_camera_config", "camera_unit_feature_config.protobuf"):
        src_p = PMX_MNT / "odm/etc/camera/config" / fn
        dst_p = OUT / fn
        if src_p.is_file():
            shutil.copyfile(src_p, dst_p)
        else:
            assert dst_p.is_file(), f"Missing {dst_p} (and {src_p} not mounted)"
    print("  [OK] Wrote out/camera_unit_config (HAL-safe opMode=0 for video_60fps & high_pixel_mode) + PMX110_17.0.1.202 configs")


def main():
    OUT.mkdir(parents=True, exist_ok=True)
    patch_sdk()
    patch_opluscamera_apk()
    patch_configs()
    print("=== [4/4] Output Hashes ===")
    for p in sorted(OUT.iterdir()):
        h = hashlib.sha256(p.read_bytes()).hexdigest()
        print(f"  {p.name:42s} {p.stat().st_size:12,d} B  sha256={h[:16]}...")


if __name__ == "__main__":
    main()
