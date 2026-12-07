#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"

export ORG_GRADLE_JVMARGS="${ORG_GRADLE_JVMARGS:--Xmx2560M -XX:MaxMetaspaceSize=768M}"

exec python3 - "$REPO_ROOT" "$@" <<'PYEOF'
import argparse
import dataclasses
import decimal
import gzip
import json
import os
import platform
import re
import shutil
import subprocess
import sys
import tempfile
import zipfile
from pathlib import Path
from typing import Any, Dict, List, Optional, Tuple


GALLERY_MAX_GLIDE_DEX_INCREASE_BYTES = 102400  # 100 KiB
GALLERY_MAX_GLIDE_DEX_INCREASE_PERCENT = 10.0
FLICKR_WARN_TOTAL_DEX_INCREASE_BYTES = 256000  # 250 KiB
FLICKR_MAX_TOTAL_DEX_INCREASE_BYTES = 307200   # 300 KiB
IOS_MAX_STRIPPED_BYTES = 8388608               # 8.0 MiB
WASMJS_TARGET_GZIP_BYTES = 512000              # 500 KB
WASMJS_MAX_INCREASE_PERCENT = 10.0

SAMPLE_CONFIGS = {
    "gallery": {
        "module": ":samples:gallery",
        "gradle_task": ":samples:gallery:assembleRelease",
        "apk_dir": "samples/gallery/build/outputs/apk/release",
        "mapping_file": "samples/gallery/build/outputs/mapping/release/mapping.txt",
    },
    "flickr": {
        "module": ":samples:flickr",
        "gradle_task": ":samples:flickr:assembleRelease",
        "apk_dir": "samples/flickr/build/outputs/apk/release",
        "mapping_file": "samples/flickr/build/outputs/mapping/release/mapping.txt",
    },
}


def fail(msg: str) -> None:
    print(f"ERROR: {msg}", file=sys.stderr)
    sys.exit(1)


def is_github_actions() -> bool:
    return os.environ.get("GITHUB_ACTIONS", "").lower() == "true"


def emit_warning(msg: str, annotation_file: str = "footprint-baseline.json") -> None:
    print(f"WARNING: {msg}")
    if is_github_actions():
        print(f"::warning file={annotation_file}::{msg}")


def emit_error(msg: str, annotation_file: str = "footprint-baseline.json") -> None:
    print(f"FAIL: {msg}", file=sys.stderr)
    if is_github_actions():
        print(f"::error file={annotation_file}::{msg}")


def read_glide_version(repo_root: Path) -> str:
    props_file = repo_root / "gradle.properties"
    if not props_file.is_file():
        return "unknown"
    for line in props_file.read_text(encoding="utf-8").splitlines():
        stripped = line.strip()
        if not stripped or stripped.startswith("#") or "=" not in stripped:
            continue
        k, v = stripped.split("=", 1)
        if k.strip() == "VERSION_NAME":
            return v.strip() or "unknown"
    return "unknown"


def read_git_short_sha(repo_root: Path) -> str:
    try:
        res = subprocess.run(
            ["git", "rev-parse", "--short", "HEAD"],
            cwd=str(repo_root),
            capture_output=True,
            text=True,
            check=False,
        )
        if res.returncode == 0 and res.stdout.strip():
            return res.stdout.strip()
    except OSError:
        pass
    return "unknown"


def parse_local_properties_sdk_dir(repo_root: Path) -> Optional[Path]:
    local_props = repo_root / "local.properties"
    if not local_props.is_file():
        return None
    for line in local_props.read_text(encoding="utf-8").splitlines():
        stripped = line.strip()
        if not stripped or stripped.startswith("#") or "=" not in stripped:
            continue
        k, v = stripped.split("=", 1)
        if k.strip() == "sdk.dir":
            val = v.strip().replace("\\:", ":").replace("\\\\", "\\")
            if val:
                return Path(val)
    return None


def version_sort_key(name: str) -> Tuple[List[int], str]:
    parts = []
    for tok in name.split("."):
        try:
            parts.append(int(tok))
        except ValueError:
            parts.append(-1)
    return (parts, name)


def locate_apkanalyzer(repo_root: Path, explicit_path: Optional[str] = None) -> Path:
    exe_name = "apkanalyzer.bat" if platform.system().lower().startswith("win") else "apkanalyzer"
    if explicit_path:
        p = Path(explicit_path)
        if p.is_file() and os.access(p, os.X_OK):
            return p
        fail(f"Explicit --apkanalyzer path is not an executable file: {explicit_path}")

    sdk_candidates: List[Path] = []
    for env_key in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        val = os.environ.get(env_key, "").strip()
        if val:
            sdk_candidates.append(Path(val))
    prop_sdk = parse_local_properties_sdk_dir(repo_root)
    if prop_sdk is not None:
        sdk_candidates.append(prop_sdk)
    sdk_candidates.append(Path("/opt/android-sdk"))

    for sdk_root in sdk_candidates:
        if not sdk_root.is_dir():
            continue
        latest_exe = sdk_root / "cmdline-tools" / "latest" / "bin" / exe_name
        if latest_exe.is_file() and os.access(latest_exe, os.X_OK):
            return latest_exe
        cmdline_tools = sdk_root / "cmdline-tools"
        if cmdline_tools.is_dir():
            version_dirs = [
                d for d in cmdline_tools.iterdir() if d.is_dir() and d.name != "latest"
            ]
            version_dirs.sort(key=lambda d: version_sort_key(d.name), reverse=True)
            for v_dir in version_dirs:
                cand = v_dir / "bin" / exe_name
                if cand.is_file() and os.access(cand, os.X_OK):
                    return cand
        legacy_exe = sdk_root / "tools" / "bin" / exe_name
        if legacy_exe.is_file() and os.access(legacy_exe, os.X_OK):
            return legacy_exe

    which_path = shutil.which(exe_name)
    if which_path:
        return Path(which_path)

    fail(
        f"Could not locate {exe_name} via ANDROID_HOME, ANDROID_SDK_ROOT, "
        "local.properties sdk.dir, /opt/android-sdk, or PATH."
    )
    raise AssertionError("unreachable")


def locate_diffuse(explicit_path: Optional[str] = None) -> Optional[Path]:
    cand = explicit_path or os.environ.get("DIFFUSE_BIN", "").strip()
    if cand:
        p = Path(cand)
        if p.is_file() and os.access(p, os.X_OK):
            return p
        emit_warning(f"Ignoring non-executable diffuse path: {cand}")
        return None
    which_path = shutil.which("diffuse")
    if which_path:
        return Path(which_path)
    return None


def find_single_release_apk(apk_dir: Path) -> Optional[Path]:
    if not apk_dir.is_dir():
        return None
    all_apks = sorted(p for p in apk_dir.iterdir() if p.is_file() and p.name.endswith(".apk"))
    if not all_apks:
        return None
    signed = [p for p in all_apks if not p.name.endswith("-unsigned.apk")]
    candidates = signed if signed else all_apks
    if len(candidates) != 1:
        fail(f"Expected exactly 1 release APK in {apk_dir}, found: {[p.name for p in candidates]}")
    return candidates[0]


def ensure_apks_built(
    repo_root: Path,
    force_build: bool,
    skip_build: bool,
    init_script: Optional[str],
    extra_gradle_args: List[str],
) -> Dict[str, Tuple[Path, Path]]:
    resolved: Dict[str, Tuple[Path, Path]] = {}
    missing: List[str] = []

    for key, cfg in SAMPLE_CONFIGS.items():
        apk_dir = repo_root / cfg["apk_dir"]
        mapping_file = repo_root / cfg["mapping_file"]
        apk_file = find_single_release_apk(apk_dir)
        if apk_file is None or not apk_file.is_file() or apk_file.stat().st_size == 0:
            missing.append(f"{key} release APK in {apk_dir}")
        elif not mapping_file.is_file() or mapping_file.stat().st_size == 0:
            missing.append(f"{key} mapping.txt at {mapping_file}")
        else:
            resolved[key] = (apk_file, mapping_file)

    if skip_build and missing:
        fail("Missing release APK/mapping outputs under --skip-build:\n - " + "\n - ".join(missing))

    if force_build or missing:
        gradlew = repo_root / "gradlew"
        if not gradlew.is_file():
            fail(f"Missing Gradle wrapper: {gradlew}")
        cmd = [
            str(gradlew),
            SAMPLE_CONFIGS["gallery"]["gradle_task"],
            SAMPLE_CONFIGS["flickr"]["gradle_task"],
        ]
        if init_script:
            cmd.extend(["--init-script", init_script])
        cmd.extend(extra_gradle_args)
        print(f"Building release sample APKs: {' '.join(cmd)}")
        proc = subprocess.run(cmd, cwd=str(repo_root), check=False)
        if proc.returncode != 0:
            fail(f"Gradle build failed with exit code {proc.returncode}")

        resolved.clear()
        for key, cfg in SAMPLE_CONFIGS.items():
            apk_dir = repo_root / cfg["apk_dir"]
            mapping_file = repo_root / cfg["mapping_file"]
            apk_file = find_single_release_apk(apk_dir)
            if apk_file is None or not apk_file.is_file() or apk_file.stat().st_size == 0:
                fail(f"Missing release APK in {apk_dir} after Gradle build")
            if not mapping_file.is_file() or mapping_file.stat().st_size == 0:
                fail(f"Missing R8 mapping file {mapping_file} after Gradle build")
            resolved[key] = (apk_file, mapping_file)

    return resolved


def measure_uncompressed_dex_bytes(apk_file: Path) -> int:
    dex_pattern = re.compile(r"^classes\d*\.dex$")
    total_bytes = 0
    found = 0
    with zipfile.ZipFile(apk_file, "r") as zf:
        for info in zf.infolist():
            if dex_pattern.match(info.filename):
                total_bytes += info.file_size
                found += 1
    if found == 0:
        fail(f"No classes*.dex entries found inside APK: {apk_file}")
    return total_bytes


def run_apkanalyzer(apkanalyzer_exe: Path, args: List[str]) -> str:
    cmd = [str(apkanalyzer_exe)] + args
    proc = subprocess.run(cmd, capture_output=True, text=True, check=False)
    if proc.returncode != 0:
        fail(
            f"apkanalyzer command failed (exit={proc.returncode}): {' '.join(cmd)}\n"
            f"{proc.stdout}\n{proc.stderr}"
        )
    return proc.stdout


def parse_dex_references(output: str, apk_file: Path) -> int:
    total = 0
    matched = 0
    for line in output.splitlines():
        stripped = line.strip()
        if not stripped:
            continue
        parts = stripped.split()
        if len(parts) >= 2 and parts[0].endswith(".dex"):
            try:
                total += int(parts[1])
                matched += 1
            except ValueError:
                pass
    if matched == 0:
        fail(f"Failed to parse apkanalyzer dex references output for {apk_file}:\n{output}")
    return total


def parse_dex_packages(output: str, apk_file: Path) -> Dict[str, int]:
    pkg_sizes: Dict[str, int] = {}
    line_re = re.compile(r"^P\s+d\s+\d+\s+\d+\s+(\d+)\s+(.+?)\s*$")
    for line in output.splitlines():
        m = line_re.match(line.strip())
        if not m:
            continue
        size_bytes = int(m.group(1))
        pkg_name = m.group(2).strip()
        pkg_sizes[pkg_name] = size_bytes

    if "com.bumptech.glide" not in pkg_sizes or pkg_sizes["com.bumptech.glide"] <= 0:
        fail(
            f"com.bumptech.glide defined DEX size is missing or 0 in {apk_file}; "
            "verify --proguard-mappings was applied."
        )
    return pkg_sizes


def measure_android_sample(
    repo_root: Path,
    sample_key: str,
    apk_file: Path,
    mapping_file: Path,
    apkanalyzer_exe: Path,
) -> Dict[str, Any]:
    apk_size = apk_file.stat().st_size
    total_dex_bytes = measure_uncompressed_dex_bytes(apk_file)

    refs_out = run_apkanalyzer(apkanalyzer_exe, ["dex", "references", str(apk_file)])
    dex_method_count = parse_dex_references(refs_out, apk_file)

    pkgs_out = run_apkanalyzer(
        apkanalyzer_exe,
        [
            "dex",
            "packages",
            "--defined-only",
            "--proguard-mappings",
            str(mapping_file),
            str(apk_file),
        ],
    )
    pkg_sizes = parse_dex_packages(pkgs_out, apk_file)

    glide_bytes = pkg_sizes["com.bumptech.glide"]
    kotlin_bytes = pkg_sizes.get("kotlin", 0)
    kotlinx_bytes = pkg_sizes.get("kotlinx", 0)
    okio_bytes = pkg_sizes.get("okio", 0)
    kmp_runtime_bytes = kotlin_bytes + kotlinx_bytes + okio_bytes

    try:
        apk_rel = str(apk_file.relative_to(repo_root)).replace("\\", "/")
    except ValueError:
        apk_rel = str(apk_file)

    return {
        "module": SAMPLE_CONFIGS[sample_key]["module"],
        "apkFile": apk_rel,
        "apkSizeBytes": apk_size,
        "totalDexSizeBytes": total_dex_bytes,
        "dexMethodCount": dex_method_count,
        "glideDexSizeBytes": glide_bytes,
        "kotlinKmpRuntimeDexSizeBytes": kmp_runtime_bytes,
        "kotlinKmpRuntimeBreakdown": {
            "kotlin": kotlin_bytes,
            "kotlinx": kotlinx_bytes,
            "okio": okio_bytes,
        },
    }


def find_ios_arm64_binary(xcframework_path: Path) -> Path:
    if not xcframework_path.exists():
        fail(f"iOS XCFramework path does not exist: {xcframework_path}")
    if xcframework_path.is_file():
        return xcframework_path

    # Locate ios-arm64* slice (excluding simulator slices)
    slice_dirs = [
        d
        for d in sorted(xcframework_path.iterdir())
        if d.is_dir() and d.name.startswith("ios-arm64") and "simulator" not in d.name
    ]
    if (xcframework_path / "ios-arm64").is_dir():
        search_root = xcframework_path / "ios-arm64"
    elif slice_dirs:
        search_root = slice_dirs[0]
    else:
        search_root = xcframework_path

    # 1. Check *.framework/<stem>
    for fw_dir in sorted(search_root.glob("*.framework")):
        if fw_dir.is_dir():
            stem = fw_dir.stem
            cand = fw_dir / stem
            if cand.is_file():
                return cand

    # 2. Check *.a / *.dylib
    for ext in ("*.a", "*.dylib"):
        matches = sorted(p for p in search_root.rglob(ext) if p.is_file())
        if matches:
            return matches[0]

    # 3. Check largest regular non-metadata file
    ignored_exts = {".plist", ".h", ".hpp", ".modulemap", ".swiftinterface", ".txt", ".json", ".md"}
    candidates = [
        p
        for p in search_root.rglob("*")
        if p.is_file()
        and p.suffix.lower() not in ignored_exts
        and p.name != "Info.plist"
    ]
    if not candidates:
        fail(f"No binary artifact found inside iOS XCFramework path: {xcframework_path}")
    candidates.sort(key=lambda p: p.stat().st_size, reverse=True)
    return candidates[0]


def measure_ios_xcframework(xcframework_path: Path) -> Dict[str, Any]:
    binary = find_ios_arm64_binary(xcframework_path)
    raw_bytes = binary.stat().st_size
    stripped_bytes = raw_bytes
    stripped_with_tool = False
    strip_command_used: Optional[str] = None

    with tempfile.TemporaryDirectory() as tmp_dir:
        tmp_copy = Path(tmp_dir) / binary.name

        strip_cmds: List[List[str]] = []
        if platform.system().lower() == "darwin":
            if shutil.which("strip"):
                strip_cmds.append(["strip", "-S", "-x", str(tmp_copy)])
                strip_cmds.append(["strip", "-S", str(tmp_copy)])
        else:
            if shutil.which("llvm-strip"):
                strip_cmds.append(["llvm-strip", "--strip-debug", str(tmp_copy)])
            if shutil.which("strip"):
                strip_cmds.append(["strip", "--strip-debug", str(tmp_copy)])

        for cmd in strip_cmds:
            shutil.copy2(binary, tmp_copy)
            os.chmod(tmp_copy, 0o700)
            proc = subprocess.run(cmd, capture_output=True, text=True, check=False)
            if proc.returncode == 0 and tmp_copy.is_file() and tmp_copy.stat().st_size > 0:
                stripped_bytes = tmp_copy.stat().st_size
                stripped_with_tool = True
                strip_command_used = " ".join(cmd[:-1])
                break

    if stripped_with_tool:
        print(
            f"INFO: iOS binary strip succeeded via `{strip_command_used}` "
            f"(raw={raw_bytes} B -> stripped={stripped_bytes} B).",
            file=sys.stderr,
        )
    else:
        print(
            f"INFO: iOS binary strip unavailable or failed; using raw size "
            f"(raw={raw_bytes} B, strippedWithTool=false).",
            file=sys.stderr,
        )

    return {
        "enabled": True,
        "maxStrippedBytes": IOS_MAX_STRIPPED_BYTES,
        "strippedBytes": stripped_bytes,
        "rawBytes": raw_bytes,
        "binaryName": binary.name,
        "strippedWithTool": stripped_with_tool,
    }


def measure_wasmjs_bundle(bundle_dir: Path) -> Dict[str, Any]:
    if not bundle_dir.is_dir():
        fail(f"WasmJs bundle directory does not exist: {bundle_dir}")

    extensions = {".js", ".mjs", ".wasm"}
    files = sorted(
        p for p in bundle_dir.rglob("*") if p.is_file() and p.suffix.lower() in extensions
    )
    if not files:
        fail(f"No .js/.mjs/.wasm files found in WasmJs bundle directory: {bundle_dir}")

    raw_bytes = 0
    gzip_bytes = 0
    for f in files:
        data = f.read_bytes()
        raw_bytes += len(data)
        gzip_bytes += len(gzip.compress(data, compresslevel=9, mtime=0))

    return {
        "enabled": True,
        "targetGzipBytes": WASMJS_TARGET_GZIP_BYTES,
        "maxIncreasePercent": WASMJS_MAX_INCREASE_PERCENT,
        "gzipBytes": gzip_bytes,
        "rawBytes": raw_bytes,
        "fileCount": len(files),
    }


def format_delta(cur: int, base: Optional[int]) -> str:
    if base is None:
        return "n/a"
    diff = cur - base
    sign = "+" if diff >= 0 else ""
    if base > 0:
        pct = (diff / base) * 100.0
        return f"{sign}{diff:,} ({sign}{pct:.2f}%)"
    return f"{sign}{diff:,}"


def render_comparison_markdown(
    current: Dict[str, Any],
    baseline: Optional[Dict[str, Any]],
    findings: List[Tuple[str, str]],
    diffuse_outputs: List[Tuple[str, str]],
) -> str:
    lines: List[str] = []
    lines.append("## Android & KMP Binary Footprint Report")
    lines.append("")
    if baseline:
        lines.append(
            f"- Glide version: `{current.get('glideVersion', 'unknown')}` "
            f"(baseline commit `{baseline.get('baselineCommit', 'unknown')}`, "
            f"current commit `{current.get('baselineCommit', 'unknown')}`)"
        )
    else:
        lines.append(
            f"- Glide version: `{current.get('glideVersion', 'unknown')}` "
            f"(commit `{current.get('baselineCommit', 'unknown')}`)"
        )
    lines.append("")
    lines.append("| Sample | Metric | Baseline | Current | Delta |")
    lines.append("| --- | --- | ---: | ---: | ---: |")

    base_samples = (baseline or {}).get("samples", {})
    cur_samples = current.get("samples", {})
    metric_specs = [
        ("apkSizeBytes", "APK size (bytes)"),
        ("totalDexSizeBytes", "Total DEX size (bytes)"),
        ("dexMethodCount", "DEX method refs"),
        ("glideDexSizeBytes", "Glide DEX size (bytes)"),
        ("kotlinKmpRuntimeDexSizeBytes", "Kotlin/KMP runtime DEX (bytes)"),
        ("breakdown.kotlin", "  kotlin DEX (bytes)"),
        ("breakdown.kotlinx", "  kotlinx DEX (bytes)"),
        ("breakdown.okio", "  okio DEX (bytes)"),
    ]

    for sample_key in ("gallery", "flickr"):
        cur_s = cur_samples.get(sample_key, {})
        base_s = base_samples.get(sample_key, {}) if base_samples else {}
        for m_key, m_label in metric_specs:
            if m_key.startswith("breakdown."):
                sub = m_key.split(".", 1)[1]
                cur_val = cur_s.get("kotlinKmpRuntimeBreakdown", {}).get(sub, 0)
                base_val = (
                    base_s.get("kotlinKmpRuntimeBreakdown", {}).get(sub)
                    if base_s
                    else None
                )
            else:
                cur_val = cur_s.get(m_key, 0)
                base_val = base_s.get(m_key) if base_s else None
            base_str = f"{base_val:,}" if base_val is not None else "-"
            lines.append(
                f"| `{sample_key}` | {m_label} | {base_str} | {cur_val:,} | {format_delta(cur_val, base_val)} |"
            )

    ios_cur = current.get("iosArm64Xcframework", {})
    if ios_cur.get("enabled"):
        ios_base = (baseline or {}).get("iosArm64Xcframework", {})
        base_ios_val = ios_base.get("strippedBytes") if ios_base.get("enabled") else None
        cur_ios_val = ios_cur.get("strippedBytes", 0)
        base_str = f"{base_ios_val:,}" if base_ios_val is not None else "-"
        lines.append(
            f"| `iosArm64` | Stripped XCFramework (bytes) | {base_str} | {cur_ios_val:,} | {format_delta(cur_ios_val, base_ios_val)} |"
        )
        if isinstance(ios_cur.get("rawBytes"), int):
            raw_val = ios_cur["rawBytes"]
            stripped_flag = ios_cur.get("strippedWithTool")
            strip_note = (
                f"strippedWithTool={str(stripped_flag).lower()}"
                if isinstance(stripped_flag, bool)
                else "n/a"
            )
            lines.append(
                f"| `iosArm64` | Raw XCFramework (bytes) | - | {raw_val:,} | {strip_note} |"
            )

    wasm_cur = current.get("wasmJsBundle", {})
    if wasm_cur.get("enabled"):
        wasm_base = (baseline or {}).get("wasmJsBundle", {})
        base_wasm_val = wasm_base.get("gzipBytes") if wasm_base.get("enabled") else None
        cur_wasm_val = wasm_cur.get("gzipBytes", 0)
        base_str = f"{base_wasm_val:,}" if base_wasm_val is not None else "-"
        lines.append(
            f"| `wasmJs` | Gzipped bundle (bytes) | {base_str} | {cur_wasm_val:,} | {format_delta(cur_wasm_val, base_wasm_val)} |"
        )

    if findings:
        lines.append("")
        lines.append("### Budget Checks")
        for level, msg in findings:
            lines.append(f"- **{level}**: {msg}")

    if diffuse_outputs:
        lines.append("")
        lines.append("### Diffuse APK Diff")
        for sample_key, diff_txt in diffuse_outputs:
            lines.append(f"<details><summary>diffuse diff: {sample_key}</summary>")
            lines.append("")
            lines.append("```text")
            lines.append(diff_txt.rstrip())
            lines.append("```")
            lines.append("</details>")

    lines.append("")
    return "\n".join(lines)


def evaluate_thresholds(
    current: Dict[str, Any], baseline: Dict[str, Any]
) -> Tuple[List[Tuple[str, str]], bool]:
    findings: List[Tuple[str, str]] = []
    failed = False

    cur_samples = current.get("samples", {})
    base_samples = baseline.get("samples", {})
    for req in ("gallery", "flickr"):
        if req not in cur_samples:
            fail(f"Current measurement JSON is missing samples.{req}")
        if req not in base_samples:
            fail(f"Baseline JSON is missing samples.{req}")

    # 1. Gallery Glide DEX budget: <= +100 KB (102400) AND <= +10.0%
    thresholds_cfg = baseline.get("thresholds", {})
    gallery_cfg = thresholds_cfg.get("gallery", {})
    max_gallery_bytes = int(
        gallery_cfg.get("maxGlideDexIncreaseBytes", GALLERY_MAX_GLIDE_DEX_INCREASE_BYTES)
    )
    max_gallery_pct = decimal.Decimal(
        str(gallery_cfg.get("maxGlideDexIncreasePercent", GALLERY_MAX_GLIDE_DEX_INCREASE_PERCENT))
    )

    g_base = int(base_samples["gallery"]["glideDexSizeBytes"])
    g_cur = int(cur_samples["gallery"]["glideDexSizeBytes"])
    g_delta = g_cur - g_base
    if g_base <= 0:
        fail(f"Baseline samples.gallery.glideDexSizeBytes must be > 0 (got {g_base})")
    g_pct_dec = (decimal.Decimal(g_delta) * decimal.Decimal(100)) / decimal.Decimal(g_base)

    gallery_over_bytes = g_delta > max_gallery_bytes
    gallery_over_pct = (
        decimal.Decimal(g_delta) * decimal.Decimal(100)
        > decimal.Decimal(g_base) * max_gallery_pct
    )
    if gallery_over_bytes or gallery_over_pct:
        failed = True
        reasons = []
        if gallery_over_bytes:
            reasons.append(f"+{g_delta} B > +{max_gallery_bytes} B (+100 KB)")
        if gallery_over_pct:
            reasons.append(f"+{g_pct_dec:.2f}% > +{max_gallery_pct}%")
        msg = (
            f":samples:gallery glideDexSizeBytes regression ({g_base} -> {g_cur}): "
            + "; ".join(reasons)
        )
        emit_error(msg)
        findings.append(("FAIL", msg))
    else:
        findings.append(
            (
                "PASS",
                f":samples:gallery glideDexSizeBytes {g_base} -> {g_cur} "
                f"(delta {g_delta:+} B / {g_pct_dec:+.2f}%, cap +{max_gallery_bytes} B & +{max_gallery_pct}%)",
            )
        )

    # 2. Flickr total DEX budget: warn > +250 KB (256000), fail > +300 KB (307200)
    flickr_cfg = thresholds_cfg.get("flickr", {})
    warn_flickr_bytes = int(
        flickr_cfg.get("warnTotalDexIncreaseBytes", FLICKR_WARN_TOTAL_DEX_INCREASE_BYTES)
    )
    max_flickr_bytes = int(
        flickr_cfg.get("maxTotalDexIncreaseBytes", FLICKR_MAX_TOTAL_DEX_INCREASE_BYTES)
    )

    f_base = int(base_samples["flickr"]["totalDexSizeBytes"])
    f_cur = int(cur_samples["flickr"]["totalDexSizeBytes"])
    f_delta = f_cur - f_base
    if f_delta > max_flickr_bytes:
        failed = True
        msg = (
            f":samples:flickr totalDexSizeBytes regression ({f_base} -> {f_cur}): "
            f"+{f_delta} B > +{max_flickr_bytes} B (+300 KB hard limit)"
        )
        emit_error(msg)
        findings.append(("FAIL", msg))
    elif f_delta > warn_flickr_bytes:
        msg = (
            f":samples:flickr totalDexSizeBytes warning ({f_base} -> {f_cur}): "
            f"+{f_delta} B > +{warn_flickr_bytes} B (+250 KB warn, <= +{max_flickr_bytes} B fail)"
        )
        emit_warning(msg)
        findings.append(("WARN", msg))
    else:
        findings.append(
            (
                "PASS",
                f":samples:flickr totalDexSizeBytes {f_base} -> {f_cur} "
                f"(delta {f_delta:+} B, warn +{warn_flickr_bytes} B / fail +{max_flickr_bytes} B)",
            )
        )

    # 3. Phase 2 iOS arm64 XCFramework hook
    ios_cur = current.get("iosArm64Xcframework", {})
    if ios_cur.get("enabled"):
        ios_base = baseline.get("iosArm64Xcframework", {})
        max_ios = int(
            ios_base.get(
                "maxStrippedBytes",
                ios_cur.get("maxStrippedBytes", IOS_MAX_STRIPPED_BYTES),
            )
        )
        stripped_bytes = int(ios_cur.get("strippedBytes", -1))
        if stripped_bytes < 0:
            fail("iosArm64Xcframework.enabled=true requires integer strippedBytes")
        limit_mb_str = f"{max_ios / (1024 * 1024):.1f} MB limit"
        detail_parts: List[str] = []
        raw_bytes = ios_cur.get("rawBytes")
        stripped_with_tool = ios_cur.get("strippedWithTool")
        if isinstance(raw_bytes, int) and raw_bytes >= 0:
            detail_parts.append(f"raw {raw_bytes} B")
        if isinstance(stripped_with_tool, bool):
            detail_parts.append(f"strippedWithTool={str(stripped_with_tool).lower()}")
        detail_suffix = f" ({', '.join(detail_parts)})" if detail_parts else ""

        if stripped_bytes > max_ios:
            failed = True
            msg = (
                f"iOS arm64 XCFramework stripped size {stripped_bytes} B > "
                f"{max_ios} B ({limit_mb_str}){detail_suffix}"
            )
            emit_error(msg)
            findings.append(("FAIL", msg))
        else:
            findings.append(
                (
                    "PASS",
                    f"iOS arm64 XCFramework stripped size {stripped_bytes} B <= "
                    f"{max_ios} B ({limit_mb_str}){detail_suffix}",
                )
            )

    # 4. Phase 3 WasmJs production bundle hook
    wasm_cur = current.get("wasmJsBundle", {})
    if wasm_cur.get("enabled"):
        wasm_base = baseline.get("wasmJsBundle", {})
        target_gzip = int(
            wasm_base.get(
                "targetGzipBytes",
                wasm_cur.get("targetGzipBytes", WASMJS_TARGET_GZIP_BYTES),
            )
        )
        max_inc_pct = decimal.Decimal(
            str(
                wasm_base.get(
                    "maxIncreasePercent",
                    wasm_cur.get("maxIncreasePercent", WASMJS_MAX_INCREASE_PERCENT),
                )
            )
        )
        cur_gzip = int(wasm_cur.get("gzipBytes", -1))
        if cur_gzip < 0:
            fail("wasmJsBundle.enabled=true requires integer gzipBytes")

        wasm_reasons: List[str] = []
        if cur_gzip > target_gzip:
            wasm_reasons.append(f"{cur_gzip} B > {target_gzip} B (500 KB target)")

        if wasm_base.get("enabled") and int(wasm_base.get("gzipBytes", 0)) > 0:
            base_gzip = int(wasm_base["gzipBytes"])
            w_delta = cur_gzip - base_gzip
            w_pct = (decimal.Decimal(w_delta) * decimal.Decimal(100)) / decimal.Decimal(base_gzip)
            if decimal.Decimal(w_delta) * decimal.Decimal(100) > decimal.Decimal(base_gzip) * max_inc_pct:
                wasm_reasons.append(f"+{w_pct:.2f}% > +{max_inc_pct}% over baseline ({base_gzip} B)")

        if wasm_reasons:
            failed = True
            msg = "wasmJsBundle footprint regression: " + "; ".join(wasm_reasons)
            emit_error(msg)
            findings.append(("FAIL", msg))
        else:
            findings.append(
                (
                    "PASS",
                    f"wasmJsBundle gzip size {cur_gzip} B <= {target_gzip} B",
                )
            )

    return findings, failed


def run_diffuse_diffs(
    diffuse_bin: Path,
    baseline_apk_dir: Path,
    apk_paths: Dict[str, Path],
) -> List[Tuple[str, str]]:
    outputs: List[Tuple[str, str]] = []
    if not baseline_apk_dir.is_dir():
        emit_warning(f"--baseline-apk-dir does not exist: {baseline_apk_dir}; skipping diffuse diff.")
        return outputs

    for sample_key, cur_apk in apk_paths.items():
        candidates = [
            baseline_apk_dir / f"{sample_key}-release.apk",
            baseline_apk_dir / sample_key / f"{sample_key}-release.apk",
            baseline_apk_dir / cur_apk.name,
        ]
        base_apk = next((c for c in candidates if c.is_file()), None)
        if base_apk is None:
            sample_subdir = baseline_apk_dir / sample_key
            if sample_subdir.is_dir():
                apks = sorted(p for p in sample_subdir.iterdir() if p.is_file() and p.name.endswith(".apk"))
                signed = [p for p in apks if not p.name.endswith("-unsigned.apk")]
                pick = signed or apks
                if pick:
                    base_apk = pick[0]
        if base_apk is None:
            emit_warning(f"No baseline APK for {sample_key} in {baseline_apk_dir}; skipping diffuse diff.")
            continue

        proc = subprocess.run(
            [str(diffuse_bin), "diff", str(base_apk), str(cur_apk)],
            capture_output=True,
            text=True,
            check=False,
        )
        if proc.returncode != 0:
            emit_warning(
                f"diffuse diff failed for {sample_key} (exit={proc.returncode}): {proc.stderr.strip()}"
            )
            continue
        outputs.append((sample_key, proc.stdout))
    return outputs


def append_github_step_summary(markdown: str) -> None:
    summary_path = os.environ.get("GITHUB_STEP_SUMMARY", "").strip()
    if not summary_path:
        return
    p = Path(summary_path)
    p.parent.mkdir(parents=True, exist_ok=True)
    needs_nl = p.is_file() and p.stat().st_size > 0 and not p.read_text(encoding="utf-8").endswith("\n")
    with p.open("a", encoding="utf-8") as fh:
        if needs_nl:
            fh.write("\n")
        fh.write(markdown)


def main() -> None:
    parser = argparse.ArgumentParser(
        description="Measure Glide Android APK/DEX and KMP footprint metrics and enforce thresholds."
    )
    parser.add_argument("repo_root", help=argparse.SUPPRESS)
    build_grp = parser.add_mutually_exclusive_group()
    build_grp.add_argument(
        "--build",
        action="store_true",
        help="Force building :samples:gallery:assembleRelease and :samples:flickr:assembleRelease.",
    )
    build_grp.add_argument(
        "--skip-build",
        action="store_true",
        help="Fail fast if release APKs or mapping.txt files are missing instead of running Gradle.",
    )
    parser.add_argument("--baseline", help="Path to baseline JSON (e.g. footprint-baseline.json).")
    parser.add_argument(
        "--check",
        action="store_true",
        help="Enforce footprint regression budgets against --baseline.",
    )
    parser.add_argument("--output", help="Write current measurement JSON to this path.")
    parser.add_argument(
        "--write-baseline",
        help="Write/update baseline JSON at this path (preserving existing buildVelocity if present).",
    )
    parser.add_argument(
        "--current-json",
        help="Load current metrics JSON from file instead of inspecting APKs (for deterministic tests).",
    )
    parser.add_argument(
        "--ios-xcframework",
        help="Phase 2 hook: path to iOS arm64 .xcframework directory or binary file.",
    )
    parser.add_argument(
        "--wasmjs-bundle-dir",
        help="Phase 3 hook: path to wasmJs production bundle directory.",
    )
    parser.add_argument("--baseline-apk-dir", help="Optional directory with baseline release APKs for diffuse.")
    parser.add_argument("--diffuse-bin", help="Optional path to diffuse CLI binary.")
    parser.add_argument("--apkanalyzer", help="Optional explicit path to apkanalyzer.")
    parser.add_argument("--init-script", help="Optional Gradle init script path.")
    parser.add_argument(
        "--gradle-arg",
        action="append",
        default=[],
        help="Extra argument forwarded to ./gradlew if a build runs.",
    )

    args = parser.parse_args()
    repo_root = Path(args.repo_root).resolve()

    if args.check and not args.baseline:
        fail("--check requires --baseline <file>")

    apk_paths_only: Dict[str, Path] = {}
    if args.current_json:
        cur_path = Path(args.current_json)
        if not cur_path.is_file():
            fail(f"--current-json file does not exist: {cur_path}")
        current = json.loads(cur_path.read_text(encoding="utf-8"))
    else:
        apkanalyzer_exe = locate_apkanalyzer(repo_root, args.apkanalyzer)
        resolved_apks = ensure_apks_built(
            repo_root=repo_root,
            force_build=args.build,
            skip_build=args.skip_build,
            init_script=args.init_script,
            extra_gradle_args=args.gradle_arg,
        )
        apk_paths_only = {k: v[0] for k, v in resolved_apks.items()}

        samples_data = {}
        for sample_key in ("gallery", "flickr"):
            apk_file, mapping_file = resolved_apks[sample_key]
            samples_data[sample_key] = measure_android_sample(
                repo_root=repo_root,
                sample_key=sample_key,
                apk_file=apk_file,
                mapping_file=mapping_file,
                apkanalyzer_exe=apkanalyzer_exe,
            )

        current = {
            "schemaVersion": 1,
            "glideVersion": read_glide_version(repo_root),
            "baselineCommit": read_git_short_sha(repo_root),
            "samples": samples_data,
            "thresholds": {
                "gallery": {
                    "maxGlideDexIncreaseBytes": GALLERY_MAX_GLIDE_DEX_INCREASE_BYTES,
                    "maxGlideDexIncreasePercent": GALLERY_MAX_GLIDE_DEX_INCREASE_PERCENT,
                },
                "flickr": {
                    "warnTotalDexIncreaseBytes": FLICKR_WARN_TOTAL_DEX_INCREASE_BYTES,
                    "maxTotalDexIncreaseBytes": FLICKR_MAX_TOTAL_DEX_INCREASE_BYTES,
                },
            },
            "iosArm64Xcframework": {
                "enabled": False,
                "maxStrippedBytes": IOS_MAX_STRIPPED_BYTES,
            },
            "wasmJsBundle": {
                "enabled": False,
                "targetGzipBytes": WASMJS_TARGET_GZIP_BYTES,
                "maxIncreasePercent": WASMJS_MAX_INCREASE_PERCENT,
            },
        }

    # Apply Phase 2/3 CLI hooks if provided
    if args.ios_xcframework:
        current["iosArm64Xcframework"] = measure_ios_xcframework(Path(args.ios_xcframework))
    else:
        current.setdefault(
            "iosArm64Xcframework",
            {"enabled": False, "maxStrippedBytes": IOS_MAX_STRIPPED_BYTES},
        )

    if args.wasmjs_bundle_dir:
        current["wasmJsBundle"] = measure_wasmjs_bundle(Path(args.wasmjs_bundle_dir))
    else:
        current.setdefault(
            "wasmJsBundle",
            {
                "enabled": False,
                "targetGzipBytes": WASMJS_TARGET_GZIP_BYTES,
                "maxIncreasePercent": WASMJS_MAX_INCREASE_PERCENT,
            },
        )

    baseline_data: Optional[Dict[str, Any]] = None
    if args.baseline:
        base_path = Path(args.baseline)
        if not base_path.is_file():
            fail(f"Baseline file does not exist: {base_path}")
        baseline_data = json.loads(base_path.read_text(encoding="utf-8"))

    if args.write_baseline:
        wb_path = Path(args.write_baseline)
        baseline_out = json.loads(json.dumps(current))
        preserved_velocity = None
        if wb_path.is_file():
            try:
                existing = json.loads(wb_path.read_text(encoding="utf-8"))
                if isinstance(existing, dict) and "buildVelocity" in existing:
                    preserved_velocity = existing["buildVelocity"]
            except Exception as exc:
                fail(f"Existing baseline file {wb_path} is not valid JSON: {exc}")
        elif baseline_data and "buildVelocity" in baseline_data:
            preserved_velocity = baseline_data["buildVelocity"]
        if preserved_velocity is not None:
            baseline_out["buildVelocity"] = preserved_velocity
        wb_path.parent.mkdir(parents=True, exist_ok=True)
        wb_path.write_text(json.dumps(baseline_out, indent=2) + "\n", encoding="utf-8")
        print(f"Wrote footprint baseline to {wb_path}")

    if args.output:
        out_path = Path(args.output)
        out_path.parent.mkdir(parents=True, exist_ok=True)
        out_path.write_text(json.dumps(current, indent=2) + "\n", encoding="utf-8")
        print(f"Wrote current footprint JSON to {out_path}")

    diffuse_outputs: List[Tuple[str, str]] = []
    if args.baseline_apk_dir and apk_paths_only:
        diffuse_bin = locate_diffuse(args.diffuse_bin)
        if diffuse_bin is not None:
            diffuse_outputs = run_diffuse_diffs(
                diffuse_bin, Path(args.baseline_apk_dir), apk_paths_only
            )

    findings: List[Tuple[str, str]] = []
    failed = False
    if args.check:
        assert baseline_data is not None
        findings, failed = evaluate_thresholds(current, baseline_data)

    markdown = render_comparison_markdown(current, baseline_data, findings, diffuse_outputs)
    print(markdown)
    append_github_step_summary(markdown)

    if failed:
        sys.exit(1)


if __name__ == "__main__":
    main()
PYEOF
