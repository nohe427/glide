#!/usr/bin/env python3
"""Unit and integration tests for scripts/verify_android_benchmarks.py."""

import copy
import json
import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from typing import Any, Dict, List, Optional


REPO_ROOT = Path(__file__).resolve().parent.parent
VERIFY_SCRIPT = REPO_ROOT / "scripts" / "verify_android_benchmarks.py"
THRESHOLDS_FILE = REPO_ROOT / "benchmark-macro" / "benchmark-kpi-thresholds.json"


def make_micro_report() -> Dict[str, Any]:
    return {
        "benchmarks": [
            {
                "name": "engineActiveResourceHit",
                "className": "com.bumptech.glide.benchmark.BenchmarkMemoryCacheHit",
                "metrics": {
                    "timeNs": {"median": 420.0},
                    "allocationCount": {"median": 1.0},
                },
            },
            {
                "name": "engineMemoryCacheHit",
                "className": "com.bumptech.glide.benchmark.BenchmarkMemoryCacheHit",
                "metrics": {
                    "timeNs": {"median": 900.0},
                    "allocationCount": {"median": 2.0},
                },
            },
            {
                "name": "lruArrayPoolByteArrayChurn",
                "className": "com.bumptech.glide.benchmark.BenchmarkArrayAndBitmapPool",
                "metrics": {
                    "timeNs": {"median": 1200.0},
                    "allocationCount": {"median": 0.0},
                },
            },
            {
                "name": "standardGifDecoderFrameDecode",
                "className": "com.bumptech.glide.benchmark.BenchmarkGifDecode",
                "metrics": {
                    "timeNs": {"median": 250000.0},
                },
            },
        ]
    }


def make_macro_report() -> Dict[str, Any]:
    return {
        "benchmarks": [
            {
                "name": "startupCold",
                "className": "com.bumptech.glide.benchmark.macro.GalleryStartupBenchmark",
                "metrics": {
                    "timeToInitialDisplayMs": {"median": 400.0},
                    "memoryRssMaxKb": {"median": 120000.0},
                },
            },
            {
                "name": "scrollGalleryLazyRow",
                "className": "com.bumptech.glide.benchmark.macro.GalleryScrollBenchmark",
                "metrics": {
                    "memoryRssMaxKb": {"median": 150000.0},
                },
                "sampledMetrics": {
                    "frameDurationCpuMs": {
                        "P50": 5.2,
                        "P90": 8.4,
                        "P95": 10.0,
                        "P99": 12.1,
                    }
                },
            },
        ]
    }


def run_verifier(
    args: List[str], env_overrides: Optional[Dict[str, str]] = None
) -> subprocess.CompletedProcess:
    env = os.environ.copy()
    env.pop("GITHUB_ACTIONS", None)
    env.pop("GITHUB_STEP_SUMMARY", None)
    if env_overrides:
        env.update(env_overrides)
    return subprocess.run(
        [sys.executable, str(VERIFY_SCRIPT)] + args,
        cwd=str(REPO_ROOT),
        env=env,
        capture_output=True,
        text=True,
        check=False,
    )


class VerifyAndroidBenchmarksTests(unittest.TestCase):
    def test_real_thresholds_file_is_valid(self) -> None:
        self.assertTrue(THRESHOLDS_FILE.is_file(), f"Missing {THRESHOLDS_FILE}")
        res = run_verifier(["--thresholds", str(THRESHOLDS_FILE), "--validate-thresholds-only"])
        self.assertEqual(res.returncode, 0, res.stdout + "\n" + res.stderr)
        self.assertIn("PASS", res.stdout)

    def test_compliant_micro_and_macro_reports_pass(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_dir = Path(tmp)
            micro_base = make_micro_report()
            micro_cur = copy.deepcopy(micro_base)
            # Exact +5.0% latency increase and 0 extra allocations on BenchmarkMemoryCacheHit.
            micro_cur["benchmarks"][0]["metrics"]["timeNs"]["median"] = 441.0
            micro_cur["benchmarks"][0]["metrics"]["allocationCount"]["median"] = 1.0
            micro_cur["benchmarks"][2]["metrics"]["timeNs"]["median"] = 1260.0

            macro_base = make_macro_report()
            macro_cur = copy.deepcopy(macro_base)
            # Exact +5.0% on TTID, P95 frameDurationCpuMs, and RSS.
            macro_cur["benchmarks"][0]["metrics"]["timeToInitialDisplayMs"]["median"] = 420.0
            macro_cur["benchmarks"][0]["metrics"]["memoryRssMaxKb"]["median"] = 126000.0
            macro_cur["benchmarks"][1]["sampledMetrics"]["frameDurationCpuMs"]["P95"] = 10.5
            macro_cur["benchmarks"][1]["metrics"]["memoryRssMaxKb"]["median"] = 157500.0

            mb = tmp_dir / "micro_base.json"
            mc = tmp_dir / "micro_cur.json"
            ab = tmp_dir / "macro_base.json"
            ac = tmp_dir / "macro_cur.json"
            out = tmp_dir / "result.json"
            mb.write_text(json.dumps(micro_base), encoding="utf-8")
            mc.write_text(json.dumps(micro_cur), encoding="utf-8")
            ab.write_text(json.dumps(macro_base), encoding="utf-8")
            ac.write_text(json.dumps(macro_cur), encoding="utf-8")

            res = run_verifier(
                [
                    "--thresholds",
                    str(THRESHOLDS_FILE),
                    "--micro-baseline",
                    str(mb),
                    "--micro-current",
                    str(mc),
                    "--macro-baseline",
                    str(ab),
                    "--macro-current",
                    str(ac),
                    "--output",
                    str(out),
                ]
            )
            combined = res.stdout + "\n" + res.stderr
            self.assertEqual(res.returncode, 0, combined)
            result_data = json.loads(out.read_text(encoding="utf-8"))
            self.assertTrue(result_data["passed"])
            self.assertEqual(result_data["errors"], [])

    def test_microbenchmark_latency_regression_6_percent_fails(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_dir = Path(tmp)
            micro_base = make_micro_report()
            micro_cur = copy.deepcopy(micro_base)
            # +6.0% latency regression on lruArrayPoolByteArrayChurn.
            micro_cur["benchmarks"][2]["metrics"]["timeNs"]["median"] = 1272.0

            mb = tmp_dir / "micro_base.json"
            mc = tmp_dir / "micro_cur.json"
            mb.write_text(json.dumps(micro_base), encoding="utf-8")
            mc.write_text(json.dumps(micro_cur), encoding="utf-8")

            res = run_verifier(
                [
                    "--thresholds",
                    str(THRESHOLDS_FILE),
                    "--micro-baseline",
                    str(mb),
                    "--micro-current",
                    str(mc),
                ],
                env_overrides={"GITHUB_ACTIONS": "true"},
            )
            combined = res.stdout + "\n" + res.stderr
            self.assertNotEqual(res.returncode, 0, combined)
            self.assertIn("+6.00% > +5.0%", combined)
            self.assertIn("::error file=", combined)

    def test_memory_cache_hit_extra_allocation_fails(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_dir = Path(tmp)
            micro_base = make_micro_report()
            micro_cur = copy.deepcopy(micro_base)
            # +1 extra allocation on BenchmarkMemoryCacheHit.engineActiveResourceHit.
            micro_cur["benchmarks"][0]["metrics"]["allocationCount"]["median"] = 2.0

            mb = tmp_dir / "micro_base.json"
            mc = tmp_dir / "micro_cur.json"
            mb.write_text(json.dumps(micro_base), encoding="utf-8")
            mc.write_text(json.dumps(micro_cur), encoding="utf-8")

            res = run_verifier(
                [
                    "--thresholds",
                    str(THRESHOLDS_FILE),
                    "--micro-baseline",
                    str(mb),
                    "--micro-current",
                    str(mc),
                ]
            )
            combined = res.stdout + "\n" + res.stderr
            self.assertNotEqual(res.returncode, 0, combined)
            self.assertIn("extra allocations > max 0", combined)

    def test_macrobenchmark_ttid_regression_6_percent_fails(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_dir = Path(tmp)
            macro_base = make_macro_report()
            macro_cur = copy.deepcopy(macro_base)
            # +6.0% TTID startup regression (400 -> 424).
            macro_cur["benchmarks"][0]["metrics"]["timeToInitialDisplayMs"]["median"] = 424.0

            ab = tmp_dir / "macro_base.json"
            ac = tmp_dir / "macro_cur.json"
            ab.write_text(json.dumps(macro_base), encoding="utf-8")
            ac.write_text(json.dumps(macro_cur), encoding="utf-8")

            res = run_verifier(
                [
                    "--thresholds",
                    str(THRESHOLDS_FILE),
                    "--macro-baseline",
                    str(ab),
                    "--macro-current",
                    str(ac),
                ]
            )
            combined = res.stdout + "\n" + res.stderr
            self.assertNotEqual(res.returncode, 0, combined)
            self.assertIn("timeToInitialDisplayMs.median", combined)
            self.assertIn("+6.00% > +5.0%", combined)

    def test_macrobenchmark_p95_frame_duration_regression_6_percent_fails(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_dir = Path(tmp)
            macro_base = make_macro_report()
            macro_cur = copy.deepcopy(macro_base)
            # +6.0% P95 frameDurationCpuMs regression (10.0 -> 10.6).
            macro_cur["benchmarks"][1]["sampledMetrics"]["frameDurationCpuMs"]["P95"] = 10.6

            ab = tmp_dir / "macro_base.json"
            ac = tmp_dir / "macro_cur.json"
            ab.write_text(json.dumps(macro_base), encoding="utf-8")
            ac.write_text(json.dumps(macro_cur), encoding="utf-8")

            res = run_verifier(
                [
                    "--thresholds",
                    str(THRESHOLDS_FILE),
                    "--macro-baseline",
                    str(ab),
                    "--macro-current",
                    str(ac),
                ]
            )
            combined = res.stdout + "\n" + res.stderr
            self.assertNotEqual(res.returncode, 0, combined)
            self.assertIn("frameDurationCpuMs.P95", combined)
            self.assertIn("+6.00% > +5.0%", combined)

    def test_macrobenchmark_p95_runs_fallback_computes_percentile(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_dir = Path(tmp)
            macro_base = {
                "benchmarks": [
                    {
                        "name": "scrollGalleryLazyRow",
                        "className": "com.bumptech.glide.benchmark.macro.GalleryScrollBenchmark",
                        "metrics": {
                            "frameDurationCpuMs": {"runs": [float(i) for i in range(1, 21)]},
                        },
                    }
                ]
            }
            macro_cur = {
                "benchmarks": [
                    {
                        "name": "scrollGalleryLazyRow",
                        "className": "com.bumptech.glide.benchmark.macro.GalleryScrollBenchmark",
                        "metrics": {
                            "frameDurationCpuMs": {"runs": [float(i) * 1.06 for i in range(1, 21)]},
                        },
                    }
                ]
            }
            ab = tmp_dir / "macro_base.json"
            ac = tmp_dir / "macro_cur.json"
            ab.write_text(json.dumps(macro_base), encoding="utf-8")
            ac.write_text(json.dumps(macro_cur), encoding="utf-8")

            res = run_verifier(
                [
                    "--thresholds",
                    str(THRESHOLDS_FILE),
                    "--macro-baseline",
                    str(ab),
                    "--macro-current",
                    str(ac),
                ]
            )
            combined = res.stdout + "\n" + res.stderr
            self.assertNotEqual(res.returncode, 0, combined)
            self.assertIn("frameDurationCpuMs.P95", combined)

    def test_macrobenchmark_rss_regression_6_percent_fails(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_dir = Path(tmp)
            macro_base = make_macro_report()
            macro_cur = copy.deepcopy(macro_base)
            # +6.0% RSS regression on scrollGalleryLazyRow (150000 -> 159000).
            macro_cur["benchmarks"][1]["metrics"]["memoryRssMaxKb"]["median"] = 159000.0

            ab = tmp_dir / "macro_base.json"
            ac = tmp_dir / "macro_cur.json"
            ab.write_text(json.dumps(macro_base), encoding="utf-8")
            ac.write_text(json.dumps(macro_cur), encoding="utf-8")

            res = run_verifier(
                [
                    "--thresholds",
                    str(THRESHOLDS_FILE),
                    "--macro-baseline",
                    str(ab),
                    "--macro-current",
                    str(ac),
                ]
            )
            combined = res.stdout + "\n" + res.stderr
            self.assertNotEqual(res.returncode, 0, combined)
            self.assertIn("memoryRssMaxKb.median", combined)
            self.assertIn("+6.00% > +5.0%", combined)

    def test_missing_required_benchmark_fails(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_dir = Path(tmp)
            micro_base = make_micro_report()
            micro_cur = copy.deepcopy(micro_base)
            micro_cur["benchmarks"].pop()

            mb = tmp_dir / "micro_base.json"
            mc = tmp_dir / "micro_cur.json"
            mb.write_text(json.dumps(micro_base), encoding="utf-8")
            mc.write_text(json.dumps(micro_cur), encoding="utf-8")

            res = run_verifier(
                [
                    "--thresholds",
                    str(THRESHOLDS_FILE),
                    "--micro-baseline",
                    str(mb),
                    "--micro-current",
                    str(mc),
                ]
            )
            combined = res.stdout + "\n" + res.stderr
            self.assertNotEqual(res.returncode, 0, combined)
            self.assertIn("Missing required microbenchmark", combined)

    def test_invalid_schema_fails(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_dir = Path(tmp)
            bad_thresholds = tmp_dir / "bad_thresholds.json"
            bad_thresholds.write_text(json.dumps({"schemaVersion": 99}), encoding="utf-8")

            res = run_verifier(["--thresholds", str(bad_thresholds), "--validate-thresholds-only"])
            self.assertNotEqual(res.returncode, 0)
            self.assertIn("Unsupported thresholds schemaVersion", res.stderr)


if __name__ == "__main__":
    unittest.main()
