#!/usr/bin/env python3
"""
v9.9 Sprint 23 Sections 4 & 5 — Selective Reproducible Builder for OplusCamera:
  - Text-safe dual-mode computational ISP pipeline ("Extra processing" default OFF -> pure NEON HDR+ +
    Guided Filter + optical PSF/CAS; ON -> controlled optical-blended Vulkan AI).
  - Native "Extra processing" swipe-up toggle in Row 2 Col 3 with 4-sparkle vector icon.

Usage:
  python3 tools/build_opluscam_s23.py \\
    --base-apk /path/to/OplusCamera.apk \\
    --out-apk /path/to/out/OplusCamera.apk \\
    --android-jar /path/to/android.jar \\
    --build-tools /path/to/android-sdk/build-tools \\
    --baksmali /path/to/baksmali --smali /path/to/smali \\
    --keystore /path/to/release.p12 --ks-pass-file /path/to/pass.txt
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


def main() -> int:
    ap = argparse.ArgumentParser()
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
    apk_src = repo_root / "src/apk"
    ks_pass = args.ks_pass_file.read_text(encoding="utf-8").strip()
    d8 = args.build_tools / "d8"
    zipalign = args.build_tools / "zipalign"
    apksigner = args.build_tools / "lib/apksigner.jar"

    work = args.work_dir or Path(tempfile.mkdtemp(prefix="opluscam_s23_"))
    cls_dir, dex_dir, new_sm = work / "cls", work / "dex", work / "new_smali"
    for d in (cls_dir, dex_dir, new_sm):
        d.mkdir(parents=True, exist_ok=True)
    try:
        java_files = sorted(apk_src.rglob("*.java"))
        run(["javac", "--release", "17", "-cp", str(args.android_jar), "-d", cls_dir, *java_files])
        run([d8, "--min-api", "34", "--lib", args.android_jar, "--output", dex_dir, *sorted(cls_dir.rglob("*.class"))])
        run([args.baksmali, "d", dex_dir / "classes.dex", "-o", new_sm])

        target_map = {
            "Lcom/oplus/camera/common/gl/DadaPreviewStyle;": ("com/oplus/camera/common/gl", "DadaPreviewStyle"),
            "Lcom/oplus/camera/util/DadaIspEngine;": ("com/oplus/camera/util", "DadaIspEngine"),
        }
        dex_to_targets: dict[str, list[tuple[str, str]]] = {}
        with zipfile.ZipFile(args.base_apk, "r") as zf:
            for dn in sorted(n for n in zf.namelist() if n.endswith(".dex")):
                dp = work / f"scan_{dn}"
                dp.write_bytes(zf.read(dn))
                r = run([args.baksmali, "list", "classes", dp], capture=True)
                cls_set = set(r.stdout.splitlines())
                for desc, info in target_map.items():
                    if desc in cls_set:
                        dex_to_targets.setdefault(dn, []).append(info)
                dp.unlink(missing_ok=True)
        assert sum(len(v) for v in dex_to_targets.values()) == len(target_map), f"Missing target classes: {dex_to_targets}"

        replacements: dict[str, bytes] = {}
        with zipfile.ZipFile(args.base_apk, "r") as zf:
            for dn, items in dex_to_targets.items():
                raw_p = work / f"base_{dn}"
                raw_p.write_bytes(zf.read(dn))
                sm_dir = work / f"sm_{dn.replace('.dex', '')}"
                run([args.baksmali, "d", raw_p, "-o", sm_dir])
                for rel, prefix in items:
                    dst = sm_dir / rel
                    dst.mkdir(parents=True, exist_ok=True)
                    for old in list(dst.glob(f"{prefix}*.smali")):
                        old.unlink()
                    for sf in (new_sm / rel).glob(f"{prefix}*.smali"):
                        shutil.copy2(sf, dst / sf.name)
                out_dex = work / f"new_{dn}"
                run([args.smali, "a", "--api", "35", sm_dir, "-o", out_dex])
                replacements[dn] = out_dex.read_bytes()

        unsigned = work / "unsigned.apk"
        aligned = work / "aligned.apk"
        with zipfile.ZipFile(args.base_apk, "r") as zin, zipfile.ZipFile(unsigned, "w") as zout:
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
