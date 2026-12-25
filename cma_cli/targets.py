"""Build targets, JDK discovery, JAR verification, and offline protocol parity."""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import zipfile
from pathlib import Path
from typing import Any

from .baritone_runtimes import (
    build_runtime_from_source,
    ensure_runtime,
    list_runtimes,
    load_runtimes,
    resolve_cache_dir,
    verify_cache,
    verify_nested_baritone,
)
from .config import is_windows, resolve_paths
from .contract import CmaError, SafetyError, UsageError, emit_success
from .instance import version_in_range

VALID_LOADERS = ("fabric", "forge", "neoforge")
VALID_JAVA_MAJORS = (17, 21, 25)
SUPPORTED_TARGET_PROFILES = (
    "1.18.2",
    "1.19.2",
    "1.20.1",
    "1.20.4",
    "1.20.6",
    "1.21.1",
    "1.21.4",
    "1.21.8",
    "1.21.9",
    "26.1.2",
    "26.2",
    "26.3",
    "26.4",
    "26.4.1",
)
_EXACT_SEMVER_RE = re.compile(r"^=?\s*(\d+(?:\.\d+)+)$")
_EXACT_MAVEN_RE = re.compile(r"^\[\s*(\d+(?:\.\d+)+)\s*\]$")
_CMA_JAR_FILENAME_MC_RE = re.compile(r"^CodexMinecraftAugment-(?:fabric|forge|neoforge)-(\d+(?:\.\d+)+)-")
_PROP_LINE_RE = re.compile(r"^\s*([A-Za-z0-9_.]+)\s*=\s*(.*?)\s*$")
_JAVA_VERSION_RE = re.compile(r'^JAVA_VERSION="([^"]+)"', re.MULTILINE)
_MAJOR_RE = re.compile(r"^(?:1\.)?(\d+)")
_TOML_MODS_HDR_RE = re.compile(r"^\[\[\s*mods\s*\]\]")
_TOML_DEP_HDR_RE = re.compile(r"^\[\[\s*dependencies\.")
_TOML_ANY_HDR_RE = re.compile(r"^\[\[?")
_TOML_MOD_ID_RE = re.compile(r'^modId\s*=\s*["\']([^"\']+)["\']')
_TOML_MOD_VER_RE = re.compile(r'^version\s*=\s*["\']([^"\']+)["\']')
_TOML_VER_RANGE_RE = re.compile(r'^versionRange\s*=\s*["\']([^"\']*)["\']')


def get_git_stamp(repo_root: Path | None) -> str:
    """Return '<commitCount>.<shortSha>' matching gradle/cma-version.gradle, or '' outside Git."""
    if repo_root is None:
        return ""
    git_marker = repo_root / ".git"
    if not git_marker.exists():
        return ""
    try:
        cnt = subprocess.run(
            ["git", "-C", str(repo_root), "rev-list", "--count", "HEAD"],
            stdin=subprocess.DEVNULL,
            capture_output=True,
            text=True,
            timeout=5,
            check=False,
        )
        if cnt.returncode != 0:
            return ""
        sha = subprocess.run(
            ["git", "-C", str(repo_root), "rev-parse", "--short=7", "HEAD"],
            stdin=subprocess.DEVNULL,
            capture_output=True,
            text=True,
            timeout=5,
            check=False,
        )
        if sha.returncode != 0:
            return ""
        count_text = cnt.stdout.strip()
        sha_text = sha.stdout.strip()
        if re.fullmatch(r"\d+", count_text) and re.fullmatch(r"[0-9a-fA-F]{7,}", sha_text):
            return f"{count_text}.{sha_text}"
    except (OSError, subprocess.SubprocessError):
        pass
    return ""


def format_mod_version(base_version: str, repo_root: Path | None = None, stamp: str | None = None) -> str:
    """Apply CMA Git-stamp rules: root '+<count>.<sha>', editions '.<count>.<sha>'."""
    if stamp is not None:
        resolved = "" if stamp.strip().lower() == "none" else stamp.strip()
    else:
        resolved = get_git_stamp(repo_root)
    if not resolved:
        return base_version
    if base_version.endswith((f"+{resolved}", f".{resolved}")):
        return base_version
    if "+" in base_version:
        return f"{base_version}.{resolved}"
    return f"{base_version}+{resolved}"


def parse_properties_file(path: Path) -> dict[str, str]:
    """Parse a simple Java .properties file preserving key order."""
    values: dict[str, str] = {}
    if not path.is_file():
        return values
    for raw_line in path.read_text(encoding="utf-8-sig").splitlines():
        stripped = raw_line.strip()
        if not stripped or stripped.startswith(("#", "!")):
            continue
        match = _PROP_LINE_RE.match(raw_line)
        if match:
            values[match.group(1)] = match.group(2)
    return values


def _extract_java_major(version_str: str) -> int | None:
    m = _MAJOR_RE.match(version_str.strip())
    return int(m.group(1)) if m else None


def _probe_jdk_home(candidate_home: Path, source: str) -> dict[str, Any] | None:
    java_name = "java.exe" if is_windows() else "java"
    javac_name = "javac.exe" if is_windows() else "javac"
    java_exe = candidate_home / "bin" / java_name
    javac_exe = candidate_home / "bin" / javac_name
    if not java_exe.is_file() or not javac_exe.is_file():
        # macOS JDK bundles place Home under Contents/Home
        mac_home = candidate_home / "Contents" / "Home"
        if (mac_home / "bin" / java_name).is_file() and (mac_home / "bin" / javac_name).is_file():
            candidate_home = mac_home
            java_exe = mac_home / "bin" / java_name
        else:
            return None

    version_str = ""
    release_file = candidate_home / "release"
    if release_file.is_file():
        try:
            text = release_file.read_text(encoding="utf-8", errors="ignore")
            m = _JAVA_VERSION_RE.search(text)
            if m:
                version_str = m.group(1).strip()
        except OSError:
            pass

    if not version_str:
        try:
            proc = subprocess.run(
                [str(java_exe), "-version"],
                stdin=subprocess.DEVNULL,
                capture_output=True,
                text=True,
                timeout=5,
                check=False,
            )
            combined = f"{proc.stderr}\n{proc.stdout}"
            m = re.search(r'version\s+"([^"]+)"', combined)
            if m:
                version_str = m.group(1).strip()
        except (OSError, subprocess.SubprocessError):
            pass

    major = _extract_java_major(version_str) if version_str else None
    if major is None:
        return None
    return {
        "major": major,
        "version": version_str,
        "home": str(candidate_home),
        "javaExe": str(java_exe),
        "source": source,
    }


def find_jdks(shadow_workspace: Path | str | None = None) -> list[dict[str, Any]]:
    """Discover installed JDKs from JAVA_HOME_{17,21,25}, JAVA_HOME, OS folders, and Gradle caches."""
    candidates: list[tuple[Path, str]] = []
    for major in VALID_JAVA_MAJORS:
        env_key = f"JAVA_HOME_{major}"
        val = os.environ.get(env_key)
        if val and val.strip():
            candidates.append((Path(val.strip()), f"env:{env_key}"))

    java_home = os.environ.get("JAVA_HOME")
    if java_home and java_home.strip():
        candidates.append((Path(java_home.strip()), "env:JAVA_HOME"))

    roots: list[tuple[Path, str]] = []
    if is_windows():
        pf = os.environ.get("ProgramFiles") or r"C:\Program Files"
        for sub in ("Java", "Eclipse Adoptium", "Microsoft", "Zulu"):
            roots.append((Path(pf) / sub, f"standard:{sub}"))
        roots.append((Path.home() / ".jdks", "user:.jdks"))
    else:
        roots.append((Path("/usr/lib/jvm"), "standard:/usr/lib/jvm"))
        roots.append((Path("/Library/Java/JavaVirtualMachines"), "standard:macos-jvm"))
        roots.append((Path.home() / ".jdks", "user:.jdks"))
        roots.append((Path.home() / ".sdkman" / "candidates" / "java", "sdkman"))

    gradle_user_home = Path(os.environ.get("GRADLE_USER_HOME") or (Path.home() / ".gradle"))
    roots.append((gradle_user_home / "jdks", "gradle:jdks"))

    if shadow_workspace is not None and str(shadow_workspace).strip():
        sw = Path(shadow_workspace)
        roots.append((sw / "temp" / "gradle-home-editions" / "jdks", "shadow:gradle-home-editions"))

    for root_dir, src in roots:
        if not root_dir.is_dir():
            continue
        try:
            for child in sorted(root_dir.iterdir(), key=lambda p: p.name.lower()):
                if child.is_dir():
                    candidates.append((child, src))
        except OSError:
            continue

    seen: set[str] = set()
    found: list[dict[str, Any]] = []
    for cand, src in candidates:
        try:
            resolved = cand.expanduser().resolve()
        except OSError:
            resolved = cand
        norm_key = str(resolved).lower() if is_windows() else str(resolved)
        if norm_key in seen:
            continue
        seen.add(norm_key)
        info = _probe_jdk_home(resolved, src)
        if info is not None:
            found.append(info)
    return found


def _required_gradle_jvm(is_root: bool, java_version: int, mc_version: str) -> tuple[int, str]:
    if is_root:
        return 17, "Root Forge 1.18.2 (ForgeGradle 5.1) runs Gradle and compiles on exact JDK 17."
    if java_version >= 21:
        return java_version, f"Edition compiles and runs Gradle on exact JDK {java_version}."
    if mc_version == "1.18.2":
        return (
            21,
            "1.18.2 Fabric (Gradle 8.6, Loom 1.6) compiles Java 17 bytecode and runs Gradle on JDK 21 or JDK 17 (not JDK 25).",
        )
    if mc_version in {"1.19.2", "1.20.1", "1.20.4"}:
        return (
            21,
            f"{mc_version} Fabric Loom 1.11.8 (Gradle 8.x) requires exact JDK 21 for Gradle while compiling Java 17 bytecode.",
        )
    return (
        21,
        f"Edition {mc_version} (Gradle 8.x) compiles Java {java_version} bytecode via toolchain while running Gradle on exact JDK 21.",
    )


def select_jdk_for_target(target: dict[str, Any], jdks: list[dict[str, Any]]) -> dict[str, Any]:
    """Select toolchain JDK and Gradle runtime JVM for a target row."""
    java_version = int(target["javaVersion"])
    is_root = bool(target.get("isRoot"))
    mc_version = str(target["minecraftVersion"])
    req_jvm, note = _required_gradle_jvm(is_root, java_version, mc_version)

    toolchain = next((j for j in jdks if j["major"] == java_version), None)
    if is_root or java_version >= 21:
        runtime = toolchain
    elif mc_version == "1.18.2":
        # Gradle 8.6 + Loom 1.6.12 runs on JDK 21 or JDK 17, never JDK 25.
        runtime = next((j for j in jdks if j["major"] == 21), None) or toolchain
    else:
        # Gradle 8.x editions (e.g. 1.20.1 with Loom 1.11.8) require exact JDK 21 (JDK 25 crashes Gradle 8.x).
        runtime = next((j for j in jdks if j["major"] == req_jvm), None)

    return {
        "requiredToolchainMajor": java_version,
        "requiredGradleJvmMajor": req_jvm,
        "toolchainJdk": toolchain["home"] if toolchain else None,
        "gradleJvm": runtime["home"] if runtime else None,
        "gradleJvmMajor": runtime["major"] if runtime else None,
        "ready": bool(toolchain and runtime),
        "note": note,
    }


def _version_sort_key(version: str) -> tuple[tuple[int, int | str], ...]:
    """Sort dotted version strings numerically (e.g. 26.4 before 26.4.1, 26.9 before 26.10)."""
    return tuple((0, int(part)) if part.isdigit() else (1, part) for part in version.split("."))


def _discover_edition_profiles(repo_root: Path) -> list[dict[str, Any]]:
    editions_root = repo_root / "editions"
    if not editions_root.is_dir():
        return []
    profiles: list[dict[str, Any]] = []
    for edition_dir in sorted((p for p in editions_root.iterdir() if p.is_dir()), key=lambda p: p.name):
        versions_dir = edition_dir / "versions"
        if not versions_dir.is_dir():
            continue
        for prop_file in sorted(versions_dir.glob("*.properties"), key=lambda p: _version_sort_key(p.stem)):
            props = parse_properties_file(prop_file)
            major = int(props.get("java_version", "25"))
            if major not in VALID_JAVA_MAJORS:
                raise UsageError(f"Unsupported java_version in {prop_file}: {major}")
            if "loaders" in props:
                loaders = [x.strip() for x in props["loaders"].split(",") if x.strip()]
            else:
                loaders = ["fabric", "neoforge"]
            if not loaders or any(x not in VALID_LOADERS for x in loaders) or len(set(loaders)) != len(loaders):
                raise UsageError(f"Invalid loaders in {prop_file}: {','.join(loaders)}")
            profiles.append(
                {
                    "edition": edition_dir.name,
                    "directory": edition_dir,
                    "profile": prop_file,
                    "minecraftVersion": prop_file.stem,
                    "javaVersion": major,
                    "loaders": loaders,
                    "properties": props,
                }
            )
    return profiles


def discover_targets(repo_root: Path, *, shadow_workspace: Path | None = None) -> list[dict[str, Any]]:
    """Return full build matrix: root Forge 1.18.2 + all edition profiles/loaders."""
    stamp = get_git_stamp(repo_root)
    jdks = find_jdks(shadow_workspace)
    targets: list[dict[str, Any]] = []

    # 1. Root Forge 1.18.2
    root_props = parse_properties_file(repo_root / "gradle.properties")
    if root_props:
        root_mc = root_props.get("minecraft_version", "1.18.2")
        base_ver = root_props.get("mod_version", "0.3.34")
        mod_ver = format_mod_version(base_ver, repo_root=repo_root, stamp=stamp)
        jar_name = f"CodexMinecraftAugment-forge-{root_mc}-{mod_ver}.jar"
        build_jar = repo_root / "build" / "libs" / jar_name
        published_jar = repo_root / "libs" / f"CodexMinecraftAugment-{base_ver}.jar"
        row: dict[str, Any] = {
            "id": f"root:forge:{root_mc}",
            "isRoot": True,
            "edition": "root",
            "protocolEdition": "root-1.18.2",
            "minecraftVersion": root_mc,
            "loader": "forge",
            "javaVersion": 17,
            "baseModVersion": base_ver,
            "modVersion": mod_ver,
            "projectDir": str(repo_root),
            "profilePath": str(repo_root / "gradle.properties"),
            "jarName": jar_name,
            "jarPath": str(build_jar),
            "jarExists": build_jar.is_file(),
            "outputPath": str(build_jar),
            "publishedJarPath": str(published_jar) if published_jar.is_file() else None,
        }
        row["jdk"] = select_jdk_for_target(row, jdks)
        targets.append(row)

    # 2. Standalone edition profiles
    for prof in _discover_edition_profiles(repo_root):
        base_ver = prof["properties"].get("mod_version", "")
        mod_ver = format_mod_version(base_ver, repo_root=repo_root, stamp=stamp) if base_ver else ""
        mc_ver = prof["minecraftVersion"]
        ed_name = prof["edition"]
        ed_dir: Path = prof["directory"]
        out_dir = repo_root / "build" / "editions" / mc_ver
        protocol_key = "1.18.2-fabric" if ed_name == "minecraft-1.18.2" else ed_name.removeprefix("minecraft-")
        for loader in prof["loaders"]:
            jar_name = f"CodexMinecraftAugment-{loader}-{mc_ver}-{mod_ver}.jar"
            output_path = out_dir / jar_name
            libs_path = ed_dir / loader / "build" / "libs" / jar_name
            jar_path = libs_path if (not output_path.is_file() and libs_path.is_file()) else output_path
            row = {
                "id": f"{ed_name}:{loader}:{mc_ver}",
                "isRoot": False,
                "edition": ed_name,
                "protocolEdition": protocol_key,
                "minecraftVersion": mc_ver,
                "loader": loader,
                "javaVersion": prof["javaVersion"],
                "baseModVersion": base_ver,
                "modVersion": mod_ver,
                "projectDir": str(ed_dir),
                "profilePath": str(prof["profile"]),
                "jarName": jar_name,
                "jarPath": str(jar_path),
                "jarExists": jar_path.is_file(),
                "outputPath": str(output_path),
                "libsPath": str(libs_path),
            }
            row["jdk"] = select_jdk_for_target(row, jdks)
            targets.append(row)

    return targets


def _sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as fh:
        for chunk in iter(lambda: fh.read(65536), b""):
            h.update(chunk)
    return h.hexdigest().lower()


def _parse_toml_mod_metadata(toml_text: str) -> tuple[str, str, str]:
    """Parse first [[mods]] modId/version and minecraft versionRange scoped per [[dependencies.*]] section."""
    mod_id = ""
    mod_version = ""
    declared_mc = ""

    in_mods = False
    mods_done = False
    in_dep = False
    dep_id = ""
    dep_range = ""

    def _close_dep() -> None:
        nonlocal declared_mc
        if in_dep and dep_id == "minecraft" and not declared_mc:
            declared_mc = dep_range

    for raw_line in toml_text.splitlines():
        trimmed = raw_line.strip()
        if not trimmed or trimmed.startswith("#"):
            continue
        if _TOML_MODS_HDR_RE.match(trimmed):
            _close_dep()
            in_dep = False
            if not mods_done:
                in_mods = True
            continue
        if _TOML_DEP_HDR_RE.match(trimmed):
            _close_dep()
            if in_mods:
                mods_done = True
                in_mods = False
            in_dep = True
            dep_id = ""
            dep_range = ""
            continue
        if _TOML_ANY_HDR_RE.match(trimmed):
            _close_dep()
            in_dep = False
            if in_mods:
                mods_done = True
                in_mods = False
            continue

        if in_mods:
            if not mod_id:
                m_id = _TOML_MOD_ID_RE.match(trimmed)
                if m_id:
                    mod_id = m_id.group(1)
            if not mod_version:
                m_ver = _TOML_MOD_VER_RE.match(trimmed)
                if m_ver:
                    mod_version = m_ver.group(1)
        elif in_dep:
            m_id = _TOML_MOD_ID_RE.match(trimmed)
            if m_id:
                dep_id = m_id.group(1)
            m_rng = _TOML_VER_RANGE_RE.match(trimmed)
            if m_rng:
                dep_range = m_rng.group(1)

    _close_dep()
    return mod_id, mod_version, declared_mc


def _resolve_target_mc_from_jar(
    path: Path,
    *,
    loader: str,
    is_root_forge: bool,
    mc_ranges: list[str],
    declared_mc: str,
    expected_mc: str | None,
) -> str:
    """Resolve a single Minecraft version target for Baritone verification, failing closed on ambiguity."""
    if expected_mc and expected_mc.strip():
        return expected_mc.strip()
    if is_root_forge:
        return "1.18.2"

    # 1. Exact single-version metadata declaration
    if len(mc_ranges) == 1:
        rng = mc_ranges[0].strip()
        if loader == "fabric":
            m_sem = _EXACT_SEMVER_RE.match(rng)
            if m_sem:
                return m_sem.group(1)
        else:
            m_mav = _EXACT_MAVEN_RE.match(rng)
            if m_mav:
                return m_mav.group(1)

    # 2. Canonical CMA artifact filename: CodexMinecraftAugment-<loader>-<mc>-...
    m_file = _CMA_JAR_FILENAME_MC_RE.match(path.name)
    if m_file:
        cand_mc = m_file.group(1)
        if not mc_ranges:
            return cand_mc
        range_style = "semver" if loader == "fabric" else "maven"
        if any(version_in_range(cand_mc, rng, style=range_style) is True for rng in mc_ranges):
            return cand_mc

    raise CmaError(
        f"{path.name}: cannot determine unique Minecraft target version for Baritone verification "
        f"(declared='{declared_mc}'); pass --mc explicitly.",
        code="baritone_target_ambiguous",
        details={"jar": str(path), "loader": loader, "declaredMinecraft": declared_mc},
    )


def _parse_manifest_headers(raw_manifest: str) -> dict[str, str]:
    """Parse JAR MANIFEST.MF with RFC-822-style single-space continuation unfolding."""
    unfolded: list[str] = []
    for raw_line in raw_manifest.replace("\r\n", "\n").replace("\r", "\n").split("\n"):
        if raw_line.startswith(" ") and unfolded:
            unfolded[-1] += raw_line[1:]
        else:
            unfolded.append(raw_line)
    headers: dict[str, str] = {}
    for line in unfolded:
        if ":" not in line:
            continue
        key, val = line.split(":", 1)
        k = key.strip().lower()
        if k:
            headers[k] = val.strip()
    return headers


def _detect_jar_loader_and_metadata(
    zf: zipfile.ZipFile,
    path: Path,
    names: set[str],
    mf_headers: dict[str, str],
    expected_loader: str | None,
) -> tuple[str, str, str, str, str, str, list[str]]:
    internal_evidence: set[str] = set()
    mf_cma_loader = mf_headers.get("cma-loader", "").strip().lower()
    if mf_cma_loader in VALID_LOADERS:
        internal_evidence.add(mf_cma_loader)
    if "cma.neoforge.mixins.json" in names:
        internal_evidence.add("neoforge")
    if "cma.forge.mixins.json" in names:
        internal_evidence.add("forge")
    for bp_name in ("cma-baritone.properties", "META-INF/cma-baritone.properties"):
        if bp_name in names:
            bp_text = zf.read(bp_name).decode("utf-8", errors="replace")
            m_ldr = re.search(r"(?m)^\s*loader\s*=\s*(fabric|forge|neoforge)\s*$", bp_text)
            if m_ldr:
                internal_evidence.add(m_ldr.group(1).strip().lower())
    if len(internal_evidence) > 1:
        raise CmaError(
            f"{path.name} contains contradictory internal loader markers: {sorted(internal_evidence)}.",
            code="loader_mismatch",
        )
    internal_loader = next(iter(internal_evidence), "")

    detected: list[tuple[str, str]] = []
    if "META-INF/neoforge.mods.toml" in names:
        detected.append(("neoforge", "META-INF/neoforge.mods.toml"))
    if "META-INF/mods.toml" in names:
        mods_toml_text = zf.read("META-INF/mods.toml").decode("utf-8", errors="replace")
        has_neo_dep = bool(re.search(r'modId\s*=\s*["\']neoforge["\']', mods_toml_text))
        has_forge_dep = bool(re.search(r'modId\s*=\s*["\']forge["\']', mods_toml_text))
        if (has_neo_dep and not has_forge_dep) or internal_loader == "neoforge":
            detected.append(("neoforge", "META-INF/mods.toml"))
        else:
            detected.append(("forge", "META-INF/mods.toml"))
    if "fabric.mod.json" in names:
        detected.append(("fabric", "fabric.mod.json"))
    if not detected:
        raise CmaError(
            f"{path.name} is missing loader metadata (META-INF/mods.toml, META-INF/neoforge.mods.toml, or fabric.mod.json).",
            code="missing_loader_metadata",
        )

    if expected_loader:
        match_pair = next((pair for pair in detected if pair[0] == expected_loader), None)
        if match_pair is None:
            found_loaders = [p[0] for p in detected]
            raise CmaError(
                f"{path.name} does not contain metadata for loader '{expected_loader}' (found: {', '.join(found_loaders)}).",
                code="loader_mismatch",
            )
        loader, metadata_entry = match_pair
    else:
        loader, metadata_entry = detected[0]

    if internal_loader and internal_loader != loader:
        raise CmaError(
            f"{path.name}: metadata classifies loader '{loader}' but internal markers declare '{internal_loader}'.",
            code="loader_mismatch",
        )

    metadata_text = zf.read(metadata_entry).decode("utf-8", errors="replace")
    if "${" in metadata_text:
        raise CmaError(
            f"{path.name}: {metadata_entry} still contains unexpanded '${{...}}' placeholders.",
            code="unexpanded_placeholders",
        )

    declared_mc = ""
    mc_ranges: list[str] = []
    if loader == "fabric":
        try:
            fmod = json.loads(metadata_text)
        except json.JSONDecodeError as exc:
            raise CmaError(f"{path.name}: fabric.mod.json is invalid JSON: {exc}", code="invalid_metadata") from exc
        mod_id = str(fmod.get("id", ""))
        mod_version = str(fmod.get("version", ""))
        mc_dep = (fmod.get("depends") or {}).get("minecraft", "")
        if isinstance(mc_dep, list):
            mc_ranges = [str(item).strip() for item in mc_dep if str(item).strip()]
            declared_mc = " || ".join(mc_ranges)
        else:
            declared_mc = str(mc_dep).strip()
            mc_ranges = [declared_mc] if declared_mc else []
    else:
        mod_id, mod_version, declared_mc = _parse_toml_mod_metadata(metadata_text)
        mc_ranges = [declared_mc] if declared_mc else []
    return loader, metadata_entry, metadata_text, mod_id, mod_version, declared_mc, mc_ranges


def _collect_jar_mixin_info(
    zf: zipfile.ZipFile,
    names: set[str],
    mf_headers: dict[str, str],
    loader: str,
    metadata_text: str,
    has_mixin_refmap: bool,
) -> dict[str, Any]:
    raw_mc_hdr = mf_headers.get("mixinconfigs", "")
    manifest_mixin_configs = [c.strip() for c in raw_mc_hdr.split(",") if c.strip()] if raw_mc_hdr else []

    toml_mixin_configs: list[str] = []
    if loader in {"forge", "neoforge"}:
        in_mixins_tbl = False
        for raw_ln in metadata_text.splitlines():
            ln = raw_ln.strip()
            if re.match(r"^\[\[\s*mixins\s*\]\]$", ln):
                in_mixins_tbl = True
                continue
            if ln.startswith("["):
                in_mixins_tbl = False
                continue
            if in_mixins_tbl:
                mm = re.match(r'^config\s*=\s*["\']([^"\']+)["\']', ln)
                if mm:
                    toml_mixin_configs.append(mm.group(1).strip())

    dangling_refmap_configs: list[str] = []
    compat_levels: dict[str, str] = {}
    for entry_name in sorted(names):
        if not re.match(r"^cma[^/]*\.mixins\.json$", entry_name):
            continue
        try:
            cfg_obj = json.loads(zf.read(entry_name).decode("utf-8", errors="replace"))
        except json.JSONDecodeError:
            continue
        if isinstance(cfg_obj, dict):
            if cfg_obj.get("refmap"):
                dangling_refmap_configs.append(f"{entry_name}:{cfg_obj.get('refmap')}")
            if cfg_obj.get("compatibilityLevel"):
                compat_levels[entry_name] = str(cfg_obj.get("compatibilityLevel")).strip().upper()

    refmap_data: dict[str, Any] = {}
    if has_mixin_refmap:
        try:
            rm_obj = json.loads(zf.read("cma.refmap.json").decode("utf-8", errors="replace"))
            if isinstance(rm_obj, dict):
                refmap_data = rm_obj
        except json.JSONDecodeError:
            refmap_data = {}

    return {
        "manifestMixinConfigs": manifest_mixin_configs,
        "tomlMixinConfigs": toml_mixin_configs,
        "danglingRefmapConfigs": dangling_refmap_configs,
        "compatLevels": compat_levels,
        "refmapData": refmap_data,
    }


def _verify_jar_mixin_packaging(
    path: Path,
    *,
    loader: str,
    is_root_forge: bool,
    resolved_mc: str,
    names: set[str],
    has_mixin_config: bool,
    has_mixin_refmap: bool,
    mixin_info: dict[str, Any],
    metadata_entry: str,
) -> None:
    manifest_mixin_configs: list[str] = mixin_info["manifestMixinConfigs"]
    toml_mixin_configs: list[str] = mixin_info["tomlMixinConfigs"]
    dangling_refmap_configs: list[str] = mixin_info["danglingRefmapConfigs"]
    compat_levels: dict[str, str] = mixin_info["compatLevels"]
    refmap_data: dict[str, Any] = mixin_info["refmapData"]
    srg_forge_versions = {"1.18.2", "1.19.2", "1.20.1", "1.20.4"}
    if is_root_forge:
        if not has_mixin_config or not has_mixin_refmap:
            missing_mixins = [
                name
                for name, present in (("cma.mixins.json", has_mixin_config), ("cma.refmap.json", has_mixin_refmap))
                if not present
            ]
            raise CmaError(
                f"Root Forge JAR {path.name} is missing required Mixin packaging file(s): {', '.join(missing_mixins)}.",
                code="missing_mixin_packaging",
            )
        if "cma.mixins.json" not in manifest_mixin_configs:
            raise CmaError(
                f"Forge JAR {path.name} MANIFEST.MF MixinConfigs is missing required config(s): "
                f"cma.mixins.json (found: {manifest_mixin_configs}).",
                code="missing_mixin_packaging",
            )
        return

    if loader == "forge":
        missing_manifest = [m for m in ("cma.mixins.json", "cma.forge.mixins.json") if m not in manifest_mixin_configs]
        if missing_manifest:
            raise CmaError(
                f"Forge JAR {path.name} MANIFEST.MF MixinConfigs is missing required config(s): "
                f"{', '.join(missing_manifest)} (found: {manifest_mixin_configs}).",
                code="missing_mixin_packaging",
            )
        if resolved_mc in srg_forge_versions and not has_mixin_refmap:
            raise CmaError(
                f"Forge {resolved_mc} JAR {path.name} is missing required production refmap cma.refmap.json.",
                code="missing_mixin_packaging",
            )
        if resolved_mc == "1.19.2" and "cma.observation.mixins.json" in names:
            mappings = refmap_data.get("mappings") if isinstance(refmap_data.get("mappings"), dict) else {}
            wfc = mappings.get("com/hoyin1600p/cma/edition/mixin/observation/WindowFramebufferCaptureMixin")
            flip_target = wfc.get("flipFrame", "") if isinstance(wfc, dict) else ""
            if "m_69495_" not in str(flip_target):
                raise CmaError(
                    f"Forge 1.19.2 JAR {path.name} cma.refmap.json is missing WindowFramebufferCaptureMixin "
                    f"flipFrame -> m_69495_ mapping (found: {flip_target!r}).",
                    code="missing_mixin_packaging",
                )
        if resolved_mc == "1.20.6":
            bad_compat = [
                f"{cfg_name}:{lvl}"
                for cfg_name, lvl in compat_levels.items()
                if (cm := re.match(r"^JAVA_(\d+)$", lvl)) and int(cm.group(1)) > 17
            ]
            if bad_compat:
                raise CmaError(
                    f"Forge 1.20.6 JAR {path.name} declares Mixin compatibilityLevel above JAVA_17 "
                    f"(unsupported by Mixin 0.8.5): {', '.join(bad_compat)}.",
                    code="incompatible_mixin_level",
                )
        if (resolved_mc in {"1.20.6", "1.21.1", "1.21.4"} or resolved_mc.startswith("26.")) and (
            has_mixin_refmap or dangling_refmap_configs
        ):
            raise CmaError(
                f"Mojmap Forge {resolved_mc} JAR {path.name} must not ship cma.refmap.json or dangling refmap declarations "
                f"(has_refmap={has_mixin_refmap}, dangling={dangling_refmap_configs}).",
                code="unexpected_refmap",
            )
        return

    if loader != "neoforge":
        return

    if resolved_mc == "1.20.1":
        missing_manifest = [m for m in ("cma.mixins.json", "cma.neoforge.mixins.json") if m not in manifest_mixin_configs]
        if missing_manifest:
            raise CmaError(
                f"NeoForge 1.20.1 JAR {path.name} MANIFEST.MF MixinConfigs is missing required config(s): "
                f"{', '.join(missing_manifest)} (found: {manifest_mixin_configs}).",
                code="missing_mixin_packaging",
            )
        if not has_mixin_refmap:
            raise CmaError(
                f"NeoForge 1.20.1 JAR {path.name} is missing required SRG refmap cma.refmap.json.",
                code="missing_mixin_packaging",
            )
    elif resolved_mc in {"1.20.4", "1.20.6", "1.21.1", "1.21.4", "1.21.8", "1.21.9"} or resolved_mc.startswith("26."):
        if "cma.mixins.json" not in toml_mixin_configs or "cma.neoforge.mixins.json" not in toml_mixin_configs:
            raise CmaError(
                f"NeoForge {resolved_mc} JAR {path.name} {metadata_entry} [[mixins]] is missing required config(s) "
                f"(found: {toml_mixin_configs}).",
                code="missing_mixin_packaging",
            )
        if has_mixin_refmap or dangling_refmap_configs:
            raise CmaError(
                f"Mojmap NeoForge {resolved_mc} JAR {path.name} must not ship cma.refmap.json or dangling refmap declarations "
                f"(has_refmap={has_mixin_refmap}, dangling={dangling_refmap_configs}).",
                code="unexpected_refmap",
            )


def verify_jar(
    jar_path: Path | str,
    *,
    expected_sha256: str | None = None,
    expected_mc: str | None = None,
    expected_loader: str | None = None,
    repo_root: Path | str | None = None,
    runtimes_path: Path | str | None = None,
    allow_unpinned: bool = False,
) -> dict[str, Any]:
    """Verify a CMA mod JAR: exists, non-slim, SHA-256, loader metadata, nested Baritone runtime, and root Mixins."""
    path = Path(jar_path).expanduser().resolve()
    if not path.is_file():
        raise CmaError(f"JAR file does not exist: {path}", code="jar_missing")
    if re.search(r"-slim\.jar$", path.name, re.IGNORECASE):
        raise SafetyError(
            f"Refusing slim JAR without embedded Baritone runtime: {path.name}",
            code="slim_jar_rejected",
        )

    actual_sha = _sha256_file(path)
    sha_verified: bool | None = None
    if expected_sha256 is not None:
        want = expected_sha256.strip().lower()
        if actual_sha != want:
            raise CmaError(
                f"SHA-256 mismatch for {path.name}: expected {want}, got {actual_sha}",
                code="sha256_mismatch",
                details={"expected": want, "actual": actual_sha, "jar": str(path)},
            )
        sha_verified = True

    try:
        zf = zipfile.ZipFile(path, "r")
    except zipfile.BadZipFile as exc:
        raise CmaError(f"Invalid or corrupt ZIP/JAR archive: {path}", code="invalid_jar") from exc

    with zf:
        names = set(zf.namelist())
        mf_headers = (
            _parse_manifest_headers(zf.read("META-INF/MANIFEST.MF").decode("utf-8", errors="replace"))
            if "META-INF/MANIFEST.MF" in names
            else {}
        )
        loader, metadata_entry, metadata_text, mod_id, mod_version, declared_mc, mc_ranges = (
            _detect_jar_loader_and_metadata(zf, path, names, mf_headers, expected_loader)
        )
        if expected_mc:
            range_style = "semver" if loader == "fabric" else "maven"
            if not (mc_ranges and any(version_in_range(expected_mc, rng, style=range_style) is True for rng in mc_ranges)):
                raise CmaError(
                    f"{path.name}: {metadata_entry} declares Minecraft '{declared_mc}', which does not match '{expected_mc}'.",
                    code="minecraft_version_mismatch",
                )

        jarjar_metadata = "META-INF/jarjar/metadata.json" in names
        baritone_entries = sorted(
            n
            for n in names
            if n.startswith(("META-INF/jarjar/", "META-INF/jars/"))
            and "baritone" in n.lower()
            and n.endswith(".jar")
        )
        has_mixin_config = "cma.mixins.json" in names
        has_mixin_refmap = "cma.refmap.json" in names
        mixin_info = _collect_jar_mixin_info(zf, names, mf_headers, loader, metadata_text, has_mixin_refmap)
        is_root_forge = loader == "forge" and (
            (bool(declared_mc) and version_in_range("1.18.2", declared_mc, style="maven") is True)
            or bool(re.match(r"^CodexMinecraftAugment-(?:forge-1\.18\.2-|\d+\.\d+)", path.name))
        )

    resolved_mc = _resolve_target_mc_from_jar(
        path,
        loader=loader,
        is_root_forge=is_root_forge,
        mc_ranges=mc_ranges,
        declared_mc=declared_mc,
        expected_mc=expected_mc,
    )
    baritone_info = verify_nested_baritone(
        path,
        resolved_mc,
        loader,
        is_root=is_root_forge,
        repo_root=repo_root,
        runtimes_path=runtimes_path,
        allow_unpinned=allow_unpinned,
    )
    _verify_jar_mixin_packaging(
        path,
        loader=loader,
        is_root_forge=is_root_forge,
        resolved_mc=resolved_mc,
        names=names,
        has_mixin_config=has_mixin_config,
        has_mixin_refmap=has_mixin_refmap,
        mixin_info=mixin_info,
        metadata_entry=metadata_entry,
    )

    return {
        "valid": True,
        "jar": str(path),
        "name": path.name,
        "sizeBytes": path.stat().st_size,
        "sha256": actual_sha,
        "sha256Verified": sha_verified,
        "loader": loader,
        "metadataEntry": metadata_entry,
        "modId": mod_id,
        "modVersion": mod_version,
        "declaredMinecraft": declared_mc,
        "resolvedMinecraft": resolved_mc,
        "hasPlaceholders": False,
        "isRootForge": is_root_forge,
        "hasJarJarMetadata": jarjar_metadata,
        "baritoneJarJarEntries": baritone_entries,
        "baritone": baritone_info,
        "hasMixinConfig": has_mixin_config,
        "hasMixinRefmap": has_mixin_refmap,
    }


def _gradle_wrapper(project_dir: Path) -> Path:
    wrapper = project_dir / ("gradlew.bat" if is_windows() else "gradlew")
    if not wrapper.is_file():
        raise CmaError(f"Gradle wrapper not found: {wrapper}", code="gradle_wrapper_missing")
    return wrapper


def _uses_nested_forge(edition_dir: Path) -> bool:
    """Return True when an edition excludes `:forge` from settings.gradle and builds Forge via `buildForge`."""
    if (edition_dir / "forge" / "settings.gradle").is_file():
        return True
    settings_file = edition_dir / "settings.gradle"
    if settings_file.is_file():
        try:
            text = settings_file.read_text(encoding="utf-8", errors="ignore")
            if "it != 'forge'" in text or 'it != "forge"' in text:
                return True
        except OSError:
            pass
    return False


def _run_gradle_plan(plan: dict[str, Any], *, as_json: bool = False) -> None:
    env = os.environ.copy()
    env["JAVA_HOME"] = plan["javaHome"]
    if plan.get("gradleUserHome") and not str(plan["gradleUserHome"]).startswith("("):
        env["GRADLE_USER_HOME"] = str(plan["gradleUserHome"])
    wrapper_path = Path(plan["wrapper"])
    if not is_windows() and not os.access(wrapper_path, os.X_OK):
        cmd = ["sh", str(wrapper_path), *plan["arguments"]]
    else:
        cmd = [str(wrapper_path), *plan["arguments"]]
    # Redirect Gradle stdout to stderr in --json mode so stdout remains pure valid JSON.
    stdout_target = sys.stderr if as_json else None
    proc = subprocess.run(
        cmd,
        cwd=plan["projectDir"],
        env=env,
        stdin=subprocess.DEVNULL,
        stdout=stdout_target,
        check=False,
    )
    if proc.returncode != 0:
        raise CmaError(
            f"Gradle build failed in {plan['projectDir']} (exit {proc.returncode}).",
            code="gradle_build_failed",
            details={"exitCode": proc.returncode, "projectDir": plan["projectDir"]},
        )


def build_targets(
    repo_root: Path,
    shadow_workspace: Path,
    *,
    mc_version: str = "1.18.2",
    loader: str = "all",
    max_workers: int = 8,
    shared_gradle_home: bool = False,
    output_dir: str | None = None,
    dry_run: bool = False,
    as_json: bool = False,
    baritone_cache_dir: str | Path | None = None,
    offline: bool = False,
) -> dict[str, Any]:
    """Build root Forge 1.18.2 and/or a matching edition profile with isolated Gradle home."""
    if max_workers < 1 or max_workers > 64:
        raise UsageError(f"--max-workers must be between 1 and 64, got {max_workers}")
    if loader not in ("all", *VALID_LOADERS):
        raise UsageError(f"Unsupported loader: {loader}")

    resolved_baritone_cache = resolve_cache_dir(baritone_cache_dir, shadow_workspace=shadow_workspace)
    runtimes_manifest = repo_root / "third_party" / "baritone" / "runtimes.json"

    jdks = find_jdks(shadow_workspace)
    all_jdk_homes = ",".join(j["home"] for j in jdks)
    profiles = _discover_edition_profiles(repo_root)
    stamp = get_git_stamp(repo_root)

    root_props = parse_properties_file(repo_root / "gradle.properties")
    root_mc = root_props.get("minecraft_version", "1.18.2")

    build_root = mc_version == root_mc and loader in ("all", "forge")
    matching_profiles = [p for p in profiles if p["minecraftVersion"] == mc_version]
    edition_profile = matching_profiles[0] if matching_profiles else None

    build_edition = False
    edition_loaders: list[str] = []
    if edition_profile is not None:
        if loader == "all":
            build_edition = True
            edition_loaders = list(edition_profile["loaders"])
        elif loader in edition_profile["loaders"]:
            build_edition = True
            edition_loaders = [loader]
        elif not build_root:
            raise UsageError(
                f"Loader '{loader}' is not supported by {edition_profile['edition']} / {mc_version}; "
                f"supported: {', '.join(edition_profile['loaders'])}"
            )

    if not build_root and not build_edition:
        available = sorted({root_mc, *(p["minecraftVersion"] for p in profiles)})
        raise UsageError(
            f"No target matches Minecraft '{mc_version}' with loader '{loader}'. "
            f"Available Minecraft versions: {', '.join(available)}"
        )

    plans: list[dict[str, Any]] = []
    built_jars: list[dict[str, Any]] = []

    if build_root:
        jdk_sel = select_jdk_for_target({"isRoot": True, "javaVersion": 17, "minecraftVersion": root_mc}, jdks)
        if not jdk_sel["ready"] and not dry_run:
            raise CmaError("Install JDK 17 or set JAVA_HOME_17 to build root Forge 1.18.2.", code="jdk_missing")
        wrapper = _gradle_wrapper(repo_root)
        args_list = [
            "clean",
            "assemble",
            "verifyMixinPackaging",
            "--no-daemon",
            "--parallel",
            f"--max-workers={max_workers}",
            "--console=plain",
        ]
        if all_jdk_homes:
            args_list.append(f"-Dorg.gradle.java.installations.paths={all_jdk_homes}")
        if offline:
            args_list.append("--offline")
        root_plan = {
            "kind": "root",
            "edition": "root",
            "minecraftVersion": root_mc,
            "loaders": ["forge"],
            "projectDir": str(repo_root),
            "wrapper": str(wrapper),
            "javaHome": jdk_sel["gradleJvm"] or "(missing JDK 17)",
            "gradleUserHome": "(shared ~/.gradle)",
            "outputDirectory": str(Path(output_dir).expanduser().resolve()) if output_dir else str(repo_root / "build" / "libs"),
            "arguments": args_list,
            "jdkNote": jdk_sel["note"],
        }
        plans.append(root_plan)

    if build_edition and edition_profile is not None:
        jdk_sel = select_jdk_for_target(
            {
                "isRoot": False,
                "javaVersion": edition_profile["javaVersion"],
                "minecraftVersion": mc_version,
            },
            jdks,
        )
        if not dry_run:
            if not jdk_sel["toolchainJdk"]:
                raise CmaError(
                    f"Install JDK {edition_profile['javaVersion']} or set JAVA_HOME_{edition_profile['javaVersion']}.",
                    code="jdk_missing",
                )
            if not jdk_sel["gradleJvm"]:
                req_jvm = jdk_sel["requiredGradleJvmMajor"]
                raise CmaError(
                    f"Gradle requires JDK {req_jvm} for {edition_profile['edition']} / {mc_version}; "
                    f"install JDK {req_jvm} or set JAVA_HOME_{req_jvm}.",
                    code="jdk_missing",
                )
        ed_dir: Path = edition_profile["directory"]
        wrapper = _gradle_wrapper(ed_dir)
        if loader == "all" or set(edition_loaders) == set(edition_profile["loaders"]):
            tasks = ["clean", "buildAll"]
            extra_prop_args: list[str] = []
        elif edition_loaders[0] == "forge" and _uses_nested_forge(ed_dir):
            tasks = ["buildForge"]
            extra_prop_args = ["-Pcma.forgeClean=true"]
        else:
            tasks = [f":{edition_loaders[0]}:clean", f":{edition_loaders[0]}:build"]
            extra_prop_args = []
        prop_args = [f"-P{k}={v}" for k, v in edition_profile["properties"].items()]
        prop_args.extend(extra_prop_args)
        prop_args.append(f"-Pcma.baritone.cacheDir={resolved_baritone_cache}")
        args_list = [*tasks, *prop_args]
        if all_jdk_homes:
            args_list.append(f"-Dorg.gradle.java.installations.paths={all_jdk_homes}")
        if offline:
            args_list.append("--offline")
        args_list.extend(["--no-daemon", "--parallel", f"--max-workers={max_workers}", "--console=plain"])

        gradle_home = "(shared ~/.gradle)" if shared_gradle_home else str(shadow_workspace / "temp" / "gradle-home-editions")
        ed_out = Path(output_dir).expanduser().resolve() if output_dir else (repo_root / "build" / "editions" / mc_version)
        ed_plan = {
            "kind": "edition",
            "edition": edition_profile["edition"],
            "minecraftVersion": mc_version,
            "loaders": edition_loaders,
            "profile": str(edition_profile["profile"]),
            "projectDir": str(ed_dir),
            "wrapper": str(wrapper),
            "javaHome": jdk_sel["gradleJvm"] or f"(missing JDK {jdk_sel['requiredGradleJvmMajor']})",
            "toolchainJdk": jdk_sel["toolchainJdk"],
            "gradleUserHome": gradle_home,
            "baritoneCacheDir": str(resolved_baritone_cache),
            "outputDirectory": str(ed_out),
            "arguments": args_list,
            "jdkNote": jdk_sel["note"],
        }
        plans.append(ed_plan)

    if dry_run:
        return {
            "dryRun": True,
            "baritoneCacheDir": str(resolved_baritone_cache),
            "plans": plans,
            "jars": [],
        }

    ensured_baritone: list[dict[str, Any]] = []
    if runtimes_manifest.is_file():
        for plan in plans:
            if plan["kind"] == "root":
                ensured_baritone.append(
                    ensure_runtime(
                        f"root-{plan['minecraftVersion']}/forge",
                        repo_root=repo_root,
                        cache_dir=resolved_baritone_cache,
                        shadow_workspace=shadow_workspace,
                        offline=offline,
                    )
                )
            else:
                for ldr in plan["loaders"]:
                    ensured_baritone.append(
                        ensure_runtime(
                            f"{plan['minecraftVersion']}/{ldr}",
                            repo_root=repo_root,
                            cache_dir=resolved_baritone_cache,
                            shadow_workspace=shadow_workspace,
                            offline=offline,
                        )
                    )

    for plan in plans:
        _run_gradle_plan(plan, as_json=as_json)
        if plan["kind"] == "root":
            base_ver = root_props.get("mod_version", "0.3.34")
            mod_ver = format_mod_version(base_ver, repo_root=repo_root, stamp=stamp)
            jar_name = f"CodexMinecraftAugment-forge-{root_mc}-{mod_ver}.jar"
            jar_file = repo_root / "build" / "libs" / jar_name
            verified = verify_jar(
                jar_file,
                expected_mc=root_mc,
                expected_loader="forge",
                repo_root=repo_root,
            )
            if output_dir:
                dest_dir = Path(plan["outputDirectory"])
                dest_dir.mkdir(parents=True, exist_ok=True)
                dest = dest_dir / jar_file.name
                if dest.resolve() != jar_file.resolve():
                    shutil.copy2(jar_file, dest)
                    verified["copiedTo"] = str(dest)
            built_jars.append(verified)
        else:
            assert edition_profile is not None
            base_ver = edition_profile["properties"].get("mod_version", "")
            mod_ver = format_mod_version(base_ver, repo_root=repo_root, stamp=stamp)
            ed_dir = Path(plan["projectDir"])
            dest_dir = Path(plan["outputDirectory"])
            dest_dir.mkdir(parents=True, exist_ok=True)
            for ldr in plan["loaders"]:
                jar_name = f"CodexMinecraftAugment-{ldr}-{mc_version}-{mod_ver}.jar"
                libs_jar = ed_dir / ldr / "build" / "libs" / jar_name
                verified = verify_jar(
                    libs_jar,
                    expected_mc=mc_version,
                    expected_loader=ldr,
                    repo_root=repo_root,
                )
                dest = dest_dir / libs_jar.name
                shutil.copy2(libs_jar, dest)
                verified["copiedTo"] = str(dest)
                built_jars.append(verified)

    return {
        "dryRun": False,
        "baritoneCacheDir": str(resolved_baritone_cache),
        "ensuredBaritone": ensured_baritone,
        "plans": plans,
        "jars": built_jars,
    }


def _load_protocol_actions(path: Path) -> list[str]:
    if not path.is_file():
        raise CmaError(f"Protocol action catalog not found: {path}", code="protocol_missing")
    data = json.loads(path.read_text(encoding="utf-8"))
    actions = data.get("actions")
    if not isinstance(actions, list):
        raise CmaError(f"Protocol file lacks 'actions' list: {path}", code="protocol_invalid")
    return [str(a) for a in actions]


def compute_parity(repo_root: Path, edition: str | None = None) -> dict[str, Any]:
    """Compare offline protocol/actions-root-1.18.2.json vs protocol/actions-<edition>.json."""
    proto_dir = repo_root / "protocol"
    manifest_path = proto_dir / "manifest.json"
    if not manifest_path.is_file():
        raise CmaError(f"Protocol manifest not found: {manifest_path}", code="protocol_missing")
    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    editions_map: dict[str, Any] = manifest.get("editions", {})

    root_entry = editions_map.get("root-1.18.2", {"file": "actions-root-1.18.2.json"})
    root_file = proto_dir / str(root_entry.get("file", "actions-root-1.18.2.json"))
    root_actions = set(_load_protocol_actions(root_file))

    if edition:
        key = edition.strip().removeprefix("minecraft-")
        if key == "1.18.2":
            key = "1.18.2-fabric"
        if key in editions_map:
            selected_keys = [key]
        else:
            # Check if edition matches a supportedMinecraftVersions entry (e.g. 26.2 / 26.4 / 26.4.1 -> 26.1)
            matched = [
                k
                for k, v in editions_map.items()
                if key in (v.get("supportedMinecraftVersions") or []) or v.get("minecraftVersion") == key
            ]
            if matched:
                selected_keys = [m for m in matched if m != "root-1.18.2"] or matched
            else:
                direct = proto_dir / f"actions-{key}.json"
                if direct.is_file():
                    selected_keys = [key]
                else:
                    avail = [k for k in editions_map if k != "root-1.18.2"]
                    raise UsageError(
                        f"Unknown protocol edition '{edition}'. Available: {', '.join(avail)}"
                    )
    else:
        selected_keys = [k for k in editions_map if k != "root-1.18.2"]

    comparisons: list[dict[str, Any]] = []
    for key in selected_keys:
        meta = editions_map.get(key, {})
        file_name = str(meta.get("file", f"actions-{key}.json"))
        ed_actions = set(_load_protocol_actions(proto_dir / file_name))
        shared = sorted(root_actions & ed_actions)
        root_only = sorted(root_actions - ed_actions)
        edition_only = sorted(ed_actions - root_actions)
        coverage = round((len(shared) / len(root_actions) * 100.0), 1) if root_actions else 100.0
        known_differences: list[dict[str, str]] = []
        for action in (
            "world.harvest.tree",
            "benchmark.status",
            "benchmark.configure",
            "benchmark.preflight",
            "benchmark.run",
            "benchmark.abort",
        ):
            if action in shared:
                known_differences.append(
                    {
                        "action": action,
                        "field": "focusRequirement",
                        "root": "focused",
                        "edition": "none",
                    }
                )
        comparisons.append(
            {
                "edition": key,
                "file": file_name,
                "schemaProfile": meta.get("schemaProfile"),
                "loaders": meta.get("loaders", []),
                "javaVersion": meta.get("javaVersion"),
                "rootCount": len(root_actions),
                "editionCount": len(ed_actions),
                "sharedCount": len(shared),
                "rootOnlyCount": len(root_only),
                "editionOnlyCount": len(edition_only),
                "coveragePercent": coverage,
                "shared": shared,
                "rootOnly": root_only,
                "editionOnly": edition_only,
                "knownDifferences": known_differences,
                "differencesFrom26_1": meta.get("differencesFrom26_1", []),
            }
        )

    return {
        "root": {
            "edition": "root-1.18.2",
            "file": root_file.name,
            "actionCount": len(root_actions),
        },
        "comparisons": comparisons,
    }


# --- CLI Subcommand Handlers ---


def _cmd_targets_list(args: argparse.Namespace) -> int:
    as_json = bool(getattr(args, "json", False))
    paths = resolve_paths(
        repo=getattr(args, "repo", None),
        prism=getattr(args, "prism", None),
        shadow=getattr(args, "shadow", None),
    )
    jdks = find_jdks(paths.shadow_workspace)
    rows = discover_targets(paths.repo_root, shadow_workspace=paths.shadow_workspace)
    if args.mc:
        rows = [r for r in rows if r["minecraftVersion"] == args.mc]
    if args.loader and args.loader != "all":
        rows = [r for r in rows if r["loader"] == args.loader]

    lines = [f"CMA Build Targets ({len(rows)} target(s), {len(jdks)} JDK(s) discovered):"]
    for r in rows:
        jdk = r["jdk"]
        jdk_status = f"JDK {r['javaVersion']} (Gradle {jdk['requiredGradleJvmMajor']})"
        if not jdk["ready"]:
            jdk_status += " [MISSING]"
        jar_flag = "built" if r["jarExists"] else "not-built"
        lines.append(
            f"  {r['minecraftVersion']:<7} {r['loader']:<9} {r['edition']:<17} "
            f"{r['modVersion']:<28} {jdk_status:<26} [{jar_flag}]"
        )
    return emit_success(
        "targets list",
        {"targets": rows, "jdks": jdks, "count": len(rows)},
        as_json=as_json,
        text="\n".join(lines),
    )


def _cmd_targets_build(args: argparse.Namespace) -> int:
    as_json = bool(getattr(args, "json", False))
    paths = resolve_paths(
        repo=getattr(args, "repo", None),
        prism=getattr(args, "prism", None),
        shadow=getattr(args, "shadow", None),
        ensure_shadow=not args.dry_run and not args.shared_gradle_home,
    )
    result = build_targets(
        paths.repo_root,
        paths.shadow_workspace,
        mc_version=args.mc,
        loader=args.loader,
        max_workers=args.max_workers,
        shared_gradle_home=args.shared_gradle_home,
        output_dir=args.output_dir,
        dry_run=args.dry_run,
        as_json=as_json,
        baritone_cache_dir=getattr(args, "baritone_cache_dir", None),
        offline=bool(getattr(args, "offline", False)),
    )
    lines: list[str] = []
    if result["dryRun"]:
        lines.append(f"Dry-run build plan ({len(result['plans'])} Gradle invocation(s)):")
        for p in result["plans"]:
            lines.append(f"  [{p['kind']}] {p['edition']} MC {p['minecraftVersion']} ({','.join(p['loaders'])})")
            lines.append(f"    JAVA_HOME={p['javaHome']}  GRADLE_USER_HOME={p['gradleUserHome']}")
            lines.append(f"    cmd: {p['wrapper']} {' '.join(p['arguments'])}")
    else:
        lines.append(f"Built and verified {len(result['jars'])} JAR(s):")
        for j in result["jars"]:
            dest = j.get("copiedTo") or j["jar"]
            lines.append(f"  [{j['loader']}] {dest}  sha256={j['sha256'][:16]}...")
    return emit_success("targets build", result, as_json=as_json, text="\n".join(lines))


def _cmd_targets_verify(args: argparse.Namespace) -> int:
    as_json = bool(getattr(args, "json", False))
    repo_root: Path | None = None
    try:
        paths = resolve_paths(
            repo=getattr(args, "repo", None),
            prism=getattr(args, "prism", None),
            shadow=getattr(args, "shadow", None),
        )
        repo_root = paths.repo_root
    except CmaError:
        if getattr(args, "repo", None):
            raise
    allow_unpinned = bool(getattr(args, "allow_unpinned", False))
    result = verify_jar(
        args.jar,
        expected_sha256=args.expected_sha256,
        expected_mc=args.mc,
        expected_loader=args.loader,
        repo_root=repo_root,
        runtimes_path=getattr(args, "runtimes", None),
        allow_unpinned=allow_unpinned,
    )
    baritone_info = result.get("baritone") or {}
    if baritone_info.get("embedded"):
        baritone_note = f"  baritone={baritone_info.get('nestedFile')} ({str(baritone_info.get('nestedSha256') or '')[:12]})"
        if not baritone_info.get("pinVerified"):
            baritone_note += " [UNPINNED]"
    elif baritone_info.get("kind") == "not-embedded":
        baritone_note = "  baritone=not-embedded"
    else:
        baritone_note = ""
    status_prefix = "OK" if baritone_info.get("pinVerified", True) else "UNPINNED"
    text = (
        f"{status_prefix} {result['name']}  loader={result['loader']}  mc={result['declaredMinecraft'] or '?'}  "
        f"sha256={result['sha256']}{baritone_note}"
    )
    return emit_success("targets verify", result, as_json=as_json, text=text)


def _resolve_baritone_target_keys(args: argparse.Namespace, data: dict[str, Any]) -> list[str]:
    if getattr(args, "all", False):
        return sorted(data["targets"].keys())
    if getattr(args, "target", None):
        return [str(args.target).strip()]
    mc = (getattr(args, "mc", None) or "").strip()
    ldr = (getattr(args, "loader", None) or "").strip().lower()
    if mc and ldr and ldr != "all":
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


def _cmd_targets_baritone_list(args: argparse.Namespace) -> int:
    as_json = bool(getattr(args, "json", False))
    paths = resolve_paths(
        repo=getattr(args, "repo", None),
        prism=getattr(args, "prism", None),
        shadow=getattr(args, "shadow", None),
    )
    res = list_runtimes(
        repo_root=paths.repo_root,
        runtimes_path=getattr(args, "runtimes", None),
        cache_dir=getattr(args, "cache_dir", None),
        shadow_workspace=paths.shadow_workspace,
    )
    lines = [f"Baritone Runtimes ({res['count']} target(s), cache={res['cacheDir']}):"]
    for row in res["targets"]:
        flag = "cached" if row["cached"] else "missing"
        lines.append(f"  {row['target']:<22} {row['kind']:<13} {row['version'] or '-':<28} [{flag}]")
    return emit_success("targets baritone list", res, as_json=as_json, text="\n".join(lines))


def _cmd_targets_baritone_ensure(args: argparse.Namespace) -> int:
    as_json = bool(getattr(args, "json", False))
    paths = resolve_paths(
        repo=getattr(args, "repo", None),
        prism=getattr(args, "prism", None),
        shadow=getattr(args, "shadow", None),
    )
    runtimes_path = getattr(args, "runtimes", None)
    data = load_runtimes(repo_root=paths.repo_root, runtimes_path=runtimes_path)
    keys = _resolve_baritone_target_keys(args, data)
    ensured = [
        ensure_runtime(
            k,
            repo_root=paths.repo_root,
            runtimes_path=runtimes_path,
            cache_dir=getattr(args, "cache_dir", None),
            shadow_workspace=paths.shadow_workspace,
            offline=bool(getattr(args, "offline", False)),
        )
        for k in keys
    ]
    lines = [f"Ensured {len(ensured)} Baritone runtime(s):"] + [
        f"  {r['target']:<22} {r['status']:<16} {r.get('jarPath') or r.get('reason', '')}" for r in ensured
    ]
    return emit_success("targets baritone ensure", {"runtimes": ensured}, as_json=as_json, text="\n".join(lines))


def _cmd_targets_baritone_build(args: argparse.Namespace) -> int:
    as_json = bool(getattr(args, "json", False))
    paths = resolve_paths(
        repo=getattr(args, "repo", None),
        prism=getattr(args, "prism", None),
        shadow=getattr(args, "shadow", None),
        ensure_shadow=not bool(getattr(args, "dry_run", False)),
    )
    res = build_runtime_from_source(
        args.target,
        repo_root=paths.repo_root,
        shadow_workspace=paths.shadow_workspace,
        runtimes_path=getattr(args, "runtimes", None),
        cache_dir=getattr(args, "cache_dir", None),
        dry_run=bool(getattr(args, "dry_run", False)),
    )
    text = (
        f"Dry-run Baritone build plan for {res['target']} ({res['repo']}@{res['commit'][:7]})"
        if res["dryRun"]
        else f"Built Baritone runtime {res['target']} -> {res['jarPath']} (sha256={res['sha256']})"
    )
    return emit_success("targets baritone build", res, as_json=as_json, text=text)


def _cmd_targets_baritone_verify(args: argparse.Namespace) -> int:
    as_json = bool(getattr(args, "json", False))
    paths = resolve_paths(
        repo=getattr(args, "repo", None),
        prism=getattr(args, "prism", None),
        shadow=getattr(args, "shadow", None),
    )
    runtimes_path = getattr(args, "runtimes", None)
    cache_dir = getattr(args, "cache_dir", None)
    if getattr(args, "all", False) or (not getattr(args, "target", None) and not getattr(args, "mc", None)):
        res = verify_cache(
            repo_root=paths.repo_root,
            runtimes_path=runtimes_path,
            cache_dir=cache_dir,
            shadow_workspace=paths.shadow_workspace,
        )
    else:
        data = load_runtimes(repo_root=paths.repo_root, runtimes_path=runtimes_path)
        keys = _resolve_baritone_target_keys(args, data)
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


def _cmd_targets_parity(args: argparse.Namespace) -> int:
    as_json = bool(getattr(args, "json", False))
    paths = resolve_paths(
        repo=getattr(args, "repo", None),
        prism=getattr(args, "prism", None),
        shadow=getattr(args, "shadow", None),
    )
    result = compute_parity(paths.repo_root, edition=args.edition)
    lines = [
        f"Offline Action Parity vs {result['root']['edition']} ({result['root']['actionCount']} actions):"
    ]
    for c in result["comparisons"]:
        lines.append(
            f"  {c['edition']:<14} total={c['editionCount']:<3} shared={c['sharedCount']:<3} "
            f"rootOnly={c['rootOnlyCount']:<3} editionOnly={c['editionOnlyCount']:<2} ({c['coveragePercent']}%)"
        )
        if args.edition:
            if c["editionOnly"]:
                lines.append(f"    edition-only: {', '.join(c['editionOnly'])}")
            if c["rootOnly"]:
                lines.append(f"    root-only ({len(c['rootOnly'])}): {', '.join(c['rootOnly'][:20])}" + (" ..." if len(c["rootOnly"]) > 20 else ""))
    return emit_success("targets parity", result, as_json=as_json, text="\n".join(lines))


def _add_common_flags(parser: argparse.ArgumentParser) -> None:
    parser.add_argument("--json", action="store_true", default=argparse.SUPPRESS, help="Emit JSON envelope")
    parser.add_argument("--repo", default=argparse.SUPPRESS, help="Override CMA repository root")
    parser.add_argument("--prism", default=argparse.SUPPRESS, help="Override Prism Launcher data root")
    parser.add_argument("--shadow", default=argparse.SUPPRESS, help="Override external shadow workspaces root")


def register_targets(subparsers: argparse._SubParsersAction[argparse.ArgumentParser]) -> None:
    """Register `cma targets <list|build|verify|parity|baritone>`."""
    p_targets = subparsers.add_parser(
        "targets",
        help="List, build, verify, and compare CMA Minecraft/loader targets",
    )
    t_sub = p_targets.add_subparsers(dest="targets_op", metavar="<op>")
    p_targets.set_defaults(
        handler=lambda _a: (_ for _ in ()).throw(
            UsageError("Specify a targets subcommand: list, build, verify, parity, baritone")
        ),
        command_name="targets",
    )

    # list
    p_list = t_sub.add_parser("list", help="List full root + edition target matrix with JDKs and JAR status")
    p_list.add_argument("--mc", help="Filter by Minecraft version (e.g. 1.18.2, 26.2, 26.4, 26.4.1)")
    p_list.add_argument("--loader", choices=["all", *VALID_LOADERS], help="Filter by mod loader")
    _add_common_flags(p_list)
    p_list.set_defaults(handler=_cmd_targets_list, command_name="targets list")

    # build
    p_build = t_sub.add_parser("build", help="Build root and/or edition target JARs via Gradle")
    p_build.add_argument("--mc", default="1.18.2", help="Minecraft version to build (default: 1.18.2; supports up to 26.4.1)")
    p_build.add_argument("--loader", choices=["all", *VALID_LOADERS], default="all", help="Loader(s) to build (default: all)")
    p_build.add_argument("--max-workers", type=int, default=8, help="Gradle --max-workers (default: 8)")
    p_build.add_argument("--shared-gradle-home", action="store_true", help="Use shared ~/.gradle instead of shadow Gradle home")
    p_build.add_argument("--output-dir", help="Optional output directory for built JAR copies")
    p_build.add_argument("--baritone-cache-dir", help="Explicit external Baritone runtime cache directory")
    p_build.add_argument("--offline", action="store_true", help="Fail closed without downloading Baritone runtimes and pass --offline to Gradle")
    p_build.add_argument("--dry-run", action="store_true", help="Show Gradle build plan without executing")
    _add_common_flags(p_build)
    p_build.set_defaults(handler=_cmd_targets_build, command_name="targets build")

    # verify
    p_verify = t_sub.add_parser("verify", help="Verify a CMA JAR (non-slim, SHA-256, loader metadata, nested Baritone)")
    p_verify.add_argument("--jar", required=True, help="Path to JAR file to verify")
    p_verify.add_argument("--expected-sha256", help="Expected SHA-256 hex digest")
    p_verify.add_argument("--mc", help="Verify metadata declares this Minecraft version")
    p_verify.add_argument("--loader", choices=list(VALID_LOADERS), help="Verify metadata matches this loader")
    p_verify.add_argument("--runtimes", help="Explicit path to Baritone runtimes.json")
    p_verify.add_argument(
        "--allow-unpinned",
        action="store_true",
        help="Allow JAR verification without third_party/baritone/runtimes.json pin enforcement",
    )
    _add_common_flags(p_verify)
    p_verify.set_defaults(handler=_cmd_targets_verify, command_name="targets verify")

    # parity
    p_parity = t_sub.add_parser("parity", help="Compare offline protocol action catalogs (root vs editions)")
    p_parity.add_argument("--edition", help="Edition key (e.g. 1.18.2-fabric, 1.20.1, 1.21.1, 26.1, 26.4, 26.4.1); omit for all")
    _add_common_flags(p_parity)
    p_parity.set_defaults(handler=_cmd_targets_parity, command_name="targets parity")

    # baritone
    p_bar = t_sub.add_parser("baritone", help="Manage external Baritone runtime cache (list, ensure, build, verify)")
    b_sub = p_bar.add_subparsers(dest="baritone_op", metavar="<op>")
    p_bar.set_defaults(
        handler=lambda _a: (_ for _ in ()).throw(
            UsageError("Specify a targets baritone subcommand: list, ensure, build, verify")
        ),
        command_name="targets baritone",
    )

    p_b_list = b_sub.add_parser("list", help="List pinned Baritone runtimes and external cache status")
    p_b_list.add_argument("--runtimes", help="Explicit path to runtimes.json")
    p_b_list.add_argument("--cache-dir", help="Explicit Baritone cache directory")
    _add_common_flags(p_b_list)
    p_b_list.set_defaults(handler=_cmd_targets_baritone_list, command_name="targets baritone list")

    p_b_ensure = b_sub.add_parser("ensure", help="Ensure pinned Baritone runtime(s) exist in the external cache")
    p_b_ensure.add_argument("--target", help="Explicit target key (e.g. 1.18.2/fabric)")
    p_b_ensure.add_argument("--mc", help="Minecraft version")
    p_b_ensure.add_argument("--loader", choices=["all", *VALID_LOADERS], help="Mod loader")
    p_b_ensure.add_argument("--all", action="store_true", help="Ensure all targets")
    p_b_ensure.add_argument("--offline", action="store_true", help="Fail closed without network downloads")
    p_b_ensure.add_argument("--runtimes", help="Explicit path to runtimes.json")
    p_b_ensure.add_argument("--cache-dir", help="Explicit Baritone cache directory")
    _add_common_flags(p_b_ensure)
    p_b_ensure.set_defaults(handler=_cmd_targets_baritone_ensure, command_name="targets baritone ensure")

    p_b_build = b_sub.add_parser("build", help="Build a source-build Baritone runtime from pinned commit and patches")
    p_b_build.add_argument("--target", required=True, help="Target key to build from source (e.g. 1.20.1/fabric)")
    p_b_build.add_argument("--dry-run", action="store_true", help="Show build plan without executing")
    p_b_build.add_argument("--runtimes", help="Explicit path to runtimes.json")
    p_b_build.add_argument("--cache-dir", help="Explicit Baritone cache directory")
    _add_common_flags(p_b_build)
    p_b_build.set_defaults(handler=_cmd_targets_baritone_build, command_name="targets baritone build")

    p_b_verify = b_sub.add_parser("verify", help="Verify cached/vendored Baritone runtime(s) offline")
    p_b_verify.add_argument("--target", help="Explicit target key")
    p_b_verify.add_argument("--mc", help="Minecraft version")
    p_b_verify.add_argument("--loader", choices=["all", *VALID_LOADERS], help="Mod loader")
    p_b_verify.add_argument("--all", action="store_true", help="Verify all targets")
    p_b_verify.add_argument("--runtimes", help="Explicit path to runtimes.json")
    p_b_verify.add_argument("--cache-dir", help="Explicit Baritone cache directory")
    _add_common_flags(p_b_verify)
    p_b_verify.set_defaults(handler=_cmd_targets_baritone_verify, command_name="targets baritone verify")
