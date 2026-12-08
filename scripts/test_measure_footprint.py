#!/usr/bin/env python3
"""Automated unit and integration tests for scripts/measure_footprint.sh and scripts/verify_config_cache.sh."""

import copy
import gzip
import json
import os
import shutil
import struct
import subprocess
import sys
import tempfile
import types
import unittest
import zipfile
from unittest import mock
from pathlib import Path
from typing import Any, Dict, List, Optional, Sequence, Tuple


REPO_ROOT = Path(__file__).resolve().parent.parent
MEASURE_SCRIPT = REPO_ROOT / "scripts" / "measure_footprint.sh"
CC_SCRIPT = REPO_ROOT / "scripts" / "verify_config_cache.sh"
BASELINE_FILE = REPO_ROOT / "footprint-baseline.json"


def make_synthetic_baseline() -> Dict:
    return {
        "schemaVersion": 1,
        "glideVersion": "5.0.10",
        "baselineCommit": "deadbee",
        "samples": {
            "gallery": {
                "module": ":samples:gallery",
                "apkFile": "samples/gallery/build/outputs/apk/release/gallery-release.apk",
                "apkSizeBytes": 1802050,
                "totalDexSizeBytes": 1629912,
                "dexMethodCount": 11207,
                "glideDexSizeBytes": 195758,
                "kotlinKmpRuntimeDexSizeBytes": 184347,
                "kotlinKmpRuntimeBreakdown": {
                    "kotlin": 81511,
                    "kotlinx": 102836,
                    "okio": 0,
                },
            },
            "flickr": {
                "module": ":samples:flickr",
                "apkFile": "samples/flickr/build/outputs/apk/release/flickr-release.apk",
                "apkSizeBytes": 973393,
                "totalDexSizeBytes": 1164424,
                "dexMethodCount": 9923,
                "glideDexSizeBytes": 215346,
                "kotlinKmpRuntimeDexSizeBytes": 18166,
                "kotlinKmpRuntimeBreakdown": {
                    "kotlin": 17660,
                    "kotlinx": 506,
                    "okio": 0,
                },
            },
        },
        "thresholds": {
            "gallery": {
                "maxGlideDexIncreaseBytes": 102400,
                "maxGlideDexIncreasePercent": 10.0,
            },
            "flickr": {
                "warnTotalDexIncreaseBytes": 256000,
                "maxTotalDexIncreaseBytes": 307200,
            },
        },
        "iosArm64Xcframework": {
            "enabled": False,
            "maxStrippedBytes": 2097152,
        },
        "wasmJsBundle": {
            "enabled": False,
            "targetGzipBytes": 512000,
            "maxIncreasePercent": 10.0,
        },
        "buildVelocity": {
            "tasks": [
                ":library:compileDebugJavaWithJavac",
                ":kmpMetricsCheck",
                ":samples:flickr:assembleRelease",
                ":samples:gallery:assembleRelease",
            ],
            "coldBuildSeconds": 10.0,
            "warmBuildSeconds": 5.0,
            "maxRegressionPercent": 15.0,
            "requiredHitRatePercent": 100,
        },
    }


def make_synthetic_kmp_baseline() -> Dict[str, Any]:
    base = make_synthetic_baseline()
    base["samples"]["gallery"]["glideComposeDexSizeBytes"] = 0
    base["samples"]["flickr"]["glideComposeDexSizeBytes"] = 0
    base["samples"]["flickr"]["androidxComposeDexSizeBytes"] = 0
    base["samples"]["kmpGallery"] = {
        "module": ":samples:kmp-gallery:androidApp",
        "apkFile": "samples/kmp-gallery/androidApp/build/outputs/apk/release/androidApp-release.apk",
        "apkSizeBytes": 1_200_000,
        "totalDexSizeBytes": 2_000_000,
        "dexMethodCount": 14_000,
        "glideDexSizeBytes": 180_000,
        "glideComposeDexSizeBytes": 33_000,
        "kotlinKmpRuntimeDexSizeBytes": 280_000,
        "kotlinKmpRuntimeBreakdown": {"kotlin": 120_000, "kotlinx": 130_000, "okio": 30_000},
    }
    base["glideComposeAar"] = {
        "module": ":glide-compose",
        "aarFile": "glide-compose/build/outputs/aar/glide-compose.aar",
        "aarSizeBytes": 300_000,
        "classesJarSizeBytes": 310_000,
        "dexSizeBytes": 310_000,
        "dexMethodCount": 1_800,
    }
    base["thresholds"]["kmpGallery"] = {
        "maxGlideDexIncreaseBytes": 102400,
        "maxGlideDexIncreasePercent": 10.0,
        "maxGlideComposeDexIncreaseBytes": 51200,
        "maxGlideComposeDexIncreasePercent": 10.0,
        "maxTotalDexIncreaseBytes": 307200,
        "maxTotalDexIncreasePercent": 10.0,
    }
    base["thresholds"]["glideComposeAar"] = {
        "maxAarIncreasePercent": 10.0,
        "maxDexIncreaseBytes": 102400,
        "maxDexIncreasePercent": 10.0,
    }
    base["iosKmpGalleryXcframework"] = {
        "enabled": False,
        "maxStrippedBytes": 115_343_360,
        "maxIncreasePercent": 10.0,
    }
    base["kmpGalleryWasmJsBundle"] = {
        "enabled": True,
        "module": ":samples:kmp-gallery:wasmJsApp",
        "maxIncreasePercent": 10.0,
        "gzipBytes": 4_000_000,
        "rawBytes": 11_000_000,
        "jsGzipBytes": 60_000,
        "wasmGzipBytes": 3_940_000,
        "fileCount": 3,
    }
    return base


def write_zip_bytes(path: Path, entries: Dict[str, bytes]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(path, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        for name, data in entries.items():
            zf.writestr(name, data)


def _encode_uleb128(value: int) -> bytes:
    out = bytearray()
    while True:
        b = value & 0x7F
        value >>= 7
        if value != 0:
            out.append(b | 0x80)
        else:
            out.append(b)
            break
    return bytes(out)


def build_synthetic_dex(
    type_descriptors: Sequence[str],
    method_ids_size: int = 16,
    code_insns_per_class: int = 16,
) -> bytes:
    """Build a minimal valid DEX binary compatible with analyze_dex_bytes_python."""
    n = len(type_descriptors)
    header_size = 112
    string_ids_off = header_size
    type_ids_off = string_ids_off + 4 * n
    class_defs_off = type_ids_off + 4 * n
    data_start = class_defs_off + 32 * n

    buf = bytearray(data_start)
    string_offsets: List[int] = []
    for desc in type_descriptors:
        string_offsets.append(len(buf))
        raw = desc.encode("utf-8")
        buf.extend(_encode_uleb128(len(desc)))
        buf.extend(raw)
        buf.append(0)

    class_data_offsets: List[int] = []
    for _ in type_descriptors:
        while len(buf) % 4 != 0:
            buf.append(0)
        code_off = len(buf)
        buf.extend(struct.pack("<HHHHII", 1, 1, 0, 0, 0, code_insns_per_class))
        buf.extend(b"\x00\x00" * code_insns_per_class)
        class_data_offsets.append(len(buf))
        buf.extend(b"\x00\x00\x01\x00")
        buf.extend(_encode_uleb128(0))
        buf.extend(_encode_uleb128(1))
        buf.extend(_encode_uleb128(code_off))

    for i, off in enumerate(string_offsets):
        struct.pack_into("<I", buf, string_ids_off + i * 4, off)
        struct.pack_into("<I", buf, type_ids_off + i * 4, i)
        struct.pack_into(
            "<IIIIIIII",
            buf,
            class_defs_off + i * 32,
            i,
            1,
            0xFFFFFFFF,
            0,
            0xFFFFFFFF,
            0,
            class_data_offsets[i],
            0,
        )

    buf[0:8] = b"dex\n035\x00"
    struct.pack_into("<III", buf, 32, len(buf), header_size, 0x12345678)
    struct.pack_into("<II", buf, 56, n, string_ids_off)
    struct.pack_into("<II", buf, 64, n, type_ids_off)
    struct.pack_into("<I", buf, 88, method_ids_size)
    struct.pack_into("<II", buf, 96, n, class_defs_off)
    return bytes(buf)


def create_synthetic_measure_workspace(
    tmp_dir: Path, populate_artifacts: bool = True
) -> Dict[str, Any]:
    """Create an isolated synthetic repo layout with mock apkanalyzer/d8 tools."""
    repo_dir = tmp_dir / "repo"
    script_copy = repo_dir / "scripts" / "measure_footprint.sh"
    script_copy.parent.mkdir(parents=True, exist_ok=True)
    shutil.copy2(MEASURE_SCRIPT, script_copy)
    script_copy.chmod(0o755)
    (repo_dir / "gradle.properties").write_text("VERSION_NAME=5.0.10\n", encoding="utf-8")

    glide_dex = build_synthetic_dex(("La/a;", "Lb/a;"), method_ids_size=120, code_insns_per_class=24)
    kmp_dex = build_synthetic_dex(
        ("La/a;", "La/b;", "Lb/a;"), method_ids_size=240, code_insns_per_class=24
    )
    aar_dex = build_synthetic_dex(("La/b;",), method_ids_size=80, code_insns_per_class=16)

    std_map = "com.bumptech.glide.Glide -> a.a:\nkotlin.Unit -> b.a:\n"
    kmp_map = (
        "com.bumptech.glide.Glide -> a.a:\n"
        "com.bumptech.glide.compose.GlideImage -> a.b:\n"
        "kotlin.Unit -> b.a:\n"
    )
    js_bytes = b"console.log('kmpGallery');\n" * 40
    wasm_bytes = b"\x00asm\x01\x00\x00\x00" + (b"W" * 4096)

    staged_dir = tmp_dir / "staged"
    gallery_apk_rel = "samples/gallery/build/outputs/apk/release/gallery-release.apk"
    flickr_apk_rel = "samples/flickr/build/outputs/apk/release/flickr-release.apk"
    kmp_apk_rel = "samples/kmp-gallery/androidApp/build/outputs/apk/release/androidApp-release.apk"
    aar_rel = "glide-compose/build/outputs/aar/glide-compose.aar"
    zip_artifacts = {
        gallery_apk_rel: {
            "classes.dex": glide_dex,
            "AndroidManifest.xml": b"<manifest/>",
        },
        flickr_apk_rel: {
            "classes.dex": glide_dex,
            "AndroidManifest.xml": b"<manifest/>",
        },
        kmp_apk_rel: {
            "classes.dex": kmp_dex,
            "AndroidManifest.xml": b"<manifest/>",
        },
        aar_rel: {
            "AndroidManifest.xml": b"<manifest/>",
            "classes.jar": b"PK\x03\x04dummy-classes-jar-payload",
        },
    }
    raw_artifacts = {
        "samples/gallery/build/outputs/mapping/release/mapping.txt": std_map.encode("utf-8"),
        "samples/flickr/build/outputs/mapping/release/mapping.txt": std_map.encode("utf-8"),
        "samples/kmp-gallery/androidApp/build/outputs/mapping/release/mapping.txt": kmp_map.encode(
            "utf-8"
        ),
        "samples/kmp-gallery/wasmJsApp/build/dist/wasmJs/productionExecutable/kmpGallery.js": js_bytes,
        "samples/kmp-gallery/wasmJsApp/build/dist/wasmJs/productionExecutable/skiko.wasm": wasm_bytes,
    }
    for rel, entries in zip_artifacts.items():
        write_zip_bytes(staged_dir / rel, entries)
    for rel, content in raw_artifacts.items():
        dest = staged_dir / rel
        dest.parent.mkdir(parents=True, exist_ok=True)
        dest.write_bytes(content)

    if populate_artifacts:
        shutil.copytree(staged_dir, repo_dir, dirs_exist_ok=True)

    aar_dex_file = tmp_dir / "aar_classes.dex"
    aar_dex_file.write_bytes(aar_dex)

    mock_apkanalyzer = tmp_dir / "mock_apkanalyzer"
    mock_apkanalyzer.write_text(
        "#!/usr/bin/env bash\n"
        "set -euo pipefail\n"
        'if [ "$1" = "dex" ] && [ "$2" = "references" ]; then\n'
        '  echo -e "classes.dex\\t12000"\n'
        "  exit 0\n"
        "fi\n"
        'if [ "$1" = "dex" ] && [ "$2" = "packages" ]; then\n'
        '  apk="${@: -1}"\n'
        '  if [[ "$apk" == *"kmp-gallery"* ]]; then\n'
        '    echo "P d 1 1 200000 com.bumptech.glide"\n'
        '    echo "P d 1 1 38000 com.bumptech.glide.compose"\n'
        '    echo "P d 1 1 10000 com.bumptech.glide.compose.resources"\n'
        '    echo "P d 1 1 135000 com.bumptech.glide.core"\n'
        '    echo "P d 1 1 11000 com.bumptech.glide.ktor"\n'
        '    echo "P d 1 1 130000 kotlin"\n'
        '    echo "P d 1 1 135000 kotlinx"\n'
        '    echo "P d 1 1 34000 okio"\n'
        "  else\n"
        '    echo "P d 1 1 195000 com.bumptech.glide"\n'
        '    echo "P d 1 1 80000 kotlin"\n'
        '    echo "P d 1 1 100000 kotlinx"\n'
        "  fi\n"
        "  exit 0\n"
        "fi\n"
        'echo "Unsupported apkanalyzer args: $*" >&2\n'
        "exit 1\n",
        encoding="utf-8",
    )
    mock_apkanalyzer.chmod(0o755)

    mock_d8 = tmp_dir / "mock_d8"
    mock_d8.write_text(
        "#!/usr/bin/env bash\n"
        "set -euo pipefail\n"
        'out_dir=""\n'
        'while [ "$#" -gt 0 ]; do\n'
        '  if [ "$1" = "--output" ]; then\n'
        '    out_dir="$2"\n'
        "    shift 2\n"
        "  else\n"
        "    shift\n"
        "  fi\n"
        "done\n"
        'mkdir -p "$out_dir"\n'
        f'cp "{aar_dex_file}" "$out_dir/classes.dex"\n',
        encoding="utf-8",
    )
    mock_d8.chmod(0o755)

    wasm_gz = len(gzip.compress(js_bytes, compresslevel=9, mtime=0)) + len(
        gzip.compress(wasm_bytes, compresslevel=9, mtime=0)
    )
    baseline = make_synthetic_kmp_baseline()
    baseline["samples"]["gallery"].update(
        {
            "apkSizeBytes": (staged_dir / gallery_apk_rel).stat().st_size,
            "totalDexSizeBytes": len(glide_dex),
            "glideDexSizeBytes": 195_000,
        }
    )
    baseline["samples"]["flickr"].update(
        {
            "apkSizeBytes": (staged_dir / flickr_apk_rel).stat().st_size,
            "totalDexSizeBytes": len(glide_dex),
            "glideDexSizeBytes": 195_000,
        }
    )
    baseline["samples"]["kmpGallery"].update(
        {
            "apkSizeBytes": (staged_dir / kmp_apk_rel).stat().st_size,
            "totalDexSizeBytes": len(kmp_dex),
            "glideDexSizeBytes": 200_000,
            "glideComposeDexSizeBytes": 38_000,
        }
    )
    baseline["glideComposeAar"].update(
        {
            "aarSizeBytes": (staged_dir / aar_rel).stat().st_size,
            "dexSizeBytes": len(aar_dex),
        }
    )
    baseline["kmpGalleryWasmJsBundle"]["gzipBytes"] = wasm_gz

    baseline_path = tmp_dir / "synthetic-baseline.json"
    baseline_path.write_text(json.dumps(baseline), encoding="utf-8")

    return {
        "repo_dir": repo_dir,
        "staged_dir": staged_dir,
        "measure_script": script_copy,
        "baseline_path": baseline_path,
        "mock_apkanalyzer": mock_apkanalyzer,
        "mock_d8": mock_d8,
    }


def run_cmd(
    args: List[str], env_overrides: Optional[Dict[str, str]] = None
) -> subprocess.CompletedProcess:
    env = os.environ.copy()
    env.pop("GITHUB_ACTIONS", None)
    env.pop("GITHUB_STEP_SUMMARY", None)
    if env_overrides:
        env.update(env_overrides)
    return subprocess.run(
        args,
        cwd=str(REPO_ROOT),
        env=env,
        capture_output=True,
        text=True,
        check=False,
    )


def load_measure_footprint_module() -> types.ModuleType:
    script_text = MEASURE_SCRIPT.read_text(encoding="utf-8")
    start_marker = "<<'PYEOF'\n"
    end_marker = "\nPYEOF"
    start_idx = script_text.index(start_marker) + len(start_marker)
    end_idx = script_text.rindex(end_marker)
    py_source = script_text[start_idx:end_idx]
    mod = types.ModuleType("measure_footprint_embedded")
    exec(compile(py_source, str(MEASURE_SCRIPT), "exec"), mod.__dict__)
    return mod


class MeasureFootprintTests(unittest.TestCase):
    def test_real_baseline_check_passes(self) -> None:
        self.assertTrue(BASELINE_FILE.is_file(), f"Missing {BASELINE_FILE}")
        baseline = json.loads(BASELINE_FILE.read_text(encoding="utf-8"))
        self.assertEqual(baseline.get("schemaVersion"), 1)
        self.assertTrue(baseline.get("glideVersion"))
        self.assertTrue(baseline.get("baselineCommit"))

        samples = baseline.get("samples", {})
        for key in ("gallery", "flickr", "kmpGallery"):
            self.assertIn(key, samples)
            for metric in ("apkSizeBytes", "totalDexSizeBytes", "dexMethodCount", "glideDexSizeBytes"):
                self.assertGreater(samples[key][metric], 0)
        self.assertEqual(samples["gallery"].get("glideComposeDexSizeBytes"), 0)
        self.assertEqual(samples["flickr"].get("glideComposeDexSizeBytes"), 0)
        self.assertEqual(samples["flickr"].get("androidxComposeDexSizeBytes"), 0)
        self.assertGreater(samples["kmpGallery"].get("glideComposeDexSizeBytes", 0), 0)

        self.assertGreater(baseline["glideComposeAar"]["aarSizeBytes"], 0)
        self.assertGreater(baseline["glideComposeAar"]["dexSizeBytes"], 0)
        self.assertTrue(baseline["kmpGalleryWasmJsBundle"]["enabled"])
        self.assertGreater(baseline["kmpGalleryWasmJsBundle"]["gzipBytes"], 0)
        self.assertEqual(baseline["buildVelocity"]["requiredHitRatePercent"], 100)

        res = run_cmd(
            [
                str(MEASURE_SCRIPT),
                "--baseline",
                str(BASELINE_FILE),
                "--current-json",
                str(BASELINE_FILE),
                "--check",
            ]
        )
        combined = res.stdout + "\n" + res.stderr
        self.assertEqual(res.returncode, 0, f"Real baseline check failed:\n{combined}")
        self.assertIn("PASS", res.stdout)
        self.assertIn("gallery", res.stdout)
        self.assertIn("flickr", res.stdout)
        self.assertIn("kmpGallery", res.stdout)
        self.assertIn("glideComposeAar", res.stdout)
        self.assertIn("kmpGalleryWasmJs", res.stdout)
        self.assertIn("zero-bleed", res.stdout)

    def test_gallery_over_100kb_bytes_fails_even_under_10_percent(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            base = make_synthetic_baseline()
            base["samples"]["gallery"]["glideDexSizeBytes"] = 2_000_000
            cur = copy.deepcopy(base)
            cur["samples"]["gallery"]["glideDexSizeBytes"] = 2_000_000 + 107_520  # +105 KB (~5.38%)

            bpath = Path(tmp) / "base.json"
            cpath = Path(tmp) / "cur.json"
            bpath.write_text(json.dumps(base), encoding="utf-8")
            cpath.write_text(json.dumps(cur), encoding="utf-8")

            res = run_cmd(
                [
                    str(MEASURE_SCRIPT),
                    "--baseline",
                    str(bpath),
                    "--current-json",
                    str(cpath),
                    "--check",
                ],
                env_overrides={"GITHUB_ACTIONS": "true"},
            )
            combined = res.stdout + "\n" + res.stderr
            self.assertNotEqual(res.returncode, 0, combined)
            self.assertIn("+107520 B > +102400 B", combined)
            self.assertIn("::error file=footprint-baseline.json::", combined)

    def test_gallery_exact_100kb_passes_when_under_10_percent(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            base = make_synthetic_baseline()
            base["samples"]["gallery"]["glideDexSizeBytes"] = 2_000_000
            cur = copy.deepcopy(base)
            cur["samples"]["gallery"]["glideDexSizeBytes"] = 2_000_000 + 102_400

            bpath = Path(tmp) / "base.json"
            cpath = Path(tmp) / "cur.json"
            bpath.write_text(json.dumps(base), encoding="utf-8")
            cpath.write_text(json.dumps(cur), encoding="utf-8")

            res = run_cmd(
                [
                    str(MEASURE_SCRIPT),
                    "--baseline",
                    str(bpath),
                    "--current-json",
                    str(cpath),
                    "--check",
                ]
            )
            self.assertEqual(res.returncode, 0, res.stdout + "\n" + res.stderr)

    def test_gallery_over_10_percent_fails_even_under_100kb(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            base = make_synthetic_baseline()
            cur = copy.deepcopy(base)
            # +21,534 bytes on 195,758 is +11.00% (< 102,400 bytes)
            cur["samples"]["gallery"]["glideDexSizeBytes"] = 195_758 + 21_534

            bpath = Path(tmp) / "base.json"
            cpath = Path(tmp) / "cur.json"
            bpath.write_text(json.dumps(base), encoding="utf-8")
            cpath.write_text(json.dumps(cur), encoding="utf-8")

            res = run_cmd(
                [
                    str(MEASURE_SCRIPT),
                    "--baseline",
                    str(bpath),
                    "--current-json",
                    str(cpath),
                    "--check",
                ]
            )
            combined = res.stdout + "\n" + res.stderr
            self.assertNotEqual(res.returncode, 0, combined)
            self.assertIn("> +10.0%", combined)

    def test_gallery_exact_10_percent_passes(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            base = make_synthetic_baseline()
            base["samples"]["gallery"]["glideDexSizeBytes"] = 100_000
            cur = copy.deepcopy(base)
            cur["samples"]["gallery"]["glideDexSizeBytes"] = 110_000

            bpath = Path(tmp) / "base.json"
            cpath = Path(tmp) / "cur.json"
            bpath.write_text(json.dumps(base), encoding="utf-8")
            cpath.write_text(json.dumps(cur), encoding="utf-8")

            res = run_cmd(
                [
                    str(MEASURE_SCRIPT),
                    "--baseline",
                    str(bpath),
                    "--current-json",
                    str(cpath),
                    "--check",
                ]
            )
            self.assertEqual(res.returncode, 0, res.stdout + "\n" + res.stderr)

    def test_gallery_within_both_bounds_passes(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            base = make_synthetic_baseline()
            cur = copy.deepcopy(base)
            cur["samples"]["gallery"]["glideDexSizeBytes"] += 5_000

            bpath = Path(tmp) / "base.json"
            cpath = Path(tmp) / "cur.json"
            bpath.write_text(json.dumps(base), encoding="utf-8")
            cpath.write_text(json.dumps(cur), encoding="utf-8")

            res = run_cmd(
                [
                    str(MEASURE_SCRIPT),
                    "--baseline",
                    str(bpath),
                    "--current-json",
                    str(cpath),
                    "--check",
                ]
            )
            self.assertEqual(res.returncode, 0, res.stdout + "\n" + res.stderr)

    def test_flickr_260kb_warns_and_passes(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            base = make_synthetic_baseline()
            cur = copy.deepcopy(base)
            cur["samples"]["flickr"]["totalDexSizeBytes"] += 266_240  # +260 KB

            bpath = Path(tmp) / "base.json"
            cpath = Path(tmp) / "cur.json"
            bpath.write_text(json.dumps(base), encoding="utf-8")
            cpath.write_text(json.dumps(cur), encoding="utf-8")

            res_local = run_cmd(
                [
                    str(MEASURE_SCRIPT),
                    "--baseline",
                    str(bpath),
                    "--current-json",
                    str(cpath),
                    "--check",
                ]
            )
            self.assertEqual(res_local.returncode, 0, res_local.stdout + "\n" + res_local.stderr)
            self.assertIn("WARNING:", res_local.stdout)

            res_gha = run_cmd(
                [
                    str(MEASURE_SCRIPT),
                    "--baseline",
                    str(bpath),
                    "--current-json",
                    str(cpath),
                    "--check",
                ],
                env_overrides={"GITHUB_ACTIONS": "true"},
            )
            self.assertEqual(res_gha.returncode, 0, res_gha.stdout + "\n" + res_gha.stderr)
            self.assertIn("WARNING:", res_gha.stdout)
            self.assertIn("::warning file=footprint-baseline.json::", res_gha.stdout)

    def test_flickr_300kb_exact_warns_and_passes(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            base = make_synthetic_baseline()
            cur = copy.deepcopy(base)
            cur["samples"]["flickr"]["totalDexSizeBytes"] += 307_200

            bpath = Path(tmp) / "base.json"
            cpath = Path(tmp) / "cur.json"
            bpath.write_text(json.dumps(base), encoding="utf-8")
            cpath.write_text(json.dumps(cur), encoding="utf-8")

            res = run_cmd(
                [
                    str(MEASURE_SCRIPT),
                    "--baseline",
                    str(bpath),
                    "--current-json",
                    str(cpath),
                    "--check",
                ]
            )
            self.assertEqual(res.returncode, 0, res.stdout + "\n" + res.stderr)
            self.assertIn("WARNING:", res.stdout)

    def test_flickr_310kb_fails(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            base = make_synthetic_baseline()
            cur = copy.deepcopy(base)
            cur["samples"]["flickr"]["totalDexSizeBytes"] += 317_440  # +310 KB

            bpath = Path(tmp) / "base.json"
            cpath = Path(tmp) / "cur.json"
            bpath.write_text(json.dumps(base), encoding="utf-8")
            cpath.write_text(json.dumps(cur), encoding="utf-8")

            res = run_cmd(
                [
                    str(MEASURE_SCRIPT),
                    "--baseline",
                    str(bpath),
                    "--current-json",
                    str(cpath),
                    "--check",
                ]
            )
            combined = res.stdout + "\n" + res.stderr
            self.assertNotEqual(res.returncode, 0, combined)
            self.assertIn("+317440 B > +307200 B", combined)

    def test_ios_xcframework_synthetic_and_layouts(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            base = make_synthetic_baseline()
            bpath = Path(tmp) / "base.json"
            bpath.write_text(json.dumps(base), encoding="utf-8")

            # Synthetic JSON pass & fail
            cur_pass = copy.deepcopy(base)
            cur_pass["iosArm64Xcframework"] = {
                "enabled": True,
                "maxStrippedBytes": 2097152,
                "strippedBytes": 2097152,
            }
            cpath = Path(tmp) / "cur.json"
            cpath.write_text(json.dumps(cur_pass), encoding="utf-8")
            res = run_cmd(
                [
                    str(MEASURE_SCRIPT),
                    "--baseline",
                    str(bpath),
                    "--current-json",
                    str(cpath),
                    "--check",
                ]
            )
            self.assertEqual(res.returncode, 0, res.stdout + "\n" + res.stderr)

            cur_fail = copy.deepcopy(base)
            cur_fail["iosArm64Xcframework"] = {
                "enabled": True,
                "maxStrippedBytes": 2097152,
                "strippedBytes": 2097153,
            }
            cpath.write_text(json.dumps(cur_fail), encoding="utf-8")
            res = run_cmd(
                [
                    str(MEASURE_SCRIPT),
                    "--baseline",
                    str(bpath),
                    "--current-json",
                    str(cpath),
                    "--check",
                ]
            )
            self.assertNotEqual(res.returncode, 0, res.stdout + "\n" + res.stderr)

            # Directory .xcframework layout (ignoring simulator slice)
            xc = Path(tmp) / "GlideCore.xcframework"
            sim_bin = xc / "ios-arm64_x86_64-simulator" / "GlideCore.framework" / "GlideCore"
            arm_bin = xc / "ios-arm64" / "GlideCore.framework" / "GlideCore"
            sim_bin.parent.mkdir(parents=True, exist_ok=True)
            arm_bin.parent.mkdir(parents=True, exist_ok=True)
            sim_bin.write_bytes(b"S" * 3_000_000)
            arm_bin.write_bytes(b"A" * 2_097_152)

            cbase = Path(tmp) / "cbase.json"
            cbase.write_text(json.dumps(base), encoding="utf-8")

            res_dir_pass = run_cmd(
                [
                    str(MEASURE_SCRIPT),
                    "--baseline",
                    str(bpath),
                    "--current-json",
                    str(cbase),
                    "--ios-xcframework",
                    str(xc),
                    "--check",
                ]
            )
            self.assertEqual(res_dir_pass.returncode, 0, res_dir_pass.stdout + "\n" + res_dir_pass.stderr)

            arm_bin.write_bytes(b"A" * 2_097_153)
            res_dir_fail = run_cmd(
                [
                    str(MEASURE_SCRIPT),
                    "--baseline",
                    str(bpath),
                    "--current-json",
                    str(cbase),
                    "--ios-xcframework",
                    str(xc),
                    "--check",
                ]
            )
            self.assertNotEqual(res_dir_fail.returncode, 0, res_dir_fail.stdout + "\n" + res_dir_fail.stderr)

            # Direct binary file layout
            direct_bin = Path(tmp) / "libGlideCore.a"
            direct_bin.write_bytes(b"B" * 2_097_152)
            res_file_pass = run_cmd(
                [
                    str(MEASURE_SCRIPT),
                    "--baseline",
                    str(bpath),
                    "--current-json",
                    str(cbase),
                    "--ios-xcframework",
                    str(direct_bin),
                    "--check",
                ]
            )
            self.assertEqual(res_file_pass.returncode, 0, res_file_pass.stdout + "\n" + res_file_pass.stderr)

    def test_ios_dynamic_limit_message_and_8mb_budget(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            # 1. Custom 8.0 MB limit (8388608 B): pass at 7,586,680 B, fail at 8,388,609 B
            base = make_synthetic_baseline()
            base["iosArm64Xcframework"] = {
                "enabled": False,
                "maxStrippedBytes": 8388608,
            }
            bpath = Path(tmp) / "base8m.json"
            cpath = Path(tmp) / "cur8m.json"
            bpath.write_text(json.dumps(base), encoding="utf-8")

            cur_pass = copy.deepcopy(base)
            cur_pass["iosArm64Xcframework"] = {
                "enabled": True,
                "maxStrippedBytes": 8388608,
                "strippedBytes": 7_586_680,
                "rawBytes": 7_900_000,
                "strippedWithTool": True,
            }
            cpath.write_text(json.dumps(cur_pass), encoding="utf-8")
            res_pass = run_cmd(
                [
                    str(MEASURE_SCRIPT),
                    "--baseline",
                    str(bpath),
                    "--current-json",
                    str(cpath),
                    "--check",
                ]
            )
            combined_pass = res_pass.stdout + "\n" + res_pass.stderr
            self.assertEqual(res_pass.returncode, 0, combined_pass)
            self.assertIn("8.0 MB limit", combined_pass)
            self.assertNotIn("2.0 MB limit", combined_pass)
            self.assertIn("strippedWithTool=true", combined_pass)

            cur_fail = copy.deepcopy(base)
            cur_fail["iosArm64Xcframework"] = {
                "enabled": True,
                "maxStrippedBytes": 8388608,
                "strippedBytes": 8_388_609,
                "rawBytes": 8_500_000,
                "strippedWithTool": True,
            }
            cpath.write_text(json.dumps(cur_fail), encoding="utf-8")
            res_fail = run_cmd(
                [
                    str(MEASURE_SCRIPT),
                    "--baseline",
                    str(bpath),
                    "--current-json",
                    str(cpath),
                    "--check",
                ]
            )
            combined_fail = res_fail.stdout + "\n" + res_fail.stderr
            self.assertNotEqual(res_fail.returncode, 0, combined_fail)
            self.assertIn("8388609 B > 8388608 B (8.0 MB limit)", combined_fail)
            self.assertNotIn("2.0 MB limit", combined_fail)

            # 2. Custom 2.0 MB limit still formats dynamically as "2.0 MB limit"
            base_2m = make_synthetic_baseline()
            base_2m["iosArm64Xcframework"]["maxStrippedBytes"] = 2097152
            bpath2 = Path(tmp) / "base2m.json"
            bpath2.write_text(json.dumps(base_2m), encoding="utf-8")
            cur_fail_2m = copy.deepcopy(base_2m)
            cur_fail_2m["iosArm64Xcframework"] = {
                "enabled": True,
                "maxStrippedBytes": 2097152,
                "strippedBytes": 2_097_153,
            }
            cpath2 = Path(tmp) / "cur2m.json"
            cpath2.write_text(json.dumps(cur_fail_2m), encoding="utf-8")
            res_fail_2m = run_cmd(
                [
                    str(MEASURE_SCRIPT),
                    "--baseline",
                    str(bpath2),
                    "--current-json",
                    str(cpath2),
                    "--check",
                ]
            )
            combined_2m = res_fail_2m.stdout + "\n" + res_fail_2m.stderr
            self.assertNotEqual(res_fail_2m.returncode, 0, combined_2m)
            self.assertIn("2097153 B > 2097152 B (2.0 MB limit)", combined_2m)

    def test_ios_darwin_strip_static_archive_fallback(self) -> None:
        mod = load_measure_footprint_module()
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            fw_bin = tmp_path / "releaseFramework" / "GlideCore.framework" / "GlideCore"
            fw_bin.parent.mkdir(parents=True, exist_ok=True)
            original_payload = b"!<arch>\n" + (b"X" * 100_000)
            fw_bin.write_bytes(original_payload)

            invocations: List[List[str]] = []
            seen_sizes_before_strip: List[int] = []

            def fake_subprocess_run(cmd, capture_output=False, text=False, check=False):
                invocations.append(list(cmd))
                target = Path(cmd[-1])
                seen_sizes_before_strip.append(target.stat().st_size)
                if cmd[:3] == ["strip", "-S", "-x"]:
                    # Simulate Darwin strip rejecting -x on a Mach-O static archive and
                    # leaving a partially truncated temp file behind.
                    target.write_bytes(b"corrupted")
                    return subprocess.CompletedProcess(
                        cmd, returncode=1, stdout="", stderr="strip: -x not allowed on archive"
                    )
                if cmd[:2] == ["strip", "-S"]:
                    # Verify clean re-copy restored original payload before fallback ran.
                    self.assertEqual(target.read_bytes(), original_payload)
                    target.write_bytes(original_payload[:75_000])
                    return subprocess.CompletedProcess(cmd, returncode=0, stdout="", stderr="")
                raise AssertionError(f"Unexpected strip command: {cmd}")

            with (
                mock.patch.object(mod.platform, "system", return_value="Darwin"),
                mock.patch.object(mod.shutil, "which", side_effect=lambda name: "/usr/bin/strip" if name == "strip" else None),
                mock.patch.object(mod.subprocess, "run", side_effect=fake_subprocess_run),
            ):
                result = mod.measure_ios_xcframework(tmp_path / "releaseFramework")

            self.assertEqual(len(invocations), 2)
            self.assertEqual(invocations[0][:3], ["strip", "-S", "-x"])
            self.assertEqual(invocations[1][:2], ["strip", "-S"])
            self.assertEqual(seen_sizes_before_strip, [len(original_payload), len(original_payload)])
            self.assertTrue(result["strippedWithTool"])
            self.assertEqual(result["rawBytes"], len(original_payload))
            self.assertEqual(result["strippedBytes"], 75_000)
            self.assertEqual(result["maxStrippedBytes"], 8388608)

    def test_wasmjs_bundle_thresholds_and_dir(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            base = make_synthetic_baseline()
            bpath = Path(tmp) / "base.json"
            cpath = Path(tmp) / "cur.json"

            # 1. Baseline disabled, <= 512000 passes
            bpath.write_text(json.dumps(base), encoding="utf-8")
            cur_pass = copy.deepcopy(base)
            cur_pass["wasmJsBundle"] = {
                "enabled": True,
                "targetGzipBytes": 512000,
                "maxIncreasePercent": 10.0,
                "gzipBytes": 512000,
            }
            cpath.write_text(json.dumps(cur_pass), encoding="utf-8")
            res = run_cmd(
                [str(MEASURE_SCRIPT), "--baseline", str(bpath), "--current-json", str(cpath), "--check"]
            )
            self.assertEqual(res.returncode, 0, res.stdout + "\n" + res.stderr)

            # 2. > 512000 fails
            cur_over_cap = copy.deepcopy(base)
            cur_over_cap["wasmJsBundle"] = {
                "enabled": True,
                "targetGzipBytes": 512000,
                "maxIncreasePercent": 10.0,
                "gzipBytes": 512001,
            }
            cpath.write_text(json.dumps(cur_over_cap), encoding="utf-8")
            res = run_cmd(
                [str(MEASURE_SCRIPT), "--baseline", str(bpath), "--current-json", str(cpath), "--check"]
            )
            self.assertNotEqual(res.returncode, 0, res.stdout + "\n" + res.stderr)

            # 3. Baseline enabled (300000): +10% exact (330000) passes, +10.0003% (330001) fails
            base_enabled = copy.deepcopy(base)
            base_enabled["wasmJsBundle"] = {
                "enabled": True,
                "targetGzipBytes": 512000,
                "maxIncreasePercent": 10.0,
                "gzipBytes": 300000,
            }
            bpath.write_text(json.dumps(base_enabled), encoding="utf-8")

            cur_10_pct = copy.deepcopy(base_enabled)
            cur_10_pct["wasmJsBundle"]["gzipBytes"] = 330000
            cpath.write_text(json.dumps(cur_10_pct), encoding="utf-8")
            res = run_cmd(
                [str(MEASURE_SCRIPT), "--baseline", str(bpath), "--current-json", str(cpath), "--check"]
            )
            self.assertEqual(res.returncode, 0, res.stdout + "\n" + res.stderr)

            cur_over_10_pct = copy.deepcopy(base_enabled)
            cur_over_10_pct["wasmJsBundle"]["gzipBytes"] = 330001
            cpath.write_text(json.dumps(cur_over_10_pct), encoding="utf-8")
            res = run_cmd(
                [str(MEASURE_SCRIPT), "--baseline", str(bpath), "--current-json", str(cpath), "--check"]
            )
            self.assertNotEqual(res.returncode, 0, res.stdout + "\n" + res.stderr)

            # 4. Real --wasmjs-bundle-dir directory test
            bpath.write_text(json.dumps(base), encoding="utf-8")
            cpath.write_text(json.dumps(base), encoding="utf-8")
            wasm_dir = Path(tmp) / "wasm_dist"
            wasm_dir.mkdir()
            (wasm_dir / "app.mjs").write_text("console.log('glide');\n" * 100, encoding="utf-8")
            (wasm_dir / "app.wasm").write_bytes(b"\x00asm\x01\x00\x00\x00" + b"A" * 4096)
            res_small = run_cmd(
                [
                    str(MEASURE_SCRIPT),
                    "--baseline",
                    str(bpath),
                    "--current-json",
                    str(cpath),
                    "--wasmjs-bundle-dir",
                    str(wasm_dir),
                    "--check",
                ]
            )
            self.assertEqual(res_small.returncode, 0, res_small.stdout + "\n" + res_small.stderr)

            # Incompressible random bytes > 512KB fails
            (wasm_dir / "large.wasm").write_bytes(os.urandom(520_000))
            res_large = run_cmd(
                [
                    str(MEASURE_SCRIPT),
                    "--baseline",
                    str(bpath),
                    "--current-json",
                    str(cpath),
                    "--wasmjs-bundle-dir",
                    str(wasm_dir),
                    "--check",
                ]
            )
            self.assertNotEqual(res_large.returncode, 0, res_large.stdout + "\n" + res_large.stderr)

    def test_write_baseline_preserves_build_velocity_and_writes_summary(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            base = make_synthetic_baseline()
            wb = Path(tmp) / "baseline.json"
            wb.write_text(json.dumps(base), encoding="utf-8")
            cur = copy.deepcopy(base)
            del cur["buildVelocity"]
            cpath = Path(tmp) / "cur.json"
            cpath.write_text(json.dumps(cur), encoding="utf-8")
            summary = Path(tmp) / "summary.md"

            res = run_cmd(
                [
                    str(MEASURE_SCRIPT),
                    "--baseline",
                    str(wb),
                    "--current-json",
                    str(cpath),
                    "--write-baseline",
                    str(wb),
                    "--check",
                ],
                env_overrides={"GITHUB_STEP_SUMMARY": str(summary)},
            )
            self.assertEqual(res.returncode, 0, res.stdout + "\n" + res.stderr)
            updated = json.loads(wb.read_text(encoding="utf-8"))
            self.assertIn("buildVelocity", updated)
            self.assertEqual(updated["buildVelocity"], base["buildVelocity"])
            self.assertTrue(summary.is_file())
            self.assertIn("Android & KMP Binary Footprint Report", summary.read_text(encoding="utf-8"))

    def test_diffuse_integration_with_mock_binary(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_dir = Path(tmp)
            ws = create_synthetic_measure_workspace(tmp_dir, populate_artifacts=True)
            mock_diffuse = tmp_dir / "diffuse"
            mock_diffuse.write_text(
                "#!/usr/bin/env bash\n"
                "echo \"MOCK DIFFUSE: $1 $2 $3\"\n",
                encoding="utf-8",
            )
            mock_diffuse.chmod(0o755)

            base_apk_dir = tmp_dir / "base-apks"
            base_apk_dir.mkdir()
            (base_apk_dir / "gallery-release.apk").write_bytes(b"PK\x03\x04dummy")
            (base_apk_dir / "flickr-release.apk").write_bytes(b"PK\x03\x04dummy")
            (base_apk_dir / "kmpGallery-release.apk").write_bytes(b"PK\x03\x04dummy")

            summary = tmp_dir / "summary.md"
            res = run_cmd(
                [
                    str(ws["measure_script"]),
                    "--skip-build",
                    "--baseline",
                    str(ws["baseline_path"]),
                    "--baseline-apk-dir",
                    str(base_apk_dir),
                    "--diffuse-bin",
                    str(mock_diffuse),
                    "--apkanalyzer",
                    str(ws["mock_apkanalyzer"]),
                    "--d8",
                    str(ws["mock_d8"]),
                    "--check",
                ],
                env_overrides={"GITHUB_STEP_SUMMARY": str(summary)},
            )
            combined = res.stdout + "\n" + res.stderr
            self.assertEqual(res.returncode, 0, combined)
            self.assertIn("PASS", res.stdout)
            self.assertIn("zero-bleed", res.stdout)
            self.assertIn("Diffuse APK Diff", res.stdout)
            self.assertIn("MOCK DIFFUSE: diff", res.stdout)
            self.assertIn("MOCK DIFFUSE: diff", summary.read_text(encoding="utf-8"))

    def test_ensure_artifacts_built_and_skip_build_hermetic(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_dir = Path(tmp)
            ws = create_synthetic_measure_workspace(tmp_dir, populate_artifacts=False)
            repo_dir = ws["repo_dir"]
            staged_dir = ws["staged_dir"]

            res_skip = run_cmd(
                [
                    str(ws["measure_script"]),
                    "--skip-build",
                    "--baseline",
                    str(ws["baseline_path"]),
                    "--apkanalyzer",
                    str(ws["mock_apkanalyzer"]),
                    "--d8",
                    str(ws["mock_d8"]),
                    "--check",
                ]
            )
            self.assertNotEqual(res_skip.returncode, 0)
            self.assertIn("Missing build outputs under --skip-build", res_skip.stderr)
            self.assertIn("gallery release APK", res_skip.stderr)
            self.assertIn(":glide-compose release AAR", res_skip.stderr)
            self.assertIn(":samples:kmp-gallery:wasmJsApp bundle", res_skip.stderr)

            args_log = tmp_dir / "gradlew_args.txt"
            stub_gradlew = repo_dir / "gradlew"
            stub_gradlew.write_text(
                "#!/usr/bin/env bash\n"
                "set -euo pipefail\n"
                f'printf "%s\\n" "$@" > "{args_log}"\n'
                f'cp -a "{staged_dir}/." "{repo_dir}/"\n',
                encoding="utf-8",
            )
            stub_gradlew.chmod(0o755)

            fake_init = tmp_dir / "ci-init.gradle.kts"
            fake_init.write_text("// stub init\n", encoding="utf-8")

            res_build = run_cmd(
                [
                    str(ws["measure_script"]),
                    "--baseline",
                    str(ws["baseline_path"]),
                    "--init-script",
                    str(fake_init),
                    "--gradle-arg=--max-workers=4",
                    "--apkanalyzer",
                    str(ws["mock_apkanalyzer"]),
                    "--d8",
                    str(ws["mock_d8"]),
                    "--check",
                ]
            )
            self.assertEqual(res_build.returncode, 0, res_build.stdout + "\n" + res_build.stderr)
            self.assertIn("PASS", res_build.stdout)
            recorded_args = args_log.read_text(encoding="utf-8").splitlines()
            for expected_arg in (
                ":samples:gallery:assembleRelease",
                ":samples:flickr:assembleRelease",
                ":samples:kmp-gallery:androidApp:assembleRelease",
                ":glide-compose:bundleAndroidMainAar",
                ":samples:kmp-gallery:wasmJsApp:wasmJsBrowserDistribution",
                "--init-script",
                str(fake_init),
                "--max-workers=4",
            ):
                self.assertIn(expected_arg, recorded_args)

    def _make_kmp_baseline(self) -> Dict:
        return make_synthetic_kmp_baseline()

    def test_kmp_gallery_android_and_glide_compose_aar_thresholds(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            base = self._make_kmp_baseline()
            bpath = Path(tmp) / "base.json"
            cpath = Path(tmp) / "cur.json"
            bpath.write_text(json.dumps(base), encoding="utf-8")

            # Exact +10.0% across kmpGallery & glideComposeAar passes
            cur_ok = copy.deepcopy(base)
            cur_ok["samples"]["kmpGallery"]["glideDexSizeBytes"] = 198_000
            cur_ok["samples"]["kmpGallery"]["glideComposeDexSizeBytes"] = 36_300
            cur_ok["samples"]["kmpGallery"]["totalDexSizeBytes"] = 2_200_000
            cur_ok["glideComposeAar"]["aarSizeBytes"] = 330_000
            cur_ok["glideComposeAar"]["dexSizeBytes"] = 341_000
            cpath.write_text(json.dumps(cur_ok), encoding="utf-8")
            res_ok = run_cmd(
                [str(MEASURE_SCRIPT), "--baseline", str(bpath), "--current-json", str(cpath), "--check"]
            )
            self.assertEqual(res_ok.returncode, 0, res_ok.stdout + "\n" + res_ok.stderr)

            # Over +10.0% on glideComposeDexSizeBytes, aarSizeBytes, dexSizeBytes, or 0 compose DEX fails
            failure_cases = [
                (("samples", "kmpGallery", "glideComposeDexSizeBytes"), 36_301, "glideComposeDexSizeBytes"),
                (("samples", "kmpGallery", "glideComposeDexSizeBytes"), 0, "must be > 0"),
                (("glideComposeAar", "aarSizeBytes"), 330_001, "aarSizeBytes"),
                (("glideComposeAar", "dexSizeBytes"), 341_001, "dexSizeBytes"),
            ]
            for path_keys, bad_val, expected_token in failure_cases:
                cur_bad = copy.deepcopy(base)
                target = cur_bad
                for k in path_keys[:-1]:
                    target = target[k]
                target[path_keys[-1]] = bad_val
                cpath.write_text(json.dumps(cur_bad), encoding="utf-8")
                res_bad = run_cmd(
                    [str(MEASURE_SCRIPT), "--baseline", str(bpath), "--current-json", str(cpath), "--check"]
                )
                combined = res_bad.stdout + "\n" + res_bad.stderr
                self.assertNotEqual(res_bad.returncode, 0, combined)
                self.assertIn(expected_token, combined)

    def test_gallery_and_flickr_zero_bleed_enforcement(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            base = self._make_kmp_baseline()
            bpath = Path(tmp) / "base.json"
            cpath = Path(tmp) / "cur.json"
            bpath.write_text(json.dumps(base), encoding="utf-8")

            for sample_key, field_key in (
                ("flickr", "glideComposeDexSizeBytes"),
                ("flickr", "androidxComposeDexSizeBytes"),
                ("gallery", "glideComposeDexSizeBytes"),
            ):
                cur_bad = copy.deepcopy(base)
                cur_bad["samples"][sample_key][field_key] = 128
                cpath.write_text(json.dumps(cur_bad), encoding="utf-8")
                res_bad = run_cmd(
                    [str(MEASURE_SCRIPT), "--baseline", str(bpath), "--current-json", str(cpath), "--check"]
                )
                combined = res_bad.stdout + "\n" + res_bad.stderr
                self.assertNotEqual(res_bad.returncode, 0, combined)
                self.assertIn("zero-bleed violation", combined)

    def test_ios_kmp_gallery_xcframework_and_apple_kmp_ci_cli(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_dir = Path(tmp)
            base = self._make_kmp_baseline()
            bpath = tmp_dir / "base.json"
            cpath = tmp_dir / "cur.json"
            bpath.write_text(json.dumps(base), encoding="utf-8")
            cpath.write_text(json.dumps(base), encoding="utf-8")

            # Direct .framework layout for KmpGalleryShared
            fw_dir = tmp_dir / "KmpGalleryShared.framework"
            fw_dir.mkdir(parents=True)
            fw_bin = fw_dir / "KmpGalleryShared"
            fw_bin.write_bytes(b"K" * 12_000_000)

            res_fw_pass = run_cmd(
                [
                    str(MEASURE_SCRIPT),
                    "--baseline",
                    str(bpath),
                    "--current-json",
                    str(cpath),
                    "--ios-kmp-gallery-xcframework",
                    str(fw_dir),
                    "--check",
                ]
            )
            combined_pass = res_fw_pass.stdout + "\n" + res_fw_pass.stderr
            self.assertEqual(res_fw_pass.returncode, 0, combined_pass)
            self.assertIn("iosArm64-KmpGalleryShared", combined_pass)

            # Exact 110.0 MB ceiling passes; exceeding 110.0 MB ceiling fails
            fw_bin.write_bytes(b"K" * 115_343_360)
            res_fw_exact = run_cmd(
                [
                    str(MEASURE_SCRIPT),
                    "--baseline",
                    str(bpath),
                    "--current-json",
                    str(cpath),
                    "--ios-kmp-gallery-xcframework",
                    str(fw_dir),
                    "--check",
                ]
            )
            combined_exact = res_fw_exact.stdout + "\n" + res_fw_exact.stderr
            self.assertEqual(res_fw_exact.returncode, 0, combined_exact)
            self.assertIn("110.0 MB limit", combined_exact)

            fw_bin.write_bytes(b"K" * 115_343_361)
            res_fw_fail = run_cmd(
                [
                    str(MEASURE_SCRIPT),
                    "--baseline",
                    str(bpath),
                    "--current-json",
                    str(cpath),
                    "--ios-kmp-gallery-xcframework",
                    str(fw_dir),
                    "--check",
                ]
            )
            combined_fail = res_fw_fail.stdout + "\n" + res_fw_fail.stderr
            self.assertNotEqual(res_fw_fail.returncode, 0, combined_fail)
            self.assertIn("115343361 B > 115343360 B (110.0 MB limit)", combined_fail)

            # Exact apple-kmp CI CLI invocation against real footprint-baseline.json
            glide_fw_dir = tmp_dir / "releaseFramework"
            glide_fw_bin = glide_fw_dir / "GlideCore.framework" / "GlideCore"
            glide_fw_bin.parent.mkdir(parents=True, exist_ok=True)
            glide_fw_bin.write_bytes(b"G" * 7_586_680)
            fw_bin.write_bytes(b"K" * 104_723_632)
            res_ci = run_cmd(
                [
                    str(MEASURE_SCRIPT),
                    "--current-json",
                    str(BASELINE_FILE),
                    "--baseline",
                    str(BASELINE_FILE),
                    "--ios-xcframework",
                    str(glide_fw_dir),
                    "--ios-kmp-gallery-xcframework",
                    str(fw_dir),
                    "--check",
                ]
            )
            combined_ci = res_ci.stdout + "\n" + res_ci.stderr
            self.assertEqual(res_ci.returncode, 0, combined_ci)
            self.assertIn("8.0 MB limit", combined_ci)
            self.assertIn("110.0 MB limit", combined_ci)

    def test_kmp_gallery_wasmjs_bundle_regression_cap(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_dir = Path(tmp)
            base = self._make_kmp_baseline()
            bpath = tmp_dir / "base.json"
            cpath = tmp_dir / "cur.json"
            bpath.write_text(json.dumps(base), encoding="utf-8")

            # Exact +10.0% above 4.0 MB passes (not constrained by legacy 512 KB target)
            cur_ok = copy.deepcopy(base)
            cur_ok["kmpGalleryWasmJsBundle"]["gzipBytes"] = 4_400_000
            cpath.write_text(json.dumps(cur_ok), encoding="utf-8")
            res_ok = run_cmd(
                [str(MEASURE_SCRIPT), "--baseline", str(bpath), "--current-json", str(cpath), "--check"]
            )
            self.assertEqual(res_ok.returncode, 0, res_ok.stdout + "\n" + res_ok.stderr)

            # +1 byte over +10.0% fails
            cur_fail = copy.deepcopy(base)
            cur_fail["kmpGalleryWasmJsBundle"]["gzipBytes"] = 4_400_001
            cpath.write_text(json.dumps(cur_fail), encoding="utf-8")
            res_fail = run_cmd(
                [str(MEASURE_SCRIPT), "--baseline", str(bpath), "--current-json", str(cpath), "--check"]
            )
            combined_fail = res_fail.stdout + "\n" + res_fail.stderr
            self.assertNotEqual(res_fail.returncode, 0, combined_fail)
            self.assertIn(":samples:kmp-gallery:wasmJsApp", combined_fail)

            # Real directory override via --kmp-gallery-wasmjs-bundle-dir
            wasm_dir = tmp_dir / "kmp_wasm_dist"
            wasm_dir.mkdir()
            (wasm_dir / "kmpGallery.js").write_text("console.log('kmp');\n" * 50, encoding="utf-8")
            (wasm_dir / "skiko.wasm").write_bytes(b"\x00asm\x01\x00\x00\x00" + b"S" * 4096)
            cpath.write_text(json.dumps(base), encoding="utf-8")
            res_dir = run_cmd(
                [
                    str(MEASURE_SCRIPT),
                    "--baseline",
                    str(bpath),
                    "--current-json",
                    str(cpath),
                    "--kmp-gallery-wasmjs-bundle-dir",
                    str(wasm_dir),
                    "--check",
                ]
            )
            self.assertEqual(res_dir.returncode, 0, res_dir.stdout + "\n" + res_dir.stderr)

    def test_python_dex_fallback_and_missing_apkanalyzer(self) -> None:
        mod = load_measure_footprint_module()
        with tempfile.TemporaryDirectory() as tmp:
            tmp_dir = Path(tmp)
            with (
                mock.patch.object(mod, "iter_android_sdk_roots", return_value=[tmp_dir]),
                mock.patch.object(mod.shutil, "which", return_value=None),
            ):
                self.assertIsNone(mod.locate_apkanalyzer(REPO_ROOT))
            with self.assertRaises(SystemExit):
                mod.locate_apkanalyzer(REPO_ROOT, explicit_path=str(tmp_dir / "missing_apkanalyzer"))

            syn_dex = build_synthetic_dex(
                ("La/a;", "La/b;", "Lb/a;"),
                method_ids_size=42,
                code_insns_per_class=20,
            )
            syn_apk = tmp_dir / "samples/kmp-gallery/androidApp/build/outputs/apk/release/androidApp-release.apk"
            write_zip_bytes(syn_apk, {"classes.dex": syn_dex})
            syn_map = tmp_dir / "mapping.txt"
            syn_map.write_text(
                "com.bumptech.glide.Glide -> a.a:\n"
                "com.bumptech.glide.compose.GlideImage -> a.b:\n"
                "kotlin.Unit -> b.a:\n",
                encoding="utf-8",
            )

            method_count, pkg_sizes = mod.analyze_apk_dex_python(syn_apk, syn_map)
            self.assertEqual(method_count, 42)
            self.assertGreater(pkg_sizes.get("com.bumptech.glide", 0), 0)
            self.assertGreater(pkg_sizes.get("com.bumptech.glide.compose", 0), 0)
            self.assertGreater(
                pkg_sizes["com.bumptech.glide"],
                pkg_sizes["com.bumptech.glide.compose"],
            )
            self.assertGreater(pkg_sizes.get("kotlin", 0), 0)

            sample_metrics = mod.measure_android_sample(
                tmp_dir, "kmpGallery", syn_apk, syn_map, apkanalyzer_exe=None
            )
            self.assertEqual(sample_metrics["dexMethodCount"], 42)
            self.assertEqual(sample_metrics["glideDexSizeBytes"], pkg_sizes["com.bumptech.glide"])
            self.assertEqual(
                sample_metrics["glideComposeDexSizeBytes"],
                pkg_sizes["com.bumptech.glide.compose"],
            )
            self.assertEqual(
                sample_metrics["kotlinKmpRuntimeBreakdown"]["kotlin"],
                pkg_sizes["kotlin"],
            )


class VerifyConfigCacheTests(unittest.TestCase):
    def test_check_logs_pass_both_gradle_store_variants(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            r1 = Path(tmp) / "r1.log"
            r2 = Path(tmp) / "r2.log"
            r2.write_text(
                "Reusing configuration cache.\nBUILD SUCCESSFUL in 5s\nConfiguration cache entry reused.\n",
                encoding="utf-8",
            )

            # Gradle 9.4.1 store message
            r1.write_text(
                "Calculating task graph...\nBUILD SUCCESSFUL in 10s\nConfiguration cache entry stored.\n",
                encoding="utf-8",
            )
            res1 = run_cmd([str(CC_SCRIPT), "--check-logs", str(r1), str(r2)])
            self.assertEqual(res1.returncode, 0, res1.stdout + "\n" + res1.stderr)

            # 0 problems message variant
            r1.write_text(
                "0 problems were found storing the configuration cache.\nBUILD SUCCESSFUL in 10s\n",
                encoding="utf-8",
            )
            res2 = run_cmd([str(CC_SCRIPT), "--check-logs", str(r1), str(r2)])
            self.assertEqual(res2.returncode, 0, res2.stdout + "\n" + res2.stderr)

    def test_missing_reuse_on_run2_fails(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            r1 = Path(tmp) / "r1.log"
            r2 = Path(tmp) / "r2.log"
            r1.write_text(
                "BUILD SUCCESSFUL in 10s\nConfiguration cache entry stored.\n",
                encoding="utf-8",
            )
            r2.write_text(
                "BUILD SUCCESSFUL in 9s\nConfiguration cache entry stored.\n",
                encoding="utf-8",
            )
            res = run_cmd([str(CC_SCRIPT), "--check-logs", str(r1), str(r2)])
            combined = res.stdout + "\n" + res.stderr
            self.assertNotEqual(res.returncode, 0, combined)
            self.assertIn("Reusing configuration cache.", combined)

    def test_cc_problems_reported_fail_in_logs_and_html_report(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            r1 = Path(tmp) / "r1.log"
            r2 = Path(tmp) / "r2.log"
            r1.write_text(
                "1 problem was found storing the configuration cache.\nBUILD SUCCESSFUL in 10s\nConfiguration cache entry stored.\n",
                encoding="utf-8",
            )
            r2.write_text(
                "Reusing configuration cache.\nBUILD SUCCESSFUL in 5s\n",
                encoding="utf-8",
            )
            res = run_cmd([str(CC_SCRIPT), "--check-logs", str(r1), str(r2)])
            self.assertNotEqual(res.returncode, 0, res.stdout + "\n" + res.stderr)

            # Clean logs + HTML report with totalProblemCount = 1 fails
            r1.write_text(
                "BUILD SUCCESSFUL in 10s\nConfiguration cache entry stored.\n",
                encoding="utf-8",
            )
            rep_dir = Path(tmp) / "cc-reports"
            rep_dir.mkdir()
            html_file = rep_dir / "configuration-cache-report.html"
            html_file.write_text(
                "// begin-report-data\n"
                + json.dumps(
                    {
                        "totalProblemCount": 1,
                        "uniqueProblemCount": 1,
                        "diagnostics": [{"problem": "System.getenv"}],
                    }
                )
                + "\n// end-report-data\n",
                encoding="utf-8",
            )
            res_html_fail = run_cmd(
                [
                    str(CC_SCRIPT),
                    "--check-logs",
                    str(r1),
                    str(r2),
                    "--report-dir",
                    str(rep_dir),
                ]
            )
            self.assertNotEqual(res_html_fail.returncode, 0, res_html_fail.stdout + "\n" + res_html_fail.stderr)

            # Clean logs + HTML report with totalProblemCount = 0 and input diagnostics passes
            html_file.write_text(
                "// begin-report-data\n"
                + json.dumps(
                    {
                        "totalProblemCount": 0,
                        "uniqueProblemCount": 0,
                        "diagnostics": [{"input": [{"text": "file"}]}],
                    }
                )
                + "\n// end-report-data\n",
                encoding="utf-8",
            )
            res_html_pass = run_cmd(
                [
                    str(CC_SCRIPT),
                    "--check-logs",
                    str(r1),
                    str(r2),
                    "--report-dir",
                    str(rep_dir),
                ]
            )
            self.assertEqual(res_html_pass.returncode, 0, res_html_pass.stdout + "\n" + res_html_pass.stderr)

    def test_timing_regression_warn_vs_enforce(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            base = make_synthetic_baseline()
            bpath = Path(tmp) / "base.json"
            bpath.write_text(json.dumps(base), encoding="utf-8")

            r1 = Path(tmp) / "r1.log"
            r2 = Path(tmp) / "r2.log"
            r1.write_text(
                "BUILD SUCCESSFUL in 11.6s\nConfiguration cache entry stored.\n",
                encoding="utf-8",
            )
            r2.write_text(
                "Reusing configuration cache.\nBUILD SUCCESSFUL in 5.0s\n",
                encoding="utf-8",
            )

            # Without --enforce-timing: warns and passes
            res_warn = run_cmd(
                [
                    str(CC_SCRIPT),
                    "--check-logs",
                    str(r1),
                    str(r2),
                    "--baseline",
                    str(bpath),
                ],
                env_overrides={"GITHUB_ACTIONS": "true"},
            )
            self.assertEqual(res_warn.returncode, 0, res_warn.stdout + "\n" + res_warn.stderr)
            self.assertIn("WARNING:", res_warn.stdout)
            self.assertIn("::warning file=footprint-baseline.json::", res_warn.stdout)

            # With --enforce-timing: fails on cold > +15%
            res_fail_cold = run_cmd(
                [
                    str(CC_SCRIPT),
                    "--check-logs",
                    str(r1),
                    str(r2),
                    "--baseline",
                    str(bpath),
                    "--enforce-timing",
                ]
            )
            self.assertNotEqual(res_fail_cold.returncode, 0, res_fail_cold.stdout + "\n" + res_fail_cold.stderr)

            # Within +15% exact (11.5s, 5.75s) with --enforce-timing: passes
            r1.write_text(
                "BUILD SUCCESSFUL in 11.5s\nConfiguration cache entry stored.\n",
                encoding="utf-8",
            )
            r2.write_text(
                "Reusing configuration cache.\nBUILD SUCCESSFUL in 5.75s\n",
                encoding="utf-8",
            )
            res_ok = run_cmd(
                [
                    str(CC_SCRIPT),
                    "--check-logs",
                    str(r1),
                    str(r2),
                    "--baseline",
                    str(bpath),
                    "--enforce-timing",
                ]
            )
            self.assertEqual(res_ok.returncode, 0, res_ok.stdout + "\n" + res_ok.stderr)

            # Warm > +15% (5.8s) with --enforce-timing: fails
            r2.write_text(
                "Reusing configuration cache.\nBUILD SUCCESSFUL in 5.8s\n",
                encoding="utf-8",
            )
            res_fail_warm = run_cmd(
                [
                    str(CC_SCRIPT),
                    "--check-logs",
                    str(r1),
                    str(r2),
                    "--baseline",
                    str(bpath),
                    "--enforce-timing",
                ]
            )
            self.assertNotEqual(res_fail_warm.returncode, 0, res_fail_warm.stdout + "\n" + res_fail_warm.stderr)

    def test_required_hit_rate_and_write_baseline_and_tasks_fallback(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            r1 = Path(tmp) / "r1.log"
            r2 = Path(tmp) / "r2.log"
            r1.write_text(
                "BUILD SUCCESSFUL in 10s\nConfiguration cache entry stored.\n",
                encoding="utf-8",
            )
            r2.write_text(
                "Reusing configuration cache.\nBUILD SUCCESSFUL in 5s\n",
                encoding="utf-8",
            )

            # 1. --write-baseline emits requiredHitRatePercent: 100
            wb = Path(tmp) / "written_baseline.json"
            wb.write_text(json.dumps({"schemaVersion": 1}), encoding="utf-8")
            out_json = Path(tmp) / "cc_out.json"
            res_wb = run_cmd(
                [
                    str(CC_SCRIPT),
                    "--check-logs",
                    str(r1),
                    str(r2),
                    "--write-baseline",
                    str(wb),
                    "--output",
                    str(out_json),
                ]
            )
            self.assertEqual(res_wb.returncode, 0, res_wb.stdout + "\n" + res_wb.stderr)
            written = json.loads(wb.read_text(encoding="utf-8"))
            self.assertEqual(written["buildVelocity"]["requiredHitRatePercent"], 100)
            out_payload = json.loads(out_json.read_text(encoding="utf-8"))
            self.assertEqual(out_payload["ccHitRatePercent"], 100.0)
            self.assertEqual(out_payload["requiredHitRatePercent"], 100)

            # 2. --baseline falls back to baseline buildVelocity.tasks when --tasks/--task omitted
            base = make_synthetic_baseline()
            base["buildVelocity"]["tasks"] = [":custom:taskOne", ":custom:taskTwo"]
            bpath = Path(tmp) / "base.json"
            bpath.write_text(json.dumps(base), encoding="utf-8")
            res_fb = run_cmd(
                [
                    str(CC_SCRIPT),
                    "--check-logs",
                    str(r1),
                    str(r2),
                    "--baseline",
                    str(bpath),
                    "--output",
                    str(out_json),
                ]
            )
            self.assertEqual(res_fb.returncode, 0, res_fb.stdout + "\n" + res_fb.stderr)
            self.assertEqual(
                json.loads(out_json.read_text(encoding="utf-8"))["tasks"],
                [":custom:taskOne", ":custom:taskTwo"],
            )

            # 3. Invalid requiredHitRatePercent (> 100, <= 0, non-numeric) fails cleanly
            for bad_val in (101, 0, -5, "100", True):
                bad_base = make_synthetic_baseline()
                bad_base["buildVelocity"]["requiredHitRatePercent"] = bad_val
                bpath.write_text(json.dumps(bad_base), encoding="utf-8")
                res_bad = run_cmd(
                    [
                        str(CC_SCRIPT),
                        "--check-logs",
                        str(r1),
                        str(r2),
                        "--baseline",
                        str(bpath),
                    ]
                )
                self.assertNotEqual(res_bad.returncode, 0, f"Expected failure for {bad_val!r}")

            # 4. Unmet hit rate (0% reuse on Run 2 against requiredHitRatePercent: 100) fails cleanly
            bpath.write_text(json.dumps(make_synthetic_baseline()), encoding="utf-8")
            r2_miss = Path(tmp) / "r2_miss.log"
            r2_miss.write_text(
                "BUILD SUCCESSFUL in 9s\nConfiguration cache entry stored.\n",
                encoding="utf-8",
            )
            res_unmet = run_cmd(
                [
                    str(CC_SCRIPT),
                    "--check-logs",
                    str(r1),
                    str(r2_miss),
                    "--baseline",
                    str(bpath),
                ]
            )
            combined_unmet = res_unmet.stdout + "\n" + res_unmet.stderr
            self.assertNotEqual(res_unmet.returncode, 0, combined_unmet)
            self.assertIn("requiredHitRatePercent", combined_unmet)


if __name__ == "__main__":
    unittest.main(verbosity=2)
