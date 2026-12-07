#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"

export ORG_GRADLE_JVMARGS="${ORG_GRADLE_JVMARGS:--Xmx2560M -XX:MaxMetaspaceSize=768M}"

exec python3 - "$REPO_ROOT" "$@" <<'PYEOF'
import argparse
import decimal
import gzip
import json
import os
import platform
import re
import shutil
import struct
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
KMP_GALLERY_MAX_GLIDE_DEX_INCREASE_BYTES = 102400  # 100 KiB
KMP_GALLERY_MAX_GLIDE_DEX_INCREASE_PERCENT = 10.0
KMP_GALLERY_MAX_GLIDE_COMPOSE_DEX_INCREASE_BYTES = 51200  # 50 KiB
KMP_GALLERY_MAX_GLIDE_COMPOSE_DEX_INCREASE_PERCENT = 10.0
KMP_GALLERY_MAX_TOTAL_DEX_INCREASE_BYTES = 307200  # 300 KiB
KMP_GALLERY_MAX_TOTAL_DEX_INCREASE_PERCENT = 10.0
GLIDE_COMPOSE_AAR_MAX_INCREASE_PERCENT = 10.0
GLIDE_COMPOSE_DEX_MAX_INCREASE_BYTES = 102400  # 100 KiB
GLIDE_COMPOSE_DEX_MAX_INCREASE_PERCENT = 10.0
IOS_MAX_STRIPPED_BYTES = 8388608               # 8.0 MiB
IOS_KMP_GALLERY_MAX_STRIPPED_BYTES = 115343360  # 110.0 MiB
IOS_KMP_GALLERY_MAX_INCREASE_PERCENT = 10.0
WASMJS_TARGET_GZIP_BYTES = 512000              # 500 KB
WASMJS_MAX_INCREASE_PERCENT = 10.0
KMP_GALLERY_WASMJS_MAX_INCREASE_PERCENT = 10.0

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
    "kmpGallery": {
        "module": ":samples:kmp-gallery:androidApp",
        "gradle_task": ":samples:kmp-gallery:androidApp:assembleRelease",
        "apk_dir": "samples/kmp-gallery/androidApp/build/outputs/apk/release",
        "mapping_file": "samples/kmp-gallery/androidApp/build/outputs/mapping/release/mapping.txt",
    },
}

GLIDE_COMPOSE_AAR_CONFIG = {
    "module": ":glide-compose",
    "gradle_task": ":glide-compose:bundleAndroidMainAar",
    "aar_file": "glide-compose/build/outputs/aar/glide-compose.aar",
}

KMP_GALLERY_WASMJS_CONFIG = {
    "module": ":samples:kmp-gallery:wasmJsApp",
    "gradle_task": ":samples:kmp-gallery:wasmJsApp:wasmJsBrowserDistribution",
    "bundle_dir": "samples/kmp-gallery/wasmJsApp/build/dist/wasmJs/productionExecutable",
}

IOS_KMP_GALLERY_CANDIDATES = (
    "samples/kmp-gallery/shared/build/XCFrameworks/release/KmpGalleryShared.xcframework",
    "samples/kmp-gallery/shared/build/bin/iosArm64/releaseFramework/KmpGalleryShared.framework",
    "samples/kmp-gallery/shared/build/bin/iosArm64/releaseFramework",
)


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


def iter_android_sdk_roots(repo_root: Path) -> List[Path]:
    sdk_candidates: List[Path] = []
    for env_key in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        val = os.environ.get(env_key, "").strip()
        if val:
            sdk_candidates.append(Path(val))
    prop_sdk = parse_local_properties_sdk_dir(repo_root)
    if prop_sdk is not None:
        sdk_candidates.append(prop_sdk)
    sdk_candidates.append(Path("/opt/android-sdk"))
    sdk_candidates.append(Path.home() / "Android" / "Sdk")
    sdk_candidates.append(Path.home() / "Library" / "Android" / "sdk")

    unique_roots: List[Path] = []
    seen = set()
    for root in sdk_candidates:
        resolved = str(root)
        if resolved not in seen and root.is_dir():
            seen.add(resolved)
            unique_roots.append(root)
    return unique_roots


def version_sort_key(name: str) -> Tuple[List[int], str]:
    parts = []
    for tok in name.split("."):
        try:
            parts.append(int(tok))
        except ValueError:
            parts.append(-1)
    return (parts, name)


def locate_apkanalyzer(repo_root: Path, explicit_path: Optional[str] = None) -> Optional[Path]:
    exe_name = "apkanalyzer.bat" if platform.system().lower().startswith("win") else "apkanalyzer"
    if explicit_path:
        p = Path(explicit_path)
        if p.is_file() and os.access(p, os.X_OK):
            return p
        fail(f"Explicit --apkanalyzer path is not an executable file: {explicit_path}")

    for sdk_root in iter_android_sdk_roots(repo_root):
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

    print(
        f"INFO: {exe_name} not found via ANDROID_HOME/ANDROID_SDK_ROOT/local.properties/PATH; "
        "falling back to built-in DEX parser.",
        file=sys.stderr,
    )
    return None


def locate_d8(
    repo_root: Path, explicit_path: Optional[str] = None
) -> Tuple[Optional[Path], Optional[Path]]:
    exe_name = "d8.bat" if platform.system().lower().startswith("win") else "d8"
    if explicit_path:
        p = Path(explicit_path)
        if p.is_file() and os.access(p, os.X_OK):
            return p, None
        fail(f"Explicit --d8 path is not an executable file: {explicit_path}")

    for sdk_root in iter_android_sdk_roots(repo_root):
        build_tools = sdk_root / "build-tools"
        if build_tools.is_dir():
            version_dirs = [d for d in build_tools.iterdir() if d.is_dir()]
            version_dirs.sort(key=lambda d: version_sort_key(d.name), reverse=True)
            for v_dir in version_dirs:
                cand = v_dir / exe_name
                if cand.is_file() and os.access(cand, os.X_OK):
                    return cand, None
                jar_cand = v_dir / "lib" / "d8.jar"
                if jar_cand.is_file():
                    return None, jar_cand

    which_path = shutil.which(exe_name)
    if which_path:
        return Path(which_path), None

    fail(
        f"Could not locate {exe_name} or lib/d8.jar via ANDROID_HOME, ANDROID_SDK_ROOT, "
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


def has_wasmjs_bundle_files(bundle_dir: Path) -> bool:
    if not bundle_dir.is_dir():
        return False
    extensions = {".js", ".mjs", ".wasm"}
    return any(
        p.is_file() and p.suffix.lower() in extensions for p in bundle_dir.rglob("*")
    )


def ensure_artifacts_built(
    repo_root: Path,
    force_build: bool,
    skip_build: bool,
    init_script: Optional[str],
    extra_gradle_args: List[str],
    wasmjs_bundle_override: Optional[Path] = None,
) -> Tuple[Dict[str, Tuple[Path, Path]], Path, Path]:
    resolved_apks: Dict[str, Tuple[Path, Path]] = {}
    missing_desc: List[str] = []
    tasks_to_run: List[str] = []

    for key, cfg in SAMPLE_CONFIGS.items():
        apk_dir = repo_root / cfg["apk_dir"]
        mapping_file = repo_root / cfg["mapping_file"]
        apk_file = find_single_release_apk(apk_dir)
        if apk_file is None or not apk_file.is_file() or apk_file.stat().st_size == 0:
            missing_desc.append(f"{key} release APK in {apk_dir}")
            tasks_to_run.append(cfg["gradle_task"])
        elif not mapping_file.is_file() or mapping_file.stat().st_size == 0:
            missing_desc.append(f"{key} mapping.txt at {mapping_file}")
            tasks_to_run.append(cfg["gradle_task"])
        else:
            resolved_apks[key] = (apk_file, mapping_file)

    aar_file = repo_root / GLIDE_COMPOSE_AAR_CONFIG["aar_file"]
    if not aar_file.is_file() or aar_file.stat().st_size == 0:
        missing_desc.append(f":glide-compose release AAR at {aar_file}")
        tasks_to_run.append(GLIDE_COMPOSE_AAR_CONFIG["gradle_task"])

    wasm_bundle_dir = (
        wasmjs_bundle_override
        if wasmjs_bundle_override is not None
        else (repo_root / KMP_GALLERY_WASMJS_CONFIG["bundle_dir"])
    )
    if wasmjs_bundle_override is None and not has_wasmjs_bundle_files(wasm_bundle_dir):
        missing_desc.append(f":samples:kmp-gallery:wasmJsApp bundle in {wasm_bundle_dir}")
        tasks_to_run.append(KMP_GALLERY_WASMJS_CONFIG["gradle_task"])

    if skip_build and missing_desc:
        fail("Missing build outputs under --skip-build:\n - " + "\n - ".join(missing_desc))

    if force_build:
        tasks_to_run = [cfg["gradle_task"] for cfg in SAMPLE_CONFIGS.values()] + [
            GLIDE_COMPOSE_AAR_CONFIG["gradle_task"],
            KMP_GALLERY_WASMJS_CONFIG["gradle_task"],
        ]

    if tasks_to_run:
        gradlew = repo_root / "gradlew"
        if not gradlew.is_file():
            fail(f"Missing Gradle wrapper: {gradlew}")
        cmd = [str(gradlew)] + tasks_to_run
        if init_script:
            cmd.extend(["--init-script", init_script])
        cmd.extend(extra_gradle_args)
        print(f"Building footprint artifacts: {' '.join(cmd)}")
        proc = subprocess.run(cmd, cwd=str(repo_root), check=False)
        if proc.returncode != 0:
            fail(f"Gradle build failed with exit code {proc.returncode}")

        resolved_apks.clear()
        for key, cfg in SAMPLE_CONFIGS.items():
            apk_dir = repo_root / cfg["apk_dir"]
            mapping_file = repo_root / cfg["mapping_file"]
            apk_file = find_single_release_apk(apk_dir)
            if apk_file is None or not apk_file.is_file() or apk_file.stat().st_size == 0:
                fail(f"Missing release APK in {apk_dir} after Gradle build")
            if not mapping_file.is_file() or mapping_file.stat().st_size == 0:
                fail(f"Missing R8 mapping file {mapping_file} after Gradle build")
            resolved_apks[key] = (apk_file, mapping_file)

        if not aar_file.is_file() or aar_file.stat().st_size == 0:
            fail(f"Missing :glide-compose release AAR at {aar_file} after Gradle build")
        if wasmjs_bundle_override is None and not has_wasmjs_bundle_files(wasm_bundle_dir):
            fail(f"Missing WasmJs production bundle in {wasm_bundle_dir} after Gradle build")

    return resolved_apks, aar_file, wasm_bundle_dir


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


def _read_uleb128(data: bytes, pos: int) -> Tuple[int, int]:
    res = 0
    shift = 0
    while True:
        b = data[pos]
        pos += 1
        res |= (b & 0x7F) << shift
        if (b & 0x80) == 0:
            return res, pos
        shift += 7


def _read_sleb128(data: bytes, pos: int) -> Tuple[int, int]:
    res = 0
    shift = 0
    while True:
        b = data[pos]
        pos += 1
        res |= (b & 0x7F) << shift
        if (b & 0x80) == 0:
            if b & 0x40:
                res |= -(1 << (shift + 7))
            return res, pos
        shift += 7


def _skip_dex_encoded_value(data: bytes, pos: int) -> int:
    header = data[pos]
    pos += 1
    vtype = header & 0x1F
    varg = (header >> 5) & 0x7
    if vtype == 0x00:
        return pos + 1
    if vtype in (0x02, 0x03, 0x04, 0x06, 0x10, 0x11, 0x15, 0x16, 0x17, 0x18, 0x19, 0x1A, 0x1B):
        return pos + varg + 1
    if vtype == 0x1C:
        cnt, pos = _read_uleb128(data, pos)
        for _ in range(cnt):
            pos = _skip_dex_encoded_value(data, pos)
        return pos
    if vtype == 0x1D:
        _, pos = _read_uleb128(data, pos)
        cnt, pos = _read_uleb128(data, pos)
        for _ in range(cnt):
            _, pos = _read_uleb128(data, pos)
            pos = _skip_dex_encoded_value(data, pos)
        return pos
    if vtype in (0x1E, 0x1F):
        return pos
    raise ValueError(f"Unsupported DEX encoded_value type 0x{vtype:x}")


def _dex_encoded_array_size(data: bytes, off: int) -> int:
    if off == 0:
        return 0
    p = off
    cnt, p = _read_uleb128(data, p)
    for _ in range(cnt):
        p = _skip_dex_encoded_value(data, p)
    return p - off


def _dex_annotations_dir_size(data: bytes, off: int) -> int:
    if off == 0:
        return 0
    class_ann_off, fields_sz, methods_sz, params_sz = struct.unpack_from("<IIII", data, off)
    total = 16

    def ann_set_size(set_off: int) -> int:
        if set_off == 0:
            return 0
        cnt = struct.unpack_from("<I", data, set_off)[0]
        s = 4 + cnt * 4
        for j in range(cnt):
            ann_item_off = struct.unpack_from("<I", data, set_off + 4 + j * 4)[0]
            p = ann_item_off + 1
            _, p = _read_uleb128(data, p)
            ecnt, p = _read_uleb128(data, p)
            for _ in range(ecnt):
                _, p = _read_uleb128(data, p)
                p = _skip_dex_encoded_value(data, p)
            s += p - ann_item_off
        return s

    total += ann_set_size(class_ann_off)
    pos = off + 16
    for _ in range(fields_sz):
        _, f_ann_off = struct.unpack_from("<II", data, pos)
        pos += 8
        total += 8 + ann_set_size(f_ann_off)
    for _ in range(methods_sz):
        _, m_ann_off = struct.unpack_from("<II", data, pos)
        pos += 8
        total += 8 + ann_set_size(m_ann_off)
    for _ in range(params_sz):
        _, p_ref_off = struct.unpack_from("<II", data, pos)
        pos += 8
        total += 8
        if p_ref_off != 0:
            rcnt = struct.unpack_from("<I", data, p_ref_off)[0]
            total += 4 + rcnt * 4
            for k in range(rcnt):
                aset_off = struct.unpack_from("<I", data, p_ref_off + 4 + k * 4)[0]
                total += ann_set_size(aset_off)
    return total


def parse_r8_class_mapping(mapping_file: Path) -> Dict[str, str]:
    cls_map: Dict[str, str] = {}
    for line in mapping_file.read_text(encoding="utf-8", errors="replace").splitlines():
        if not line.startswith(" ") and " -> " in line and line.endswith(":"):
            orig, obf = line[:-1].split(" -> ", 1)
            cls_map[obf.strip()] = orig.strip()
    return cls_map


def analyze_dex_bytes_python(
    dex_blobs: List[bytes], cls_map: Optional[Dict[str, str]] = None
) -> Tuple[int, Dict[str, int]]:
    """Compute DEX method reference count and dexlib2-compatible per-package defined byte sizes."""
    total_methods = 0
    pkg_sizes: Dict[str, int] = {}

    for data in dex_blobs:
        if len(data) < 112 or not data.startswith(b"dex\n"):
            fail("Invalid DEX header encountered during Python DEX analysis")
        string_ids_size, string_ids_off = struct.unpack_from("<II", data, 56)
        type_ids_size, type_ids_off = struct.unpack_from("<II", data, 64)
        method_ids_size = struct.unpack_from("<I", data, 88)[0]
        class_defs_size, class_defs_off = struct.unpack_from("<II", data, 96)
        total_methods += method_ids_size

        if cls_map is None:
            continue

        strings: List[str] = []
        for i in range(string_ids_size):
            str_data_off = struct.unpack_from("<I", data, string_ids_off + i * 4)[0]
            _, p = _read_uleb128(data, str_data_off)
            end = data.index(0, p)
            strings.append(data[p:end].decode("utf-8", errors="replace"))

        type_strs = [
            strings[struct.unpack_from("<I", data, type_ids_off + i * 4)[0]]
            for i in range(type_ids_size)
        ]

        for i in range(class_defs_size):
            off = class_defs_off + i * 32
            (
                class_idx,
                _access_flags,
                _superclass_idx,
                interfaces_off,
                _source_file_idx,
                annotations_off,
                class_data_off,
                static_values_off,
            ) = struct.unpack_from("<IIIIIIII", data, off)
            desc = type_strs[class_idx]
            obf_name = (
                desc[1:-1].replace("/", ".")
                if desc.startswith("L") and desc.endswith(";")
                else desc
            )
            orig_name = cls_map.get(obf_name, obf_name)
            pkg = orig_name.rsplit(".", 1)[0] if "." in orig_name else ""

            sz = 32 + 4  # class_def_item + type_id_item
            if interfaces_off != 0:
                isz = struct.unpack_from("<I", data, interfaces_off)[0]
                sz += 4 + 2 * isz
            sz += _dex_annotations_dir_size(data, annotations_off)
            sz += _dex_encoded_array_size(data, static_values_off)

            if class_data_off != 0:
                p = class_data_off
                sf_cnt, p = _read_uleb128(data, p)
                if_cnt, p = _read_uleb128(data, p)
                dm_cnt, p = _read_uleb128(data, p)
                vm_cnt, p = _read_uleb128(data, p)
                for _ in range(sf_cnt + if_cnt):
                    _, p = _read_uleb128(data, p)
                    _, p = _read_uleb128(data, p)
                    sz += 8  # field_id_item
                for _ in range(dm_cnt + vm_cnt):
                    _, p = _read_uleb128(data, p)
                    _, p = _read_uleb128(data, p)
                    code_off, p = _read_uleb128(data, p)
                    sz += 8  # method_id_item
                    if code_off != 0:
                        _, _, _, tries_sz, _, insns_size = struct.unpack_from(
                            "<HHHHII", data, code_off
                        )
                        cb = 16 + insns_size * 2
                        if tries_sz > 0 and (insns_size % 2) == 1:
                            cb += 2
                        cb += tries_sz * 8
                        if tries_sz > 0:
                            hp = code_off + cb
                            h_cnt, hp = _read_uleb128(data, hp)
                            for _ in range(h_cnt):
                                sleb, hp = _read_sleb128(data, hp)
                                for _ in range(abs(sleb)):
                                    _, hp = _read_uleb128(data, hp)
                                    _, hp = _read_uleb128(data, hp)
                                if sleb <= 0:
                                    _, hp = _read_uleb128(data, hp)
                            cb = hp - code_off
                        sz += cb
                sz += p - class_data_off

            if pkg:
                parts = pkg.split(".")
                for d in range(1, len(parts) + 1):
                    prefix = ".".join(parts[:d])
                    pkg_sizes[prefix] = pkg_sizes.get(prefix, 0) + sz

    return total_methods, pkg_sizes


def analyze_apk_dex_python(apk_file: Path, mapping_file: Path) -> Tuple[int, Dict[str, int]]:
    dex_pattern = re.compile(r"^classes\d*\.dex$")
    dex_blobs: List[bytes] = []
    with zipfile.ZipFile(apk_file, "r") as zf:
        names = sorted(info.filename for info in zf.infolist() if dex_pattern.match(info.filename))
        for name in names:
            dex_blobs.append(zf.read(name))
    if not dex_blobs:
        fail(f"No classes*.dex entries found inside APK: {apk_file}")
    cls_map = parse_r8_class_mapping(mapping_file)
    total_methods, pkg_sizes = analyze_dex_bytes_python(dex_blobs, cls_map)
    if "com.bumptech.glide" not in pkg_sizes or pkg_sizes["com.bumptech.glide"] <= 0:
        fail(
            f"com.bumptech.glide defined DEX size is missing or 0 in {apk_file}; "
            "verify mapping.txt was applied."
        )
    return total_methods, pkg_sizes


def measure_android_sample(
    repo_root: Path,
    sample_key: str,
    apk_file: Path,
    mapping_file: Path,
    apkanalyzer_exe: Optional[Path],
) -> Dict[str, Any]:
    apk_size = apk_file.stat().st_size
    total_dex_bytes = measure_uncompressed_dex_bytes(apk_file)

    if apkanalyzer_exe is not None:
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
    else:
        dex_method_count, pkg_sizes = analyze_apk_dex_python(apk_file, mapping_file)

    glide_bytes = pkg_sizes["com.bumptech.glide"]
    glide_compose_bytes = pkg_sizes.get("com.bumptech.glide.compose", 0)
    glide_compose_res_bytes = pkg_sizes.get("com.bumptech.glide.compose.resources", 0)
    glide_core_bytes = pkg_sizes.get("com.bumptech.glide.core", 0)
    glide_ktor_bytes = pkg_sizes.get("com.bumptech.glide.ktor", 0)
    androidx_compose_bytes = pkg_sizes.get("androidx.compose", 0)
    kotlin_bytes = pkg_sizes.get("kotlin", 0)
    kotlinx_bytes = pkg_sizes.get("kotlinx", 0)
    okio_bytes = pkg_sizes.get("okio", 0)
    kmp_runtime_bytes = kotlin_bytes + kotlinx_bytes + okio_bytes

    try:
        apk_rel = str(apk_file.relative_to(repo_root)).replace("\\", "/")
    except ValueError:
        apk_rel = str(apk_file)

    result: Dict[str, Any] = {
        "module": SAMPLE_CONFIGS[sample_key]["module"],
        "apkFile": apk_rel,
        "apkSizeBytes": apk_size,
        "totalDexSizeBytes": total_dex_bytes,
        "dexMethodCount": dex_method_count,
        "glideDexSizeBytes": glide_bytes,
        "glideComposeDexSizeBytes": glide_compose_bytes,
        "kotlinKmpRuntimeDexSizeBytes": kmp_runtime_bytes,
        "kotlinKmpRuntimeBreakdown": {
            "kotlin": kotlin_bytes,
            "kotlinx": kotlinx_bytes,
            "okio": okio_bytes,
        },
    }
    if sample_key == "flickr":
        result["androidxComposeDexSizeBytes"] = androidx_compose_bytes
    if sample_key == "kmpGallery":
        result["glidePackageBreakdown"] = {
            "compose": glide_compose_bytes,
            "composeResources": glide_compose_res_bytes,
            "core": glide_core_bytes,
            "ktor": glide_ktor_bytes,
        }
    return result


def measure_glide_compose_aar(
    repo_root: Path,
    aar_file: Path,
    d8_exe: Optional[Path],
    d8_jar: Optional[Path],
) -> Dict[str, Any]:
    if not aar_file.is_file() or aar_file.stat().st_size == 0:
        fail(f"Missing or empty :glide-compose release AAR: {aar_file}")

    aar_size_bytes = aar_file.stat().st_size
    with tempfile.TemporaryDirectory() as tmp_dir:
        tmp_path = Path(tmp_dir)
        with zipfile.ZipFile(aar_file, "r") as zf:
            if "classes.jar" not in zf.namelist():
                fail(f"classes.jar missing inside AAR: {aar_file}")
            zf.extract("classes.jar", tmp_path)
        classes_jar = tmp_path / "classes.jar"
        classes_jar_size_bytes = classes_jar.stat().st_size

        dex_out_dir = tmp_path / "dex_out"
        dex_out_dir.mkdir()
        d8_args = [
            "--release",
            "--min-api",
            "23",
            "--output",
            str(dex_out_dir),
            str(classes_jar),
        ]
        if d8_exe is not None:
            cmd = [str(d8_exe)] + d8_args
        elif d8_jar is not None:
            cmd = ["java", "-cp", str(d8_jar), "com.android.tools.r8.D8"] + d8_args
        else:
            fail("Neither d8 binary nor d8.jar available to measure :glide-compose AAR DEX size")

        proc = subprocess.run(cmd, capture_output=True, text=True, check=False)
        if proc.returncode != 0:
            fail(
                f"d8 failed measuring {aar_file} (exit={proc.returncode}): {' '.join(cmd)}\n"
                f"{proc.stdout}\n{proc.stderr}"
            )

        dex_files = sorted(dex_out_dir.glob("classes*.dex"))
        if not dex_files:
            fail(f"d8 produced no classes*.dex outputs for {aar_file}")
        dex_blobs = [f.read_bytes() for f in dex_files]
        dex_size_bytes = sum(len(b) for b in dex_blobs)
        dex_method_count, _ = analyze_dex_bytes_python(dex_blobs, cls_map=None)

    try:
        aar_rel = str(aar_file.relative_to(repo_root)).replace("\\", "/")
    except ValueError:
        aar_rel = str(aar_file)

    return {
        "module": GLIDE_COMPOSE_AAR_CONFIG["module"],
        "aarFile": aar_rel,
        "aarSizeBytes": aar_size_bytes,
        "classesJarSizeBytes": classes_jar_size_bytes,
        "dexSizeBytes": dex_size_bytes,
        "dexMethodCount": dex_method_count,
    }


def find_ios_arm64_binary(xcframework_path: Path) -> Path:
    if not xcframework_path.exists():
        fail(f"iOS XCFramework path does not exist: {xcframework_path}")
    if xcframework_path.is_file():
        return xcframework_path

    if xcframework_path.is_dir() and xcframework_path.suffix == ".framework":
        cand = xcframework_path / xcframework_path.stem
        if cand.is_file():
            return cand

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

    if search_root.is_dir() and search_root.suffix == ".framework":
        cand = search_root / search_root.stem
        if cand.is_file():
            return cand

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


def measure_ios_xcframework(
    xcframework_path: Path,
    max_stripped_bytes: int = IOS_MAX_STRIPPED_BYTES,
    max_increase_percent: Optional[float] = None,
) -> Dict[str, Any]:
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

    payload: Dict[str, Any] = {
        "enabled": True,
        "maxStrippedBytes": max_stripped_bytes,
        "strippedBytes": stripped_bytes,
        "rawBytes": raw_bytes,
        "binaryName": binary.name,
        "strippedWithTool": stripped_with_tool,
    }
    if max_increase_percent is not None:
        payload["maxIncreasePercent"] = max_increase_percent
    return payload


def discover_ios_kmp_gallery_xcframework(repo_root: Path) -> Optional[Path]:
    for rel in IOS_KMP_GALLERY_CANDIDATES:
        cand = repo_root / rel
        if cand.exists():
            try:
                find_ios_arm64_binary(cand)
                return cand
            except SystemExit:
                continue
    return None


def measure_wasmjs_bundle(
    bundle_dir: Path,
    repo_root: Optional[Path] = None,
    include_target: bool = True,
    max_increase_percent: float = WASMJS_MAX_INCREASE_PERCENT,
    module_name: Optional[str] = None,
) -> Dict[str, Any]:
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
    js_gzip_bytes = 0
    wasm_gzip_bytes = 0
    for f in files:
        data = f.read_bytes()
        gz = len(gzip.compress(data, compresslevel=9, mtime=0))
        raw_bytes += len(data)
        gzip_bytes += gz
        if f.suffix.lower() == ".wasm":
            wasm_gzip_bytes += gz
        else:
            js_gzip_bytes += gz

    result: Dict[str, Any] = {
        "enabled": True,
        "maxIncreasePercent": max_increase_percent,
        "gzipBytes": gzip_bytes,
        "rawBytes": raw_bytes,
        "jsGzipBytes": js_gzip_bytes,
        "wasmGzipBytes": wasm_gzip_bytes,
        "fileCount": len(files),
    }
    if include_target:
        result["targetGzipBytes"] = WASMJS_TARGET_GZIP_BYTES
    if module_name is not None:
        result["module"] = module_name
    if repo_root is not None:
        try:
            result["bundleDir"] = str(bundle_dir.relative_to(repo_root)).replace("\\", "/")
        except ValueError:
            result["bundleDir"] = str(bundle_dir)
    return result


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
    lines.append("| Target / Sample | Metric | Baseline | Current | Delta |")
    lines.append("| --- | --- | ---: | ---: | ---: |")

    base_samples = (baseline or {}).get("samples", {})
    cur_samples = current.get("samples", {})
    base_metric_specs = [
        ("apkSizeBytes", "APK size (bytes)"),
        ("totalDexSizeBytes", "Total DEX size (bytes)"),
        ("dexMethodCount", "DEX method refs"),
        ("glideDexSizeBytes", "Glide DEX size (bytes)"),
        ("glideComposeDexSizeBytes", "Glide Compose DEX size (bytes)"),
        ("kotlinKmpRuntimeDexSizeBytes", "Kotlin/KMP runtime DEX (bytes)"),
        ("breakdown.kotlin", "  kotlin DEX (bytes)"),
        ("breakdown.kotlinx", "  kotlinx DEX (bytes)"),
        ("breakdown.okio", "  okio DEX (bytes)"),
    ]

    sample_keys = [k for k in ("gallery", "flickr", "kmpGallery") if k in cur_samples]
    for sample_key in sample_keys:
        cur_s = cur_samples.get(sample_key, {})
        base_s = base_samples.get(sample_key, {}) if base_samples else {}
        for m_key, m_label in base_metric_specs:
            if m_key == "glideComposeDexSizeBytes" and m_key not in cur_s and m_key not in base_s:
                continue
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

    aar_cur = current.get("glideComposeAar")
    if isinstance(aar_cur, dict):
        aar_base = (baseline or {}).get("glideComposeAar", {})
        for a_key, a_label in (
            ("aarSizeBytes", "Release AAR size (bytes)"),
            ("classesJarSizeBytes", "classes.jar size (bytes)"),
            ("dexSizeBytes", "Compiled DEX size (bytes)"),
            ("dexMethodCount", "Compiled DEX method refs"),
        ):
            cur_val = int(aar_cur.get(a_key, 0))
            base_val = aar_base.get(a_key) if isinstance(aar_base, dict) else None
            base_str = f"{base_val:,}" if base_val is not None else "-"
            lines.append(
                f"| `glideComposeAar` | {a_label} | {base_str} | {cur_val:,} | {format_delta(cur_val, base_val)} |"
            )

    for ios_key, ios_label in (
        ("iosArm64Xcframework", "iosArm64"),
        ("iosKmpGalleryXcframework", "iosArm64-KmpGalleryShared"),
    ):
        ios_cur = current.get(ios_key, {})
        if ios_cur.get("enabled"):
            ios_base = (baseline or {}).get(ios_key, {})
            base_ios_val = ios_base.get("strippedBytes") if ios_base.get("enabled") else None
            cur_ios_val = ios_cur.get("strippedBytes", 0)
            base_str = f"{base_ios_val:,}" if base_ios_val is not None else "-"
            lines.append(
                f"| `{ios_label}` | Stripped XCFramework (bytes) | {base_str} | {cur_ios_val:,} | {format_delta(cur_ios_val, base_ios_val)} |"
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
                    f"| `{ios_label}` | Raw XCFramework (bytes) | - | {raw_val:,} | {strip_note} |"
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

    kmp_wasm_cur = current.get("kmpGalleryWasmJsBundle", {})
    if kmp_wasm_cur.get("enabled"):
        kmp_wasm_base = (baseline or {}).get("kmpGalleryWasmJsBundle", {})
        for w_key, w_label in (
            ("gzipBytes", "Gzipped .js + .wasm bundle (bytes)"),
            ("jsGzipBytes", "  Gzipped .js/.mjs (bytes)"),
            ("wasmGzipBytes", "  Gzipped .wasm (bytes)"),
            ("rawBytes", "Raw .js + .wasm bundle (bytes)"),
        ):
            if w_key not in kmp_wasm_cur:
                continue
            cur_val = int(kmp_wasm_cur.get(w_key, 0))
            base_val = (
                kmp_wasm_base.get(w_key)
                if kmp_wasm_base.get("enabled") and w_key in kmp_wasm_base
                else None
            )
            base_str = f"{base_val:,}" if base_val is not None else "-"
            lines.append(
                f"| `kmpGalleryWasmJs` | {w_label} | {base_str} | {cur_val:,} | {format_delta(cur_val, base_val)} |"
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


def check_budget_increase(
    label: str,
    base_val: int,
    cur_val: int,
    max_bytes: Optional[int],
    max_percent: Optional[decimal.Decimal],
    findings: List[Tuple[str, str]],
) -> bool:
    if base_val <= 0:
        fail(f"Baseline {label} must be > 0 (got {base_val})")
    delta = cur_val - base_val
    pct_dec = (decimal.Decimal(delta) * decimal.Decimal(100)) / decimal.Decimal(base_val)
    over_bytes = max_bytes is not None and delta > max_bytes
    over_pct = (
        max_percent is not None
        and (decimal.Decimal(delta) * decimal.Decimal(100))
        > (decimal.Decimal(base_val) * max_percent)
    )
    cap_parts: List[str] = []
    if max_bytes is not None:
        cap_parts.append(f"+{max_bytes} B")
    if max_percent is not None:
        cap_parts.append(f"+{max_percent}%")
    cap_str = " & ".join(cap_parts)

    if over_bytes or over_pct:
        reasons: List[str] = []
        if over_bytes:
            assert max_bytes is not None
            kb_note = " (+100 KB)" if max_bytes == 102400 else ""
            reasons.append(f"+{delta} B > +{max_bytes} B{kb_note}")
        if over_pct:
            assert max_percent is not None
            reasons.append(f"+{pct_dec:.2f}% > +{max_percent}%")
        msg = f"{label} regression ({base_val} -> {cur_val}): " + "; ".join(reasons)
        emit_error(msg)
        findings.append(("FAIL", msg))
        return True

    findings.append(
        (
            "PASS",
            f"{label} {base_val} -> {cur_val} (delta {delta:+} B / {pct_dec:+.2f}%, cap {cap_str})",
        )
    )
    return False


def evaluate_ios_framework_threshold(
    label: str,
    ios_cur: Dict[str, Any],
    ios_base: Dict[str, Any],
    default_max_stripped_bytes: int,
    findings: List[Tuple[str, str]],
) -> bool:
    max_ios = int(
        ios_base.get(
            "maxStrippedBytes",
            ios_cur.get("maxStrippedBytes", default_max_stripped_bytes),
        )
    )
    stripped_bytes = int(ios_cur.get("strippedBytes", -1))
    if stripped_bytes < 0:
        fail(f"{label} enabled=true requires integer strippedBytes")
    limit_mb_str = f"{max_ios / (1024 * 1024):.1f} MB limit"
    detail_parts: List[str] = []
    raw_bytes = ios_cur.get("rawBytes")
    stripped_with_tool = ios_cur.get("strippedWithTool")
    if isinstance(raw_bytes, int) and raw_bytes >= 0:
        detail_parts.append(f"raw {raw_bytes} B")
    if isinstance(stripped_with_tool, bool):
        detail_parts.append(f"strippedWithTool={str(stripped_with_tool).lower()}")
    detail_suffix = f" ({', '.join(detail_parts)})" if detail_parts else ""

    failed = False
    if stripped_bytes > max_ios:
        failed = True
        msg = (
            f"{label} stripped size {stripped_bytes} B > "
            f"{max_ios} B ({limit_mb_str}){detail_suffix}"
        )
        emit_error(msg)
        findings.append(("FAIL", msg))
    else:
        findings.append(
            (
                "PASS",
                f"{label} stripped size {stripped_bytes} B <= "
                f"{max_ios} B ({limit_mb_str}){detail_suffix}",
            )
        )

    if ios_base.get("enabled") and int(ios_base.get("strippedBytes", 0)) > 0:
        raw_pct = ios_base.get("maxIncreasePercent", ios_cur.get("maxIncreasePercent"))
        if raw_pct is not None:
            pct_failed = check_budget_increase(
                label=f"{label} strippedBytes",
                base_val=int(ios_base["strippedBytes"]),
                cur_val=stripped_bytes,
                max_bytes=None,
                max_percent=decimal.Decimal(str(raw_pct)),
                findings=findings,
            )
            failed = failed or pct_failed
    return failed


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

    # 1. Gallery Glide DEX budget: <= +100 KB (102400) AND <= +10.0%, plus zero :glide-compose bleed
    thresholds_cfg = baseline.get("thresholds", {})
    gallery_cfg = thresholds_cfg.get("gallery", {})
    max_gallery_bytes = int(
        gallery_cfg.get("maxGlideDexIncreaseBytes", GALLERY_MAX_GLIDE_DEX_INCREASE_BYTES)
    )
    max_gallery_pct = decimal.Decimal(
        str(gallery_cfg.get("maxGlideDexIncreasePercent", GALLERY_MAX_GLIDE_DEX_INCREASE_PERCENT))
    )
    if check_budget_increase(
        label=":samples:gallery glideDexSizeBytes",
        base_val=int(base_samples["gallery"]["glideDexSizeBytes"]),
        cur_val=int(cur_samples["gallery"]["glideDexSizeBytes"]),
        max_bytes=max_gallery_bytes,
        max_percent=max_gallery_pct,
        findings=findings,
    ):
        failed = True

    if "glideComposeDexSizeBytes" in cur_samples["gallery"]:
        gc_bleed = int(cur_samples["gallery"]["glideComposeDexSizeBytes"])
        if gc_bleed != 0:
            failed = True
            msg = (
                f":samples:gallery zero-bleed violation: glideComposeDexSizeBytes must be 0 B "
                f"(got {gc_bleed} B)"
            )
            emit_error(msg)
            findings.append(("FAIL", msg))
        else:
            findings.append(
                ("PASS", ":samples:gallery zero-bleed (com.bumptech.glide.compose=0 B)")
            )

    # 2. Flickr total DEX budget: warn > +250 KB (256000), fail > +300 KB (307200), plus zero Compose bleed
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

    flickr_bleed_errors: List[str] = []
    flickr_bleed_checked: List[str] = []
    for bleed_field, pkg_label in (
        ("glideComposeDexSizeBytes", "com.bumptech.glide.compose"),
        ("androidxComposeDexSizeBytes", "androidx.compose"),
    ):
        if bleed_field in cur_samples["flickr"]:
            b_val = int(cur_samples["flickr"][bleed_field])
            flickr_bleed_checked.append(f"{pkg_label}={b_val} B")
            if b_val != 0:
                flickr_bleed_errors.append(f"{pkg_label}={b_val} B (expected 0 B)")
    if flickr_bleed_errors:
        failed = True
        msg = ":samples:flickr zero-bleed violation: " + "; ".join(flickr_bleed_errors)
        emit_error(msg)
        findings.append(("FAIL", msg))
    elif flickr_bleed_checked:
        findings.append(
            ("PASS", ":samples:flickr zero-bleed (" + ", ".join(flickr_bleed_checked) + ")")
        )

    # 3. KMP Gallery Android R8 APK DEX + com.bumptech.glide.compose.** DEX budget
    if "kmpGallery" in base_samples and "kmpGallery" not in cur_samples:
        fail("Current measurement JSON is missing samples.kmpGallery required by baseline")
    if "kmpGallery" in cur_samples and "kmpGallery" in base_samples:
        kmp_cur = cur_samples["kmpGallery"]
        kmp_base = base_samples["kmpGallery"]
        kmp_cfg = thresholds_cfg.get("kmpGallery", {})

        cur_gc = int(kmp_cur.get("glideComposeDexSizeBytes", 0))
        if cur_gc <= 0:
            fail("samples.kmpGallery.glideComposeDexSizeBytes must be > 0")

        if check_budget_increase(
            label=":samples:kmp-gallery:androidApp glideDexSizeBytes",
            base_val=int(kmp_base["glideDexSizeBytes"]),
            cur_val=int(kmp_cur["glideDexSizeBytes"]),
            max_bytes=int(
                kmp_cfg.get("maxGlideDexIncreaseBytes", KMP_GALLERY_MAX_GLIDE_DEX_INCREASE_BYTES)
            ),
            max_percent=decimal.Decimal(
                str(
                    kmp_cfg.get(
                        "maxGlideDexIncreasePercent", KMP_GALLERY_MAX_GLIDE_DEX_INCREASE_PERCENT
                    )
                )
            ),
            findings=findings,
        ):
            failed = True

        if check_budget_increase(
            label=":samples:kmp-gallery:androidApp glideComposeDexSizeBytes",
            base_val=int(kmp_base["glideComposeDexSizeBytes"]),
            cur_val=cur_gc,
            max_bytes=int(
                kmp_cfg.get(
                    "maxGlideComposeDexIncreaseBytes",
                    KMP_GALLERY_MAX_GLIDE_COMPOSE_DEX_INCREASE_BYTES,
                )
            ),
            max_percent=decimal.Decimal(
                str(
                    kmp_cfg.get(
                        "maxGlideComposeDexIncreasePercent",
                        KMP_GALLERY_MAX_GLIDE_COMPOSE_DEX_INCREASE_PERCENT,
                    )
                )
            ),
            findings=findings,
        ):
            failed = True

        if check_budget_increase(
            label=":samples:kmp-gallery:androidApp totalDexSizeBytes",
            base_val=int(kmp_base["totalDexSizeBytes"]),
            cur_val=int(kmp_cur["totalDexSizeBytes"]),
            max_bytes=int(
                kmp_cfg.get("maxTotalDexIncreaseBytes", KMP_GALLERY_MAX_TOTAL_DEX_INCREASE_BYTES)
            ),
            max_percent=decimal.Decimal(
                str(
                    kmp_cfg.get(
                        "maxTotalDexIncreasePercent", KMP_GALLERY_MAX_TOTAL_DEX_INCREASE_PERCENT
                    )
                )
            ),
            findings=findings,
        ):
            failed = True

    # 4. :glide-compose release AAR + DEX footprint budget
    if "glideComposeAar" in baseline and "glideComposeAar" not in current:
        fail("Current measurement JSON is missing glideComposeAar required by baseline")
    if "glideComposeAar" in current and "glideComposeAar" in baseline:
        aar_cur = current["glideComposeAar"]
        aar_base = baseline["glideComposeAar"]
        aar_cfg = thresholds_cfg.get("glideComposeAar", {})

        if check_budget_increase(
            label=":glide-compose aarSizeBytes",
            base_val=int(aar_base["aarSizeBytes"]),
            cur_val=int(aar_cur["aarSizeBytes"]),
            max_bytes=None,
            max_percent=decimal.Decimal(
                str(aar_cfg.get("maxAarIncreasePercent", GLIDE_COMPOSE_AAR_MAX_INCREASE_PERCENT))
            ),
            findings=findings,
        ):
            failed = True

        if check_budget_increase(
            label=":glide-compose dexSizeBytes",
            base_val=int(aar_base["dexSizeBytes"]),
            cur_val=int(aar_cur["dexSizeBytes"]),
            max_bytes=int(
                aar_cfg.get("maxDexIncreaseBytes", GLIDE_COMPOSE_DEX_MAX_INCREASE_BYTES)
            ),
            max_percent=decimal.Decimal(
                str(aar_cfg.get("maxDexIncreasePercent", GLIDE_COMPOSE_DEX_MAX_INCREASE_PERCENT))
            ),
            findings=findings,
        ):
            failed = True

    # 5. Phase 2 iOS arm64 XCFramework hooks (GlideCore + KmpGalleryShared)
    ios_cur = current.get("iosArm64Xcframework", {})
    if ios_cur.get("enabled"):
        if evaluate_ios_framework_threshold(
            label="iOS arm64 XCFramework",
            ios_cur=ios_cur,
            ios_base=baseline.get("iosArm64Xcframework", {}),
            default_max_stripped_bytes=IOS_MAX_STRIPPED_BYTES,
            findings=findings,
        ):
            failed = True

    ios_kmp_cur = current.get("iosKmpGalleryXcframework", {})
    if ios_kmp_cur.get("enabled"):
        if evaluate_ios_framework_threshold(
            label="iOS arm64 KmpGalleryShared XCFramework",
            ios_cur=ios_kmp_cur,
            ios_base=baseline.get("iosKmpGalleryXcframework", {}),
            default_max_stripped_bytes=IOS_KMP_GALLERY_MAX_STRIPPED_BYTES,
            findings=findings,
        ):
            failed = True
    elif "iosKmpGalleryXcframework" in current or "iosKmpGalleryXcframework" in baseline:
        findings.append(
            (
                "SKIP",
                "iOS arm64 KmpGalleryShared framework not built on host; skipped gracefully.",
            )
        )

    # 6. Phase 3 WasmJs production bundle hook (legacy --wasmjs-bundle-dir)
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
            if (
                decimal.Decimal(w_delta) * decimal.Decimal(100)
                > decimal.Decimal(base_gzip) * max_inc_pct
            ):
                wasm_reasons.append(
                    f"+{w_pct:.2f}% > +{max_inc_pct}% over baseline ({base_gzip} B)"
                )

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

    # 7. :samples:kmp-gallery:wasmJsApp production webpack bundle (<= +10% PR regression cap)
    kmp_wasm_base = baseline.get("kmpGalleryWasmJsBundle", {})
    kmp_wasm_cur = current.get("kmpGalleryWasmJsBundle", {})
    if kmp_wasm_base.get("enabled") and not kmp_wasm_cur.get("enabled"):
        fail("Current measurement JSON is missing enabled kmpGalleryWasmJsBundle required by baseline")
    if kmp_wasm_cur.get("enabled"):
        cur_gzip = int(kmp_wasm_cur.get("gzipBytes", -1))
        if cur_gzip < 0:
            fail("kmpGalleryWasmJsBundle.enabled=true requires integer gzipBytes")
        if kmp_wasm_base.get("enabled") and int(kmp_wasm_base.get("gzipBytes", 0)) > 0:
            max_inc_pct = decimal.Decimal(
                str(
                    kmp_wasm_base.get(
                        "maxIncreasePercent",
                        kmp_wasm_cur.get(
                            "maxIncreasePercent", KMP_GALLERY_WASMJS_MAX_INCREASE_PERCENT
                        ),
                    )
                )
            )
            if check_budget_increase(
                label=":samples:kmp-gallery:wasmJsApp gzipBytes",
                base_val=int(kmp_wasm_base["gzipBytes"]),
                cur_val=cur_gzip,
                max_bytes=None,
                max_percent=max_inc_pct,
                findings=findings,
            ):
                failed = True
        else:
            findings.append(
                (
                    "PASS",
                    f":samples:kmp-gallery:wasmJsApp gzipBytes {cur_gzip} B (baseline pending)",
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
        description="Measure Glide Android APK/DEX/AAR and KMP footprint metrics and enforce thresholds."
    )
    parser.add_argument("repo_root", help=argparse.SUPPRESS)
    build_grp = parser.add_mutually_exclusive_group()
    build_grp.add_argument(
        "--build",
        action="store_true",
        help="Force building Android release APKs, :glide-compose AAR, and :samples:kmp-gallery:wasmJsApp bundle.",
    )
    build_grp.add_argument(
        "--skip-build",
        action="store_true",
        help="Fail fast if required build outputs are missing instead of running Gradle.",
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
        help="Phase 2 hook: path to iOS arm64 .xcframework directory, .framework, or binary file.",
    )
    parser.add_argument(
        "--ios-kmp-gallery-xcframework",
        help="Path to iOS KmpGalleryShared.xcframework, .framework, or arm64 binary file.",
    )
    parser.add_argument(
        "--wasmjs-bundle-dir",
        help="Phase 3 hook: path to wasmJs production bundle directory (evaluated against wasmJsBundle).",
    )
    parser.add_argument(
        "--kmp-gallery-wasmjs-bundle-dir",
        help="Optional override path for :samples:kmp-gallery:wasmJsApp production webpack bundle directory.",
    )
    parser.add_argument("--baseline-apk-dir", help="Optional directory with baseline release APKs for diffuse.")
    parser.add_argument("--diffuse-bin", help="Optional path to diffuse CLI binary.")
    parser.add_argument("--apkanalyzer", help="Optional explicit path to apkanalyzer.")
    parser.add_argument("--d8", help="Optional explicit path to d8.")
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
        d8_exe, d8_jar = locate_d8(repo_root, args.d8)
        wasm_override = (
            Path(args.kmp_gallery_wasmjs_bundle_dir)
            if args.kmp_gallery_wasmjs_bundle_dir
            else None
        )
        resolved_apks, aar_file, kmp_wasm_dir = ensure_artifacts_built(
            repo_root=repo_root,
            force_build=args.build,
            skip_build=args.skip_build,
            init_script=args.init_script,
            extra_gradle_args=args.gradle_arg,
            wasmjs_bundle_override=wasm_override,
        )
        apk_paths_only = {k: v[0] for k, v in resolved_apks.items()}

        samples_data = {}
        for sample_key in ("gallery", "flickr", "kmpGallery"):
            apk_file, mapping_file = resolved_apks[sample_key]
            samples_data[sample_key] = measure_android_sample(
                repo_root=repo_root,
                sample_key=sample_key,
                apk_file=apk_file,
                mapping_file=mapping_file,
                apkanalyzer_exe=apkanalyzer_exe,
            )

        aar_data = measure_glide_compose_aar(
            repo_root=repo_root,
            aar_file=aar_file,
            d8_exe=d8_exe,
            d8_jar=d8_jar,
        )
        kmp_wasm_data = measure_wasmjs_bundle(
            bundle_dir=kmp_wasm_dir,
            repo_root=repo_root,
            include_target=False,
            max_increase_percent=KMP_GALLERY_WASMJS_MAX_INCREASE_PERCENT,
            module_name=KMP_GALLERY_WASMJS_CONFIG["module"],
        )

        current = {
            "schemaVersion": 1,
            "glideVersion": read_glide_version(repo_root),
            "baselineCommit": read_git_short_sha(repo_root),
            "samples": samples_data,
            "glideComposeAar": aar_data,
            "thresholds": {
                "gallery": {
                    "maxGlideDexIncreaseBytes": GALLERY_MAX_GLIDE_DEX_INCREASE_BYTES,
                    "maxGlideDexIncreasePercent": GALLERY_MAX_GLIDE_DEX_INCREASE_PERCENT,
                },
                "flickr": {
                    "warnTotalDexIncreaseBytes": FLICKR_WARN_TOTAL_DEX_INCREASE_BYTES,
                    "maxTotalDexIncreaseBytes": FLICKR_MAX_TOTAL_DEX_INCREASE_BYTES,
                },
                "kmpGallery": {
                    "maxGlideDexIncreaseBytes": KMP_GALLERY_MAX_GLIDE_DEX_INCREASE_BYTES,
                    "maxGlideDexIncreasePercent": KMP_GALLERY_MAX_GLIDE_DEX_INCREASE_PERCENT,
                    "maxGlideComposeDexIncreaseBytes": KMP_GALLERY_MAX_GLIDE_COMPOSE_DEX_INCREASE_BYTES,
                    "maxGlideComposeDexIncreasePercent": KMP_GALLERY_MAX_GLIDE_COMPOSE_DEX_INCREASE_PERCENT,
                    "maxTotalDexIncreaseBytes": KMP_GALLERY_MAX_TOTAL_DEX_INCREASE_BYTES,
                    "maxTotalDexIncreasePercent": KMP_GALLERY_MAX_TOTAL_DEX_INCREASE_PERCENT,
                },
                "glideComposeAar": {
                    "maxAarIncreasePercent": GLIDE_COMPOSE_AAR_MAX_INCREASE_PERCENT,
                    "maxDexIncreaseBytes": GLIDE_COMPOSE_DEX_MAX_INCREASE_BYTES,
                    "maxDexIncreasePercent": GLIDE_COMPOSE_DEX_MAX_INCREASE_PERCENT,
                },
            },
            "iosArm64Xcframework": {
                "enabled": False,
                "maxStrippedBytes": IOS_MAX_STRIPPED_BYTES,
            },
            "iosKmpGalleryXcframework": {
                "enabled": False,
                "maxStrippedBytes": IOS_KMP_GALLERY_MAX_STRIPPED_BYTES,
                "maxIncreasePercent": IOS_KMP_GALLERY_MAX_INCREASE_PERCENT,
            },
            "wasmJsBundle": {
                "enabled": False,
                "targetGzipBytes": WASMJS_TARGET_GZIP_BYTES,
                "maxIncreasePercent": WASMJS_MAX_INCREASE_PERCENT,
            },
            "kmpGalleryWasmJsBundle": kmp_wasm_data,
        }

    # Apply Phase 2/3 and KmpGallery CLI hooks if provided (or auto-discover iOS KmpGalleryShared in live mode)
    if args.ios_xcframework:
        current["iosArm64Xcframework"] = measure_ios_xcframework(Path(args.ios_xcframework))
    else:
        current.setdefault(
            "iosArm64Xcframework",
            {"enabled": False, "maxStrippedBytes": IOS_MAX_STRIPPED_BYTES},
        )

    if args.ios_kmp_gallery_xcframework:
        current["iosKmpGalleryXcframework"] = measure_ios_xcframework(
            Path(args.ios_kmp_gallery_xcframework),
            max_stripped_bytes=IOS_KMP_GALLERY_MAX_STRIPPED_BYTES,
            max_increase_percent=IOS_KMP_GALLERY_MAX_INCREASE_PERCENT,
        )
    elif not args.current_json:
        discovered_ios_kmp = discover_ios_kmp_gallery_xcframework(repo_root)
        if discovered_ios_kmp is not None:
            current["iosKmpGalleryXcframework"] = measure_ios_xcframework(
                discovered_ios_kmp,
                max_stripped_bytes=IOS_KMP_GALLERY_MAX_STRIPPED_BYTES,
                max_increase_percent=IOS_KMP_GALLERY_MAX_INCREASE_PERCENT,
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

    if args.current_json and args.kmp_gallery_wasmjs_bundle_dir:
        current["kmpGalleryWasmJsBundle"] = measure_wasmjs_bundle(
            bundle_dir=Path(args.kmp_gallery_wasmjs_bundle_dir),
            repo_root=repo_root,
            include_target=False,
            max_increase_percent=KMP_GALLERY_WASMJS_MAX_INCREASE_PERCENT,
            module_name=KMP_GALLERY_WASMJS_CONFIG["module"],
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
        existing_obj: Optional[Dict[str, Any]] = None
        if wb_path.is_file():
            try:
                existing = json.loads(wb_path.read_text(encoding="utf-8"))
                if isinstance(existing, dict):
                    existing_obj = existing
            except Exception as exc:
                fail(f"Existing baseline file {wb_path} is not valid JSON: {exc}")
        elif baseline_data:
            existing_obj = baseline_data

        if existing_obj:
            if "buildVelocity" in existing_obj:
                baseline_out["buildVelocity"] = existing_obj["buildVelocity"]
            for sec in (
                "iosArm64Xcframework",
                "iosKmpGalleryXcframework",
                "wasmJsBundle",
                "kmpGalleryWasmJsBundle",
            ):
                if (
                    isinstance(existing_obj.get(sec), dict)
                    and "note" in existing_obj[sec]
                    and isinstance(baseline_out.get(sec), dict)
                    and "note" not in baseline_out[sec]
                ):
                    baseline_out[sec]["note"] = existing_obj[sec]["note"]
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
