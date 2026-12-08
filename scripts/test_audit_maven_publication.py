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


def write_zip(path: Path, entries: Dict[str, Optional[bytes]]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(path, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        for name, content in entries.items():
            if content is None:
                zf.writestr(zipfile.ZipInfo(name), b"")
            else:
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
    prefix = f"{spec.artifact_id}-{spec.version}"
    if spec.kind == "kmp-root":
        variant_names = list(amp.KMP_COMMON_AND_LINUX_VARIANTS)
        if include_apple:
            variant_names.extend(amp.KMP_APPLE_VARIANTS)
        suffix_map = dict(amp.KMP_VARIANT_TARGET_SUFFIX)
        if spec.has_compose_resources:
            variant_names.append(amp.KMP_TARGET_RESOURCE_VARIANTS["wasm-js"])
            if include_apple:
                variant_names.extend(
                    amp.KMP_TARGET_RESOURCE_VARIANTS[s]
                    for s in ("iosarm64", "iossimulatorarm64", "macosarm64")
                )
            suffix_map.update(amp.KMP_RESOURCE_VARIANT_TARGET_SUFFIX)
        variants = []
        for vname in variant_names:
            entry: Dict = {"name": vname}
            suffix = suffix_map.get(vname)
            if suffix is not None:
                entry["available-at"] = {
                    "url": f"../../{spec.artifact_id}-{suffix}/{spec.version}/{spec.artifact_id}-{suffix}-{spec.version}.module",
                    "group": group,
                    "module": f"{spec.artifact_id}-{suffix}",
                    "version": spec.version,
                }
            elif vname == "metadataApiElements":
                entry["files"] = [{"name": f"{spec.artifact_id}-metadata.jar", "url": f"{prefix}.jar"}]
            elif vname == "metadataSourcesElements":
                entry["files"] = [{"name": f"{spec.artifact_id}-kotlin-sources.jar", "url": f"{prefix}-sources.jar"}]
            variants.append(entry)
    elif spec.target_suffix is not None:
        variant_names = list(amp.KMP_TARGET_REQUIRED_VARIANTS[spec.target_suffix])
        if (
            spec.has_compose_resources
            and spec.target_suffix in amp.KMP_TARGET_RESOURCE_VARIANTS
        ):
            variant_names.append(amp.KMP_TARGET_RESOURCE_VARIANTS[spec.target_suffix])
        primary_ext = {"aar": "aar", "jar": "jar", "klib": "klib"}[spec.kind]
        variants = []
        for vname in variant_names:
            if vname.endswith("SourcesElements-published"):
                file_url = f"{prefix}-sources.jar"
            elif vname.endswith("MetadataElements-published"):
                file_url = f"{prefix}-metadata.jar"
            elif vname.endswith("ResourcesElements-published"):
                file_url = f"{prefix}-kotlin_resources.kotlin_resources.zip"
            else:
                file_url = f"{prefix}.{primary_ext}"
            variants.append({"name": vname, "files": [{"name": file_url, "url": file_url}]})
    else:
        primary_ext = {"aar": "aar", "jar": "jar"}[spec.kind]
        variants = [
            {"name": "apiElements", "files": [{"name": f"{prefix}.{primary_ext}", "url": f"{prefix}.{primary_ext}"}]},
            {"name": "runtimeElements", "files": [{"name": f"{prefix}.{primary_ext}", "url": f"{prefix}.{primary_ext}"}]},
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
            aar_entries: Dict[str, Optional[bytes]] = {
                "AndroidManifest.xml": b'<manifest package="com.bumptech.glide"/>',
                "classes.jar": b"PK\x03\x04dummy-classes-bytes",
                "R.txt": b"",
            }
            if spec.has_consumer_keep_rules:
                aar_entries["proguard.txt"] = b"-keep class com.bumptech.glide.compose.GlidePainter\n"
            write_zip(ver_dir / f"{prefix}.aar", aar_entries)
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
            if (
                spec.has_compose_resources
                and spec.target_suffix in amp.KMP_TARGET_RESOURCE_VARIANTS
            ):
                write_zip(
                    ver_dir / f"{prefix}-kotlin_resources.kotlin_resources.zip",
                    {
                        "composeResources/": None,
                        "composeResources/glide_parent.glide_compose_resources.generated.resources/": None,
                    },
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
    def test_discovers_all_23_publishable_modules_and_47_coordinates(self) -> None:
        root_props = amp.parse_gradle_properties(REPO_ROOT / "gradle.properties")
        specs = amp.discover_expected_coordinates(REPO_ROOT, root_props["VERSION_NAME"])
        discovered_modules = sorted({s.module_path for s in specs})
        self.assertEqual(len(discovered_modules), 23, discovered_modules)
        self.assertEqual(len(specs), 47, [s.artifact_id for s in specs])
        self.assertEqual(sum(1 for s in specs if not s.is_apple), 35)
        self.assertEqual(sum(1 for s in specs if s.is_apple), 12)

        self.assertIn(":glide-compose", discovered_modules)
        self.assertIn(":glide-compose-resources", discovered_modules)
        for mod in discovered_modules:
            self.assertFalse(mod.startswith(":samples:"), f"Forbidden sample module discovered: {mod}")

        by_id = {s.artifact_id: s for s in specs}
        self.assertEqual(by_id["glide"].module_path, ":library")
        self.assertEqual(by_id["glide"].kind, "aar")
        self.assertTrue(by_id["glide"].has_consumer_keep_rules)
        self.assertTrue(by_id["glide-core-android"].has_consumer_keep_rules)
        self.assertFalse(by_id["gifdecoder"].has_consumer_keep_rules)
        self.assertFalse(by_id["compose"].has_consumer_keep_rules)
        for prefix, expect_resources, expect_keep_rules in (
            ("glide-compose", False, True),
            ("glide-compose-resources", True, False),
        ):
            self.assertEqual(by_id[prefix].kind, "kmp-root")
            self.assertEqual(by_id[prefix].has_compose_resources, expect_resources)
            self.assertEqual(by_id[f"{prefix}-android"].kind, "aar")
            self.assertEqual(by_id[f"{prefix}-android"].has_consumer_keep_rules, expect_keep_rules)
            self.assertEqual(by_id[f"{prefix}-jvm"].kind, "jar")
            self.assertEqual(by_id[f"{prefix}-wasm-js"].kind, "klib")
            self.assertFalse(by_id[f"{prefix}-wasm-js"].is_apple)
            for apple_suffix in ("iosarm64", "iossimulatorarm64", "macosarm64"):
                apple_id = f"{prefix}-{apple_suffix}"
                self.assertEqual(by_id[apple_id].kind, "klib")
                self.assertTrue(by_id[apple_id].is_apple)
                self.assertEqual(by_id[apple_id].has_compose_resources, expect_resources)

    def test_happy_path_linux_subset_passes_without_apple_and_fails_with_expect_apple(
        self,
    ) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            repo_dir = Path(tmp) / "m2"
            specs = build_valid_repo_fixture(repo_dir, include_apple=False, with_signatures=False)[2]
            non_apple_count = sum(1 for s in specs if not s.is_apple)
            apple_count = sum(1 for s in specs if s.is_apple)
            self.assertEqual(non_apple_count, 35)
            self.assertEqual(apple_count, 12)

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
            self.assertEqual(total_count, 47)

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
            for coord in (
                "glide-core",
                "glide-ktor",
                "glide-compose",
                "glide-compose-android",
                "glide-compose-jvm",
                "glide-compose-wasm-js",
                "glide-compose-iosarm64",
                "glide-compose-iossimulatorarm64",
                "glide-compose-macosarm64",
                "glide-compose-resources",
                "glide-compose-resources-android",
                "glide-compose-resources-jvm",
                "glide-compose-resources-wasm-js",
                "glide-compose-resources-iosarm64",
                "glide-compose-resources-iossimulatorarm64",
                "glide-compose-resources-macosarm64",
            ):
                self.assertIn(f"| `{coord}` |", summary_text)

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

    def test_glide_compose_resources_variants_and_zip_validation(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            repo_dir = Path(tmp) / "m2"
            group, ver, _ = build_valid_repo_fixture(
                repo_dir, include_apple=True, with_signatures=True
            )
            gdir = repo_dir.joinpath(*group.split("."))

            # Drop Apple + wasmJs resource variants from root .module and delete wasmJs resources zip + sig
            root_mod = gdir / "glide-compose-resources" / ver / f"glide-compose-resources-{ver}.module"
            root_data = json.loads(root_mod.read_text(encoding="utf-8"))
            root_data["variants"] = [
                v
                for v in root_data["variants"]
                if v["name"]
                not in ("wasmJsResourcesElements-published", "iosArm64ResourcesElements-published")
            ]
            root_mod.write_text(json.dumps(root_data), encoding="utf-8")

            wasm_res_zip = (
                gdir
                / "glide-compose-resources-wasm-js"
                / ver
                / f"glide-compose-resources-wasm-js-{ver}-kotlin_resources.kotlin_resources.zip"
            )
            wasm_res_zip.unlink()
            (
                gdir
                / "glide-compose-resources-wasm-js"
                / ver
                / f"glide-compose-resources-wasm-js-{ver}-kotlin_resources.kotlin_resources.zip.asc"
            ).unlink()

            # Corrupt macosarm64 resources zip (missing composeResources/ entry)
            macos_res_zip = (
                gdir
                / "glide-compose-resources-macosarm64"
                / ver
                / f"glide-compose-resources-macosarm64-{ver}-kotlin_resources.kotlin_resources.zip"
            )
            write_zip(macos_res_zip, {"unexpected.txt": b"nope"})

            res = run_audit(
                ["--repo-dir", str(repo_dir), "--expect-apple", "--require-signatures"]
            )
            self.assertNotEqual(res.returncode, 0)
            self.assertIn("missing required KMP variant 'wasmJsResourcesElements-published'", res.stderr)
            self.assertIn("missing required KMP variant 'iosArm64ResourcesElements-published'", res.stderr)
            self.assertIn(
                f"glide-compose-resources-wasm-js-{ver}-kotlin_resources.kotlin_resources.zip) is missing or empty",
                res.stderr,
            )
            self.assertIn(
                f"missing or empty PGP signature glide-compose-resources-wasm-js-{ver}-kotlin_resources.kotlin_resources.zip.asc",
                res.stderr,
            )
            self.assertIn("missing required archive entry prefix 'composeResources/'", res.stderr)

    def test_glide_compose_proguard_apple_metadata_and_module_files(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            repo_dir = Path(tmp) / "m2"
            group, ver, _ = build_valid_repo_fixture(
                repo_dir, include_apple=True, with_signatures=False
            )
            gdir = repo_dir.joinpath(*group.split("."))

            # Remove proguard.txt from glide-compose-android AAR
            write_zip(
                gdir / "glide-compose-android" / ver / f"glide-compose-android-{ver}.aar",
                {
                    "AndroidManifest.xml": b"<manifest/>",
                    "classes.jar": b"PK\x03\x04dummy",
                },
            )
            # Delete Apple -metadata.jar from glide-compose-iosarm64
            (
                gdir
                / "glide-compose-iosarm64"
                / ver
                / f"glide-compose-iosarm64-{ver}-metadata.jar"
            ).unlink()
            # Drop target variant in glide-compose-jvm .module and break files size
            jvm_mod = gdir / "glide-compose-jvm" / ver / f"glide-compose-jvm-{ver}.module"
            jvm_data = json.loads(jvm_mod.read_text(encoding="utf-8"))
            jvm_data["variants"] = [
                v for v in jvm_data["variants"] if v["name"] != "jvmRuntimeElements-published"
            ]
            jvm_data["variants"][0]["files"][0]["size"] = 999999999
            jvm_mod.write_text(json.dumps(jvm_data), encoding="utf-8")

            res = run_audit(["--repo-dir", str(repo_dir), "--expect-apple"])
            self.assertNotEqual(res.returncode, 0)
            self.assertIn("missing required archive entry 'proguard.txt'", res.stderr)
            self.assertIn(
                f"glide-compose-iosarm64:{ver} Apple metadata jar (glide-compose-iosarm64-{ver}-metadata.jar) is missing or empty",
                res.stderr,
            )
            self.assertIn("missing required KMP target variant 'jvmRuntimeElements-published'", res.stderr)
            self.assertIn("does not match metadata size 999999999", res.stderr)

    def test_library_aar_missing_empty_and_whitespace_proguard_txt_fail(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            repo_dir = Path(tmp) / "m2"
            group, ver, _ = build_valid_repo_fixture(repo_dir, include_apple=False)
            gdir = repo_dir.joinpath(*group.split("."))
            glide_aar = gdir / "glide" / ver / f"glide-{ver}.aar"

            # 1. Missing proguard.txt in :library (glide) AAR must fail
            write_zip(
                glide_aar,
                {
                    "AndroidManifest.xml": b'<manifest package="com.bumptech.glide"/>',
                    "classes.jar": b"PK\x03\x04dummy",
                },
            )
            res_missing = run_audit(["--repo-dir", str(repo_dir), "--no-expect-apple"])
            self.assertNotEqual(res_missing.returncode, 0)
            self.assertIn(f"glide:{ver} primary artifact (glide-{ver}.aar)", res_missing.stderr)
            self.assertIn("missing required archive entry 'proguard.txt'", res_missing.stderr)

            # 2. 0-byte proguard.txt in :library AAR must fail
            write_zip(
                glide_aar,
                {
                    "AndroidManifest.xml": b'<manifest package="com.bumptech.glide"/>',
                    "classes.jar": b"PK\x03\x04dummy",
                    "proguard.txt": b"",
                },
            )
            res_empty = run_audit(["--repo-dir", str(repo_dir), "--no-expect-apple"])
            self.assertNotEqual(res_empty.returncode, 0)
            self.assertIn("entry 'proguard.txt' is empty (0 bytes)", res_empty.stderr)

            # 3. Whitespace-only proguard.txt in :library AAR must fail
            write_zip(
                glide_aar,
                {
                    "AndroidManifest.xml": b'<manifest package="com.bumptech.glide"/>',
                    "classes.jar": b"PK\x03\x04dummy",
                    "proguard.txt": b"   \n\t\n",
                },
            )
            res_blank = run_audit(["--repo-dir", str(repo_dir), "--no-expect-apple"])
            self.assertNotEqual(res_blank.returncode, 0)
            self.assertIn("entry 'proguard.txt' contains only whitespace", res_blank.stderr)

    def test_agp_consumer_proguard_discovery_variants(self) -> None:
        positive_cases = [
            (
                "single-arg",
                'android {\n  defaultConfig {\n    consumerProguardFiles("proguard-rules.txt")\n  }\n}\n',
            ),
            (
                "multi-arg",
                'android {\n  defaultConfig {\n    consumerProguardFiles("rules-a.pro", "rules-b.pro")\n  }\n}\n',
            ),
            (
                "multiline-nested",
                "android {\n  defaultConfig {\n    consumerProguardFiles(\n"
                '      file("rules (1).pro"),\n      // commented out\n      "rules-2.pro",\n    )\n  }\n}\n',
            ),
            (
                "singular-call",
                'android {\n  defaultConfig {\n    consumerProguardFile(file("consumer.pro"))\n  }\n}\n',
            ),
            (
                "release-build-type",
                'android {\n  buildTypes {\n    release {\n      consumerProguardFiles("release-rules.pro")\n    }\n  }\n}\n',
            ),
            (
                "setter-call",
                'android {\n  defaultConfig {\n    setConsumerProguardFiles(listOf("proguard-rules.txt"))\n  }\n}\n',
            ),
            (
                "list-add",
                'android {\n  defaultConfig {\n    consumerProguardFiles.add(file("proguard-rules.txt"))\n  }\n}\n',
            ),
            (
                "plus-assign",
                'android {\n  defaultConfig {\n    consumerProguardFiles += file("proguard-rules.txt")\n  }\n}\n',
            ),
        ]
        negative_cases = [
            ("none", 'android {\n  namespace = "com.example.none"\n}\n'),
            (
                "line-commented",
                'android {\n  defaultConfig {\n    // consumerProguardFiles("proguard-rules.txt")\n  }\n}\n',
            ),
            (
                "block-commented",
                'android {\n  defaultConfig {\n    /* consumerProguardFile("proguard-rules.txt") */\n  }\n}\n',
            ),
            (
                "empty-args",
                "android {\n  defaultConfig {\n    consumerProguardFiles(   )\n  }\n}\n",
            ),
            (
                "empty-list",
                "android {\n  defaultConfig {\n    setConsumerProguardFiles(emptyList())\n  }\n}\n",
            ),
            (
                "quoted-string-only",
                'val note = "consumerProguardFiles(\\"fake.pro\\")"\nandroid { namespace = "com.example" }\n',
            ),
            (
                "commented-arg-inside-call",
                'android {\n  defaultConfig {\n    consumerProguardFiles(\n      // "rules.pro"\n    )\n  }\n}\n',
            ),
        ]

        with tempfile.TemporaryDirectory() as tmp:
            fake_repo = Path(tmp)
            for idx, (label, snippet) in enumerate(positive_cases):
                mod_dir = fake_repo / f"pos-{idx}"
                mod_dir.mkdir(parents=True)
                (mod_dir / "build.gradle.kts").write_text(
                    'plugins {\n  id("glide.android.library")\n  id("glide.maven.publish")\n}\n'
                    + snippet,
                    encoding="utf-8",
                )
                (mod_dir / "gradle.properties").write_text(
                    f"POM_ARTIFACT_ID=pos-{idx}\n", encoding="utf-8"
                )
            for idx, (label, snippet) in enumerate(negative_cases):
                mod_dir = fake_repo / f"neg-{idx}"
                mod_dir.mkdir(parents=True)
                (mod_dir / "build.gradle.kts").write_text(
                    'plugins {\n  id("com.android.library")\n  id("glide.maven.publish")\n}\n'
                    + snippet,
                    encoding="utf-8",
                )
                (mod_dir / "gradle.properties").write_text(
                    f"POM_ARTIFACT_ID=neg-{idx}\n", encoding="utf-8"
                )

            kmp_true_dir = fake_repo / "kmp-true"
            kmp_true_dir.mkdir(parents=True)
            (kmp_true_dir / "build.gradle.kts").write_text(
                'plugins {\n  id("glide.kmp.library")\n  id("glide.maven.publish")\n}\n'
                "kotlin {\n  android {\n    optimization {\n"
                "      consumerKeepRules {\n        files.add(file(\"r.pro\"))\n        publish = true\n      }\n"
                "    }\n  }\n}\n",
                encoding="utf-8",
            )
            (kmp_true_dir / "gradle.properties").write_text(
                "POM_ARTIFACT_ID=kmp-true\n", encoding="utf-8"
            )

            kmp_false_dir = fake_repo / "kmp-false"
            kmp_false_dir.mkdir(parents=True)
            (kmp_false_dir / "build.gradle.kts").write_text(
                'plugins {\n  id("glide.kmp.library")\n  id("glide.maven.publish")\n}\n'
                "kotlin {\n  android {\n    optimization {\n"
                "      consumerKeepRules.publish = false\n"
                '      consumerKeepRules.files.add(file("r.pro"))\n'
                "    }\n  }\n}\n",
                encoding="utf-8",
            )
            (kmp_false_dir / "gradle.properties").write_text(
                "POM_ARTIFACT_ID=kmp-false\n", encoding="utf-8"
            )

            specs = amp.discover_expected_coordinates(fake_repo, "5.0.10")
            by_id = {s.artifact_id: s for s in specs}

            for idx, (label, _) in enumerate(positive_cases):
                self.assertTrue(
                    by_id[f"pos-{idx}"].has_consumer_keep_rules,
                    f"Expected has_consumer_keep_rules=True for {label}",
                )
            for idx, (label, _) in enumerate(negative_cases):
                self.assertFalse(
                    by_id[f"neg-{idx}"].has_consumer_keep_rules,
                    f"Expected has_consumer_keep_rules=False for {label}",
                )
            self.assertTrue(by_id["kmp-true-android"].has_consumer_keep_rules)
            self.assertFalse(by_id["kmp-true-jvm"].has_consumer_keep_rules)
            self.assertFalse(by_id["kmp-false-android"].has_consumer_keep_rules)

    def test_forbidden_kmp_dependencies_rejected(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            repo_dir = Path(tmp) / "m2"
            group, ver, _ = build_valid_repo_fixture(repo_dir, include_apple=False)
            gdir = repo_dir.joinpath(*group.split("."))

            compose_pom = gdir / "glide-compose" / ver / f"glide-compose-{ver}.pom"
            pom_xml = make_pom_xml(group, "glide-compose", ver).replace(
                "</project>",
                "  <dependencies><dependency><groupId>com.github.bumptech.glide</groupId>"
                f"<artifactId>glide</artifactId><version>{ver}</version></dependency></dependencies>\n</project>",
            )
            compose_pom.write_text(pom_xml, encoding="utf-8")

            res_mod = (
                gdir
                / "glide-compose-resources-wasm-js"
                / ver
                / f"glide-compose-resources-wasm-js-{ver}.module"
            )
            mod_data = json.loads(res_mod.read_text(encoding="utf-8"))
            mod_data["variants"][0]["dependencies"] = [
                {
                    "group": "org.jetbrains.androidx.lifecycle",
                    "module": "lifecycle-runtime",
                    "version": {"requires": "2.8.0"},
                }
            ]
            res_mod.write_text(json.dumps(mod_data), encoding="utf-8")

            res = run_audit(["--repo-dir", str(repo_dir), "--no-expect-apple"])
            self.assertNotEqual(res.returncode, 0)
            self.assertIn(
                "declares forbidden KMP dependency com.github.bumptech.glide:glide",
                res.stderr,
            )
            self.assertIn(
                "declares forbidden KMP dependency org.jetbrains.androidx.lifecycle:lifecycle-runtime",
                res.stderr,
            )

    def test_discovery_rejects_publish_plugin_in_forbidden_sample_module(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            fake_repo = Path(tmp)
            sample_dir = fake_repo / "samples" / "kmp-gallery" / "shared"
            sample_dir.mkdir(parents=True)
            (sample_dir / "build.gradle.kts").write_text(
                'plugins {\n  id("glide.kmp.library")\n  id("glide.maven.publish")\n}\n',
                encoding="utf-8",
            )
            (sample_dir / "gradle.properties").write_text(
                "POM_ARTIFACT_ID=kmp-gallery-shared\n", encoding="utf-8"
            )
            with self.assertRaises(ValueError) as ctx:
                amp.discover_expected_coordinates(fake_repo, "5.0.10")
            self.assertIn(":samples:kmp-gallery:shared", str(ctx.exception))

    def test_forbidden_artifacts_rejected(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            repo_dir = Path(tmp) / "m2"
            group, ver, _ = build_valid_repo_fixture(repo_dir, include_apple=False)
            gdir = repo_dir.joinpath(*group.split("."))
            forbidden_names = (
                "glide-full",
                "glide-parity-tests",
                "kmp-gallery",
                "kmp-gallery-shared",
                "kmp-gallery-androidapp",
                "kmp-gallery-wasmjsapp",
                "shared",
                "androidApp",
                "wasmJsApp",
                "samples",
            )
            for forbidden in forbidden_names:
                (gdir / forbidden / ver).mkdir(parents=True, exist_ok=True)

            res = run_audit(
                ["--repo-dir", str(repo_dir), "--no-expect-apple"],
                env_overrides={"GITHUB_ACTIONS": "true"},
            )
            self.assertNotEqual(res.returncode, 0)
            combined = res.stdout + "\n" + res.stderr
            for forbidden in forbidden_names:
                self.assertIn(
                    f"Forbidden or unexpected artifact directory present under {gdir}: {forbidden}",
                    combined,
                )
            self.assertIn("::error::", combined)


if __name__ == "__main__":
    unittest.main()
