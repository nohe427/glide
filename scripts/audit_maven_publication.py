#!/usr/bin/env python3
"""Audits staged Maven publication artifacts for Glide (KMP, Android, JVM).

Verifies coordinate completeness, POM metadata (dual BSD + Apache 2.0 licenses,
developers, SCM), primary binary artifacts (.aar, .jar, .klib), non-empty
-sources.jar and -javadoc.jar archives, Gradle Module Metadata (.module)
including KMP target variants, optional PGP .asc signatures, and strict
rejection of any forbidden/non-publishable artifact directories.
"""

import argparse
import json
import os
import platform
import re
import sys
import xml.etree.ElementTree as ET
import zipfile
from dataclasses import dataclass
from pathlib import Path
from typing import Dict, List, Optional, Sequence, Set, Tuple


REQUIRED_LICENSES = (
    "Simplified BSD License",
    "Apache License, Version 2.0",
)

KMP_COMMON_AND_LINUX_VARIANTS = (
    "metadataApiElements",
    "metadataSourcesElements",
    "androidApiElements-published",
    "androidRuntimeElements-published",
    "androidSourcesElements-published",
    "jvmApiElements-published",
    "jvmRuntimeElements-published",
    "jvmSourcesElements-published",
    "wasmJsApiElements-published",
    "wasmJsRuntimeElements-published",
    "wasmJsSourcesElements-published",
)

KMP_APPLE_VARIANTS = (
    "iosArm64ApiElements-published",
    "iosArm64SourcesElements-published",
    "iosArm64MetadataElements-published",
    "iosSimulatorArm64ApiElements-published",
    "iosSimulatorArm64SourcesElements-published",
    "iosSimulatorArm64MetadataElements-published",
    "macosArm64ApiElements-published",
    "macosArm64SourcesElements-published",
    "macosArm64MetadataElements-published",
)

KMP_TARGET_SPECS: Sequence[Tuple[str, str, bool]] = (
    ("android", "aar", False),
    ("jvm", "jar", False),
    ("wasm-js", "klib", False),
    ("iosarm64", "klib", True),
    ("iossimulatorarm64", "klib", True),
    ("macosarm64", "klib", True),
)

KMP_VARIANT_TARGET_SUFFIX: Dict[str, str] = {
    "androidApiElements-published": "android",
    "androidRuntimeElements-published": "android",
    "androidSourcesElements-published": "android",
    "jvmApiElements-published": "jvm",
    "jvmRuntimeElements-published": "jvm",
    "jvmSourcesElements-published": "jvm",
    "wasmJsApiElements-published": "wasm-js",
    "wasmJsRuntimeElements-published": "wasm-js",
    "wasmJsSourcesElements-published": "wasm-js",
    "iosArm64ApiElements-published": "iosarm64",
    "iosArm64SourcesElements-published": "iosarm64",
    "iosArm64MetadataElements-published": "iosarm64",
    "iosSimulatorArm64ApiElements-published": "iossimulatorarm64",
    "iosSimulatorArm64SourcesElements-published": "iossimulatorarm64",
    "iosSimulatorArm64MetadataElements-published": "iossimulatorarm64",
    "macosArm64ApiElements-published": "macosarm64",
    "macosArm64SourcesElements-published": "macosarm64",
    "macosArm64MetadataElements-published": "macosarm64",
}

KMP_TARGET_RESOURCE_VARIANTS: Dict[str, str] = {
    "wasm-js": "wasmJsResourcesElements-published",
    "iosarm64": "iosArm64ResourcesElements-published",
    "iossimulatorarm64": "iosSimulatorArm64ResourcesElements-published",
    "macosarm64": "macosArm64ResourcesElements-published",
}

KMP_RESOURCE_VARIANT_TARGET_SUFFIX: Dict[str, str] = {
    variant_name: suffix
    for suffix, variant_name in KMP_TARGET_RESOURCE_VARIANTS.items()
}

KMP_TARGET_REQUIRED_VARIANTS: Dict[str, Tuple[str, ...]] = {
    "android": (
        "androidApiElements-published",
        "androidRuntimeElements-published",
        "androidSourcesElements-published",
    ),
    "jvm": (
        "jvmApiElements-published",
        "jvmRuntimeElements-published",
        "jvmSourcesElements-published",
    ),
    "wasm-js": (
        "wasmJsApiElements-published",
        "wasmJsRuntimeElements-published",
        "wasmJsSourcesElements-published",
    ),
    "iosarm64": (
        "iosArm64ApiElements-published",
        "iosArm64SourcesElements-published",
        "iosArm64MetadataElements-published",
    ),
    "iossimulatorarm64": (
        "iosSimulatorArm64ApiElements-published",
        "iosSimulatorArm64SourcesElements-published",
        "iosSimulatorArm64MetadataElements-published",
    ),
    "macosarm64": (
        "macosArm64ApiElements-published",
        "macosArm64SourcesElements-published",
        "macosArm64MetadataElements-published",
    ),
}

FORBIDDEN_KMP_GLIDE_ARTIFACTS = frozenset(
    {"glide", "compose", "ktx", "recyclerview-integration"}
)
FORBIDDEN_KMP_DEP_GROUPS = (
    "com.google.accompanist",
    "org.robolectric",
    "org.jetbrains.androidx.lifecycle",
)

NON_SIGNED_EXTENSIONS = (".asc", ".md5", ".sha1", ".sha256", ".sha512")


@dataclass(frozen=True)
class CoordinateSpec:
    artifact_id: str
    version: str
    kind: str  # "kmp-root", "aar", "jar", "klib"
    module_path: str
    is_apple: bool = False
    component_module: Optional[str] = None
    target_suffix: Optional[str] = None
    is_kmp: bool = False
    has_compose_resources: bool = False
    has_consumer_keep_rules: bool = False

    @property
    def expected_component_module(self) -> str:
        return self.component_module or self.artifact_id


@dataclass
class CoordinateAuditRow:
    artifact_id: str
    version: str
    kind: str
    present: bool
    pom_ok: bool
    primary_ok: bool
    sources_ok: bool
    javadoc_ok: bool
    module_ok: bool
    signatures_status: str  # "PASS", "FAIL", "SKIP"
    status: str  # "PASS", "FAIL", "OPTIONAL-ABSENT"


def is_github_actions() -> bool:
    return os.environ.get("GITHUB_ACTIONS", "").lower() == "true"


def emit_error(msg: str) -> None:
    print(f"FAIL: {msg}", file=sys.stderr)
    if is_github_actions():
        print(f"::error::{msg}")


def append_github_step_summary(markdown: str) -> None:
    summary_path = os.environ.get("GITHUB_STEP_SUMMARY", "").strip()
    if not summary_path:
        return
    p = Path(summary_path)
    p.parent.mkdir(parents=True, exist_ok=True)
    needs_nl = (
        p.is_file()
        and p.stat().st_size > 0
        and not p.read_text(encoding="utf-8").endswith("\n")
    )
    with p.open("a", encoding="utf-8") as fh:
        if needs_nl:
            fh.write("\n")
        fh.write(markdown)


_KOTLIN_COMMENT_OR_STRING_RE = re.compile(
    r'"""[\s\S]*?"""|"(?:\\.|[^"\\\n])*"|//[^\n]*|/\*[\s\S]*?\*/'
)
_CONSUMER_KEEP_RULES_PUBLISH_RE = re.compile(r"\bconsumerKeepRules\.publish\s*=\s*true\b")
_CONSUMER_KEEP_RULES_BLOCK_RE = re.compile(r"\bconsumerKeepRules\s*\{")
_CONSUMER_KEEP_RULES_ASSIGN_TRUE_RE = re.compile(r"\bpublish\s*=\s*true\b")
_AGP_CONSUMER_PROGUARD_CALL_RE = re.compile(
    r"\b(?:(?:setC|c)onsumerProguardFiles?|consumerProguardFiles\.(?:add|addAll))\s*\("
)
_AGP_CONSUMER_PROGUARD_PLUS_ASSIGN_RE = re.compile(
    r"\bconsumerProguardFiles\s*\+=\s*([^\n;{}]+)"
)
_EMPTY_COLLECTION_EXPR_RE = re.compile(
    r"^(?:emptyList|listOf|mutableListOf|setOf|mutableSetOf|arrayOf)\s*(?:<[^>]*>)?\s*\(\s*\)$"
)


def _rewrite_kotlin_comments_and_strings(src: str, mask_strings: bool) -> str:
    """Strip Kotlin comments and optionally mask string literal contents."""

    def _repl(match: re.Match) -> str:
        tok = match.group(0)
        if tok.startswith("//") or tok.startswith("/*"):
            return ""
        return '""' if mask_strings else tok

    return _KOTLIN_COMMENT_OR_STRING_RE.sub(_repl, src)


def strip_kotlin_comments(src: str) -> str:
    return _rewrite_kotlin_comments_and_strings(src, mask_strings=False)


def _extract_balanced_delim(
    text: str, open_idx: int, open_ch: str, close_ch: str
) -> Optional[str]:
    """Return substring inside balanced delimiters starting at open_idx."""
    if open_idx < 0 or open_idx >= len(text) or text[open_idx] != open_ch:
        return None
    depth = 1
    i = open_idx + 1
    while i < len(text):
        ch = text[i]
        if ch == open_ch:
            depth += 1
        elif ch == close_ch:
            depth -= 1
            if depth == 0:
                return text[open_idx + 1 : i]
        i += 1
    return None


def _is_non_empty_gradle_arg_expr(expr: str) -> bool:
    cleaned = expr.strip().rstrip(",").strip()
    if not cleaned:
        return False
    return not _EMPTY_COLLECTION_EXPR_RE.match(cleaned)


def has_configured_consumer_keep_rules(build_code: str, kind: str) -> bool:
    """Return True if a KMP or Android library module configures consumer keep rules."""
    if kind not in ("kmp", "aar"):
        return False
    masked = _rewrite_kotlin_comments_and_strings(build_code, mask_strings=True)
    if _CONSUMER_KEEP_RULES_PUBLISH_RE.search(masked):
        return True
    for match in _CONSUMER_KEEP_RULES_BLOCK_RE.finditer(masked):
        body = _extract_balanced_delim(masked, match.end() - 1, "{", "}")
        if body is not None and _CONSUMER_KEEP_RULES_ASSIGN_TRUE_RE.search(body):
            return True
    if kind != "aar":
        return False
    for match in _AGP_CONSUMER_PROGUARD_CALL_RE.finditer(masked):
        args = _extract_balanced_delim(masked, match.end() - 1, "(", ")")
        if args is not None and _is_non_empty_gradle_arg_expr(args):
            return True
    for match in _AGP_CONSUMER_PROGUARD_PLUS_ASSIGN_RE.finditer(masked):
        if _is_non_empty_gradle_arg_expr(match.group(1)):
            return True
    return False


def parse_gradle_properties(path: Path) -> Dict[str, str]:
    props: Dict[str, str] = {}
    if not path.is_file():
        return props
    for raw_line in path.read_text(encoding="utf-8").splitlines():
        line = raw_line.strip()
        if not line or line.startswith("#") or line.startswith("!"):
            continue
        sep_idx = -1
        for i, ch in enumerate(line):
            if ch in ("=", ":") and (i == 0 or line[i - 1] != "\\"):
                sep_idx = i
                break
        if sep_idx < 0:
            continue
        key = line[:sep_idx].strip()
        val = line[sep_idx + 1 :].strip()
        val = val.replace("\\:", ":").replace("\\=", "=")
        props[key] = val
    return props


def detect_module_kind(build_code: str, module_path: str) -> str:
    if re.search(
        r'\bid\(\s*"(?:glide\.kmp\.library|org\.jetbrains\.kotlin\.multiplatform)"\s*\)',
        build_code,
    ):
        return "kmp"
    if re.search(
        r'\bid\(\s*"(?:glide\.android\.library|com\.android\.library)"\s*\)',
        build_code,
    ):
        return "aar"
    if re.search(
        r'\bid\(\s*"(?:glide\.java\.library|glide\.kotlin\.jvm|java-library|java)"\s*\)',
        build_code,
    ):
        return "jar"
    raise ValueError(f"Unable to determine publication kind for module {module_path}")


def is_forbidden_non_publishable_module(module_path: str) -> bool:
    return (
        module_path == ":glide"
        or module_path.startswith(":samples:")
        or module_path == ":glide-parity-tests"
        or module_path == ":benchmark"
        or module_path.startswith(":benchmark-")
        or module_path in {":testutil", ":instrumentation", ":compat-java-test", ":library:test"}
        or (module_path.startswith(":annotation:") and module_path.endswith(":test"))
    )


def is_forbidden_kmp_dependency(group: str, artifact: str) -> bool:
    if group == "com.github.bumptech.glide" and artifact in FORBIDDEN_KMP_GLIDE_ARTIFACTS:
        return True
    for prefix in FORBIDDEN_KMP_DEP_GROUPS:
        if group == prefix or group.startswith(prefix + "."):
            return True
    return False


def discover_expected_coordinates(
    repo_root: Path,
    default_version: str,
) -> List[CoordinateSpec]:
    coords: List[CoordinateSpec] = []
    seen_artifact_ids: Set[str] = set()
    publish_plugin_re = re.compile(r'\bid\(\s*"glide\.maven\.publish"\s*\)')
    compose_resources_plugin_re = re.compile(
        r'\balias\(\s*libs\.plugins\.compose\.multiplatform\s*\)|\bid\(\s*"org\.jetbrains\.compose"\s*\)'
    )

    for dirpath, dirnames, filenames in os.walk(repo_root):
        dirnames[:] = sorted(
            d
            for d in dirnames
            if d not in (".git", ".gradle", "build", "build-logic", ".kotlin")
        )
        if "build.gradle.kts" not in filenames:
            continue
        dir_path = Path(dirpath)
        if dir_path == repo_root:
            continue
        build_file = dir_path / "build.gradle.kts"
        build_code = strip_kotlin_comments(build_file.read_text(encoding="utf-8"))
        if not publish_plugin_re.search(build_code):
            continue

        rel_parts = dir_path.relative_to(repo_root).parts
        module_path = ":" + ":".join(rel_parts)
        if is_forbidden_non_publishable_module(module_path):
            raise ValueError(
                f"Forbidden non-publishable module {module_path} must not apply id(\"glide.maven.publish\")"
            )
        mod_props = parse_gradle_properties(dir_path / "gradle.properties")
        artifact_id = mod_props.get("POM_ARTIFACT_ID", "").strip()
        if not artifact_id:
            raise ValueError(
                f"Publishable module {module_path} is missing POM_ARTIFACT_ID in gradle.properties"
            )
        version = mod_props.get("VERSION_NAME", "").strip() or default_version
        kind = detect_module_kind(build_code, module_path)
        has_compose_resources = bool(compose_resources_plugin_re.search(build_code))
        has_consumer_keep_rules = has_configured_consumer_keep_rules(build_code, kind)

        if artifact_id in seen_artifact_ids:
            raise ValueError(f"Duplicate POM_ARTIFACT_ID detected: {artifact_id}")
        seen_artifact_ids.add(artifact_id)

        if kind == "kmp":
            root_spec = CoordinateSpec(
                artifact_id=artifact_id,
                version=version,
                kind="kmp-root",
                module_path=module_path,
                is_apple=False,
                is_kmp=True,
                has_compose_resources=has_compose_resources,
            )
            coords.append(root_spec)
            for suffix, target_kind, is_apple in KMP_TARGET_SPECS:
                target_id = f"{artifact_id}-{suffix}"
                if target_id in seen_artifact_ids:
                    raise ValueError(f"Duplicate derived artifact ID detected: {target_id}")
                coords.append(
                    CoordinateSpec(
                        artifact_id=target_id,
                        version=version,
                        kind=target_kind,
                        module_path=module_path,
                        is_apple=is_apple,
                        component_module=artifact_id,
                        target_suffix=suffix,
                        is_kmp=True,
                        has_compose_resources=has_compose_resources,
                        has_consumer_keep_rules=(
                            has_consumer_keep_rules and target_kind == "aar"
                        ),
                    )
                )
                seen_artifact_ids.add(target_id)
        else:
            coords.append(
                CoordinateSpec(
                    artifact_id=artifact_id,
                    version=version,
                    kind=kind,
                    module_path=module_path,
                    is_apple=False,
                    has_consumer_keep_rules=(has_consumer_keep_rules and kind == "aar"),
                )
            )

    if not coords:
        raise ValueError(
            f"No modules applying id(\"glide.maven.publish\") discovered under {repo_root}"
        )
    return sorted(coords, key=lambda c: c.artifact_id)


def _strip_xml_ns(tag: str) -> str:
    if "}" in tag:
        return tag.split("}", 1)[1]
    return tag


def _find_direct_children(elem: ET.Element, name: str) -> List[ET.Element]:
    return [child for child in elem if _strip_xml_ns(child.tag) == name]


def _find_first_child(elem: ET.Element, name: str) -> Optional[ET.Element]:
    for child in elem:
        if _strip_xml_ns(child.tag) == name:
            return child
    return None


def validate_pom(
    pom_path: Path,
    expected_group: str,
    spec: CoordinateSpec,
) -> List[str]:
    errors: List[str] = []
    label = f"{spec.artifact_id}:{spec.version} POM ({pom_path.name})"
    if not pom_path.is_file() or pom_path.stat().st_size == 0:
        return [f"{label} is missing or empty"]

    try:
        root = ET.fromstring(pom_path.read_text(encoding="utf-8"))
    except Exception as exc:
        return [f"{label} is not valid XML: {exc}"]

    if _strip_xml_ns(root.tag) != "project":
        errors.append(f"{label} root element must be <project>, found <{root.tag}>")

    gid_el = _find_first_child(root, "groupId")
    aid_el = _find_first_child(root, "artifactId")
    ver_el = _find_first_child(root, "version")
    if (gid_el is None or (gid_el.text or "").strip() != expected_group):
        errors.append(
            f"{label} <groupId> mismatch: expected {expected_group!r}, found {gid_el.text if gid_el is not None else None!r}"
        )
    if (aid_el is None or (aid_el.text or "").strip() != spec.artifact_id):
        errors.append(
            f"{label} <artifactId> mismatch: expected {spec.artifact_id!r}, found {aid_el.text if aid_el is not None else None!r}"
        )
    if (ver_el is None or (ver_el.text or "").strip() != spec.version):
        errors.append(
            f"{label} <version> mismatch: expected {spec.version!r}, found {ver_el.text if ver_el is not None else None!r}"
        )

    # Licenses: must include BOTH Simplified BSD License AND Apache License, Version 2.0
    licenses_el = _find_first_child(root, "licenses")
    found_licenses: Set[str] = set()
    if licenses_el is not None:
        for lic_el in _find_direct_children(licenses_el, "license"):
            name_el = _find_first_child(lic_el, "name")
            if name_el is not None and (name_el.text or "").strip():
                found_licenses.add(name_el.text.strip())
    for req_lic in REQUIRED_LICENSES:
        if req_lic not in found_licenses:
            errors.append(
                f"{label} missing required license {req_lic!r} (found: {sorted(found_licenses)})"
            )

    # Developers: must have non-empty <developers> with at least one populated <developer>
    developers_el = _find_first_child(root, "developers")
    has_valid_developer = False
    if developers_el is not None:
        for dev_el in _find_direct_children(developers_el, "developer"):
            for field in ("id", "name", "email"):
                f_el = _find_first_child(dev_el, field)
                if f_el is not None and (f_el.text or "").strip():
                    has_valid_developer = True
                    break
            if has_valid_developer:
                break
    if not has_valid_developer:
        errors.append(f"{label} missing non-empty <developers>/<developer> metadata")

    # SCM: must have non-empty <scm> with at least non-empty <url> (and connection/developerConnection)
    scm_el = _find_first_child(root, "scm")
    scm_url_ok = False
    scm_conn_ok = False
    if scm_el is not None:
        url_el = _find_first_child(scm_el, "url")
        if url_el is not None and (url_el.text or "").strip():
            scm_url_ok = True
        for field in ("connection", "developerConnection"):
            c_el = _find_first_child(scm_el, field)
            if c_el is not None and (c_el.text or "").strip():
                scm_conn_ok = True
    if not scm_url_ok or not scm_conn_ok:
        errors.append(
            f"{label} missing required non-empty <scm> (<url> and <connection>/<developerConnection>)"
        )

    if spec.is_kmp:
        deps_el = _find_first_child(root, "dependencies")
        if deps_el is not None:
            for dep_el in _find_direct_children(deps_el, "dependency"):
                dg_el = _find_first_child(dep_el, "groupId")
                da_el = _find_first_child(dep_el, "artifactId")
                dep_group = (dg_el.text or "").strip() if dg_el is not None else ""
                dep_art = (da_el.text or "").strip() if da_el is not None else ""
                if is_forbidden_kmp_dependency(dep_group, dep_art):
                    errors.append(
                        f"{label} declares forbidden KMP dependency {dep_group}:{dep_art}"
                    )

    return errors


def validate_zip_archive(
    archive_path: Path,
    label: str,
    require_non_meta_entry: bool = True,
    required_entries: Sequence[str] = (),
    require_non_empty_entries: Sequence[str] = (),
    require_any_entry: bool = False,
    required_entry_prefixes: Sequence[str] = (),
) -> List[str]:
    if not archive_path.is_file() or archive_path.stat().st_size == 0:
        return [f"{label} ({archive_path.name}) is missing or empty"]
    errors: List[str] = []
    try:
        with zipfile.ZipFile(archive_path, "r") as zf:
            corrupt_member = zf.testzip()
            if corrupt_member is not None:
                return [
                    f"{label} ({archive_path.name}) failed ZIP CRC integrity check on entry {corrupt_member!r}"
                ]
            infos = zf.infolist()
            names = {info.filename for info in infos}
            info_by_name = {info.filename: info for info in infos}
            if require_any_entry and not infos:
                errors.append(f"{label} ({archive_path.name}) contains no entries")
            if require_non_meta_entry:
                non_meta_files = [
                    info.filename
                    for info in infos
                    if not info.is_dir() and not info.filename.startswith("META-INF/")
                ]
                if not non_meta_files:
                    errors.append(
                        f"{label} ({archive_path.name}) contains no non-META-INF content entries"
                    )
            for req in required_entries:
                if req not in names:
                    errors.append(
                        f"{label} ({archive_path.name}) missing required archive entry {req!r}"
                    )
            for prefix in required_entry_prefixes:
                if not any(name.startswith(prefix) for name in names):
                    errors.append(
                        f"{label} ({archive_path.name}) missing required archive entry prefix {prefix!r}"
                    )
            for req_non_empty in require_non_empty_entries:
                info = info_by_name.get(req_non_empty)
                if info is None:
                    errors.append(
                        f"{label} ({archive_path.name}) missing required entry {req_non_empty!r}"
                    )
                elif info.file_size <= 0:
                    errors.append(
                        f"{label} ({archive_path.name}) entry {req_non_empty!r} is empty (0 bytes)"
                    )
    except (zipfile.BadZipFile, OSError) as exc:
        return [f"{label} ({archive_path.name}) is not a valid ZIP archive: {exc}"]
    return errors


def validate_primary_artifact(version_dir: Path, spec: CoordinateSpec) -> List[str]:
    prefix = f"{spec.artifact_id}-{spec.version}"
    label = f"{spec.artifact_id}:{spec.version} primary artifact"
    if spec.kind == "aar":
        aar_path = version_dir / f"{prefix}.aar"
        required = ["AndroidManifest.xml", "classes.jar"]
        if spec.has_consumer_keep_rules:
            required.append("proguard.txt")
        errors = validate_zip_archive(
            aar_path,
            label=label,
            require_non_meta_entry=True,
            required_entries=tuple(required),
            require_non_empty_entries=tuple(required),
        )
        if spec.has_consumer_keep_rules and aar_path.is_file() and aar_path.stat().st_size > 0:
            try:
                with zipfile.ZipFile(aar_path, "r") as zf:
                    if "proguard.txt" in zf.namelist():
                        info = zf.getinfo("proguard.txt")
                        if info.file_size > 0:
                            proguard_text = zf.read("proguard.txt").decode(
                                "utf-8", errors="replace"
                            )
                            if not proguard_text.strip():
                                errors.append(
                                    f"{label} ({aar_path.name}) entry 'proguard.txt' contains only whitespace"
                                )
            except (zipfile.BadZipFile, OSError):
                pass
        return errors
    if spec.kind == "jar":
        return validate_zip_archive(
            version_dir / f"{prefix}.jar",
            label=label,
            require_non_meta_entry=True,
        )
    if spec.kind == "klib":
        errors = validate_zip_archive(
            version_dir / f"{prefix}.klib",
            label=label,
            require_non_meta_entry=True,
            required_entries=("default/manifest",),
            require_non_empty_entries=("default/manifest",),
        )
        if spec.is_apple:
            errors.extend(
                validate_zip_archive(
                    version_dir / f"{prefix}-metadata.jar",
                    label=f"{spec.artifact_id}:{spec.version} Apple metadata jar",
                    require_non_meta_entry=False,
                    require_any_entry=True,
                )
            )
        if spec.has_compose_resources and spec.target_suffix in KMP_TARGET_RESOURCE_VARIANTS:
            errors.extend(
                validate_zip_archive(
                    version_dir / f"{prefix}-kotlin_resources.kotlin_resources.zip",
                    label=f"{spec.artifact_id}:{spec.version} Compose resources zip",
                    require_non_meta_entry=False,
                    require_any_entry=True,
                    required_entry_prefixes=("composeResources/",),
                )
            )
        return errors
    if spec.kind == "kmp-root":
        errors = validate_zip_archive(
            version_dir / f"{prefix}.jar",
            label=f"{spec.artifact_id}:{spec.version} KMP metadata jar",
            require_non_meta_entry=True,
            required_entries=("META-INF/kotlin-project-structure-metadata.json",),
            require_non_empty_entries=(
                "META-INF/kotlin-project-structure-metadata.json",
            ),
        )
        tooling_path = version_dir / f"{prefix}-kotlin-tooling-metadata.json"
        if not tooling_path.is_file() or tooling_path.stat().st_size == 0:
            errors.append(
                f"{spec.artifact_id}:{spec.version} missing or empty {tooling_path.name}"
            )
        else:
            try:
                tooling_data = json.loads(tooling_path.read_text(encoding="utf-8"))
                if not isinstance(tooling_data, dict):
                    errors.append(
                        f"{spec.artifact_id}:{spec.version} {tooling_path.name} root must be a JSON object"
                    )
            except json.JSONDecodeError as exc:
                errors.append(
                    f"{spec.artifact_id}:{spec.version} {tooling_path.name} invalid JSON: {exc}"
                )
        return errors
    return [f"Unknown coordinate kind {spec.kind!r} for {spec.artifact_id}"]


def validate_module_metadata(
    module_path: Path,
    expected_group: str,
    spec: CoordinateSpec,
    expect_apple: bool,
) -> List[str]:
    label = f"{spec.artifact_id}:{spec.version} Gradle Module Metadata ({module_path.name})"
    if not module_path.is_file() or module_path.stat().st_size == 0:
        return [f"{label} is missing or empty"]
    try:
        data = json.loads(module_path.read_text(encoding="utf-8"))
    except json.JSONDecodeError as exc:
        return [f"{label} is not valid JSON: {exc}"]

    if not isinstance(data, dict):
        return [f"{label} root must be a JSON object"]

    errors: List[str] = []
    component = data.get("component")
    if not isinstance(component, dict):
        errors.append(f"{label} missing 'component' object")
    else:
        if component.get("group") != expected_group:
            errors.append(
                f"{label} component.group expected {expected_group!r}, found {component.get('group')!r}"
            )
        if component.get("module") != spec.expected_component_module:
            errors.append(
                f"{label} component.module expected {spec.expected_component_module!r}, found {component.get('module')!r}"
            )
        if component.get("version") != spec.version:
            errors.append(
                f"{label} component.version expected {spec.version!r}, found {component.get('version')!r}"
            )

    variants = data.get("variants")
    if not isinstance(variants, list) or not variants:
        errors.append(f"{label} must define a non-empty 'variants' list")
        return errors

    variant_by_name: Dict[str, dict] = {}
    for v in variants:
        if isinstance(v, dict) and isinstance(v.get("name"), str):
            variant_by_name[v["name"]] = v

    if spec.kind == "kmp-root":
        required_variants = list(KMP_COMMON_AND_LINUX_VARIANTS)
        if expect_apple:
            required_variants.extend(KMP_APPLE_VARIANTS)
        suffix_map = dict(KMP_VARIANT_TARGET_SUFFIX)
        if spec.has_compose_resources:
            required_variants.append(KMP_TARGET_RESOURCE_VARIANTS["wasm-js"])
            if expect_apple:
                required_variants.extend(
                    KMP_TARGET_RESOURCE_VARIANTS[s]
                    for s in ("iosarm64", "iossimulatorarm64", "macosarm64")
                )
            suffix_map.update(KMP_RESOURCE_VARIANT_TARGET_SUFFIX)
        for req_var in required_variants:
            if req_var not in variant_by_name:
                errors.append(f"{label} missing required KMP variant {req_var!r}")
                continue
            expected_suffix = suffix_map.get(req_var)
            if expected_suffix is not None:
                avail = variant_by_name[req_var].get("available-at")
                expected_mod = f"{spec.artifact_id}-{expected_suffix}"
                expected_url_suffix = f"/{expected_mod}-{spec.version}.module"
                if (
                    not isinstance(avail, dict)
                    or avail.get("group") != expected_group
                    or avail.get("module") != expected_mod
                    or avail.get("version") != spec.version
                    or not isinstance(avail.get("url"), str)
                    or not avail["url"].endswith(expected_url_suffix)
                ):
                    errors.append(
                        f"{label} variant {req_var!r} available-at expected {expected_group}:{expected_mod}:{spec.version} (...{expected_url_suffix}), found {avail!r}"
                    )
    elif spec.target_suffix is not None:
        target_variants = list(KMP_TARGET_REQUIRED_VARIANTS.get(spec.target_suffix, ()))
        if spec.has_compose_resources and spec.target_suffix in KMP_TARGET_RESOURCE_VARIANTS:
            target_variants.append(KMP_TARGET_RESOURCE_VARIANTS[spec.target_suffix])
        for req_var in target_variants:
            if req_var not in variant_by_name:
                errors.append(f"{label} missing required KMP target variant {req_var!r}")

    for v in variants:
        if not isinstance(v, dict):
            continue
        vname = v.get("name", "<unnamed>")
        if spec.is_kmp and isinstance(v.get("dependencies"), list):
            for dep in v["dependencies"]:
                if not isinstance(dep, dict):
                    continue
                dep_group = str(dep.get("group") or "").strip()
                dep_mod = str(dep.get("module") or "").strip()
                if is_forbidden_kmp_dependency(dep_group, dep_mod):
                    errors.append(
                        f"{label} variant {vname!r} declares forbidden KMP dependency {dep_group}:{dep_mod}"
                    )
        if isinstance(v.get("files"), list):
            for f_entry in v["files"]:
                if not isinstance(f_entry, dict):
                    errors.append(f"{label} variant {vname!r} contains non-object file entry {f_entry!r}")
                    continue
                f_url = f_entry.get("url")
                if (
                    not isinstance(f_url, str)
                    or not f_url.strip()
                    or "/" in f_url
                    or "\\" in f_url
                ):
                    errors.append(
                        f"{label} variant {vname!r} declares invalid file url {f_url!r}"
                    )
                    continue
                file_path = module_path.parent / f_url
                if not file_path.is_file() or file_path.stat().st_size == 0:
                    errors.append(
                        f"{label} variant {vname!r} references missing or empty file {f_url!r}"
                    )
                elif (
                    isinstance(f_entry.get("size"), int)
                    and file_path.stat().st_size != f_entry["size"]
                ):
                    errors.append(
                        f"{label} variant {vname!r} file {f_url!r} size {file_path.stat().st_size} does not match metadata size {f_entry['size']}"
                    )

    return errors


def validate_signatures(
    version_dir: Path,
    spec: CoordinateSpec,
) -> List[str]:
    errors: List[str] = []
    prefix = f"{spec.artifact_id}-{spec.version}"
    primary_ext = {
        "aar": ".aar",
        "jar": ".jar",
        "kmp-root": ".jar",
        "klib": ".klib",
    }[spec.kind]

    required_signed_files: Set[str] = {
        f"{prefix}.pom",
        f"{prefix}.module",
        f"{prefix}{primary_ext}",
        f"{prefix}-sources.jar",
        f"{prefix}-javadoc.jar",
    }
    if spec.kind == "kmp-root":
        required_signed_files.add(f"{prefix}-kotlin-tooling-metadata.json")
    if spec.kind == "klib" and spec.is_apple:
        required_signed_files.add(f"{prefix}-metadata.jar")
    if (
        spec.kind == "klib"
        and spec.has_compose_resources
        and spec.target_suffix in KMP_TARGET_RESOURCE_VARIANTS
    ):
        required_signed_files.add(f"{prefix}-kotlin_resources.kotlin_resources.zip")

    actual_files_to_sign: Set[str] = set(required_signed_files)
    if version_dir.is_dir():
        for entry in version_dir.iterdir():
            if not entry.is_file():
                continue
            name = entry.name
            if name.endswith(NON_SIGNED_EXTENSIONS):
                continue
            if name.startswith("maven-metadata") and name.endswith(".xml"):
                continue
            actual_files_to_sign.add(name)

    for fname in sorted(actual_files_to_sign):
        sig_path = version_dir / f"{fname}.asc"
        if not sig_path.is_file() or sig_path.stat().st_size == 0:
            errors.append(
                f"{spec.artifact_id}:{spec.version} missing or empty PGP signature {sig_path.name}"
            )
            continue
        sig_text = sig_path.read_text(encoding="utf-8", errors="replace")
        if (
            "-----BEGIN PGP SIGNATURE-----" not in sig_text
            or "-----END PGP SIGNATURE-----" not in sig_text
        ):
            errors.append(
                f"{spec.artifact_id}:{spec.version} invalid PGP signature format in {sig_path.name}"
            )
    return errors


def audit_repository(
    repo_dir: Path,
    group: str,
    expected_specs: Sequence[CoordinateSpec],
    expect_apple: bool,
    require_signatures: bool,
) -> Tuple[List[CoordinateAuditRow], List[str]]:
    group_dir = repo_dir.joinpath(*group.split("."))
    errors: List[str] = []
    rows: List[CoordinateAuditRow] = []

    if not group_dir.is_dir():
        errors.append(f"Group directory does not exist: {group_dir}")
        return rows, errors

    allowed_ids = {spec.artifact_id for spec in expected_specs}
    actual_dirs = sorted(
        entry.name for entry in group_dir.iterdir() if entry.is_dir()
    )
    forbidden_dirs = [d for d in actual_dirs if d not in allowed_ids]
    for bad_dir in forbidden_dirs:
        errors.append(
            f"Forbidden or unexpected artifact directory present under {group_dir}: {bad_dir}"
        )

    for spec in expected_specs:
        version_dir = group_dir / spec.artifact_id / spec.version
        if not version_dir.is_dir():
            if spec.is_apple and not expect_apple:
                rows.append(
                    CoordinateAuditRow(
                        artifact_id=spec.artifact_id,
                        version=spec.version,
                        kind=spec.kind,
                        present=False,
                        pom_ok=False,
                        primary_ok=False,
                        sources_ok=False,
                        javadoc_ok=False,
                        module_ok=False,
                        signatures_status="SKIP",
                        status="OPTIONAL-ABSENT",
                    )
                )
                continue
            errors.append(
                f"Missing expected published coordinate directory: {group}:{spec.artifact_id}:{spec.version} ({version_dir})"
            )
            rows.append(
                CoordinateAuditRow(
                    artifact_id=spec.artifact_id,
                    version=spec.version,
                    kind=spec.kind,
                    present=False,
                    pom_ok=False,
                    primary_ok=False,
                    sources_ok=False,
                    javadoc_ok=False,
                    module_ok=False,
                    signatures_status="FAIL" if require_signatures else "SKIP",
                    status="FAIL",
                )
            )
            continue

        prefix = f"{spec.artifact_id}-{spec.version}"
        pom_errs = validate_pom(version_dir / f"{prefix}.pom", group, spec)
        primary_errs = validate_primary_artifact(version_dir, spec)
        sources_errs = validate_zip_archive(
            version_dir / f"{prefix}-sources.jar",
            label=f"{spec.artifact_id}:{spec.version} sources jar",
            require_non_meta_entry=True,
        )
        javadoc_errs = validate_zip_archive(
            version_dir / f"{prefix}-javadoc.jar",
            label=f"{spec.artifact_id}:{spec.version} javadoc jar",
            require_non_meta_entry=True,
        )
        module_errs = validate_module_metadata(
            version_dir / f"{prefix}.module",
            expected_group=group,
            spec=spec,
            expect_apple=expect_apple,
        )
        sig_errs: List[str] = []
        if require_signatures:
            sig_errs = validate_signatures(version_dir, spec)
            sig_status = "PASS" if not sig_errs else "FAIL"
        else:
            sig_status = "SKIP"

        coord_errs = (
            pom_errs
            + primary_errs
            + sources_errs
            + javadoc_errs
            + module_errs
            + sig_errs
        )
        errors.extend(coord_errs)
        rows.append(
            CoordinateAuditRow(
                artifact_id=spec.artifact_id,
                version=spec.version,
                kind=spec.kind,
                present=True,
                pom_ok=not pom_errs,
                primary_ok=not primary_errs,
                sources_ok=not sources_errs,
                javadoc_ok=not javadoc_errs,
                module_ok=not module_errs,
                signatures_status=sig_status,
                status="PASS" if not coord_errs else "FAIL",
            )
        )

    return rows, errors


def render_markdown_summary(
    group: str,
    repo_dir: Path,
    expect_apple: bool,
    require_signatures: bool,
    rows: Sequence[CoordinateAuditRow],
    errors: Sequence[str],
) -> str:
    audited_count = sum(1 for r in rows if r.present)
    passed_count = sum(1 for r in rows if r.status == "PASS")
    failed_count = sum(1 for r in rows if r.status == "FAIL")
    optional_absent = sum(1 for r in rows if r.status == "OPTIONAL-ABSENT")
    overall = "PASS" if not errors else "FAIL"

    def _mark(ok: bool, present: bool) -> str:
        if not present:
            return "-"
        return "PASS" if ok else "FAIL"

    lines = [
        "## Maven Publication Artifact Audit",
        "",
        f"- **Result:** `{overall}`",
        f"- **Group:** `{group}`",
        f"- **Repository:** `{repo_dir}`",
        f"- **Expect Apple Targets:** `{expect_apple}`",
        f"- **Require PGP Signatures:** `{require_signatures}`",
        f"- **Coordinates:** `{audited_count}` audited (`{passed_count}` passed, `{failed_count}` failed, `{optional_absent}` optional Apple absent)",
        "",
        "| Coordinate | Version | Type | POM | Primary | Sources | Javadoc | Module | Signatures | Status |",
        "| --- | --- | --- | :---: | :---: | :---: | :---: | :---: | :---: | :---: |",
    ]
    for r in rows:
        lines.append(
            f"| `{r.artifact_id}` | `{r.version}` | `{r.kind}` | "
            f"{_mark(r.pom_ok, r.present)} | {_mark(r.primary_ok, r.present)} | "
            f"{_mark(r.sources_ok, r.present)} | {_mark(r.javadoc_ok, r.present)} | "
            f"{_mark(r.module_ok, r.present)} | {r.signatures_status} | **{r.status}** |"
        )
    if errors:
        lines.append("")
        lines.append("### Audit Failures")
        lines.append("")
        for err in errors:
            lines.append(f"- {err}")
    lines.append("")
    return "\n".join(lines)


def main(argv: Optional[Sequence[str]] = None) -> int:
    default_repo_root = Path(__file__).resolve().parent.parent

    parser = argparse.ArgumentParser(
        description="Audit staged Maven publication artifacts for Glide."
    )
    parser.add_argument(
        "--repo-dir",
        default=str(Path.home() / ".m2" / "repository"),
        help="Path to local Maven repository directory (default: ~/.m2/repository).",
    )
    parser.add_argument(
        "--repo-root",
        default=str(default_repo_root),
        help="Path to Glide repository root (default: auto-detected from script location).",
    )
    parser.add_argument(
        "--group",
        default=None,
        help="Maven groupId override (default: GROUP from <repo-root>/gradle.properties).",
    )
    parser.add_argument(
        "--version",
        default=None,
        help="Default VERSION_NAME override (default: VERSION_NAME from <repo-root>/gradle.properties).",
    )
    apple_group = parser.add_mutually_exclusive_group()
    apple_group.add_argument(
        "--expect-apple",
        dest="expect_apple",
        action="store_true",
        default=None,
        help="Require all Apple KMP target coordinates and .module variants.",
    )
    apple_group.add_argument(
        "--no-expect-apple",
        dest="expect_apple",
        action="store_false",
        help="Do not require Apple KMP target coordinates (still audits them if present).",
    )
    parser.add_argument(
        "--require-signatures",
        action="store_true",
        help="Require valid non-empty PGP .asc signature files for every published artifact file.",
    )

    args = parser.parse_args(argv)
    repo_root = Path(args.repo_root).expanduser().resolve()
    repo_dir = Path(args.repo_dir).expanduser().resolve()

    root_props = parse_gradle_properties(repo_root / "gradle.properties")
    group = (args.group or root_props.get("GROUP") or "com.github.bumptech.glide").strip()
    default_version = (args.version or root_props.get("VERSION_NAME") or "").strip()
    if not default_version:
        emit_error(
            f"Unable to determine VERSION_NAME from {repo_root / 'gradle.properties'} and --version was not provided."
        )
        return 1

    expect_apple = (
        args.expect_apple
        if args.expect_apple is not None
        else (platform.system() == "Darwin")
    )

    try:
        expected_specs = discover_expected_coordinates(
            repo_root=repo_root,
            default_version=default_version,
        )
    except ValueError as exc:
        emit_error(str(exc))
        return 1

    rows, errors = audit_repository(
        repo_dir=repo_dir,
        group=group,
        expected_specs=expected_specs,
        expect_apple=expect_apple,
        require_signatures=args.require_signatures,
    )

    summary_md = render_markdown_summary(
        group=group,
        repo_dir=repo_dir,
        expect_apple=expect_apple,
        require_signatures=args.require_signatures,
        rows=rows,
        errors=errors,
    )
    print(summary_md)
    append_github_step_summary(summary_md)

    if errors:
        for err in errors:
            emit_error(err)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
