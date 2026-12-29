#!/usr/bin/env python3
"""
Fast zero-Gradle compiler for MinePilot AI (NeoForge 1.21.1).

Compiles mod/src/main/java/io/minepilot/mod/*.java directly against locally cached
PrismLauncher / NeoForge 1.21.1 libraries and Baritone API, producing dist/minepilot-1.0.0.jar.
"""

from __future__ import annotations

import argparse
import os
import shutil
import subprocess
import zipfile
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent
MOD_ROOT = REPO_ROOT / "mod"
SRC_ROOT = MOD_ROOT / "src" / "main" / "java"
RES_ROOT = MOD_ROOT / "src" / "main" / "resources"
OUT_CLASSES = REPO_ROOT / "build_tmp" / "classes"
OUT_JAR = REPO_ROOT / "dist" / "minepilot-1.0.0.jar"
MOD_VERSION = "1.0.0"


def find_default_prism_root() -> Path | None:
    candidates = [
        Path(os.environ.get("APPDATA", "")) / "PrismLauncher",
        Path.home() / ".local" / "share" / "PrismLauncher",
        Path.home() / "Library" / "Application Support" / "PrismLauncher",
    ]
    for c in candidates:
        if c.exists():
            return c
    return None


def find_javac(prism_root: Path | None) -> str:
    if prism_root:
        for p in prism_root.rglob("javac.exe" if os.name == "nt" else "javac"):
            return str(p)
    found = shutil.which("javac")
    if found:
        return found
    raise FileNotFoundError("JDK 21 javac not found. Install JDK 21 or pass --javac.")


def find_baritone_jar(prism_root: Path | None) -> Path | None:
    local = MOD_ROOT / "libs"
    if local.exists():
        for j in local.glob("*baritone*.jar"):
            return j
    if prism_root:
        for j in (prism_root / "instances").rglob("*baritone*.jar"):
            return j
    return None


def collect_classpath(libs_dir: Path, baritone_jar: Path) -> list[str]:
    priority_patterns = [
        "neoforge-21.1.*-client.jar",
        "neoforge-21.1.*-universal.jar",
        "client-1.21.1-*-srg.jar",
        "loader-4.*.jar",
        "bus-8.*.jar",
    ]
    cp: list[str] = []
    seen: set[str] = set()

    for pat in priority_patterns:
        matches = sorted(libs_dir.rglob(pat), reverse=True)
        for m in matches:
            norm = os.path.normcase(str(m))
            if norm not in seen:
                seen.add(norm)
                cp.append(str(m))
                break

    b_norm = os.path.normcase(str(baritone_jar))
    if b_norm not in seen:
        seen.add(b_norm)
        cp.append(str(baritone_jar))

    skip_tokens = ("1.16", "1.18", "1.19", "1.20", "21.1.230", "21.11", "natives", "forge-1.")
    for jar in libs_dir.rglob("*.jar"):
        s = str(jar)
        sl = s.lower()
        if any(tok in sl for tok in skip_tokens):
            continue
        if "sources" in jar.name or "javadoc" in jar.name:
            continue
        norm = os.path.normcase(s)
        if norm not in seen:
            seen.add(norm)
            cp.append(s)

    return cp


def main() -> int:
    ap = argparse.ArgumentParser(description="Compile MinePilot NeoForge 1.21.1 JAR without Gradle")
    ap.add_argument("--prism-dir", help="Path to PrismLauncher data directory")
    ap.add_argument("--libs-dir", help="Path to Minecraft/NeoForge libraries directory")
    ap.add_argument("--baritone-jar", help="Path to baritone-api-neoforge-1.11.3.jar")
    ap.add_argument("--javac", help="Path to JDK 21 javac executable")
    ap.add_argument("--out", default=str(OUT_JAR), help="Output JAR path")
    args = ap.parse_args()

    prism_root = Path(args.prism_dir) if args.prism_dir else find_default_prism_root()
    libs_dir = Path(args.libs_dir) if args.libs_dir else (prism_root / "libraries" if prism_root else None)
    if not libs_dir or not libs_dir.exists():
        raise FileNotFoundError("Could not locate libraries dir. Pass --libs-dir or build with Gradle.")

    baritone_jar = Path(args.baritone_jar) if args.baritone_jar else find_baritone_jar(prism_root)
    if not baritone_jar or not baritone_jar.exists():
        raise FileNotFoundError("Could not locate baritone-api-neoforge jar. Pass --baritone-jar.")

    javac = args.javac or find_javac(prism_root)
    cp = collect_classpath(libs_dir, baritone_jar)
    java_files = sorted(str(p) for p in SRC_ROOT.rglob("*.java"))
    if not java_files:
        raise RuntimeError(f"No .java files found under {SRC_ROOT}")

    if OUT_CLASSES.exists():
        shutil.rmtree(OUT_CLASSES)
    OUT_CLASSES.mkdir(parents=True, exist_ok=True)
    out_jar = Path(args.out)
    out_jar.parent.mkdir(parents=True, exist_ok=True)

    argfile = REPO_ROOT / "build_tmp" / "javac_args.txt"
    sep = ";" if os.name == "nt" else ":"
    with open(argfile, "w", encoding="utf-8") as f:
        f.write("--release\n21\n-encoding\nUTF-8\n-proc:none\n-cp\n")
        f.write('"' + sep.join(cp).replace("\\", "/") + '"\n')
        f.write("-d\n")
        f.write('"' + str(OUT_CLASSES).replace("\\", "/") + '"\n')
        for jf in java_files:
            f.write('"' + jf.replace("\\", "/") + '"\n')

    print(f"Compiling {len(java_files)} Java files against {len(cp)} jars using {javac}...")
    res = subprocess.run([javac, f"@{argfile}"], capture_output=True, text=True)
    if res.stdout:
        print(res.stdout)
    if res.stderr:
        print(res.stderr)
    if res.returncode != 0:
        return res.returncode

    toml_src = (RES_ROOT / "META-INF" / "neoforge.mods.toml").read_text(encoding="utf-8")
    toml_rendered = toml_src.replace("${mod_version}", MOD_VERSION)

    with zipfile.ZipFile(out_jar, "w", zipfile.ZIP_DEFLATED) as zf:
        zf.writestr("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\r\n\r\n")
        zf.writestr("META-INF/neoforge.mods.toml", toml_rendered)
        for cls in sorted(OUT_CLASSES.rglob("*")):
            if cls.is_file():
                zf.write(cls, cls.relative_to(OUT_CLASSES).as_posix())

    print(f"SUCCESS! Built {out_jar} ({out_jar.stat().st_size} bytes)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
