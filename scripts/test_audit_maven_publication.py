#!/usr/bin/env python3
"""Unit and integration tests for scripts/audit_maven_publication.py."""

import json
import os
import shutil
import subprocess
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path
from typing import Dict, List, Optional, Sequence, Tuple

REPO_ROOT = Path(__file__).resolve().parent.parent
AUDIT_SCRIPT = REPO_ROOT / "scripts" / "audit_maven_publication.py"
sys.dont_write_bytecode = True
sys.path.insert(0, str(REPO_ROOT / "scripts"))

import audit_maven_publication as amp  # noqa: E402


DUMMY_PGP_SIGNATURE = (
    "-----BEGIN PGP SIGNATURE-----\n"
    "Version: GnuPG v2\n"
    "\n"
    "iQEzBAABCAAdFiEE000000000000000000000000000FAmAAAAAACgkQ00000000\n"
    "=ABCD\n"
    "-----END PGP SIGNATURE-----\n"
)


def write_zip(path: Path, entries: Dict[str, bytes]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(path, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        for name, content in entries.items():
            zf.writestr(name, content)


def make_pom_xml(
    group: str,
    artifact_id: str,
    version: str,
    packaging: str = "jar",
    licenses: Sequence[str] = amp.REQUIRED_LICENSES,
    include_developers: bool = True,
    include_scm: bool = True,
) -> str:
    lic_blocks = "\n".join(
        f"    <license><name>{lic}</name><url>https://example.com</url></license>"
        for lic in licenses
    )
    dev_block = (
        "  <developers>\n"
        "    <developer><id>dev</id><name>Glide Team</name><email>glide@example.com</email></developer>\n"
        "  </developers>\n"
        if include_developers
        else ""
    )
    scm_block = (
        "  <scm>\n"
        "    <connection>scm:git@github.com:bumptech/glide.git</connection>\n"
        "    <developerConnection>scm:git@github.com:bumptech/glide.git</developerConnection>\n"
        "    <url>https://github.com/bumptech/glide</url>\n"
        "  </scm>\n"
        if include_scm
        else ""
    )
    pkg_line = f"  <packaging>{packaging}</packaging>\n" if packaging != "jar" else ""
    return (
        '<?xml version="1.0" encoding="UTF-8"?>\n'
        '<project xmlns="http://maven.apache.org/POM/4.0.0">\n'
        "  <modelVersion>4.0.0</modelVersion>\n"
        f"  <groupId>{group}</groupId>\n"
        f"  <artifactId>{artifact_id}</artifactId>\n"
        f"  <version>{version}</version>\n"
        f"{pkg_line}"
        f"  <licenses>\n{lic_blocks}\n  </licenses>\n"
        f"{dev_block}"
        f"{scm_block}"
        "</project>\n"
    )


def make_module_json(
    group: str,
    spec: amp.CoordinateSpec,
    include_apple: bool,
) -> Dict:
    if spec.kind == "kmp-root":
        variant_names = list(amp.KMP_COMMON_AND_LINUX_VARIANTS)
        if include_apple:
            variant_names.extend(amp.KMP_APPLE_VARIANTS)
        variants = []
        for vname in variant_names:
            entry: Dict = {"name": vname}
            suffix = amp.KMP_VARIANT_TARGET_SUFFIX.get(vname)
            if suffix is not None:
                entry["available-at"] = {
                    "url": f"../../{spec.artifact_id}-{suffix}/{spec.version}/{spec.artifact_id}-{suffix}-{spec.version}.module",
                    "group": group,
                    "module": f"{spec.artifact_id}-{suffix}",
                    "version": spec.version,
                }
            variants.append(entry)
    else:
        variants = [
            {"name": "apiElements"},
            {"name": "runtimeElements"},
        ]
    return {
        "formatVersion": "1.1",
        "component": {
            "group": group,
            "module": spec.expected_component_module,
            "version": spec.version,
        },
        "variants": variants,
    }


def build_valid_repo_fixture(
    repo_dir: Path,
    include_apple: bool = True,
    with_signatures: bool = False,
) -> Tuple[str, str, List[amp.CoordinateSpec]]:
    root_props = amp.parse_gradle_properties(REPO_ROOT / "gradle.properties")
    group = root_props["GROUP"]
    default_version = root_props["VERSION_NAME"]
    specs = amp.discover_expected_coordinates(REPO_ROOT, default_version)
    group_dir = repo_dir.joinpath(*group.split("."))

    for spec in specs:
        if spec.is_apple and not include_apple:
            continue
        ver_dir = group_dir / spec.artifact_id / spec.version
        ver_dir.mkdir(parents=True, exist_ok=True)
        prefix = f"{spec.artifact_id}-{spec.version}"

        packaging = {"aar": "aar", "klib": "klib", "jar": "jar", "kmp-root": "jar"}[
            spec.kind
        ]
        (ver_dir / f"{prefix}.pom").write_text(
            make_pom_xml(group, spec.artifact_id, spec.version, packaging=packaging),
            encoding="utf-8",
        )
        (ver_dir / f"{prefix}.module").write_text(
            json.dumps(make_module_json(group, spec, include_apple=include_apple), indent=2),
            encoding="utf-8",
        )
        write_zip(
            ver_dir / f"{prefix}-sources.jar",
            {
                "META-INF/MANIFEST.MF": b"Manifest-Version: 1.0\n",
                "com/bumptech/glide/Sample.kt": b"package com.bumptech.glide\nclass Sample\n",
            },
        )
        write_zip(
            ver_dir / f"{prefix}-javadoc.jar",
            {
                "META-INF/MANIFEST.MF": b"Manifest-Version: 1.0\n",
                "index.html": b"<html><body>Docs</body></html>",
            },
        )

        if spec.kind == "aar":
            write_zip(
                ver_dir / f"{prefix}.aar",
                {
                    "AndroidManifest.xml": b'<manifest package="com.bumptech.glide"/>',
                    "classes.jar": b"PK\x03\x04dummy-classes-bytes",
                    "R.txt": b"",
                },
            )
        elif spec.kind == "jar":
            write_zip(
                ver_dir / f"{prefix}.jar",
                {
                    "META-INF/MANIFEST.MF": b"Manifest-Version: 1.0\n",
                    "com/bumptech/glide/Sample.class": b"\xca\xfe\xba\xbe",
                },
            )
        elif spec.kind == "klib":
            write_zip(
                ver_dir / f"{prefix}.klib",
                {
                    "default/manifest": b"unique_name=com.bumptech.glide\n",
                    "default/ir/types.knb": b"\x00\x01\x02",
                },
            )
            if spec.is_apple:
                write_zip(
                    ver_dir / f"{prefix}-metadata.jar",
                    {"META-INF/MANIFEST.MF": b"Manifest-Version: 1.0\n"},
                )
        elif spec.kind == "kmp-root":
            write_zip(
                ver_dir / f"{prefix}.jar",
                {
                    "META-INF/MANIFEST.MF": b"Manifest-Version: 1.0\n",
                    "META-INF/kotlin-project-structure-metadata.json": b'{"formatVersion":"0.3.3"}',
                    "commonMain/default/manifest": b"unique_name=commonMain\n",
                },
            )
            (ver_dir / f"{prefix}-kotlin-tooling-metadata.json").write_text(
                json.dumps({"schemaVersion": "1.1.0"}),
                encoding="utf-8",
            )

        if with_signatures:
            for f in list(ver_dir.iterdir()):
                if f.is_file() and not f.name.endswith(".asc"):
                    (ver_dir / f"{f.name}.asc").write_text(
                        DUMMY_PGP_SIGNATURE, encoding="utf-8"
                    )

    return group, default_version, specs


def run_audit(
    args: List[str], env_overrides: Optional[Dict[str, str]] = None
) -> subprocess.CompletedProcess:
    env = os.environ.copy()
    env.pop("GITHUB_ACTIONS", None)
    env.pop("GITHUB_STEP_SUMMARY", None)
    if env_overrides:
        env.update(env_overrides)
    return subprocess.run(
        [sys.executable, str(AUDIT_SCRIPT)] + args,
        cwd=str(REPO_ROOT),
        env=env,
        capture_output=True,
        text=True,
        check=False,
    )


class AuditMavenPublicationTests(unittest.TestCase):
    def test_happy_path_linux_subset_passes_without_apple_and_fails_with_expect_apple(
        self,
    ) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            repo_dir = Path(tmp) / "m2"
            specs = build_valid_repo_fixture(repo_dir, include_apple=False, with_signatures=False)[2]
            non_apple_count = sum(1 for s in specs if not s.is_apple)
            apple_count = sum(1 for s in specs if s.is_apple)

            res_linux = run_audit(["--repo-dir", str(repo_dir), "--no-expect-apple"])
            self.assertEqual(res_linux.returncode, 0, res_linux.stdout + "\n" + res_linux.stderr)
            self.assertIn("- **Result:** `PASS`", res_linux.stdout)
            self.assertIn(
                f"`{non_apple_count}` audited (`{non_apple_count}` passed, `0` failed, `{apple_count}` optional Apple absent)",
                res_linux.stdout,
            )

            res_apple = run_audit(["--repo-dir", str(repo_dir), "--expect-apple"])
            self.assertNotEqual(res_apple.returncode, 0)
            self.assertIn("Missing expected published coordinate directory", res_apple.stderr)
            self.assertIn("iosArm64ApiElements-published", res_apple.stderr)

    def test_happy_path_full_apple_and_signatures_and_step_summary(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            repo_dir = tmp_path / "m2"
            summary_file = tmp_path / "summary.md"
            specs = build_valid_repo_fixture(repo_dir, include_apple=True, with_signatures=True)[2]
            total_count = len(specs)

            res = run_audit(
                ["--repo-dir", str(repo_dir), "--expect-apple", "--require-signatures"],
                env_overrides={"GITHUB_STEP_SUMMARY": str(summary_file)},
            )
            self.assertEqual(res.returncode, 0, res.stdout + "\n" + res.stderr)
            self.assertIn(
                f"`{total_count}` audited (`{total_count}` passed, `0` failed, `0` optional Apple absent)",
                res.stdout,
            )
            self.assertTrue(summary_file.is_file())
            summary_text = summary_file.read_text(encoding="utf-8")
            self.assertIn("## Maven Publication Artifact Audit", summary_text)
            self.assertIn("| `glide-core` |", summary_text)

    def test_missing_expected_coordinate_fails(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            repo_dir = Path(tmp) / "m2"
            group, _, _ = build_valid_repo_fixture(repo_dir, include_apple=False)
            shutil.rmtree(repo_dir.joinpath(*group.split(".")) / "glide-ktor")

            res = run_audit(["--repo-dir", str(repo_dir), "--no-expect-apple"])
            self.assertNotEqual(res.returncode, 0)
            self.assertIn("Missing expected published coordinate directory: com.github.bumptech.glide:glide-ktor:", res.stderr)

    def test_missing_license_in_pom_fails(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            repo_dir = Path(tmp) / "m2"
            group, ver, _ = build_valid_repo_fixture(repo_dir, include_apple=False)
            pom = repo_dir.joinpath(*group.split(".")) / "glide" / ver / f"glide-{ver}.pom"
            pom.write_text(
                make_pom_xml(
                    group,
                    "glide",
                    ver,
                    packaging="aar",
                    licenses=("Apache License, Version 2.0",),
                ),
                encoding="utf-8",
            )

            res = run_audit(["--repo-dir", str(repo_dir), "--no-expect-apple"])
            self.assertNotEqual(res.returncode, 0)
            self.assertIn("missing required license 'Simplified BSD License'", res.stderr)

    def test_missing_developers_and_scm_in_pom_fails(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            repo_dir = Path(tmp) / "m2"
            group, ver, _ = build_valid_repo_fixture(repo_dir, include_apple=False)
            pom_dev = repo_dir.joinpath(*group.split(".")) / "annotations" / ver / f"annotations-{ver}.pom"
            pom_dev.write_text(
                make_pom_xml(group, "annotations", ver, include_developers=False),
                encoding="utf-8",
            )
            pom_scm = repo_dir.joinpath(*group.split(".")) / "compiler" / ver / f"compiler-{ver}.pom"
            pom_scm.write_text(
                make_pom_xml(group, "compiler", ver, include_scm=False),
                encoding="utf-8",
            )

            res = run_audit(["--repo-dir", str(repo_dir), "--no-expect-apple"])
            self.assertNotEqual(res.returncode, 0)
            self.assertIn("missing non-empty <developers>", res.stderr)
            self.assertIn("missing required non-empty <scm>", res.stderr)

    def test_missing_kmp_target_variant_in_module_fails(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            repo_dir = Path(tmp) / "m2"
            group, ver, _ = build_valid_repo_fixture(repo_dir, include_apple=True)
            mod_path = (
                repo_dir.joinpath(*group.split("."))
                / "glide-compose"
                / ver
                / f"glide-compose-{ver}.module"
            )
            data = json.loads(mod_path.read_text(encoding="utf-8"))
            data["variants"] = [
                v for v in data["variants"] if v["name"] != "wasmJsApiElements-published"
            ]
            mod_path.write_text(json.dumps(data), encoding="utf-8")

            res = run_audit(["--repo-dir", str(repo_dir), "--expect-apple"])
            self.assertNotEqual(res.returncode, 0)
            self.assertIn("missing required KMP variant 'wasmJsApiElements-published'", res.stderr)

    def test_empty_or_corrupt_sources_and_javadoc_jars_fail(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            repo_dir = Path(tmp) / "m2"
            group, ver, _ = build_valid_repo_fixture(repo_dir, include_apple=False)
            gdir = repo_dir.joinpath(*group.split("."))

            # Empty (META-INF only) sources jar
            write_zip(
                gdir / "glide" / ver / f"glide-{ver}-sources.jar",
                {"META-INF/MANIFEST.MF": b"Manifest-Version: 1.0\n"},
            )
            # Corrupt javadoc jar
            (gdir / "mocks" / ver / f"mocks-{ver}-javadoc.jar").write_bytes(b"not-a-zip")

            res = run_audit(["--repo-dir", str(repo_dir), "--no-expect-apple"])
            self.assertNotEqual(res.returncode, 0)
            self.assertIn(f"glide:{ver} sources jar", res.stderr)
            self.assertIn("no non-META-INF content entries", res.stderr)
            self.assertIn(f"mocks:{ver} javadoc jar", res.stderr)
            self.assertIn("not a valid ZIP archive", res.stderr)

    def test_corrupt_or_incomplete_primary_aar_jar_klib_fail(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            repo_dir = Path(tmp) / "m2"
            group, ver, _ = build_valid_repo_fixture(repo_dir, include_apple=False)
            gdir = repo_dir.joinpath(*group.split("."))

            # AAR missing classes.jar
            write_zip(
                gdir / "gifdecoder" / ver / f"gifdecoder-{ver}.aar",
                {"AndroidManifest.xml": b"<manifest/>"},
            )
            # Empty 0-byte JAR
            (gdir / "ksp" / ver / f"ksp-{ver}.jar").write_bytes(b"")
            # KLIB missing default/manifest
            write_zip(
                gdir / "glide-core-wasm-js" / ver / f"glide-core-wasm-js-{ver}.klib",
                {"default/ir/types.knb": b"\x01\x02"},
            )

            res = run_audit(["--repo-dir", str(repo_dir), "--no-expect-apple"])
            self.assertNotEqual(res.returncode, 0)
            self.assertIn("missing required archive entry 'classes.jar'", res.stderr)
            self.assertIn(f"ksp:{ver} primary artifact (ksp-{ver}.jar) is missing or empty", res.stderr)
            self.assertIn("missing required archive entry 'default/manifest'", res.stderr)

    def test_missing_or_empty_signatures_under_require_signatures_fail(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            repo_dir = Path(tmp) / "m2"
            group, ver, _ = build_valid_repo_fixture(
                repo_dir, include_apple=True, with_signatures=True
            )
            gdir = repo_dir.joinpath(*group.split("."))

            # Delete one .asc signature
            (gdir / "glide-core" / ver / f"glide-core-{ver}.pom.asc").unlink()
            # Truncate another .asc signature to 0 bytes
            (gdir / "annotations" / ver / f"annotations-{ver}.jar.asc").write_text("", encoding="utf-8")
            # Put invalid non-PGP content in another .asc
            (gdir / "glide-ktor" / ver / f"glide-ktor-{ver}.module.asc").write_text(
                "not a pgp sig", encoding="utf-8"
            )

            res = run_audit(
                ["--repo-dir", str(repo_dir), "--expect-apple", "--require-signatures"]
            )
            self.assertNotEqual(res.returncode, 0)
            self.assertIn(f"missing or empty PGP signature glide-core-{ver}.pom.asc", res.stderr)
            self.assertIn(f"missing or empty PGP signature annotations-{ver}.jar.asc", res.stderr)
            self.assertIn(f"invalid PGP signature format in glide-ktor-{ver}.module.asc", res.stderr)

    def test_forbidden_artifacts_rejected(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            repo_dir = Path(tmp) / "m2"
            group, ver, _ = build_valid_repo_fixture(repo_dir, include_apple=False)
            gdir = repo_dir.joinpath(*group.split("."))
            for forbidden in ("glide-full", "glide-parity-tests", "kmp-gallery"):
                (gdir / forbidden / ver).mkdir(parents=True, exist_ok=True)

            res = run_audit(
                ["--repo-dir", str(repo_dir), "--no-expect-apple"],
                env_overrides={"GITHUB_ACTIONS": "true"},
            )
            self.assertNotEqual(res.returncode, 0)
            combined = res.stdout + "\n" + res.stderr
            for forbidden in ("glide-full", "glide-parity-tests", "kmp-gallery"):
                self.assertIn(f"Forbidden or unexpected artifact directory present under {gdir}: {forbidden}", combined)
            self.assertIn("::error::", combined)


if __name__ == "__main__":
    unittest.main()
