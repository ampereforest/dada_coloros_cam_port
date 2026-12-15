#!/usr/bin/env python3
"""
v9.9 Sprint 24 Sections 3A & 3B — Selective Reproducible Builder for OplusCamera + SDK:
  - 120 Hz Choreographer-driven GPU-bridged zero-delay smooth zoom (DadaPreviewStyle + DadaSmoothZoom)
  - Unified optical FOV/parallax continuity across UW (0.6x, 1.095x) <-> Wide (1.0x) <-> Tele (2.6x, 1.11x)
  - Exact SENSOR_TIMESTAMP UW/Wide/Tele + active Video Recording telemetry (DadaTelemetry)
"""
from __future__ import annotations

import argparse
import hashlib
import os
import shutil
import subprocess
import tempfile
import zipfile
from pathlib import Path


def run(cmd: list, capture: bool = False) -> subprocess.CompletedProcess:
    env = os.environ.copy()
    env.setdefault("JAVA_TOOL_OPTIONS", "-Xmx4g")
    return subprocess.run([str(x) for x in cmd], check=True, env=env, capture_output=capture, text=capture)


def is_sig_file(name: str) -> bool:
    if not name.startswith("META-INF/"):
        return False
    base = name[len("META-INF/"):]
    return "/" not in base and (base == "MANIFEST.MF" or base.endswith((".SF", ".RSA", ".DSA", ".EC")))


def build_sdk_jar(repo_root: Path, base_jar: Path, out_jar: Path, android_jar: Path,
                  build_tools: Path, baksmali: Path, smali: Path, work: Path) -> None:
    print("=== [1/2] Building com.oplus.camera.unit.sdk.jar ===")
    sdk_src = repo_root / "src/sdk"
    d8 = build_tools / "d8"
    zipalign = build_tools / "zipalign"

    cls_dir, dex_dir, new_sm = work / "sdk_cls", work / "sdk_dex", work / "sdk_new_smali"
    for d in (cls_dir, dex_dir, new_sm):
        d.mkdir(parents=True, exist_ok=True)

    # Compile DadaTelemetry.java & DadaCameraEnhancer.java cleanly into SDK jar
    tel_java = sdk_src / "com/oplus/ocs/camera/common/util/DadaTelemetry.java"
    enh_java = sdk_src / "com/oplus/ocs/camera/common/util/DadaCameraEnhancer.java"
    run(["javac", "--release", "17", "-cp", str(android_jar), "-d", cls_dir, tel_java, enh_java])
    run([d8, "--min-api", "34", "--lib", android_jar, "--output", dex_dir, *sorted(cls_dir.rglob("*.class"))])
    run([baksmali, "d", dex_dir / "classes.dex", "-o", new_sm])

    with zipfile.ZipFile(base_jar, "r") as zf:
        raw_dex = work / "sdk_base_classes.dex"
        raw_dex.write_bytes(zf.read("classes.dex"))
    sm_dir = work / "sdk_base_sm"
    run([baksmali, "d", raw_dex, "-o", sm_dir])

    dst = sm_dir / "com/oplus/ocs/camera/common/util"
    for prefix in ("DadaTelemetry", "DadaCameraEnhancer"):
        for old in list(dst.glob(f"{prefix}*.smali")):
            old.unlink()
        for sf in (new_sm / "com/oplus/ocs/camera/common/util").glob(f"{prefix}*.smali"):
            shutil.copy2(sf, dst / sf.name)

    out_dex = work / "sdk_out_classes.dex"
    run([smali, "a", "--api", "35", sm_dir, "-o", out_dex])

    unsigned = work / "sdk_unsigned.jar"
    out_jar.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(base_jar, "r") as zin, zipfile.ZipFile(unsigned, "w") as zout:
        for info in zin.infolist():
            data = out_dex.read_bytes() if info.filename == "classes.dex" else zin.read(info.filename)
            ni = zipfile.ZipInfo(info.filename, date_time=(2009, 1, 1, 0, 0, 0))
            ni.compress_type = info.compress_type
            ni.external_attr = info.external_attr
            zout.writestr(ni, data)

    run([zipalign, "-f", "-P", "16", "4", unsigned, out_jar])
    run([zipalign, "-c", "-P", "16", "4", out_jar])
    sha = hashlib.sha256(out_jar.read_bytes()).hexdigest()
    print(f"[OK] {out_jar.name}: {out_jar.stat().st_size:,} B  sha256={sha}")


def build_apk(repo_root: Path, base_apk: Path, out_apk: Path, android_jar: Path,
              build_tools: Path, baksmali: Path, smali: Path,
              keystore: Path, ks_pass: str, work: Path) -> None:
    print("=== [2/2] Building OplusCamera.apk ===")
    apk_src = repo_root / "src/apk"
    d8 = build_tools / "d8"
    zipalign = build_tools / "zipalign"
    apksigner = build_tools / "lib/apksigner.jar"

    cls_dir, dex_dir, new_sm = work / "apk_cls", work / "apk_dex", work / "apk_new_smali"
    for d in (cls_dir, dex_dir, new_sm):
        d.mkdir(parents=True, exist_ok=True)

    java_files = sorted(apk_src.rglob("*.java"))
    run(["javac", "--release", "17", "-cp", str(android_jar), "-d", cls_dir, *java_files])
    run([d8, "--min-api", "34", "--lib", android_jar, "--output", dex_dir, *sorted(cls_dir.rglob("*.class"))])
    run([baksmali, "d", dex_dir / "classes.dex", "-o", new_sm])

    target_map = {
        "Lcom/oplus/camera/common/gl/DadaPreviewStyle;": ("com/oplus/camera/common/gl", "DadaPreviewStyle"),
        "Lcom/oplus/camera/feature/zoom/ui/DadaSmoothZoom;": ("com/oplus/camera/feature/zoom/ui", "DadaSmoothZoom"),
        "Lpe/d;": ("pe", "__FACE_BEAUTY_BYPASS__"),
    }
    dex_to_targets: dict[str, list[tuple[str, str]]] = {}
    with zipfile.ZipFile(base_apk, "r") as zf:
        for dn in sorted(n for n in zf.namelist() if n.endswith(".dex")):
            dp = work / f"scan_{dn}"
            dp.write_bytes(zf.read(dn))
            r = run([baksmali, "list", "classes", dp], capture=True)
            cls_set = set(r.stdout.splitlines())
            for desc, info in target_map.items():
                if desc in cls_set:
                    dex_to_targets.setdefault(dn, []).append(info)
            dp.unlink(missing_ok=True)
    assert sum(len(v) for v in dex_to_targets.values()) == len(target_map), f"Missing target classes: {dex_to_targets}"
    print(f"  Target DEX map: {dex_to_targets}")

    replacements: dict[str, bytes] = {}
    with zipfile.ZipFile(base_apk, "r") as zf:
        for dn, items in dex_to_targets.items():
            raw_p = work / f"base_{dn}"
            raw_p.write_bytes(zf.read(dn))
            sm_dir = work / f"sm_{dn.replace('.dex', '')}"
            run([baksmali, "d", raw_p, "-o", sm_dir])
            for rel, prefix in items:
                if prefix == "__FACE_BEAUTY_BYPASS__":
                    # Bypass broken OPPO FaceSlenderTexturePreview (libFaceBeautyJni.so absent on Xiaomi 15)
                    # so Front Photo renders live uncorrupted OES preview instead of a black FBO!
                    fb_smali = sm_dir / "pe/d.smali"
                    ft = fb_smali.read_text(encoding="utf-8")
                    fb_sig = ".method public final canProcess()Z\n    .registers 6\n\n    .line 1\n    iget-object v0, p0, Lpe/d;->d:Lcom/oplus/camera/common/gl/t0;"
                    if fb_sig in ft:
                        ft = ft.replace(
                            fb_sig,
                            ".method public final canProcess()Z\n    .registers 6\n\n    const/4 v0, 0x0\n\n    return v0\n\n    .line 1\n    iget-object v0, p0, Lpe/d;->d:Lcom/oplus/camera/common/gl/t0;",
                            1,
                        )
                        fb_smali.write_text(ft, encoding="utf-8")
                        print("  Patched FaceSlenderTexturePreview (Lpe/d;->canProcess) -> false (Front Photo live preview fix)")
                    continue
                dst = sm_dir / rel
                dst.mkdir(parents=True, exist_ok=True)
                for old in list(dst.glob(f"{prefix}*.smali")):
                    old.unlink()
                for sf in (new_sm / rel).glob(f"{prefix}*.smali"):
                    shutil.copy2(sf, dst / sf.name)
            # Hook FrontCameraZoomManager (n.a(F)V) cleanly for 1D Front Photo & 1E Front Video 120Hz smooth zoom
            n_smali = sm_dir / "com/oplus/camera/feature/zoom/ui/n.smali"
            if n_smali.exists():
                nt = n_smali.read_text(encoding="utf-8")
                if "prepareFrontZoom" not in nt:
                    m_sig = ".method public final a(F)V\n    .registers 7"
                    assert m_sig in nt, "Expected FrontCameraZoomManager.a(F)V signature not found"
                    nt = nt.replace(m_sig, ".method public final a(F)V\n    .registers 8", 1)
                    save_anchor = "    :cond_20\n    iget-object v0, p0, Lcom/oplus/camera/feature/zoom/ui/n;->e:Landroid/os/ConditionVariable;"
                    assert save_anchor in nt, "Expected :cond_20 anchor in n.smali"
                    nt = nt.replace(
                        save_anchor,
                        "    :cond_20\n    move v5, p1\n\n    iget-object v0, p0, Lcom/oplus/camera/feature/zoom/ui/n;->e:Landroid/os/ConditionVariable;",
                        1,
                    )
                    hook_anchor = "    new-instance p1, Lcom/oplus/camera/feature/zoom/ui/n$b;"
                    assert hook_anchor in nt, "Expected n$b anchor in n.smali"
                    nt = nt.replace(
                        hook_anchor,
                        "    invoke-static {p0, v5}, Lcom/oplus/camera/feature/zoom/ui/DadaSmoothZoom;->prepareFrontZoom(Ljava/lang/Object;F)V\n\n    " + hook_anchor.lstrip(),
                        1,
                    )
                    n_smali.write_text(nt, encoding="utf-8")
                    print("  Hooked FrontCameraZoomManager (n.a(F)V) -> DadaSmoothZoom.prepareFrontZoom()")
            out_dex = work / f"new_{dn}"
            run([smali, "a", "--api", "35", sm_dir, "-o", out_dex])
            replacements[dn] = out_dex.read_bytes()

    unsigned = work / "unsigned.apk"
    aligned = work / "aligned.apk"
    with zipfile.ZipFile(base_apk, "r") as zin, zipfile.ZipFile(unsigned, "w") as zout:
        for info in zin.infolist():
            if is_sig_file(info.filename):
                continue
            data = replacements.get(info.filename)
            if data is None:
                data = zin.read(info.filename)
            ni = zipfile.ZipInfo(info.filename, date_time=(2009, 1, 1, 0, 0, 0))
            ni.compress_type = info.compress_type
            ni.external_attr = info.external_attr
            zout.writestr(ni, data)

    run([zipalign, "-f", "-P", "16", "4", unsigned, aligned])
    run([zipalign, "-c", "-P", "16", "4", aligned])
    out_apk.parent.mkdir(parents=True, exist_ok=True)
    run([
        "java", "-jar", apksigner, "sign",
        "--min-sdk-version", "21",
        "--ks", keystore,
        "--ks-pass", f"pass:{ks_pass}",
        "--v1-signing-enabled", "true",
        "--v2-signing-enabled", "true",
        "--v3-signing-enabled", "true",
        "--out", out_apk,
        aligned,
    ])
    run(["java", "-jar", apksigner, "verify", "--min-sdk-version", "21", out_apk])
    sha = hashlib.sha256(out_apk.read_bytes()).hexdigest()
    print(f"[OK] {out_apk.name}: {out_apk.stat().st_size:,} B  sha256={sha}")


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--base-jar", required=True, type=Path)
    ap.add_argument("--out-jar", required=True, type=Path)
    ap.add_argument("--base-apk", required=True, type=Path)
    ap.add_argument("--out-apk", required=True, type=Path)
    ap.add_argument("--android-jar", required=True, type=Path)
    ap.add_argument("--build-tools", required=True, type=Path)
    ap.add_argument("--baksmali", required=True, type=Path)
    ap.add_argument("--smali", required=True, type=Path)
    ap.add_argument("--keystore", required=True, type=Path)
    ap.add_argument("--ks-pass-file", required=True, type=Path)
    ap.add_argument("--work-dir", type=Path, default=None)
    args = ap.parse_args()

    repo_root = Path(__file__).resolve().parent.parent
    ks_pass = args.ks_pass_file.read_text(encoding="utf-8").strip()
    work = args.work_dir or Path(tempfile.mkdtemp(prefix="opluscam_s24_"))
    work.mkdir(parents=True, exist_ok=True)
    try:
        build_sdk_jar(repo_root, args.base_jar, args.out_jar, args.android_jar,
                      args.build_tools, args.baksmali, args.smali, work)
        build_apk(repo_root, args.base_apk, args.out_apk, args.android_jar,
                  args.build_tools, args.baksmali, args.smali, args.keystore, ks_pass, work)
    finally:
        if args.work_dir is None:
            shutil.rmtree(work, ignore_errors=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
