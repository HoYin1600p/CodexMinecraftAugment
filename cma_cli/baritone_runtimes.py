"""Pure-stdlib Baritone runtime cache, verification, fetching, and nested-JAR inspection."""

from __future__ import annotations

import argparse
import hashlib
import io
import json
import os
import re
import shlex
import shutil
import subprocess
import sys
import urllib.error
import urllib.parse
import urllib.request
import uuid
import xml.etree.ElementTree as ET
import zipfile
from datetime import datetime, timezone
from pathlib import Path
from typing import Any, Callable, Sequence

from .contract import CmaError, EXIT_OK, UsageError, emit_error, emit_success

VALID_KINDS = ("vendored", "release", "source-build", "not-embedded")
_HEX64_RE = re.compile(r"^[0-9a-fA-F]{64}$")
_HEX40_RE = re.compile(r"^[0-9a-fA-F]{40}$")
_NATIVE_EXTS = (".dll", ".so", ".dylib", ".jnilib")
_SO_VERSIONED_RE = re.compile(r"\.so(?:\.\d+)+$", re.IGNORECASE)
_BARITONE_MOD_IDS = frozenset({"baritone", "baritoe"})
_TOML_MOD_ID_RE = re.compile(r'^modId\s*=\s*["\']([^"\']+)["\']')
_TOML_MODS_HDR_RE = re.compile(r"^\[\[\s*mods\s*\]\]")
_TOML_ANY_HDR_RE = re.compile(r"^\[\[?")
_SAFE_MAVEN_TOKEN_RE = re.compile(r"^[A-Za-z0-9._+-]+$")


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest().lower()


def sha256_file(path: Path | str) -> str:
    h = hashlib.sha256()
    with Path(path).open("rb") as fh:
        for chunk in iter(lambda: fh.read(65536), b""):
            h.update(chunk)
    return h.hexdigest().lower()


def resolve_cache_dir(
    cache_dir: Path | str | None = None,
    *,
    shadow_workspace: Path | str | None = None,
) -> Path:
    """Resolve the external Baritone runtime cache directory in exact D2 precedence order.

    Order:
      1. Explicit `cache_dir` argument
      2. Environment variable `CMA_BARITONE_CACHE`
      3. `<shadow_workspace>/artifacts/baritone-cache` (from explicit `shadow_workspace`,
         or `CMA_SHADOW_ROOT` / `CMA_CODEX_WORKSPACES_ROOT`, saved CLI `shadowWorkspaceRoot`,
         `WORKSPACES`, or platform default `codex-workspaces` if its baritone-cache exists)
      4. `~/.cache/cma/baritone`
    """
    if cache_dir is not None and str(cache_dir).strip():
        return Path(cache_dir).expanduser().resolve()

    env_cache = (os.environ.get("CMA_BARITONE_CACHE") or "").strip()
    if env_cache:
        return Path(env_cache).expanduser().resolve()

    if shadow_workspace is not None and str(shadow_workspace).strip():
        return (Path(shadow_workspace).expanduser() / "artifacts" / "baritone-cache").resolve()

    for env_key in ("CMA_SHADOW_ROOT", "CMA_CODEX_WORKSPACES_ROOT"):
        ws_root = (os.environ.get(env_key) or "").strip()
        if ws_root:
            return (Path(ws_root).expanduser() / "CodexMinecraftAugment" / "artifacts" / "baritone-cache").resolve()

    try:
        from .config import load_cli_config

        saved = load_cli_config().get("shadowWorkspaceRoot")
        if isinstance(saved, str) and saved.strip():
            return (Path(saved).expanduser() / "CodexMinecraftAugment" / "artifacts" / "baritone-cache").resolve()
    except Exception:
        pass

    ws_env = (os.environ.get("WORKSPACES") or "").strip()
    if ws_env:
        return (Path(ws_env).expanduser() / "CodexMinecraftAugment" / "artifacts" / "baritone-cache").resolve()

    if os.name == "nt":
        local = os.environ.get("LOCALAPPDATA") or str(Path.home() / "AppData" / "Local")
        platform_cache = Path(local) / "codex-workspaces" / "CodexMinecraftAugment" / "artifacts" / "baritone-cache"
    else:
        xdg = os.environ.get("XDG_DATA_HOME")
        base = Path(xdg) if xdg else (Path.home() / ".local" / "share")
        platform_cache = base / "codex-workspaces" / "CodexMinecraftAugment" / "artifacts" / "baritone-cache"
    if platform_cache.is_dir():
        return platform_cache.resolve()

    return (Path.home() / ".cache" / "cma" / "baritone").resolve()


def resolve_runtimes_path(
    repo_root: Path | str | None = None,
    *,
    runtimes_path: Path | str | None = None,
) -> Path | None:
    """Resolve `third_party/baritone/runtimes.json` path (None if repo_root omitted)."""
    if runtimes_path is not None and str(runtimes_path).strip():
        return Path(runtimes_path).expanduser().resolve()
    if repo_root is not None and str(repo_root).strip():
        return (Path(repo_root).expanduser() / "third_party" / "baritone" / "runtimes.json").resolve()
    return None


def validate_runtimes_schema(data: Any) -> list[str]:
    """Validate parsed `runtimes.json` structure and return a list of error strings."""
    errors: list[str] = []
    if not isinstance(data, dict):
        return ["Top-level runtimes.json value must be a JSON object."]

    if data.get("schemaVersion") != 1:
        errors.append(f"Unsupported schemaVersion: {data.get('schemaVersion')!r} (expected 1).")

    license_id = data.get("license")
    if not isinstance(license_id, str) or not license_id.strip():
        errors.append("Missing non-empty 'license' field.")

    maven_group = data.get("mavenGroup", "baritone")
    if not isinstance(maven_group, str) or not _SAFE_MAVEN_TOKEN_RE.match(maven_group):
        errors.append(f"Invalid 'mavenGroup': {maven_group!r}")

    has_init_script = "buildInitScript" in data and data.get("buildInitScript") is not None
    has_init_sha = "buildInitScriptSha256" in data and data.get("buildInitScriptSha256") is not None
    if has_init_script or has_init_sha:
        init_script = data.get("buildInitScript")
        init_sha = data.get("buildInitScriptSha256")
        if not isinstance(init_script, str) or not init_script.strip():
            errors.append("'buildInitScript' must be a non-empty relative path when specified.")
        else:
            norm_init = init_script.strip().replace("\\", "/")
            if Path(norm_init).is_absolute() or norm_init.startswith("/") or ".." in norm_init.split("/"):
                errors.append(f"'buildInitScript' must be a safe repo-relative path: {init_script!r}")
        if not isinstance(init_sha, str) or not _HEX64_RE.match(init_sha):
            errors.append("'buildInitScriptSha256' must be a 64-hex SHA-256 digest when 'buildInitScript' is set.")

    targets = data.get("targets")
    if not isinstance(targets, dict) or not targets:
        errors.append("Missing or empty 'targets' object.")
        return errors

    for key, entry in targets.items():
        if not isinstance(key, str) or "/" not in key:
            errors.append(f"Invalid target key '{key}': expected '<mc>/<loader>' or 'root-1.18.2/forge'.")
            continue
        if not isinstance(entry, dict):
            errors.append(f"Target '{key}' must be an object.")
            continue

        kind = entry.get("kind")
        if kind not in VALID_KINDS:
            errors.append(f"Target '{key}' has invalid kind {kind!r} (expected one of {', '.join(VALID_KINDS)}).")
            continue

        if kind == "not-embedded":
            reason = entry.get("reason")
            if not isinstance(reason, str) or not reason.strip():
                errors.append(f"Target '{key}' (not-embedded) must declare a non-empty 'reason'.")
            continue

        for req_str in ("repo", "artifactId", "version", "file"):
            val = entry.get(req_str)
            if not isinstance(val, str) or not val.strip():
                errors.append(f"Target '{key}' ({kind}) missing non-empty '{req_str}'.")

        sha = entry.get("sha256")
        if not isinstance(sha, str) or not _HEX64_RE.match(sha):
            errors.append(f"Target '{key}' ({kind}) must have a 64-hex 'sha256' digest.")

        commit = entry.get("commit")
        if not isinstance(commit, str) or not _HEX40_RE.match(commit):
            errors.append(f"Target '{key}' ({kind}) must have a full 40-hex 'commit' SHA.")

        if kind == "vendored":
            rel_path = entry.get("path")
            if not isinstance(rel_path, str) or not rel_path.strip():
                errors.append(f"Target '{key}' (vendored) missing non-empty 'path'.")

        if kind == "release":
            tag = entry.get("tag")
            url = entry.get("url")
            if not (isinstance(tag, str) and tag.strip()) and not (isinstance(url, str) and url.strip()):
                errors.append(f"Target '{key}' (release) must declare 'tag' or 'url'.")

        if kind == "source-build":
            for req_str in ("branch", "buildRecipe"):
                val = entry.get(req_str)
                if not isinstance(val, str) or not val.strip():
                    errors.append(f"Target '{key}' (source-build) missing non-empty '{req_str}'.")
            jdk = entry.get("buildJdk")
            if not isinstance(jdk, int) or isinstance(jdk, bool) or jdk not in (17, 21, 25):
                errors.append(f"Target '{key}' (source-build) must declare integer 'buildJdk' in (17, 21, 25).")
            patches = entry.get("patches")
            if not isinstance(patches, list) or not all(isinstance(p, str) and p.strip() for p in patches):
                errors.append(f"Target '{key}' (source-build) must declare 'patches' as a list of non-empty strings.")

    return errors


def verify_build_init_script(data: dict[str, Any], repo_root: Path | str) -> dict[str, Any] | None:
    """Verify tracked `buildInitScript` against `buildInitScriptSha256` when declared in runtimes.json."""
    init_rel = data.get("buildInitScript")
    init_sha = data.get("buildInitScriptSha256")
    if not init_rel and not init_sha:
        return None
    if not isinstance(init_rel, str) or not init_rel.strip():
        raise CmaError("runtimes.json declares buildInitScriptSha256 without buildInitScript.", code="baritone_runtimes_invalid")
    if not isinstance(init_sha, str) or not _HEX64_RE.match(init_sha):
        raise CmaError("runtimes.json has invalid buildInitScriptSha256.", code="baritone_runtimes_invalid")

    root_path = Path(repo_root).expanduser().resolve()
    script_path = (root_path / init_rel.strip()).resolve()
    try:
        script_path.relative_to(root_path)
    except ValueError as exc:
        raise CmaError(
            f"buildInitScript escapes repository root: {init_rel}",
            code="baritone_runtimes_invalid",
        ) from exc
    if not script_path.is_file():
        raise CmaError(
            f"Tracked Baritone build init script not found: {script_path}",
            code="baritone_init_script_missing",
            details={"path": str(script_path), "buildInitScript": init_rel},
        )
    actual_sha = sha256_file(script_path)
    expected_sha = init_sha.strip().lower()
    if actual_sha != expected_sha:
        raise CmaError(
            f"Baritone build init script SHA-256 mismatch for {init_rel}: "
            f"expected {expected_sha}, got {actual_sha}.",
            code="baritone_init_script_mismatch",
            details={"path": str(script_path), "expected": expected_sha, "actual": actual_sha},
        )
    return {"path": str(script_path), "relativePath": init_rel.strip(), "sha256": actual_sha, "verified": True}


def load_runtimes(
    repo_root: Path | str | None = None,
    *,
    runtimes_path: Path | str | None = None,
) -> dict[str, Any]:
    """Load and validate `third_party/baritone/runtimes.json`."""
    resolved = resolve_runtimes_path(repo_root, runtimes_path=runtimes_path)
    if resolved is None:
        raise UsageError(
            "Provide repo_root or runtimes_path to load third_party/baritone/runtimes.json.",
            code="baritone_runtimes_missing",
        )
    if not resolved.is_file():
        raise CmaError(
            f"Baritone runtimes manifest not found: {resolved}",
            code="baritone_runtimes_missing",
            details={"path": str(resolved)},
        )
    try:
        data = json.loads(resolved.read_text(encoding="utf-8-sig"))
    except (OSError, json.JSONDecodeError) as exc:
        raise CmaError(
            f"Failed to parse Baritone runtimes manifest {resolved}: {exc}",
            code="baritone_runtimes_invalid",
        ) from exc

    errors = validate_runtimes_schema(data)
    if errors:
        raise CmaError(
            f"Invalid Baritone runtimes manifest {resolved}: {'; '.join(errors[:5])}",
            code="baritone_runtimes_invalid",
            details={"errors": errors, "path": str(resolved)},
        )
    if repo_root is not None and str(repo_root).strip():
        verify_build_init_script(data, repo_root)
    return data


def _unique_part_path(target_path: Path) -> Path:
    return target_path.parent / f"{target_path.name}.{os.getpid()}-{uuid.uuid4().hex}.part"


def _atomic_write_bytes(target_path: Path, data: bytes) -> None:
    target_path.parent.mkdir(parents=True, exist_ok=True)
    part = _unique_part_path(target_path)
    try:
        with part.open("wb") as fh:
            fh.write(data)
        os.replace(str(part), str(target_path))
    except BaseException:
        try:
            part.unlink(missing_ok=True)
        except OSError:
            pass
        raise


def _atomic_copy_file(src: Path, dst: Path) -> None:
    dst.parent.mkdir(parents=True, exist_ok=True)
    part = _unique_part_path(dst)
    try:
        shutil.copy2(src, part)
        os.replace(str(part), str(dst))
    except BaseException:
        try:
            part.unlink(missing_ok=True)
        except OSError:
            pass
        raise


def maven_artifact_paths(
    cache_dir: Path | str,
    entry: dict[str, Any],
    *,
    maven_group: str = "baritone",
) -> dict[str, Path]:
    """Return local Maven repository layout paths for a runtime entry."""
    group = str(maven_group or "baritone").strip()
    artifact_id = str(entry["artifactId"]).strip()
    version = str(entry["version"]).strip()
    for label, tok in (("mavenGroup", group), ("artifactId", artifact_id), ("version", version)):
        if not tok or not _SAFE_MAVEN_TOKEN_RE.match(tok) or ".." in tok:
            raise CmaError(f"Unsafe Maven coordinate token for {label}: {tok!r}", code="baritone_runtimes_invalid")
    maven_root = Path(cache_dir).expanduser().resolve() / "maven"
    group_dir = maven_root.joinpath(*group.split("."))
    artifact_dir = group_dir / artifact_id
    version_dir = artifact_dir / version
    base_name = f"{artifact_id}-{version}"
    return {
        "mavenRoot": maven_root,
        "artifactDir": artifact_dir,
        "versionDir": version_dir,
        "jar": version_dir / f"{base_name}.jar",
        "pom": version_dir / f"{base_name}.pom",
        "metadata": artifact_dir / "maven-metadata.xml",
    }


def _render_pom(maven_group: str, artifact_id: str, version: str) -> str:
    return (
        '<?xml version="1.0" encoding="UTF-8"?>\n'
        '<project xmlns="http://maven.apache.org/POM/4.0.0">\n'
        "  <modelVersion>4.0.0</modelVersion>\n"
        f"  <groupId>{maven_group}</groupId>\n"
        f"  <artifactId>{artifact_id}</artifactId>\n"
        f"  <version>{version}</version>\n"
        "  <packaging>jar</packaging>\n"
        "</project>\n"
    )


def _read_existing_metadata_versions(metadata_path: Path) -> list[str]:
    if not metadata_path.is_file():
        return []
    try:
        tree = ET.parse(metadata_path)
        root = tree.getroot()
        versions: list[str] = []
        for elem in root.findall("./versioning/versions/version"):
            text = (elem.text or "").strip()
            if text:
                versions.append(text)
        return versions
    except (OSError, ET.ParseError):
        return []


def _render_maven_metadata(maven_group: str, artifact_id: str, versions: Sequence[str]) -> str:
    unique_versions: list[str] = []
    seen: set[str] = set()
    for v in versions:
        if v and v not in seen:
            seen.add(v)
            unique_versions.append(v)
    latest = unique_versions[-1]
    timestamp = datetime.now(timezone.utc).strftime("%Y%m%d%H%M%S")
    version_lines = "\n".join(f"      <version>{v}</version>" for v in unique_versions)
    return (
        '<?xml version="1.0" encoding="UTF-8"?>\n'
        "<metadata>\n"
        f"  <groupId>{maven_group}</groupId>\n"
        f"  <artifactId>{artifact_id}</artifactId>\n"
        "  <versioning>\n"
        f"    <latest>{latest}</latest>\n"
        f"    <release>{latest}</release>\n"
        "    <versions>\n"
        f"{version_lines}\n"
        "    </versions>\n"
        f"    <lastUpdated>{timestamp}</lastUpdated>\n"
        "  </versioning>\n"
        "</metadata>\n"
    )


def write_maven_layout(
    cache_dir: Path | str,
    entry: dict[str, Any],
    jar_source: Path | str | bytes | None = None,
    *,
    maven_group: str = "baritone",
    expected_sha256: str | None = None,
) -> dict[str, Any]:
    """Install a verified Baritone JAR into the local Maven cache with `.pom` and `maven-metadata.xml`.

    Skips rewriting the JAR if the destination already exists with the expected SHA-256.
    Uses unique `<file>.<pid>-<uuid>.part` staging files and atomic `os.replace`.
    """
    paths = maven_artifact_paths(cache_dir, entry, maven_group=maven_group)
    want_sha = (expected_sha256 or str(entry.get("sha256") or "")).strip().lower()
    jar_dst = paths["jar"]

    skipped_copy = False
    if jar_dst.is_file() and want_sha and sha256_file(jar_dst) == want_sha:
        skipped_copy = True
    elif jar_source is not None:
        if isinstance(jar_source, bytes):
            actual = sha256_bytes(jar_source)
            if want_sha and actual != want_sha:
                raise CmaError(
                    f"Baritone runtime SHA-256 mismatch for {jar_dst.name}: expected {want_sha}, got {actual}",
                    code="baritone_runtime_mismatch",
                    details={"expected": want_sha, "actual": actual},
                )
            inspect_runtime_jar(jar_source, label=jar_dst.name, strict=True)
            _atomic_write_bytes(jar_dst, jar_source)
        else:
            src_path = Path(jar_source).expanduser().resolve()
            if not src_path.is_file():
                raise CmaError(f"Baritone source JAR does not exist: {src_path}", code="baritone_runtime_missing")
            actual = sha256_file(src_path)
            if want_sha and actual != want_sha:
                raise CmaError(
                    f"Baritone runtime SHA-256 mismatch for {src_path.name}: expected {want_sha}, got {actual}",
                    code="baritone_runtime_mismatch",
                    details={"expected": want_sha, "actual": actual},
                )
            inspect_runtime_jar(src_path, label=src_path.name, strict=True)
            if src_path != jar_dst:
                _atomic_copy_file(src_path, jar_dst)
            else:
                skipped_copy = True
    elif not jar_dst.is_file():
        raise CmaError(f"Cached Baritone JAR not found: {jar_dst}", code="baritone_runtime_missing")

    actual_sha = sha256_file(jar_dst)
    if want_sha and actual_sha != want_sha:
        raise CmaError(
            f"Cached Baritone JAR SHA-256 mismatch for {jar_dst.name}: expected {want_sha}, got {actual_sha}",
            code="baritone_runtime_mismatch",
            details={"expected": want_sha, "actual": actual_sha},
        )

    artifact_id = str(entry["artifactId"]).strip()
    version = str(entry["version"]).strip()

    pom_text = _render_pom(maven_group, artifact_id, version)
    _atomic_write_bytes(paths["pom"], pom_text.encode("utf-8"))

    # Collect all cached versions for this artifact so ranged Maven resolution stays intact.
    versions = _read_existing_metadata_versions(paths["metadata"])
    if paths["artifactDir"].is_dir():
        for child in sorted(paths["artifactDir"].iterdir(), key=lambda p: p.name):
            if child.is_dir() and (child / f"{artifact_id}-{child.name}.jar").is_file():
                if child.name not in versions:
                    versions.append(child.name)
    if version not in versions:
        versions.append(version)

    metadata_text = _render_maven_metadata(maven_group, artifact_id, versions)
    _atomic_write_bytes(paths["metadata"], metadata_text.encode("utf-8"))

    return {
        "jarPath": str(jar_dst),
        "pomPath": str(paths["pom"]),
        "metadataPath": str(paths["metadata"]),
        "mavenRoot": str(paths["mavenRoot"]),
        "sha256": actual_sha,
        "sizeBytes": jar_dst.stat().st_size,
        "skippedCopy": skipped_copy,
    }


def _extract_toml_mod_ids(toml_text: str) -> list[str]:
    mod_ids: list[str] = []
    in_mods = False
    for raw_line in toml_text.splitlines():
        trimmed = raw_line.strip()
        if not trimmed or trimmed.startswith("#"):
            continue
        if _TOML_MODS_HDR_RE.match(trimmed):
            in_mods = True
            continue
        if _TOML_ANY_HDR_RE.match(trimmed):
            in_mods = False
            continue
        if in_mods:
            m = _TOML_MOD_ID_RE.match(trimmed)
            if m:
                mod_ids.append(m.group(1).strip())
    return mod_ids


def _is_native_entry(norm_lower: str) -> bool:
    if norm_lower.endswith(_NATIVE_EXTS):
        return True
    return bool(_SO_VERSIONED_RE.search(norm_lower))


def inspect_runtime_jar(
    jar_source: Path | str | bytes,
    *,
    label: str | None = None,
    strict: bool = True,
) -> dict[str, Any]:
    """Inspect a Baritone runtime JAR and reject natives, `dev/babbaj/`, and inner nested JARs."""
    display = label or (str(jar_source) if not isinstance(jar_source, bytes) else "<bytes>")
    try:
        if isinstance(jar_source, bytes):
            zf = zipfile.ZipFile(io.BytesIO(jar_source), "r")
        else:
            p = Path(jar_source).expanduser().resolve()
            if not p.is_file():
                raise CmaError(f"Baritone runtime JAR does not exist: {p}", code="baritone_runtime_missing")
            zf = zipfile.ZipFile(p, "r")
    except zipfile.BadZipFile as exc:
        raise CmaError(f"Invalid or corrupt Baritone JAR archive: {display}", code="invalid_jar") from exc

    natives: list[str] = []
    babbaj_entries: list[str] = []
    inner_nested_jars: list[str] = []
    non_baritone_packages: set[str] = set()
    mod_ids: list[str] = []
    has_baritone_classes = False
    has_baritone_mixins = False

    with zf:
        names = zf.namelist()
        for raw_name in names:
            norm = raw_name.replace("\\", "/").lstrip("/")
            if not norm or norm.endswith("/"):
                continue
            low = norm.lower()

            if _is_native_entry(low):
                natives.append(norm)

            if low.startswith("dev/babbaj/") or "/dev/babbaj/" in low:
                babbaj_entries.append(norm)

            if low.startswith("meta-inf/jars/") or (low.startswith("meta-inf/jarjar/") and low.endswith(".jar")):
                inner_nested_jars.append(norm)

            if low.startswith("baritone/") and low.endswith(".class"):
                has_baritone_classes = True
            elif low.endswith(".class") and not low.startswith("meta-inf/"):
                top_pkg = norm.split("/", 1)[0]
                if top_pkg != "baritone":
                    non_baritone_packages.add(top_pkg)

            if low == "mixins.baritone.json":
                has_baritone_mixins = True

        if "fabric.mod.json" in names:
            try:
                fmod = json.loads(zf.read("fabric.mod.json").decode("utf-8", errors="replace"))
                if isinstance(fmod, dict) and isinstance(fmod.get("id"), str) and fmod["id"].strip():
                    mod_ids.append(fmod["id"].strip())
            except json.JSONDecodeError:
                pass
        for toml_entry in ("META-INF/mods.toml", "META-INF/neoforge.mods.toml"):
            if toml_entry in names:
                text = zf.read(toml_entry).decode("utf-8", errors="replace")
                mod_ids.extend(_extract_toml_mod_ids(text))

    violations: list[str] = []
    if natives:
        violations.append(f"prohibited native library entries: {', '.join(sorted(natives)[:5])}")
    if babbaj_entries:
        violations.append(f"prohibited dev/babbaj entries: {', '.join(sorted(babbaj_entries)[:5])}")
    if inner_nested_jars:
        violations.append(f"prohibited inner nested JAR entries: {', '.join(sorted(inner_nested_jars)[:5])}")

    result: dict[str, Any] = {
        "clean": len(violations) == 0,
        "natives": sorted(natives),
        "babbajEntries": sorted(babbaj_entries),
        "innerNestedJars": sorted(inner_nested_jars),
        "modIds": sorted(set(mod_ids)),
        "hasBaritoneClasses": has_baritone_classes,
        "hasBaritoneMixins": has_baritone_mixins,
        "nonBaritoneTopPackages": sorted(non_baritone_packages),
        "violations": violations,
    }

    if strict and violations:
        raise CmaError(
            f"Baritone runtime JAR {display} failed content inspection: {'; '.join(violations)}",
            code="prohibited_native_or_pathfinder",
            details=result,
        )
    return result


def _is_baritone_nested_jar(entry_path: str, nested_bytes: bytes) -> tuple[bool, dict[str, Any] | None]:
    """Return (is_baritone, inspection_or_None) for a nested JAR inside a CMA mod JAR."""
    base_lower = Path(entry_path).name.lower()
    name_matches = "baritone" in base_lower or "baritoe" in base_lower
    try:
        inspection = inspect_runtime_jar(nested_bytes, label=entry_path, strict=False)
    except CmaError:
        return name_matches, None
    mod_ids_lower = {m.lower() for m in inspection["modIds"]}
    content_matches = (
        inspection["hasBaritoneClasses"]
        or inspection["hasBaritoneMixins"]
        or bool(mod_ids_lower & _BARITONE_MOD_IDS)
    )
    return (name_matches or content_matches), inspection


def _parse_declared_nested_jars(
    zf: zipfile.ZipFile, loader: str
) -> tuple[bool, list[str], dict[str, dict[str, str]]]:
    """Return (metadata_present, normalized_declared_paths, declared_version_info) for Fabric or Forge/NeoForge."""
    names = set(zf.namelist())
    if loader == "fabric":
        if "fabric.mod.json" not in names:
            return False, [], {}
        try:
            fmod = json.loads(zf.read("fabric.mod.json").decode("utf-8", errors="replace"))
        except json.JSONDecodeError as exc:
            raise CmaError(f"Invalid fabric.mod.json: {exc}", code="invalid_metadata") from exc
        raw_jars = fmod.get("jars")
        if not isinstance(raw_jars, list):
            return True, [], {}
        declared: list[str] = []
        for item in raw_jars:
            if isinstance(item, dict) and isinstance(item.get("file"), str) and item["file"].strip():
                declared.append(item["file"].strip().replace("\\", "/").lstrip("/"))
        return True, declared, {}

    # Forge / NeoForge JarJar metadata
    if "META-INF/jarjar/metadata.json" not in names:
        return False, [], {}
    try:
        meta = json.loads(zf.read("META-INF/jarjar/metadata.json").decode("utf-8", errors="replace"))
    except json.JSONDecodeError as exc:
        raise CmaError(f"Invalid META-INF/jarjar/metadata.json: {exc}", code="baritone_metadata_mismatch") from exc
    if not isinstance(meta, dict):
        raise CmaError("META-INF/jarjar/metadata.json must be a JSON object.", code="baritone_metadata_mismatch")
    raw_jars = meta.get("jars")
    if not isinstance(raw_jars, list):
        return True, [], {}
    declared = []
    version_info: dict[str, dict[str, str]] = {}
    for item in raw_jars:
        if isinstance(item, dict) and isinstance(item.get("path"), str) and item["path"].strip():
            norm_path = item["path"].strip().replace("\\", "/").lstrip("/")
            declared.append(norm_path)
            ver_obj = item.get("version")
            if isinstance(ver_obj, dict):
                info: dict[str, str] = {}
                if isinstance(ver_obj.get("artifactVersion"), str) and ver_obj["artifactVersion"].strip():
                    info["artifactVersion"] = ver_obj["artifactVersion"].strip()
                if isinstance(ver_obj.get("range"), str) and ver_obj["range"].strip():
                    info["range"] = ver_obj["range"].strip()
                if info:
                    version_info[norm_path] = info
    return True, declared, version_info


def verify_nested_baritone(
    cma_jar: Path | str,
    mc_version: str,
    loader: str,
    *,
    is_root: bool = False,
    repo_root: Path | str | None = None,
    runtimes_path: Path | str | None = None,
    runtimes_data: dict[str, Any] | None = None,
    allow_unpinned: bool = False,
) -> dict[str, Any]:
    """Verify the nested Baritone runtime inside a CMA mod JAR.

    Enforces:
      - Metadata `jars` entry (`fabric.mod.json` `jars[].file` or `META-INF/jarjar/metadata.json` `jars[].path`)
        matches the actual hashed nested zip entry.
      - Exactly one Baritone nested JAR (or zero when `kind == "not-embedded"`).
      - No `.dll`/`.so`/`.dylib`/`.jnilib` natives, `dev/babbaj/` classes, or inner nested JARs.
      - When `runtimes.json` is available: exact SHA-256 and nested filename match the pinned target entry.
    """
    jar_path = Path(cma_jar).expanduser().resolve()
    if not jar_path.is_file():
        raise CmaError(f"JAR file does not exist: {jar_path}", code="jar_missing")

    ldr = loader.strip().lower()
    target_key = "root-1.18.2/forge" if is_root else f"{mc_version.strip()}/{ldr}"

    manifest_data: dict[str, Any] | None = runtimes_data
    if manifest_data is None:
        if runtimes_path is not None:
            manifest_data = load_runtimes(runtimes_path=runtimes_path)
        elif repo_root is not None:
            cand = resolve_runtimes_path(repo_root)
            if cand is not None and cand.is_file():
                manifest_data = load_runtimes(runtimes_path=cand)

    pinned_entry: dict[str, Any] | None = None
    if manifest_data is not None:
        targets = manifest_data.get("targets") or {}
        if target_key not in targets:
            raise CmaError(
                f"Target '{target_key}' is not declared in Baritone runtimes.json.",
                code="baritone_target_unknown",
                details={"targetKey": target_key},
            )
        pinned_entry = targets[target_key]
    elif not allow_unpinned:
        raise CmaError(
            f"Cannot verify pinned Baritone runtime for '{target_key}': third_party/baritone/runtimes.json "
            "was not found. Pass --repo / --runtimes, or pass --allow-unpinned to skip pin verification.",
            code="baritone_runtimes_missing",
            details={"targetKey": target_key},
        )

    try:
        zf = zipfile.ZipFile(jar_path, "r")
    except zipfile.BadZipFile as exc:
        raise CmaError(f"Invalid or corrupt ZIP/JAR archive: {jar_path}", code="invalid_jar") from exc

    with zf:
        raw_names = zf.namelist()
        norm_to_raw: dict[str, str] = {}
        for raw in raw_names:
            norm = raw.replace("\\", "/").lstrip("/")
            if norm and not norm.endswith("/"):
                norm_to_raw[norm] = raw

        meta_present, declared_paths, declared_versions = _parse_declared_nested_jars(zf, ldr)

        # Candidate nested JAR entries: all .jar under META-INF/jars/ or META-INF/jarjar/ plus declared paths.
        candidate_paths: set[str] = set()
        for norm in norm_to_raw:
            low = norm.lower()
            if low.endswith(".jar") and (low.startswith("meta-inf/jars/") or low.startswith("meta-inf/jarjar/")):
                candidate_paths.add(norm)
        for decl in declared_paths:
            if decl in norm_to_raw:
                candidate_paths.add(decl)

        baritone_matches: list[tuple[str, bytes, dict[str, Any] | None]] = []
        for cand in sorted(candidate_paths):
            nested_bytes = zf.read(norm_to_raw[cand])
            is_bar, insp = _is_baritone_nested_jar(cand, nested_bytes)
            if is_bar:
                baritone_matches.append((cand, nested_bytes, insp))

        # Check for dangling Baritone declarations in metadata that point to missing zip entries.
        dangling_baritone_decl = [
            d for d in declared_paths if d not in norm_to_raw and ("baritone" in d.lower() or "baritoe" in d.lower())
        ]

        # Honor kind == "not-embedded" opt-out strictly.
        if pinned_entry is not None and pinned_entry.get("kind") == "not-embedded":
            if baritone_matches or dangling_baritone_decl:
                found = [m[0] for m in baritone_matches] + dangling_baritone_decl
                raise CmaError(
                    f"{jar_path.name}: target '{target_key}' is configured as kind='not-embedded' "
                    f"but embeds or declares Baritone JAR(s): {', '.join(found)}.",
                    code="baritone_runtime_mismatch",
                    details={"targetKey": target_key, "found": found},
                )
            return {
                "verified": True,
                "targetKey": target_key,
                "kind": "not-embedded",
                "embedded": False,
                "reason": str(pinned_entry.get("reason", "")),
                "nestedEntry": None,
                "nestedFile": None,
                "nestedSizeBytes": 0,
                "nestedSha256": None,
                "metadataDeclared": False,
                "pinVerified": True,
                "inspection": None,
            }

        # Require nested Baritone presence.
        if not baritone_matches:
            if is_root:
                raise CmaError(
                    f"Root Forge JAR {jar_path.name} is missing Baritone nested JarJar entry "
                    "(expected META-INF/jarjar/metadata.json and META-INF/jarjar/baritone-*.jar).",
                    code="missing_baritone_jarjar",
                    details={"targetKey": target_key},
                )
            raise CmaError(
                f"CMA {ldr} JAR {jar_path.name} ({target_key}) is missing a nested Baritone runtime JAR.",
                code="missing_baritone_nested",
                details={"targetKey": target_key},
            )

        # Require exactly one Baritone nested runtime.
        if len(baritone_matches) > 1:
            found_paths = [m[0] for m in baritone_matches]
            raise CmaError(
                f"{jar_path.name} ({target_key}) contains multiple nested Baritone runtimes: {', '.join(found_paths)}.",
                code="multiple_baritone_runtimes",
                details={"targetKey": target_key, "entries": found_paths},
            )

        nested_entry, nested_bytes, _ = baritone_matches[0]

        # Metadata cross-check: declared path must match the hashed nested zip entry.
        if ldr in ("forge", "neoforge") and not meta_present:
            err_code = "missing_baritone_jarjar" if is_root else "baritone_metadata_mismatch"
            raise CmaError(
                f"{jar_path.name} ({target_key}) embeds {nested_entry} but is missing META-INF/jarjar/metadata.json.",
                code=err_code,
                details={"targetKey": target_key, "nestedEntry": nested_entry},
            )

        if nested_entry not in declared_paths:
            meta_file = "fabric.mod.json jars[]" if ldr == "fabric" else "META-INF/jarjar/metadata.json jars[]"
            raise CmaError(
                f"{jar_path.name} ({target_key}): nested Baritone entry '{nested_entry}' is not declared in {meta_file} "
                f"(declared: {declared_paths}).",
                code="baritone_metadata_mismatch",
                details={"targetKey": target_key, "nestedEntry": nested_entry, "declared": declared_paths},
            )

        if dangling_baritone_decl:
            raise CmaError(
                f"{jar_path.name} ({target_key}): metadata declares missing Baritone entry(s): {', '.join(dangling_baritone_decl)}.",
                code="baritone_metadata_mismatch",
                details={"targetKey": target_key, "dangling": dangling_baritone_decl},
            )

        # Enforce LGPLv3 §4(b) license notice packaging inside the outer CMA JAR.
        required_licenses = (
            "META-INF/licenses/cma-GPL-3.0.txt",
            "META-INF/licenses/baritone-LGPL-3.0-or-later.txt",
        )
        missing_licenses = [lic for lic in required_licenses if lic not in norm_to_raw]
        if missing_licenses:
            raise CmaError(
                f"{jar_path.name} ({target_key}) is missing required license file(s): {', '.join(missing_licenses)}.",
                code="missing_license_notice",
                details={"targetKey": target_key, "missingLicenses": missing_licenses},
            )

        # Strict content inspection of the nested Baritone JAR (natives, dev/babbaj, inner JiJ).
        inspection = inspect_runtime_jar(nested_bytes, label=f"{jar_path.name}!/{nested_entry}", strict=True)

        nested_file = Path(nested_entry).name
        nested_sha = sha256_bytes(nested_bytes)

        # Reject renamed nested Baritone JARs even before pin check if filename omits 'baritone'.
        if "baritone" not in nested_file.lower():
            raise CmaError(
                f"{jar_path.name} ({target_key}): nested Baritone JAR was renamed to '{nested_file}'.",
                code="baritone_runtime_mismatch",
                details={"targetKey": target_key, "nestedEntry": nested_entry, "nestedFile": nested_file},
            )

        # Enforce pinned filename and SHA-256 when runtimes.json is available.
        if pinned_entry is not None:
            expected_file = str(pinned_entry.get("file") or "").strip()
            if expected_file and nested_file != expected_file:
                raise CmaError(
                    f"{jar_path.name} ({target_key}): nested Baritone filename '{nested_file}' "
                    f"does not match pinned '{expected_file}'.",
                    code="baritone_runtime_mismatch",
                    details={
                        "targetKey": target_key,
                        "expectedFile": expected_file,
                        "actualFile": nested_file,
                    },
                )
            expected_sha = str(pinned_entry.get("sha256") or "").strip().lower()
            if expected_sha and nested_sha != expected_sha:
                raise CmaError(
                    f"{jar_path.name} ({target_key}): nested Baritone SHA-256 {nested_sha} "
                    f"does not match pinned {expected_sha}.",
                    code="baritone_runtime_mismatch",
                    details={
                        "targetKey": target_key,
                        "expectedSha256": expected_sha,
                        "actualSha256": nested_sha,
                    },
                )
            expected_ver = str(pinned_entry.get("version") or "").strip()
            if ldr in ("forge", "neoforge") and expected_ver:
                meta_ver = declared_versions.get(nested_entry, {}).get("artifactVersion", "")
                if not meta_ver or meta_ver != expected_ver:
                    raise CmaError(
                        f"{jar_path.name} ({target_key}): META-INF/jarjar/metadata.json declares artifactVersion "
                        f"'{meta_ver or '<missing>'}', expected pinned '{expected_ver}'.",
                        code="baritone_metadata_mismatch",
                        details={
                            "targetKey": target_key,
                            "expectedVersion": expected_ver,
                            "actualArtifactVersion": meta_ver,
                        },
                    )

    return {
        "verified": True,
        "targetKey": target_key,
        "kind": str(pinned_entry.get("kind")) if pinned_entry else None,
        "embedded": True,
        "nestedEntry": nested_entry,
        "nestedFile": nested_file,
        "nestedSizeBytes": len(nested_bytes),
        "nestedSha256": nested_sha,
        "metadataDeclared": True,
        "pinVerified": pinned_entry is not None,
        "inspection": inspection,
    }


def _download_verified_to_cache(
    url: str,
    cache_dir: Path,
    entry: dict[str, Any],
    *,
    maven_group: str,
    urlopen_fn: Callable[..., Any] | None = None,
) -> dict[str, Any]:
    parsed = urllib.parse.urlsplit(url)
    if urlopen_fn is None and parsed.scheme.lower() != "https":
        raise CmaError(
            f"Refusing non-HTTPS Baritone runtime download URL: {url}",
            code="baritone_download_unsafe",
        )

    paths = maven_artifact_paths(cache_dir, entry, maven_group=maven_group)
    jar_dst = paths["jar"]
    jar_dst.parent.mkdir(parents=True, exist_ok=True)
    part_path = _unique_part_path(jar_dst)
    expected_sha = str(entry["sha256"]).strip().lower()

    opener = urlopen_fn or urllib.request.urlopen
    req = urllib.request.Request(url, headers={"User-Agent": "CodexMinecraftAugment-CLI/1.0"})
    try:
        h = hashlib.sha256()
        with opener(req, timeout=60) as resp, part_path.open("wb") as out_fh:
            while True:
                chunk = resp.read(65536)
                if not chunk:
                    break
                h.update(chunk)
                out_fh.write(chunk)
        actual_sha = h.hexdigest().lower()
        if actual_sha != expected_sha:
            raise CmaError(
                f"Downloaded Baritone runtime SHA-256 mismatch for {entry['file']}: "
                f"expected {expected_sha}, got {actual_sha}.",
                code="baritone_runtime_mismatch",
                details={"url": url, "expected": expected_sha, "actual": actual_sha},
            )
        inspect_runtime_jar(part_path, label=entry["file"], strict=True)
        os.replace(str(part_path), str(jar_dst))
    except BaseException:
        try:
            part_path.unlink(missing_ok=True)
        except OSError:
            pass
        if isinstance(sys.exc_info()[1], (urllib.error.URLError, OSError)) and not isinstance(
            sys.exc_info()[1], CmaError
        ):
            exc = sys.exc_info()[1]
            raise CmaError(
                f"Failed to download Baritone runtime from {url}: {exc}",
                code="baritone_download_failed",
            ) from exc
        raise

    layout = write_maven_layout(cache_dir, entry, jar_source=None, maven_group=maven_group, expected_sha256=expected_sha)
    layout["url"] = url
    return layout


def ensure_runtime(
    target: str,
    *,
    repo_root: Path | str | None = None,
    runtimes_path: Path | str | None = None,
    cache_dir: Path | str | None = None,
    shadow_workspace: Path | str | None = None,
    mirror_dir: Path | str | None = None,
    offline: bool = False,
    urlopen_fn: Callable[..., Any] | None = None,
) -> dict[str, Any]:
    """Ensure a pinned Baritone runtime for `target` is verified and ready in the external cache."""
    data = load_runtimes(repo_root=repo_root, runtimes_path=runtimes_path)
    targets = data["targets"]
    if target not in targets:
        raise CmaError(
            f"Unknown Baritone runtime target '{target}'. Available: {', '.join(sorted(targets))}",
            code="baritone_target_unknown",
            details={"target": target},
        )
    entry = targets[target]
    kind = str(entry["kind"])
    maven_group = str(data.get("mavenGroup", "baritone"))
    resolved_cache = resolve_cache_dir(cache_dir, shadow_workspace=shadow_workspace)

    if kind == "not-embedded":
        return {
            "target": target,
            "kind": "not-embedded",
            "status": "not_embedded",
            "embedded": False,
            "reason": str(entry.get("reason", "")),
            "cacheDir": str(resolved_cache),
            "verified": True,
        }

    expected_sha = str(entry["sha256"]).strip().lower()

    if kind == "vendored":
        base_root = Path(repo_root).expanduser().resolve() if repo_root else (
            Path(runtimes_path).expanduser().resolve().parents[2] if runtimes_path else None
        )
        if base_root is None:
            raise UsageError("repo_root is required to verify vendored Baritone runtime.")
        vendored_jar = (base_root / str(entry["path"]) / str(entry["file"])).resolve()
        if not vendored_jar.is_file():
            raise CmaError(
                f"Vendored Baritone JAR missing: {vendored_jar}",
                code="baritone_runtime_missing",
            )
        actual_sha = sha256_file(vendored_jar)
        if actual_sha != expected_sha:
            raise CmaError(
                f"Vendored Baritone JAR SHA-256 mismatch for {vendored_jar.name}: "
                f"expected {expected_sha}, got {actual_sha}.",
                code="baritone_runtime_mismatch",
                details={"expected": expected_sha, "actual": actual_sha},
            )
        inspection = inspect_runtime_jar(vendored_jar, label=vendored_jar.name, strict=True)
        return {
            "target": target,
            "kind": "vendored",
            "status": "vendored",
            "embedded": True,
            "jarPath": str(vendored_jar),
            "sha256": actual_sha,
            "cacheDir": str(resolved_cache),
            "verified": True,
            "inspection": inspection,
        }

    # release or source-build: check cache first.
    paths = maven_artifact_paths(resolved_cache, entry, maven_group=maven_group)
    cached_jar = paths["jar"]
    if cached_jar.is_file():
        actual_sha = sha256_file(cached_jar)
        if actual_sha == expected_sha:
            inspect_runtime_jar(cached_jar, label=cached_jar.name, strict=True)
            layout = write_maven_layout(
                resolved_cache,
                entry,
                jar_source=None,
                maven_group=maven_group,
                expected_sha256=expected_sha,
            )
            return {
                "target": target,
                "kind": kind,
                "status": "cached",
                "embedded": True,
                "cacheDir": str(resolved_cache),
                "verified": True,
                **layout,
            }
        raise CmaError(
            f"Cached Baritone JAR SHA-256 mismatch for '{target}' ({cached_jar}): "
            f"expected {expected_sha}, got {actual_sha}. Remove the corrupt file and re-run ensure.",
            code="baritone_runtime_mismatch",
            details={"target": target, "path": str(cached_jar), "expected": expected_sha, "actual": actual_sha},
        )

    # Check durable local mirror (<shadow_workspace>/artifacts/baritone-mirror/<file> or explicit mirror_dir).
    resolved_mirror: Path | None = None
    if mirror_dir is not None and str(mirror_dir).strip():
        resolved_mirror = Path(mirror_dir).expanduser().resolve()
    elif shadow_workspace is not None and str(shadow_workspace).strip():
        resolved_mirror = (Path(shadow_workspace).expanduser() / "artifacts" / "baritone-mirror").resolve()
    if resolved_mirror is not None:
        mirror_candidate = resolved_mirror / str(entry["file"])
        if mirror_candidate.is_file() and sha256_file(mirror_candidate) == expected_sha:
            layout = write_maven_layout(
                resolved_cache,
                entry,
                jar_source=mirror_candidate,
                maven_group=maven_group,
                expected_sha256=expected_sha,
            )
            return {
                "target": target,
                "kind": kind,
                "status": "mirrored",
                "embedded": True,
                "cacheDir": str(resolved_cache),
                "mirrorSource": str(mirror_candidate),
                "verified": True,
                **layout,
            }

    if kind == "release":
        if offline:
            raise CmaError(
                f"Baritone release runtime for '{target}' is not cached and offline mode is enabled.",
                code="baritone_runtime_offline",
                details={"target": target, "cacheDir": str(resolved_cache)},
            )
        url = str(entry.get("url") or "").strip()
        if not url:
            template = str(data.get("releaseUrlTemplate") or "").strip()
            if not template:
                raise CmaError(
                    f"No download URL or releaseUrlTemplate for release target '{target}'.",
                    code="baritone_runtimes_invalid",
                )
            url = template.format(tag=entry.get("tag", ""), file=entry["file"])
        layout = _download_verified_to_cache(
            url,
            resolved_cache,
            entry,
            maven_group=maven_group,
            urlopen_fn=urlopen_fn,
        )
        return {
            "target": target,
            "kind": "release",
            "status": "downloaded",
            "embedded": True,
            "cacheDir": str(resolved_cache),
            "verified": True,
            **layout,
        }

    # source-build: optional remote mirrorUrlTemplate if configured and online, else instruct build.
    mirror_tpl = data.get("mirrorUrlTemplate")
    if isinstance(mirror_tpl, str) and mirror_tpl.strip() and not offline:
        url = mirror_tpl.format(
            target=target,
            file=entry["file"],
            version=entry["version"],
            artifactId=entry["artifactId"],
        )
        layout = _download_verified_to_cache(
            url,
            resolved_cache,
            entry,
            maven_group=maven_group,
            urlopen_fn=urlopen_fn,
        )
        return {
            "target": target,
            "kind": "source-build",
            "status": "downloaded_mirror",
            "embedded": True,
            "cacheDir": str(resolved_cache),
            "verified": True,
            **layout,
        }

    raise CmaError(
        f"Baritone source-build runtime for '{target}' is not in cache ({cached_jar}). "
        f"Build from source with: cma targets baritone build --target {target}",
        code="baritone_runtime_offline" if offline else "baritone_runtime_missing",
        details={"target": target, "cacheDir": str(resolved_cache), "expectedJar": str(cached_jar)},
    )


def verify_cache(
    target: str | None = None,
    *,
    repo_root: Path | str | None = None,
    runtimes_path: Path | str | None = None,
    cache_dir: Path | str | None = None,
    shadow_workspace: Path | str | None = None,
) -> dict[str, Any]:
    """Verify one or all targets in the cache / vendored directory without downloading."""
    data = load_runtimes(repo_root=repo_root, runtimes_path=runtimes_path)
    targets = data["targets"]
    keys = [target] if target else sorted(targets.keys())
    results: list[dict[str, Any]] = []
    failures: list[dict[str, Any]] = []

    for key in keys:
        try:
            res = ensure_runtime(
                key,
                repo_root=repo_root,
                runtimes_path=runtimes_path,
                cache_dir=cache_dir,
                shadow_workspace=shadow_workspace,
                offline=True,
            )
            results.append(res)
        except CmaError as exc:
            failures.append({"target": key, "code": exc.error_code, "error": str(exc)})

    return {
        "valid": len(failures) == 0,
        "checked": len(keys),
        "okCount": len(results),
        "failureCount": len(failures),
        "results": results,
        "failures": failures,
        "cacheDir": str(resolve_cache_dir(cache_dir, shadow_workspace=shadow_workspace)),
    }


def list_runtimes(
    *,
    repo_root: Path | str | None = None,
    runtimes_path: Path | str | None = None,
    cache_dir: Path | str | None = None,
    shadow_workspace: Path | str | None = None,
) -> dict[str, Any]:
    """List all Baritone targets from `runtimes.json` with cache presence status."""
    data = load_runtimes(repo_root=repo_root, runtimes_path=runtimes_path)
    resolved_cache = resolve_cache_dir(cache_dir, shadow_workspace=shadow_workspace)
    maven_group = str(data.get("mavenGroup", "baritone"))
    rows: list[dict[str, Any]] = []

    for key in sorted(data["targets"].keys()):
        entry = data["targets"][key]
        kind = str(entry["kind"])
        cached = False
        jar_path_str: str | None = None
        if kind == "vendored" and repo_root is not None:
            vp = (Path(repo_root).expanduser() / str(entry["path"]) / str(entry["file"])).resolve()
            cached = vp.is_file()
            jar_path_str = str(vp)
        elif kind in ("release", "source-build"):
            paths = maven_artifact_paths(resolved_cache, entry, maven_group=maven_group)
            cached = paths["jar"].is_file()
            jar_path_str = str(paths["jar"])
        rows.append(
            {
                "target": key,
                "kind": kind,
                "repo": entry.get("repo"),
                "commit": entry.get("commit"),
                "version": entry.get("version"),
                "file": entry.get("file"),
                "sha256": entry.get("sha256"),
                "patches": entry.get("patches", []),
                "cached": cached,
                "jarPath": jar_path_str,
            }
        )

    return {
        "schemaVersion": data["schemaVersion"],
        "license": data["license"],
        "cacheDir": str(resolved_cache),
        "count": len(rows),
        "targets": rows,
    }


def _resolve_init_script_arg(raw_path: str, repo_root: Path) -> str:
    """Resolve `<CMA_REPO>/...` or repo-relative `--init-script` paths against `repo_root`."""
    text = raw_path.strip()
    if "<CMA_REPO>" in text:
        rel_part = text.replace("<CMA_REPO>", "").lstrip("/\\")
        return str((repo_root / rel_part).resolve())
    p = Path(text)
    if not p.is_absolute():
        cand = (repo_root / p).resolve()
        if cand.is_file() or text.replace("\\", "/").startswith("third_party/"):
            return str(cand)
    return text


def _resolve_recipe_command(
    recipe: str,
    repo_root: Path,
    *,
    src_dir: Path | None = None,
    windows: bool | None = None,
) -> list[str]:
    """Parse a Baritone `buildRecipe` string, normalize gradlew for the host OS, and resolve `--init-script` paths."""
    is_win = (os.name == "nt") if windows is None else bool(windows)
    tokens = shlex.split(recipe, posix=True)
    resolved: list[str] = []
    idx = 0
    while idx < len(tokens):
        tok = tokens[idx]
        if idx == 0 and tok in ("./gradlew", "gradlew", ".\\gradlew.bat", "gradlew.bat"):
            wrapper_name = "gradlew.bat" if is_win else "gradlew"
            resolved.append(str((src_dir / wrapper_name).resolve()) if src_dir is not None else wrapper_name)
            idx += 1
            continue
        if tok in ("--init-script", "-I") and idx + 1 < len(tokens):
            resolved.append(tok)
            resolved.append(_resolve_init_script_arg(tokens[idx + 1], repo_root))
            idx += 2
            continue
        if tok.startswith("--init-script="):
            resolved.append("--init-script=" + _resolve_init_script_arg(tok.split("=", 1)[1], repo_root))
            idx += 1
            continue
        if tok.startswith("-I="):
            resolved.append("-I=" + _resolve_init_script_arg(tok.split("=", 1)[1], repo_root))
            idx += 1
            continue
        if "<CMA_REPO>" in tok:
            resolved.append(_resolve_init_script_arg(tok, repo_root))
            idx += 1
            continue
        resolved.append(tok)
        idx += 1
    return resolved


def _find_built_baritone_jars(src_dir: Path, artifact_id: str) -> list[Path]:
    """Scan both `dist/` and `build/` under a Baritone source checkout for the target artifact JAR."""
    artifact_prefix = f"{artifact_id}-"
    found: list[Path] = []
    seen: set[Path] = set()
    for out_root in (src_dir / "dist", src_dir / "build"):
        if not out_root.is_dir():
            continue
        for p in sorted(out_root.rglob("*.jar")):
            if (
                p.name.startswith(artifact_prefix)
                and not p.name.endswith(("-sources.jar", "-javadoc.jar", "-dev.jar"))
                and p not in seen
            ):
                seen.add(p)
                found.append(p)
    return found


def build_runtime_from_source(
    target: str,
    *,
    repo_root: Path | str,
    shadow_workspace: Path | str,
    runtimes_path: Path | str | None = None,
    cache_dir: Path | str | None = None,
    dry_run: bool = False,
) -> dict[str, Any]:
    """Build a `kind == "source-build"` Baritone runtime from its pinned commit and patches."""
    data = load_runtimes(repo_root=repo_root, runtimes_path=runtimes_path)
    targets = data["targets"]
    if target not in targets:
        raise CmaError(f"Unknown Baritone runtime target '{target}'.", code="baritone_target_unknown")
    entry = targets[target]
    if entry.get("kind") != "source-build":
        raise UsageError(
            f"Target '{target}' has kind='{entry.get('kind')}', not 'source-build'. Use `cma targets baritone ensure`."
        )

    repo_slug = str(entry["repo"])
    commit = str(entry["commit"])
    branch = str(entry["branch"])
    recipe = str(entry["buildRecipe"])
    jdk_major = int(entry["buildJdk"])
    patches = list(entry.get("patches") or [])
    resolved_cache = resolve_cache_dir(cache_dir, shadow_workspace=shadow_workspace)
    repo_root_path = Path(repo_root).expanduser().resolve()
    sw_path = Path(shadow_workspace).expanduser().resolve()

    safe_slug = re.sub(r"[^A-Za-z0-9._-]+", "-", repo_slug).strip("-")
    src_dir = sw_path / "cache" / "baritone-src" / f"{safe_slug}-{commit[:7]}"
    gradle_home = sw_path / "temp" / "gradle-home-baritone-src"
    patches_dir = repo_root_path / "third_party" / "baritone" / "patches"

    verify_build_init_script(data, repo_root_path)
    cmd = _resolve_recipe_command(recipe, repo_root_path, src_dir=src_dir)

    bundle_file_name = str(entry.get("sourceBundleFile") or "").strip()
    bundle_expected_sha = str(entry.get("sourceBundleSha256") or "").strip().lower()
    bundle_path = (sw_path / "artifacts" / "baritone-sources" / bundle_file_name) if bundle_file_name else None
    using_bundle = bool(bundle_path is not None and bundle_path.is_file())

    patch_files = [patches_dir / (p if p.endswith(".patch") else f"{p}.patch") for p in patches]
    for pf in patch_files:
        if not pf.is_file():
            raise CmaError(f"Required Baritone patch file not found: {pf}", code="baritone_patch_missing")

    from .targets import find_jdks

    jdks = find_jdks(sw_path)
    selected_jdk = next((j for j in jdks if j["major"] == jdk_major), None)
    if selected_jdk is None and not dry_run:
        raise CmaError(
            f"JDK {jdk_major} is required to build Baritone target '{target}'.",
            code="jdk_missing",
        )

    plan = {
        "target": target,
        "repo": repo_slug,
        "branch": branch,
        "commit": commit,
        "sourceBundle": str(bundle_path) if using_bundle else None,
        "srcDir": str(src_dir),
        "gradleUserHome": str(gradle_home),
        "buildJdk": jdk_major,
        "javaHome": selected_jdk["home"] if selected_jdk else f"(missing JDK {jdk_major})",
        "patches": [str(pf) for pf in patch_files],
        "buildRecipe": recipe,
        "resolvedCommand": cmd,
        "cacheDir": str(resolved_cache),
    }
    if dry_run:
        return {"dryRun": True, **plan}

    assert selected_jdk is not None
    src_dir.parent.mkdir(parents=True, exist_ok=True)
    gradle_home.mkdir(parents=True, exist_ok=True)

    clone_url = f"https://github.com/{repo_slug}.git"
    if using_bundle and bundle_path is not None:
        if bundle_expected_sha:
            actual_bundle_sha = sha256_file(bundle_path)
            if actual_bundle_sha != bundle_expected_sha:
                raise CmaError(
                    f"Durable Baritone source bundle SHA-256 mismatch for {bundle_path.name}: "
                    f"expected {bundle_expected_sha}, got {actual_bundle_sha}.",
                    code="baritone_bundle_mismatch",
                )
        if not (src_dir / ".git").exists():
            res = subprocess.run(
                ["git", "clone", str(bundle_path), str(src_dir)],
                stdin=subprocess.DEVNULL,
                check=False,
            )
            if res.returncode != 0:
                raise CmaError(
                    f"git clone from bundle failed for {bundle_path} (exit {res.returncode}).",
                    code="baritone_build_failed",
                )
        git_prep_steps: tuple[list[str], ...] = (
            ["git", "-C", str(src_dir), "reset", "--hard"],
            ["git", "-C", str(src_dir), "clean", "-fd"],
            ["git", "-C", str(src_dir), "checkout", "--force", commit],
        )
    else:
        if not (src_dir / ".git").exists():
            res = subprocess.run(
                ["git", "clone", "--no-tags", "--branch", branch, clone_url, str(src_dir)],
                stdin=subprocess.DEVNULL,
                check=False,
            )
            if res.returncode != 0:
                raise CmaError(f"git clone failed for {clone_url} (exit {res.returncode}).", code="baritone_build_failed")
        git_prep_steps = (
            ["git", "-C", str(src_dir), "fetch", "--no-tags", "origin", branch],
            ["git", "-C", str(src_dir), "reset", "--hard"],
            ["git", "-C", str(src_dir), "clean", "-fd"],
            ["git", "-C", str(src_dir), "checkout", "--force", commit],
        )

    for git_args in git_prep_steps:
        res = subprocess.run(git_args, stdin=subprocess.DEVNULL, check=False)
        if res.returncode != 0:
            raise CmaError(f"Command failed: {' '.join(git_args)}", code="baritone_build_failed")

    head_proc = subprocess.run(
        ["git", "-C", str(src_dir), "rev-parse", "HEAD"],
        stdin=subprocess.DEVNULL,
        capture_output=True,
        text=True,
        check=False,
    )
    actual_head = head_proc.stdout.strip().lower()
    if head_proc.returncode != 0 or actual_head != commit.lower():
        raise CmaError(
            f"Checkout HEAD mismatch for {target}: expected {commit}, got {actual_head}",
            code="baritone_commit_mismatch",
        )

    for pf in patch_files:
        for flag in ("--check",):
            chk = subprocess.run(
                ["git", "-C", str(src_dir), "apply", flag, str(pf)],
                stdin=subprocess.DEVNULL,
                check=False,
            )
            if chk.returncode != 0:
                raise CmaError(f"git apply --check failed for patch {pf.name}", code="baritone_patch_failed")
        app = subprocess.run(
            ["git", "-C", str(src_dir), "apply", str(pf)],
            stdin=subprocess.DEVNULL,
            check=False,
        )
        if app.returncode != 0:
            raise CmaError(f"git apply failed for patch {pf.name}", code="baritone_patch_failed")

    env = os.environ.copy()
    env["JAVA_HOME"] = selected_jdk["home"]
    env["GRADLE_USER_HOME"] = str(gradle_home)
    proc = subprocess.run(cmd, cwd=str(src_dir), env=env, stdin=subprocess.DEVNULL, check=False)
    if proc.returncode != 0:
        raise CmaError(
            f"Baritone source build recipe failed for '{target}' (exit {proc.returncode}).",
            code="baritone_build_failed",
        )

    candidates = _find_built_baritone_jars(src_dir, str(entry["artifactId"]))
    if not candidates:
        raise CmaError(
            f"No built JAR matching '{entry['artifactId']}-*.jar' found under {src_dir / 'dist'} or {src_dir / 'build'}.",
            code="baritone_build_missing_output",
        )
    expected_sha = str(entry.get("sha256") or "").strip().lower()
    built_jar = next((c for c in candidates if expected_sha and sha256_file(c) == expected_sha), candidates[-1])
    layout = write_maven_layout(
        resolved_cache,
        entry,
        jar_source=built_jar,
        maven_group=str(data.get("mavenGroup", "baritone")),
        expected_sha256=expected_sha or None,
    )
    return {"dryRun": False, **plan, "builtFrom": str(built_jar), **layout}


# --- Standalone CLI (`python -B -m cma_cli.baritone_runtimes`) ---


def _build_standalone_parser() -> argparse.ArgumentParser:
    p = argparse.ArgumentParser(prog="baritone_runtimes", description="Manage CMA Baritone runtimes.")
    sub = p.add_subparsers(dest="op", metavar="<op>")

    for name, help_text in (
        ("list", "List Baritone runtime targets from runtimes.json"),
        ("ensure", "Ensure pinned Baritone runtime(s) in external cache"),
        ("build", "Build a source-build Baritone runtime from pinned commit"),
        ("verify", "Verify cached/vendored Baritone runtime(s) offline"),
    ):
        sp = sub.add_parser(name, help=help_text)
        sp.add_argument("--repo", help="CMA repository root")
        sp.add_argument("--runtimes", help="Explicit path to runtimes.json")
        sp.add_argument("--cache-dir", help="Explicit Baritone cache directory")
        sp.add_argument("--shadow", help="Explicit shadow workspaces root")
        sp.add_argument("--json", action="store_true", help="Emit JSON envelope")
        if name in ("ensure", "verify"):
            sp.add_argument("--target", help="Explicit target key (e.g. 1.18.2/fabric)")
            sp.add_argument("--mc", help="Minecraft version")
            sp.add_argument("--loader", help="Mod loader")
            sp.add_argument("--all", action="store_true", help="Process all targets")
        if name == "ensure":
            sp.add_argument("--offline", action="store_true", help="Fail closed without network downloads")
        if name == "build":
            sp.add_argument("--target", required=True, help="Target key to build from source")
            sp.add_argument("--dry-run", action="store_true", help="Show build plan without executing")
    return p


def _resolve_cli_targets(args: argparse.Namespace, data: dict[str, Any]) -> list[str]:
    if getattr(args, "all", False):
        return sorted(data["targets"].keys())
    if getattr(args, "target", None):
        return [str(args.target).strip()]
    mc = (getattr(args, "mc", None) or "").strip()
    ldr = (getattr(args, "loader", None) or "").strip().lower()
    if mc and ldr:
        key = f"{mc}/{ldr}"
        if key not in data["targets"] and mc == "1.18.2" and ldr == "forge" and "root-1.18.2/forge" in data["targets"]:
            return ["root-1.18.2/forge"]
        return [key]
    if mc:
        matched = [k for k in sorted(data["targets"].keys()) if k.startswith(f"{mc}/") or k == f"root-{mc}/forge"]
        if matched:
            return matched
        raise UsageError(f"No Baritone runtime targets match --mc {mc}")
    raise UsageError("Specify --target <key>, --mc <ver> [--loader <ldr>], or --all.")


def main(argv: Sequence[str] | None = None) -> int:
    from .config import resolve_paths

    parser = _build_standalone_parser()
    args = parser.parse_args(list(argv) if argv is not None else None)
    as_json = bool(getattr(args, "json", False))
    if not args.op:
        parser.print_help()
        return 2
    try:
        paths = resolve_paths(repo=getattr(args, "repo", None), shadow=getattr(args, "shadow", None))
        runtimes_path = getattr(args, "runtimes", None)
        cache_dir = getattr(args, "cache_dir", None)
        if args.op == "list":
            res = list_runtimes(
                repo_root=paths.repo_root,
                runtimes_path=runtimes_path,
                cache_dir=cache_dir,
                shadow_workspace=paths.shadow_workspace,
            )
            lines = [f"Baritone Runtimes ({res['count']} target(s), cache={res['cacheDir']}):"]
            for row in res["targets"]:
                flag = "cached" if row["cached"] else "missing"
                lines.append(f"  {row['target']:<22} {row['kind']:<13} {row['version'] or '-':<28} [{flag}]")
            return emit_success("targets baritone list", res, as_json=as_json, text="\n".join(lines))

        if args.op == "ensure":
            data = load_runtimes(repo_root=paths.repo_root, runtimes_path=runtimes_path)
            keys = _resolve_cli_targets(args, data)
            ensured = [
                ensure_runtime(
                    k,
                    repo_root=paths.repo_root,
                    runtimes_path=runtimes_path,
                    cache_dir=cache_dir,
                    shadow_workspace=paths.shadow_workspace,
                    offline=bool(getattr(args, "offline", False)),
                )
                for k in keys
            ]
            lines = [f"Ensured {len(ensured)} Baritone runtime(s):"] + [
                f"  {r['target']:<22} {r['status']:<16} {r.get('jarPath') or r.get('reason', '')}" for r in ensured
            ]
            return emit_success("targets baritone ensure", {"runtimes": ensured}, as_json=as_json, text="\n".join(lines))

        if args.op == "verify":
            if getattr(args, "all", False) or (not getattr(args, "target", None) and not getattr(args, "mc", None)):
                res = verify_cache(
                    repo_root=paths.repo_root,
                    runtimes_path=runtimes_path,
                    cache_dir=cache_dir,
                    shadow_workspace=paths.shadow_workspace,
                )
            else:
                data = load_runtimes(repo_root=paths.repo_root, runtimes_path=runtimes_path)
                keys = _resolve_cli_targets(args, data)
                results = []
                failures = []
                for k in keys:
                    sub = verify_cache(
                        k,
                        repo_root=paths.repo_root,
                        runtimes_path=runtimes_path,
                        cache_dir=cache_dir,
                        shadow_workspace=paths.shadow_workspace,
                    )
                    results.extend(sub["results"])
                    failures.extend(sub["failures"])
                res = {
                    "valid": len(failures) == 0,
                    "checked": len(keys),
                    "okCount": len(results),
                    "failureCount": len(failures),
                    "results": results,
                    "failures": failures,
                    "cacheDir": str(resolve_cache_dir(cache_dir, shadow_workspace=paths.shadow_workspace)),
                }
            if not res["valid"]:
                raise CmaError(
                    f"Baritone cache verification failed for {res['failureCount']}/{res['checked']} target(s).",
                    code="baritone_cache_invalid",
                    details=res,
                )
            text = f"OK {res['okCount']}/{res['checked']} Baritone runtime(s) verified (cache={res['cacheDir']})."
            return emit_success("targets baritone verify", res, as_json=as_json, text=text)

        if args.op == "build":
            res = build_runtime_from_source(
                args.target,
                repo_root=paths.repo_root,
                shadow_workspace=paths.shadow_workspace,
                runtimes_path=runtimes_path,
                cache_dir=cache_dir,
                dry_run=bool(getattr(args, "dry_run", False)),
            )
            text = (
                f"Dry-run Baritone build plan for {res['target']} ({res['repo']}@{res['commit'][:7]})"
                if res["dryRun"]
                else f"Built Baritone runtime {res['target']} -> {res['jarPath']} (sha256={res['sha256']})"
            )
            return emit_success("targets baritone build", res, as_json=as_json, text=text)

        return EXIT_OK
    except CmaError as exc:
        return emit_error(f"targets baritone {args.op}", exc, as_json=as_json)


if __name__ == "__main__":
    raise SystemExit(main())
