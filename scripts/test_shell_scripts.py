#!/usr/bin/env python3
"""Hermetic unit and regression tests for shell scripts in scripts/."""

import json
import os
import shutil
import stat
import subprocess
import tempfile
import unittest
from pathlib import Path
from typing import Dict, List, Optional


REPO_ROOT = Path(__file__).resolve().parent.parent
SCRIPTS_DIR = REPO_ROOT / "scripts"
UPDATE_JAVADOCS_SCRIPT = SCRIPTS_DIR / "update_javadocs.sh"
RUN_INSTRUMENTATION_SCRIPT = SCRIPTS_DIR / "run_instrumentation_tests.sh"
SHELL_SCRIPTS_TO_SYNTAX_CHECK = [
    RUN_INSTRUMENTATION_SCRIPT,
    UPDATE_JAVADOCS_SCRIPT,
    SCRIPTS_DIR / "measure_footprint.sh",
    SCRIPTS_DIR / "verify_config_cache.sh",
]


def _run(
    cmd: List[str],
    cwd: Path,
    env_overrides: Optional[Dict[str, str]] = None,
) -> subprocess.CompletedProcess:
    env = os.environ.copy()
    if env_overrides:
        env.update(env_overrides)
    return subprocess.run(
        cmd,
        cwd=str(cwd),
        env=env,
        capture_output=True,
        text=True,
        check=False,
    )


def _git(repo_dir: Path, *args: str) -> subprocess.CompletedProcess:
    res = _run(["git", "-C", str(repo_dir), *args], cwd=repo_dir)
    if res.returncode != 0:
        raise AssertionError(
            f"git {' '.join(args)} failed ({res.returncode}):\n{res.stdout}\n{res.stderr}"
        )
    return res


def _write_executable(path: Path, content: str) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(content, encoding="utf-8")
    path.chmod(path.stat().st_mode | stat.S_IXUSR | stat.S_IXGRP | stat.S_IXOTH)


def _create_javadocs_fixture_repo(
    base_dir: Path,
    gradle_properties_text: str,
    gradlew_script: str,
    existing_gh_pages_files: Optional[Dict[str, str]] = None,
) -> Path:
    remote_dir = base_dir / "origin.git"
    remote_dir.mkdir(parents=True, exist_ok=True)
    _run(["git", "init", "--bare", str(remote_dir)], cwd=base_dir)

    seed_dir = base_dir / "seed"
    _run(["git", "clone", str(remote_dir), str(seed_dir)], cwd=base_dir)
    _git(seed_dir, "config", "user.email", "test@example.com")
    _git(seed_dir, "config", "user.name", "Glide Test")

    # Seed gh-pages branch first.
    _git(seed_dir, "checkout", "--orphan", "gh-pages")
    (seed_dir / "README.md").write_text("gh-pages root\n", encoding="utf-8")
    if existing_gh_pages_files:
        for rel_path, content in existing_gh_pages_files.items():
            target = seed_dir / rel_path
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_text(content, encoding="utf-8")
    _git(seed_dir, "add", ".")
    _git(seed_dir, "commit", "-m", "Init gh-pages")
    _git(seed_dir, "push", "-u", "origin", "gh-pages")

    # Seed master branch.
    _git(seed_dir, "checkout", "--orphan", "master")
    _git(seed_dir, "rm", "-rf", "--quiet", ".")
    (seed_dir / ".gitignore").write_text("build/\n", encoding="utf-8")
    (seed_dir / "gradle.properties").write_text(gradle_properties_text, encoding="utf-8")
    scripts_dir = seed_dir / "scripts"
    scripts_dir.mkdir(parents=True, exist_ok=True)
    shutil.copy2(UPDATE_JAVADOCS_SCRIPT, scripts_dir / "update_javadocs.sh")
    (scripts_dir / "update_javadocs.sh").chmod(0o755)
    _write_executable(seed_dir / "gradlew", gradlew_script)
    _git(seed_dir, "add", ".")
    _git(seed_dir, "commit", "-m", "Init master")
    _git(seed_dir, "push", "-u", "origin", "master")

    work_dir = base_dir / "repo worktree"
    _run(["git", "clone", str(remote_dir), str(work_dir)], cwd=base_dir)
    _git(work_dir, "config", "user.email", "test@example.com")
    _git(work_dir, "config", "user.name", "Glide Test")
    _git(work_dir, "checkout", "gh-pages")
    _git(work_dir, "checkout", "master")
    return work_dir


class ShellScriptsSyntaxTests(unittest.TestCase):
    def test_shell_scripts_pass_bash_syntax_check(self) -> None:
        discovered = sorted(SCRIPTS_DIR.glob("*.sh"))
        self.assertTrue(
            set(SHELL_SCRIPTS_TO_SYNTAX_CHECK).issubset(set(discovered)),
            f"Missing expected shell scripts: {set(SHELL_SCRIPTS_TO_SYNTAX_CHECK) - set(discovered)}",
        )
        for script_path in discovered:
            with self.subTest(script=script_path.name):
                self.assertTrue(script_path.is_file(), f"Missing script: {script_path}")
                res = _run(["bash", "-n", str(script_path)], cwd=REPO_ROOT)
                self.assertEqual(
                    res.returncode,
                    0,
                    f"bash -n failed for {script_path}:\n{res.stdout}\n{res.stderr}",
                )

    def test_owned_shell_scripts_are_executable(self) -> None:
        discovered = sorted(SCRIPTS_DIR.glob("*.sh"))
        self.assertTrue(discovered)
        for script_path in discovered:
            with self.subTest(script=script_path.name):
                self.assertTrue(
                    os.access(script_path, os.X_OK),
                    f"Shell script is not executable: {script_path}",
                )


class UpdateJavadocsTests(unittest.TestCase):
    DEFAULT_MOCK_GRADLEW = """#!/usr/bin/env bash
set -euo pipefail
if [[ "$*" != *":dokkaGeneratePublicationHtml"* ]]; then
  echo "Unexpected gradle args: $*" >&2
  exit 1
fi
if [[ -n "${EXPECTED_TMPDIR:-}" ]]; then
  # Verify a mktemp -d directory was created inside TMPDIR while running.
  shopt -s nullglob
  dirs=("${EXPECTED_TMPDIR}"/*)
  if [[ ${#dirs[@]} -ne 1 || ! -d "${dirs[0]}" ]]; then
    echo "Expected one mktemp directory in ${EXPECTED_TMPDIR}, found: ${dirs[*]}" >&2
    exit 1
  fi
fi
mkdir -p build/dokka/html
printf '<html>ok</html>\\n' > build/dokka/html/index.html
printf 'body {}\\n' > build/dokka/html/style.css
"""

    def test_parses_anchored_version_with_comments_whitespace_and_spaces_in_tmpdir(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            custom_tmpdir = tmp_path / "tmp dir with spaces"
            custom_tmpdir.mkdir()
            props = "\n".join(
                [
                    "# VERSION_MAJOR=9",
                    "#VERSION_MINOR=8",
                    "OLD_VERSION_MAJOR=4",
                    "VERSION_MAJOR_EXTRA=7",
                    "VERSION_MINOR_BETA=6",
                    "VERSION_MAJOR = 5 ",
                    "VERSION_MINOR= 1\r",
                    "VERSION_PATCH=10",
                ]
            ) + "\n"
            work_dir = _create_javadocs_fixture_repo(
                tmp_path, props, self.DEFAULT_MOCK_GRADLEW
            )
            master_sha = _git(work_dir, "rev-parse", "HEAD").stdout.strip()

            res = _run(
                [str(work_dir / "scripts" / "update_javadocs.sh")],
                cwd=work_dir,
                env_overrides={
                    "TMPDIR": str(custom_tmpdir),
                    "EXPECTED_TMPDIR": str(custom_tmpdir),
                },
            )
            self.assertEqual(res.returncode, 0, res.stdout + "\n" + res.stderr)
            self.assertIn("Updating javadocs for 510", res.stdout)
            self.assertIn("Copied javadoc into javadocs/510 and committed", res.stdout)

            # Verify files landed directly under javadocs/510/, not javadocs/510/html/.
            self.assertEqual(
                (work_dir / "javadocs" / "510" / "index.html").read_text(encoding="utf-8"),
                "<html>ok</html>\n",
            )
            self.assertEqual(
                (work_dir / "javadocs" / "510" / "style.css").read_text(encoding="utf-8"),
                "body {}\n",
            )
            self.assertFalse((work_dir / "javadocs" / "510" / "html").exists())

            commit_msg = _git(work_dir, "log", "-1", "--pretty=%B").stdout
            self.assertIn("Update javadocs for version 510", commit_msg)
            self.assertIn(f"Generated from commit on master branch: {master_sha}", commit_msg)

            # Verify mktemp dir was cleaned up and fixed /tmp/tmp_glide_javadoc was never touched.
            self.assertEqual(list(custom_tmpdir.iterdir()), [])

    def test_replaces_existing_version_dir_and_creates_parent_javadocs_dir(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            custom_tmpdir = tmp_path / "tmpdir"
            custom_tmpdir.mkdir()
            props = "VERSION_MAJOR=5\nVERSION_MINOR=0\n"
            work_dir = _create_javadocs_fixture_repo(
                tmp_path,
                props,
                self.DEFAULT_MOCK_GRADLEW,
                existing_gh_pages_files={"javadocs/500/stale.html": "stale\n"},
            )

            res = _run(
                [str(work_dir / "scripts" / "update_javadocs.sh")],
                cwd=work_dir,
                env_overrides={"TMPDIR": str(custom_tmpdir)},
            )
            self.assertEqual(res.returncode, 0, res.stdout + "\n" + res.stderr)
            self.assertFalse((work_dir / "javadocs" / "500" / "stale.html").exists())
            self.assertTrue((work_dir / "javadocs" / "500" / "index.html").is_file())
            self.assertEqual(list(custom_tmpdir.iterdir()), [])

    def test_rejects_missing_duplicate_or_non_numeric_versions_without_modifying_repo(self) -> None:
        invalid_cases = [
            ("missing_major", "VERSION_MINOR=0\n"),
            ("missing_minor", "VERSION_MAJOR=5\n"),
            ("comment_only_major", "# VERSION_MAJOR=5\nVERSION_MINOR=0\n"),
            ("suffix_key_only", "VERSION_MAJOR_OLD=5\nVERSION_MINOR=0\n"),
            ("duplicate_major", "VERSION_MAJOR=5\nVERSION_MAJOR=6\nVERSION_MINOR=0\n"),
            ("empty_major", "VERSION_MAJOR=\nVERSION_MINOR=0\n"),
            ("non_numeric_major", "VERSION_MAJOR=5-rc1\nVERSION_MINOR=0\n"),
            ("path_traversal_minor", "VERSION_MAJOR=5\nVERSION_MINOR=0/../../oops\n"),
        ]
        for label, props in invalid_cases:
            with self.subTest(case=label), tempfile.TemporaryDirectory() as tmp:
                tmp_path = Path(tmp)
                custom_tmpdir = tmp_path / "tmpdir"
                custom_tmpdir.mkdir()
                work_dir = _create_javadocs_fixture_repo(
                    tmp_path,
                    props,
                    self.DEFAULT_MOCK_GRADLEW,
                    existing_gh_pages_files={"javadocs/keep.txt": "keep\n"},
                )
                before_branch = _git(work_dir, "rev-parse", "--abbrev-ref", "HEAD").stdout.strip()
                res = _run(
                    [str(work_dir / "scripts" / "update_javadocs.sh")],
                    cwd=work_dir,
                    env_overrides={"TMPDIR": str(custom_tmpdir)},
                )
                self.assertNotEqual(res.returncode, 0, f"{label} unexpectedly succeeded")
                after_branch = _git(work_dir, "rev-parse", "--abbrev-ref", "HEAD").stdout.strip()
                self.assertEqual(before_branch, after_branch)
                self.assertEqual(list(custom_tmpdir.iterdir()), [])

    def test_cleans_mktemp_dir_on_failure_when_dokka_output_missing(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            custom_tmpdir = tmp_path / "tmpdir"
            custom_tmpdir.mkdir()
            mock_gradlew = "#!/usr/bin/env bash\nexit 0\n"
            work_dir = _create_javadocs_fixture_repo(
                tmp_path, "VERSION_MAJOR=5\nVERSION_MINOR=0\n", mock_gradlew
            )
            res = _run(
                [str(work_dir / "scripts" / "update_javadocs.sh")],
                cwd=work_dir,
                env_overrides={"TMPDIR": str(custom_tmpdir)},
            )
            self.assertNotEqual(res.returncode, 0)
            self.assertIn("build/dokka/html", res.stderr)
            self.assertEqual(list(custom_tmpdir.iterdir()), [])

    def test_rejects_existing_local_javadocs_dir_and_dirty_tree(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            custom_tmpdir = tmp_path / "tmpdir"
            custom_tmpdir.mkdir()
            work_dir = _create_javadocs_fixture_repo(
                tmp_path, "VERSION_MAJOR=5\nVERSION_MINOR=0\n", self.DEFAULT_MOCK_GRADLEW
            )
            (work_dir / "javadocs").mkdir()
            res_dir = _run(
                [str(work_dir / "scripts" / "update_javadocs.sh")],
                cwd=work_dir,
                env_overrides={"TMPDIR": str(custom_tmpdir)},
            )
            self.assertNotEqual(res_dir.returncode, 0)
            self.assertIn("javadocs directory exists locally", res_dir.stdout)
            shutil.rmtree(work_dir / "javadocs")

            (work_dir / "gradle.properties").write_text(
                "VERSION_MAJOR=5\nVERSION_MINOR=2\n", encoding="utf-8"
            )
            res_dirty = _run(
                [str(work_dir / "scripts" / "update_javadocs.sh")],
                cwd=work_dir,
                env_overrides={"TMPDIR": str(custom_tmpdir)},
            )
            self.assertNotEqual(res_dirty.returncode, 0)
            self.assertIn("commit or revert first", res_dirty.stdout)
            self.assertEqual(list(custom_tmpdir.iterdir()), [])


class RunInstrumentationTestsScriptTests(unittest.TestCase):
    EXPECTED_APKS = [
        "instrumentation/build/outputs/apk/debug/instrumentation-debug.apk",
        "instrumentation/build/outputs/apk/androidTest/debug/instrumentation-debug-androidTest.apk",
        "integration/compose/build/outputs/apk/androidTest/debug/compose-debug-androidTest.apk",
        "glide-compose/build/outputs/apk/androidTest/glide-compose-androidTest.apk",
    ]

    def _setup_instrumentation_fixture(
        self,
        tmp_path: Path,
        apks_to_create: List[str],
    ) -> Dict[str, Path]:
        repo_dir = tmp_path / "glide workspace"
        scripts_dir = repo_dir / "scripts"
        scripts_dir.mkdir(parents=True)
        shutil.copy2(RUN_INSTRUMENTATION_SCRIPT, scripts_dir / "run_instrumentation_tests.sh")
        (scripts_dir / "run_instrumentation_tests.sh").chmod(0o755)

        gradle_log = tmp_path / "gradle_calls.jsonl"
        gcloud_log = tmp_path / "gcloud_calls.jsonl"

        mock_gradlew = f"""#!/usr/bin/env python3
import json, os, sys
from pathlib import Path
with open({str(gradle_log)!r}, "a", encoding="utf-8") as fh:
    fh.write(json.dumps({{
        "argv": sys.argv[1:],
        "jvm_args": os.environ.get("ORG_GRADLE_JVMARGS"),
        "cwd": os.getcwd(),
    }}) + "\\n")
for rel in {apks_to_create!r}:
    p = Path(rel)
    p.parent.mkdir(parents=True, exist_ok=True)
    p.write_bytes(b"apk")
"""
        _write_executable(repo_dir / "gradlew", mock_gradlew)

        mock_bin = tmp_path / "mock bin"
        mock_gcloud = f"""#!/usr/bin/env python3
import json, os, sys
with open({str(gcloud_log)!r}, "a", encoding="utf-8") as fh:
    fh.write(json.dumps({{
        "argv": sys.argv[1:],
        "cwd": os.getcwd(),
    }}) + "\\n")
"""
        _write_executable(mock_bin / "gcloud", mock_gcloud)

        return {
            "repo_dir": repo_dir,
            "mock_bin": mock_bin,
            "gradle_log": gradle_log,
            "gcloud_log": gcloud_log,
        }

    def test_builds_and_submits_instrumentation_integration_compose_and_glide_compose(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            fx = self._setup_instrumentation_fixture(tmp_path, self.EXPECTED_APKS)

            res = _run(
                [str(fx["repo_dir"] / "scripts" / "run_instrumentation_tests.sh")],
                cwd=tmp_path,  # Run from outside repo_dir to verify REPO_ROOT cd.
                env_overrides={
                    "PATH": f"{fx['mock_bin']}:{os.environ.get('PATH', '')}",
                    "FTL_GCP_PROJECT": "glide-test-project",
                },
            )
            self.assertEqual(res.returncode, 0, res.stdout + "\n" + res.stderr)

            gradle_calls = [
                json.loads(line)
                for line in fx["gradle_log"].read_text(encoding="utf-8").splitlines()
            ]
            self.assertEqual(len(gradle_calls), 1)
            self.assertEqual(
                gradle_calls[0]["argv"],
                [
                    ":instrumentation:assembleDebug",
                    ":instrumentation:assembleDebugAndroidTest",
                    ":integration:compose:assembleDebugAndroidTest",
                    ":glide-compose:assembleAndroidDeviceTest",
                    "--parallel",
                ],
            )
            self.assertEqual(
                gradle_calls[0]["jvm_args"],
                "-Xmx2560M -XX:MaxMetaspaceSize=768M",
            )
            self.assertEqual(
                Path(gradle_calls[0]["cwd"]).resolve(),
                fx["repo_dir"].resolve(),
            )

            gcloud_calls = [
                json.loads(line)
                for line in fx["gcloud_log"].read_text(encoding="utf-8").splitlines()
            ]
            self.assertEqual(len(gcloud_calls), 3)

            expected_common = [
                "firebase",
                "test",
                "android",
                "run",
                "--type",
                "instrumentation",
                "--app",
                "instrumentation/build/outputs/apk/debug/instrumentation-debug.apk",
            ]
            expected_tail = [
                "--device",
                "model=Pixel2.arm,version=26,locale=en,orientation=portrait",
                "--device",
                "model=MediumPhone.arm,version=34,locale=en,orientation=portrait",
                "--project",
                "glide-test-project",
                "--no-auto-google-login",
            ]

            self.assertEqual(
                gcloud_calls[0]["argv"],
                expected_common
                + [
                    "--test",
                    "instrumentation/build/outputs/apk/androidTest/debug/instrumentation-debug-androidTest.apk",
                ]
                + expected_tail
                + ["--environment-variables", "glide_fail_on_missing_golden=true"],
            )
            self.assertEqual(
                gcloud_calls[1]["argv"],
                expected_common
                + [
                    "--test",
                    "integration/compose/build/outputs/apk/androidTest/debug/compose-debug-androidTest.apk",
                ]
                + expected_tail,
            )
            self.assertEqual(
                gcloud_calls[2]["argv"],
                expected_common
                + [
                    "--test",
                    "glide-compose/build/outputs/apk/androidTest/glide-compose-androidTest.apk",
                ]
                + expected_tail,
            )

    def test_fails_before_gcloud_when_glide_compose_apk_missing(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            partial_apks = [
                apk for apk in self.EXPECTED_APKS if "glide-compose" not in apk
            ]
            fx = self._setup_instrumentation_fixture(tmp_path, partial_apks)

            res = _run(
                [str(fx["repo_dir"] / "scripts" / "run_instrumentation_tests.sh")],
                cwd=fx["repo_dir"],
                env_overrides={
                    "PATH": f"{fx['mock_bin']}:{os.environ.get('PATH', '')}",
                },
            )
            self.assertNotEqual(res.returncode, 0)
            self.assertIn(
                "glide-compose/build/outputs/apk/androidTest/glide-compose-androidTest.apk",
                res.stderr,
            )
            self.assertFalse(fx["gcloud_log"].exists())

    def test_fails_cleanly_when_gcloud_not_in_path(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            fx = self._setup_instrumentation_fixture(tmp_path, self.EXPECTED_APKS)
            isolated_bin = tmp_path / "isolated_bin"
            isolated_bin.mkdir()
            for tool in ("bash", "env", "dirname", "pwd", "python3"):
                resolved = shutil.which(tool)
                self.assertIsNotNone(resolved, f"Required tool missing from PATH: {tool}")
                (isolated_bin / tool).symlink_to(resolved)

            res = _run(
                [str(fx["repo_dir"] / "scripts" / "run_instrumentation_tests.sh")],
                cwd=fx["repo_dir"],
                env_overrides={"PATH": str(isolated_bin)},
            )
            self.assertNotEqual(res.returncode, 0)
            self.assertIn("gcloud CLI not found in PATH", res.stderr)


if __name__ == "__main__":
    unittest.main()
