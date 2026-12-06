#!/usr/bin/env python3
"""Verify Jetpack Microbenchmark (:benchmark) and Macrobenchmark (:benchmark-macro) KPI gates."""

import argparse
import decimal
import json
import math
import os
import sys
from pathlib import Path
from typing import Any, Dict, List, Optional, Tuple


DEFAULT_THRESHOLDS_PATH = Path("benchmark-macro/benchmark-kpi-thresholds.json")


def is_github_actions() -> bool:
    return os.environ.get("GITHUB_ACTIONS", "").lower() == "true"


def emit_error(msg: str, annotation_file: str = "benchmark-macro/benchmark-kpi-thresholds.json") -> None:
    print(f"FAIL: {msg}", file=sys.stderr)
    if is_github_actions():
        print(f"::error file={annotation_file}::{msg}")


def to_decimal(value: Any, label: str) -> decimal.Decimal:
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        raise ValueError(f"Expected numeric value for {label}, got {value!r}")
    if isinstance(value, float) and (math.isnan(value) or math.isinf(value)):
        raise ValueError(f"Expected finite numeric value for {label}, got {value!r}")
    return decimal.Decimal(str(value))


def load_json_file(path: Path, label: str) -> Dict[str, Any]:
    if not path.is_file():
        raise ValueError(f"Missing {label} file: {path}")
    try:
        data = json.loads(path.read_text(encoding="utf-8"))
    except json.JSONDecodeError as exc:
        raise ValueError(f"Invalid JSON in {label} ({path}): {exc}") from exc
    if not isinstance(data, dict):
        raise ValueError(f"Expected JSON object at root of {label} ({path})")
    return data


def validate_thresholds(cfg: Dict[str, Any]) -> Dict[str, Any]:
    if cfg.get("schemaVersion") != 1:
        raise ValueError(f"Unsupported thresholds schemaVersion: {cfg.get('schemaVersion')!r}")

    micro = cfg.get("microbenchmark")
    macro = cfg.get("macrobenchmark")
    if not isinstance(micro, dict):
        raise ValueError("Thresholds JSON missing 'microbenchmark' object")
    if not isinstance(macro, dict):
        raise ValueError("Thresholds JSON missing 'macrobenchmark' object")

    max_lat = to_decimal(micro.get("maxLatencyRegressionPercent"), "microbenchmark.maxLatencyRegressionPercent")
    if max_lat < 0:
        raise ValueError("microbenchmark.maxLatencyRegressionPercent must be >= 0")

    zero_alloc = micro.get("zeroExtraAllocationBenchmarks")
    if not isinstance(zero_alloc, dict):
        raise ValueError("microbenchmark.zeroExtraAllocationBenchmarks must be an object")
    alloc_classes = zero_alloc.get("classes")
    if not isinstance(alloc_classes, list) or not alloc_classes or not all(
        isinstance(c, str) and c.strip() for c in alloc_classes
    ):
        raise ValueError("microbenchmark.zeroExtraAllocationBenchmarks.classes must be a non-empty list of strings")
    max_extra_allocs = to_decimal(
        zero_alloc.get("maxExtraAllocations"),
        "microbenchmark.zeroExtraAllocationBenchmarks.maxExtraAllocations",
    )
    if max_extra_allocs < 0:
        raise ValueError("microbenchmark.zeroExtraAllocationBenchmarks.maxExtraAllocations must be >= 0")

    for key in (
        "maxTtidRegressionPercent",
        "maxP95FrameDurationCpuMsRegressionPercent",
        "maxRssRegressionPercent",
    ):
        val = to_decimal(macro.get(key), f"macrobenchmark.{key}")
        if val < 0:
            raise ValueError(f"macrobenchmark.{key} must be >= 0")

    rss_keys = macro.get("rssMetricKeys")
    if not isinstance(rss_keys, list) or not rss_keys or not all(
        isinstance(k, str) and k.strip() for k in rss_keys
    ):
        raise ValueError("macrobenchmark.rssMetricKeys must be a non-empty list of strings")

    return cfg


def index_benchmarks(report: Dict[str, Any], label: str) -> Dict[str, Dict[str, Any]]:
    benchmarks = report.get("benchmarks")
    if not isinstance(benchmarks, list) or len(benchmarks) == 0:
        raise ValueError(f"{label} must contain a non-empty 'benchmarks' list")

    indexed: Dict[str, Dict[str, Any]] = {}
    for idx, entry in enumerate(benchmarks):
        if not isinstance(entry, dict):
            raise ValueError(f"{label} benchmarks[{idx}] must be an object")
        name = entry.get("name")
        if not isinstance(name, str) or not name.strip():
            raise ValueError(f"{label} benchmarks[{idx}] missing non-empty 'name'")
        class_name = entry.get("className", "")
        if class_name is not None and not isinstance(class_name, str):
            raise ValueError(f"{label} benchmarks[{idx}] 'className' must be a string")
        key = f"{class_name}#{name}" if class_name else name
        if key in indexed:
            raise ValueError(f"Duplicate benchmark entry '{key}' in {label}")
        indexed[key] = entry
    return indexed


def compute_percentile(values: List[decimal.Decimal], percentile: float) -> decimal.Decimal:
    if not values:
        raise ValueError("Cannot compute percentile of empty run values")
    sorted_vals = sorted(values)
    if len(sorted_vals) == 1:
        return sorted_vals[0]
    rank = (percentile / 100.0) * (len(sorted_vals) - 1)
    low = int(math.floor(rank))
    high = int(math.ceil(rank))
    if low == high:
        return sorted_vals[low]
    frac = decimal.Decimal(str(rank - low))
    return sorted_vals[low] + (sorted_vals[high] - sorted_vals[low]) * frac


def extract_metric_value(
    entry: Dict[str, Any],
    metric_key: str,
    statistic: str,
    allow_sampled: bool = False,
) -> Optional[decimal.Decimal]:
    containers: List[Dict[str, Any]] = []
    if allow_sampled and isinstance(entry.get("sampledMetrics"), dict):
        containers.append(entry["sampledMetrics"])
    if isinstance(entry.get("metrics"), dict):
        containers.append(entry["metrics"])

    for container in containers:
        metric_obj = container.get(metric_key)
        if metric_obj is None:
            continue
        if not isinstance(metric_obj, dict):
            raise ValueError(
                f"Metric '{metric_key}' in benchmark '{entry.get('name')}' must be an object"
            )
        if statistic in metric_obj:
            return to_decimal(metric_obj[statistic], f"{entry.get('name')}.{metric_key}.{statistic}")
        # Fallback for percentile keys like P95 when only runs[] are provided.
        if statistic.upper().startswith("P") and "runs" in metric_obj:
            pct_str = statistic[1:]
            try:
                pct = float(pct_str)
            except ValueError as exc:
                raise ValueError(f"Unsupported statistic '{statistic}'") from exc
            runs = metric_obj.get("runs")
            if isinstance(runs, list) and runs:
                flat: List[decimal.Decimal] = []
                for item in runs:
                    if isinstance(item, list):
                        for inner in item:
                            flat.append(to_decimal(inner, f"{entry.get('name')}.{metric_key}.runs"))
                    else:
                        flat.append(to_decimal(item, f"{entry.get('name')}.{metric_key}.runs"))
                if flat:
                    return compute_percentile(flat, pct)
    return None


def check_percent_regression(
    bench_id: str,
    metric_label: str,
    base_val: decimal.Decimal,
    cur_val: decimal.Decimal,
    max_regression_pct: decimal.Decimal,
) -> Tuple[bool, str]:
    if base_val < 0 or cur_val < 0:
        return (
            False,
            f"{bench_id} {metric_label}: invalid negative measurement (baseline={base_val}, current={cur_val})",
        )
    if base_val == 0:
        if cur_val > 0:
            return (
                False,
                f"{bench_id} {metric_label}: regressed from 0 -> {cur_val} (max +{max_regression_pct}%)",
            )
        return True, f"{bench_id} {metric_label}: 0 -> 0 (0.00%, cap +{max_regression_pct}%)"

    delta = cur_val - base_val
    pct = (delta * decimal.Decimal(100)) / base_val
    if delta * decimal.Decimal(100) > base_val * max_regression_pct:
        return (
            False,
            f"{bench_id} {metric_label}: {base_val} -> {cur_val} (+{pct:.2f}% > +{max_regression_pct}%)",
        )
    return (
        True,
        f"{bench_id} {metric_label}: {base_val} -> {cur_val} ({pct:+.2f}%, cap +{max_regression_pct}%)",
    )


def matches_zero_alloc_target(entry: Dict[str, Any], target_classes: List[str]) -> bool:
    class_name = str(entry.get("className") or "")
    name = str(entry.get("name") or "")
    for target in target_classes:
        simple_name = target.rsplit(".", 1)[-1]
        if class_name == target or class_name.endswith("." + simple_name) or simple_name in name:
            return True
    return False


def verify_microbenchmarks(
    baseline_report: Dict[str, Any],
    current_report: Dict[str, Any],
    thresholds: Dict[str, Any],
) -> Tuple[List[Dict[str, Any]], List[str]]:
    micro_cfg = thresholds["microbenchmark"]
    max_lat_pct = to_decimal(micro_cfg["maxLatencyRegressionPercent"], "maxLatencyRegressionPercent")
    lat_key = str(micro_cfg.get("latencyMetricKey", "timeNs"))
    lat_stat = str(micro_cfg.get("latencyStatistic", "median"))

    zero_alloc_cfg = micro_cfg["zeroExtraAllocationBenchmarks"]
    alloc_classes = list(zero_alloc_cfg["classes"])
    alloc_key = str(zero_alloc_cfg.get("allocationMetricKey", "allocationCount"))
    alloc_stat = str(zero_alloc_cfg.get("allocationStatistic", "median"))
    max_extra_allocs = to_decimal(zero_alloc_cfg["maxExtraAllocations"], "maxExtraAllocations")

    base_map = index_benchmarks(baseline_report, "microbenchmark baseline")
    cur_map = index_benchmarks(current_report, "microbenchmark current")

    results: List[Dict[str, Any]] = []
    errors: List[str] = []

    for bench_id, base_entry in base_map.items():
        if bench_id not in cur_map:
            msg = f"Missing required microbenchmark in current report: {bench_id}"
            errors.append(msg)
            results.append({"benchmark": bench_id, "metric": "presence", "status": "FAIL", "detail": msg})
            continue

        cur_entry = cur_map[bench_id]

        base_lat = extract_metric_value(base_entry, lat_key, lat_stat)
        cur_lat = extract_metric_value(cur_entry, lat_key, lat_stat)
        if base_lat is None:
            msg = f"{bench_id} baseline missing required metric {lat_key}.{lat_stat}"
            errors.append(msg)
            results.append({"benchmark": bench_id, "metric": f"{lat_key}.{lat_stat}", "status": "FAIL", "detail": msg})
        elif cur_lat is None:
            msg = f"{bench_id} current missing required metric {lat_key}.{lat_stat}"
            errors.append(msg)
            results.append({"benchmark": bench_id, "metric": f"{lat_key}.{lat_stat}", "status": "FAIL", "detail": msg})
        else:
            ok, detail = check_percent_regression(
                bench_id, f"{lat_key}.{lat_stat}", base_lat, cur_lat, max_lat_pct
            )
            results.append(
                {
                    "benchmark": bench_id,
                    "metric": f"{lat_key}.{lat_stat}",
                    "status": "PASS" if ok else "FAIL",
                    "detail": detail,
                }
            )
            if not ok:
                errors.append(detail)

        if matches_zero_alloc_target(base_entry, alloc_classes):
            base_alloc = extract_metric_value(base_entry, alloc_key, alloc_stat)
            cur_alloc = extract_metric_value(cur_entry, alloc_key, alloc_stat)
            if base_alloc is None:
                msg = f"{bench_id} baseline missing required zero-alloc metric {alloc_key}.{alloc_stat}"
                errors.append(msg)
                results.append(
                    {"benchmark": bench_id, "metric": f"{alloc_key}.{alloc_stat}", "status": "FAIL", "detail": msg}
                )
            elif cur_alloc is None:
                msg = f"{bench_id} current missing required zero-alloc metric {alloc_key}.{alloc_stat}"
                errors.append(msg)
                results.append(
                    {"benchmark": bench_id, "metric": f"{alloc_key}.{alloc_stat}", "status": "FAIL", "detail": msg}
                )
            else:
                extra_allocs = cur_alloc - base_alloc
                if extra_allocs > max_extra_allocs:
                    detail = (
                        f"{bench_id} {alloc_key}.{alloc_stat}: {base_alloc} -> {cur_alloc} "
                        f"(+{extra_allocs} extra allocations > max {max_extra_allocs})"
                    )
                    errors.append(detail)
                    results.append(
                        {"benchmark": bench_id, "metric": f"{alloc_key}.{alloc_stat}", "status": "FAIL", "detail": detail}
                    )
                else:
                    detail = (
                        f"{bench_id} {alloc_key}.{alloc_stat}: {base_alloc} -> {cur_alloc} "
                        f"(delta {extra_allocs:+}, max +{max_extra_allocs})"
                    )
                    results.append(
                        {"benchmark": bench_id, "metric": f"{alloc_key}.{alloc_stat}", "status": "PASS", "detail": detail}
                    )

    return results, errors


def verify_macrobenchmarks(
    baseline_report: Dict[str, Any],
    current_report: Dict[str, Any],
    thresholds: Dict[str, Any],
) -> Tuple[List[Dict[str, Any]], List[str]]:
    macro_cfg = thresholds["macrobenchmark"]
    max_ttid_pct = to_decimal(macro_cfg["maxTtidRegressionPercent"], "maxTtidRegressionPercent")
    ttid_key = str(macro_cfg.get("ttidMetricKey", "timeToInitialDisplayMs"))
    ttid_stat = str(macro_cfg.get("ttidStatistic", "median"))

    max_frame_pct = to_decimal(
        macro_cfg["maxP95FrameDurationCpuMsRegressionPercent"],
        "maxP95FrameDurationCpuMsRegressionPercent",
    )
    frame_key = str(macro_cfg.get("frameDurationMetricKey", "frameDurationCpuMs"))
    frame_stat = str(macro_cfg.get("frameDurationStatistic", "P95"))

    max_rss_pct = to_decimal(macro_cfg["maxRssRegressionPercent"], "maxRssRegressionPercent")
    rss_keys = list(macro_cfg["rssMetricKeys"])
    rss_stat = str(macro_cfg.get("rssStatistic", "median"))

    base_map = index_benchmarks(baseline_report, "macrobenchmark baseline")
    cur_map = index_benchmarks(current_report, "macrobenchmark current")

    results: List[Dict[str, Any]] = []
    errors: List[str] = []

    for bench_id, base_entry in base_map.items():
        if bench_id not in cur_map:
            msg = f"Missing required macrobenchmark in current report: {bench_id}"
            errors.append(msg)
            results.append({"benchmark": bench_id, "metric": "presence", "status": "FAIL", "detail": msg})
            continue

        cur_entry = cur_map[bench_id]
        checked_any_metric = False

        base_ttid = extract_metric_value(base_entry, ttid_key, ttid_stat)
        if base_ttid is not None:
            checked_any_metric = True
            cur_ttid = extract_metric_value(cur_entry, ttid_key, ttid_stat)
            if cur_ttid is None:
                msg = f"{bench_id} current missing required TTID metric {ttid_key}.{ttid_stat}"
                errors.append(msg)
                results.append({"benchmark": bench_id, "metric": f"{ttid_key}.{ttid_stat}", "status": "FAIL", "detail": msg})
            else:
                ok, detail = check_percent_regression(
                    bench_id, f"{ttid_key}.{ttid_stat}", base_ttid, cur_ttid, max_ttid_pct
                )
                results.append(
                    {
                        "benchmark": bench_id,
                        "metric": f"{ttid_key}.{ttid_stat}",
                        "status": "PASS" if ok else "FAIL",
                        "detail": detail,
                    }
                )
                if not ok:
                    errors.append(detail)

        base_frame = extract_metric_value(base_entry, frame_key, frame_stat, allow_sampled=True)
        if base_frame is not None:
            checked_any_metric = True
            cur_frame = extract_metric_value(cur_entry, frame_key, frame_stat, allow_sampled=True)
            if cur_frame is None:
                msg = f"{bench_id} current missing required frame metric {frame_key}.{frame_stat}"
                errors.append(msg)
                results.append({"benchmark": bench_id, "metric": f"{frame_key}.{frame_stat}", "status": "FAIL", "detail": msg})
            else:
                ok, detail = check_percent_regression(
                    bench_id, f"{frame_key}.{frame_stat}", base_frame, cur_frame, max_frame_pct
                )
                results.append(
                    {
                        "benchmark": bench_id,
                        "metric": f"{frame_key}.{frame_stat}",
                        "status": "PASS" if ok else "FAIL",
                        "detail": detail,
                    }
                )
                if not ok:
                    errors.append(detail)

        for rss_key in rss_keys:
            base_rss = extract_metric_value(base_entry, rss_key, rss_stat)
            if base_rss is None:
                continue
            checked_any_metric = True
            cur_rss = extract_metric_value(cur_entry, rss_key, rss_stat)
            if cur_rss is None:
                msg = f"{bench_id} current missing required RSS metric {rss_key}.{rss_stat}"
                errors.append(msg)
                results.append({"benchmark": bench_id, "metric": f"{rss_key}.{rss_stat}", "status": "FAIL", "detail": msg})
            else:
                ok, detail = check_percent_regression(
                    bench_id, f"{rss_key}.{rss_stat}", base_rss, cur_rss, max_rss_pct
                )
                results.append(
                    {
                        "benchmark": bench_id,
                        "metric": f"{rss_key}.{rss_stat}",
                        "status": "PASS" if ok else "FAIL",
                        "detail": detail,
                    }
                )
                if not ok:
                    errors.append(detail)

        if not checked_any_metric:
            msg = (
                f"{bench_id} baseline has no recognized KPI metrics "
                f"({ttid_key}, {frame_key}, or {rss_keys})"
            )
            errors.append(msg)
            results.append({"benchmark": bench_id, "metric": "schema", "status": "FAIL", "detail": msg})

    return results, errors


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


def main() -> int:
    parser = argparse.ArgumentParser(
        description="Verify Android Jetpack Microbenchmark and Macrobenchmark JSON reports against KPI gates."
    )
    parser.add_argument(
        "--thresholds",
        default=str(DEFAULT_THRESHOLDS_PATH),
        help="Path to benchmark-kpi-thresholds.json.",
    )
    parser.add_argument("--micro-baseline", help="Path to baseline :benchmark benchmarkData.json.")
    parser.add_argument("--micro-current", help="Path to current :benchmark benchmarkData.json.")
    parser.add_argument("--macro-baseline", help="Path to baseline :benchmark-macro benchmarkData.json.")
    parser.add_argument("--macro-current", help="Path to current :benchmark-macro benchmarkData.json.")
    parser.add_argument(
        "--validate-thresholds-only",
        action="store_true",
        help="Only validate the thresholds JSON schema without comparing benchmark reports.",
    )
    parser.add_argument("--output", help="Optional path to write structured verification result JSON.")
    args = parser.parse_args()

    try:
        thresholds = validate_thresholds(load_json_file(Path(args.thresholds), "thresholds"))
    except ValueError as exc:
        emit_error(str(exc), args.thresholds)
        return 1

    if args.validate_thresholds_only:
        print(f"PASS: Validated thresholds configuration: {args.thresholds}")
        return 0

    has_micro = bool(args.micro_baseline or args.micro_current)
    has_macro = bool(args.macro_baseline or args.macro_current)
    if not has_micro and not has_macro:
        emit_error(
            "Must provide --micro-baseline/--micro-current and/or --macro-baseline/--macro-current "
            "(or --validate-thresholds-only)."
        )
        return 1
    if bool(args.micro_baseline) != bool(args.micro_current):
        emit_error("Both --micro-baseline and --micro-current must be provided together.")
        return 1
    if bool(args.macro_baseline) != bool(args.macro_current):
        emit_error("Both --macro-baseline and --macro-current must be provided together.")
        return 1

    all_results: List[Dict[str, Any]] = []
    all_errors: List[str] = []

    try:
        if has_micro:
            micro_base = load_json_file(Path(args.micro_baseline), "microbenchmark baseline")
            micro_cur = load_json_file(Path(args.micro_current), "microbenchmark current")
            res, errs = verify_microbenchmarks(micro_base, micro_cur, thresholds)
            all_results.extend(res)
            all_errors.extend(errs)

        if has_macro:
            macro_base = load_json_file(Path(args.macro_baseline), "macrobenchmark baseline")
            macro_cur = load_json_file(Path(args.macro_current), "macrobenchmark current")
            res, errs = verify_macrobenchmarks(macro_base, macro_cur, thresholds)
            all_results.extend(res)
            all_errors.extend(errs)
    except ValueError as exc:
        emit_error(str(exc), args.thresholds)
        return 1

    passed = len(all_errors) == 0
    for item in all_results:
        if item["status"] == "PASS":
            print(f"PASS: {item['detail']}")
        else:
            emit_error(item["detail"], args.thresholds)

    payload = {
        "passed": passed,
        "checks": all_results,
        "errors": all_errors,
    }
    if args.output:
        out_path = Path(args.output)
        out_path.parent.mkdir(parents=True, exist_ok=True)
        out_path.write_text(json.dumps(payload, indent=2) + "\n", encoding="utf-8")

    md_lines = [
        "## Android Benchmark KPI Gate Verification",
        "",
        "| Status | Benchmark | Metric | Details |",
        "| --- | --- | --- | --- |",
    ]
    for item in all_results:
        md_lines.append(
            f"| **{item['status']}** | `{item['benchmark']}` | `{item['metric']}` | {item['detail']} |"
        )
    md_lines.append("")
    append_github_step_summary("\n".join(md_lines))

    return 0 if passed else 1


if __name__ == "__main__":
    sys.exit(main())
