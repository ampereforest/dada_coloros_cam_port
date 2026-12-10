#!/usr/bin/env python3
"""v9.8 S4: build the Miku color-overlay resource table for OplusCamera.

Every orange color resource of the live APK is re-emitted with the same ID
(0x7f06xxxx, via aapt2 --stable-ids) and a Miku value derived with the stock
OPPO gradient delta (CP 10): H' = 177.6 + (H - 25.2), S' = 0.430 * S,
L' = 0.539 + (L - 0.500), alpha kept. The resulting resources.arsc is loaded at
runtime through android.content.res.loader.ResourcesLoader (DadaMikuTheme).

Outputs WORK/dada_miku/{miku_colors.arsc, seka.mp3, miku_icon.png}.
"""
import colorsys
import re
import shutil
import subprocess
import sys
import zipfile
from pathlib import Path

PROJECT = Path("/run/media/low/Local Disk/Project1")
WORK = PROJECT / "work-v90/opluscam_work"
AAPT2 = PROJECT / "tools/android-sdk/build-tools-37.0.0/aapt2"
SDK_JAR = PROJECT / "phase3_work/openeuicc/toolchain/sdk/platforms/android-37.0/android.jar"
LIVE_APK = WORK / "live/OplusCamera.apk"
OUT = WORK / "dada_miku"
BUILD = PROJECT / "tmp/v98/miku_overlay"

MIKU_H, MIKU_S, MIKU_L = 177.6, 0.430, 0.539
STOCK_H, STOCK_L = 25.2, 0.500
AUDIO_SRC = PROJECT / "seka-made-with-Voicemod.mp3"
ICON_SRC = PROJECT / "free_to_use_miku_hatsune_icon_by_disqette_d9td8pd.png"


def is_orange(argb: int) -> bool:
    if (argb >> 24) & 0xFF == 0:
        return False
    r, g, b = ((argb >> 16) & 0xFF) / 255, ((argb >> 8) & 0xFF) / 255, (argb & 0xFF) / 255
    h, l, s = colorsys.rgb_to_hls(r, g, b)
    return 12.0 <= h * 360 <= 38.0 and s > 0.55 and 0.30 < l < 0.82


def to_miku(argb: int) -> int:
    a = (argb >> 24) & 0xFF
    r, g, b = ((argb >> 16) & 0xFF) / 255, ((argb >> 8) & 0xFF) / 255, (argb & 0xFF) / 255
    h, l, s = colorsys.rgb_to_hls(r, g, b)
    nh = ((MIKU_H + (h * 360 - STOCK_H)) % 360) / 360
    ns = min(1.0, MIKU_S * s)
    nl = min(0.95, max(0.05, MIKU_L + (l - STOCK_L)))
    nr, ng, nb = colorsys.hls_to_rgb(nh, nl, ns)
    return (a << 24) | (round(nr * 255) << 16) | (round(ng * 255) << 8) | round(nb * 255)


def parse_colors(dump: str):
    """-> {name: (id, {config: argb})} for orange color resources."""
    out, cur = {}, None
    for ln in dump.splitlines():
        m = re.match(r"\s+resource (0x7f06[0-9a-f]{4}) color/(\S+)$", ln)
        if m:
            cur = (m.group(2), int(m.group(1), 16))
            continue
        if re.match(r"\s+(resource|type) ", ln):
            cur = None
            continue
        if cur is None:
            continue
        m = re.match(r"\s+\(([^)]*)\) #([0-9a-fA-F]{8})$", ln)
        if m and is_orange(int(m.group(2), 16)):
            name, rid = cur
            out.setdefault(name, (rid, {}))[1][m.group(1)] = int(m.group(2), 16)
    return out


def main() -> int:
    dump = subprocess.run([AAPT2, "dump", "resources", LIVE_APK], check=True,
                          capture_output=True, text=True).stdout
    colors = parse_colors(dump)
    if BUILD.exists():
        shutil.rmtree(BUILD)
    (BUILD / "res").mkdir(parents=True)
    by_cfg = {}
    for name, (rid, cfgs) in colors.items():
        for cfg, argb in cfgs.items():
            by_cfg.setdefault(cfg, []).append((name, to_miku(argb)))
    for cfg, items in by_cfg.items():
        d = BUILD / "res" / ("values" if cfg == "" else f"values-{cfg}")
        d.mkdir(parents=True, exist_ok=True)
        body = "\n".join(f'    <color name="{n}">#{v:08x}</color>' for n, v in sorted(items))
        (d / "colors.xml").write_text(f'<?xml version="1.0" encoding="utf-8"?>\n<resources>\n{body}\n</resources>\n')
    # Every overlaid name must also exist in the default config for aapt2.
    default = {n for n, _ in by_cfg.get("", [])}
    missing = [(n, to_miku(next(iter(c.values())))) for n, (_, c) in colors.items() if n not in default]
    if missing:
        f = BUILD / "res/values/colors_default_fill.xml"
        body = "\n".join(f'    <color name="{n}">#{v:08x}</color>' for n, v in sorted(missing))
        f.write_text(f'<?xml version="1.0" encoding="utf-8"?>\n<resources>\n{body}\n</resources>\n')
    (BUILD / "stable_ids.txt").write_text(
        "".join(f"com.oplus.camera:color/{n} = 0x{rid:08x}\n" for n, (rid, _) in sorted(colors.items())))
    (BUILD / "AndroidManifest.xml").write_text(
        '<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.oplus.camera"/>\n')
    subprocess.run([AAPT2, "compile", "--dir", BUILD / "res", "-o", BUILD / "res.zip"], check=True)
    subprocess.run([AAPT2, "link", "-o", BUILD / "overlay.apk", "-I", SDK_JAR,
                    "--manifest", BUILD / "AndroidManifest.xml", "--stable-ids", BUILD / "stable_ids.txt",
                    "--package-id", "0x7f", BUILD / "res.zip"], check=True)
    OUT.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(BUILD / "overlay.apk") as z:
        (OUT / "miku_colors.arsc").write_bytes(z.read("resources.arsc"))
    # Verify IDs survived.
    chk = subprocess.run([AAPT2, "dump", "resources", BUILD / "overlay.apk"], check=True,
                         capture_output=True, text=True).stdout
    got = dict((m.group(2), int(m.group(1), 16)) for m in
               re.finditer(r"resource (0x7f06[0-9a-f]{4}) color/(\S+)", chk))
    bad = [n for n, (rid, _) in colors.items() if got.get(n) != rid]
    shutil.copyfile(AUDIO_SRC, OUT / "seka.mp3")
    shutil.copyfile(ICON_SRC, OUT / "miku_icon.png")
    nvals = sum(len(c) for _, c in colors.values())
    print(f"MIKU_OVERLAY colors={len(colors)} values={nvals} configs={sorted(by_cfg)} id_mismatch={len(bad)} "
          f"arsc={(OUT / 'miku_colors.arsc').stat().st_size}B")
    for n in ("Orange50", "couiOrangeFirstNormal", "color_start", "color_primary_light_hasselblad"):
        if n in colors:
            print(f"  {n}: " + ", ".join(f"({c}) #{v:08x}->#{to_miku(v):08x}" for c, v in colors[n][1].items()))
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main())
