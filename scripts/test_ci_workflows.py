#!/usr/bin/env python3
"""Regression tests for CI workflow coverage (#416, #417, #418, #423) and script hygiene."""

import ast
import os
import re
import shlex
import textwrap
import unittest
from dataclasses import dataclass
from pathlib import Path
from typing import Dict, List, Optional, Sequence, Set, Tuple


REPO_ROOT = Path(__file__).resolve().parent.parent
SCRIPTS_DIR = REPO_ROOT / "scripts"
WORKFLOWS_DIR = REPO_ROOT / ".github" / "workflows"
BUILD_WORKFLOW = WORKFLOWS_DIR / "build.yml"
KMP_PARITY_WORKFLOW = WORKFLOWS_DIR / "kmp-parity.yml"
GLIDE_PARITY_BUILD_GRADLE = REPO_ROOT / "glide-parity-tests" / "build.gradle.kts"
INTEGRATION_DIR = REPO_ROOT / "integration"
SAMPLES_DIR = REPO_ROOT / "samples"


@dataclass(frozen=True)
class WorkflowStep:
    """Parsed step metadata and shell script from a GitHub Actions workflow job."""

    name: str
    condition: Optional[str]
    run_script: Optional[str]

    @property
    def is_disabled(self) -> bool:
        if not self.condition:
            return False
        normalized = self.condition.strip().lower()
        return normalized in ("false", "${{ false }}")


@dataclass(frozen=True)
class WorkflowJob:
    """Parsed GitHub Actions job containing runner OS and steps."""

    name: str
    runs_on: Optional[str]
    steps: List[WorkflowStep]


@dataclass(frozen=True)
class GradleInvocation:
    """Parsed `./gradlew` invocation from a workflow `run:` step."""

    project_dir: Optional[str]
    tasks: Tuple[str, ...]
    excluded_tasks: Tuple[str, ...]

    def runs_root_task(
        self,
        task_path: str,
        extra_forbidden_exclusions: Sequence[str] = (),
    ) -> bool:
        """Return True when the root build invokes `task_path` without excluding it."""
        if self.project_dir is not None or task_path not in self.tasks:
            return False
        short_name = task_path.rsplit(":", 1)[-1]
        forbidden = {task_path, short_name, *extra_forbidden_exclusions}
        return not any(excluded in forbidden for excluded in self.excluded_tasks)


def _strip_hash_comment(line: str) -> Tuple[str, bool]:
    """Strip an unquoted `# ...` comment at BOL/after whitespace and report trailing single-quote state."""
    in_single = False
    in_double = False
    escaped = False
    for idx, ch in enumerate(line):
        if in_double and not escaped and ch == "\\":
            escaped = True
            continue
        if ch == "'" and not in_double:
            in_single = not in_single
        elif ch == '"' and not in_single and not escaped:
            in_double = not in_double
        elif ch == "#" and not in_single and not in_double:
            if idx == 0 or line[idx - 1].isspace():
                return line[:idx].rstrip(), False
        escaped = False
    return line, in_single


def strip_yaml_comments(text: str) -> str:
    """Strip YAML `#` comments outside quoted strings."""
    return "\n".join(_strip_hash_comment(line)[0] for line in text.splitlines())


def _strip_quotes(value: str) -> str:
    stripped = value.strip()
    if len(stripped) >= 2 and stripped[0] == stripped[-1] and stripped[0] in ("'", '"'):
        return stripped[1:-1]
    return stripped


def _leading_spaces(line: str) -> int:
    return len(line) - len(line.lstrip(" "))


def _collect_block_lines(
    lines: Sequence[str],
    start_idx: int,
    base_indent: int,
) -> Tuple[List[str], int]:
    """Collect lines belonging to an indented YAML block or scalar starting at `start_idx`."""
    collected: List[str] = []
    idx = start_idx
    while idx < len(lines):
        line = lines[idx]
        if line.strip():
            if _leading_spaces(line) <= base_indent:
                break
        collected.append(line)
        idx += 1
    return collected, idx


def _dedent_block(lines: Sequence[str]) -> str:
    non_empty = [line for line in lines if line.strip()]
    if not non_empty:
        return ""
    min_indent = min(_leading_spaces(line) for line in non_empty)
    return "\n".join(line[min_indent:] if len(line) >= min_indent else "" for line in lines)


def _parse_steps(step_lines: Sequence[str]) -> List[WorkflowStep]:
    """Extract `name`, `if`, and `run` blocks from a job's `steps:` YAML lines."""
    non_empty = [line for line in step_lines if line.strip()]
    if not non_empty:
        return []

    list_indent: Optional[int] = None
    for line in non_empty:
        if re.match(r"^\s*-\s+", line):
            list_indent = _leading_spaces(line)
            break
    if list_indent is None:
        return []

    step_chunks: List[List[str]] = []
    current_chunk: Optional[List[str]] = None
    for line in step_lines:
        if line.strip() and _leading_spaces(line) == list_indent and re.match(r"^\s*-\s+", line):
            if current_chunk is not None:
                step_chunks.append(current_chunk)
            # Replace leading `- ` with spaces so all keys in the step align at key_indent.
            dash_pos = line.index("-")
            normalized = (" " * (dash_pos + 1)) + line[dash_pos + 1 :]
            current_chunk = [normalized]
        elif current_chunk is not None:
            current_chunk.append(line)
    if current_chunk is not None:
        step_chunks.append(current_chunk)

    steps: List[WorkflowStep] = []
    for chunk in step_chunks:
        step_name = ""
        step_if: Optional[str] = None
        run_script: Optional[str] = None

        chunk_non_empty = [line for line in chunk if line.strip()]
        if not chunk_non_empty:
            continue
        key_indent = _leading_spaces(chunk_non_empty[0])

        idx = 0
        while idx < len(chunk):
            line = chunk[idx]
            if not line.strip() or _leading_spaces(line) != key_indent:
                idx += 1
                continue
            match = re.match(r"^\s*([A-Za-z0-9_-]+)\s*:\s*(.*)$", line)
            if not match:
                idx += 1
                continue
            key, raw_val = match.group(1), match.group(2).strip()
            if key == "name":
                step_name = _strip_quotes(raw_val)
                idx += 1
            elif key == "if":
                step_if = raw_val
                idx += 1
            elif key == "run":
                if raw_val.startswith(("|", ">")):
                    block, next_idx = _collect_block_lines(chunk, idx + 1, key_indent)
                    run_script = _dedent_block(block)
                    idx = next_idx
                else:
                    run_script = _strip_quotes(raw_val)
                    idx += 1
            else:
                idx += 1
        steps.append(WorkflowStep(name=step_name, condition=step_if, run_script=run_script))
    return steps


def parse_workflow_jobs(yaml_text: str) -> Dict[str, WorkflowJob]:
    """Parse GitHub Actions workflow YAML text into `{job_id: WorkflowJob}`."""
    stripped = strip_yaml_comments(yaml_text)
    lines = stripped.splitlines()

    jobs_idx = next(
        (i for i, line in enumerate(lines) if re.match(r"^jobs\s*:\s*$", line)),
        None,
    )
    if jobs_idx is None:
        return {}

    job_block_lines, _ = _collect_block_lines(lines, jobs_idx + 1, 0)
    non_empty = [line for line in job_block_lines if line.strip()]
    if not non_empty:
        return {}

    job_indent = _leading_spaces(non_empty[0])
    job_slices: Dict[str, List[str]] = {}
    current_job: Optional[str] = None
    for line in job_block_lines:
        if line.strip() and _leading_spaces(line) == job_indent:
            header = re.match(r"^\s*([A-Za-z0-9_-]+)\s*:\s*$", line)
            if header:
                current_job = header.group(1)
                job_slices[current_job] = []
                continue
        if current_job is not None:
            job_slices[current_job].append(line)

    parsed_jobs: Dict[str, WorkflowJob] = {}
    for job_id, job_lines in job_slices.items():
        job_non_empty = [line for line in job_lines if line.strip()]
        prop_indent = _leading_spaces(job_non_empty[0]) if job_non_empty else job_indent + 2
        runs_on: Optional[str] = None
        steps: List[WorkflowStep] = []

        idx = 0
        while idx < len(job_lines):
            line = job_lines[idx]
            if not line.strip() or _leading_spaces(line) != prop_indent:
                idx += 1
                continue
            runs_on_match = re.match(r"^\s*runs-on\s*:\s*(.+)$", line)
            if runs_on_match:
                runs_on = _strip_quotes(runs_on_match.group(1))
                idx += 1
                continue
            if re.match(r"^\s*steps\s*:\s*$", line):
                step_block, next_idx = _collect_block_lines(job_lines, idx + 1, prop_indent)
                steps = _parse_steps(step_block)
                idx = next_idx
                continue
            idx += 1

        parsed_jobs[job_id] = WorkflowJob(name=job_id, runs_on=runs_on, steps=steps)
    return parsed_jobs


def _strip_shell_comments_and_join_lines(script: str) -> str:
    """Remove shell `#` comments outside quotes and join `\\<newline>` continuations."""
    joined_lines: List[str] = []
    buffer = ""
    for raw_line in script.splitlines():
        clean_line, in_single = _strip_hash_comment(raw_line)
        if clean_line.endswith("\\") and not in_single:
            buffer += clean_line[:-1] + " "
        else:
            joined_lines.append(buffer + clean_line)
            buffer = ""
    if buffer:
        joined_lines.append(buffer)
    return "\n".join(joined_lines)


def _split_shell_commands(script: str) -> List[List[str]]:
    """Split a shell script into tokenized commands."""
    normalized = _strip_shell_comments_and_join_lines(script)
    commands: List[List[str]] = []
    for raw_line in normalized.splitlines():
        line = raw_line.strip()
        if not line:
            continue
        segments = re.split(r"\s*(?:&&|\|\||;)\s*", line)
        for seg in segments:
            seg = seg.strip()
            if not seg:
                continue
            try:
                tokens = shlex.split(seg, posix=True)
            except ValueError:
                tokens = seg.split()
            if tokens:
                commands.append(tokens)
    return commands


def _strip_env_prefix(tokens: Sequence[str]) -> List[str]:
    """Strip leading `env` and `KEY=VALUE` assignments from a tokenized command."""
    idx = 0
    if idx < len(tokens) and Path(tokens[idx]).name == "env":
        idx += 1
    while idx < len(tokens) and re.match(r"^[A-Za-z_][A-Za-z0-9_]*=.*", tokens[idx]):
        idx += 1
    return list(tokens[idx:])


def extract_gradle_invocations(job: WorkflowJob) -> List[GradleInvocation]:
    """Extract all active `./gradlew` invocations from a parsed `WorkflowJob`."""
    invocations: List[GradleInvocation] = []
    for step in job.steps:
        if step.is_disabled or not step.run_script:
            continue
        for raw_tokens in _split_shell_commands(step.run_script):
            tokens = _strip_env_prefix(raw_tokens)
            if not tokens:
                continue
            if tokens[0] not in ("./gradlew", "gradlew") and not tokens[0].endswith("/gradlew"):
                continue
            project_dir: Optional[str] = None
            tasks: List[str] = []
            excluded: List[str] = []
            i = 1
            while i < len(tokens):
                tok = tokens[i]
                if tok in ("-x", "--exclude-task") and i + 1 < len(tokens):
                    excluded.append(tokens[i + 1])
                    i += 2
                elif tok.startswith("--exclude-task="):
                    excluded.append(tok.split("=", 1)[1])
                    i += 1
                elif tok.startswith("-x") and len(tok) > 2:
                    excluded.append(tok[2:])
                    i += 1
                elif tok in ("-p", "--project-dir") and i + 1 < len(tokens):
                    project_dir = tokens[i + 1]
                    i += 2
                elif tok.startswith("--project-dir="):
                    project_dir = tok.split("=", 1)[1]
                    i += 1
                elif tok.startswith("-"):
                    i += 1
                else:
                    tasks.append(tok)
                    i += 1
            invocations.append(
                GradleInvocation(
                    project_dir=project_dir,
                    tasks=tuple(tasks),
                    excluded_tasks=tuple(excluded),
                )
            )
    return invocations


def _is_unittest_discover_for_scripts(tokens: Sequence[str]) -> bool:
    """Return True if command invokes `python3 -m unittest discover` covering `scripts/test_*.py`."""
    if not tokens:
        return False
    exe = Path(tokens[0]).name
    if not exe.startswith("python"):
        return False
    if "-m" not in tokens:
        return False
    m_idx = tokens.index("-m")
    if m_idx + 2 >= len(tokens) or tokens[m_idx + 1] != "unittest" or tokens[m_idx + 2] != "discover":
        return False

    args = list(tokens[m_idx + 3 :])
    start_dir = "."
    pattern = "test*.py"
    i = 0
    while i < len(args):
        arg = args[i]
        if arg in ("-s", "--start-directory") and i + 1 < len(args):
            start_dir = args[i + 1]
            i += 2
        elif arg.startswith("--start-directory="):
            start_dir = arg.split("=", 1)[1]
            i += 1
        elif arg.startswith("-s") and len(arg) > 2:
            start_dir = arg[2:]
            i += 1
        elif arg in ("-p", "--pattern") and i + 1 < len(args):
            pattern = args[i + 1]
            i += 2
        elif arg.startswith("--pattern="):
            pattern = arg.split("=", 1)[1]
            i += 1
        elif arg.startswith("-p") and len(arg) > 2:
            pattern = arg[2:]
            i += 1
        else:
            i += 1

    normalized_dir = Path(start_dir).as_posix().rstrip("/")
    return normalized_dir == "scripts" and pattern in ("test_*.py", "test*.py")


def find_executed_script_tests(job: WorkflowJob, discovered_tests: Sequence[str]) -> Set[str]:
    """Return subset of `discovered_tests` (filenames in `scripts/`) executed by `job`."""
    executed: Set[str] = set()
    discovered_set = set(discovered_tests)
    for step in job.steps:
        if step.is_disabled or not step.run_script:
            continue
        for raw_tokens in _split_shell_commands(step.run_script):
            tokens = _strip_env_prefix(raw_tokens)
            if _is_unittest_discover_for_scripts(tokens):
                executed.update(discovered_set)
                continue
            if not tokens:
                continue
            exe = Path(tokens[0]).name
            if exe.startswith("python") and len(tokens) >= 2:
                # Handle `python3 scripts/test_foo.py` or `python3 -B scripts/test_foo.py`
                for arg in tokens[1:]:
                    if arg.startswith("-"):
                        continue
                    rel = Path(arg).as_posix().lstrip("./")
                    if rel.startswith("scripts/") and Path(rel).name in discovered_set:
                        executed.add(Path(rel).name)
                    break
            elif exe in discovered_set and tokens[0].lstrip("./").startswith("scripts/"):
                executed.add(exe)
    return executed


def _job_runs_task(
    job: WorkflowJob,
    task_path: str,
    extra_forbidden_exclusions: Sequence[str] = (),
) -> bool:
    return any(
        inv.runs_root_task(task_path, extra_forbidden_exclusions)
        for inv in extract_gradle_invocations(job)
    )


def validate_parity_apple_ci(
    kmp_parity_jobs: Dict[str, WorkflowJob],
    build_jobs: Dict[str, WorkflowJob],
) -> List[str]:
    """Validate #416: Apple parity macOS & iOS arm64 tasks run on `macos-15` in parity & build CI."""
    errors: List[str] = []

    def _check_apple_parity_job(
        workflow_name: str,
        jobs: Dict[str, WorkflowJob],
        job_name: str,
        required_tasks: Sequence[Tuple[str, Sequence[str]]],
    ) -> None:
        job = jobs.get(job_name)
        if job is None:
            errors.append(f"{workflow_name} is missing job '{job_name}' (#416)")
            return
        if job.runs_on != "macos-15":
            errors.append(
                f"{workflow_name} job '{job_name}' must run on macos-15, got {job.runs_on!r} (#416)"
            )
        for task, extra_excl in required_tasks:
            if not _job_runs_task(job, task, extra_forbidden_exclusions=extra_excl):
                errors.append(
                    f"{workflow_name} job '{job_name}' must execute {task} (#416)"
                )

    shared_parity_tasks: List[Tuple[str, Sequence[str]]] = [
        (":glide-parity-tests:macosArm64Test", ("macosTest", "allTests")),
        (":glide-parity-tests:compileKotlinIosArm64", ("allTests",)),
        (":glide-parity-tests:compileTestKotlinIosArm64", ("allTests",)),
    ]
    _check_apple_parity_job(
        "kmp-parity.yml",
        kmp_parity_jobs,
        "parity-apple",
        [
            (":glide-parity-tests:iosSimulatorArm64Test", ("iosTest", "allTests")),
            *shared_parity_tasks,
        ],
    )
    _check_apple_parity_job(
        "build.yml",
        build_jobs,
        "apple-kmp",
        shared_parity_tasks,
    )
    return errors


def validate_kmp_svg_android_tests_ci(
    build_jobs: Dict[str, WorkflowJob],
    sample_test_tasks: Sequence[str] = (),
) -> List[str]:
    """Validate #417: `:samples:kmp-svg:androidApp:testDebugUnitTest` (and sample tests) execute."""
    errors: List[str] = []
    linux_kmp = build_jobs.get("linux-kmp")
    if linux_kmp is None:
        return ["build.yml is missing job 'linux-kmp'"]
    if not _job_runs_task(
        linux_kmp,
        ":samples:kmp-svg:androidApp:testDebugUnitTest",
        extra_forbidden_exclusions=("testDebugUnitTest", "allTests"),
    ):
        errors.append(
            "build.yml job 'linux-kmp' must execute :samples:kmp-svg:androidApp:testDebugUnitTest (#417)"
        )

    execution_jobs = [
        build_jobs[name]
        for name in ("unit-tests-core", "unit-tests-integrations", "linux-kmp")
        if name in build_jobs
    ]
    for task in sorted(set(sample_test_tasks)):
        if not any(
            _job_runs_task(
                job,
                task,
                extra_forbidden_exclusions=("testDebugUnitTest", "allTests"),
            )
            for job in execution_jobs
        ):
            errors.append(
                f"build.yml omits sample unit test task {task} from active test jobs (#417)"
            )
    return errors


def validate_integration_okhttp_tests_ci(
    build_jobs: Dict[str, WorkflowJob],
    integration_modules_with_tests: Sequence[str] = (),
) -> List[str]:
    """Validate #418: `:integration:okhttp:testDebugUnitTest` (and all tested integrations) execute."""
    errors: List[str] = []
    integrations_job = build_jobs.get("unit-tests-integrations")
    if integrations_job is None:
        return ["build.yml is missing job 'unit-tests-integrations'"]
    required_modules = sorted(set(["okhttp", *integration_modules_with_tests]))
    for mod in required_modules:
        task = f":integration:{mod}:testDebugUnitTest"
        if not _job_runs_task(
            integrations_job,
            task,
            extra_forbidden_exclusions=("testDebugUnitTest", "allTests"),
        ):
            errors.append(
                f"build.yml job 'unit-tests-integrations' must execute {task} (#418)"
            )
    return errors


def validate_script_tests_ci(
    build_jobs: Dict[str, WorkflowJob],
    discovered_test_files: Sequence[str],
) -> List[str]:
    """Validate #423: `dokka-and-gates` runs every `scripts/test_*.py` test file."""
    errors: List[str] = []
    dokka_job = build_jobs.get("dokka-and-gates")
    if dokka_job is None:
        return ["build.yml is missing job 'dokka-and-gates'"]
    executed = find_executed_script_tests(dokka_job, discovered_test_files)
    missing = sorted(set(discovered_test_files) - executed)
    if missing:
        errors.append(
            "build.yml job 'dokka-and-gates' omits scripts/test_*.py suite(s): "
            + ", ".join(missing)
            + " (#423)"
        )
    return errors


class CiWorkflowRegressionTests(unittest.TestCase):
    """Enforce CI workflow coverage invariants against the repository's workflows."""

    @classmethod
    def setUpClass(cls) -> None:
        cls.build_jobs = parse_workflow_jobs(BUILD_WORKFLOW.read_text(encoding="utf-8"))
        cls.kmp_parity_jobs = parse_workflow_jobs(KMP_PARITY_WORKFLOW.read_text(encoding="utf-8"))
        cls.discovered_script_tests = sorted(p.name for p in SCRIPTS_DIR.glob("test_*.py"))

    def test_416_glide_parity_macos_arm64_test_is_wired_on_macos(self) -> None:
        parity_gradle = GLIDE_PARITY_BUILD_GRADLE.read_text(encoding="utf-8")
        self.assertIn("macosArm64()", parity_gradle)
        self.assertIn("iosSimulatorArm64()", parity_gradle)
        errors = validate_parity_apple_ci(self.kmp_parity_jobs, self.build_jobs)
        self.assertEqual(errors, [], "\n".join(errors))

    def test_417_kmp_svg_android_app_unit_tests_are_wired_in_linux_kmp(self) -> None:
        sample_test_tasks = sorted(
            ":"
            + p.parent.parent.relative_to(REPO_ROOT).as_posix().replace("/", ":")
            + ":testDebugUnitTest"
            for p in SAMPLES_DIR.glob("**/src/test")
        )
        self.assertIn(":samples:kmp-svg:androidApp:testDebugUnitTest", sample_test_tasks)
        errors = validate_kmp_svg_android_tests_ci(self.build_jobs, sample_test_tasks)
        self.assertEqual(errors, [], "\n".join(errors))

    def test_418_integration_okhttp_and_all_tested_integrations_are_wired(self) -> None:
        tested_integrations = sorted(
            p.parent.parent.name for p in INTEGRATION_DIR.glob("*/src/test")
        )
        self.assertIn("okhttp", tested_integrations)
        errors = validate_integration_okhttp_tests_ci(self.build_jobs, tested_integrations)
        self.assertEqual(errors, [], "\n".join(errors))

    def test_423_all_scripts_unit_tests_are_wired_in_dokka_and_gates(self) -> None:
        expected_present = {
            "test_audit_maven_publication.py",
            "test_ci_workflows.py",
            "test_measure_footprint.py",
            "test_shell_scripts.py",
            "test_verify_android_benchmarks.py",
        }
        self.assertTrue(
            expected_present.issubset(set(self.discovered_script_tests)),
            f"Missing expected test files: {expected_present - set(self.discovered_script_tests)}",
        )
        errors = validate_script_tests_ci(self.build_jobs, self.discovered_script_tests)
        self.assertEqual(errors, [], "\n".join(errors))

    def test_all_scripts_python_files_have_valid_syntax_shebang_and_executable_mode(self) -> None:
        py_files = sorted(SCRIPTS_DIR.glob("*.py"))
        self.assertTrue(py_files)
        for py_file in py_files:
            with self.subTest(script=py_file.name):
                self.assertTrue(os.access(py_file, os.X_OK), f"{py_file.name} must be executable")
                source = py_file.read_text(encoding="utf-8")
                self.assertTrue(
                    source.startswith("#!/usr/bin/env python3\n"),
                    f"{py_file.name} must start with #!/usr/bin/env python3",
                )
                ast.parse(source, filename=str(py_file))


class CiWorkflowValidatorSelfTests(unittest.TestCase):
    """Self-tests ensuring workflow validators catch omissions, comments, and exclusions."""

    def test_rejects_missing_and_commented_and_excluded_416_417_418_423_entries(self) -> None:
        failing_kmp_parity = parse_workflow_jobs(
            textwrap.dedent(
                """
                jobs:
                  parity-apple:
                    runs-on: macos-15
                    steps:
                      - name: Run Apple Parity
                        run: |
                          ./gradlew \\
                            :glide-parity-tests:iosSimulatorArm64Test \\
                            # :glide-parity-tests:macosArm64Test \\
                            --configuration-cache
                """
            )
        )
        failing_build = parse_workflow_jobs(
            textwrap.dedent(
                """
                jobs:
                  dokka-and-gates:
                    runs-on: ubuntu-latest
                    steps:
                      - name: Run Script Tests
                        run: |
                          python3 scripts/test_measure_footprint.py
                          python3 scripts/test_verify_android_benchmarks.py
                          python3 scripts/test_audit_maven_publication.py
                          # python3 scripts/test_shell_scripts.py
                  unit-tests-integrations:
                    runs-on: ubuntu-latest
                    steps:
                      - name: Run Integration Tests
                        run: |
                          ./gradlew \\
                            :integration:okhttp:testDebugUnitTest \\
                            -x testDebugUnitTest
                  linux-kmp:
                    runs-on: ubuntu-latest
                    steps:
                      - name: Run KMP Samples
                        run: |
                          ./gradlew :samples:kmp-flickr:androidApp:testDebugUnitTest
                """
            )
        )

        self.assertTrue(validate_parity_apple_ci(failing_kmp_parity, failing_build))
        self.assertTrue(validate_kmp_svg_android_tests_ci(failing_build))
        self.assertTrue(validate_integration_okhttp_tests_ci(failing_build, ["okhttp"]))
        self.assertTrue(
            validate_script_tests_ci(
                failing_build,
                ["test_audit_maven_publication.py", "test_shell_scripts.py"],
            )
        )

    def test_rejects_macos_arm64_test_when_run_on_ubuntu_only(self) -> None:
        ubuntu_only_parity = parse_workflow_jobs(
            textwrap.dedent(
                """
                jobs:
                  parity-apple:
                    runs-on: ubuntu-latest
                    steps:
                      - name: Wrong runner
                        run: ./gradlew :glide-parity-tests:macosArm64Test :glide-parity-tests:iosSimulatorArm64Test
                """
            )
        )
        errors = validate_parity_apple_ci(ubuntu_only_parity, {})
        self.assertGreaterEqual(len(errors), 2)

    def test_rejects_disabled_if_false_step(self) -> None:
        disabled_build = parse_workflow_jobs(
            textwrap.dedent(
                """
                jobs:
                  linux-kmp:
                    runs-on: ubuntu-latest
                    steps:
                      - name: Disabled step
                        if: false
                        run: ./gradlew :samples:kmp-svg:androidApp:testDebugUnitTest
                  unit-tests-integrations:
                    runs-on: ubuntu-latest
                    steps:
                      - name: Disabled step
                        if: ${{ false }}
                        run: ./gradlew :integration:okhttp:testDebugUnitTest
                  dokka-and-gates:
                    runs-on: ubuntu-latest
                    steps:
                      - name: Disabled script tests
                        if: false
                        run: python3 -m unittest discover -s scripts -p 'test_*.py' -v
                """
            )
        )
        self.assertTrue(validate_kmp_svg_android_tests_ci(disabled_build))
        self.assertTrue(validate_integration_okhttp_tests_ci(disabled_build, ["okhttp"]))
        self.assertTrue(validate_script_tests_ci(disabled_build, ["test_shell_scripts.py"]))

    def test_accepts_valid_416_417_418_423_configurations(self) -> None:
        valid_parity = parse_workflow_jobs(
            textwrap.dedent(
                """
                jobs:
                  parity-apple:
                    runs-on: macos-15
                    steps:
                      - name: Run Apple Parity
                        run: |
                          ./gradlew \\
                            :glide-parity-tests:iosSimulatorArm64Test \\
                            :glide-parity-tests:macosArm64Test \\
                            :glide-parity-tests:compileKotlinIosArm64 \\
                            :glide-parity-tests:compileTestKotlinIosArm64 \\
                            --configuration-cache
                """
            )
        )
        valid_build = parse_workflow_jobs(
            textwrap.dedent(
                """
                jobs:
                  build-lint-samples:
                    runs-on: ubuntu-latest
                    steps:
                      - name: Build
                        run: ./gradlew build -x testDebugUnitTest
                  dokka-and-gates:
                    runs-on: ubuntu-latest
                    steps:
                      - name: Run All Script Tests
                        run: PYTHONDONTWRITEBYTECODE=1 python3 -m unittest discover -s scripts -p 'test_*.py' -v
                  unit-tests-integrations:
                    runs-on: ubuntu-latest
                    steps:
                      - name: Run Integration Tests
                        run: ./gradlew :integration:okhttp:testDebugUnitTest
                  linux-kmp:
                    runs-on: ubuntu-latest
                    steps:
                      - name: Run KMP Samples
                        run: ./gradlew :samples:kmp-svg:androidApp:testDebugUnitTest --configuration-cache
                  apple-kmp:
                    runs-on: macos-15
                    steps:
                      - name: Run Apple KMP
                        run: |
                          ./gradlew \\
                            :glide-parity-tests:macosArm64Test \\
                            :glide-parity-tests:compileKotlinIosArm64 \\
                            :glide-parity-tests:compileTestKotlinIosArm64 \\
                            --configuration-cache
                """
            )
        )
        explicit_build = parse_workflow_jobs(
            textwrap.dedent(
                """
                jobs:
                  dokka-and-gates:
                    runs-on: ubuntu-latest
                    steps:
                      - name: Run Explicit Script Tests
                        run: |
                          python3 scripts/test_measure_footprint.py
                          python3 scripts/test_verify_android_benchmarks.py
                          python3 scripts/test_audit_maven_publication.py
                          python3 scripts/test_shell_scripts.py
                          python3 scripts/test_ci_workflows.py
                """
            )
        )
        discovered = [
            "test_audit_maven_publication.py",
            "test_ci_workflows.py",
            "test_measure_footprint.py",
            "test_shell_scripts.py",
            "test_verify_android_benchmarks.py",
        ]
        self.assertEqual(validate_parity_apple_ci(valid_parity, valid_build), [])
        self.assertEqual(validate_kmp_svg_android_tests_ci(valid_build), [])
        self.assertEqual(validate_integration_okhttp_tests_ci(valid_build, ["okhttp"]), [])
        self.assertEqual(validate_script_tests_ci(valid_build, discovered), [])
        self.assertEqual(validate_script_tests_ci(explicit_build, discovered), [])


if __name__ == "__main__":
    unittest.main()
