"""Prism Launcher instance discovery, JAR metadata/install/restore, and client lifecycle commands."""

from __future__ import annotations

import argparse
import fnmatch
import hashlib
import inspect
import ipaddress
import json
import math
import os
import re
import shutil
import socket
import subprocess
import sys
import threading
import time
import uuid
import zipfile
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

from .config import (
    CmaPaths,
    assert_no_reparse_components,
    assert_path_within,
    atomic_write_text,
    ensure_shadow_workspace_for_write,
    is_windows,
    read_bridge_toml,
    resolve_instance_runtime_root,
    resolve_paths,
    resolve_prism_root,
    resolve_shadow_root,
)
from .contract import (
    BridgeError,
    CmaError,
    EXIT_OK,
    SafetyError,
    UsageError,
    emit_success,
)
from .process import (
    START_TIME_TOLERANCE_SECONDS,
    close_main_window,
    comparable_directory,
    format_iso_utc,
    get_game_image_pattern,
    get_live_pid_info,
    image_base_name,
    is_same_process_alive,
    list_candidate_processes,
    matches_game_dir,
    parse_utc_timestamp,
    probe_session_lock,
    resolve_game_process,
    spawn_detached,
    wait_for_process_exit,
)

LOADER_UID_MAP: dict[str, str] = {
    "net.minecraftforge": "forge",
    "net.neoforged": "neoforge",
    "net.fabricmc.fabric-loader": "fabric",
    "org.quiltmc.quilt-loader": "quilt",
}

_GAME_ROOT_MARKERS: tuple[tuple[str, int], ...] = (
    ("mods", 100),
    ("config", 50),
    ("options.txt", 30),
    ("logs", 20),
    ("saves", 10),
    ("resourcepacks", 5),
    ("shaderpacks", 5),
)

_CMA_JAR_RE = re.compile(r"(?i)^CodexMinecraftAugment-.*\.jar(?:\.disabled)?$")
_MOD_JAR_RE = re.compile(r"(?i)\.jar(?:\.disabled)?$")
_SLIM_JAR_RE = re.compile(r"(?i)-slim\.jar$")
_OFFLINE_NAME_RE = re.compile(r"^[A-Za-z0-9_]{3,16}$")
_JAR_PREFIX_RE = re.compile(r"^(.+?)[-_.+ ]v?\d")
_DOTTED_VERSION_RE = re.compile(r"^\d+(?:\.\d+)*$")
_MAVEN_INTERVAL_RE = re.compile(
    r"([\[\(])\s*([^,\]\)]*?)\s*(?:(,)\s*([^\]\)]*?))?\s*([\]\)])"
)
_SEMVER_TOKEN_RE = re.compile(r"^(>=|<=|>|<|=|\^|~)?\s*(.+)$")
_SEMVER_WILDCARD_RE = re.compile(r"^(\d+(?:\.\d+)*)\.[xX*]$")
_IDENTITY_MISMATCH_RE = re.compile(
    r"(?i)changed client session|changed before|refusing to dispatch|process_identity_mismatch|session_identity_mismatch"
)
_HEX64_RE = re.compile(r"^[0-9a-f]{64}$")

_ALLOWED_IPV4_NETWORKS = (
    ipaddress.IPv4Network("127.0.0.0/8"),
    ipaddress.IPv4Network("10.0.0.0/8"),
    ipaddress.IPv4Network("172.16.0.0/12"),
    ipaddress.IPv4Network("192.168.0.0/16"),
)
_ALLOWED_IPV6_NETWORKS = (
    ipaddress.IPv6Network("::1/128"),
    ipaddress.IPv6Network("fc00::/7"),
)

_CREATE_WORLD_GAME_MODES = frozenset({"survival", "creative", "adventure", "spectator"})
_CREATE_WORLD_TYPES = frozenset({"default", "flat", "large_biomes", "amplified", "debug"})

_WORLD_DEFAULT_RULES: tuple[tuple[str, ...], ...] = (
    ("difficulty peaceful",),
    ("gamerule advance_time false", "gamerule doDaylightCycle false"),
    ("gamerule advance_weather false", "gamerule doWeatherCycle false"),
    ("time set noon", "time set 6000"),
    ("weather clear",),
)
_WORLD_OPTIONAL_RULES: tuple[str, ...] = ("time pause",)


class InstanceRecord(dict):
    """JSON-serializable instance dict that also exposes camelCase and snake_case attributes."""

    _PATH_ATTRS = {"game_root": "gameRoot", "instance_path": "instancePath", "runtime_root": "runtimeRoot"}
    _KEY_ALIASES = {
        "folderId": "instanceId",
        "folder": "instanceId",
        "id": "instanceId",
        "displayName": "name",
        "instance_id": "instanceId",
        "minecraft_version": "minecraftVersion",
        "loader_uid": "loaderUid",
        "loader_version": "loaderVersion",
        "process_id": "pid",
        "process_match": "processMatch",
        "process_start_time_utc": "processStartTimeUtc",
        "stale_registry_pid": "staleRegistryPid",
        "stale_registry_reason": "staleRegistryReason",
        "cma_runtime": "cmaRuntime",
        "cma_jars": "cmaJars",
    }

    def get(self, key: Any, default: Any = None) -> Any:
        if key in self:
            return self[key]
        mapped = self._KEY_ALIASES.get(key)
        if mapped is not None and mapped in self:
            return self[mapped]
        return default

    def __getattr__(self, key: str) -> Any:
        if key in self._PATH_ATTRS:
            return Path(self[self._PATH_ATTRS[key]])
        if key in self:
            return self[key]
        mapped = self._KEY_ALIASES.get(key)
        if mapped is not None and mapped in self:
            return self[mapped]
        raise AttributeError(f"InstanceRecord has no attribute '{key}'")


# --- Low-level file & config helpers ---


def _read_key_value_file(path: Path) -> dict[str, str]:
    values: dict[str, str] = {}
    if not path.is_file():
        return values
    try:
        lines = path.read_text(encoding="utf-8", errors="replace").splitlines()
    except OSError:
        return values
    for line in lines:
        trimmed = line.strip()
        if not trimmed or trimmed.startswith(("[", "#", ";")):
            continue
        sep = line.find("=")
        if sep <= 0:
            continue
        key = line[:sep].strip()
        val = line[sep + 1 :].strip()
        values[key] = val
    return values


def _sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with open(path, "rb") as handle:
        while True:
            chunk = handle.read(65536)
            if not chunk:
                break
            digest.update(chunk)
    return digest.hexdigest().lower()


def _normalize_loader_name(loader: str | None) -> str:
    if not loader:
        return ""
    val = loader.strip().lower()
    if val in LOADER_UID_MAP:
        return LOADER_UID_MAP[val]
    if val in {"forge", "neoforge", "fabric", "quilt"}:
        return val
    return ""


# --- Prism Launcher discovery ---


def get_instances_dir(prism_root: Path) -> Path:
    """Read `<prism_root>/prismlauncher.cfg` and return the resolved instances directory."""
    cfg_path = prism_root / "prismlauncher.cfg"
    if not cfg_path.is_file():
        raise UsageError(
            f"Prism root does not contain prismlauncher.cfg: {prism_root}",
            code="prism_root_invalid",
        )
    cfg = _read_key_value_file(cfg_path)
    configured = cfg.get("InstanceDir", "").strip() or "instances"
    candidate = Path(configured)
    if not candidate.is_absolute():
        candidate = prism_root / candidate
    resolved = Path(os.path.abspath(str(candidate)))
    if not resolved.is_dir():
        raise UsageError(
            f"Prism instances directory does not exist: {resolved}",
            code="prism_instances_missing",
        )
    return resolved


def _read_mmc_pack(instance_path: Path) -> tuple[str, str, str, str]:
    """Return (minecraft_version, loader_name, loader_uid, loader_version) from mmc-pack.json."""
    pack_path = instance_path / "mmc-pack.json"
    if not pack_path.is_file():
        return "", "", "", ""
    try:
        data = json.loads(pack_path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError):
        return "", "", "", ""
    components = data.get("components")
    if not isinstance(components, list):
        return "", "", "", ""
    mc_ver = ""
    loader_uid = ""
    loader_ver = ""
    for comp in components:
        if not isinstance(comp, dict):
            continue
        uid = str(comp.get("uid") or "").strip()
        ver = str(comp.get("version") or "").strip()
        if uid == "net.minecraft" and not mc_ver:
            mc_ver = ver
        elif uid in LOADER_UID_MAP and not loader_uid:
            loader_uid = uid
            loader_ver = ver
    return mc_ver, _normalize_loader_name(loader_uid), loader_uid, loader_ver


def _score_game_root(candidate: Path, shadow_workspace: Path | None) -> int:
    if not candidate.is_dir():
        return -1
    score = 1
    for marker, weight in _GAME_ROOT_MARKERS:
        if (candidate / marker).exists():
            score += weight
    rt_root = resolve_instance_runtime_root(candidate, shadow_workspace=shadow_workspace)
    if (rt_root / "runtime" / "bridge-instance.json").is_file():
        score += 1000
    return score


def resolve_game_root(instance_path: Path, shadow_workspace: Path | None = None) -> Path:
    """Choose `.minecraft` vs `minecraft` by marker scoring (matching scripts/prism-codex.ps1)."""
    candidates = [
        (instance_path / ".minecraft", 0),
        (instance_path / "minecraft", 1),
    ]
    ranked = sorted(
        (
            (Path(os.path.abspath(str(p))), pref, _score_game_root(p, shadow_workspace))
            for p, pref in candidates
        ),
        key=lambda item: (-item[2], item[1]),
    )
    if not ranked or ranked[0][2] < 0:
        return Path(os.path.abspath(str(instance_path / ".minecraft")))
    return ranked[0][0]


def read_cma_runtime_registry(
    game_root: Path, shadow_workspace: Path | None = None
) -> dict[str, Any] | None:
    """Read `<runtimeRoot>/runtime/bridge-instance.json` if present."""
    rt_root = resolve_instance_runtime_root(game_root, shadow_workspace=shadow_workspace)
    reg_path = rt_root / "runtime" / "bridge-instance.json"
    if not reg_path.is_file():
        return None
    try:
        raw = json.loads(reg_path.read_text(encoding="utf-8"))
        if not isinstance(raw, dict):
            return {"path": str(reg_path), "processActive": False, "error": "Registry JSON is not an object"}
        ctrl = raw.get("control") if isinstance(raw.get("control"), dict) else {}
        return {
            "path": str(reg_path),
            "processActive": False,
            "processId": int(raw.get("processId") or 0),
            "processStartedAt": format_iso_utc(raw.get("processStartedAt")),
            "lifecyclePhase": str(raw.get("lifecyclePhase") or ""),
            "windowFocused": bool(raw.get("windowFocused", False)),
            "controlling": bool(ctrl.get("controlling", False)),
            "activeAction": str(ctrl.get("activeAction") or ""),
            "screen": str(raw.get("screen") or ""),
            "playerPresent": bool(raw.get("playerPresent", False)),
            "bridge": raw.get("bridge"),
            "updatedAt": format_iso_utc(raw.get("updatedAt")),
        }
    except (OSError, ValueError, TypeError) as exc:
        return {"path": str(reg_path), "processActive": False, "error": str(exc)}


def _list_installed_cma_jars(game_root: Path) -> list[str]:
    mods_dir = game_root / "mods"
    if not mods_dir.is_dir():
        return []
    try:
        return sorted(
            entry.name
            for entry in os.scandir(mods_dir)
            if entry.is_file() and _CMA_JAR_RE.match(entry.name)
        )
    except OSError:
        return []


def _build_instance_record(
    subdir: Path,
    *,
    shadow_workspace: Path | None,
    processes: list[Any] | None,
    include_processes: bool,
) -> InstanceRecord | None:
    cfg = _read_key_value_file(subdir / "instance.cfg")
    if not cfg:
        return None
    display_name = cfg.get("name", "").strip() or subdir.name
    game_root = resolve_game_root(subdir, shadow_workspace=shadow_workspace)
    mc_ver, loader, loader_uid, loader_ver = _read_mmc_pack(subdir)
    rt_root = resolve_instance_runtime_root(game_root, shadow_workspace=shadow_workspace)
    runtime_reg = read_cma_runtime_registry(game_root, shadow_workspace=shadow_workspace)

    if include_processes:
        reg_pid = 0
        reg_started = ""
        reg_updated = ""
        if runtime_reg is not None and "processId" in runtime_reg:
            reg_pid = int(runtime_reg.get("processId") or 0)
            reg_started = str(runtime_reg.get("processStartedAt") or "")
            reg_updated = str(runtime_reg.get("updatedAt") or "")

        game = resolve_game_process(
            game_root,
            processes=processes or [],
            registry_pid=reg_pid,
            registry_started_at=reg_started,
            registry_updated_at=reg_updated,
        )
        if runtime_reg is not None and "processId" in runtime_reg:
            runtime_reg["processActive"] = bool(game.running and game.pid == reg_pid)
            runtime_reg["staleProcessId"] = game.stale_registry_pid
            runtime_reg["staleReason"] = game.stale_reason
        running_flag = game.running
        pid_val = game.pid
        match_method = game.method
        start_time_str = format_iso_utc(game.start_time_utc)
        stale_pid = game.stale_registry_pid
        stale_reason = game.stale_reason
    else:
        running_flag = False
        pid_val = 0
        match_method = "skipped"
        start_time_str = ""
        stale_pid = 0
        stale_reason = ""

    toml_path = game_root / "config" / "cma" / "cma-client.toml"
    try:
        bridge_cfg = read_bridge_toml(toml_path)
    except (OSError, UnicodeDecodeError, ValueError, CmaError) as exc:
        bridge_cfg = {
            "configured": toml_path.exists(),
            "enabled": False,
            "port": 0,
            "autoArmOnStart": False,
            "allowMultiplayerControl": False,
            "suppressMouseGrab": False,
            "allowBackgroundControl": False,
            "error": str(exc),
        }
    return InstanceRecord(
        {
            "instanceId": subdir.name,
            "name": display_name,
            "instancePath": str(subdir),
            "gameRoot": str(game_root),
            "minecraftVersion": mc_ver,
            "loader": loader,
            "loaderUid": loader_uid,
            "loaderVersion": loader_ver,
            "running": running_flag,
            "pid": pid_val,
            "processId": pid_val,
            "processMatch": match_method,
            "processStartTimeUtc": start_time_str,
            "staleRegistryPid": stale_pid,
            "staleRegistryReason": stale_reason,
            "runtimeRoot": str(rt_root),
            "cmaRuntime": runtime_reg,
            "bridge": bridge_cfg,
            "cmaJars": _list_installed_cma_jars(game_root),
        }
    )


def list_instances(
    prism_root: CmaPaths | Path | str | None = None,
    shadow_workspace: Path | str | None = None,
    *,
    strict_process_check: bool = False,
    include_processes: bool = True,
) -> list[InstanceRecord]:
    """Discover all Prism Launcher instances with live process and bridge config status."""
    if isinstance(prism_root, CmaPaths):
        if shadow_workspace is None:
            shadow_workspace = prism_root.shadow_workspace
        prism_root = prism_root.prism_root
    proot = resolve_prism_root(prism_root)
    sws = Path(shadow_workspace) if shadow_workspace is not None else None
    instances_dir = get_instances_dir(proot)
    processes = list_candidate_processes(strict=strict_process_check) if include_processes else []

    records: list[InstanceRecord] = []
    for subdir in sorted((p for p in instances_dir.iterdir() if p.is_dir()), key=lambda p: p.name.lower()):
        rec = _build_instance_record(
            subdir,
            shadow_workspace=sws,
            processes=processes,
            include_processes=include_processes,
        )
        if rec is not None:
            records.append(rec)
    return records


def resolve_instance(
    instance_ref: str,
    prism_root: CmaPaths | Path | str | None = None,
    shadow_workspace: Path | str | None = None,
    *,
    strict_process_check: bool = False,
    include_processes: bool = True,
) -> InstanceRecord:
    """Resolve one Prism instance by exact folder ID first, then exact display name; fail closed."""
    selector = (instance_ref or "").strip()
    if not selector:
        raise UsageError("Instance identifier (--id) must not be empty.", code="missing_instance_id")

    # Fast single-directory path when caller only needs metadata/gameRoot (e.g. resolve_bridge on every RPC).
    if not include_processes and "/" not in selector and "\\" not in selector and selector not in {".", ".."}:
        eff_prism = prism_root
        eff_sws = shadow_workspace
        if isinstance(eff_prism, CmaPaths):
            if eff_sws is None:
                eff_sws = eff_prism.shadow_workspace
            eff_prism = eff_prism.prism_root
        proot = resolve_prism_root(eff_prism)
        sws = Path(eff_sws) if eff_sws is not None else None
        instances_dir = get_instances_dir(proot)
        exact_dir = instances_dir / selector
        if exact_dir.is_dir() and (exact_dir / "instance.cfg").is_file():
            # Verify exact folder name match before taking fast path.
            exact_hits = [p for p in instances_dir.iterdir() if p.is_dir() and p.name == selector]
            if len(exact_hits) == 1:
                rec = _build_instance_record(
                    exact_hits[0],
                    shadow_workspace=sws,
                    processes=None,
                    include_processes=False,
                )
                if rec is not None:
                    return rec

    instances = list_instances(
        prism_root=prism_root,
        shadow_workspace=shadow_workspace,
        strict_process_check=strict_process_check,
        include_processes=include_processes,
    )
    sel_low = selector.lower()

    exact_id_matches = [inst for inst in instances if inst["instanceId"] == selector]
    if len(exact_id_matches) == 1:
        return exact_id_matches[0]

    id_matches = [inst for inst in instances if inst["instanceId"].lower() == sel_low]
    if len(id_matches) == 1:
        return id_matches[0]
    if len(id_matches) > 1:
        ids = ", ".join(inst["instanceId"] for inst in id_matches)
        raise UsageError(
            f"Instance folder ID '{selector}' matches multiple case-differing folders: {ids}",
            code="ambiguous_instance",
        )

    name_matches = [inst for inst in instances if inst["name"].lower() == sel_low]
    if len(name_matches) == 1:
        return name_matches[0]
    if len(name_matches) > 1:
        ids = ", ".join(inst["instanceId"] for inst in name_matches)
        raise UsageError(
            f"Display name '{selector}' is ambiguous. Use one of these folder IDs: {ids}",
            code="ambiguous_instance",
        )

    near = [
        inst
        for inst in instances
        if sel_low in inst["name"].lower() or sel_low in inst["instanceId"].lower()
    ]
    hint = ""
    if near:
        listed = ", ".join(f"'{i['name']}' (id '{i['instanceId']}')" for i in near)
        hint = f" Close matches: {listed}."
    raise UsageError(
        f"No Prism instance has the exact ID or display name '{selector}'.{hint} Run `cma instance list` first.",
        code="instance_not_found",
    )


# --- JAR metadata & Minecraft version range matching ---


def jar_mod_prefix(file_name: str) -> str:
    """Extract the mod-name prefix of a JAR file name before the first version segment."""
    base = re.sub(r"(?i)\.disabled$", "", file_name)
    base = re.sub(r"(?i)\.jar$", "", base)
    match = _JAR_PREFIX_RE.match(base)
    return match.group(1) if match else base


def read_jar_metadata(jar_path: str | Path) -> dict[str, Any]:
    """Read Forge/NeoForge/Fabric/Quilt mod metadata directly from a JAR via stdlib zipfile."""
    result: dict[str, Any] = {
        "readable": False,
        "loaders": [],
        "loader": "",
        "modId": "",
        "minecraftRange": "",
        "rangeStyle": "",
        "dependencies": [],
    }
    path = Path(jar_path)
    if not path.is_file():
        return result

    loaders: list[str] = []
    dependencies: list[str] = []
    try:
        with zipfile.ZipFile(path, "r") as zf:
            names = set(zf.namelist())

            def _read_entry(entry_name: str) -> str | None:
                if entry_name not in names:
                    return None
                return zf.read(entry_name).decode("utf-8", errors="replace")

            for toml_name in ("META-INF/neoforge.mods.toml", "META-INF/mods.toml"):
                toml_text = _read_entry(toml_name)
                if toml_text is None:
                    continue
                in_mods = False
                mods_done = False
                in_dep = False
                dep_id = ""
                dep_range = ""
                dep_ids: list[str] = []

                def _close_dep() -> None:
                    if in_dep and dep_id:
                        dep_ids.append(dep_id)
                        if dep_id == "minecraft" and not result["minecraftRange"]:
                            result["minecraftRange"] = dep_range
                            result["rangeStyle"] = "maven"

                for raw_line in toml_text.splitlines():
                    trimmed = raw_line.strip()
                    if re.match(r"^\[\[\s*mods\s*\]\]", trimmed):
                        _close_dep()
                        in_dep = False
                        if not mods_done:
                            in_mods = True
                        continue
                    if re.match(r"^\[\[\s*dependencies\.", trimmed):
                        _close_dep()
                        in_dep = True
                        dep_id = ""
                        dep_range = ""
                        in_mods = False
                        continue
                    if re.match(r"^\[\[?", trimmed):
                        _close_dep()
                        in_dep = False
                        if in_mods:
                            mods_done = True
                            in_mods = False
                        continue
                    if in_mods and not result["modId"]:
                        m = re.match(r'^modId\s*=\s*["\']([^"\']+)["\']', trimmed)
                        if m:
                            result["modId"] = m.group(1)
                            mods_done = True
                            continue
                    if in_dep:
                        m = re.match(r'^modId\s*=\s*["\']([^"\']+)["\']', trimmed)
                        if m:
                            dep_id = m.group(1)
                            continue
                        m = re.match(r'^versionRange\s*=\s*["\']([^"\']*)["\']', trimmed)
                        if m:
                            dep_range = m.group(1)
                            continue
                _close_dep()

                is_neo = (toml_name == "META-INF/neoforge.mods.toml") or (
                    "neoforge" in dep_ids and "forge" not in dep_ids
                )
                if not is_neo and result["modId"] == "cma":
                    if "cma.neoforge.mixins.json" in names:
                        is_neo = True
                    else:
                        mf_txt = _read_entry("META-INF/MANIFEST.MF")
                        if mf_txt and re.search(r"(?im)^CMA-Loader\s*:\s*neoforge\s*$", mf_txt):
                            is_neo = True
                        else:
                            for bp_name in ("cma-baritone.properties", "META-INF/cma-baritone.properties"):
                                bp_txt = _read_entry(bp_name)
                                if bp_txt and re.search(r"(?m)^\s*loader\s*=\s*neoforge\s*$", bp_txt):
                                    is_neo = True
                                    break
                loaders.append("neoforge" if is_neo else "forge")
                dependencies.extend(dep_ids)

            fabric_text = _read_entry("fabric.mod.json")
            if fabric_text is not None:
                loaders.append("fabric")
                fjson = json.loads(fabric_text)
                if isinstance(fjson, dict):
                    if not result["modId"] and fjson.get("id"):
                        result["modId"] = str(fjson["id"])
                    depends = fjson.get("depends")
                    if isinstance(depends, dict):
                        dependencies.extend(str(k) for k in depends.keys())
                        mc_dep = depends.get("minecraft")
                        if mc_dep is not None and not result["minecraftRange"]:
                            if isinstance(mc_dep, list):
                                result["minecraftRange"] = " || ".join(str(x) for x in mc_dep)
                            else:
                                result["minecraftRange"] = str(mc_dep)
                            result["rangeStyle"] = "semver"

            quilt_text = _read_entry("quilt.mod.json")
            if quilt_text is not None:
                loaders.append("quilt")
                qjson = json.loads(quilt_text)
                if isinstance(qjson, dict):
                    qloader = qjson.get("quilt_loader")
                    if isinstance(qloader, dict) and not result["modId"] and qloader.get("id"):
                        result["modId"] = str(qloader["id"])
    except (OSError, zipfile.BadZipFile, json.JSONDecodeError):
        result["readable"] = False
        return result

    unique_loaders = list(dict.fromkeys(loaders))
    unique_deps = list(dict.fromkeys(dependencies))
    result["loaders"] = unique_loaders
    result["loader"] = unique_loaders[0] if unique_loaders else ""
    result["dependencies"] = unique_deps
    result["readable"] = len(unique_loaders) > 0
    return result


def _version_parts(version: str) -> list[int] | None:
    text = (version or "").strip()
    if not text or not _DOTTED_VERSION_RE.match(text):
        return None
    return [int(p) for p in text.split(".")]


def _compare_version_parts(left: list[int], right: list[int]) -> int:
    length = max(len(left), len(right))
    for i in range(length):
        a = left[i] if i < len(left) else 0
        b = right[i] if i < len(right) else 0
        if a != b:
            return -1 if a < b else 1
    return 0


def version_in_range(version: str, version_range: str, style: str = "") -> bool | None:
    """Evaluate whether dotted Minecraft `version` satisfies a Maven or SemVer `version_range`."""
    rng = (version_range or "").strip()
    if not rng or rng == "*":
        return True
    parts = _version_parts(version)
    if parts is None:
        return None
    effective_style = style or ("maven" if rng[0] in "[(" else "semver")

    if effective_style == "maven" and rng[0] in "[(":
        verdict = False
        matches = list(_MAVEN_INTERVAL_RE.finditer(rng))
        if not matches:
            return None
        for match in matches:
            open_br, low, comma, high, close_br = match.groups()
            if comma is None:
                exact = _version_parts(low)
                if exact is None:
                    return None
                if _compare_version_parts(parts, exact) == 0:
                    verdict = True
                continue
            ok = True
            if low:
                bound = _version_parts(low)
                if bound is None:
                    return None
                cmp_v = _compare_version_parts(parts, bound)
                if cmp_v < 0 or (cmp_v == 0 and open_br == "("):
                    ok = False
            if ok and high:
                bound = _version_parts(high)
                if bound is None:
                    return None
                cmp_v = _compare_version_parts(parts, bound)
                if cmp_v > 0 or (cmp_v == 0 and close_br == ")"):
                    ok = False
            if ok:
                verdict = True
        return verdict

    if effective_style == "maven":
        bound = _version_parts(rng)
        if bound is None:
            return None
        return _compare_version_parts(parts, bound) >= 0

    # Fabric SemVer range (`||`-separated alternatives, space-separated AND clauses).
    for alt in rng.split("||"):
        tokens = [t for t in alt.strip().split() if t]
        all_hold = True
        for tok in tokens:
            if tok == "*":
                continue
            m = _SEMVER_TOKEN_RE.match(tok)
            if not m:
                return None
            op, text = m.group(1) or "", m.group(2)
            wm = _SEMVER_WILDCARD_RE.match(text)
            if wm:
                prefix = _version_parts(wm.group(1))
                if prefix is None:
                    return None
                head = parts[: len(prefix)]
                if len(head) < len(prefix):
                    head = head + [0] * (len(prefix) - len(head))
                if _compare_version_parts(head, prefix) != 0:
                    all_hold = False
                continue
            bound = _version_parts(text)
            if bound is None:
                return None
            cmp_v = _compare_version_parts(parts, bound)
            if op == ">=":
                holds = cmp_v >= 0
            elif op == "<=":
                holds = cmp_v <= 0
            elif op == ">":
                holds = cmp_v > 0
            elif op == "<":
                holds = cmp_v < 0
            elif op == "~":
                upper = bound[: min(2, len(bound))]
                upper[-1] += 1
                if len(bound) == 1:
                    upper = [bound[0] + 1]
                holds = cmp_v >= 0 and _compare_version_parts(parts, upper) < 0
            elif op == "^":
                holds = cmp_v >= 0 and _compare_version_parts(parts, [bound[0] + 1]) < 0
            else:
                holds = cmp_v == 0
            if not holds:
                all_hold = False
        if all_hold:
            return True
    return False


def check_jar_fits_instance(
    metadata: dict[str, Any], mc_version: str, loader: str
) -> tuple[bool, str, list[str]]:
    """Return `(fits, reason, checked_fields)` comparing JAR metadata against instance target."""
    checked: list[str] = []
    target_loader = _normalize_loader_name(loader)
    if metadata.get("readable") and metadata.get("loaders") and target_loader:
        accepted = {target_loader}
        if target_loader == "quilt":
            accepted.add("fabric")
        checked.append("loader")
        if not any(ld in accepted for ld in metadata["loaders"]):
            jar_loaders = "/".join(metadata["loaders"])
            return False, f"the jar is a {jar_loaders} build but the instance uses {target_loader}", checked

    mc_range = str(metadata.get("minecraftRange") or "")
    if metadata.get("readable") and mc_range and mc_version:
        verdict = version_in_range(mc_version, mc_range, str(metadata.get("rangeStyle") or ""))
        if verdict is not None:
            checked.append("minecraft")
            if not verdict:
                return (
                    False,
                    f"the jar declares Minecraft '{mc_range}' but the instance runs {mc_version}",
                    checked,
                )
    return True, "", checked


# --- Prism Launcher executable & log fast-fail ---


_FLATPAK_PRISM_APP_ID = "org.prismlauncher.PrismLauncher"


def resolve_prism_executable(explicit: str | Path | None = None) -> Path:
    """Locate the Prism Launcher executable on Windows, macOS, or Linux."""
    if explicit:
        candidate = Path(explicit).expanduser().resolve()
        if not candidate.is_file():
            raise UsageError(f"Prism Launcher executable not found: {candidate}", code="prism_exe_missing")
        return candidate

    candidates: list[Path] = []
    if is_windows():
        local_app = os.environ.get("LOCALAPPDATA")
        prog_files = os.environ.get("ProgramFiles")
        prog_x86 = os.environ.get("ProgramFiles(x86)")
        if local_app:
            candidates.append(Path(local_app) / "Programs" / "PrismLauncher" / "prismlauncher.exe")
        if prog_files:
            candidates.append(Path(prog_files) / "PrismLauncher" / "prismlauncher.exe")
        if prog_x86:
            candidates.append(Path(prog_x86) / "PrismLauncher" / "prismlauncher.exe")
        on_path = shutil.which("prismlauncher") or shutil.which("prismlauncher.exe")
        if on_path:
            candidates.append(Path(on_path))
    elif sys.platform == "darwin":
        candidates.extend(
            [
                Path("/Applications/Prism Launcher.app/Contents/MacOS/prismlauncher"),
                Path.home() / "Applications" / "Prism Launcher.app" / "Contents" / "MacOS" / "prismlauncher",
            ]
        )
        on_path = shutil.which("prismlauncher")
        if on_path:
            candidates.append(Path(on_path))
    else:
        on_path = shutil.which("prismlauncher")
        if on_path:
            candidates.append(Path(on_path))
        candidates.extend([Path("/usr/bin/prismlauncher"), Path("/usr/local/bin/prismlauncher")])

    for cand in candidates:
        if cand.is_file():
            return Path(os.path.abspath(str(cand)))
    raise UsageError(
        "Unable to locate Prism Launcher executable. Pass --prism-launcher explicitly.",
        code="prism_exe_missing",
    )


def _resolve_flatpak_prism_command() -> list[str] | None:
    """Return `[flatpak, 'run', 'org.prismlauncher.PrismLauncher']` on Linux when installed."""
    if is_windows() or sys.platform == "darwin":
        return None
    flatpak_bin = shutil.which("flatpak")
    if not flatpak_bin:
        return None
    try:
        res = subprocess.run(
            [flatpak_bin, "info", _FLATPAK_PRISM_APP_ID],
            stdin=subprocess.DEVNULL,
            capture_output=True,
            text=True,
            timeout=5,
            check=False,
        )
    except (OSError, subprocess.SubprocessError):
        return None
    if res.returncode != 0:
        return None
    return [flatpak_bin, "run", _FLATPAK_PRISM_APP_ID]


def resolve_prism_launch_command(explicit: str | Path | None = None) -> list[str]:
    """Resolve the Prism Launcher command prefix (native executable or Linux Flatpak argv)."""
    try:
        return [str(resolve_prism_executable(explicit))]
    except UsageError as exc:
        if not explicit and exc.error_code == "prism_exe_missing":
            flatpak_cmd = _resolve_flatpak_prism_command()
            if flatpak_cmd is not None:
                return flatpak_cmd
        raise


def prism_log_path(prism_root: Path) -> Path:
    return prism_root / "logs" / "PrismLauncher-0.log"


def get_prism_log_offset(log_file: Path) -> int:
    try:
        return log_file.stat().st_size if log_file.is_file() else 0
    except OSError:
        return 0


def read_prism_log_since(log_file: Path, offset: int = 0) -> str:
    if not log_file.is_file():
        return ""
    try:
        with open(log_file, "rb") as handle:
            handle.seek(0, os.SEEK_END)
            size = handle.tell()
            start = 0 if offset > size else max(0, offset)
            handle.seek(start, os.SEEK_SET)
            return handle.read().decode("utf-8", errors="replace")
    except OSError:
        return ""


def find_prism_launch_failure(text: str, instance_names: list[str]) -> dict[str, str] | None:
    """Return the first Prism launch-blocking error for `instance_names` in `text`, or None."""
    if not text or not text.strip():
        return None
    escaped = [re.escape(n) for n in instance_names if n and n.strip()]
    if not escaped:
        return None
    inst_pat = '"(?:' + "|".join(escaped) + ')"'
    patterns = [
        re.compile(
            inst_pat + r'\s*\|\s*Component list update/resolve task failed\.\s*Reason:\s*"?(?P<reason>.+)$',
            re.IGNORECASE,
        ),
        re.compile(
            inst_pat + r".*?(?P<reason>(?:Launch|Instance launch) (?:failed|aborted).*)$",
            re.IGNORECASE,
        ),
    ]
    for line in text.splitlines():
        for pat in patterns:
            m = pat.search(line)
            if m:
                reason = m.group("reason").strip().rstrip('"').replace("\\n", " ")
                reason = re.sub(r"\s*\(unknown:0\)\s*$", "", reason).strip().rstrip('"')
                return {"reason": reason, "line": line.strip()}
    return None


# --- Server address safety validation (for `cma instance join`) ---


def validate_private_server_address(address: str) -> tuple[str, int | None]:
    """Allow ONLY localhost, loopback (127/8, ::1), RFC 1918, or RFC 4193 ULA (fc00::/7); rejects link-local and zone IDs."""
    raw = (address or "").strip()
    if not raw:
        raise UsageError("Server address (--address) must not be empty.", code="invalid_address")
    if any(ch.isspace() for ch in raw):
        raise UsageError(f"Server address must not contain whitespace: '{raw}'", code="invalid_address")

    host = raw
    port: int | None = None
    if raw.startswith("["):
        end_bracket = raw.find("]")
        if end_bracket < 0:
            raise UsageError(f"Malformed IPv6 server address: '{raw}'", code="invalid_address")
        host = raw[1:end_bracket]
        remainder = raw[end_bracket + 1 :]
        if remainder:
            if not remainder.startswith(":"):
                raise UsageError(f"Malformed IPv6 host:port address: '{raw}'", code="invalid_address")
            port_str = remainder[1:]
            if not (port_str.isascii() and port_str.isdigit()):
                raise UsageError(f"Invalid server port in '{raw}'", code="invalid_address")
            port = int(port_str)
    elif raw.count(":") == 1:
        host_part, port_part = raw.rsplit(":", 1)
        if not (port_part.isascii() and port_part.isdigit()):
            raise UsageError(f"Invalid server port in '{raw}'", code="invalid_address")
        host = host_part
        port = int(port_part)

    if port is not None and not (1 <= port <= 65535):
        raise UsageError(f"Server port must be in 1..65535, got {port}", code="invalid_address")

    if host.lower() == "localhost":
        return host, port

    if "%" in host:
        raise SafetyError(
            f"Refusing scoped IPv6 zone identifier in server address '{raw}'.",
            code="non_private_server_address",
        )

    try:
        ip = ipaddress.ip_address(host)
    except ValueError as exc:
        raise SafetyError(
            f"Refusing non-IP or public server address '{raw}'. Only localhost, loopback, or private RFC1918/local IP addresses are allowed.",
            code="non_private_server_address",
        ) from exc

    if isinstance(ip, ipaddress.IPv6Address) and ip.ipv4_mapped is not None:
        ip = ip.ipv4_mapped

    if isinstance(ip, ipaddress.IPv4Address):
        allowed = any(ip in net for net in _ALLOWED_IPV4_NETWORKS)
    else:
        allowed = any(ip in net for net in _ALLOWED_IPV6_NETWORKS)

    if not allowed:
        raise SafetyError(
            f"Refusing non-private server address '{raw}'. Only localhost, loopback (127.0.0.0/8, ::1), RFC1918 (10/8, 172.16/12, 192.168/16), or IPv6 ULA (fc00::/7) addresses are allowed.",
            code="non_private_server_address",
        )
    return host, port


# --- Lazy bridge integration helper (avoids circular imports with cma_cli/bridge.py) ---


def _open_bridge_client(
    instance_id: str,
    *,
    prism_root: Path,
    shadow_workspace: Path | None = None,
    expected_pid: int | None = None,
    expected_start_time: str | None = None,
    socket_timeout: float | None = None,
    base_url: str | None = None,
    token_file: Path | None = None,
) -> tuple[Any, Any]:
    """Lazily import `bridge`, resolve the live bridge connection, and build a `BridgeClient`."""
    from . import bridge

    resolve_fn = bridge.resolve_bridge
    sig = inspect.signature(resolve_fn)
    kwargs: dict[str, Any] = {}
    if base_url and token_file is not None and "base_url" in sig.parameters and "token_file" in sig.parameters:
        kwargs["base_url"] = base_url
        kwargs["token_file"] = token_file
    else:
        if "instance_id" in sig.parameters:
            kwargs["instance_id"] = instance_id
        elif "instance" in sig.parameters:
            kwargs["instance"] = instance_id
        if "prism_root" in sig.parameters:
            kwargs["prism_root"] = prism_root
        if "shadow_workspace" in sig.parameters and shadow_workspace is not None:
            kwargs["shadow_workspace"] = shadow_workspace
    if expected_pid is not None and expected_pid > 0 and "expected_pid" in sig.parameters:
        kwargs["expected_pid"] = expected_pid
    if expected_start_time and "expected_start_time" in sig.parameters:
        kwargs["expected_start_time"] = expected_start_time

    conn = resolve_fn(**kwargs)

    client_cls = bridge.BridgeClient
    client_sig = inspect.signature(client_cls.__init__)
    params = [p for p in client_sig.parameters.values() if p.name != "self"]
    client_kwargs: dict[str, Any] = {}
    if socket_timeout is not None and "socket_timeout" in client_sig.parameters:
        client_kwargs["socket_timeout"] = float(socket_timeout)
    if len(params) == 1 or (params and params[0].name in {"conn", "connection"}):
        client = client_cls(conn, **client_kwargs)
    else:
        client = client_cls(conn.base_url, conn.token, **client_kwargs)
    return conn, client


def _probe_instance_bridge(
    inst: InstanceRecord,
    *,
    prism_root: Path,
    shadow_workspace: Path | None,
    socket_timeout: float,
    allow_full_resolve: bool = True,
) -> tuple[Any, Any, dict[str, Any]] | None:
    """Probe live bridge /v1/status with a short socket timeout without spawning WMI on every tick."""
    game_root = Path(inst["gameRoot"])
    reg = read_cma_runtime_registry(game_root, shadow_workspace=shadow_workspace)
    tok_path = game_root / "config" / "cma" / "bridge-token.txt"
    if reg is not None and "processId" in reg and tok_path.is_file():
        reg_pid = int(reg.get("processId") or 0)
        bridge_block = reg.get("bridge") if isinstance(reg.get("bridge"), dict) else {}
        addr = str(bridge_block.get("address") or "").strip()
        if reg_pid > 0 and addr and get_live_pid_info(reg_pid) is not None:
            base_url = addr if addr.startswith("http://") else f"http://{addr}"
            try:
                conn, client = _open_bridge_client(
                    inst["instanceId"],
                    prism_root=prism_root,
                    shadow_workspace=shadow_workspace,
                    socket_timeout=socket_timeout,
                    base_url=base_url,
                    token_file=tok_path,
                )
                st = client.status()
                if isinstance(st, dict) and st.get("running"):
                    return conn, client, st
            except Exception:
                return None
    if not allow_full_resolve:
        return None
    try:
        conn, client = _open_bridge_client(
            inst["instanceId"],
            prism_root=prism_root,
            shadow_workspace=shadow_workspace,
            socket_timeout=socket_timeout,
        )
        st = client.status()
        if isinstance(st, dict) and st.get("running"):
            return conn, client, st
    except Exception:
        return None
    return None


def _check_lifecycle_cancelled(cancel_event: threading.Event | None, step: str) -> None:
    if cancel_event is not None and cancel_event.is_set():
        raise BridgeError(
            f"Instance lifecycle step '{step}' was cancelled.",
            status_code=None,
            code="cancelled",
            details={"step": step},
        )


def _sleep_lifecycle(seconds: float, cancel_event: threading.Event | None, step: str) -> None:
    delay = max(0.0, float(seconds))
    if cancel_event is not None:
        if cancel_event.wait(timeout=delay) or cancel_event.is_set():
            raise BridgeError(
                f"Instance lifecycle step '{step}' was cancelled.",
                status_code=None,
                code="cancelled",
                details={"step": step},
            )
    elif delay > 0:
        time.sleep(delay)


def _wait_process_exit_cancellable(
    pid: int,
    start_utc: datetime | None,
    *,
    timeout_seconds: float,
    cancel_event: threading.Event | None,
    step: str,
) -> bool:
    if cancel_event is None:
        return wait_for_process_exit(pid, start_utc, timeout_seconds=timeout_seconds)
    deadline = time.monotonic() + max(0.0, float(timeout_seconds))
    while True:
        _check_lifecycle_cancelled(cancel_event, step)
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            return not is_same_process_alive(pid, start_utc)
        if wait_for_process_exit(pid, start_utc, timeout_seconds=min(0.1, remaining)):
            return True


def _call_bridge_action(
    client: Any,
    action: str,
    arguments: dict[str, Any],
    *,
    timeout_ticks: int = 1200,
    wall_timeout: int = 180,
    cancel_event: threading.Event | None = None,
    max_request_timeout: float | None = None,
) -> dict[str, Any]:
    _check_lifecycle_cancelled(cancel_event, f"action:{action}")
    kwargs: dict[str, Any] = {
        "timeout_ticks": timeout_ticks,
        "wall_timeout": wall_timeout,
    }
    try:
        sig = inspect.signature(client.call_action)
        has_varkw = any(p.kind == inspect.Parameter.VAR_KEYWORD for p in sig.parameters.values())
        params = sig.parameters
    except (TypeError, ValueError):
        has_varkw = True
        params = {}
    if cancel_event is not None and ("cancel_event" in params or has_varkw):
        kwargs["cancel_event"] = cancel_event
    if max_request_timeout is not None and ("max_request_timeout" in params or has_varkw):
        kwargs["max_request_timeout"] = float(max_request_timeout)
    res = client.call_action(action, arguments, **kwargs)
    return res if isinstance(res, dict) else {}


def _extract_action_status(result: dict[str, Any]) -> tuple[str, str, dict[str, Any]]:
    inner = result.get("result") if isinstance(result.get("result"), dict) else result
    status = str(inner.get("status") or "")
    message = str(inner.get("message") or "")
    data = inner.get("data") if isinstance(inner.get("data"), dict) else {}
    return status, message, data


_OBSERVE_TIMEOUT_MARKERS = (
    "readback did not complete within",
    "readback exceeded its",
)


def _is_observe_readback_timeout(exc_or_msg: BaseException | str) -> bool:
    msg = str(exc_or_msg).lower()
    return any(marker in msg for marker in _OBSERVE_TIMEOUT_MARKERS)


def _is_unsupported_arg_text(msg: str, arg_name: str) -> bool:
    low = (msg or "").lower()
    arg_low = (arg_name or "").lower()
    if not low or not arg_low or arg_low not in low:
        return False
    return any(
        phrase in low
        for phrase in ("unknown argument", "does not accept arguments", "unexpected field")
    )


def _is_unsupported_arg_error(exc: BaseException, arg_name: str) -> bool:
    if isinstance(exc, BridgeError) and exc.status_code not in (None, 400):
        return False
    return _is_unsupported_arg_text(str(exc), arg_name)


def _inspect_ready_state(
    client: Any,
    *,
    require_player_state: bool = False,
    bridge_status: Any = None,
    cancel_event: threading.Event | None = None,
) -> dict[str, Any]:
    """Read-only semantic fallback when GPU framebuffer readback is unavailable or skipped."""
    screen_class = ""
    player_present = False
    player_dimension = ""
    screen_ok = False
    state_ok = False
    errors: dict[str, str] = {}
    inspect_timeout_ticks = _clamp_timeout_ticks(200, bridge_status)

    try:
        _check_lifecycle_cancelled(cancel_event, "inspect_screen")
        scr_res = _call_bridge_action(
            client,
            "screen.inspect",
            {},
            timeout_ticks=inspect_timeout_ticks,
            wall_timeout=30,
            cancel_event=cancel_event,
        )
        scr_status, scr_msg, scr_data = _extract_action_status(scr_res)
        if scr_status == "SUCCEEDED" and isinstance(scr_data, dict):
            screen_ok = True
            nested = scr_data.get("screen") if isinstance(scr_data.get("screen"), dict) else {}
            raw_cls = (
                nested.get("className")
                or nested.get("class")
                or scr_data.get("className")
                or scr_data.get("class")
                or ""
            )
            if isinstance(raw_cls, str) and raw_cls and raw_cls != "none":
                screen_class = raw_cls
        else:
            errors["screen.inspect"] = scr_msg or scr_status or "invalid response"
    except BridgeError as exc:
        if exc.error_code == "cancelled":
            raise
        errors["screen.inspect"] = str(exc)

    state_data: dict[str, Any] = {}
    try:
        _check_lifecycle_cancelled(cancel_event, "inspect_state.full")
        st_res = _call_bridge_action(
            client,
            "state.full",
            {"compact": True},
            timeout_ticks=inspect_timeout_ticks,
            wall_timeout=30,
            cancel_event=cancel_event,
        )
        st_status, st_msg, data = _extract_action_status(st_res)
        if st_status == "SUCCEEDED" and isinstance(data, dict):
            state_ok = True
            state_data = data
        else:
            errors["state.full"] = st_msg or st_status or "invalid response"
    except BridgeError as exc:
        if exc.error_code == "cancelled":
            raise
        errors["state.full"] = str(exc)

    if require_player_state and not state_ok:
        raise BridgeError(
            "Semantic readiness check failed: state.full did not succeed, so player presence could not be verified.",
            code="observe_failed",
            details={"errors": errors},
        )
    if not screen_ok and not state_ok:
        raise BridgeError(
            "Semantic readiness check failed: neither screen.inspect nor state.full succeeded.",
            code="observe_failed",
            details={"errors": errors},
        )

    if state_data:
        player_obj = state_data.get("player") if isinstance(state_data.get("player"), dict) else {}
        if state_data.get("worldReady") is True or bool(player_obj.get("present")):
            player_present = True
        elif "worldReady" not in state_data and "present" not in player_obj and player_obj.get("dimension"):
            player_present = True
        if player_obj.get("dimension"):
            player_dimension = str(player_obj.get("dimension"))
        if not screen_class:
            raw_screen = state_data.get("screen")
            if isinstance(raw_screen, dict):
                raw_cls = raw_screen.get("className") or raw_screen.get("class") or ""
            elif isinstance(raw_screen, str):
                raw_cls = raw_screen
            else:
                raw_cls = ""
            if isinstance(raw_cls, str) and raw_cls and raw_cls != "none":
                screen_class = raw_cls

    return {
        "player": {
            "present": player_present,
            "dimension": player_dimension,
        },
        "screen": {
            "className": screen_class,
        },
    }


def _extract_observation(
    client: Any,
    reason: str,
    *,
    timeout_ticks: int = 600,
    retries: int = 1,
    bridge_status: Any = None,
    cancel_event: threading.Event | None = None,
) -> dict[str, Any]:
    timeout_ticks = _clamp_timeout_ticks(timeout_ticks, bridge_status)
    wall_timeout = int(math.ceil(max(45.0, timeout_ticks / 20.0 + 15.0)))
    use_timeout_arg = True
    last_message = ""
    attempts = max(1, retries + 1)

    for attempt in range(attempts):
        _check_lifecycle_cancelled(cancel_event, f"observe:{reason}")
        req_args: dict[str, Any] = {"reason": reason}
        if use_timeout_arg:
            req_args["timeoutTicks"] = timeout_ticks
        try:
            cap = _call_bridge_action(
                client,
                "observe.capture",
                req_args,
                timeout_ticks=timeout_ticks,
                wall_timeout=wall_timeout,
                cancel_event=cancel_event,
            )
        except BridgeError as exc:
            if exc.error_code == "cancelled":
                raise
            if use_timeout_arg and _is_unsupported_arg_error(exc, "timeoutTicks"):
                use_timeout_arg = False
                cap = _call_bridge_action(
                    client,
                    "observe.capture",
                    {"reason": reason},
                    timeout_ticks=timeout_ticks,
                    wall_timeout=wall_timeout,
                    cancel_event=cancel_event,
                )
            elif attempt + 1 < attempts and _is_observe_readback_timeout(exc):
                last_message = str(exc)
                _sleep_lifecycle(1.0, cancel_event, f"observe_retry:{reason}")
                continue
            else:
                raise
        status, message, _ = _extract_action_status(cap)
        if status != "SUCCEEDED" and use_timeout_arg and _is_unsupported_arg_text(message, "timeoutTicks"):
            use_timeout_arg = False
            cap = _call_bridge_action(
                client,
                "observe.capture",
                {"reason": reason},
                timeout_ticks=timeout_ticks,
                wall_timeout=wall_timeout,
                cancel_event=cancel_event,
            )
            status, message, _ = _extract_action_status(cap)
        if status == "SUCCEEDED":
            _check_lifecycle_cancelled(cancel_event, f"observe_latest:{reason}")
            latest = client.latest_observation()
            if isinstance(latest, dict) and isinstance(latest.get("observation"), dict):
                return latest["observation"]
            return latest if isinstance(latest, dict) else {}
        last_message = message or status
        if attempt + 1 < attempts and _is_observe_readback_timeout(last_message):
            _sleep_lifecycle(1.0, cancel_event, f"observe_retry:{reason}")
            continue
        raise BridgeError(f"Observation capture failed: {last_message}", code="observe_failed")

    raise BridgeError(f"Observation capture failed: {last_message}", code="observe_failed")


def _try_observe_ready(
    client: Any,
    reason: str,
    *,
    skip_observe: bool = False,
    require_player_state: bool = False,
    bridge_status: Any = None,
    cancel_event: threading.Event | None = None,
) -> tuple[dict[str, Any], str | None, bool]:
    """Capture an observation, or fall back to semantic state inspection on readback timeout or --no-observe."""
    if skip_observe:
        return (
            _inspect_ready_state(
                client,
                require_player_state=require_player_state,
                bridge_status=bridge_status,
                cancel_event=cancel_event,
            ),
            None,
            False,
        )
    try:
        obs = _extract_observation(
            client, reason, bridge_status=bridge_status, cancel_event=cancel_event
        )
        return obs, None, True
    except BridgeError as exc:
        if exc.error_code == "cancelled" or not _is_observe_readback_timeout(exc):
            raise
        healthy = False
        try:
            st = client.status()
            healthy = isinstance(st, dict) and (
                st.get("protocolVersion") is not None
                or st.get("enabled") is True
                or "armed" in st
            )
        except Exception:
            healthy = False
        if not healthy:
            raise
        try:
            return (
                _inspect_ready_state(
                    client,
                    require_player_state=require_player_state,
                    bridge_status=bridge_status,
                    cancel_event=cancel_event,
                ),
                str(exc),
                False,
            )
        except BridgeError as inspect_exc:
            if inspect_exc.error_code == "cancelled":
                raise
            if exc.error_code == "observe_failed":
                raise exc from inspect_exc
            raise BridgeError(
                str(exc),
                status_code=exc.status_code,
                code="observe_failed",
                details={"observeError": str(exc), "inspectError": str(inspect_exc)},
            ) from inspect_exc


def _clamp_timeout_ticks(timeout_ticks: int, bridge_status: Any) -> int:
    if isinstance(bridge_status, dict):
        raw_max = bridge_status.get("maxTimeoutTicks")
        if isinstance(raw_max, int) and not isinstance(raw_max, bool) and raw_max > 0:
            return min(timeout_ticks, raw_max)
    return timeout_ticks


def _wait_world_after_entry(
    client: Any,
    timeout_seconds: int,
    *,
    bridge_status: Any = None,
    cancel_event: threading.Event | None = None,
) -> dict[str, Any]:
    timeout_ticks = _clamp_timeout_ticks(min(144000, max(200, timeout_seconds * 20)), bridge_status)
    last_res: dict[str, Any] = {}
    for _ in range(4):
        _check_lifecycle_cancelled(cancel_event, "wait_world")
        last_res = _call_bridge_action(
            client,
            "wait.world",
            {"timeoutTicks": timeout_ticks},
            timeout_ticks=timeout_ticks,
            wall_timeout=timeout_seconds,
            cancel_event=cancel_event,
        )
        status, _, _ = _extract_action_status(last_res)
        if status != "CANCELLED":
            return last_res
        _sleep_lifecycle(0.5, cancel_event, "wait_world_retry")
    return last_res


# --- Core operations ---


def _resolve_cli_roots(
    args: argparse.Namespace,
    *,
    require_repo: bool = False,
    ensure_shadow: bool = False,
) -> tuple[Path | None, Path, Path | None]:
    repo_arg = getattr(args, "repo", None)
    prism_arg = getattr(args, "prism", None)
    shadow_arg = getattr(args, "shadow", None)
    try:
        paths = resolve_paths(repo=repo_arg, prism=prism_arg, shadow=shadow_arg, ensure_shadow=ensure_shadow)
        return paths.repo_root, paths.prism_root, paths.shadow_workspace
    except UsageError:
        if require_repo:
            raise
        prism_root = resolve_prism_root(prism_arg)
        shadow_ws = resolve_shadow_root(shadow_arg) / "CodexMinecraftAugment"
        assert_no_reparse_components(shadow_ws)
        if ensure_shadow:
            ensure_shadow_workspace_for_write(shadow_ws, repo_root=None)
        return None, prism_root, shadow_ws


def _select_manifest_edition_jar(
    repo_root: Path, mc_version: str, loader: str
) -> tuple[Path, dict[str, Any]]:
    repo_abs = Path(os.path.abspath(str(repo_root)))
    manifest_path = repo_abs / "updates" / "manifest.json"
    assert_no_reparse_components(manifest_path, stop_at=repo_abs)
    if not manifest_path.is_file():
        raise UsageError(f"Package manifest not found: {manifest_path}", code="manifest_missing")
    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    mod = manifest.get("mod") or {}
    editions = mod.get("editions")
    if not isinstance(editions, list) or not editions:
        editions = [
            {
                "minecraftVersion": "1.18.2",
                "loader": "forge",
                "modVersion": str(mod.get("version") or ""),
                "jarPath": str(mod.get("jarPath") or ""),
                "sha256": str(mod.get("sha256") or ""),
                "requires": [],
            }
        ]
    norm_loader = _normalize_loader_name(loader)
    matched = next(
        (
            e
            for e in editions
            if str(e.get("minecraftVersion") or "").strip() == mc_version.strip()
            and _normalize_loader_name(str(e.get("loader") or "")) == norm_loader
        ),
        None,
    )
    if matched is None:
        avail = "; ".join(
            f"{e.get('loader')} {e.get('minecraftVersion')} ({e.get('modVersion')})" for e in editions
        )
        raise SafetyError(
            f"No CMA edition in updates/manifest.json matches Minecraft '{mc_version}' with '{norm_loader}'. Available: {avail}",
            code="no_matching_edition",
        )
    raw_jar_path = str(matched.get("jarPath") or "").strip()
    if not raw_jar_path:
        raise SafetyError("Manifest edition entry is missing jarPath.", code="manifest_invalid")
    candidate_jar = Path(os.path.abspath(str(repo_abs / raw_jar_path)))
    assert_no_reparse_components(candidate_jar, stop_at=repo_abs)
    jar_path = assert_path_within(repo_abs, candidate_jar)
    if _SLIM_JAR_RE.search(jar_path.name):
        raise SafetyError(f"Refusing to install slim CMA JAR: {jar_path.name}", code="slim_jar_rejected")
    if not jar_path.is_file():
        raise UsageError(f"Manifest edition JAR does not exist: {jar_path}", code="jar_missing")
    expected_hash = str(matched.get("sha256") or "").strip().lower()
    if not _HEX64_RE.match(expected_hash):
        raise SafetyError(
            f"Manifest entry for {jar_path.name} is missing a valid 64-hex sha256 digest.",
            code="manifest_hash_missing",
        )
    actual_hash = _sha256_file(jar_path)
    if actual_hash != expected_hash:
        raise SafetyError(
            f"Manifest SHA-256 mismatch for {jar_path.name}: expected {expected_hash}, got {actual_hash}",
            code="manifest_hash_mismatch",
        )
    return jar_path, matched


def _check_missing_requirements(mods_dir: Path, edition: dict[str, Any]) -> list[str]:
    warnings: list[str] = []
    requires = edition.get("requires") or []
    if not requires or not mods_dir.is_dir():
        return warnings
    jars = [p for p in mods_dir.iterdir() if p.is_file() and p.name.lower().endswith(".jar")]
    for req in requires:
        mod_id = str(req.get("modId") or "").strip()
        if not mod_id:
            continue
        found = any(j.name.lower().startswith(mod_id.lower()) for j in jars)
        if not found:
            found = any(read_jar_metadata(j).get("modId", "").lower() == mod_id.lower() for j in jars)
        if not found:
            warnings.append(
                f"{mod_id} is not in {mods_dir}; the {edition.get('loader')} build of CMA requires it."
            )
    return warnings


def _is_same_file_path(left: Path, right: Path) -> bool:
    if os.path.normcase(os.path.abspath(str(left))) == os.path.normcase(os.path.abspath(str(right))):
        return True
    try:
        return left.exists() and right.exists() and os.path.samefile(str(left), str(right))
    except OSError:
        return False


def _validate_manifest_filename(name: str, field: str) -> str:
    if (
        not name
        or name in {".", ".."}
        or "/" in name
        or "\\" in name
        or Path(name).name != name
        or any(ord(ch) < 32 for ch in name)
    ):
        raise SafetyError(
            f"Invalid filename in restore.json ({field}): '{name}'",
            code="restore_manifest_invalid",
        )
    return name


def install_mod_into_instance(
    inst: InstanceRecord,
    *,
    jar_path: Path | None = None,
    auto: bool = False,
    repo_root: Path | None = None,
    match_glob: str = "",
    allow_different_mod_id: bool = False,
    force: bool = False,
    dry_run: bool = False,
) -> dict[str, Any]:
    """Install a mod JAR into a stopped Prism instance with backup, hash verification, and rollback."""
    if inst["running"]:
        raise SafetyError(
            f"Refusing to modify mods while '{inst['name']}' is running (PID {inst['pid']}); run `cma instance quit --id {inst['instanceId']}` first.",
            code="client_running",
        )

    edition_meta: dict[str, Any] | None = None
    if auto:
        if repo_root is None:
            raise UsageError("--auto requires a CMA repository checkout with updates/manifest.json.")
        source_jar, edition_meta = _select_manifest_edition_jar(
            repo_root, inst["minecraftVersion"], inst["loader"]
        )
    else:
        if jar_path is None:
            raise UsageError("Specify either --jar <path> or --auto.")
        source_jar = Path(jar_path).expanduser().resolve()
        if not source_jar.is_file():
            raise UsageError(f"Source JAR does not exist: {source_jar}", code="jar_missing")

    if _SLIM_JAR_RE.search(source_jar.name):
        raise SafetyError(
            f"Refusing to install '-slim.jar' artifact: {source_jar.name}",
            code="slim_jar_rejected",
        )

    metadata = read_jar_metadata(source_jar)
    if not force:
        fits, reason, _ = check_jar_fits_instance(metadata, inst["minecraftVersion"], inst["loader"])
        if not fits:
            raise SafetyError(
                f"{source_jar.name} does not fit '{inst['name']}' (Minecraft {inst['minecraftVersion']}, {inst['loader']}): {reason}. Pass --force to install anyway.",
                code="jar_incompatible",
            )

    instance_path = Path(os.path.abspath(str(inst["instancePath"])))
    instances_root = instance_path.parent
    game_root = Path(os.path.abspath(str(inst["gameRoot"])))
    mods_dir = game_root / "mods"
    assert_no_reparse_components(instance_path, stop_at=instances_root)
    assert_no_reparse_components(mods_dir, stop_at=instances_root)
    destination = mods_dir / source_jar.name

    all_mods: list[Path] = []
    if mods_dir.is_dir():
        all_mods = sorted(
            (p for p in mods_dir.iterdir() if p.is_file() and _MOD_JAR_RE.search(p.name)),
            key=lambda p: p.name.lower(),
        )

    source_prefix = jar_mod_prefix(source_jar.name)
    source_mod_id = str(metadata.get("modId") or "")
    warnings: list[str] = []
    if edition_meta is not None:
        warnings.extend(_check_missing_requirements(mods_dir, edition_meta))

    existing: list[Path] = []
    if not match_glob:
        if source_mod_id:
            existing = [
                p for p in all_mods if read_jar_metadata(p).get("modId", "").lower() == source_mod_id.lower()
            ]
            unreadable_prefix = [
                p
                for p in all_mods
                if jar_mod_prefix(p.name).lower() == source_prefix.lower()
                and not read_jar_metadata(p).get("modId")
            ]
            if unreadable_prefix:
                warnings.append(
                    "Jars with a similar name but no readable modId were left alone: "
                    + ", ".join(p.name for p in unreadable_prefix)
                )
        else:
            warnings.append(
                f"Source JAR has no readable modId; replacing jars matching prefix '{source_prefix}'."
            )
            existing = [p for p in all_mods if jar_mod_prefix(p.name).lower() == source_prefix.lower()]
    else:
        win = is_windows()
        existing = [
            p
            for p in all_mods
            if (
                fnmatch.fnmatchcase(p.name.lower(), match_glob.lower())
                if win
                else fnmatch.fnmatchcase(p.name, match_glob)
            )
        ]
        identities = sorted(
            {
                (read_jar_metadata(p).get("modId") or jar_mod_prefix(p.name)).lower()
                for p in existing
            }
        )
        if len(identities) > 1:
            raise SafetyError(
                f"--match '{match_glob}' matches more than one mod ({', '.join(identities)}); narrow the glob.",
                code="ambiguous_match",
            )
        if source_mod_id and not allow_different_mod_id:
            diff = [
                p
                for p in existing
                if read_jar_metadata(p).get("modId")
                and read_jar_metadata(p)["modId"].lower() != source_mod_id.lower()
            ]
            if diff:
                names = ", ".join(f"{p.name} (modId '{read_jar_metadata(p)['modId']}')" for p in diff)
                raise SafetyError(
                    f"--match '{match_glob}' matches {names}, but source JAR declares modId '{source_mod_id}'. Pass --allow-different-mod-id to override.",
                    code="different_mod_id",
                )

    # Deduplicate existing paths using normcase/samefile so NTFS case differences cannot collide.
    deduped_existing: list[Path] = []
    for candidate in existing:
        if not any(_is_same_file_path(candidate, seen) for seen in deduped_existing):
            deduped_existing.append(candidate)
    existing = deduped_existing

    if destination.is_file() and not any(_is_same_file_path(p, destination) for p in existing):
        existing.append(destination)

    if (destination.exists() and _is_same_file_path(source_jar, destination)) or any(
        _is_same_file_path(source_jar, p) for p in existing
    ):
        raise UsageError(
            f"Source JAR '{source_jar}' is already in the destination mods/ directory; refusing self-install.",
            code="same_source_and_dest",
        )

    source_hash = _sha256_file(source_jar)
    is_exact_current = (
        len(existing) == 1
        and _is_same_file_path(existing[0], destination)
        and destination.is_file()
        and _sha256_file(destination) == source_hash
    )
    if is_exact_current:
        current_result: dict[str, Any] = {
            "ok": True,
            "alreadyInstalled": True,
            "backedUp": False,
            "instanceId": inst["instanceId"],
            "instance": inst["name"],
            "minecraftVersion": inst["minecraftVersion"],
            "loader": inst["loader"],
            "sourceJar": str(source_jar),
            "modId": source_mod_id or None,
            "jarLoader": ",".join(metadata.get("loaders") or []),
            "jarMinecraft": metadata.get("minecraftRange") or "",
            "replaced": [],
            "installed": str(destination),
            "sha256": source_hash,
            "backup": "",
            "dryRun": dry_run,
            "warnings": warnings,
        }
        if force:
            current_result["forced"] = True
        if edition_meta is not None:
            current_result["edition"] = (
                f"{edition_meta.get('loader')} {edition_meta.get('minecraftVersion')} ({edition_meta.get('modVersion')})"
            )
        return current_result

    stamp = datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%S%f")[:-3] + "Z"
    backup_dir = mods_dir / ".cma-backups" / stamp

    result: dict[str, Any] = {
        "instanceId": inst["instanceId"],
        "instance": inst["name"],
        "minecraftVersion": inst["minecraftVersion"],
        "loader": inst["loader"],
        "sourceJar": str(source_jar),
        "modId": source_mod_id or None,
        "jarLoader": ",".join(metadata.get("loaders") or []),
        "jarMinecraft": metadata.get("minecraftRange") or "",
        "replaced": [p.name for p in existing],
        "installed": str(destination),
        "sha256": source_hash,
        "backup": str(backup_dir) if not dry_run else None,
        "alreadyInstalled": False,
        "backedUp": not dry_run,
        "dryRun": dry_run,
        "warnings": warnings,
    }
    if edition_meta is not None:
        result["edition"] = (
            f"{edition_meta.get('loader')} {edition_meta.get('minecraftVersion')} ({edition_meta.get('modVersion')})"
        )

    if dry_run:
        return result

    moved: list[tuple[Path, Path]] = []
    placed_dest = False
    tmp_dest = mods_dir / f".{destination.name}.tmp.{uuid.uuid4().hex[:8]}"
    try:
        mods_dir.mkdir(parents=True, exist_ok=True)
        assert_no_reparse_components(backup_dir, stop_at=mods_dir)
        backup_dir.mkdir(parents=True, exist_ok=True)

        # Stage copy and verify SHA-256 BEFORE touching existing JARs so interruption leaves mods/ intact.
        shutil.copy2(str(source_jar), str(tmp_dest))
        staged_hash = _sha256_file(tmp_dest)
        if staged_hash != source_hash:
            raise CmaError(
                f"Installed JAR SHA-256 mismatch: expected {source_hash}, got {staged_hash}",
                code="install_hash_mismatch",
            )

        replaced_records: list[dict[str, str]] = []
        for old_jar in existing:
            target = backup_dir / old_jar.name
            shutil.move(str(old_jar), str(target))
            moved.append((old_jar, target))
            replaced_records.append({"name": old_jar.name, "sha256": _sha256_file(target)})

        os.replace(str(tmp_dest), str(destination))
        placed_dest = True
        dest_hash = _sha256_file(destination)
        if dest_hash != source_hash:
            raise CmaError(
                f"Installed JAR SHA-256 mismatch after atomic replace: expected {source_hash}, got {dest_hash}",
                code="install_hash_mismatch",
            )

        restore_manifest = {
            "schemaVersion": 1,
            "folder": inst["instanceId"],
            "display": inst["name"],
            "createdUtc": datetime.now(timezone.utc).isoformat().replace("+00:00", "Z"),
            "installed": [source_jar.name],
            "installedSha256": dest_hash,
            "replaced": replaced_records,
        }
        atomic_write_text(
            backup_dir / "restore.json",
            json.dumps(restore_manifest, indent=2) + "\n",
        )
        return result
    except BaseException:
        if tmp_dest.exists():
            try:
                tmp_dest.unlink()
            except OSError:
                pass
        if placed_dest and destination.is_file():
            try:
                destination.unlink()
            except OSError:
                pass
        for orig_path, backed_path in reversed(moved):
            if backed_path.is_file():
                try:
                    shutil.move(str(backed_path), str(orig_path))
                except OSError:
                    pass
        raise


def restore_mod_into_instance(inst: InstanceRecord, backup_dir: Path) -> dict[str, Any]:
    """Hash-verified restore of an earlier `cma instance install` backup; refuses running clients."""
    if inst["running"]:
        raise SafetyError(
            f"Refusing to restore mods while '{inst['name']}' is running (PID {inst['pid']}); quit it first.",
            code="client_running",
        )

    bdir = Path(os.path.abspath(str(backup_dir.expanduser())))
    assert_no_reparse_components(bdir)
    if not bdir.is_dir():
        raise UsageError(f"Backup directory does not exist: {bdir}", code="backup_missing")
    manifest_path = bdir / "restore.json"
    assert_no_reparse_components(manifest_path, stop_at=bdir)
    if not manifest_path.is_file():
        raise UsageError(
            f"Backup directory does not contain restore.json: {bdir}",
            code="restore_manifest_missing",
        )

    try:
        manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as exc:
        raise UsageError(f"Failed to parse {manifest_path}: {exc}", code="restore_manifest_invalid") from exc
    if not isinstance(manifest, dict):
        raise UsageError(f"Malformed restore manifest (expected JSON object): {manifest_path}", code="restore_manifest_invalid")

    manifest_folder = str(manifest.get("folder") or "")
    if manifest_folder.lower() != inst["instanceId"].lower():
        raise SafetyError(
            f"Backup belongs to instance folder '{manifest_folder}', not '{inst['instanceId']}'.",
            code="backup_instance_mismatch",
        )

    instance_path = Path(os.path.abspath(str(inst["instancePath"])))
    instances_root = instance_path.parent
    game_root = Path(os.path.abspath(str(inst["gameRoot"])))
    mods_dir = game_root / "mods"
    assert_no_reparse_components(instance_path, stop_at=instances_root)
    assert_no_reparse_components(mods_dir, stop_at=instances_root)
    assert_no_reparse_components(bdir, stop_at=instances_root)

    raw_installed = manifest.get("installed")
    if raw_installed is None:
        raw_installed = []
    if not isinstance(raw_installed, list):
        raise SafetyError("Invalid 'installed' list in restore.json.", code="restore_manifest_invalid")
    installed_names = [_validate_manifest_filename(str(n), "installed") for n in raw_installed]
    installed_norm = {os.path.normcase(n) for n in installed_names}

    raw_replaced = manifest.get("replaced")
    if raw_replaced is None:
        raw_replaced = []
    if not isinstance(raw_replaced, list):
        raise SafetyError("Invalid 'replaced' list in restore.json.", code="restore_manifest_invalid")
    replaced_entries: list[dict[str, str]] = []

    for entry in raw_replaced:
        if not isinstance(entry, dict):
            raise SafetyError("Invalid entry in restore.json 'replaced'.", code="restore_manifest_invalid")
        name = _validate_manifest_filename(str(entry.get("name") or ""), "replaced")
        expected_hash = str(entry.get("sha256") or "").strip().lower()
        if not _HEX64_RE.match(expected_hash):
            raise SafetyError(
                f"Invalid SHA-256 in restore.json for '{name}'.",
                code="restore_manifest_invalid",
            )
        src = assert_path_within(bdir, bdir / name)
        if not src.is_file() or _sha256_file(src) != expected_hash:
            raise SafetyError(
                f"Backed-up JAR '{name}' is missing or its SHA-256 no longer matches; nothing changed.",
                code="backup_hash_mismatch",
            )
        dest_check = assert_path_within(mods_dir, mods_dir / name)
        if dest_check.is_file() and os.path.normcase(name) not in installed_norm:
            raise SafetyError(
                f"'{name}' already exists in mods/ and is not the installed test JAR; nothing changed.",
                code="restore_collision",
            )
        replaced_entries.append({"name": name, "sha256": expected_hash})

    stamp = datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%S%f")[:-3] + "Z"
    aside_dir = mods_dir / ".cma-backups" / f"{stamp}-restore"

    moved: list[tuple[Path, Path]] = []
    copied: list[Path] = []
    try:
        mods_dir.mkdir(parents=True, exist_ok=True)
        assert_no_reparse_components(aside_dir, stop_at=mods_dir)
        for name in installed_names:
            cur = assert_path_within(mods_dir, mods_dir / name)
            if cur.is_file():
                aside_dir.mkdir(parents=True, exist_ok=True)
                target = assert_path_within(aside_dir, aside_dir / name)
                shutil.move(str(cur), str(target))
                moved.append((cur, target))

        for entry in replaced_entries:
            name = entry["name"]
            expected_hash = entry["sha256"]
            src = assert_path_within(bdir, bdir / name)
            dest = assert_path_within(mods_dir, mods_dir / name)
            shutil.copy2(str(src), str(dest))
            copied.append(dest)
            if _sha256_file(dest) != expected_hash:
                raise CmaError(
                    f"Restored JAR '{name}' SHA-256 mismatch after copy.",
                    code="restore_hash_mismatch",
                )

        return {
            "instanceId": inst["instanceId"],
            "instance": inst["name"],
            "backup": str(bdir),
            "restored": [e["name"] for e in replaced_entries],
            "movedAside": [orig.name for orig, _ in moved],
            "movedAsideTo": str(aside_dir) if moved else None,
        }
    except Exception:
        for path in copied:
            try:
                path.unlink(missing_ok=True)
            except OSError:
                pass
        for orig, aside in reversed(moved):
            if aside.is_file():
                try:
                    shutil.move(str(aside), str(orig))
                except OSError:
                    pass
        raise


def launch_instance(
    inst: InstanceRecord,
    *,
    prism_root: Path,
    shadow_workspace: Path | None = None,
    repo_root: Path | None = None,
    prism_launcher: str | Path | None = None,
    offline_name: str = "",
    server: str = "",
    wait_seconds: int = 0,
    dry_run: bool = False,
    cancel_event: threading.Event | None = None,
) -> dict[str, Any]:
    """Launch a Prism instance using official `--dir <prismRoot> --launch <folderId>`."""
    _check_lifecycle_cancelled(cancel_event, "launch_start")
    if offline_name and not _OFFLINE_NAME_RE.match(offline_name):
        raise UsageError(
            f"--offline-name must be a 3-16 character Minecraft username ([A-Za-z0-9_]): '{offline_name}'"
        )
    if wait_seconds < 0 or wait_seconds > 1800:
        raise UsageError("--wait-seconds must be between 0 and 1800.")
    if server:
        validate_private_server_address(server)

    launcher_cmd = resolve_prism_launch_command(prism_launcher)
    argv: list[str] = [*launcher_cmd, "--dir", str(prism_root), "--launch", inst["instanceId"]]
    if server:
        argv.extend(["--server", server])
    if offline_name:
        argv.extend(["--offline", offline_name])

    already_running = bool(inst["running"])
    log_file = prism_log_path(prism_root)
    log_offset = get_prism_log_offset(log_file)
    request_pid = 0
    launch_log_path: Path | None = None
    submitted = False

    if not already_running and not dry_run:
        _check_lifecycle_cancelled(cancel_event, "launch_spawn")
        safe_ws = (
            ensure_shadow_workspace_for_write(shadow_workspace, repo_root=repo_root)
            if shadow_workspace is not None
            else None
        )
        log_dir = (
            (safe_ws / "logs" / "prism-runtime")
            if safe_ws is not None
            else None
        )
        request_pid, launch_log_path = spawn_detached(argv, log_dir=log_dir, log_name="prism-launch")
        submitted = True

    game_pid = int(inst["pid"])
    launch_failure: dict[str, str] | None = None
    if not dry_run and wait_seconds > 0 and (submitted or already_running):
        deadline = time.monotonic() + wait_seconds
        delay = 0.05
        while True:
            _check_lifecycle_cancelled(cancel_event, "launch_wait")
            refreshed = resolve_instance(inst["instanceId"], prism_root=prism_root, shadow_workspace=shadow_workspace)
            if refreshed["running"]:
                game_pid = int(refreshed["pid"])
                break
            if submitted:
                delta = read_prism_log_since(log_file, log_offset)
                launch_failure = find_prism_launch_failure(delta, [inst["name"], inst["instanceId"]])
                if launch_failure is not None:
                    raise CmaError(
                        f"Prism failed to launch '{inst['name']}': {launch_failure['reason']} (from {log_file})",
                        code="prism_launch_failed",
                        details={
                            "instanceId": inst["instanceId"],
                            "instance": inst["name"],
                            "prismLog": str(log_file),
                            "launchFailure": launch_failure,
                        },
                    )
            if time.monotonic() >= deadline:
                break
            _sleep_lifecycle(min(delay, max(0.05, deadline - time.monotonic())), cancel_event, "launch_wait")
            delay = min(1.0, max(0.1, delay * 2.0))

    return {
        "instanceId": inst["instanceId"],
        "instance": inst["name"],
        "prismRoot": str(prism_root),
        "prismLauncher": argv[0],
        "arguments": argv[1:],
        "dryRun": dry_run,
        "alreadyRunning": already_running,
        "requestSubmitted": submitted,
        "requestProcessId": request_pid,
        "gameProcessId": game_pid,
        "launchLog": str(launch_log_path) if launch_log_path else None,
        "prismLog": str(log_file),
        "prismLogOffset": log_offset,
    }


def _validate_create_world_options(options: dict[str, Any]) -> dict[str, Any]:
    """Validate and normalize --create-world-options matching screen.create_world schema."""
    if not isinstance(options, dict):
        raise UsageError("--create-world-options must be a JSON object.")
    normalized: dict[str, Any] = {}
    for key in sorted(options.keys()):
        val = options[key]
        if key == "gameMode":
            if not isinstance(val, str):
                raise UsageError("--create-world-options gameMode must be a string.")
            text = val.strip().lower()
            if text not in _CREATE_WORLD_GAME_MODES:
                allowed = ", ".join(sorted(_CREATE_WORLD_GAME_MODES))
                raise UsageError(f"--create-world-options gameMode must be one of: {allowed}.")
            normalized["gameMode"] = text
        elif key == "worldType":
            if not isinstance(val, str):
                raise UsageError("--create-world-options worldType must be a string.")
            text = val.strip().lower()
            if text not in _CREATE_WORLD_TYPES:
                allowed = ", ".join(sorted(_CREATE_WORLD_TYPES))
                raise UsageError(f"--create-world-options worldType must be one of: {allowed}.")
            normalized["worldType"] = text
        elif key in {"cheats", "generateStructures"}:
            if not isinstance(val, bool):
                raise UsageError(f"--create-world-options {key} must be a boolean (true or false).")
            normalized[key] = val
        elif key == "seed":
            if isinstance(val, bool) or not isinstance(val, (str, int)):
                raise UsageError("--create-world-options seed must be a string or an integer.")
            normalized["seed"] = str(val)
        else:
            raise UsageError(
                f"--create-world-options has unsupported option '{key}'; "
                "supported: gameMode, cheats, worldType, seed, generateStructures."
            )
    return normalized


def _tail_latest_log(
    game_root: Path,
    max_lines: int = 20,
    *,
    max_bytes: int = 65536,
    max_line_chars: int = 500,
) -> list[str]:
    log_path = game_root / "logs" / "latest.log"
    if not log_path.is_file():
        return []
    try:
        with log_path.open("rb") as handle:
            handle.seek(0, os.SEEK_END)
            size = handle.tell()
            offset = max(0, size - max(1, int(max_bytes)))
            handle.seek(offset, os.SEEK_SET)
            raw = handle.read(max(1, int(max_bytes)))
        if offset > 0:
            nl = raw.find(b"\n")
            if nl >= 0:
                raw = raw[nl + 1 :]
        lines = raw.decode("utf-8", errors="replace").splitlines()[-max(1, int(max_lines)) :]
        cap = max(16, int(max_line_chars))
        return [(ln[:cap] + "..." if len(ln) > cap else ln) for ln in lines]
    except OSError:
        return []


def _find_startup_crash_files(inst_path: Path, game_root: Path, since_epoch: float) -> list[str]:
    pat = re.compile(r"^(crash-.*\.txt|hs_err_pid\d+\.log)$")
    found: list[str] = []
    for folder in (game_root / "crash-reports", game_root, inst_path):
        if not folder.is_dir():
            continue
        try:
            for entry in folder.iterdir():
                if entry.is_file() and pat.match(entry.name):
                    try:
                        if entry.stat().st_mtime >= since_epoch:
                            found.append(str(entry))
                    except OSError:
                        pass
        except OSError:
            continue
    return sorted(set(found))


def _ready_instance(
    inst: InstanceRecord,
    *,
    prism_root: Path,
    shadow_workspace: Path | None = None,
    repo_root: Path | None = None,
    prism_launcher: str | Path | None = None,
    menu_only: bool = False,
    world_name: str = "",
    world_folder_id: str = "",
    world_index: int | None = None,
    create_world_name: str = "",
    create_world_options: dict[str, Any] | None = None,
    timeout_seconds: int = 300,
    skip_observe: bool = False,
    cancel_event: threading.Event | None = None,
) -> dict[str, Any]:
    """Ensure instance is running with a live bridge, optionally entering or creating a world."""
    _check_lifecycle_cancelled(cancel_event, "ready_start")
    if timeout_seconds < 10 or timeout_seconds > 7200:
        raise UsageError("--timeout must be between 10 and 7200 seconds.")
    if world_index is not None and world_index < 0:
        raise UsageError("--world-index must be 0 or greater.")
    validated_create_opts: dict[str, Any] | None = None
    if create_world_options is not None:
        validated_create_opts = _validate_create_world_options(create_world_options)

    launched = False
    log_file = prism_log_path(prism_root)
    log_offset = get_prism_log_offset(log_file)
    attempt_started = datetime.now(timezone.utc)

    bridge_status: dict[str, Any] | None = None
    conn: Any = None
    client: Any = None

    # First probe live bridge before launching using a short socket timeout.
    _check_lifecycle_cancelled(cancel_event, "ready_probe")
    probed = _probe_instance_bridge(
        inst,
        prism_root=prism_root,
        shadow_workspace=shadow_workspace,
        socket_timeout=2.0,
        allow_full_resolve=True,
    )
    if probed is not None:
        conn, client, bridge_status = probed

    if bridge_status is None:
        if not inst["running"]:
            _check_lifecycle_cancelled(cancel_event, "ready_launch")
            launch_res = launch_instance(
                inst,
                prism_root=prism_root,
                shadow_workspace=shadow_workspace,
                repo_root=repo_root,
                prism_launcher=prism_launcher,
                wait_seconds=0,
                cancel_event=cancel_event,
            )
            launched = bool(launch_res["requestSubmitted"])
            log_offset = int(launch_res["prismLogOffset"])

        deadline = time.monotonic() + timeout_seconds
        delay = 0.25
        next_full_resolve = 0.0
        launch_epoch = attempt_started.timestamp()
        inst_path_obj = Path(str(inst.get("instancePath") or ""))
        game_root_obj = Path(str(inst.get("gameRoot") or ""))
        observed_pid = 0
        observed_start_utc: datetime | None = None
        consecutive_crash_not_running = 0
        while True:
            _check_lifecycle_cancelled(cancel_event, "ready_wait_bridge")
            now = time.monotonic()
            probe_timeout = min(5.0, max(1.0, deadline - now))
            allow_full = now >= next_full_resolve
            if allow_full:
                next_full_resolve = now + 3.0
            probed = _probe_instance_bridge(
                inst,
                prism_root=prism_root,
                shadow_workspace=shadow_workspace,
                socket_timeout=probe_timeout,
                allow_full_resolve=allow_full,
            )
            if probed is not None:
                conn, client, bridge_status = probed
                break

            if launched:
                delta = read_prism_log_since(log_file, log_offset)
                failure = find_prism_launch_failure(delta, [inst["name"], inst["instanceId"]])
                if failure is not None:
                    raise CmaError(
                        f"Prism failed to launch '{inst['name']}': {failure['reason']} (from {log_file})",
                        code="prism_launch_failed",
                        details={"instance": inst["name"], "launchFailure": failure},
                    )
                if allow_full:
                    # Track spawned JVM so startup crashes fail fast instead of burning the full ready timeout.
                    if observed_pid <= 0:
                        ref_live: InstanceRecord | None = None
                        try:
                            ref_live = resolve_instance(
                                inst["instanceId"],
                                prism_root=prism_root,
                                shadow_workspace=shadow_workspace,
                            )
                            if ref_live["running"] and ref_live["pid"] > 0:
                                observed_pid = int(ref_live["pid"])
                                observed_start_utc = parse_utc_timestamp(ref_live["processStartTimeUtc"])
                                consecutive_crash_not_running = 0
                        except Exception:
                            ref_live = None
                            consecutive_crash_not_running = 0
                        # Only fail fast without an observed PID when a brand-new crash report exists AND two
                        # consecutive successful process checks confirm the instance is not running.
                        if observed_pid <= 0 and ref_live is not None and not ref_live["running"] and game_root_obj.is_dir():
                            crashes = _find_startup_crash_files(inst_path_obj, game_root_obj, launch_epoch)
                            if crashes:
                                consecutive_crash_not_running += 1
                                if consecutive_crash_not_running >= 2:
                                    log_tail = _tail_latest_log(game_root_obj, max_lines=20)
                                    raise BridgeError(
                                        f"Client for '{inst['name']}' crashed during startup ({', '.join(Path(c).name for c in crashes)}).",
                                        code="client_crashed",
                                        details={
                                            "instance": inst["name"],
                                            "crashFiles": crashes,
                                            "latestLogTail": log_tail,
                                        },
                                    )
                            else:
                                consecutive_crash_not_running = 0
                    else:
                        live_check = get_live_pid_info(observed_pid)
                        exited = live_check is None or (
                            observed_start_utc is not None
                            and live_check.start_time_utc is not None
                            and abs((live_check.start_time_utc - observed_start_utc).total_seconds()) > 5.0
                        )
                        if exited:
                            crashes = _find_startup_crash_files(inst_path_obj, game_root_obj, launch_epoch)
                            log_tail = _tail_latest_log(game_root_obj, max_lines=20)
                            crash_note = f" Crash report(s): {', '.join(Path(c).name for c in crashes)}." if crashes else ""
                            raise BridgeError(
                                f"Client process (PID {observed_pid}) for '{inst['name']}' exited before CMA bridge became ready.{crash_note}",
                                code="client_crashed" if crashes else "client_exited_early",
                                details={
                                    "instance": inst["name"],
                                    "pid": observed_pid,
                                    "crashFiles": crashes,
                                    "latestLogTail": log_tail,
                                },
                            )
            if time.monotonic() >= deadline:
                raise BridgeError(
                    f"Timed out waiting {timeout_seconds}s for CMA bridge on '{inst['name']}'.",
                    code="bridge_ready_timeout",
                )
            _sleep_lifecycle(min(delay, max(0.1, deadline - time.monotonic())), cancel_event, "ready_wait_bridge")
            delay = min(1.0, delay * 1.5)

    assert client is not None
    if hasattr(client, "socket_timeout"):
        client.socket_timeout = 35.0

    _check_lifecycle_cancelled(cancel_event, "ready_after_bridge")
    launched_process: dict[str, Any] | None = None
    launched_pid = 0
    launched_start_utc: datetime | None = None
    if launched:
        refreshed = resolve_instance(inst["instanceId"], prism_root=prism_root, shadow_workspace=shadow_workspace)
        if refreshed["running"] and refreshed["pid"] > 0:
            live = get_live_pid_info(refreshed["pid"])
            start_utc = live.start_time_utc if live is not None else parse_utc_timestamp(refreshed["processStartTimeUtc"])
            if start_utc is None or (attempt_started - start_utc).total_seconds() <= 5.0:
                launched_pid = int(refreshed["pid"])
                launched_start_utc = start_utc
                launched_process = {
                    "pid": launched_pid,
                    "processId": launched_pid,
                    "startTimeUtc": format_iso_utc(start_utc),
                }

    requested_timeout_ticks = timeout_seconds * 20
    clamped_timeout_ticks = _clamp_timeout_ticks(requested_timeout_ticks, bridge_status)
    timeout_clamped_to: int | None = (
        clamped_timeout_ticks if clamped_timeout_ticks < requested_timeout_ticks else None
    )
    created_world_data: dict[str, Any] | None = None
    observation_warning: str | None = None
    observation_captured = not skip_observe
    if menu_only:
        observation, observation_warning, observation_captured = _try_observe_ready(
            client,
            "cma-cli-ready-menu",
            skip_observe=skip_observe,
            require_player_state=False,
            bridge_status=bridge_status,
            cancel_event=cancel_event,
        )
    elif create_world_name:
        if any(ord(ch) < 32 for ch in create_world_name):
            raise UsageError("--create-world must not contain control characters.")
        observation, observation_warning, observation_captured = _try_observe_ready(
            client,
            "cma-cli-create-world-check",
            skip_observe=skip_observe,
            require_player_state=True,
            bridge_status=bridge_status,
            cancel_event=cancel_event,
        )
        player = observation.get("player") if isinstance(observation.get("player"), dict) else {}
        if player.get("present"):
            raise SafetyError(
                f"Cannot create world '{create_world_name}': a world is already open. Quit to the title screen first.",
                code="world_already_open",
            )
        create_args: dict[str, Any] = {"name": create_world_name.strip()}
        if validated_create_opts:
            create_args.update(validated_create_opts)
        timeout_ticks = _clamp_timeout_ticks(min(144000, max(200, timeout_seconds * 20)), bridge_status)
        _check_lifecycle_cancelled(cancel_event, "ready_create_world")
        create_res = _call_bridge_action(
            client,
            "screen.create_world",
            create_args,
            timeout_ticks=timeout_ticks,
            wall_timeout=timeout_seconds,
            cancel_event=cancel_event,
        )
        status, message, data = _extract_action_status(create_res)
        if status != "SUCCEEDED":
            raise BridgeError(f"Unable to create world '{create_world_name}': {message}", code="create_world_failed")
        created_world_data = data
        world_res = _wait_world_after_entry(
            client, timeout_seconds, bridge_status=bridge_status, cancel_event=cancel_event
        )
        w_status, w_msg, _ = _extract_action_status(world_res)
        if w_status != "SUCCEEDED":
            raise BridgeError(f"World load failed after creating '{create_world_name}': {w_msg}", code="world_load_failed")
        observation, post_warn, post_cap = _try_observe_ready(
            client,
            "cma-cli-world-ready",
            skip_observe=skip_observe,
            require_player_state=True,
            bridge_status=bridge_status,
            cancel_event=cancel_event,
        )
        observation_captured = post_cap
        if post_warn is not None:
            observation_warning = post_warn
    else:
        observation, observation_warning, observation_captured = _try_observe_ready(
            client,
            "cma-cli-ready-check",
            skip_observe=skip_observe,
            require_player_state=True,
            bridge_status=bridge_status,
            cancel_event=cancel_event,
        )
        player = observation.get("player") if isinstance(observation.get("player"), dict) else {}
        if not player.get("present"):
            selector: dict[str, Any] = {}
            if world_folder_id:
                selector["folderId"] = world_folder_id
            elif world_name:
                selector["name"] = world_name
            elif world_index is not None:
                selector["index"] = world_index
            enter_timeout_ticks = _clamp_timeout_ticks(
                min(144000, max(600, timeout_seconds * 20)), bridge_status
            )
            enter_wall_timeout = max(90, timeout_seconds)
            overlay_wait_ticks = min(
                _clamp_timeout_ticks(min(2400, max(600, timeout_seconds * 10)), bridge_status),
                enter_timeout_ticks,
            )
            enter_args = dict(selector)
            enter_args["overlayWaitTicks"] = overlay_wait_ticks
            _check_lifecycle_cancelled(cancel_event, "ready_enter_world")
            try:
                enter_res = _call_bridge_action(
                    client,
                    "screen.enter_world",
                    enter_args,
                    timeout_ticks=enter_timeout_ticks,
                    wall_timeout=enter_wall_timeout,
                    cancel_event=cancel_event,
                )
            except BridgeError as exc:
                if exc.error_code != "cancelled" and _is_unsupported_arg_error(exc, "overlayWaitTicks"):
                    enter_res = _call_bridge_action(
                        client,
                        "screen.enter_world",
                        selector,
                        timeout_ticks=enter_timeout_ticks,
                        wall_timeout=enter_wall_timeout,
                        cancel_event=cancel_event,
                    )
                else:
                    raise
            e_status, e_msg, _ = _extract_action_status(enter_res)
            if e_status != "SUCCEEDED" and _is_unsupported_arg_text(e_msg, "overlayWaitTicks"):
                enter_res = _call_bridge_action(
                    client,
                    "screen.enter_world",
                    selector,
                    timeout_ticks=enter_timeout_ticks,
                    wall_timeout=enter_wall_timeout,
                    cancel_event=cancel_event,
                )
                e_status, e_msg, _ = _extract_action_status(enter_res)
            if e_status != "SUCCEEDED":
                label = "selected world" if selector else "sole world"
                raise BridgeError(f"Unable to open {label}: {e_msg}", code="enter_world_failed")
            world_res = _wait_world_after_entry(
                client, timeout_seconds, bridge_status=bridge_status, cancel_event=cancel_event
            )
            w_status, w_msg, _ = _extract_action_status(world_res)
            if w_status != "SUCCEEDED":
                raise BridgeError(f"World load failed: {w_msg}", code="world_load_failed")
            observation, post_warn, post_cap = _try_observe_ready(
                client,
                "cma-cli-world-ready",
                skip_observe=skip_observe,
                require_player_state=True,
                bridge_status=bridge_status,
                cancel_event=cancel_event,
            )
            observation_captured = post_cap
            if post_warn is not None:
                observation_warning = post_warn

    # Re-verify launched PID and start-time after ready completes; clear if exited or replaced.
    if launched_process is not None:
        still_same = False
        live_after = get_live_pid_info(launched_pid)
        if live_after is not None:
            game_pattern = get_game_image_pattern()
            name_ok = (not game_pattern) or bool(re.search(game_pattern, image_base_name(live_after.name), re.IGNORECASE))
            if name_ok and is_same_process_alive(launched_pid, launched_start_utc):
                still_same = True
        if not still_same:
            launched_process = None

    player = observation.get("player") if isinstance(observation.get("player"), dict) else {}
    screen = observation.get("screen") if isinstance(observation.get("screen"), dict) else {}
    payload: dict[str, Any] = {
        "instanceId": inst["instanceId"],
        "instance": inst["name"],
        "gameRoot": inst["gameRoot"],
        "launched": launched,
        "launchedProcess": launched_process,
        "menuOnly": menu_only,
        "createdWorld": created_world_data,
        "bridge": bridge_status,
        "observationCaptured": observation_captured,
        "ready": {
            "playerPresent": bool(player.get("present", False)),
            "dimension": str(player.get("dimension") or ""),
            "screen": str(screen.get("className") or ""),
        },
    }
    if observation_warning is not None:
        payload["observationWarning"] = observation_warning
    if timeout_clamped_to is not None:
        payload["timeoutClampedTo"] = timeout_clamped_to
    return payload


def _matches_expected_identity(
    pid: int,
    start_time_utc: datetime | None,
    expected_pid: int,
    expected_start_time: str | None,
) -> bool:
    if expected_pid <= 0 and expected_start_time is None:
        return True
    if expected_pid > 0 and pid != expected_pid:
        return False
    if expected_start_time is not None:
        cleaned = expected_start_time.strip() if isinstance(expected_start_time, str) else ""
        if not cleaned:
            return False
        expected_dt = parse_utc_timestamp(cleaned)
        if expected_dt is None or start_time_utc is None:
            return False
        if abs((start_time_utc - expected_dt).total_seconds()) > START_TIME_TOLERANCE_SECONDS:
            return False
    return True


def quit_instance(
    inst: InstanceRecord,
    *,
    prism_root: Path,
    shadow_workspace: Path | None = None,
    timeout_seconds: int = 60,
    expected_pid: int = 0,
    expected_start_time: str | None = None,
    cancel_event: threading.Event | None = None,
) -> dict[str, Any]:
    """Gracefully quit an instance via `client.quit`, retrying once, falling back to WM_CLOSE if bridge unreachable.

    NEVER force-kills the process.
    """
    _check_lifecycle_cancelled(cancel_event, "quit_start")
    if timeout_seconds < 1 or timeout_seconds > 600:
        raise UsageError("--timeout must be between 1 and 600 seconds.")
    if expected_start_time is not None:
        cleaned_start = expected_start_time.strip() if isinstance(expected_start_time, str) else ""
        if not cleaned_start or parse_utc_timestamp(cleaned_start) is None:
            raise UsageError(
                "expected_start_time must be a valid non-empty ISO-8601 UTC timestamp.",
                code="invalid_arguments",
            )
        expected_start_time = cleaned_start

    out: dict[str, Any] = {
        "instance": inst["name"],
        "instanceId": inst["instanceId"],
        "pid": None,
        "exited": True,
        "retried": False,
        "reason": "already_closed",
        "clientDisposition": "closed",
    }
    if inst["staleRegistryPid"] > 0:
        out["staleRegistryPid"] = inst["staleRegistryPid"]
        out["staleRegistryReason"] = inst["staleRegistryReason"]

    pid = int(inst["pid"]) if inst["running"] else 0
    live = get_live_pid_info(pid) if pid > 0 else None
    if pid <= 0 or live is None:
        return out

    out["pid"] = pid
    out["processMatch"] = inst["processMatch"]

    # Validate live image name against game image pattern to prevent PID-reuse WM_CLOSE.
    game_pattern = get_game_image_pattern()
    if game_pattern and not re.search(game_pattern, image_base_name(live.name), re.IGNORECASE):
        out["actualImageName"] = image_base_name(live.name)
        out["exited"] = False
        out["reason"] = "process_identity_mismatch"
        out["clientDisposition"] = None
        return out

    # Validate live start time against inst["processStartTimeUtc"] when present; fail closed on mismatch.
    recorded_start_raw = str(inst.get("processStartTimeUtc") or "").strip()
    if recorded_start_raw:
        recorded_start = parse_utc_timestamp(recorded_start_raw)
        if (
            recorded_start is None
            or live.start_time_utc is None
            or abs((live.start_time_utc - recorded_start).total_seconds()) > START_TIME_TOLERANCE_SECONDS
        ):
            out["expectedStartTimeUtc"] = recorded_start_raw
            out["actualStartTimeUtc"] = format_iso_utc(live.start_time_utc)
            out["exited"] = False
            out["reason"] = "process_identity_mismatch"
            out["clientDisposition"] = None
            return out

    start_utc = live.start_time_utc
    start_iso = format_iso_utc(start_utc)

    if not _matches_expected_identity(pid, start_utc, expected_pid, expected_start_time):
        out["expectedPid"] = expected_pid
        if expected_start_time:
            out["expectedStartTimeUtc"] = expected_start_time
        out["actualStartTimeUtc"] = start_iso
        out["exited"] = False
        out["reason"] = "process_identity_mismatch"
        out["clientDisposition"] = None
        return out

    if not is_same_process_alive(pid, start_utc):
        return out

    deadline = time.monotonic() + max(1, int(timeout_seconds))

    def _remaining() -> float:
        return max(0.0, deadline - time.monotonic())

    errors: list[str] = []

    def _compute_attempt_budget() -> float:
        rem = _remaining()
        if rem < 5.0:
            return max(1.0, rem * 0.5)
        return min(rem, min(30.0, max(5.0, rem * 0.5)))

    def _send_quit(target_id: str, *, budget_seconds: float) -> tuple[str, bool]:
        _check_lifecycle_cancelled(cancel_event, "quit_bridge_action")
        attempt_wall = max(1.0, min(30.0, float(budget_seconds)))
        sock_timeout = max(1.0, min(5.0, attempt_wall))
        wall_timeout = max(1, min(30, int(math.ceil(attempt_wall))))
        timeout_ticks = max(20, int(wall_timeout * 20)) if wall_timeout < 5 else max(200, int(wall_timeout * 20))
        try:
            _, client = _open_bridge_client(
                target_id,
                prism_root=prism_root,
                shadow_workspace=shadow_workspace,
                expected_pid=pid,
                expected_start_time=start_iso or None,
                socket_timeout=sock_timeout,
            )
            res = _call_bridge_action(
                client,
                "client.quit",
                {},
                timeout_ticks=timeout_ticks,
                wall_timeout=wall_timeout,
                cancel_event=cancel_event,
                max_request_timeout=sock_timeout,
            )
            st, msg, _ = _extract_action_status(res)
            if st and st != "SUCCEEDED":
                err_msg = msg or f"client.quit returned {st}"
                return err_msg, bool(_IDENTITY_MISMATCH_RE.search(err_msg))
            return "", False
        except BridgeError as exc:
            if exc.error_code == "cancelled":
                raise
            err_msg = str(exc)
            is_mismatch = (
                exc.error_code in {"session_identity_mismatch", "process_identity_mismatch"}
                or bool(_IDENTITY_MISMATCH_RE.search(err_msg))
            )
            return err_msg, is_mismatch
        except CmaError as exc:
            err_msg = str(exc)
            is_mismatch = (
                exc.error_code in {"session_identity_mismatch", "process_identity_mismatch"}
                or bool(_IDENTITY_MISMATCH_RE.search(err_msg))
            )
            return err_msg, is_mismatch
        except Exception as exc:
            err_msg = str(exc)
            return err_msg, bool(_IDENTITY_MISMATCH_RE.search(err_msg))

    err, is_mismatch = _send_quit(inst["instanceId"], budget_seconds=_compute_attempt_budget())
    if err:
        errors.append(err)
        if is_mismatch:
            out["exited"] = False
            out["reason"] = "process_identity_mismatch"
            out["clientDisposition"] = None
            out["quitErrors"] = list(dict.fromkeys(errors))
            return out

        # Client may close the HTTP socket mid-shutdown after accepting client.quit.
        # Cap pre-close grace at half the remaining budget (<= 3s) so post-window-close exit polling always gets time; unchanged for >= 6s timeouts.
        if _wait_process_exit_cancellable(pid, start_utc, timeout_seconds=min(3.0, _remaining() * 0.5), cancel_event=cancel_event, step="quit_wait_initial"):
            out["exited"] = True
            out["reason"] = "exited"
            out["clientDisposition"] = "closed"
            out["quitErrors"] = list(dict.fromkeys(errors))
            return out

        _check_lifecycle_cancelled(cancel_event, "quit_window_close_fallback")
        live_before_close = get_live_pid_info(pid)
        if live_before_close is None:
            out["exited"] = True
            out["reason"] = "exited"
            out["clientDisposition"] = "closed"
            out["quitErrors"] = list(dict.fromkeys(errors))
            return out
        image_ok = (not game_pattern) or bool(
            re.search(game_pattern, image_base_name(live_before_close.name), re.IGNORECASE)
        )
        if (
            not image_ok
            or not is_same_process_alive(pid, start_utc)
            or not _matches_expected_identity(pid, live_before_close.start_time_utc, expected_pid, expected_start_time)
        ):
            out["exited"] = False
            out["reason"] = "process_identity_mismatch"
            out["clientDisposition"] = None
            out["quitErrors"] = list(dict.fromkeys(errors))
            return out

        # No bridge reachable: fall back to graceful WM_CLOSE (never force-kill).
        _check_lifecycle_cancelled(cancel_event, "quit_window_close_fallback")
        out["bridge"] = "unreachable"
        sent = close_main_window(pid)
        out["windowClose"] = "close_main_window_sent" if sent else (
            "no_main_window" if is_windows() else "unsupported_platform"
        )
        out["quitErrors"] = list(dict.fromkeys(errors))
        if not sent:
            exited = _wait_process_exit_cancellable(pid, start_utc, timeout_seconds=min(1.0, _remaining()), cancel_event=cancel_event, step="quit_wait_no_window")
            out["exited"] = exited
            out["reason"] = "exited" if exited else "no_bridge_window_close_unavailable"
            out["clientDisposition"] = "closed" if exited else None
            return out

        exited = _wait_process_exit_cancellable(pid, start_utc, timeout_seconds=_remaining(), cancel_event=cancel_event, step="quit_wait_window_close")
        out["exited"] = exited
        out["reason"] = "window_closed_no_bridge" if exited else "still_running_after_window_close"
        out["clientDisposition"] = "closed" if exited else None
        return out

    first_wait = min(_remaining(), max(0.5, _remaining() * 0.5))
    exited = _wait_process_exit_cancellable(pid, start_utc, timeout_seconds=first_wait, cancel_event=cancel_event, step="quit_wait_exit")
    if exited:
        out["exited"] = True
        out["reason"] = "exited"
        out["clientDisposition"] = "closed"
        return out

    # Re-verify process identity before retrying client.quit once.
    _check_lifecycle_cancelled(cancel_event, "quit_retry")
    fresh = resolve_instance(inst["instanceId"], prism_root=prism_root, shadow_workspace=shadow_workspace)
    fresh_pid = int(fresh["pid"]) if fresh["running"] else 0
    fresh_live = get_live_pid_info(fresh_pid) if fresh_pid > 0 else None
    fresh_start = fresh_live.start_time_utc if fresh_live else None

    if not is_same_process_alive(pid, start_utc):
        if fresh_pid > 0 and (fresh_pid != pid or not is_same_process_alive(fresh_pid, start_utc)):
            out["exited"] = False
            out["reason"] = "process_replaced_before_retry"
            out["clientDisposition"] = None
            return out
        out["exited"] = True
        out["reason"] = "exited"
        out["clientDisposition"] = "closed"
        return out

    fresh_name_ok = fresh_live is not None and (
        (not game_pattern) or bool(re.search(game_pattern, image_base_name(fresh_live.name), re.IGNORECASE))
    )
    if (
        fresh_pid != pid
        or not fresh_name_ok
        or not _matches_expected_identity(fresh_pid, fresh_start, expected_pid, expected_start_time)
    ):
        out["exited"] = False
        out["reason"] = "process_replaced_before_retry"
        out["clientDisposition"] = None
        return out

    if _remaining() <= 0:
        out["exited"] = False
        out["reason"] = "still_running_timeout"
        out["clientDisposition"] = None
        if errors:
            out["quitErrors"] = list(dict.fromkeys(errors))
        return out

    _check_lifecycle_cancelled(cancel_event, "quit_retry_send")
    out["retried"] = True
    retry_err, retry_mismatch = _send_quit(fresh["instanceId"], budget_seconds=_compute_attempt_budget())
    if retry_err:
        errors.append(retry_err)
        if retry_mismatch:
            out["exited"] = False
            out["reason"] = "process_replaced_before_retry"
            out["clientDisposition"] = None
            out["quitErrors"] = list(dict.fromkeys(errors))
            return out

    exited = _wait_process_exit_cancellable(pid, start_utc, timeout_seconds=_remaining(), cancel_event=cancel_event, step="quit_wait_retry_exit")
    out["exited"] = exited
    out["reason"] = "exited_after_retry" if exited else "still_running_after_retry"
    out["clientDisposition"] = "closed" if exited else None
    if errors:
        out["quitErrors"] = list(dict.fromkeys(errors))
    return out


# --- CLI Subcommand Handlers ---


def _handle_list(args: argparse.Namespace) -> int:
    as_json = bool(getattr(args, "json", False))
    _, prism_root, shadow_ws = _resolve_cli_roots(args, require_repo=False)
    instances = list_instances(prism_root=prism_root, shadow_workspace=shadow_ws)
    payload = {
        "prismRoot": str(prism_root),
        "count": len(instances),
        "instances": [dict(i) for i in instances],
    }
    if as_json:
        return emit_success("instance list", payload, as_json=True)
    if not instances:
        return emit_success("instance list", payload, text=f"No Prism instances found under {prism_root}.")
    lines = [f"{'ID':<28} {'NAME':<28} {'MC':<8} {'LOADER':<10} {'STATE':<16} {'BRIDGE'}"]
    for inst in instances:
        state = f"running:{inst['pid']}" if inst["running"] else "stopped"
        b = inst["bridge"]
        b_str = f"on:{b['port']}" if b.get("enabled") else ("off" if b.get("configured") else "unconfigured")
        lines.append(
            f"{inst['instanceId'][:28]:<28} {inst['name'][:28]:<28} "
            f"{(inst['minecraftVersion'] or '-'):<8} {(inst['loader'] or '-'):<10} {state:<16} {b_str}"
        )
    return emit_success("instance list", payload, text="\n".join(lines))


def _handle_status(args: argparse.Namespace) -> int:
    as_json = bool(getattr(args, "json", False))
    _, prism_root, shadow_ws = _resolve_cli_roots(args, require_repo=False)
    inst = resolve_instance(args.id, prism_root=prism_root, shadow_workspace=shadow_ws)
    saves_dir = Path(inst["gameRoot"]) / "saves"
    locked_worlds: list[str] = []
    if saves_dir.is_dir():
        try:
            for entry in sorted(saves_dir.iterdir(), key=lambda p: p.name.lower()):
                if entry.is_dir() and probe_session_lock(entry) == "locked":
                    locked_worlds.append(entry.name)
        except OSError:
            pass
    data = dict(inst)
    data["lockedWorlds"] = locked_worlds
    if as_json:
        return emit_success("instance status", data, as_json=True)
    state = f"running (PID {inst['pid']}, match={inst['processMatch']})" if inst["running"] else "stopped"
    b = inst["bridge"]
    lines = [
        f"Instance : {inst['name']} (id: {inst['instanceId']})",
        f"Target   : Minecraft {inst['minecraftVersion'] or '?'} / {inst['loader'] or '?'} {inst['loaderVersion']}",
        f"GameRoot : {inst['gameRoot']}",
        f"Process  : {state}",
        f"Bridge   : enabled={b.get('enabled')} port={b.get('port')} autoArm={b.get('autoArmOnStart')} mp={b.get('allowMultiplayerControl')}",
        f"CMA JARs : {', '.join(inst['cmaJars']) if inst['cmaJars'] else '(none)'}",
    ]
    if inst["staleRegistryPid"]:
        lines.append(f"StalePID : {inst['staleRegistryPid']} ({inst['staleRegistryReason']})")
    if locked_worlds:
        lines.append(f"Locked   : {', '.join(locked_worlds)}")
    return emit_success("instance status", data, text="\n".join(lines))


def _handle_install(args: argparse.Namespace) -> int:
    as_json = bool(getattr(args, "json", False))
    repo_root, prism_root, shadow_ws = _resolve_cli_roots(args, require_repo=bool(args.auto))
    raw_refs = [part.strip() for part in (args.id or "").split(",") if part.strip()]
    if not raw_refs:
        raise UsageError("Instance identifier (--id/--ids) must not be empty.", code="missing_instance_id")

    # Pre-resolve all instances with strict process enumeration so invalid IDs or running clients fail fast.
    resolved_instances: list[InstanceRecord] = []
    seen_ids: set[str] = set()
    for ref in raw_refs:
        inst = resolve_instance(
            ref,
            prism_root=prism_root,
            shadow_workspace=shadow_ws,
            strict_process_check=True,
        )
        norm_id = inst["instanceId"].lower()
        if norm_id not in seen_ids:
            seen_ids.add(norm_id)
            resolved_instances.append(inst)

    for inst in resolved_instances:
        if inst["running"]:
            raise SafetyError(
                f"Refusing to modify mods while '{inst['name']}' is running (PID {inst['pid']}); run `cma instance quit --id {inst['instanceId']}` first.",
                code="client_running",
            )

    results = [
        install_mod_into_instance(
            inst,
            jar_path=Path(args.jar) if args.jar else None,
            auto=bool(args.auto),
            repo_root=repo_root,
            match_glob=args.match or "",
            allow_different_mod_id=bool(args.allow_different_mod_id),
            force=bool(args.force),
            dry_run=bool(args.dry_run),
        )
        for inst in resolved_instances
    ]

    if len(results) == 1:
        result = results[0]
        if as_json:
            return emit_success("instance install", result, as_json=True)
        prefix = "[dry-run] " if result["dryRun"] else ""
        text = (
            f"{prefix}Installed {Path(result['installed']).name} into '{result['instance']}' "
            f"(sha256={result['sha256'][:12]}..., replaced={len(result['replaced'])}, backup={result['backup']})"
        )
        if result["warnings"]:
            text += "\nWarnings:\n" + "\n".join(f"  - {w}" for w in result["warnings"])
        return emit_success("instance install", result, text=text)

    multi_payload = {
        "count": len(results),
        "dryRun": bool(args.dry_run),
        "instances": results,
    }
    if as_json:
        return emit_success("instance install", multi_payload, as_json=True)
    prefix = "[dry-run] " if args.dry_run else ""
    lines = [f"{prefix}Installed mod into {len(results)} instance(s):"]
    for r in results:
        lines.append(
            f"  - {r['instance']} ({r['instanceId']}): {Path(r['installed']).name} "
            f"(sha256={r['sha256'][:12]}..., replaced={len(r['replaced'])}, backup={r['backup']})"
        )
        for w in r["warnings"]:
            lines.append(f"      warning: {w}")
    return emit_success("instance install", multi_payload, text="\n".join(lines))


def _handle_restore(args: argparse.Namespace) -> int:
    as_json = bool(getattr(args, "json", False))
    _, prism_root, shadow_ws = _resolve_cli_roots(args, require_repo=False)
    inst = resolve_instance(
        args.id,
        prism_root=prism_root,
        shadow_workspace=shadow_ws,
        strict_process_check=True,
    )
    result = restore_mod_into_instance(inst, Path(args.backup))
    if as_json:
        return emit_success("instance restore", result, as_json=True)
    text = (
        f"Restored {len(result['restored'])} JAR(s) into '{result['instance']}'; "
        f"moved aside: {', '.join(result['movedAside']) or '(none)'}"
    )
    return emit_success("instance restore", result, text=text)


def _handle_launch(args: argparse.Namespace) -> int:
    as_json = bool(getattr(args, "json", False))
    repo_root, prism_root, shadow_ws = _resolve_cli_roots(
        args, require_repo=False, ensure_shadow=not bool(args.dry_run)
    )
    inst = resolve_instance(args.id, prism_root=prism_root, shadow_workspace=shadow_ws)
    result = launch_instance(
        inst,
        prism_root=prism_root,
        shadow_workspace=shadow_ws,
        repo_root=repo_root,
        prism_launcher=args.prism_launcher,
        offline_name=args.offline_name or "",
        server=args.server or "",
        wait_seconds=int(args.wait_seconds),
        dry_run=bool(args.dry_run),
    )
    if as_json:
        return emit_success("instance launch", result, as_json=True)
    if result["alreadyRunning"]:
        text = f"Instance '{result['instance']}' is already running (PID {result['gameProcessId']})."
    elif result["dryRun"]:
        text = f"[dry-run] Would launch '{result['instance']}' via {result['prismLauncher']} {' '.join(result['arguments'])}"
    else:
        text = (
            f"Submitted Prism launch for '{result['instance']}' "
            f"(launcher PID {result['requestProcessId']}, game PID {result['gameProcessId'] or 'pending'})."
        )
    return emit_success("instance launch", result, text=text)


def _handle_ready(args: argparse.Namespace) -> int:
    as_json = bool(getattr(args, "json", False))
    repo_root, prism_root, shadow_ws = _resolve_cli_roots(args, require_repo=False, ensure_shadow=True)
    inst = resolve_instance(args.id, prism_root=prism_root, shadow_workspace=shadow_ws)

    create_opts: dict[str, Any] | None = None
    if args.create_world_options:
        if not args.create_world:
            raise UsageError("--create-world-options requires --create-world.")
        try:
            parsed = json.loads(args.create_world_options)
        except json.JSONDecodeError as exc:
            raise UsageError(f"Invalid --create-world-options JSON: {exc}") from exc
        if not isinstance(parsed, dict):
            raise UsageError("--create-world-options must be a JSON object.")
        create_opts = _validate_create_world_options(parsed)

    result = _ready_instance(
        inst,
        prism_root=prism_root,
        shadow_workspace=shadow_ws,
        repo_root=repo_root,
        prism_launcher=args.prism_launcher,
        menu_only=bool(args.menu_only),
        world_name=args.world or "",
        world_folder_id=args.world_folder_id or "",
        world_index=args.world_index,
        create_world_name=args.create_world or "",
        create_world_options=create_opts,
        timeout_seconds=int(args.timeout),
        skip_observe=bool(getattr(args, "no_observe", False)),
    )
    if as_json:
        return emit_success("instance ready", result, as_json=True)
    r = result["ready"]
    text = (
        f"Instance '{result['instance']}' ready "
        f"(launched={result['launched']}, playerPresent={r['playerPresent']}, "
        f"dimension={r['dimension'] or '-'}, screen={r['screen'] or '-'})"
    )
    if result.get("observationWarning"):
        text += f" [observe warning: {result['observationWarning']}]"
    return emit_success("instance ready", result, text=text)


def _handle_quit(args: argparse.Namespace) -> int:
    as_json = bool(getattr(args, "json", False))
    _, prism_root, shadow_ws = _resolve_cli_roots(args, require_repo=False)
    inst = resolve_instance(args.id, prism_root=prism_root, shadow_workspace=shadow_ws)
    result = quit_instance(
        inst,
        prism_root=prism_root,
        shadow_workspace=shadow_ws,
        timeout_seconds=int(args.timeout),
        expected_pid=int(args.expected_pid or 0),
        expected_start_time=args.expected_start_time,
    )
    if not result["exited"]:
        raise CmaError(
            f"Instance '{result['instance']}' (PID {result['pid']}) did not exit ({result['reason']}).",
            code=str(result["reason"]),
            details=result,
        )
    if as_json:
        return emit_success("instance quit", result, as_json=True)
    text = (
        f"Instance '{result['instance']}' quit succeeded "
        f"(pid={result['pid']}, reason={result['reason']}, retried={result['retried']}, "
        f"clientDisposition={result['clientDisposition']})."
    )
    return emit_success("instance quit", result, text=text)


def _handle_new_world(args: argparse.Namespace) -> int:
    as_json = bool(getattr(args, "json", False))
    world_name = (args.world or "").strip()
    if not world_name:
        raise UsageError("--world must not be empty.")
    instance_ref = (getattr(args, "id", None) or "").strip() or os.environ.get("CMA_DEFAULT_INSTANCE", "").strip()
    if not instance_ref:
        raise UsageError(
            "Specify --id <instance> or set CMA_DEFAULT_INSTANCE before running `cma instance new-world`.",
            code="missing_instance_id",
        )
    timeout_val = int(args.timeout)
    if timeout_val < 10 or timeout_val > 7200:
        raise UsageError("--timeout must be between 10 and 7200 seconds.")
    repo_root, prism_root, shadow_ws = _resolve_cli_roots(args, require_repo=False, ensure_shadow=True)
    inst = resolve_instance(instance_ref, prism_root=prism_root, shadow_workspace=shadow_ws)

    ready_res = _ready_instance(
        inst,
        prism_root=prism_root,
        shadow_workspace=shadow_ws,
        repo_root=repo_root,
        create_world_name=world_name,
        create_world_options={"worldType": "flat", "gameMode": "creative", "cheats": True},
        timeout_seconds=timeout_val,
    )

    if args.no_world_defaults:
        result = {
            "instanceId": inst["instanceId"],
            "instance": inst["name"],
            "world": world_name,
            "worldDefaults": "skipped",
            "failed": [],
            "launched": ready_res["launched"],
            "launchedProcess": ready_res["launchedProcess"],
            "createdWorld": ready_res["createdWorld"],
        }
        return emit_success(
            "instance new-world",
            result,
            as_json=as_json,
            text=f"Created creative superflat world '{world_name}' on '{inst['name']}' (world defaults skipped).",
        )

    _, client = _open_bridge_client(
        inst["instanceId"], prism_root=prism_root, shadow_workspace=shadow_ws
    )

    def _run_cmd(cmd: str) -> bool:
        try:
            res = _call_bridge_action(client, "command", {"command": cmd}, timeout_ticks=200, wall_timeout=60)
            st, _, _ = _extract_action_status(res)
            return st == "SUCCEEDED"
        except Exception:
            return False

    failed: list[str] = []
    for alternatives in _WORLD_DEFAULT_RULES:
        applied = False
        for attempt in range(10):
            for cmd in alternatives:
                if _run_cmd(cmd):
                    applied = True
                    break
            if applied:
                break
            if attempt < 9:
                time.sleep(3.0)
        if not applied:
            failed.append(alternatives[0])

    for opt_cmd in _WORLD_OPTIONAL_RULES:
        _run_cmd(opt_cmd)

    result = {
        "instanceId": inst["instanceId"],
        "instance": inst["name"],
        "world": world_name,
        "worldDefaults": "partial" if failed else "applied",
        "failed": failed,
        "launched": ready_res["launched"],
        "launchedProcess": ready_res["launchedProcess"],
        "createdWorld": ready_res["createdWorld"],
    }
    if failed:
        raise CmaError(
            f"Created world '{world_name}', but failed to apply rules: {', '.join(failed)}",
            code="world_defaults_partial",
            details=result,
        )
    return emit_success(
        "instance new-world",
        result,
        as_json=as_json,
        text=f"Created creative superflat world '{world_name}' on '{inst['name']}' with standard test-world rules.",
    )


def _handle_join(args: argparse.Namespace) -> int:
    as_json = bool(getattr(args, "json", False))
    validate_private_server_address(args.address)
    ids = [part.strip() for part in (args.ids or "").split(",") if part.strip()]
    if not ids:
        raise UsageError("--ids must contain at least one instance ID or name.")
    stagger = int(args.stagger)
    timeout = int(args.timeout)
    if stagger < 0:
        raise UsageError("--stagger must be 0 or greater.")
    if timeout < 10:
        raise UsageError("--timeout must be at least 10 seconds.")

    _, prism_root, shadow_ws = _resolve_cli_roots(args, require_repo=False)
    # Pre-resolve all instances so invalid names fail fast before connecting any client.
    resolved_list = [resolve_instance(ref, prism_root=prism_root, shadow_workspace=shadow_ws) for ref in ids]

    results: list[dict[str, Any]] = []
    for idx, inst in enumerate(resolved_list):
        if idx > 0 and stagger > 0:
            time.sleep(float(stagger))

        # Wait for bridge responsiveness up to `timeout` using short socket probes (<= 5s).
        client: Any = None
        deadline = time.monotonic() + timeout
        next_full_resolve = 0.0
        while True:
            now = time.monotonic()
            probe_timeout = min(5.0, max(1.0, deadline - now))
            allow_full = now >= next_full_resolve
            if allow_full:
                next_full_resolve = now + 3.0
            probed = _probe_instance_bridge(
                inst,
                prism_root=prism_root,
                shadow_workspace=shadow_ws,
                socket_timeout=probe_timeout,
                allow_full_resolve=allow_full,
            )
            if probed is not None:
                _, cand_client, _ = probed
                if hasattr(cand_client, "socket_timeout"):
                    cand_client.socket_timeout = 35.0
                client = cand_client
                break
            if time.monotonic() >= deadline:
                break
            time.sleep(min(1.0, max(0.1, deadline - time.monotonic())))

        if client is None:
            results.append(
                {
                    "instanceId": inst["instanceId"],
                    "instance": inst["name"],
                    "joined": False,
                    "message": "The CMA bridge did not answer before timeout.",
                    "disconnect": "",
                }
            )
            continue

        timeout_ticks = min(144000, max(200, timeout * 20))
        try:
            res = _call_bridge_action(
                client,
                "screen.connect",
                {"address": args.address, "waitForWorld": True, "timeoutTicks": timeout_ticks},
                timeout_ticks=timeout_ticks,
                wall_timeout=timeout + 30,
            )
            st, msg, data = _extract_action_status(res)
            wait_world_raw = data.get("wait.world") or data.get("wait_world")
            wait_world = wait_world_raw if isinstance(wait_world_raw, dict) else {}
            disconnect = str(wait_world.get("disconnect") or "")
            results.append(
                {
                    "instanceId": inst["instanceId"],
                    "instance": inst["name"],
                    "joined": st == "SUCCEEDED",
                    "message": msg or st,
                    "disconnect": disconnect,
                }
            )
        except Exception as exc:
            results.append(
                {
                    "instanceId": inst["instanceId"],
                    "instance": inst["name"],
                    "joined": False,
                    "message": str(exc),
                    "disconnect": "",
                }
            )

    report = {
        "address": args.address,
        "staggerSeconds": stagger,
        "results": results,
    }
    if any(not r["joined"] for r in results):
        raise CmaError(
            "One or more clients failed to join the server.",
            code="join_failed",
            details=report,
        )
    if as_json:
        return emit_success("instance join", report, as_json=True)
    lines = [f"Joined {len(results)} client(s) to {args.address}:"]
    for r in results:
        lines.append(f"  - {r['instance']} ({r['instanceId']}): ok ({r['message']})")
    return emit_success("instance join", report, text="\n".join(lines))


# --- Dev-client (Gradle runClient / edition runClient) wrapper ---

_DEVRUN_LOADERS = frozenset({"", "fabric", "forge", "neoforge"})


def _read_bridge_toml_safe(toml_path: Path) -> dict[str, Any]:
    try:
        return read_bridge_toml(toml_path)
    except (OSError, UnicodeDecodeError, ValueError, CmaError) as exc:
        return {
            "configured": toml_path.exists(),
            "enabled": False,
            "port": 0,
            "autoArmOnStart": False,
            "allowMultiplayerControl": False,
            "suppressMouseGrab": False,
            "allowBackgroundControl": False,
            "error": str(exc),
        }


def _is_loopback_port_listening(port: int, timeout: float = 0.5) -> bool:
    if port <= 0 or port > 65535:
        return False
    try:
        with socket.create_connection(("127.0.0.1", port), timeout=timeout):
            return True
    except OSError:
        return False


def _resolve_devrun_context(
    args: argparse.Namespace,
    *,
    ensure_shadow: bool = False,
) -> tuple[Path, Path, str, str, Path | None, Path | None]:
    repo_root, _, shadow_ws = _resolve_cli_roots(args, require_repo=False, ensure_shadow=ensure_shadow)
    project_arg = (getattr(args, "project", None) or "").strip()
    edition_arg = (getattr(args, "edition", None) or "").strip()
    loader_arg = (getattr(args, "loader", None) or "").strip().lower()
    task_arg = (getattr(args, "task", None) or "").strip()
    run_dir_arg = (getattr(args, "run_dir", None) or "").strip()

    if loader_arg not in _DEVRUN_LOADERS:
        raise UsageError(f"Unsupported --loader '{loader_arg}'; choose fabric, forge, or neoforge.")

    if project_arg and edition_arg:
        raise UsageError("Specify either --project or --edition, not both.")

    if project_arg:
        project_root = Path(os.path.abspath(str(Path(project_arg).expanduser())))
        assert_no_reparse_components(project_root)
        if not project_root.is_dir():
            raise UsageError(f"Gradle project directory does not exist: {project_root}", code="devrun_project_missing")
    elif edition_arg:
        if repo_root is None:
            raise UsageError(
                "--edition requires a CMA repository checkout (pass --repo or --project).",
                code="repo_required",
            )
        editions_root = Path(os.path.abspath(str(repo_root / "editions")))
        if "/" in edition_arg or "\\" in edition_arg or edition_arg in {".", ".."}:
            raise UsageError(f"Invalid --edition name: '{edition_arg}'", code="invalid_edition")
        project_root = assert_path_within(editions_root, editions_root / edition_arg)
        if not project_root.is_dir():
            raise UsageError(f"Edition directory does not exist: {project_root}", code="devrun_edition_missing")
    else:
        if repo_root is None:
            raise UsageError(
                "Specify --project <dir>, --edition <name>, or run inside a CMA repository checkout.",
                code="repo_required",
            )
        project_root = Path(os.path.abspath(str(repo_root)))

    subproject_dir = (project_root / loader_arg) if loader_arg else None
    has_loader_subproject = bool(subproject_dir is not None and subproject_dir.is_dir())

    if task_arg:
        gradle_task = task_arg
    elif loader_arg and has_loader_subproject:
        gradle_task = f":{loader_arg}:runClient"
    else:
        gradle_task = "runClient"

    if run_dir_arg:
        run_dir = Path(os.path.abspath(str(Path(run_dir_arg).expanduser())))
    elif loader_arg and has_loader_subproject:
        run_dir = Path(os.path.abspath(str(project_root / loader_arg / "run")))
    else:
        run_dir = Path(os.path.abspath(str(project_root / "run")))
    assert_no_reparse_components(run_dir)

    return project_root, run_dir, gradle_task, loader_arg, repo_root, shadow_ws


def _find_devrun_gradle_wrapper(project_root: Path, repo_root: Path | None) -> Path:
    wrapper_name = "gradlew.bat" if is_windows() else "gradlew"
    candidates = [project_root / wrapper_name]
    if repo_root is not None:
        root_cand = Path(os.path.abspath(str(repo_root))) / wrapper_name
        if os.path.normcase(str(root_cand)) != os.path.normcase(str(candidates[0])):
            candidates.append(root_cand)
    for cand in candidates:
        if cand.is_file():
            if not is_windows() and not os.access(str(cand), os.X_OK):
                raise UsageError(
                    f"Gradle wrapper is not executable: {cand} (run `chmod +x` first).",
                    code="gradle_wrapper_not_executable",
                )
            return cand
    raise UsageError(
        f"Gradle wrapper '{wrapper_name}' not found under {project_root}.",
        code="gradle_wrapper_missing",
    )


def _find_devrun_processes(
    run_dir: Path,
    shadow_workspace: Path | None = None,
    *,
    strict: bool = False,
) -> list[dict[str, Any]]:
    candidates = list_candidate_processes(strict=strict)
    target_norm = comparable_directory(run_dir)
    win = is_windows()
    found: dict[int, dict[str, Any]] = {}

    for proc in candidates:
        method = ""
        if matches_game_dir(proc.command_line, run_dir):
            method = "gameDir"
        elif not win and Path(f"/proc/{proc.pid}/cwd").exists():
            try:
                cwd_target = comparable_directory(os.readlink(f"/proc/{proc.pid}/cwd"))
                if cwd_target and cwd_target == target_norm:
                    method = "procCwd"
            except OSError:
                pass
        if not method and target_norm:
            haystack = proc.command_line.replace("/", "\\").lower() if win else proc.command_line
            idx = haystack.find(target_norm)
            if idx >= 0:
                before_ok = (idx == 0) or (haystack[idx - 1] in ' \t\r\n"\'=;:')
                end = idx + len(target_norm)
                after_ok = (end >= len(haystack)) or (haystack[end] in ' \t\r\n"\'\\/')
                if before_ok and after_ok:
                    method = "cmdRunDir"
        if method:
            found[proc.pid] = {
                "pid": proc.pid,
                "imageName": image_base_name(proc.name),
                "startTimeUtc": format_iso_utc(proc.start_time_utc),
                "method": method,
            }

    reg = read_cma_runtime_registry(run_dir, shadow_workspace=shadow_workspace)
    reg_pid = int(reg.get("processId") or 0) if (reg is not None and "processId" in reg) else 0
    if reg_pid > 0 and reg_pid not in found:
        match = resolve_game_process(
            run_dir,
            processes=candidates,
            registry_pid=reg_pid,
            registry_started_at=str(reg.get("processStartedAt") or ""),
            registry_updated_at=str(reg.get("updatedAt") or ""),
        )
        if match.running and match.pid > 0:
            found[match.pid] = {
                "pid": match.pid,
                "imageName": match.image_name,
                "startTimeUtc": format_iso_utc(match.start_time_utc),
                "method": match.method,
            }

    return [found[pid] for pid in sorted(found)]


def _handle_devrun_status(args: argparse.Namespace) -> int:
    as_json = bool(getattr(args, "json", False))
    project_root, run_dir, gradle_task, loader, _, shadow_ws = _resolve_devrun_context(args)
    bridge_cfg = _read_bridge_toml_safe(run_dir / "config" / "cma" / "cma-client.toml")
    procs = _find_devrun_processes(run_dir, shadow_workspace=shadow_ws, strict=False)
    port = int(bridge_cfg.get("port") or 0)
    listening = bool(bridge_cfg.get("enabled")) and _is_loopback_port_listening(port)
    reg = read_cma_runtime_registry(run_dir, shadow_workspace=shadow_ws)
    payload = {
        "projectRoot": str(project_root),
        "loader": loader or None,
        "task": gradle_task,
        "runDirectory": str(run_dir),
        "running": len(procs) > 0,
        "pids": [p["pid"] for p in procs],
        "processes": procs,
        "bridge": bridge_cfg,
        "bridgeListening": listening,
        "cmaRuntime": reg,
        "cmaJars": _list_installed_cma_jars(run_dir),
    }
    if as_json:
        return emit_success("instance devrun status", payload, as_json=True)
    state = f"running (PIDs: {', '.join(str(p) for p in payload['pids'])})" if payload["running"] else "stopped"
    lines = [
        f"Project  : {project_root}",
        f"Task     : {gradle_task}",
        f"RunDir   : {run_dir}",
        f"Process  : {state}",
        f"Bridge   : enabled={bridge_cfg.get('enabled')} port={port} listening={listening}",
        f"CMA JARs : {', '.join(payload['cmaJars']) if payload['cmaJars'] else '(none)'}",
    ]
    return emit_success("instance devrun status", payload, text="\n".join(lines))


def _handle_devrun_launch(args: argparse.Namespace) -> int:
    as_json = bool(getattr(args, "json", False))
    wait_seconds = int(getattr(args, "wait_seconds", 0) or 0)
    if wait_seconds < 0 or wait_seconds > 1800:
        raise UsageError("--wait-seconds must be between 0 and 1800.")
    dry_run = bool(getattr(args, "dry_run", False))

    project_root, run_dir, gradle_task, loader, repo_root, shadow_ws = _resolve_devrun_context(
        args, ensure_shadow=not dry_run
    )
    procs = _find_devrun_processes(run_dir, shadow_workspace=shadow_ws, strict=False)
    if procs:
        pids_str = ", ".join(str(p["pid"]) for p in procs)
        raise SafetyError(
            f"Dev client for {run_dir} is already running (PID {pids_str}); run `cma instance devrun stop` first.",
            code="devrun_already_running",
        )

    wrapper = _find_devrun_gradle_wrapper(project_root, repo_root)
    argv = [str(wrapper), "-p", str(project_root), gradle_task, "--no-daemon"]
    bridge_cfg = _read_bridge_toml_safe(run_dir / "config" / "cma" / "cma-client.toml")
    port = int(bridge_cfg.get("port") or 0)

    if dry_run:
        payload = {
            "projectRoot": str(project_root),
            "loader": loader or None,
            "task": gradle_task,
            "runDirectory": str(run_dir),
            "command": argv,
            "bridgePort": port if bridge_cfg.get("enabled") else 0,
            "dryRun": True,
        }
        if as_json:
            return emit_success("instance devrun launch", payload, as_json=True)
        return emit_success(
            "instance devrun launch",
            payload,
            text=f"[dry-run] Would launch dev client via {' '.join(argv)}",
        )

    safe_shadow_ws = (
        ensure_shadow_workspace_for_write(shadow_ws, repo_root=repo_root)
        if shadow_ws is not None
        else None
    )
    log_dir = (
        (safe_shadow_ws / "logs" / "devrun")
        if safe_shadow_ws is not None
        else (project_root / "build" / "cma-devrun")
    )
    assert_no_reparse_components(log_dir)
    log_tag = f"devrun-{loader or 'root'}-runClient"
    launcher_pid, launch_log = spawn_detached(argv, log_dir=log_dir, log_name=log_tag, cwd=project_root)
    launcher_live = get_live_pid_info(launcher_pid)
    launcher_start = launcher_live.start_time_utc if launcher_live is not None else None

    listening = False
    detected: list[dict[str, Any]] = []
    if wait_seconds > 0:
        deadline = time.monotonic() + wait_seconds
        while True:
            if bridge_cfg.get("enabled") and port > 0:
                listening = _is_loopback_port_listening(port, timeout=0.5)
            detected = _find_devrun_processes(run_dir, shadow_workspace=shadow_ws, strict=False)
            if listening or (detected and not (bridge_cfg.get("enabled") and port > 0)):
                break
            if not is_same_process_alive(launcher_pid, launcher_start) and not detected:
                raise CmaError(
                    f"Gradle devrun launcher (PID {launcher_pid}) exited before client became ready; see {launch_log}",
                    code="devrun_launch_failed",
                    details={"launcherPid": launcher_pid, "launchLog": str(launch_log) if launch_log else None},
                )
            if time.monotonic() >= deadline:
                raise CmaError(
                    f"Timed out after {wait_seconds}s waiting for dev client ({gradle_task}); see {launch_log}",
                    code="devrun_launch_timeout",
                    details={"launcherPid": launcher_pid, "launchLog": str(launch_log) if launch_log else None},
                )
            time.sleep(min(1.0, max(0.2, deadline - time.monotonic())))

    payload = {
        "projectRoot": str(project_root),
        "loader": loader or None,
        "task": gradle_task,
        "runDirectory": str(run_dir),
        "command": argv,
        "launcherPid": launcher_pid,
        "launchLog": str(launch_log) if launch_log else None,
        "bridgePort": port if bridge_cfg.get("enabled") else 0,
        "bridgeListening": listening,
        "gamePids": [p["pid"] for p in detected],
        "dryRun": False,
    }
    if as_json:
        return emit_success("instance devrun launch", payload, as_json=True)
    text = (
        f"Launched dev client `{gradle_task}` (launcher PID {launcher_pid}, "
        f"game PIDs={payload['gamePids'] or 'pending'}, log={launch_log})"
    )
    return emit_success("instance devrun launch", payload, text=text)


def _handle_devrun_stop(args: argparse.Namespace) -> int:
    as_json = bool(getattr(args, "json", False))
    timeout_seconds = int(getattr(args, "timeout", 60) or 60)
    if timeout_seconds < 1 or timeout_seconds > 600:
        raise UsageError("--timeout must be between 1 and 600 seconds.")

    project_root, run_dir, gradle_task, loader, _, shadow_ws = _resolve_devrun_context(args)
    procs = _find_devrun_processes(run_dir, shadow_workspace=shadow_ws, strict=False)
    if not procs:
        payload = {
            "projectRoot": str(project_root),
            "loader": loader or None,
            "task": gradle_task,
            "runDirectory": str(run_dir),
            "exited": True,
            "alreadyClosed": True,
            "pids": [],
            "stillRunning": [],
            "clientDisposition": "closed",
        }
        if as_json:
            return emit_success("instance devrun stop", payload, as_json=True)
        return emit_success("instance devrun stop", payload, text=f"Dev client for {run_dir} is already stopped.")

    errors: list[str] = []
    bridge_quit_sent = False
    bridge_cfg = _read_bridge_toml_safe(run_dir / "config" / "cma" / "cma-client.toml")
    port = int(bridge_cfg.get("port") or 0)
    token_file = run_dir / "config" / "cma" / "bridge-token.txt"
    if bridge_cfg.get("enabled") and port > 0 and token_file.is_file():
        try:
            _, client = _open_bridge_client(
                "devrun",
                prism_root=project_root,
                shadow_workspace=shadow_ws,
                socket_timeout=10.0,
                base_url=f"http://127.0.0.1:{port}",
                token_file=token_file,
            )
            res = _call_bridge_action(client, "client.quit", {}, timeout_ticks=200, wall_timeout=30)
            st, msg, _ = _extract_action_status(res)
            if not st or st == "SUCCEEDED":
                bridge_quit_sent = True
            else:
                errors.append(msg or f"client.quit returned {st}")
        except Exception as exc:
            errors.append(str(exc))

    # Graceful WM_CLOSE fallback on Windows only when bridge quit was not sent (NEVER force-kill).
    window_close_pids: list[int] = []
    game_pattern = get_game_image_pattern()
    if not bridge_quit_sent and is_windows():
        for proc in procs:
            pid = int(proc["pid"])
            start_dt = parse_utc_timestamp(proc.get("startTimeUtc"))
            live = get_live_pid_info(pid)
            if live is None:
                continue
            if game_pattern and not re.search(game_pattern, image_base_name(live.name), re.IGNORECASE):
                continue
            if start_dt is not None and not is_same_process_alive(pid, start_dt):
                continue
            if close_main_window(pid):
                window_close_pids.append(pid)

    deadline = time.monotonic() + float(timeout_seconds)
    still_running: list[int] = []
    for proc in procs:
        pid = int(proc["pid"])
        start_dt = parse_utc_timestamp(proc.get("startTimeUtc"))
        remaining_s = max(0.0, deadline - time.monotonic())
        if not wait_for_process_exit(pid, start_dt, timeout_seconds=remaining_s):
            still_running.append(pid)

    exited = len(still_running) == 0
    payload = {
        "projectRoot": str(project_root),
        "loader": loader or None,
        "task": gradle_task,
        "runDirectory": str(run_dir),
        "exited": exited,
        "alreadyClosed": False,
        "pids": [int(p["pid"]) for p in procs],
        "stillRunning": still_running,
        "bridgeQuitSent": bridge_quit_sent,
        "windowClosePids": window_close_pids,
        "clientDisposition": "closed" if exited else None,
    }
    if errors:
        payload["errors"] = list(dict.fromkeys(errors))
    if not exited:
        raise CmaError(
            f"Dev client for {run_dir} did not exit within {timeout_seconds}s (still running: {still_running}).",
            code="devrun_still_running",
            details=payload,
        )
    if as_json:
        return emit_success("instance devrun stop", payload, as_json=True)
    return emit_success(
        "instance devrun stop",
        payload,
        text=f"Stopped dev client for {run_dir} (PIDs: {payload['pids']}).",
    )


def _add_devrun_target_flags(parser: argparse.ArgumentParser) -> None:
    parser.add_argument("--project", default="", help="Gradle project root directory (defaults to CMA repo root).")
    parser.add_argument("--edition", default="", help="Edition folder name under <repo>/editions/ (e.g. 1.21.1, minecraft-26.1).")
    parser.add_argument("--loader", default="", choices=["", "fabric", "forge", "neoforge"], help="Optional loader subproject (fabric, forge, neoforge).")
    parser.add_argument("--task", default="", help="Override Gradle task (default: :<loader>:runClient or runClient).")
    parser.add_argument("--run-dir", default="", help="Override Minecraft run directory (default: <project>[/<loader>]/run).")


# --- Argument registration ---


def _add_common_flags(parser: argparse.ArgumentParser) -> None:
    parser.add_argument("--json", action="store_true", default=argparse.SUPPRESS, help="Emit structured JSON envelope.")
    parser.add_argument("--repo", default=argparse.SUPPRESS, help="Override CMA repository root.")
    parser.add_argument("--prism", default=argparse.SUPPRESS, help="Override Prism Launcher data root.")
    parser.add_argument("--shadow", default=argparse.SUPPRESS, help="Override external shadow workspaces root.")


def register_instance(subparsers: argparse._SubParsersAction) -> None:
    """Register `cma instance <op>` subcommands."""
    inst_parser = subparsers.add_parser(
        "instance",
        help="Discover, inspect, install mods into, launch, ready, quit, and join Prism Launcher instances.",
        description=(
            "Manage Prism Launcher Minecraft instances safely.\n\n"
            "Exit codes: 0=ok, 1=error, 2=usage/safety refused, 3=bridge error."
        ),
        epilog="Example: cma instance list --json",
        formatter_class=argparse.RawDescriptionHelpFormatter,
    )
    inst_sub = inst_parser.add_subparsers(dest="instance_op", metavar="<op>")
    inst_parser.set_defaults(
        handler=lambda _a: (_raise_missing_op(inst_parser)),
        command="instance",
    )

    # list
    p_list = inst_sub.add_parser(
        "list",
        help="List all Prism instances with live JVM and bridge config status.",
        description="Discover all Prism Launcher instances under prismlauncher.cfg InstanceDir.",
        epilog="Exit codes: 0=ok, 2=invalid Prism root.\nExample: cma instance list --json",
        formatter_class=argparse.RawDescriptionHelpFormatter,
    )
    _add_common_flags(p_list)
    p_list.set_defaults(handler=_handle_list, command="instance list")

    # Top-level convenience alias `cma instances` -> `cma instance list` (matches MCP `cma_instances`)
    p_top_instances = subparsers.add_parser(
        "instances",
        help="Alias for `cma instance list`: list all Prism instances with live JVM and bridge config status.",
        description="Discover all Prism Launcher instances under prismlauncher.cfg InstanceDir (alias for `cma instance list`).",
        epilog="Exit codes: 0=ok, 2=invalid Prism root.\nExample: cma instances --json",
        formatter_class=argparse.RawDescriptionHelpFormatter,
    )
    _add_common_flags(p_top_instances)
    p_top_instances.set_defaults(handler=_handle_list, command="instance list")

    # status
    p_status = inst_sub.add_parser(
        "status",
        help="Show detailed process, runtime registry, bridge config, and world-lock status.",
        description="Inspect one Prism instance by exact folder ID or exact display name.",
        epilog="Exit codes: 0=ok, 2=missing/ambiguous instance.\nExample: cma instance status --id 1.21.1-fabric --json",
        formatter_class=argparse.RawDescriptionHelpFormatter,
    )
    p_status.add_argument("--id", "--instance", dest="id", required=True, help="Exact Prism folder ID or display name.")
    _add_common_flags(p_status)
    p_status.set_defaults(handler=_handle_status, command="instance status")

    # install (alias: install-mod)
    p_install = inst_sub.add_parser(
        "install",
        aliases=["install-mod"],
        help="Install a mod JAR (or auto-matched CMA edition) into a stopped instance with backup & SHA-256 verification.",
        description=(
            "Safely install a mod JAR into an instance's mods/ folder.\n"
            "Safety gates: refuses running clients, refuses *-slim.jar, checks loader/MC fit (unless --force),\n"
            "backs up replaced JARs to mods/.cma-backups/<UTC>/ with restore.json, and rolls back on failure."
        ),
        epilog=(
            "Exit codes: 0=ok, 1=copy/hash failure, 2=usage or safety refusal.\n"
            "Example: cma instance install --id 1.21.1-fabric --auto --dry-run"
        ),
        formatter_class=argparse.RawDescriptionHelpFormatter,
    )
    p_install.add_argument(
        "--id",
        "--ids",
        "--instance",
        dest="id",
        required=True,
        help="Prism folder ID(s) or display name(s), comma-separated for multi-instance install.",
    )
    src_group = p_install.add_mutually_exclusive_group(required=True)
    src_group.add_argument("--jar", help="Path to the mod JAR to install (refuses *-slim.jar).")
    src_group.add_argument("--auto", action="store_true", help="Select hash-verified CMA JAR from updates/manifest.json.")
    p_install.add_argument("--match", default="", help="Optional glob for replaced JARs (refuses >1 mod or different modId).")
    p_install.add_argument("--allow-different-mod-id", action="store_true", help="Allow --match to replace a different modId.")
    p_install.add_argument("--force", action="store_true", help="Install even when JAR loader/MC range mismatches instance.")
    p_install.add_argument("--dry-run", action="store_true", help="Plan the install without modifying mods/.")
    _add_common_flags(p_install)
    p_install.set_defaults(handler=_handle_install, command="instance install")

    # restore
    p_restore = inst_sub.add_parser(
        "restore",
        help="Restore a previous `cma instance install` backup with SHA-256 verification.",
        description=(
            "Revert an earlier install using its mods/.cma-backups/<UTC>/ directory (requires restore.json).\n"
            "Safety gates: refuses running clients, verifies backup instance ID and every SHA-256 before moving files."
        ),
        epilog=(
            "Exit codes: 0=ok, 1=restore failure, 2=usage or safety refusal.\n"
            "Example: cma instance restore --id 1.21.1-fabric --backup <mods>/.cma-backups/20261205T120000000Z"
        ),
        formatter_class=argparse.RawDescriptionHelpFormatter,
    )
    p_restore.add_argument("--id", "--instance", dest="id", required=True, help="Exact Prism folder ID or display name.")
    p_restore.add_argument("--backup", required=True, help="Path to backup directory containing restore.json.")
    _add_common_flags(p_restore)
    p_restore.set_defaults(handler=_handle_restore, command="instance restore")

    # launch
    p_launch = inst_sub.add_parser(
        "launch",
        help="Launch a Prism instance detached with PrismLauncher-0.log fast-fail.",
        description=(
            "Spawn Prism Launcher detached via `--dir <prismRoot> --launch <folderId>`.\n"
            "When --wait-seconds > 0, polls until the JVM starts or fails fast on PrismLauncher-0.log launch errors."
        ),
        epilog=(
            "Exit codes: 0=ok, 1=Prism launch error, 2=invalid args or missing Prism.\n"
            "Example: cma instance launch --id 1.21.1-fabric --wait-seconds 60"
        ),
        formatter_class=argparse.RawDescriptionHelpFormatter,
    )
    p_launch.add_argument("--id", "--instance", dest="id", required=True, help="Exact Prism folder ID or display name.")
    p_launch.add_argument("--offline-name", default="", help="Offline Minecraft username (3-16 [A-Za-z0-9_]).")
    p_launch.add_argument("--server", default="", help="Optional server address passed to Prism --server.")
    p_launch.add_argument("--wait-seconds", type=int, default=0, help="Seconds to wait for JVM detection (default: 0, max: 1800).")
    p_launch.add_argument("--prism-launcher", default="", help="Optional explicit path to Prism Launcher executable.")
    p_launch.add_argument("--dry-run", action="store_true", help="Show launch arguments without spawning Prism.")
    _add_common_flags(p_launch)
    p_launch.set_defaults(handler=_handle_launch, command="instance launch")

    # ready
    p_ready = inst_sub.add_parser(
        "ready",
        help="Launch if stopped, wait for live CMA bridge, and optionally enter or create a world.",
        description=(
            "Bring an instance to a ready state: launches if stopped, waits for live bridge /v1/status,\n"
            "and by default enters the sole singleplayer world (or use --menu-only / --world / --world-folder-id / --create-world)."
        ),
        epilog=(
            "Exit codes: 0=ok, 1=launch failed, 2=usage/safety error, 3=bridge timeout/action error.\n"
            "Example: cma instance ready --id 1.21.1-fabric --menu-only --timeout 300"
        ),
        formatter_class=argparse.RawDescriptionHelpFormatter,
    )
    p_ready.add_argument("--id", "--instance", dest="id", required=True, help="Exact Prism folder ID or display name.")
    world_grp = p_ready.add_mutually_exclusive_group()
    world_grp.add_argument("--menu-only", action="store_true", help="Stop at the title/current menu without entering a world.")
    world_grp.add_argument("--world", default="", help="Displayed singleplayer world name to enter.")
    world_grp.add_argument("--world-folder-id", default="", help="Exact saves/ folder ID of the world to enter.")
    world_grp.add_argument("--world-index", type=int, default=None, help="0-based index of the singleplayer world to enter.")
    world_grp.add_argument("--create-world", default="", help="Create and enter a new singleplayer world from the title screen.")
    p_ready.add_argument(
        "--create-world-options",
        default="",
        help="Optional JSON object (gameMode, worldType, cheats, generateStructures, seed) for screen.create_world.",
    )
    p_ready.add_argument("--timeout", type=int, default=300, help="Timeout in seconds for bridge/world readiness (default: 300, max: 7200).")
    p_ready.add_argument(
        "--no-observe",
        action="store_true",
        help="Skip GPU framebuffer observation capture and inspect semantic screen/player state instead.",
    )
    p_ready.add_argument("--prism-launcher", default="", help="Optional explicit path to Prism Launcher executable.")
    _add_common_flags(p_ready)
    p_ready.set_defaults(handler=_handle_ready, command="instance ready")

    # quit
    p_quit = inst_sub.add_parser(
        "quit",
        help="Gracefully quit a running client via client.quit (never force-kills).",
        description=(
            "Send standalone `client.quit` via the CMA bridge, verify exact PID+start-time exit, retry once,\n"
            "and fall back to Win32 WM_CLOSE only when no bridge is reachable. NEVER force-kills."
        ),
        epilog=(
            "Exit codes: 0=exited or already closed, 1=still running or identity mismatch, 2=usage error.\n"
            "Example: cma instance quit --id 1.21.1-fabric --timeout 60 --json"
        ),
        formatter_class=argparse.RawDescriptionHelpFormatter,
    )
    p_quit.add_argument("--id", "--instance", dest="id", required=True, help="Exact Prism folder ID or display name.")
    p_quit.add_argument("--timeout", type=int, default=60, help="Seconds to wait for exit per attempt (default: 60).")
    p_quit.add_argument("--expected-pid", type=int, default=0, help="Require running client to match this exact PID.")
    p_quit.add_argument("--expected-start-time", default=None, help="Require running client to match this ISO-8601 UTC start time.")
    _add_common_flags(p_quit)
    p_quit.set_defaults(handler=_handle_quit, command="instance quit")

    # new-world
    p_newworld = inst_sub.add_parser(
        "new-world",
        help="Create a creative superflat test world and apply standard peaceful/noon/clear rules.",
        description=(
            "Launch (if stopped) and create a creative superflat singleplayer world with cheats enabled,\n"
            "then apply peaceful difficulty, daylight/weather cycle off, noon, and clear weather."
        ),
        epilog=(
            "Exit codes: 0=ok, 1=rule application partial, 2=safety/usage error, 3=bridge error.\n"
            "Example: cma instance new-world --id 1.21.1-fabric --world cma-test"
        ),
        formatter_class=argparse.RawDescriptionHelpFormatter,
    )
    p_newworld.add_argument(
        "--id",
        "--instance",
        dest="id",
        default="",
        help="Exact Prism folder ID or display name (defaults to CMA_DEFAULT_INSTANCE env var).",
    )
    p_newworld.add_argument("--world", required=True, help="Name of the new singleplayer test world.")
    p_newworld.add_argument("--no-world-defaults", action="store_true", help="Skip applying standard peaceful/noon/clear rules.")
    p_newworld.add_argument("--timeout", type=int, default=300, help="Timeout in seconds for ready + world creation (default: 300, max: 7200).")
    _add_common_flags(p_newworld)
    p_newworld.set_defaults(handler=_handle_new_world, command="instance new-world")

    # join
    p_join = inst_sub.add_parser(
        "join",
        help="Sequentially join running clients to a loopback/private local server.",
        description=(
            "Join one or more running clients to a local/private server via `screen.connect waitForWorld=true`.\n"
            "Safety gate: ONLY localhost, loopback, or private RFC1918/local IP addresses are permitted."
        ),
        epilog=(
            "Exit codes: 0=all clients joined, 1=one or more failed, 2=non-private address or invalid args.\n"
            "Example: cma instance join --ids client-a,client-b --address 127.0.0.1:25565 --stagger 15"
        ),
        formatter_class=argparse.RawDescriptionHelpFormatter,
    )
    p_join.add_argument("--ids", required=True, help="Comma-separated Prism instance IDs or display names.")
    p_join.add_argument("--address", required=True, help="Local/private server address (e.g. 127.0.0.1:25565).")
    p_join.add_argument("--stagger", type=int, default=15, help="Seconds to wait between sequential joins (default: 15).")
    p_join.add_argument("--timeout", type=int, default=180, help="Per-client bridge/connect timeout in seconds (default: 180).")
    _add_common_flags(p_join)
    p_join.set_defaults(handler=_handle_join, command="instance join")

    # devrun
    p_devrun = inst_sub.add_parser(
        "devrun",
        help="Launch, inspect, or gracefully stop Gradle runClient / edition runClient dev clients.",
        description=(
            "Wrapper for Gradle `runClient` / edition `:<loader>:runClient` dev clients.\n"
            "Operations: status, launch, stop (alias: quit). NEVER force-kills processes."
        ),
        epilog=(
            "Exit codes: 0=ok, 1=launch/stop failure, 2=usage or safety refusal.\n"
            "Example: cma instance devrun status --edition 1.21.1 --loader fabric --json"
        ),
        formatter_class=argparse.RawDescriptionHelpFormatter,
    )
    devrun_sub = p_devrun.add_subparsers(dest="devrun_op", metavar="<op>")
    p_devrun.set_defaults(
        handler=lambda _a: _raise_missing_devrun_op(p_devrun),
        command="instance devrun",
    )

    p_dr_status = devrun_sub.add_parser(
        "status",
        help="Show dev-client JVM process, bridge config, TCP listener, and CMA JAR status.",
        description="Inspect a Gradle runClient / edition runClient working directory.",
        epilog="Exit codes: 0=ok, 2=invalid project/edition.\nExample: cma instance devrun status --json",
        formatter_class=argparse.RawDescriptionHelpFormatter,
    )
    _add_devrun_target_flags(p_dr_status)
    _add_common_flags(p_dr_status)
    p_dr_status.set_defaults(handler=_handle_devrun_status, command="instance devrun status")

    p_dr_launch = devrun_sub.add_parser(
        "launch",
        help="Launch a Gradle runClient / edition runClient dev client detached.",
        description=(
            "Spawn `./gradlew -p <project> <task> --no-daemon` detached with output logged to disk.\n"
            "Refuses if a dev client is already running for the target run directory."
        ),
        epilog=(
            "Exit codes: 0=ok, 1=launch failure/timeout, 2=already running or invalid args.\n"
            "Example: cma instance devrun launch --edition 1.21.1 --loader fabric --dry-run --json"
        ),
        formatter_class=argparse.RawDescriptionHelpFormatter,
    )
    _add_devrun_target_flags(p_dr_launch)
    p_dr_launch.add_argument("--wait-seconds", type=int, default=0, help="Seconds to wait for bridge/JVM readiness (default: 0, max: 1800).")
    p_dr_launch.add_argument("--dry-run", action="store_true", help="Show the planned Gradle launch command without spawning.")
    _add_common_flags(p_dr_launch)
    p_dr_launch.set_defaults(handler=_handle_devrun_launch, command="instance devrun launch")

    p_dr_stop = devrun_sub.add_parser(
        "stop",
        aliases=["quit"],
        help="Gracefully stop a running Gradle runClient dev client (never force-kills).",
        description=(
            "Stop a running dev client gracefully via CMA bridge `client.quit`, falling back to Win32 WM_CLOSE\n"
            "only when no bridge is reachable. NEVER force-kills."
        ),
        epilog=(
            "Exit codes: 0=stopped or already closed, 1=still running after timeout, 2=invalid args.\n"
            "Example: cma instance devrun stop --edition 1.21.1 --loader fabric --timeout 60 --json"
        ),
        formatter_class=argparse.RawDescriptionHelpFormatter,
    )
    _add_devrun_target_flags(p_dr_stop)
    p_dr_stop.add_argument("--timeout", type=int, default=60, help="Seconds to wait for graceful exit (default: 60, max: 600).")
    _add_common_flags(p_dr_stop)
    p_dr_stop.set_defaults(handler=_handle_devrun_stop, command="instance devrun stop")


def _raise_missing_op(parser: argparse.ArgumentParser) -> int:
    raise UsageError(
        "Missing `cma instance` subcommand. Choose one of: list, status, install, restore, launch, ready, quit, new-world, join, devrun."
    )


def _raise_missing_devrun_op(parser: argparse.ArgumentParser) -> int:
    raise UsageError(
        "Missing `cma instance devrun` subcommand. Choose one of: status, launch, stop."
    )
