#!/usr/bin/env python3
"""
v9.9 Sprint 23 Section 3 — Reproducible Gallery Editor Watermark & Hasselblad Unlock Patcher
for ColorOS 17 OppoGallery2.apk (v17.24.72+).

Patches strictly 2 classes in classes2.dex:
  1. com.oplus.aiunit.vision.afg0.<init>: unlocks isHasselDevice (field a) without overriding
     the device brand string (so "Xiaomi 15" stays intact on Hasselblad watermarks).
  2. com.oplus.aiunit.vision.hjg0.{g, h, f}: bypasses brand-EXIF Make gate (common_{oneplus,oppo,realme}_brand_exp)
     so photos captured with Make="Xiaomi" unlock HASSELBLAD, Frame, Text, and Privacy tabs in Gallery Editor.

Usage:
  python3 tools/build_gallery_watermark_unlock.py \\
    --base-apk /path/to/stock/OppoGallery2.apk \\
    --out-apk /path/to/out/OppoGallery2.apk \\
    --build-tools /path/to/android-sdk/build-tools \\
    --baksmali /path/to/baksmali --smali /path/to/smali \\
    --keystore /path/to/release.p12 --ks-pass-file /path/to/pass.txt
"""
from __future__ import annotations

import argparse
import hashlib
import os
import re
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


def patch_afg0(path: Path) -> None:
    txt = path.read_text(encoding="utf-8")
    target = "    iput-boolean p1, p0, Lcom/oplus/aiunit/vision/afg0;->a:Z\n"
    replacement = (
        "    const/4 v0, 0x1\n"
        "    iput-boolean v0, p0, Lcom/oplus/aiunit/vision/afg0;->a:Z\n"
    )
    assert txt.count(target) == 1, f"Expected 1 afg0;->a:Z write in {path}"
    txt = txt.replace(target, replacement, 1)
    # Bump .registers/.locals if needed so v0 is valid
    m = re.search(r"(\.method public constructor <init>\(ZZZZZZZZZZ\)V\n\s+\.locals )(\d+)", txt)
    if m and int(m.group(2)) < 1:
        txt = txt[:m.start(2)] + "1" + txt[m.end(2):]
    path.write_text(txt, encoding="utf-8")


def patch_hjg0(path: Path) -> None:
    txt = path.read_text(encoding="utf-8")
    for sig in (
        r"\.method public static g\(\)Z\n.*?\n\.end method",
        r"\.method public static h\(Landroid/content/Context;\)Z\n.*?\n\.end method",
    ):
        m = re.search(sig, txt, re.S)
        assert m, f"Missing method {sig} in {path}"
        header = m.group(0).splitlines()[0]
        stub = f"{header}\n    .locals 1\n    const/4 v0, 0x1\n    return v0\n.end method"
        txt = txt[:m.start()] + stub + txt[m.end():]

    # Inside f(...), force sameMake branch true after comparing Make string
    f_pat = re.compile(
        r"(invoke-static \{[vp]\d+, [vp]\d+\}, Lkotlin/jvm/internal/Intrinsics;->areEqual\(Ljava/lang/Object;Ljava/lang/Object;\)Z\n\s+move-result ([vp]\d+)\n)"
    )
    m_f = f_pat.search(txt)
    assert m_f, f"Missing Intrinsics.areEqual in {path}"
    reg = m_f.group(2)
    txt = txt[:m_f.end()] + f"    const/4 {reg}, 0x1\n" + txt[m_f.end():]
    path.write_text(txt, encoding="utf-8")


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--base-apk", required=True, type=Path)
    ap.add_argument("--out-apk", required=True, type=Path)
    ap.add_argument("--build-tools", required=True, type=Path)
    ap.add_argument("--baksmali", required=True, type=Path)
    ap.add_argument("--smali", required=True, type=Path)
    ap.add_argument("--keystore", required=True, type=Path)
    ap.add_argument("--ks-pass-file", required=True, type=Path)
    ap.add_argument("--work-dir", type=Path, default=None)
    args = ap.parse_args()

    ks_pass = args.ks_pass_file.read_text(encoding="utf-8").strip()
    zipalign = args.build_tools / "zipalign"
    apksigner = args.build_tools / "lib/apksigner.jar"

    work = args.work_dir or Path(tempfile.mkdtemp(prefix="gallery_wm_"))
    work.mkdir(parents=True, exist_ok=True)
    try:
        dex_name = None
        with zipfile.ZipFile(args.base_apk, "r") as zf:
            for dn in sorted(n for n in zf.namelist() if n.endswith(".dex")):
                dp = work / f"scan_{dn}"
                dp.write_bytes(zf.read(dn))
                r = run([args.baksmali, "list", "classes", dp], capture=True)
                cls_set = set(r.stdout.splitlines())
                dp.unlink(missing_ok=True)
                if "Lcom/oplus/aiunit/vision/hjg0;" in cls_set and "Lcom/oplus/aiunit/vision/afg0;" in cls_set:
                    dex_name = dn
                    break
        assert dex_name, "Could not locate afg0 + hjg0 in base APK DEX files"

        raw_dex = work / f"base_{dex_name}"
        sm_dir = work / "sm"
        with zipfile.ZipFile(args.base_apk, "r") as zf:
            raw_dex.write_bytes(zf.read(dex_name))
        run([args.baksmali, "d", raw_dex, "-o", sm_dir])

        patch_afg0(sm_dir / "com/oplus/aiunit/vision/afg0.smali")
        patch_hjg0(sm_dir / "com/oplus/aiunit/vision/hjg0.smali")

        new_dex = work / f"new_{dex_name}"
        run([args.smali, "a", "--api", "35", sm_dir, "-o", new_dex])
        dex_bytes = new_dex.read_bytes()

        unsigned = work / "unsigned.apk"
        aligned = work / "aligned.apk"
        with zipfile.ZipFile(args.base_apk, "r") as zin, zipfile.ZipFile(unsigned, "w") as zout:
            for info in zin.infolist():
                if is_sig_file(info.filename):
                    continue
                data = dex_bytes if info.filename == dex_name else zin.read(info.filename)
                ni = zipfile.ZipInfo(info.filename, date_time=(2009, 1, 1, 0, 0, 0))
                ni.compress_type = info.compress_type
                ni.external_attr = info.external_attr
                zout.writestr(ni, data)

        run([zipalign, "-f", "-P", "16", "4", unsigned, aligned])
        run([zipalign, "-c", "-P", "16", "4", aligned])
        args.out_apk.parent.mkdir(parents=True, exist_ok=True)
        run([
            "java", "-jar", apksigner, "sign",
            "--min-sdk-version", "21",
            "--ks", args.keystore,
            "--ks-pass", f"pass:{ks_pass}",
            "--v1-signing-enabled", "true",
            "--v2-signing-enabled", "true",
            "--v3-signing-enabled", "true",
            "--out", args.out_apk,
            aligned,
        ])
        sha = hashlib.sha256(args.out_apk.read_bytes()).hexdigest()
        print(f"[OK] {args.out_apk.name}: {args.out_apk.stat().st_size:,} B  sha256={sha}")
    finally:
        if args.work_dir is None:
            shutil.rmtree(work, ignore_errors=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
