#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"

export ORG_GRADLE_JVMARGS="${ORG_GRADLE_JVMARGS:--Xmx2560M -XX:MaxMetaspaceSize=768M}"

exec python3 - "$REPO_ROOT" "$@" <<'PYEOF'
import argparse
import decimal
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import time
from pathlib import Path
from typing import Any, Dict, List, Optional, Tuple


DEFAULT_CC_TASKS = [
    ":library:compileDebugJavaWithJavac",
    ":kmpMetricsCheck",
    ":samples:flickr:assembleRelease",
    ":samples:gallery:assembleRelease",
]
DEFAULT_MAX_REGRESSION_PERCENT = 15.0
DEFAULT_REQUIRED_HIT_RATE_PERCENT = 100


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


def parse_gradle_duration_seconds(log_text: str) -> Optional[float]:
    matches = re.findall(
        r"BUILD\s+(?:SUCCESSFUL|FAILED)\s+in\s+([^\r\n]+)",
        log_text,
    )
    if not matches:
        return None
    raw = matches[-1].strip()
    total = 0.0
    matched_any = False
    for val_str, unit in re.findall(r"(\d+(?:\.\d+)?)\s*(hrs?|mins?|secs?|ms|h|m|s)\b", raw):
        val = float(val_str)
        matched_any = True
        if unit in ("h", "hr", "hrs"):
            total += val * 3600.0
        elif unit in ("m", "min", "mins"):
            total += val * 60.0
        elif unit in ("s", "sec", "secs"):
            total += val
        elif unit == "ms":
            total += val / 1000.0
    return round(total, 2) if matched_any else None


def find_cc_problems_in_log(log_text: str) -> List[str]:
    problems: List[str] = []
    for m in re.finditer(
        r"(?i)\b([1-9]\d*)\s+problems?\s+(?:was|were)\s+found(?:\s+(?:storing|reusing|loading|updating)\s+the\s+configuration\s+cache)?",
        log_text,
    ):
        problems.append(m.group(0).strip())
    for m in re.finditer(r"(?i)Configuration cache problems found[^\r\n]*", log_text):
        problems.append(m.group(0).strip())
    return problems


def inspect_cc_html_reports(report_dir: Path) -> Tuple[int, List[str]]:
    if not report_dir.is_dir():
        return 0, []
    total_problems = 0
    errors: List[str] = []
    html_files = sorted(report_dir.rglob("*.html"))
    for html_file in html_files:
        txt = html_file.read_text(encoding="utf-8", errors="replace")
        m = re.search(r"// begin-report-data\s*(\{.*?\})\s*// end-report-data", txt, re.S)
        if m:
            try:
                data = json.loads(m.group(1))
            except json.JSONDecodeError as exc:
                errors.append(f"Failed to parse CC report JSON in {html_file}: {exc}")
                continue
            p_count = int(data.get("totalProblemCount", 0) or 0)
            u_count = int(data.get("uniqueProblemCount", 0) or 0)
            diag_problems = [
                d
                for d in data.get("diagnostics", [])
                if isinstance(d, dict) and ("problem" in d or "error" in d)
            ]
            if p_count > 0 or u_count > 0 or diag_problems:
                eff = max(p_count, u_count, len(diag_problems))
                total_problems += eff
                errors.append(
                    f"Configuration cache HTML report {html_file} reported {eff} problem(s)"
                )
        else:
            for prob in find_cc_problems_in_log(txt):
                total_problems += 1
                errors.append(f"Configuration cache HTML report {html_file}: {prob}")
    return total_problems, errors


def validate_cc_logs_and_reports(
    run1_text: str,
    run2_text: str,
    report_dir: Optional[Path],
) -> Tuple[bool, List[str]]:
    errors: List[str] = []

    # Validate Run 1 (cold store, 0 problems)
    if "BUILD FAILED" in run1_text or not re.search(r"\bBUILD SUCCESSFUL\b", run1_text):
        errors.append("Run 1 did not succeed (missing 'BUILD SUCCESSFUL' or saw 'BUILD FAILED').")
    run1_probs = find_cc_problems_in_log(run1_text)
    if run1_probs:
        errors.append("Run 1 reported configuration cache problems: " + "; ".join(run1_probs))
    has_store_msg = (
        "Configuration cache entry stored." in run1_text
        or "0 problems were found storing the configuration cache." in run1_text
    )
    if not has_store_msg:
        errors.append(
            "Run 1 did not confirm storing configuration cache "
            "('Configuration cache entry stored.' or '0 problems were found storing the configuration cache.')."
        )

    # Validate Run 2 (warm 100% reuse, 0 problems)
    if "BUILD FAILED" in run2_text or not re.search(r"\bBUILD SUCCESSFUL\b", run2_text):
        errors.append("Run 2 did not succeed (missing 'BUILD SUCCESSFUL' or saw 'BUILD FAILED').")
    run2_probs = find_cc_problems_in_log(run2_text)
    if run2_probs:
        errors.append("Run 2 reported configuration cache problems: " + "; ".join(run2_probs))
    if "Reusing configuration cache." not in run2_text:
        errors.append("Run 2 did not print 'Reusing configuration cache.' (expected 100% CC hit rate).")
    for invalid_msg in (
        "Configuration cache entry discarded",
        "Calculating task graph as no cached configuration is available",
        "Calculating task graph as configuration cache cannot be reused",
        "Calculating task graph as configuration cache cannot be loaded",
    ):
        if invalid_msg in run2_text:
            errors.append(f"Run 2 did not achieve 100% configuration cache reuse (saw '{invalid_msg}').")

    # Validate HTML reports if report_dir provided/exists
    if report_dir is not None:
        _, report_errors = inspect_cc_html_reports(report_dir)
        errors.extend(report_errors)

    return len(errors) == 0, errors


def validate_required_hit_rate(raw_value: Any) -> float:
    if isinstance(raw_value, bool) or not isinstance(raw_value, (int, float)):
        fail(
            f"Invalid buildVelocity.requiredHitRatePercent in baseline: {raw_value!r} "
            "(must be a number in (0, 100])"
        )
    val = float(raw_value)
    if val <= 0.0 or val > 100.0:
        fail(
            f"Invalid buildVelocity.requiredHitRatePercent in baseline: {val} "
            "(must be > 0 and <= 100)"
        )
    return val


def run_gradle_invocation(
    repo_root: Path,
    tasks: List[str],
    init_script: Optional[str],
    extra_gradle_args: List[str],
    no_daemon: bool,
    log_path: Path,
) -> Tuple[int, str, float]:
    gradlew = repo_root / "gradlew"
    if not gradlew.is_file():
        fail(f"Missing Gradle wrapper: {gradlew}")
    cmd = [str(gradlew)] + tasks + ["--configuration-cache", "--console=plain"]
    if no_daemon:
        cmd.append("--no-daemon")
    if init_script:
        cmd.extend(["--init-script", init_script])
    cmd.extend(extra_gradle_args)

    print(f"Executing: {' '.join(cmd)}")
    start = time.monotonic()
    proc = subprocess.run(
        cmd,
        cwd=str(repo_root),
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        text=True,
        check=False,
    )
    elapsed = round(time.monotonic() - start, 2)
    output = proc.stdout or ""
    log_path.write_text(output, encoding="utf-8")
    print(output, end="" if output.endswith("\n") else "\n")
    return proc.returncode, output, elapsed


def evaluate_timing(
    cold_seconds: Optional[float],
    warm_seconds: Optional[float],
    baseline_data: Dict[str, Any],
    enforce_timing: bool,
) -> Tuple[List[Tuple[str, str]], bool]:
    velocity = baseline_data.get("buildVelocity")
    if not isinstance(velocity, dict):
        return [("INFO", "Baseline does not define buildVelocity; skipping timing comparison.")], False

    max_reg = decimal.Decimal(
        str(velocity.get("maxRegressionPercent", DEFAULT_MAX_REGRESSION_PERCENT))
    )
    findings: List[Tuple[str, str]] = []
    failed = False

    checks = [
        ("coldBuildSeconds", cold_seconds, velocity.get("coldBuildSeconds")),
        ("warmBuildSeconds", warm_seconds, velocity.get("warmBuildSeconds")),
    ]
    for metric_name, cur_val, base_val in checks:
        if cur_val is None or base_val is None:
            continue
        cur_d = decimal.Decimal(str(cur_val))
        base_d = decimal.Decimal(str(base_val))
        if base_d <= 0:
            continue
        delta_d = cur_d - base_d
        pct_d = (delta_d * decimal.Decimal(100)) / base_d
        if delta_d * decimal.Decimal(100) > base_d * max_reg:
            msg = (
                f"{metric_name} regression: {base_d:.2f}s -> {cur_d:.2f}s "
                f"(+{pct_d:.2f}% > +{max_reg}%)"
            )
            if enforce_timing:
                failed = True
                emit_error(msg)
                findings.append(("FAIL", msg))
            else:
                emit_warning(msg)
                findings.append(("WARN", msg))
        else:
            findings.append(
                (
                    "PASS",
                    f"{metric_name} {base_d:.2f}s -> {cur_d:.2f}s ({pct_d:+.2f}%, cap +{max_reg}%)",
                )
            )
    return findings, failed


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
        description="Verify 100% Gradle Configuration Cache reuse and track build velocity."
    )
    parser.add_argument("repo_root", help=argparse.SUPPRESS)
    parser.add_argument(
        "--tasks",
        help="Space-separated Gradle tasks to run (overrides default verified CC-clean task set).",
    )
    parser.add_argument(
        "--task",
        action="append",
        default=[],
        help="Gradle task to run (repeatable; overrides default verified CC-clean task set).",
    )
    parser.add_argument("--init-script", help="Optional Gradle init script path.")
    parser.add_argument(
        "--gradle-arg",
        action="append",
        default=[],
        help="Extra argument forwarded to ./gradlew.",
    )
    parser.add_argument(
        "--no-daemon",
        action="store_true",
        help="Pass --no-daemon to ./gradlew invocations.",
    )
    parser.add_argument("--baseline", help="Path to baseline JSON (e.g. footprint-baseline.json).")
    parser.add_argument(
        "--write-baseline",
        help="Update buildVelocity inside the given baseline JSON file.",
    )
    parser.add_argument("--output", help="Optional path to write verification result JSON.")
    parser.add_argument(
        "--enforce-timing",
        action="store_true",
        help="Fail instead of warning when build velocity regresses by > maxRegressionPercent.",
    )
    parser.add_argument(
        "--check-logs",
        nargs=2,
        metavar=("RUN1_LOG", "RUN2_LOG"),
        help="Offline mode: verify two captured Gradle logs instead of executing ./gradlew.",
    )
    parser.add_argument(
        "--report-dir",
        help="Configuration cache report directory to inspect (defaults to build/reports/configuration-cache in live mode).",
    )
    parser.add_argument(
        "--cold-seconds",
        type=float,
        help="Override cold build seconds in --check-logs mode.",
    )
    parser.add_argument(
        "--warm-seconds",
        type=float,
        help="Override warm build seconds in --check-logs mode.",
    )

    args = parser.parse_args()
    repo_root = Path(args.repo_root).resolve()

    if args.task:
        tasks = list(args.task)
        tasks_explicit = True
    elif args.tasks:
        tasks = [t for t in args.tasks.split() if t.strip()]
        tasks_explicit = True
    else:
        tasks = list(DEFAULT_CC_TASKS)
        tasks_explicit = False

    baseline_data: Optional[Dict[str, Any]] = None
    baseline_velocity: Dict[str, Any] = {}
    required_hit_rate: float = float(DEFAULT_REQUIRED_HIT_RATE_PERCENT)
    if args.baseline:
        base_path = Path(args.baseline)
        if not base_path.is_file():
            fail(f"Baseline file does not exist: {base_path}")
        baseline_data = json.loads(base_path.read_text(encoding="utf-8"))
        if isinstance(baseline_data.get("buildVelocity"), dict):
            baseline_velocity = baseline_data["buildVelocity"]
            if "requiredHitRatePercent" in baseline_velocity:
                required_hit_rate = validate_required_hit_rate(
                    baseline_velocity["requiredHitRatePercent"]
                )
            if not tasks_explicit:
                base_tasks = baseline_velocity.get("tasks")
                if (
                    isinstance(base_tasks, list)
                    and len(base_tasks) > 0
                    and all(isinstance(t, str) and t.strip() for t in base_tasks)
                ):
                    tasks = [t.strip() for t in base_tasks]

    if args.check_logs:
        log1_path = Path(args.check_logs[0])
        log2_path = Path(args.check_logs[1])
        if not log1_path.is_file():
            fail(f"Run 1 log does not exist: {log1_path}")
        if not log2_path.is_file():
            fail(f"Run 2 log does not exist: {log2_path}")
        run1_text = log1_path.read_text(encoding="utf-8", errors="replace")
        run2_text = log2_path.read_text(encoding="utf-8", errors="replace")
        report_dir = Path(args.report_dir) if args.report_dir else None
        cold_seconds = (
            args.cold_seconds
            if args.cold_seconds is not None
            else parse_gradle_duration_seconds(run1_text)
        )
        warm_seconds = (
            args.warm_seconds
            if args.warm_seconds is not None
            else parse_gradle_duration_seconds(run2_text)
        )
    else:
        cc_state_dir = repo_root / ".gradle" / "configuration-cache"
        report_dir = (
            Path(args.report_dir)
            if args.report_dir
            else (repo_root / "build" / "reports" / "configuration-cache")
        )
        if cc_state_dir.exists():
            shutil.rmtree(cc_state_dir)
        if report_dir.exists():
            shutil.rmtree(report_dir)

        with tempfile.TemporaryDirectory() as tmp_dir:
            log1_path = Path(tmp_dir) / "run1.log"
            log2_path = Path(tmp_dir) / "run2.log"

            print("=== Configuration Cache Run 1 (Cold Store) ===")
            rc1, run1_text, cold_seconds = run_gradle_invocation(
                repo_root=repo_root,
                tasks=tasks,
                init_script=args.init_script,
                extra_gradle_args=args.gradle_arg,
                no_daemon=args.no_daemon,
                log_path=log1_path,
            )
            if rc1 != 0:
                fail(f"Run 1 Gradle invocation failed with exit code {rc1}")

            print("=== Configuration Cache Run 2 (Warm Reuse) ===")
            rc2, run2_text, warm_seconds = run_gradle_invocation(
                repo_root=repo_root,
                tasks=tasks,
                init_script=args.init_script,
                extra_gradle_args=args.gradle_arg,
                no_daemon=args.no_daemon,
                log_path=log2_path,
            )
            if rc2 != 0:
                fail(f"Run 2 Gradle invocation failed with exit code {rc2}")

    cc_ok, cc_errors = validate_cc_logs_and_reports(run1_text, run2_text, report_dir)
    measured_hit_rate = 100.0 if cc_ok else 0.0
    if not cc_ok:
        for err in cc_errors:
            emit_error(err)
        if measured_hit_rate < required_hit_rate:
            emit_error(
                f"Configuration cache hit rate {measured_hit_rate:.1f}% < requiredHitRatePercent {required_hit_rate:.1f}%"
            )
        sys.exit(1)

    if measured_hit_rate < required_hit_rate:
        emit_error(
            f"Configuration cache hit rate {measured_hit_rate:.1f}% < requiredHitRatePercent {required_hit_rate:.1f}%"
        )
        sys.exit(1)

    velocity_obj: Dict[str, Any] = {
        "tasks": tasks,
        "coldBuildSeconds": cold_seconds if cold_seconds is not None else 0.0,
        "warmBuildSeconds": warm_seconds if warm_seconds is not None else 0.0,
        "maxRegressionPercent": DEFAULT_MAX_REGRESSION_PERCENT,
        "requiredHitRatePercent": DEFAULT_REQUIRED_HIT_RATE_PERCENT,
    }

    if args.write_baseline:
        wb_path = Path(args.write_baseline)
        if wb_path.is_file():
            baseline_obj = json.loads(wb_path.read_text(encoding="utf-8"))
        else:
            baseline_obj = {"schemaVersion": 1}
        if isinstance(baseline_obj.get("buildVelocity"), dict):
            existing_vel = baseline_obj["buildVelocity"]
            velocity_obj["maxRegressionPercent"] = existing_vel.get(
                "maxRegressionPercent", DEFAULT_MAX_REGRESSION_PERCENT
            )
            if "requiredHitRatePercent" in existing_vel:
                preserved_hr = validate_required_hit_rate(
                    existing_vel["requiredHitRatePercent"]
                )
                velocity_obj["requiredHitRatePercent"] = (
                    int(preserved_hr) if preserved_hr.is_integer() else preserved_hr
                )
        baseline_obj["buildVelocity"] = velocity_obj
        wb_path.parent.mkdir(parents=True, exist_ok=True)
        wb_path.write_text(json.dumps(baseline_obj, indent=2) + "\n", encoding="utf-8")
        print(f"Updated buildVelocity in {wb_path}")

    timing_findings: List[Tuple[str, str]] = []
    timing_failed = False
    if baseline_data is not None:
        timing_findings, timing_failed = evaluate_timing(
            cold_seconds=cold_seconds,
            warm_seconds=warm_seconds,
            baseline_data=baseline_data,
            enforce_timing=args.enforce_timing,
        )

    req_hr_out: Any = (
        int(required_hit_rate) if float(required_hit_rate).is_integer() else required_hit_rate
    )
    result_payload = {
        "ccHitRatePercent": measured_hit_rate,
        "requiredHitRatePercent": req_hr_out,
        "problemsCount": 0,
        "tasks": tasks,
        "coldBuildSeconds": cold_seconds,
        "warmBuildSeconds": warm_seconds,
        "timingPassed": not timing_failed,
    }
    if args.output:
        out_path = Path(args.output)
        out_path.parent.mkdir(parents=True, exist_ok=True)
        out_path.write_text(json.dumps(result_payload, indent=2) + "\n", encoding="utf-8")

    md_lines = [
        "## Gradle Configuration Cache & Build Velocity Check",
        "",
        f"- Tasks: `{' '.join(tasks)}`",
        f"- Configuration Cache Hit Rate (Run 2): `100%` (required: `{req_hr_out}%`, `Reusing configuration cache.`, `0` problems)",
        "| Phase | Baseline (s) | Current (s) |",
        "| --- | ---: | ---: |",
        f"| Cold CC Store (Run 1) | {baseline_velocity.get('coldBuildSeconds', '-')} | {cold_seconds if cold_seconds is not None else '-'} |",
        f"| Warm CC Reuse (Run 2) | {baseline_velocity.get('warmBuildSeconds', '-')} | {warm_seconds if warm_seconds is not None else '-'} |",
    ]
    if timing_findings:
        md_lines.append("")
        for lvl, msg in timing_findings:
            md_lines.append(f"- **{lvl}**: {msg}")
    md_lines.append("")
    summary_md = "\n".join(md_lines)
    print(summary_md)
    append_github_step_summary(summary_md)

    if timing_failed:
        sys.exit(1)


if __name__ == "__main__":
    main()
PYEOF
