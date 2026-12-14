"""Self-install, doctor diagnostics, update feed, package verification, skill install, and redaction."""

from __future__ import annotations

import argparse
import ctypes
import errno
import hashlib
import importlib.util
import json
import os
import re
import shlex
import shutil
import site
import socket
import ssl
import stat
import subprocess
import sys
import sysconfig
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

from .config import (
    assert_no_reparse_components,
    assert_path_within,
    atomic_write_text,
    get_cli_config_path,
    is_cma_repo_root,
    is_reparse_or_symlink,
    is_windows,
    load_cli_config,
    resolve_paths,
    resolve_prism_root,
    resolve_repo_root,
    resolve_shadow_root,
    resolve_shadow_workspace,
    save_cli_config,
)
from .contract import EXIT_FAIL, EXIT_OK, CmaError, SafetyError, UsageError, emit_success
from .instance import get_instances_dir, install_mod_into_instance, resolve_instance
from .process import get_live_pid_info, is_same_process_alive
from .redact import REDACTED, redact_text
from .targets import find_jdks

_NORMALIZED_TEXT_EXTS = frozenset({".json", ".md", ".ps1", ".txt", ".yaml", ".yml"})
_WINDOWS_APPS_PYTHON_RE = re.compile(r"(?i)(?:^|[\\/])microsoft[\\/]windowsapps[\\/]python[^\\/]*$")
_RELEASE_TAG_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._/-]*$")
_PRIVATE_PATHS: tuple[str, ...] = (
    ".cma-local-history",
    ".cma-agent-evidence",
    ".identity-scan",
    "controller-runtime",
    "orchestrator-runtime",
    "campaign-runtime",
    "fast-session-runtime",
    "prism-runtime",
    "instance-runtime",
    "agent-archives/*.zip",
    "agent-archives/index.jsonl",
)
_CONFIG_SECRET_KEY_RE = re.compile(
    r"(?i)(?:token|secret|password|passwd|api[_-]?key|authorization|credential|private[_-]?key)"
)


# --- Tree Fingerprint (byte-for-byte parity with Get-CmaTreeFingerprint in CmaPackage.Common.ps1) ---


def _safe_repo_subpath(repo_root: Path, raw_rel: str, label: str) -> Path:
    """Validate a manifest-relative path stays strictly inside repo_root with no reparse escapes."""
    rel = (raw_rel or "").strip()
    if not rel:
        raise SafetyError(f"Manifest path '{label}' is empty.", code="manifest_invalid")
    if Path(rel).is_absolute():
        raise SafetyError(f"Manifest path '{label}' must be relative: {rel}", code="path_escape")
    repo_abs = Path(os.path.abspath(str(repo_root)))
    candidate = Path(os.path.abspath(str(repo_abs / rel)))
    assert_path_within(repo_abs, candidate)
    if candidate == repo_abs:
        raise SafetyError(f"Manifest path '{label}' cannot target the repository root itself.", code="path_escape")
    return candidate


def _safe_skill_dest(dest_root: Path, raw_name: str, label: str) -> tuple[Path, Path]:
    """Validate skill directory name and destination root (no traversal, no reparse points)."""
    name = (raw_name or "").strip()
    if not name or name in {".", ".."} or "/" in name or "\\" in name or ":" in name or "\x00" in name:
        raise SafetyError(f"Invalid manifest skill name for {label}: {raw_name!r}", code="skill_invalid")
    dest_root_abs = Path(os.path.abspath(str(dest_root)))
    assert_no_reparse_components(dest_root_abs)
    dest = Path(os.path.abspath(str(dest_root_abs / name)))
    assert_path_within(dest_root_abs, dest)
    if dest == dest_root_abs:
        raise SafetyError(f"Skill destination for {label} cannot equal destination root.", code="path_escape")
    return dest_root_abs, dest


def _path_has_reparse_component(path: Path) -> bool:
    cur = Path(os.path.abspath(str(path)))
    while True:
        if is_reparse_or_symlink(cur):
            return True
        if cur.parent == cur:
            break
        cur = cur.parent
    return False


def _inspect_installed_skill_fingerprint(dest_root: Path, raw_name: str, label: str) -> dict[str, Any]:
    """Inspect an installed skill copy read-only, allowing symlinked skill roots/dirs.

    Returns a dict with keys: path (Path), fingerprint (str), exists (bool),
    symlinked (bool), state ('ok'|'missing'|'broken_symlink'|'unreadable'), detail (str).
    Raises SafetyError for invalid skill names, path escapes, or unsafe entries inside
    the walked skill directory.
    """
    name = (raw_name or "").strip()
    if not name or name in {".", ".."} or "/" in name or "\\" in name or ":" in name or "\x00" in name:
        raise SafetyError(f"Invalid manifest skill name for {label}: {raw_name!r}", code="skill_invalid")
    dest_root_abs = Path(os.path.abspath(str(dest_root)))
    dest = Path(os.path.abspath(str(dest_root_abs / name)))
    if dest.parent != dest_root_abs:
        raise SafetyError(f"Skill destination escapes root for {label}: {dest}", code="path_escape")

    symlinked = _path_has_reparse_component(dest)
    try:
        os.lstat(dest)
    except PermissionError as exc:
        return {
            "path": dest,
            "fingerprint": "",
            "exists": False,
            "symlinked": symlinked,
            "state": "unreadable",
            "detail": str(exc),
        }
    except OSError as exc:
        if symlinked:
            if getattr(exc, "errno", None) == errno.ELOOP:
                return {
                    "path": dest,
                    "fingerprint": "",
                    "exists": False,
                    "symlinked": True,
                    "state": "broken_symlink",
                    "detail": str(exc),
                }
            try:
                resolved_root = dest_root_abs.resolve(strict=True)
                root_st = os.stat(resolved_root)
                if not stat.S_ISDIR(root_st.st_mode):
                    return {
                        "path": dest,
                        "fingerprint": "",
                        "exists": False,
                        "symlinked": True,
                        "state": "broken_symlink",
                        "detail": f"Skill root symlink target is not a directory: {resolved_root}",
                    }
            except PermissionError as root_exc:
                return {
                    "path": dest,
                    "fingerprint": "",
                    "exists": False,
                    "symlinked": True,
                    "state": "unreadable",
                    "detail": str(root_exc),
                }
            except (RuntimeError, OSError) as root_exc:
                return {
                    "path": dest,
                    "fingerprint": "",
                    "exists": False,
                    "symlinked": True,
                    "state": "broken_symlink",
                    "detail": str(root_exc),
                }
        return {
            "path": dest,
            "fingerprint": "",
            "exists": False,
            "symlinked": symlinked,
            "state": "missing",
            "detail": "",
        }

    try:
        resolved_dest = dest.resolve(strict=True)
    except PermissionError as exc:
        return {
            "path": dest,
            "fingerprint": "",
            "exists": False,
            "symlinked": symlinked,
            "state": "unreadable",
            "detail": str(exc),
        }
    except (RuntimeError, OSError) as exc:
        if symlinked:
            return {
                "path": dest,
                "fingerprint": "",
                "exists": False,
                "symlinked": True,
                "state": "broken_symlink",
                "detail": str(exc),
            }
        if isinstance(exc, FileNotFoundError):
            return {
                "path": dest,
                "fingerprint": "",
                "exists": False,
                "symlinked": False,
                "state": "missing",
                "detail": "",
            }
        return {
            "path": dest,
            "fingerprint": "",
            "exists": False,
            "symlinked": False,
            "state": "unreadable",
            "detail": str(exc),
        }

    try:
        st = os.stat(resolved_dest)
    except PermissionError as exc:
        return {
            "path": dest,
            "fingerprint": "",
            "exists": False,
            "symlinked": symlinked,
            "state": "unreadable",
            "detail": str(exc),
        }
    except OSError as exc:
        return {
            "path": dest,
            "fingerprint": "",
            "exists": False,
            "symlinked": symlinked,
            "state": "broken_symlink" if symlinked else "unreadable",
            "detail": str(exc),
        }

    if not stat.S_ISDIR(st.st_mode):
        return {
            "path": dest,
            "fingerprint": "",
            "exists": False,
            "symlinked": symlinked,
            "state": "broken_symlink" if symlinked else "missing",
            "detail": f"Target is not a directory: {resolved_dest}" if symlinked else "",
        }

    try:
        fp = compute_tree_fingerprint(resolved_dest, allow_root_reparse=True)
    except SafetyError:
        raise
    except OSError as exc:
        return {
            "path": dest,
            "fingerprint": "",
            "exists": False,
            "symlinked": symlinked,
            "state": "unreadable",
            "detail": str(exc),
        }

    return {
        "path": dest,
        "fingerprint": fp,
        "exists": True,
        "symlinked": symlinked,
        "state": "ok",
        "detail": "",
    }


def _raise_walk_error(exc: OSError) -> None:
    raise exc


def compute_tree_fingerprint(skill_dir: Path | str, *, allow_root_reparse: bool = False) -> str:
    """Compute SHA-256 tree fingerprint matching scripts/package/CmaPackage.Common.ps1 byte-for-byte."""
    raw_root = Path(os.path.abspath(str(Path(skill_dir).expanduser())))
    if not allow_root_reparse:
        assert_no_reparse_components(raw_root)
    root_path = raw_root.resolve()
    if not root_path.is_dir():
        raise CmaError(f"Directory does not exist for tree fingerprint: {root_path}", code="dir_missing")

    root_str = os.path.abspath(str(root_path)).rstrip("\\/")
    prefix_len = len(root_str) + 1

    files: list[Path] = []
    for dirpath, dirnames, filenames in os.walk(root_str, followlinks=False, onerror=_raise_walk_error):
        for dname in dirnames:
            dpath = Path(dirpath) / dname
            if is_reparse_or_symlink(dpath):
                raise SafetyError(
                    f"Refusing symlink or reparse directory inside skill tree: {dpath}",
                    code="reparse_point_rejected",
                )
        for fname in filenames:
            fpath = Path(dirpath) / fname
            if is_reparse_or_symlink(fpath):
                raise SafetyError(
                    f"Refusing symlink or reparse file inside skill tree: {fpath}",
                    code="reparse_point_rejected",
                )
            try:
                st = os.lstat(fpath)
            except OSError as exc:
                raise SafetyError(
                    f"Cannot stat file inside skill tree: {fpath} ({exc})",
                    code="non_regular_file_rejected",
                ) from exc
            if not stat.S_ISREG(st.st_mode):
                raise SafetyError(
                    f"Refusing non-regular file inside skill tree: {fpath}",
                    code="non_regular_file_rejected",
                )
            files.append(fpath)

    # Match PowerShell `Sort-Object FullName` (case-insensitive full path ordering).
    files.sort(key=lambda p: (os.path.abspath(str(p)).lower(), os.path.abspath(str(p))))

    records: list[str] = []
    for file_path in files:
        full_str = os.path.abspath(str(file_path))
        rel = full_str[prefix_len:].replace("\\", "/")
        ext = file_path.suffix.lower()
        if ext in _NORMALIZED_TEXT_EXTS:
            raw_bytes = file_path.read_bytes()
            # Match .NET File.ReadAllText(..., Encoding.UTF8) BOM stripping + CRLF/CR -> LF normalization.
            text = raw_bytes.decode("utf-8-sig")
            normalized = text.replace("\r\n", "\n").replace("\r", "\n")
            digest = hashlib.sha256(normalized.encode("utf-8")).hexdigest().lower()
        else:
            h = hashlib.sha256()
            with file_path.open("rb") as fh:
                for chunk in iter(lambda: fh.read(65536), b""):
                    h.update(chunk)
            digest = h.hexdigest().lower()
        records.append(f"{rel}|{digest}")

    payload = "\n".join(records).encode("utf-8")
    return hashlib.sha256(payload).hexdigest().lower()


def _sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as fh:
        for chunk in iter(lambda: fh.read(65536), b""):
            h.update(chunk)
    return h.hexdigest().lower()


def _utc_now_iso() -> str:
    return datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


# --- Package State / Config / Manifest Helpers ---


def _get_package_state_root() -> Path:
    if is_windows():
        base = os.environ.get("LOCALAPPDATA") or str(Path.home() / "AppData" / "Local")
        return Path(base) / "CodexMinecraftAugment" / "package"
    xdg = os.environ.get("XDG_STATE_HOME")
    base = Path(xdg) if xdg else (Path.home() / ".local" / "state")
    return base / "CodexMinecraftAugment" / "package"


def _read_json_file(path: Path) -> Any:
    if not path.is_file():
        return None
    try:
        return json.loads(path.read_text(encoding="utf-8-sig"))
    except (OSError, json.JSONDecodeError) as exc:
        raise CmaError(f"Failed to parse JSON file {path}: {exc}", code="invalid_json") from exc


def _load_package_manifest(repo_root: Path) -> dict[str, Any]:
    path = repo_root / "updates" / "manifest.json"
    data = _read_json_file(path)
    if not isinstance(data, dict):
        raise CmaError(f"CMA package manifest is missing: {path}", code="manifest_missing")
    return data


def _load_package_config() -> dict[str, Any]:
    path = _get_package_state_root() / "config.json"
    if path.is_file():
        try:
            data = json.loads(path.read_text(encoding="utf-8-sig"))
            if isinstance(data, dict):
                data.setdefault("schemaVersion", 1)
                data.setdefault("updateChannel", "stable")
                data.setdefault("jarInstallPolicy", "")
                data.setdefault("instances", [])
                return data
        except (OSError, json.JSONDecodeError):
            pass
    return {
        "schemaVersion": 1,
        "updateChannel": "stable",
        "jarInstallPolicy": "",
        "instances": [],
    }


def _save_package_config(cfg: dict[str, Any]) -> Path:
    path = _get_package_state_root() / "config.json"
    atomic_write_text(path, json.dumps(cfg, indent=2) + "\n")
    return path


def _load_package_state() -> dict[str, Any]:
    path = _get_package_state_root() / "state.json"
    if path.is_file():
        try:
            data = json.loads(path.read_text(encoding="utf-8-sig"))
            if isinstance(data, dict):
                data.setdefault("schemaVersion", 1)
                data.setdefault("lastLearnedSequence", 0)
                data.setdefault("installedSkillVersion", "")
                data.setdefault("installedSkillFingerprint", "")
                data.setdefault("installedClaudeSkillVersion", "")
                data.setdefault("installedClaudeSkillFingerprint", "")
                data.setdefault("repositoryRoot", "")
                data.setdefault("pendingPackageSequence", 0)
                data.setdefault("updatedAt", "")
                return data
        except (OSError, json.JSONDecodeError):
            pass
    return {
        "schemaVersion": 1,
        "lastLearnedSequence": 0,
        "installedSkillVersion": "",
        "installedSkillFingerprint": "",
        "installedClaudeSkillVersion": "",
        "installedClaudeSkillFingerprint": "",
        "repositoryRoot": "",
        "pendingPackageSequence": 0,
        "updatedAt": "",
    }


def _save_package_state(state: dict[str, Any]) -> Path:
    state["updatedAt"] = _utc_now_iso()
    path = _get_package_state_root() / "state.json"
    atomic_write_text(path, json.dumps(state, indent=2) + "\n")
    return path


def _get_user_skill_root() -> Path:
    override = os.environ.get("CMA_USER_SKILLS_ROOT")
    if override and override.strip():
        return Path(os.path.abspath(str(Path(override.strip()).expanduser())))
    return Path(os.path.abspath(str(Path.home() / ".agents" / "skills")))


def _get_claude_skill_root() -> Path:
    override = os.environ.get("CMA_CLAUDE_SKILLS_ROOT")
    if override and override.strip():
        return Path(os.path.abspath(str(Path(override.strip()).expanduser())))
    return Path(os.path.abspath(str(Path.home() / ".claude" / "skills")))


def _normalize_remote(remote: str) -> str:
    norm = remote.strip().rstrip("/").lower()
    if norm.endswith(".git"):
        norm = norm[:-4]
    return norm


def _build_ssl_context() -> ssl.SSLContext:
    """Create a verified TLS context using OS default trust stores."""
    return ssl.create_default_context()


def _is_official_remote(repo_root: Path, manifest: dict[str, Any]) -> bool:
    try:
        proc = subprocess.run(
            ["git", "-C", str(repo_root), "remote", "get-url", "origin"],
            stdin=subprocess.DEVNULL,
            capture_output=True,
            text=True,
            timeout=5,
            check=False,
        )
        if proc.returncode != 0 or not proc.stdout.strip():
            return False
        origin = _normalize_remote(proc.stdout.strip().splitlines()[0])
    except (OSError, subprocess.SubprocessError):
        return False
    allowed = manifest.get("officialRemotes") or []
    return any(_normalize_remote(str(r)) == origin for r in allowed)


def _read_feed_entries(feed_path: Path, *, after_sequence: int | None = 0) -> list[dict[str, Any]]:
    """Read feed.jsonl preserving exact original file order (never re-sorting)."""
    if not feed_path.is_file():
        return []
    entries: list[dict[str, Any]] = []
    for raw_line in feed_path.read_text(encoding="utf-8-sig").splitlines():
        line = raw_line.strip()
        if not line:
            continue
        obj = json.loads(line)
        if after_sequence is None:
            entries.append(obj)
        else:
            seq_val = obj.get("sequence", 0)
            if isinstance(seq_val, int) and not isinstance(seq_val, bool) and seq_val > after_sequence:
                entries.append(obj)
            elif isinstance(seq_val, str) and seq_val.isdigit() and int(seq_val) > after_sequence:
                entries.append(obj)
    return entries


def _feed_entry_flags(entry: dict[str, Any]) -> list[str]:
    flags: list[str] = []
    actions = set(entry.get("actions") or [])
    summary = str(entry.get("summary") or "")
    if "update_jar" in actions or "update_mod" in actions:
        flags.append("NEW JAR - restart running clients to load it")
    if "update_skill" in actions:
        flags.append("skill changed - re-read cma-work SKILL.md")
    if re.search(r"(?i)bounds|coordinates", summary):
        flags.append("widget geometry changed")
    if re.search(r"(?i)redact|masked|secret|token", summary):
        flags.append("secret handling changed")
    if re.search(r"(?i)close|quit|disposition|finish", summary):
        flags.append("finish/close rules changed")
    if re.search(r"(?i)schema|action", summary):
        flags.append("actions changed - check running bridge schema")
    return flags


def _seen_file_for_agent(shadow_workspace: Path, agent: str) -> Path | None:
    if agent == "claude":
        return shadow_workspace / "logs" / "claude-feed-seen.txt"
    if agent == "codex":
        return shadow_workspace / "logs" / "codex-feed-seen.txt"
    if agent == "cli":
        return shadow_workspace / "logs" / "cli-feed-seen.txt"
    return None


def _get_last_seen_sequence(shadow_workspace: Path, agent: str) -> int:
    seen_file = _seen_file_for_agent(shadow_workspace, agent)
    if seen_file is not None:
        if seen_file.is_file():
            try:
                return max(0, int(seen_file.read_text(encoding="utf-8-sig").strip()))
            except (OSError, ValueError):
                return 0
        return 0
    state = _load_package_state()
    return int(state.get("lastLearnedSequence", 0))


def _is_windows_apps_stub(path_str: str | None) -> bool:
    if not path_str:
        return False
    return bool(_WINDOWS_APPS_PYTHON_RE.search(path_str.strip()))


# --- Windows PATH Registration (winreg REG_EXPAND_SZ + WM_SETTINGCHANGE, NEVER setx) ---


def _ensure_windows_user_path(bin_dir: Path) -> dict[str, Any]:
    if not is_windows():
        return {"updated": False, "skipped": True, "reason": "non-Windows platform"}
    import winreg  # stdlib on Windows

    target_str = str(bin_dir)
    target_norm = os.path.normcase(os.path.normpath(target_str)).rstrip("\\")
    user_profile = os.environ.get("USERPROFILE", "")
    portable_norm = ""
    if user_profile:
        try:
            rel = bin_dir.resolve().relative_to(Path(user_profile).resolve())
            portable_norm = os.path.normcase(os.path.normpath(f"%USERPROFILE%\\{rel}")).rstrip("\\")
        except ValueError:
            portable_norm = ""

    with winreg.OpenKey(
        winreg.HKEY_CURRENT_USER,
        "Environment",
        0,
        winreg.KEY_READ | winreg.KEY_SET_VALUE,
    ) as key:
        try:
            current_val, reg_type = winreg.QueryValueEx(key, "Path")
        except FileNotFoundError:
            current_val = ""
            reg_type = winreg.REG_EXPAND_SZ

        if not isinstance(current_val, str):
            current_val = str(current_val)
        entries = [part for part in current_val.split(";") if part.strip()]

        already_present = False
        match_targets = {target_norm}
        if portable_norm:
            match_targets.add(portable_norm)
        for entry in entries:
            norm_raw = os.path.normcase(os.path.normpath(entry.strip())).rstrip("\\")
            norm_exp = os.path.normcase(os.path.normpath(os.path.expandvars(entry.strip()))).rstrip("\\")
            if norm_raw in match_targets or norm_exp == target_norm:
                already_present = True
                break

        if already_present:
            return {
                "updated": False,
                "alreadyPresent": True,
                "regType": "REG_EXPAND_SZ" if reg_type == winreg.REG_EXPAND_SZ else "REG_SZ",
                "binDir": target_str,
            }

        new_entries = [*entries, target_str]
        new_value = ";".join(new_entries)
        # Preserve REG_EXPAND_SZ so %USERPROFILE% / %LOCALAPPDATA% remain intact!
        out_type = winreg.REG_EXPAND_SZ
        winreg.SetValueEx(key, "Path", 0, out_type, new_value)

    # Broadcast WM_SETTINGCHANGE so newly spawned Explorer/shells pick up the updated PATH.
    broadcast_ok = False
    try:
        from ctypes import wintypes

        HWND_BROADCAST = 0xFFFF
        WM_SETTINGCHANGE = 0x001A
        SMTO_ABORTIFHUNG = 0x0002
        user32 = ctypes.WinDLL("user32", use_last_error=True)
        send_msg_timeout = user32.SendMessageTimeoutW
        send_msg_timeout.argtypes = [
            wintypes.HWND,
            wintypes.UINT,
            wintypes.WPARAM,
            wintypes.LPARAM,
            wintypes.UINT,
            wintypes.UINT,
            ctypes.POINTER(ctypes.c_size_t),
        ]
        send_msg_timeout.restype = ctypes.c_ssize_t
        env_buf = ctypes.create_unicode_buffer("Environment")
        lparam = ctypes.cast(env_buf, ctypes.c_void_p).value
        result = ctypes.c_size_t(0)
        ret = send_msg_timeout(
            HWND_BROADCAST,
            WM_SETTINGCHANGE,
            0,
            lparam,
            SMTO_ABORTIFHUNG,
            2000,
            ctypes.byref(result),
        )
        broadcast_ok = bool(ret)
    except Exception:
        broadcast_ok = False

    return {
        "updated": True,
        "alreadyPresent": False,
        "regType": "REG_EXPAND_SZ",
        "binDir": target_str,
        "broadcastSent": broadcast_ok,
    }


# --- Self-Install ---


def run_self_install(
    *,
    repo: str | Path | None = None,
    prism: str | Path | None = None,
    shadow: str | Path | None = None,
    skip_pip: bool = False,
) -> dict[str, Any]:
    """Install CMA CLI offline-first via config + optional pip editable + guaranteed .pth & shims."""
    # Pin os.path.abspath(sys.executable) without dereferencing venv symlinks.
    python_exe = os.path.abspath(sys.executable)
    resolved_py = str(Path(python_exe).resolve())
    if _is_windows_apps_stub(python_exe) or _is_windows_apps_stub(resolved_py):
        raise SafetyError(
            f"Refusing to install with Microsoft Store Python stub: {python_exe}. "
            "Install real Python 3.10+ from python.org or winget and retry.",
            code="windowsapps_python_stub",
        )

    repo_root = resolve_repo_root(repo)
    prism_root = resolve_prism_root(prism)
    shadow_root = resolve_shadow_root(shadow)
    shadow_ws = resolve_shadow_workspace(repo_root, shadow_root=shadow_root, ensure=True)

    # 1. Persist CLI config
    cfg = load_cli_config()
    cfg.update(
        {
            "schemaVersion": 1,
            "repoRoot": str(repo_root),
            "prismRoot": str(prism_root),
            "shadowWorkspaceRoot": str(shadow_root),
            "pythonExe": python_exe,
            "installedAt": _utc_now_iso(),
        }
    )
    config_file = save_cli_config(cfg)

    # 2. Optional offline-safe pip editable install (only when pip AND setuptools are present)
    pip_result: dict[str, Any] = {"attempted": False, "ok": False, "reason": ""}
    if skip_pip:
        pip_result["reason"] = "skipped via --skip-pip"
    else:
        has_pip = importlib.util.find_spec("pip") is not None
        has_setuptools = importlib.util.find_spec("setuptools") is not None
        if has_pip and has_setuptools:
            pip_result["attempted"] = True
            try:
                proc = subprocess.run(
                    [
                        python_exe,
                        "-m",
                        "pip",
                        "install",
                        "--no-build-isolation",
                        "--no-deps",
                        "-e",
                        str(repo_root),
                    ],
                    stdin=subprocess.DEVNULL,
                    capture_output=True,
                    text=True,
                    timeout=90,
                    check=False,
                )
                pip_result["returncode"] = proc.returncode
                pip_result["ok"] = proc.returncode == 0
                if proc.returncode != 0:
                    pip_result["reason"] = (proc.stderr or proc.stdout).strip().splitlines()[-1:] or ["pip exited non-zero"]
                    if isinstance(pip_result["reason"], list):
                        pip_result["reason"] = pip_result["reason"][0]
            except (OSError, subprocess.SubprocessError) as exc:
                pip_result["reason"] = str(exc)
        else:
            missing = [name for name, ok in (("pip", has_pip), ("setuptools", has_setuptools)) if not ok]
            pip_result["reason"] = f"missing {', '.join(missing)}; using .pth + shim install"

    # 3. Write .pth file(s) so `python -m cma_cli` works from any CWD (user-site + venv purelib when in a venv)
    pth_files: list[str] = []
    user_site_raw = site.getusersitepackages()
    user_site = Path(user_site_raw)
    user_site.mkdir(parents=True, exist_ok=True)
    pth_file = user_site / "cma_cli.pth"
    atomic_write_text(pth_file, str(repo_root) + "\n")
    pth_files.append(str(pth_file))

    in_venv = sys.prefix != sys.base_prefix
    if in_venv:
        venv_purelib = sysconfig.get_path("purelib")
        if venv_purelib:
            venv_pth = Path(venv_purelib) / "cma_cli.pth"
            venv_pth.parent.mkdir(parents=True, exist_ok=True)
            atomic_write_text(venv_pth, str(repo_root) + "\n")
            if os.path.normcase(str(venv_pth)) != os.path.normcase(str(pth_file)):
                pth_files.append(str(venv_pth))

    # 4. Always write ~/.local/bin shims pinning exact absolute sys.executable + isolated launcher (never CWD on sys.path)
    bin_dir = Path.home() / ".local" / "bin"
    bin_dir.mkdir(parents=True, exist_ok=True)
    shims_written: list[str] = []
    shim_entry = os.path.abspath(str(repo_root / "cma_cli" / "_shim_entry.py"))

    if is_windows():
        cmd_shim = bin_dir / "cma.cmd"
        cmd_py = python_exe.replace("%", "%%")
        cmd_entry = shim_entry.replace("%", "%%")
        cmd_content = f'@echo off\r\n"{cmd_py}" -B "{cmd_entry}" %*\r\n'
        atomic_write_text(cmd_shim, cmd_content)
        shims_written.append(str(cmd_shim))

    posix_shim = bin_dir / "cma"
    posix_py = python_exe.replace("\\", "/") if is_windows() else python_exe
    posix_entry = shim_entry.replace("\\", "/") if is_windows() else shim_entry
    posix_content = f"#!/usr/bin/env sh\nexec {shlex.quote(posix_py)} -B {shlex.quote(posix_entry)} \"$@\"\n"
    atomic_write_text(posix_shim, posix_content)
    if not is_windows():
        try:
            posix_shim.chmod(0o755)
        except OSError:
            pass
    shims_written.append(str(posix_shim))

    # 5. Update Windows HKCU\Environment Path (REG_EXPAND_SZ) + WM_SETTINGCHANGE
    path_update = _ensure_windows_user_path(bin_dir) if is_windows() else {
        "updated": False,
        "alreadyPresent": str(bin_dir) in os.environ.get("PATH", "").split(os.pathsep),
        "binDir": str(bin_dir),
        "note": f'Add "{bin_dir}" to PATH in your shell profile if not already present.',
    }

    return {
        "configFile": str(config_file),
        "repoRoot": str(repo_root),
        "prismRoot": str(prism_root),
        "shadowWorkspaceRoot": str(shadow_root),
        "shadowWorkspace": str(shadow_ws),
        "pythonExe": python_exe,
        "inVenv": in_venv,
        "pthFile": str(pth_file),
        "pthFiles": pth_files,
        "binDir": str(bin_dir),
        "shims": shims_written,
        "pipInstall": pip_result,
        "pathUpdate": path_update,
        "cmaOnCurrentPath": shutil.which("cma"),
    }


# --- Doctor Diagnostics ---


def _count_prism_instances(prism_root: Path) -> tuple[int, list[str]]:
    cfg_path = prism_root / "prismlauncher.cfg"
    if cfg_path.is_file():
        try:
            inst_dir = get_instances_dir(prism_root)
        except UsageError:
            return 0, []
    else:
        inst_dir = prism_root / "instances"
    if not inst_dir.is_dir():
        return 0, []
    names: list[str] = []
    try:
        for child in sorted(inst_dir.iterdir(), key=lambda p: p.name.lower()):
            if child.is_dir() and (child / "instance.cfg").is_file():
                names.append(child.name)
    except OSError:
        pass
    return len(names), names


def _probe_loopback_port(port: int, timeout: float = 0.15) -> bool:
    if port < 1 or port > 65535:
        return False
    try:
        with socket.create_connection(("127.0.0.1", port), timeout=timeout):
            return True
    except OSError:
        return False


def _extract_bridge_port_and_addr(info: dict[str, Any]) -> tuple[int, str]:
    """Parse bridge port & address from bridge-instance.json (`bridge.port` / `bridge.address` / top-level `port`)."""
    bridge_block = info.get("bridge") if isinstance(info.get("bridge"), dict) else {}
    addr = str(bridge_block.get("address") or info.get("address") or "").strip()
    raw_port = bridge_block.get("port")
    if raw_port is None:
        raw_port = info.get("port")
    if isinstance(raw_port, int) and not isinstance(raw_port, bool) and 1 <= raw_port <= 65535:
        return raw_port, addr or f"127.0.0.1:{raw_port}"
    if isinstance(raw_port, str) and raw_port.strip().isascii() and raw_port.strip().isdigit():
        p = int(raw_port.strip())
        if 1 <= p <= 65535:
            return p, addr or f"127.0.0.1:{p}"
    if addr:
        url_candidate = addr if "://" in addr else f"http://{addr}"
        try:
            parsed = urllib.parse.urlsplit(url_candidate)
            if parsed.port and 1 <= parsed.port <= 65535:
                return int(parsed.port), addr
        except ValueError:
            pass
    return 0, addr


def _discover_running_bridges(shadow_workspace: Path) -> list[dict[str, Any]]:
    """Discover running CMA bridges across both shadow and legacy OS runtime roots with live PID verification."""
    bridges: list[dict[str, Any]] = []
    seen_ports: set[int] = set()
    candidate_roots: list[Path] = [shadow_workspace / "logs" / "client-runtime" / "instances"]
    env_rt = os.environ.get("CMA_RUNTIME_ROOT")
    if env_rt and env_rt.strip():
        candidate_roots.append(Path(env_rt.strip()).expanduser() / "instances")
    if is_windows():
        local = os.environ.get("LOCALAPPDATA") or str(Path.home() / "AppData" / "Local")
        candidate_roots.append(Path(local) / "CodexMinecraftAugment" / "runtime" / "instances")
    else:
        xdg_state = os.environ.get("XDG_STATE_HOME")
        state_base = Path(xdg_state) if xdg_state else (Path.home() / ".local" / "state")
        candidate_roots.append(state_base / "codex-minecraft-augment" / "instances")

    roots: list[Path] = []
    seen_roots: set[str] = set()
    for r in candidate_roots:
        norm = os.path.normcase(os.path.abspath(str(r)))
        if norm not in seen_roots:
            seen_roots.add(norm)
            roots.append(r)

    for base in roots:
        if not base.is_dir():
            continue
        for reg_file in base.glob("*/runtime/bridge-instance.json"):
            try:
                info = json.loads(reg_file.read_text(encoding="utf-8-sig"))
                if not isinstance(info, dict):
                    continue
                if info.get("processActive") is False:
                    continue
                port, addr = _extract_bridge_port_and_addr(info)
                if port <= 0 or port in seen_ports:
                    continue

                raw_pid = info.get("processId")
                if raw_pid is None:
                    raw_pid = info.get("pid")
                if isinstance(raw_pid, bool) or not isinstance(raw_pid, int) or raw_pid <= 0:
                    continue
                live = get_live_pid_info(raw_pid)
                if live is None:
                    continue
                raw_started = info.get("processStartedAt")
                if raw_started and not is_same_process_alive(
                    raw_pid,
                    raw_started,
                    pid_lookup=lambda _p, _live=live: _live,
                ):
                    continue

                if _probe_loopback_port(port):
                    seen_ports.add(port)
                    bridge_block = info.get("bridge") if isinstance(info.get("bridge"), dict) else {}
                    game_root_val = info.get("gameRoot") or info.get("gameDir")
                    bridges.append(
                        {
                            "port": port,
                            "address": addr,
                            "pid": raw_pid,
                            "processId": raw_pid,
                            "minecraftVersion": info.get("minecraftVersion") or bridge_block.get("minecraftVersion"),
                            "modVersion": info.get("modVersion") or bridge_block.get("modVersion"),
                            "gameRoot": game_root_val,
                            "gameDir": game_root_val,
                        }
                    )
            except (OSError, ValueError, json.JSONDecodeError):
                continue
    return bridges


def _count_active_sessions(shadow_workspace: Path) -> list[dict[str, Any]]:
    active_dir = shadow_workspace / "logs" / "agent-evidence" / "active"
    if not active_dir.is_dir():
        return []
    sessions: list[dict[str, Any]] = []
    for p in sorted(active_dir.glob("*.json"), key=lambda x: x.name):
        try:
            data = json.loads(p.read_text(encoding="utf-8-sig"))
            started = data.get("startedAtUtc") or data.get("startedAt")
            sessions.append(
                {
                    "contextKey": p.stem,
                    "sessionId": data.get("sessionId"),
                    "agent": data.get("agent"),
                    "startedAtUtc": started,
                    "startedAt": started,
                }
            )
        except (OSError, json.JSONDecodeError):
            sessions.append({"contextKey": p.stem, "corrupt": True})
    return sessions


def run_doctor(
    *,
    repo: str | Path | None = None,
    prism: str | Path | None = None,
    shadow: str | Path | None = None,
) -> dict[str, Any]:
    """Run comprehensive environment, PATH, Python, JDK, Prism, bridge, and skill diagnostics."""
    remediations: list[str] = []
    errors: list[str] = []
    warnings: list[str] = []

    # 1. Python & WindowsApps Store stub check
    py_exe = os.path.abspath(sys.executable)
    py_resolved = str(Path(py_exe).resolve())
    py_ver = f"{sys.version_info.major}.{sys.version_info.minor}.{sys.version_info.micro}"
    py_ok = sys.version_info >= (3, 10)
    which_python = shutil.which("python")
    which_python3 = shutil.which("python3")
    store_stub_detected = any(
        _is_windows_apps_stub(p) for p in (py_exe, py_resolved, which_python, which_python3)
    )
    if not py_ok:
        errors.append(f"Python {py_ver} is below required 3.10+.")
        remediations.append("Install Python 3.10 or newer and re-run install-cli.ps1.")
    if store_stub_detected:
        warnings.append("Microsoft Store WindowsApps python stub detected on PATH or interpreter.")
        remediations.append(
            "Disable Windows App Execution Aliases for python.exe/python3.exe or place a real Python 3.10+ ahead on PATH."
        )

    # 2. `cma` on PATH & shim check
    cma_which = shutil.which("cma")
    bin_dir = Path.home() / ".local" / "bin"
    expected_shim = bin_dir / ("cma.cmd" if is_windows() else "cma")
    shim_exists = expected_shim.is_file()
    if not cma_which:
        warnings.append("`cma` is not currently on PATH in this shell.")
        if shim_exists:
            remediations.append(
                f"Open a new shell to load updated PATH, or invoke {expected_shim} directly."
            )
        else:
            remediations.append("Run `powershell -File install-cli.ps1` (or `python -B -m cma_cli self-install`).")

    # 3. Config file & Repo / Prism / Shadow resolution
    config_path = get_cli_config_path()
    cli_cfg = load_cli_config()
    repo_root: Path | None = None
    repo_ok = False
    try:
        repo_root = resolve_repo_root(repo)
        repo_ok = is_cma_repo_root(repo_root)
    except CmaError as exc:
        errors.append(str(exc))
        remediations.append("Run `python -B -m cma_cli self-install --repo <path-to-CodexMinecraftAugment>`.")

    prism_root = resolve_prism_root(prism)
    prism_exists = prism_root.is_dir()
    instance_count, instance_names = _count_prism_instances(prism_root)
    if not prism_exists:
        warnings.append(f"PrismLauncher root not found: {prism_root}")
        remediations.append("Pass `--prism <PrismLauncher dir>` to `cma self-install` or set CMA_PRISM_ROOT.")

    shadow_ws: Path | None = None
    shadow_ok = False
    if repo_root is not None:
        try:
            shadow_ws = resolve_shadow_workspace(repo_root, shadow_root=resolve_shadow_root(shadow), ensure=False)
            shadow_ok = True
        except CmaError as exc:
            errors.append(str(exc))
            remediations.append("Set CMA_SHADOW_ROOT to a directory outside the Git repository.")

    # 4. Protocol manifest check
    proto_ok = False
    proto_editions = 0
    if repo_root is not None:
        proto_path = repo_root / "protocol" / "manifest.json"
        if proto_path.is_file():
            try:
                proto_data = json.loads(proto_path.read_text(encoding="utf-8"))
                proto_editions = len(proto_data.get("editions") or {})
                proto_ok = proto_editions > 0
            except (OSError, json.JSONDecodeError):
                errors.append(f"Corrupt protocol manifest: {proto_path}")
        else:
            errors.append(f"Missing protocol manifest: {proto_path}")

    # 5. JDK 17 / 21 / 25 discovery
    jdks = find_jdks(shadow_ws)
    jdk_by_major: dict[str, str | None] = {}
    for major in (17, 21, 25):
        hit = next((j["home"] for j in jdks if j["major"] == major), None)
        jdk_by_major[str(major)] = hit
        if hit is None:
            warnings.append(f"JDK {major} not found (needed for targets requiring Java {major}).")
            remediations.append(f"Install JDK {major} or set JAVA_HOME_{major}.")

    # 6. Running bridges & active evidence sessions
    running_bridges = _discover_running_bridges(shadow_ws) if shadow_ws else []
    active_sessions = _count_active_sessions(shadow_ws) if shadow_ws else []

    # 7. Installed skill fingerprint checks
    skill_status: dict[str, Any] = {}
    if repo_root is not None:
        manifest: dict[str, Any] | None = None
        try:
            manifest = _load_package_manifest(repo_root)
        except CmaError as exc:
            warnings.append(f"Could not load CMA package manifest for skill check: {exc}")
        if manifest is not None:
            for label, entry_key, root_fn in (
                ("codex", "skill", _get_user_skill_root),
                ("claude", "claudeSkill", _get_claude_skill_root),
            ):
                entry = manifest.get(entry_key)
                if not isinstance(entry, dict):
                    continue
                skill_name = str(entry.get("name", "cma-work"))
                expected_fp = str(entry.get("sha256", "")).lower()
                skill_root = root_fn()
                try:
                    info = _inspect_installed_skill_fingerprint(skill_root, skill_name, label)
                except SafetyError as exc:
                    is_path_err = exc.error_code in {"skill_invalid", "path_escape"}
                    dest_fallback = str(
                        Path(os.path.abspath(str(skill_root)))
                        if is_path_err
                        else Path(os.path.abspath(str(skill_root / skill_name)))
                    )
                    skill_status[label] = {
                        "path": dest_fallback,
                        "exists": not is_path_err,
                        "current": False,
                        "version": entry.get("version"),
                        "errorCode": exc.error_code,
                        "error": str(exc),
                    }
                    errors.append(f"Unsafe {label} skill installation ({exc.error_code}): {exc}")
                    remediations.append(
                        f"Remove unsafe symlinks or non-regular files inside the {label} skill directory, "
                        f"then run `cma package install-skill --agent {label}`."
                    )
                    continue
                except (CmaError, OSError) as exc:
                    dest_fallback = str(Path(os.path.abspath(str(skill_root / skill_name))))
                    skill_status[label] = {
                        "path": dest_fallback,
                        "exists": False,
                        "current": False,
                        "version": entry.get("version"),
                        "error": str(exc),
                    }
                    warnings.append(f"Failed to inspect installed {label} skill at {dest_fallback}: {exc}")
                    continue

                dest = info["path"]
                installed_fp = info["fingerprint"]
                state = info["state"]
                symlinked = bool(info["symlinked"])
                current = bool(state == "ok" and installed_fp and installed_fp == expected_fp)
                status_entry: dict[str, Any] = {
                    "path": str(dest),
                    "exists": bool(info["exists"]),
                    "current": current,
                    "version": entry.get("version"),
                }
                if symlinked:
                    status_entry["symlinked"] = True
                if state != "ok":
                    status_entry["state"] = state
                skill_status[label] = status_entry

                if state == "broken_symlink":
                    detail = f" ({info['detail']})" if info.get("detail") else ""
                    warnings.append(f"Installed {label} skill symlink at {dest} is broken or cyclic{detail}.")
                    remediations.append(
                        f"Update the {label} skill symlink target at {dest} or remove the symlink before running "
                        f"`cma package install-skill --agent {label}`."
                    )
                elif state == "unreadable":
                    detail = f" ({info['detail']})" if info.get("detail") else ""
                    warnings.append(f"Installed {label} skill at {dest} is unreadable{detail}.")
                    if symlinked:
                        remediations.append(
                            f"Fix permissions on the {label} skill symlink target at {dest} or remove the symlink "
                            f"before running `cma package install-skill --agent {label}`."
                        )
                    else:
                        remediations.append(
                            f"Fix permissions on {dest} and run `cma package install-skill --agent {label}`."
                        )
                elif not current:
                    if symlinked:
                        if state == "missing":
                            warnings.append(f"Installed {label} skill at symlinked path {dest} is missing.")
                        else:
                            warnings.append(f"Installed {label} skill symlink at {dest} is out of date.")
                        remediations.append(
                            f"Update the symlinked {label} skill target for {dest} or remove the symlink before "
                            f"running `cma package install-skill --agent {label}`."
                        )
                    else:
                        warnings.append(f"Installed {label} skill at {dest} is missing or out of date.")
                        remediations.append(f"Run `cma package install-skill --agent {label}` to refresh.")

    healthy = len(errors) == 0
    return {
        "healthy": healthy,
        "errors": errors,
        "warnings": warnings,
        "remediations": remediations,
        "cmaOnPath": cma_which,
        "expectedShim": str(expected_shim),
        "shimExists": shim_exists,
        "python": {
            "executable": py_exe,
            "version": py_ver,
            "supported": py_ok,
            "whichPython": which_python,
            "whichPython3": which_python3,
            "windowsAppsStubDetected": store_stub_detected,
        },
        "config": {
            "path": str(config_path),
            "exists": config_path.is_file(),
            "saved": cli_cfg,
        },
        "repoRoot": str(repo_root) if repo_root else None,
        "repoValid": repo_ok,
        "protocolManifest": {"valid": proto_ok, "editionCount": proto_editions},
        "prismRoot": str(prism_root),
        "prismExists": prism_exists,
        "prismInstanceCount": instance_count,
        "prismInstances": instance_names,
        "shadowWorkspace": str(shadow_ws) if shadow_ws else None,
        "shadowValid": shadow_ok,
        "jdks": {"byMajor": jdk_by_major, "discovered": jdks},
        "runningBridgeCount": len(running_bridges),
        "runningBridges": running_bridges,
        "activeSessionCount": len(active_sessions),
        "activeSessions": active_sessions,
        "skills": skill_status,
    }


# --- Remote Update Check ---


def _fetch_remote_manifest(repo_root: Path, manifest: dict[str, Any], channel: str) -> dict[str, Any]:
    if not _is_official_remote(repo_root, manifest):
        return {"remoteStatus": "untrusted_remote", "remoteManifest": None, "remoteError": ""}

    try:
        if channel == "development":
            branch = str(manifest.get("defaultBranch") or "main")
            p1 = subprocess.run(
                ["git", "-C", str(repo_root), "fetch", "--quiet", "origin", branch],
                stdin=subprocess.DEVNULL,
                capture_output=True,
                text=True,
                timeout=30,
                check=False,
            )
            if p1.returncode != 0:
                return {
                    "remoteStatus": "unavailable",
                    "remoteManifest": None,
                    "remoteError": f"git fetch failed (exit {p1.returncode})",
                }
            p2 = subprocess.run(
                ["git", "-C", str(repo_root), "show", f"origin/{branch}:updates/manifest.json"],
                stdin=subprocess.DEVNULL,
                capture_output=True,
                text=True,
                timeout=10,
                check=False,
            )
            if p2.returncode != 0:
                return {
                    "remoteStatus": "unavailable",
                    "remoteManifest": None,
                    "remoteError": "Remote development manifest is unavailable.",
                }
            rm = json.loads(p2.stdout)
        else:
            asset_name = str(manifest.get("releaseManifestAsset") or "cma-package-manifest.json")
            base_url = "https://api.github.com/repos/HoYin1600p/CodexMinecraftAugment/releases"
            req = urllib.request.Request(
                f"{base_url}/latest",
                headers={
                    "User-Agent": "CodexMinecraftAugment-CLI-Updater",
                    "Accept": "application/vnd.github+json",
                },
            )
            ssl_ctx = _build_ssl_context()
            try:
                with urllib.request.urlopen(req, timeout=15, context=ssl_ctx) as resp:
                    release = json.loads(resp.read().decode("utf-8"))
            except urllib.error.HTTPError as exc:
                try:
                    code = int(exc.code)
                finally:
                    exc.close()
                if code == 404:
                    return {
                        "remoteStatus": "no_stable_release",
                        "remoteManifest": None,
                        "remoteError": "No published stable release is available.",
                    }
                return {"remoteStatus": "unavailable", "remoteManifest": None, "remoteError": f"HTTP {code}"}
            tag = str(release.get("tag_name") or "")
            if not _RELEASE_TAG_RE.match(tag):
                raise CmaError(f"Invalid release tag: {tag}", code="invalid_release_tag")
            asset = next((a for a in (release.get("assets") or []) if a.get("name") == asset_name), None)
            if asset is None:
                return {
                    "remoteStatus": "missing_manifest_asset",
                    "remoteManifest": None,
                    "remoteError": f"Latest release {tag} lacks {asset_name}.",
                }
            asset_req = urllib.request.Request(
                f"{base_url}/assets/{int(asset['id'])}",
                headers={
                    "User-Agent": "CodexMinecraftAugment-CLI-Updater",
                    "Accept": "application/octet-stream",
                },
            )
            try:
                with urllib.request.urlopen(asset_req, timeout=15, context=ssl_ctx) as resp:
                    rm = json.loads(resp.read().decode("utf-8"))
            except urllib.error.HTTPError as exc:
                try:
                    code = int(exc.code)
                finally:
                    exc.close()
                return {"remoteStatus": "unavailable", "remoteManifest": None, "remoteError": f"HTTP {code}"}
            if rm.get("releaseTag") and str(rm["releaseTag"]) != tag:
                raise CmaError("Release manifest tag does not match GitHub release tag.", code="release_tag_mismatch")
            rm["releaseTag"] = tag

        local_seq = int(manifest.get("sequence", 0))
        remote_seq = int(rm.get("sequence", 0))
        status = "update_available" if remote_seq > local_seq else "current"
        return {"remoteStatus": status, "remoteManifest": rm, "remoteError": ""}
    except (OSError, ValueError, json.JSONDecodeError, subprocess.SubprocessError, CmaError) as exc:
        if isinstance(exc, urllib.error.HTTPError):
            exc.close()
        reason = getattr(exc, "reason", None)
        if isinstance(exc, ssl.SSLCertVerificationError) or isinstance(reason, ssl.SSLCertVerificationError):
            return {
                "remoteStatus": "unavailable",
                "remoteManifest": None,
                "remoteError": (
                    f"TLS certificate verification failed ({exc}). "
                    "Check system root certificates or configure SSL_CERT_FILE / proxy CA; "
                    "if the user explicitly approves, `cma session start --skip-update-check` records a skipped check."
                ),
            }
        return {"remoteStatus": "unavailable", "remoteManifest": None, "remoteError": str(exc)}


# --- Package Verify & Skill Install ---


def _check_private_paths_not_tracked(repo_root: Path) -> None:
    """Verify no private CMA history/runtime paths are staged or tracked in Git (Test-CmaPrivatePaths parity)."""
    try:
        proc = subprocess.run(
            ["git", "-C", str(repo_root), "ls-files", "--cached", "--", *_PRIVATE_PATHS],
            stdin=subprocess.DEVNULL,
            capture_output=True,
            text=True,
            timeout=15,
            check=False,
        )
    except (OSError, subprocess.SubprocessError) as exc:
        raise CmaError(f"Cannot verify tracked private paths: {exc}", code="git_failed") from exc
    if proc.returncode != 0:
        raise CmaError(
            f"Cannot verify tracked private paths: {(proc.stderr or '').strip()}",
            code="git_failed",
        )
    tracked = [line.strip() for line in proc.stdout.splitlines() if line.strip()]
    if tracked:
        raise SafetyError(
            "Private CMA history/support material is staged or tracked. Publication is blocked.",
            code="private_paths_tracked",
            details={"tracked": tracked},
        )


def verify_package(repo_root: Path, *, allow_non_official_remote: bool = False) -> dict[str, Any]:
    """Verify updates/manifest.json, private paths, JAR SHA-256s, skill fingerprints, and feed monotonicity."""
    manifest = _load_package_manifest(repo_root)
    if int(manifest.get("schemaVersion", 0)) != 1:
        raise CmaError("Unsupported CMA package manifest schemaVersion.", code="manifest_invalid")
    seq = int(manifest.get("sequence", 0))
    if seq < 1:
        raise CmaError("Package sequence must be positive.", code="manifest_invalid")

    official = _is_official_remote(repo_root, manifest)
    if not official and not allow_non_official_remote:
        raise CmaError(
            "Repository origin does not match an official remote in updates/manifest.json.",
            code="untrusted_remote",
        )

    # Private-path / identity safety check parity with Test-CmaPackage.ps1 -> Test-CmaPrivatePaths.ps1
    _check_private_paths_not_tracked(repo_root)

    # Root JAR check
    mod_section = manifest.get("mod") or {}
    jar_rel = str(mod_section.get("jarPath") or "")
    jar_path = _safe_repo_subpath(repo_root, jar_rel, "mod.jarPath")
    if re.search(r"-slim\.jar$", jar_path.name, re.IGNORECASE):
        raise SafetyError("Package manifest points to a slim JAR.", code="slim_jar_rejected")
    if not jar_path.is_file():
        raise CmaError(f"Package JAR is missing: {jar_path}", code="jar_missing")
    jar_sha = _sha256_file(jar_path)
    expected_jar_sha = str(mod_section.get("sha256") or "").lower()
    if jar_sha != expected_jar_sha:
        raise CmaError(
            f"Package JAR hash mismatch: expected {expected_jar_sha}, got {jar_sha}",
            code="sha256_mismatch",
        )

    # Edition JARs check
    edition_summaries: list[dict[str, Any]] = []
    editions = mod_section.get("editions")
    if isinstance(editions, list):
        seen_keys: set[str] = set()
        forge_1182: dict[str, Any] | None = None
        for ed in editions:
            mc = str(ed.get("minecraftVersion") or "")
            ldr = str(ed.get("loader") or "")
            mv = str(ed.get("modVersion") or "")
            sha = str(ed.get("sha256") or "").lower()
            jp = str(ed.get("jarPath") or "")
            label = f"mod.editions entry '{ldr} {mc}'"
            if not mc or ldr not in {"forge", "neoforge", "fabric"} or not mv:
                raise CmaError(f"{label} has invalid metadata.", code="manifest_invalid")
            if not re.fullmatch(r"[0-9a-f]{64}", sha):
                raise CmaError(f"{label} has invalid sha256.", code="manifest_invalid")
            key = f"{ldr}|{mc}"
            if key in seen_keys:
                raise CmaError(f"Duplicate {label}.", code="manifest_invalid")
            seen_keys.add(key)
            if re.search(r"-slim\.jar$", Path(jp).name, re.IGNORECASE):
                raise SafetyError(f"{label} points to a slim JAR.", code="slim_jar_rejected")
            ed_jar = _safe_repo_subpath(repo_root, jp, f"{label}.jarPath")
            if not ed_jar.is_file():
                raise CmaError(f"{label} JAR is missing: {ed_jar}", code="jar_missing")
            if _sha256_file(ed_jar) != sha:
                raise CmaError(f"{label} JAR hash does not match manifest.", code="sha256_mismatch")
            reqs = ed.get("requires")
            if reqs is not None:
                if not isinstance(reqs, list):
                    raise CmaError(f"{label} has invalid requires list.", code="manifest_invalid")
                for req in reqs:
                    if not isinstance(req, dict) or not str(req.get("modId") or "").strip():
                        raise CmaError(f"{label} has a requires entry without modId.", code="manifest_invalid")
            if mc == "1.18.2" and ldr == "forge":
                forge_1182 = ed
            edition_summaries.append({"minecraftVersion": mc, "loader": ldr, "modVersion": mv, "jarPath": jp})
        if forge_1182 is None:
            raise CmaError("mod.editions must include Forge 1.18.2.", code="manifest_invalid")
        if str(forge_1182.get("jarPath")) != jar_rel or str(forge_1182.get("sha256", "")).lower() != expected_jar_sha:
            raise CmaError("Forge 1.18.2 edition entry disagrees with mod.jarPath / mod.sha256.", code="manifest_invalid")

    # Codex skill check
    skill = manifest.get("skill") or {}
    skill_dir = _safe_repo_subpath(repo_root, str(skill.get("path") or ""), "skill.path")
    skill_md = skill_dir / "SKILL.md"
    if not skill_md.is_file():
        raise CmaError(f"Package skill is missing SKILL.md: {skill_md}", code="skill_invalid")
    skill_fp = compute_tree_fingerprint(skill_dir)
    if skill_fp != str(skill.get("sha256") or "").lower():
        raise CmaError(
            f"Package skill fingerprint mismatch for {skill_dir}: expected {skill.get('sha256')}, got {skill_fp}",
            code="skill_fingerprint_mismatch",
        )
    skill_text = skill_md.read_text(encoding="utf-8-sig")
    if not re.search(
        r'skill-version:\s*["\']?' + re.escape(str(skill.get("version") or "")) + r'["\']?\s*(?:\r?\n|$)',
        skill_text,
    ):
        raise CmaError("SKILL.md skill-version does not match updates/manifest.json.", code="skill_version_mismatch")

    # Claude skill check (optional in older manifests)
    claude_fp = ""
    claude = manifest.get("claudeSkill")
    if isinstance(claude, dict):
        if not str(claude.get("name") or "").strip() or str(claude.get("name") or "") != str(skill.get("name") or ""):
            raise CmaError("claudeSkill.name must match skill.name.", code="skill_invalid")
        c_dir = _safe_repo_subpath(repo_root, str(claude.get("path") or ""), "claudeSkill.path")
        c_md = c_dir / "SKILL.md"
        if not c_md.is_file():
            raise CmaError(f"Claude skill is missing SKILL.md: {c_md}", code="skill_invalid")
        claude_fp = compute_tree_fingerprint(c_dir)
        if claude_fp != str(claude.get("sha256") or "").lower():
            raise CmaError(
                f"Claude skill fingerprint mismatch for {c_dir}: expected {claude.get('sha256')}, got {claude_fp}",
                code="skill_fingerprint_mismatch",
            )
        c_text = c_md.read_text(encoding="utf-8-sig")
        if not re.search(
            r'skill-version:\s*["\']?' + re.escape(str(claude.get("version") or "")) + r'["\']?\s*(?:\r?\n|$)',
            c_text,
        ):
            raise CmaError("Claude SKILL.md version does not match updates/manifest.json.", code="skill_version_mismatch")

    # Feed monotonicity check (original file order, strictly increasing positive sequences)
    feed_path = _safe_repo_subpath(repo_root, str(manifest.get("feedPath") or "updates/feed.jsonl"), "feedPath")
    entries = _read_feed_entries(feed_path, after_sequence=None)
    if not entries:
        raise CmaError("Update feed contains no entries.", code="feed_empty")
    prev = 0
    for idx, e in enumerate(entries, 1):
        raw_cur = e.get("sequence")
        if isinstance(raw_cur, bool) or not isinstance(raw_cur, int) or raw_cur <= 0:
            raise CmaError(
                f"Update feed entry #{idx} has invalid non-positive sequence: {raw_cur!r}.",
                code="feed_invalid",
            )
        if raw_cur <= prev:
            raise CmaError(
                f"Update feed sequences are not strictly increasing at entry #{idx} (sequence {raw_cur} after {prev}).",
                code="feed_invalid",
            )
        prev = raw_cur
    if prev != seq:
        raise CmaError(
            f"Manifest sequence ({seq}) does not match newest feed entry ({prev}).",
            code="feed_sequence_mismatch",
        )

    # Gap JSONL syntax check
    gap_path = repo_root / "limitations" / "windows-control-gaps.jsonl"
    if gap_path.is_file():
        for idx, line in enumerate(gap_path.read_text(encoding="utf-8-sig").splitlines(), 1):
            if line.strip():
                try:
                    json.loads(line)
                except json.JSONDecodeError as exc:
                    raise CmaError(f"Invalid JSON in {gap_path} line {idx}: {exc}", code="invalid_json") from exc

    return {
        "schemaVersion": 1,
        "valid": True,
        "officialRemote": official,
        "privatePathsSafe": True,
        "packageVersion": str(manifest.get("packageVersion") or ""),
        "sequence": seq,
        "modVersion": str(mod_section.get("version") or ""),
        "skillVersion": str(skill.get("version") or ""),
        "jarSha256": jar_sha,
        "editionCount": len(edition_summaries),
        "editions": edition_summaries,
        "skillSha256": skill_fp,
        "claudeSkillSha256": claude_fp,
    }


def _install_single_skill(
    repo_root: Path,
    shadow_workspace: Path,
    *,
    agent_name: str,
    skill_entry: dict[str, Any],
    dest_root: Path,
    force: bool = False,
    dry_run: bool = False,
) -> dict[str, Any]:
    source = _safe_repo_subpath(repo_root, str(skill_entry.get("path") or ""), f"{agent_name} skill.path")
    expected_fp = str(skill_entry["sha256"]).lower()
    source_fp = compute_tree_fingerprint(source)
    if source_fp != expected_fp:
        raise SafetyError(
            f"Refusing to install {agent_name} skill: fingerprint mismatch (expected {expected_fp}, got {source_fp}).",
            code="skill_fingerprint_mismatch",
        )

    dest_root_abs, dest = _safe_skill_dest(dest_root, str(skill_entry.get("name") or ""), agent_name)
    dest_exists = dest.is_dir()

    if dest_exists and not force:
        existing_fp = compute_tree_fingerprint(dest)
        if existing_fp == source_fp:
            return {
                "agent": agent_name,
                "installed": False,
                "current": True,
                "dryRun": dry_run,
                "version": str(skill_entry.get("version") or ""),
                "destination": str(dest),
                "sha256": source_fp,
            }

    if dry_run:
        return {
            "agent": agent_name,
            "installed": False,
            "current": False,
            "dryRun": True,
            "wouldInstall": True,
            "wouldReplaceExisting": dest_exists,
            "version": str(skill_entry.get("version") or ""),
            "destination": str(dest),
            "sha256": source_fp,
        }

    dest_root_abs.mkdir(parents=True, exist_ok=True)
    assert_no_reparse_components(dest_root_abs)
    stage = dest_root_abs / f".cma-work-stage-{uuid.uuid4().hex}"
    assert_path_within(dest_root_abs, stage)
    stamp = datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%S%fZ")
    prefix = "skill-" if agent_name == "codex" else f"{agent_name}-skill-"
    backup_root = shadow_workspace / "logs" / "package-backups"
    assert_no_reparse_components(backup_root, stop_at=shadow_workspace)
    backup = backup_root / f"{prefix}{stamp}-{uuid.uuid4().hex}"

    try:
        shutil.copytree(source, stage, symlinks=False)
        if compute_tree_fingerprint(stage) != source_fp:
            raise CmaError("Staged skill fingerprint mismatch.", code="stage_mismatch")
        if dest.is_dir():
            assert_path_within(dest_root_abs, dest)
            backup_root.mkdir(parents=True, exist_ok=True)
            shutil.copytree(dest, backup, symlinks=False)
            shutil.rmtree(dest)
        shutil.move(str(stage), str(dest))
    except Exception:
        if stage.exists():
            shutil.rmtree(stage, ignore_errors=True)
        if not dest.exists() and backup.is_dir():
            shutil.copytree(backup, dest)
        raise

    return {
        "agent": agent_name,
        "installed": True,
        "current": True,
        "dryRun": False,
        "version": str(skill_entry.get("version") or ""),
        "destination": str(dest),
        "backup": str(backup) if backup.is_dir() else "",
        "sha256": source_fp,
    }


def install_skill(
    repo_root: Path,
    shadow_workspace: Path,
    *,
    agent: str = "all",
    destination: str | None = None,
    claude_destination: str | None = None,
    force: bool = False,
    dry_run: bool = False,
) -> dict[str, Any]:
    """Install verified Codex and/or Claude Code skill copies with shadow backups."""
    manifest = _load_package_manifest(repo_root)
    want_codex = agent in ("codex", "all")
    want_claude = agent in ("claude", "all")
    claude_entry = manifest.get("claudeSkill")
    if want_claude and not isinstance(claude_entry, dict):
        if agent == "claude":
            raise CmaError("Manifest does not bind a claudeSkill entry.", code="claude_skill_missing")
        want_claude = False

    codex_res: dict[str, Any] | None = None
    claude_res: dict[str, Any] | None = None
    if want_codex:
        if destination:
            droot = Path(os.path.abspath(str(Path(destination).expanduser())))
            assert_no_reparse_components(droot)
        else:
            droot = _get_user_skill_root()
        codex_res = _install_single_skill(
            repo_root,
            shadow_workspace,
            agent_name="codex",
            skill_entry=manifest["skill"],
            dest_root=droot,
            force=force,
            dry_run=dry_run,
        )
    if want_claude and isinstance(claude_entry, dict):
        if claude_destination:
            croot = Path(os.path.abspath(str(Path(claude_destination).expanduser())))
            assert_no_reparse_components(croot)
        else:
            croot = _get_claude_skill_root()
        claude_res = _install_single_skill(
            repo_root,
            shadow_workspace,
            agent_name="claude",
            skill_entry=claude_entry,
            dest_root=croot,
            force=force,
            dry_run=dry_run,
        )

    if not dry_run:
        state = _load_package_state()
        if codex_res is not None:
            state["installedSkillVersion"] = str(manifest["skill"].get("version") or "")
            state["installedSkillFingerprint"] = str(codex_res["sha256"])
        if claude_res is not None and isinstance(claude_entry, dict):
            state["installedClaudeSkillVersion"] = str(claude_entry.get("version") or "")
            state["installedClaudeSkillFingerprint"] = str(claude_res["sha256"])
        state["repositoryRoot"] = str(repo_root)
        _save_package_state(state)

    if agent == "claude" and claude_res is not None:
        return claude_res
    if agent == "codex" and codex_res is not None:
        return codex_res
    assert codex_res is not None
    combined = dict(codex_res)
    combined["agent"] = "all"
    combined["claude"] = claude_res
    return combined


def _collect_instance_ids(id_list: list[str] | None, ids_csv: str | None) -> list[str]:
    refs: list[str] = []
    seen: set[str] = set()
    for raw in id_list or []:
        for part in str(raw).split(","):
            clean = part.strip()
            if clean and clean not in seen:
                seen.add(clean)
                refs.append(clean)
    if ids_csv:
        for part in str(ids_csv).split(","):
            clean = part.strip()
            if clean and clean not in seen:
                seen.add(clean)
                refs.append(clean)
    return refs


def _verify_explicit_manifest_jar(repo_root: Path, jar_path: Path) -> Path:
    """Verify an explicit --jar path is non-slim and its SHA-256 matches an entry in updates/manifest.json."""
    raw = Path(os.path.abspath(str(jar_path.expanduser())))
    assert_no_reparse_components(raw)
    resolved = raw.resolve()
    if not resolved.is_file():
        raise UsageError(f"CMA JAR file does not exist: {resolved}", code="jar_missing")
    if re.search(r"-slim\.jar$", resolved.name, re.IGNORECASE):
        raise SafetyError(
            f"Refusing to install '-slim.jar' artifact: {resolved.name}",
            code="slim_jar_rejected",
        )
    manifest = _load_package_manifest(repo_root)
    mod_section = manifest.get("mod") or {}
    allowed_hashes: set[str] = set()
    root_sha = str(mod_section.get("sha256") or "").strip().lower()
    if root_sha:
        allowed_hashes.add(root_sha)
    for ed in mod_section.get("editions") or []:
        if isinstance(ed, dict):
            s = str(ed.get("sha256") or "").strip().lower()
            if s:
                allowed_hashes.add(s)
    actual_sha = _sha256_file(resolved)
    if actual_sha not in allowed_hashes:
        raise SafetyError(
            f"CMA JAR SHA-256 ({actual_sha}) does not match any verified build in updates/manifest.json.",
            code="sha256_mismatch",
        )
    return resolved


def install_package_jar(
    repo_root: Path,
    prism_root: Path,
    shadow_workspace: Path,
    *,
    instance_ids: list[str],
    jar_path: str | Path | None = None,
    force: bool = False,
    dry_run: bool = False,
) -> dict[str, Any]:
    """Install verified CMA package JAR into one or more Prism instances via instance.install_mod_into_instance."""
    if not instance_ids:
        raise UsageError("Specify at least one target Prism instance via --id or --ids.")

    verified_jar: Path | None = None
    if jar_path is not None and str(jar_path).strip():
        verified_jar = _verify_explicit_manifest_jar(repo_root, Path(jar_path))

    results: list[dict[str, Any]] = []
    failures: list[tuple[str, Exception]] = []
    for ref in instance_ids:
        try:
            inst = resolve_instance(ref, prism_root, shadow_workspace, strict_process_check=True)
            res = install_mod_into_instance(
                inst,
                jar_path=verified_jar,
                auto=(verified_jar is None),
                repo_root=repo_root,
                force=force,
                dry_run=dry_run,
            )
            results.append({"ok": True, **res})
        except Exception as exc:
            if len(instance_ids) == 1:
                raise
            failures.append((ref, exc))
            results.append(
                {
                    "ok": False,
                    "instance": ref,
                    "errorCode": getattr(exc, "error_code", type(exc).__name__),
                    "error": str(exc),
                }
            )

    if failures:
        all_safety = all(isinstance(exc, SafetyError) for _, exc in failures)
        summary = "; ".join(f"{ref}: {exc}" for ref, exc in failures)
        err_cls = SafetyError if all_safety else CmaError
        raise err_cls(
            f"Failed to install CMA JAR into {len(failures)}/{len(instance_ids)} instance(s): {summary}",
            code="package_jar_install_failed",
            details={"results": results},
        )

    return {
        "dryRun": dry_run,
        "count": len(results),
        "results": results,
    }


def get_package_status(
    repo_root: Path,
    *,
    fetch_remote: bool = False,
    shadow_workspace: Path | None = None,
    agent: str | None = None,
) -> dict[str, Any]:
    """Return package status matching Get-CmaPackageStatus.ps1."""
    manifest = _load_package_manifest(repo_root)
    cfg = _load_package_config()
    state = _load_package_state()
    official = _is_official_remote(repo_root, manifest)

    remote_info: dict[str, Any] = {
        "remoteStatus": "not_checked",
        "remoteManifest": None,
        "remoteError": "",
    }
    if fetch_remote:
        remote_info = _fetch_remote_manifest(repo_root, manifest, str(cfg.get("updateChannel") or "stable"))

    rm = remote_info.get("remoteManifest")
    skill = manifest.get("skill") or {}
    skill_info = _inspect_installed_skill_fingerprint(
        _get_user_skill_root(), str(skill.get("name") or "cma-work"), "codex"
    )
    skill_dest = skill_info["path"]
    installed_skill_fp = skill_info["fingerprint"]

    claude = manifest.get("claudeSkill")
    claude_bound = isinstance(claude, dict)
    if claude_bound:
        claude_info = _inspect_installed_skill_fingerprint(
            _get_claude_skill_root(), str(claude.get("name") or "cma-work"), "claude"
        )
        claude_dest: Path | None = claude_info["path"]
        installed_claude_fp = claude_info["fingerprint"]
    else:
        claude_dest = None
        installed_claude_fp = ""

    feed_path = _safe_repo_subpath(repo_root, str(manifest.get("feedPath") or "updates/feed.jsonl"), "feedPath")
    if shadow_workspace is not None and agent:
        last_seen = _get_last_seen_sequence(shadow_workspace, agent)
    else:
        last_seen = int(state.get("lastLearnedSequence", 0))
    new_entries = _read_feed_entries(feed_path, after_sequence=last_seen)
    jar_policy = str(cfg.get("jarInstallPolicy") or "")
    onboarding_question = (
        ""
        if jar_policy
        else (
            "Should future CMA mod JAR updates install automatically into configured Prism instances "
            "or ask first? Persist the choice via `cma package preference --jar-policy <automatic|ask>`."
        )
    )

    return {
        "schemaVersion": 1,
        "repository": str(repo_root),
        "officialRemote": official,
        "packageVersion": str(manifest.get("packageVersion") or ""),
        "sequence": int(manifest.get("sequence", 0)),
        "modVersion": str((manifest.get("mod") or {}).get("version") or ""),
        "skillVersion": str(skill.get("version") or ""),
        "installedSkillPath": str(skill_dest),
        "installedSkillCurrent": bool(installed_skill_fp and installed_skill_fp == str(skill.get("sha256") or "").lower()),
        "claudeSkillVersion": str(claude.get("version") or "") if claude_bound else "",
        "installedClaudeSkillPath": str(claude_dest) if claude_dest else "",
        "installedClaudeSkillCurrent": bool(
            claude_bound and installed_claude_fp and installed_claude_fp == str(claude.get("sha256") or "").lower()
        ),
        "updateChannel": str(cfg.get("updateChannel") or "stable"),
        "jarInstallPolicy": jar_policy,
        "onboardingQuestion": onboarding_question,
        "configuredInstances": list(cfg.get("instances") or []),
        "remoteStatus": remote_info["remoteStatus"],
        "remoteSequence": int(rm.get("sequence", 0)) if isinstance(rm, dict) else 0,
        "remoteError": remote_info["remoteError"],
        "remoteReleaseTag": str(rm.get("releaseTag") or "") if isinstance(rm, dict) else "",
        "remoteModSha256": str((rm.get("mod") or {}).get("sha256") or "") if isinstance(rm, dict) else "",
        "newEntries": new_entries,
    }


# --- CLI Subcommand Handlers ---


def _cmd_self_install(args: argparse.Namespace) -> int:
    as_json = bool(getattr(args, "json", False))
    result = run_self_install(
        repo=getattr(args, "repo", None),
        prism=getattr(args, "prism", None),
        shadow=getattr(args, "shadow", None),
        skip_pip=bool(args.skip_pip),
    )
    lines = [
        "CMA CLI installed:",
        f"  config:  {result['configFile']}",
        f"  repo:    {result['repoRoot']}",
        f"  prism:   {result['prismRoot']}",
        f"  shadow:  {result['shadowWorkspace']}",
        f"  python:  {result['pythonExe']}",
        f"  .pth:    {result['pthFile']}",
        f"  shims:   {', '.join(result['shims'])}",
        f"  pip:     {'installed' if result['pipInstall']['ok'] else result['pipInstall']['reason']}",
    ]
    pu = result["pathUpdate"]
    if pu.get("updated"):
        lines.append(f"  PATH:    added {pu['binDir']} (REG_EXPAND_SZ, WM_SETTINGCHANGE broadcast)")
    elif pu.get("alreadyPresent"):
        lines.append(f"  PATH:    already contains {pu['binDir']}")
    elif pu.get("note"):
        lines.append(f"  PATH:    {pu['note']}")
    return emit_success("self-install", result, as_json=as_json, text="\n".join(lines))


def _cmd_doctor(args: argparse.Namespace) -> int:
    as_json = bool(getattr(args, "json", False))
    result = run_doctor(
        repo=getattr(args, "repo", None),
        prism=getattr(args, "prism", None),
        shadow=getattr(args, "shadow", None),
    )
    jdks = result["jdks"]["byMajor"]
    lines = [
        f"CMA Doctor: {'HEALTHY' if result['healthy'] else 'ISSUES FOUND'}",
        f"  cma on PATH:   {result['cmaOnPath'] or '(not on PATH)'}",
        f"  python:        {result['python']['version']} ({result['python']['executable']})",
        f"  repo:          {result['repoRoot'] or '(not found)'}  [protocol editions: {result['protocolManifest']['editionCount']}]",
        f"  prism:         {result['prismRoot']}  [instances: {result['prismInstanceCount']}]",
        f"  shadow:        {result['shadowWorkspace'] or '(invalid)'}",
        f"  JDKs:          17={'OK' if jdks['17'] else 'MISSING'}  21={'OK' if jdks['21'] else 'MISSING'}  25={'OK' if jdks['25'] else 'MISSING'}",
        f"  bridges:       {result['runningBridgeCount']} running",
        f"  sessions:      {result['activeSessionCount']} active",
    ]
    for label, sinfo in result["skills"].items():
        lines.append(f"  skill ({label}): {'current' if sinfo['current'] else 'OUT OF DATE'} ({sinfo['path']})")
    if result["errors"]:
        lines.append("Errors:")
        for e in result["errors"]:
            lines.append(f"  - {e}")
    if result["warnings"]:
        lines.append("Warnings:")
        for w in result["warnings"]:
            lines.append(f"  - {w}")
    if result["remediations"]:
        lines.append("Recommended actions:")
        for r in result["remediations"]:
            lines.append(f"  - {r}")
    emit_success("doctor", result, as_json=as_json, text="\n".join(lines))
    return EXIT_OK if result["healthy"] else EXIT_FAIL


def _cmd_update_check(args: argparse.Namespace) -> int:
    as_json = bool(getattr(args, "json", False))
    paths = resolve_paths(
        repo=getattr(args, "repo", None),
        prism=getattr(args, "prism", None),
        shadow=getattr(args, "shadow", None),
    )
    manifest = _load_package_manifest(paths.repo_root)
    feed_path = _safe_repo_subpath(paths.repo_root, str(manifest.get("feedPath") or "updates/feed.jsonl"), "feedPath")
    all_entries = _read_feed_entries(feed_path, after_sequence=0)
    newest_seq = max((int(e.get("sequence", 0)) for e in all_entries), default=0)
    last_seen = args.since if args.since is not None else _get_last_seen_sequence(paths.shadow_workspace, args.agent)
    unread = [e for e in all_entries if int(e.get("sequence", 0)) > last_seen]

    remote_info: dict[str, Any] = {"remoteStatus": "not_checked", "remoteSequence": 0, "remoteError": ""}
    if args.fetch_remote:
        cfg = _load_package_config()
        rm_res = _fetch_remote_manifest(paths.repo_root, manifest, str(cfg.get("updateChannel") or "stable"))
        rm = rm_res.get("remoteManifest")
        remote_info = {
            "remoteStatus": rm_res["remoteStatus"],
            "remoteSequence": int(rm.get("sequence", 0)) if isinstance(rm, dict) else 0,
            "remoteError": rm_res["remoteError"],
        }

    enriched = [{**e, "flags": _feed_entry_flags(e)} for e in unread]
    data = {
        "agent": args.agent,
        "manifestSequence": int(manifest.get("sequence", 0)),
        "packageVersion": str(manifest.get("packageVersion") or ""),
        "lastSeenSequence": last_seen,
        "newestSequence": newest_seq,
        "unreadCount": len(enriched),
        "unreadEntries": enriched,
        **remote_info,
    }
    if not enriched:
        text = f"CMA update feed: nothing new since sequence {last_seen} (newest {newest_seq})."
    else:
        lines = [f"CMA update feed: {len(enriched)} unread entr{'y' if len(enriched) == 1 else 'ies'} since #{last_seen} (newest #{newest_seq}):"]
        for e in enriched:
            lines.append(f"  #{e['sequence']} ({e.get('publishedAt', '')}) {e.get('packageVersion', '')} [{', '.join(e.get('actions') or [])}]")
            if e["flags"]:
                lines.append(f"    ATTENTION: {'; '.join(e['flags'])}")
            lines.append(f"    {e.get('summary', '')}")
        lines.append(f"Run `cma update ack --agent {args.agent}` after reading and acting on these entries.")
        text = "\n".join(lines)
    return emit_success("update check", data, as_json=as_json, text=text)


def _cmd_update_ack(args: argparse.Namespace) -> int:
    as_json = bool(getattr(args, "json", False))
    paths = resolve_paths(
        repo=getattr(args, "repo", None),
        prism=getattr(args, "prism", None),
        shadow=getattr(args, "shadow", None),
        ensure_shadow=True,
    )
    manifest = _load_package_manifest(paths.repo_root)
    feed_path = _safe_repo_subpath(paths.repo_root, str(manifest.get("feedPath") or "updates/feed.jsonl"), "feedPath")
    all_entries = _read_feed_entries(feed_path, after_sequence=0)
    newest_seq = max((int(e.get("sequence", 0)) for e in all_entries), default=int(manifest.get("sequence", 0)))
    target_seq = args.sequence if args.sequence is not None else newest_seq
    if target_seq < 0:
        raise UsageError(f"--sequence must be non-negative, got {target_seq}")

    seen_file = _seen_file_for_agent(paths.shadow_workspace, args.agent)
    if seen_file is not None:
        seen_file.parent.mkdir(parents=True, exist_ok=True)
        lock_path = seen_file.parent / f"{seen_file.name}.lock"
        lock_flags = os.O_CREAT | os.O_RDWR | getattr(os, "O_BINARY", 0)
        lock_fd = os.open(str(lock_path), lock_flags, 0o600)
        try:
            for attempt in range(40):
                try:
                    if is_windows():
                        import msvcrt

                        os.lseek(lock_fd, 0, os.SEEK_SET)
                        msvcrt.locking(lock_fd, msvcrt.LK_NBLCK, 1)
                    else:
                        import fcntl

                        fcntl.flock(lock_fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
                    break
                except OSError:
                    if attempt == 39:
                        raise CmaError(f"Timed out acquiring feed cursor lock: {lock_path}", code="lock_timeout")
                    time.sleep(0.05)
            try:
                existing_seq = _get_last_seen_sequence(paths.shadow_workspace, args.agent)
                target_seq = max(existing_seq, target_seq)
                atomic_write_text(seen_file, f"{target_seq}\n")
            finally:
                if is_windows():
                    import msvcrt

                    os.lseek(lock_fd, 0, os.SEEK_SET)
                    msvcrt.locking(lock_fd, msvcrt.LK_UNLCK, 1)
                else:
                    import fcntl

                    fcntl.flock(lock_fd, fcntl.LOCK_UN)
        finally:
            os.close(lock_fd)

    if args.agent in ("codex", "cli"):
        state = _load_package_state()
        if target_seq > int(state.get("lastLearnedSequence", 0)):
            state["lastLearnedSequence"] = target_seq
            state["repositoryRoot"] = str(paths.repo_root)
            _save_package_state(state)

    data = {
        "agent": args.agent,
        "acknowledgedSequence": target_seq,
        "seenFile": str(seen_file) if seen_file else None,
    }
    return emit_success(
        "update ack",
        data,
        as_json=as_json,
        text=f"Acknowledged CMA update feed up to sequence {target_seq} (agent={args.agent}).",
    )


def _cmd_update_apply(args: argparse.Namespace) -> int:
    as_json = bool(getattr(args, "json", False))
    paths = resolve_paths(
        repo=getattr(args, "repo", None),
        prism=getattr(args, "prism", None),
        shadow=getattr(args, "shadow", None),
        ensure_shadow=not args.dry_run,
    )
    status = get_package_status(paths.repo_root, fetch_remote=not args.no_fetch)

    # Never mutate a dirty checkout when applying a remote Git update.
    if status["remoteStatus"] == "update_available":
        dirty_proc = subprocess.run(
            ["git", "-C", str(paths.repo_root), "status", "--porcelain"],
            stdin=subprocess.DEVNULL,
            capture_output=True,
            text=True,
            timeout=10,
            check=False,
        )
        if dirty_proc.stdout.strip():
            raise SafetyError(
                "Refusing to apply remote update on a dirty CMA Git working tree.",
                code="dirty_working_tree",
            )
        if not args.dry_run:
            manifest = _load_package_manifest(paths.repo_root)
            cfg = _load_package_config()
            if str(cfg.get("updateChannel") or "stable") == "development":
                branch = str(manifest.get("defaultBranch") or "main")
                m = subprocess.run(
                    ["git", "-C", str(paths.repo_root), "merge", "--ff-only", f"origin/{branch}"],
                    stdin=subprocess.DEVNULL,
                    capture_output=True,
                    text=True,
                    timeout=30,
                    check=False,
                )
                if m.returncode != 0:
                    raise CmaError("CMA repository update did not fast-forward cleanly.", code="git_ff_failed")
            else:
                tag = status["remoteReleaseTag"]
                if not _RELEASE_TAG_RE.match(tag):
                    raise CmaError("Checked stable release tag is missing or invalid.", code="invalid_release_tag")
                f_proc = subprocess.run(
                    ["git", "-C", str(paths.repo_root), "fetch", "--quiet", "origin", f"refs/tags/{tag}:refs/tags/{tag}"],
                    stdin=subprocess.DEVNULL,
                    capture_output=True,
                    text=True,
                    timeout=30,
                    check=False,
                )
                if f_proc.returncode != 0:
                    raise CmaError("Failed to fetch the latest stable CMA tag.", code="git_fetch_failed")
                show_p = subprocess.run(
                    ["git", "-C", str(paths.repo_root), "show", f"refs/tags/{tag}:updates/manifest.json"],
                    stdin=subprocess.DEVNULL,
                    capture_output=True,
                    text=True,
                    timeout=10,
                    check=False,
                )
                if show_p.returncode != 0:
                    raise CmaError("Checked stable release tag has no updates/manifest.json.", code="manifest_missing")
                cand = json.loads(show_p.stdout)
                if (
                    int(cand.get("sequence", 0)) != int(status["remoteSequence"])
                    or str((cand.get("mod") or {}).get("sha256") or "") != status["remoteModSha256"]
                ):
                    raise SafetyError("Fetched stable tag does not match checked release manifest.", code="tag_mismatch")
                m = subprocess.run(
                    ["git", "-C", str(paths.repo_root), "merge", "--ff-only", f"refs/tags/{tag}"],
                    stdin=subprocess.DEVNULL,
                    capture_output=True,
                    text=True,
                    timeout=30,
                    check=False,
                )
                if m.returncode != 0:
                    raise CmaError("CMA repository update did not fast-forward cleanly.", code="git_ff_failed")

    running_bridges = _discover_running_bridges(paths.shadow_workspace)
    validation = verify_package(
        paths.repo_root,
        allow_non_official_remote=bool(getattr(args, "allow_non_official_remote", False)),
    )
    skill_res = install_skill(
        paths.repo_root,
        paths.shadow_workspace,
        agent=args.skill_agent,
        dry_run=args.dry_run,
    )

    cfg = _load_package_config()
    jar_policy = str(cfg.get("jarInstallPolicy") or "")
    explicit_instances = _collect_instance_ids(getattr(args, "instance", None), None)
    configured_instances = [
        item for item in (cfg.get("instances") or []) if isinstance(item, dict) and str(item.get("name") or "").strip()
    ]
    should_install_jars = bool(args.approve_jar_install) or (
        jar_policy == "automatic" and bool(explicit_instances or configured_instances)
    )

    jar_results: list[dict[str, Any]] = []
    if should_install_jars:
        targets_to_install: list[tuple[str, Path]] = []
        if explicit_instances:
            for name in explicit_instances:
                targets_to_install.append((name, paths.prism_root))
        else:
            for item in configured_instances:
                inst_name = str(item.get("name") or "").strip()
                item_prism = str(item.get("prismRoot") or "").strip()
                p_root = resolve_prism_root(item_prism) if item_prism else paths.prism_root
                targets_to_install.append((inst_name, p_root))

        for inst_name, p_root in targets_to_install:
            try:
                inst = resolve_instance(inst_name, p_root, paths.shadow_workspace, strict_process_check=True)
                res = install_mod_into_instance(
                    inst,
                    auto=True,
                    repo_root=paths.repo_root,
                    dry_run=args.dry_run,
                )
                jar_results.append({"ok": True, "installed": not args.dry_run, "result": "dry-run" if args.dry_run else "installed", **res})
            except SafetyError as exc:
                is_skipped = exc.error_code in {"no_matching_edition", "edition_not_found", "manifest_edition_missing"}
                is_pending = exc.error_code == "client_running"
                jar_results.append(
                    {
                        "ok": False,
                        "installed": False,
                        "skipped": is_skipped,
                        "instance": inst_name,
                        "result": "pending" if is_pending else ("skipped" if is_skipped else "blocked"),
                        "pending": is_pending,
                        "errorCode": exc.error_code,
                        "reason": str(exc),
                    }
                )
            except CmaError as exc:
                is_skipped = exc.error_code in {"no_matching_edition", "edition_not_found", "manifest_edition_missing"}
                jar_results.append(
                    {
                        "ok": False,
                        "installed": False,
                        "skipped": is_skipped,
                        "instance": inst_name,
                        "result": "skipped" if is_skipped else "failed",
                        "pending": not is_skipped,
                        "errorCode": exc.error_code,
                        "reason": str(exc),
                    }
                )

    has_pending_jar = any(bool(r.get("pending")) for r in jar_results)
    jar_note = ""
    if running_bridges and not jar_results:
        jar_note = (
            f"Skipped JAR swaps while {len(running_bridges)} Minecraft client bridge(s) are running; "
            "close clients and run `cma instance install --id <name> --auto`."
        )
    elif has_pending_jar:
        jar_note = (
            "One or more JAR installs are pending (client running or install deferred); "
            "close clients and run `cma instance install --id <name> --auto`."
        )

    if not args.dry_run:
        state = _load_package_state()
        state["lastLearnedSequence"] = int(validation["sequence"])
        state["pendingPackageSequence"] = int(validation["sequence"]) if (has_pending_jar or (running_bridges and not jar_results)) else 0
        state["repositoryRoot"] = str(paths.repo_root)
        _save_package_state(state)

    data = {
        "dryRun": args.dry_run,
        "remoteStatus": status["remoteStatus"],
        "package": validation,
        "skill": skill_res,
        "jarInstallPolicy": jar_policy,
        "jarResults": jar_results,
        "runningBridgeCount": len(running_bridges),
        "jarNote": jar_note,
    }
    text = (
        f"CMA update {'dry-run' if args.dry_run else 'applied'}: "
        f"package {validation['packageVersion']} (seq {validation['sequence']}), remote={status['remoteStatus']}"
    )
    if jar_results:
        text += f", jars={len(jar_results)}"
    if jar_note:
        text += f"\n  {jar_note}"
    return emit_success("update apply", data, as_json=as_json, text=text)


def _cmd_package_status(args: argparse.Namespace) -> int:
    as_json = bool(getattr(args, "json", False))
    paths = resolve_paths(
        repo=getattr(args, "repo", None),
        prism=getattr(args, "prism", None),
        shadow=getattr(args, "shadow", None),
    )
    st = get_package_status(paths.repo_root, fetch_remote=args.fetch_remote)
    lines = [
        f"CMA Package Status: {st['packageVersion']} (sequence {st['sequence']}, mod {st['modVersion']})",
        f"  repo:           {st['repository']} (officialRemote={st['officialRemote']})",
        f"  codex skill:    v{st['skillVersion']}  current={st['installedSkillCurrent']}  ({st['installedSkillPath']})",
        f"  claude skill:   v{st['claudeSkillVersion']}  current={st['installedClaudeSkillCurrent']}  ({st['installedClaudeSkillPath']})",
        f"  channel/policy: channel={st['updateChannel']}  jarPolicy={st['jarInstallPolicy'] or '(unset)'}",
        f"  remote:         {st['remoteStatus']}" + (f" (seq {st['remoteSequence']})" if st["remoteSequence"] else ""),
        f"  unread feed:    {len(st['newEntries'])} entr{'y' if len(st['newEntries']) == 1 else 'ies'}",
    ]
    return emit_success("package status", st, as_json=as_json, text="\n".join(lines))


def _cmd_package_verify(args: argparse.Namespace) -> int:
    as_json = bool(getattr(args, "json", False))
    paths = resolve_paths(
        repo=getattr(args, "repo", None),
        prism=getattr(args, "prism", None),
        shadow=getattr(args, "shadow", None),
    )
    res = verify_package(paths.repo_root, allow_non_official_remote=args.allow_non_official_remote)
    text = (
        f"OK package {res['packageVersion']} (seq {res['sequence']}, {res['editionCount']} edition JARs verified, "
        f"skill={res['skillSha256'][:12]}..., claude={res['claudeSkillSha256'][:12]}...)"
    )
    return emit_success("package verify", res, as_json=as_json, text=text)


def _cmd_package_install_skill(args: argparse.Namespace) -> int:
    as_json = bool(getattr(args, "json", False))
    paths = resolve_paths(
        repo=getattr(args, "repo", None),
        prism=getattr(args, "prism", None),
        shadow=getattr(args, "shadow", None),
        ensure_shadow=not args.dry_run,
    )
    res = install_skill(
        paths.repo_root,
        paths.shadow_workspace,
        agent=args.agent,
        destination=args.destination,
        claude_destination=args.claude_destination,
        force=args.force,
        dry_run=args.dry_run,
    )
    if args.agent == "all":
        claude_part = res.get("claude") or {}
        text = (
            f"Codex skill: installed={res.get('installed')} current={res.get('current')} -> {res.get('destination')}\n"
            f"Claude skill: installed={claude_part.get('installed')} current={claude_part.get('current')} -> {claude_part.get('destination')}"
        )
    else:
        text = f"{res.get('agent')} skill: installed={res.get('installed')} current={res.get('current')} -> {res.get('destination')}"
    return emit_success("package install-skill", res, as_json=as_json, text=text)


def _cmd_package_install_jar(args: argparse.Namespace) -> int:
    as_json = bool(getattr(args, "json", False))
    paths = resolve_paths(
        repo=getattr(args, "repo", None),
        prism=getattr(args, "prism", None),
        shadow=getattr(args, "shadow", None),
    )
    instance_ids = _collect_instance_ids(getattr(args, "id", None), getattr(args, "ids", None))
    res = install_package_jar(
        paths.repo_root,
        paths.prism_root,
        paths.shadow_workspace,
        instance_ids=instance_ids,
        jar_path=getattr(args, "jar", None),
        force=bool(args.force),
        dry_run=bool(args.dry_run),
    )
    lines = [
        f"CMA package JAR {'dry-run' if res['dryRun'] else 'installed'} for {res['count']} instance(s):"
    ]
    for item in res["results"]:
        lines.append(
            f"  {item.get('instance')}: {item.get('installed')}  sha256={str(item.get('sha256', ''))[:16]}..."
        )
        for warn in item.get("warnings") or []:
            lines.append(f"    WARNING: {warn}")
    return emit_success("package install-jar", res, as_json=as_json, text="\n".join(lines))


def _cmd_package_preference(args: argparse.Namespace) -> int:
    as_json = bool(getattr(args, "json", False))
    cfg = _load_package_config()
    mutated = False
    if args.jar_policy:
        cfg["jarInstallPolicy"] = args.jar_policy
        mutated = True
    if args.channel:
        cfg["updateChannel"] = args.channel
        mutated = True
    if args.replace_instances or args.instance:
        instances: list[dict[str, Any]] = [] if args.replace_instances else list(cfg.get("instances") or [])
        for name in args.instance or []:
            clean = name.strip()
            if not clean:
                continue
            instances = [item for item in instances if str(item.get("name", "")) != clean]
            instances.append({"name": clean, "prismRoot": args.prism_root or ""})
        cfg["instances"] = instances
        mutated = True
    if mutated:
        _save_package_config(cfg)

    text = (
        f"Package preferences: channel={cfg['updateChannel']}  "
        f"jarInstallPolicy={cfg['jarInstallPolicy'] or '(unset)'}  "
        f"instances={len(cfg.get('instances') or [])}"
    )
    return emit_success("package preference", cfg, as_json=as_json, text=text)


def _extract_json_path_value(node: Any, dot_path: str) -> Any:
    cur = node
    for part in dot_path.split("."):
        part = part.strip()
        if not part:
            raise UsageError(f"Invalid empty segment in --json-path '{dot_path}'.")
        if isinstance(cur, dict) and part in cur:
            cur = cur[part]
        elif isinstance(cur, list) and part.isascii() and part.isdigit():
            idx = int(part)
            if 0 <= idx < len(cur):
                cur = cur[idx]
            else:
                raise UsageError(f"Secret at JSON path '{dot_path}' is missing.")
        else:
            raise UsageError(f"Secret at JSON path '{dot_path}' is missing.")
    return cur


def _extract_secret_strings_from_json(node: Any, out: list[str]) -> None:
    if isinstance(node, dict):
        for k, v in node.items():
            if isinstance(v, str) and len(v) >= 8 and _CONFIG_SECRET_KEY_RE.search(str(k)):
                out.append(v)
            elif isinstance(v, (dict, list)):
                _extract_secret_strings_from_json(v, out)
    elif isinstance(node, list):
        for item in node:
            _extract_secret_strings_from_json(item, out)


def _collect_redact_tokens(args: argparse.Namespace) -> list[str]:
    tokens: list[str] = []
    config_file = getattr(args, "config_file", None)
    json_paths = list(getattr(args, "json_path", None) or [])

    if json_paths and not config_file:
        raise UsageError("--json-path requires --config-file.")

    if config_file:
        cfg_path = Path(config_file).expanduser()
        if not cfg_path.is_file():
            raise CmaError(f"Config file not found for redaction: {cfg_path}", code="file_missing")
        try:
            parsed = json.loads(cfg_path.read_text(encoding="utf-8-sig"))
        except (OSError, json.JSONDecodeError) as exc:
            raise CmaError(f"Failed to read JSON config file {cfg_path}: {exc}", code="invalid_json") from exc
        if json_paths:
            for jp in json_paths:
                val = _extract_json_path_value(parsed, jp)
                secret = str(val) if val is not None else ""
                if len(secret) < 8:
                    raise UsageError(f"Secret at JSON path '{jp}' is missing or too short (< 8 chars) to redact safely.")
                tokens.append(secret)
        else:
            found: list[str] = []
            _extract_secret_strings_from_json(parsed, found)
            if not found:
                raise UsageError(
                    "No secret values (>= 8 chars) found in --config-file; specify --json-path to select a field."
                )
            tokens.extend(found)

    for tok_file in getattr(args, "extra_token_file", None) or []:
        tf_path = Path(tok_file).expanduser()
        if not tf_path.is_file():
            raise CmaError(f"Token file not found: {tf_path}", code="file_missing")
        try:
            for line in tf_path.read_text(encoding="utf-8-sig").splitlines():
                t = line.strip()
                if len(t) >= 8:
                    tokens.append(t)
        except OSError as exc:
            raise CmaError(f"Failed to read token file {tf_path}: {exc}", code="file_unreadable") from exc

    if getattr(args, "stdin_tokens", False):
        if "-" in args.paths:
            raise UsageError("Cannot combine `--stdin-tokens` with stdin (`-`) content path.")
        for line in sys.stdin.read().splitlines():
            t = line.strip()
            if len(t) >= 8:
                tokens.append(t)

    for raw_tok in getattr(args, "extra_token", None) or []:
        if raw_tok and len(raw_tok) >= 8:
            tokens.append(raw_tok)

    deduped: list[str] = []
    seen: set[str] = set()
    for t in tokens:
        if t not in seen:
            seen.add(t)
            deduped.append(t)
    return deduped


def _cmd_redact(args: argparse.Namespace) -> int:
    as_json = bool(getattr(args, "json", False))
    since_minutes = getattr(args, "since_minutes", None)
    max_bytes = int(getattr(args, "max_bytes", 314572800))
    if since_minutes is not None and since_minutes < 0:
        raise UsageError(f"--since-minutes must be non-negative, got {since_minutes}")
    if max_bytes < 0:
        raise UsageError(f"--max-bytes must be non-negative, got {max_bytes}")

    extra_tokens = _collect_redact_tokens(args)
    cutoff_ts: float | None = (time.time() - float(since_minutes) * 60.0) if since_minutes is not None else None

    results: list[dict[str, Any]] = []
    outputs: list[str] = []
    locked_files: list[str] = []
    scanned_count = 0
    skipped_size = 0
    skipped_age = 0
    saw_directory = False

    def _process_file(fp: Path, *, explicit: bool) -> None:
        nonlocal scanned_count, skipped_size, skipped_age
        if is_reparse_or_symlink(fp):
            return
        try:
            st = fp.stat()
        except OSError:
            locked_files.append(str(fp))
            return
        if cutoff_ts is not None and st.st_mtime < cutoff_ts:
            skipped_age += 1
            return
        if max_bytes > 0 and st.st_size > max_bytes:
            skipped_size += 1
            return
        try:
            original = fp.read_text(encoding="utf-8", errors="replace")
        except OSError:
            locked_files.append(str(fp))
            return
        scanned_count += 1
        redacted = redact_text(original, extra_tokens=extra_tokens)
        changed = redacted != original
        if args.in_place and changed:
            try:
                atomic_write_text(fp, redacted)
            except OSError:
                locked_files.append(str(fp))
                return
        if explicit or changed:
            results.append(
                {
                    "path": str(fp),
                    "changed": changed,
                    "inPlace": bool(args.in_place),
                    "redactions": redacted.count(REDACTED),
                }
            )
        if explicit:
            outputs.append(redacted)

    for raw_path in args.paths:
        if raw_path == "-":
            if args.in_place:
                raise UsageError("Cannot combine `--in-place` with stdin (`-`).")
            original = sys.stdin.read()
            scanned_count += 1
            redacted = redact_text(original, extra_tokens=extra_tokens)
            changed = redacted != original
            results.append({"path": "-", "changed": changed, "inPlace": False, "redactions": redacted.count(REDACTED)})
            outputs.append(redacted)
            continue

        p = Path(raw_path).expanduser()
        if not p.exists():
            raise CmaError(f"Path not found for redaction: {p}", code="file_missing")
        if p.is_dir():
            saw_directory = True
            for dirpath, _dirnames, filenames in os.walk(str(p), followlinks=False):
                for fname in sorted(filenames, key=str.lower):
                    _process_file(Path(dirpath) / fname, explicit=False)
        elif p.is_file():
            _process_file(p.resolve(), explicit=True)
        else:
            raise CmaError(f"Unsupported path type for redaction: {p}", code="file_missing")

    if not as_json and not args.in_place and not saw_directory and len(outputs) == 1 and not locked_files:
        sys.stdout.write(outputs[0])
        if outputs[0] and not outputs[0].endswith("\n"):
            sys.stdout.write("\n")
        return EXIT_OK

    changed_count = sum(1 for r in results if r["changed"])
    lines = [
        f"  {r['path']}: {'REDACTED' if r['changed'] else 'clean'} (markers={r['redactions']}, inPlace={r['inPlace']})"
        for r in results
    ]
    lines.append(
        f"Scanned {scanned_count} file(s): {changed_count} redacted, "
        f"{len(locked_files)} locked/unreadable skipped, {skipped_size} oversized skipped, {skipped_age} older skipped."
    )
    if locked_files:
        lines.append("Locked/unreadable files (first 10):")
        for lf in locked_files[:10]:
            lines.append(f"  {lf}")
    return emit_success(
        "redact",
        {
            "files": results,
            "scannedCount": scanned_count,
            "changedCount": changed_count,
            "skippedLockedCount": len(locked_files),
            "skippedLocked": locked_files[:20],
            "skippedSizeCount": skipped_size,
            "skippedAgeCount": skipped_age,
            "inPlace": bool(args.in_place),
        },
        as_json=as_json,
        text="\n".join(lines),
        tokens=extra_tokens,
    )


# --- Registration ---


def _add_common_flags(parser: argparse.ArgumentParser) -> None:
    parser.add_argument("--json", action="store_true", default=argparse.SUPPRESS, help="Emit JSON envelope")
    parser.add_argument("--repo", default=argparse.SUPPRESS, help="Override CMA repository root")
    parser.add_argument("--prism", default=argparse.SUPPRESS, help="Override Prism Launcher data root")
    parser.add_argument("--shadow", default=argparse.SUPPRESS, help="Override external shadow workspaces root")


def register_package_commands(subparsers: argparse._SubParsersAction[argparse.ArgumentParser]) -> None:
    """Register top-level `doctor`, `self-install`, `update`, `package`, and `redact` commands."""
    # doctor
    p_doc = subparsers.add_parser("doctor", help="Check PATH, Python, repo, Prism, JDKs, bridges, sessions, and skills")
    _add_common_flags(p_doc)
    p_doc.set_defaults(handler=_cmd_doctor, command_name="doctor")

    # self-install
    p_inst = subparsers.add_parser("self-install", help="Configure CMA CLI, write .pth + ~/.local/bin shims, update PATH")
    p_inst.add_argument("--repo", default=argparse.SUPPRESS, help="CMA repository checkout root")
    p_inst.add_argument("--prism", default=argparse.SUPPRESS, help="PrismLauncher root directory")
    p_inst.add_argument("--shadow", default=argparse.SUPPRESS, help="External shadow workspace root")
    p_inst.add_argument("--skip-pip", action="store_true", help="Skip optional pip editable install (use .pth + shims only)")
    p_inst.add_argument("--json", action="store_true", default=argparse.SUPPRESS, help="Emit JSON envelope")
    p_inst.set_defaults(handler=_cmd_self_install, command_name="self-install")

    # update <check|ack|apply>
    p_upd = subparsers.add_parser("update", help="Check, acknowledge, or apply CMA package/feed updates")
    u_sub = p_upd.add_subparsers(dest="update_op", metavar="<op>")
    p_upd.set_defaults(
        handler=lambda _a: (_ for _ in ()).throw(UsageError("Specify an update subcommand: check, ack, apply")),
        command_name="update",
    )

    p_uchk = u_sub.add_parser("check", help="Show unread update feed entries and optionally check remote")
    p_uchk.add_argument("--fetch-remote", action="store_true", help="Check official remote for newer release/branch manifest")
    p_uchk.add_argument("--since", type=int, default=None, help="Show entries after this sequence number")
    p_uchk.add_argument("--agent", choices=["cli", "codex", "claude"], default="cli", help="Seen-sequence tracker scope")
    _add_common_flags(p_uchk)
    p_uchk.set_defaults(handler=_cmd_update_check, command_name="update check")

    p_uack = u_sub.add_parser("ack", help="Acknowledge update feed entries up to the newest (or given) sequence")
    p_uack.add_argument("--sequence", type=int, default=None, help="Sequence number to acknowledge (default: newest)")
    p_uack.add_argument("--agent", choices=["cli", "codex", "claude"], default="cli", help="Seen-sequence tracker scope")
    _add_common_flags(p_uack)
    p_uack.set_defaults(handler=_cmd_update_ack, command_name="update ack")

    p_uapp = u_sub.add_parser("apply", help="Verify package and apply clean fast-forward + verified skill/JAR refresh")
    p_uapp.add_argument("--no-fetch", action="store_true", help="Skip remote fetch; verify and refresh local checkout only")
    p_uapp.add_argument("--skill-agent", choices=["codex", "claude", "all"], default="all", help="Which user skill copy to refresh")
    p_uapp.add_argument("--approve-jar-install", action="store_true", help="Approve verified JAR install into target or configured stopped instances")
    p_uapp.add_argument("--instance", action="append", help="Prism instance ID/name to update when --approve-jar-install is set (repeatable)")
    p_uapp.add_argument("--allow-non-official-remote", action="store_true", help="Explicitly allow applying updates on a non-official fork remote")
    p_uapp.add_argument("--dry-run", action="store_true", help="Preview update actions without modifying files")
    _add_common_flags(p_uapp)
    p_uapp.set_defaults(handler=_cmd_update_apply, command_name="update apply")

    # package <status|verify|install-skill|install-jar|preference>
    p_pkg = subparsers.add_parser("package", help="Inspect, verify, configure, and install CMA skill/JAR packages")
    k_sub = p_pkg.add_subparsers(dest="package_op", metavar="<op>")
    p_pkg.set_defaults(
        handler=lambda _a: (_ for _ in ()).throw(
            UsageError("Specify a package subcommand: status, verify, install-skill, install-jar, preference")
        ),
        command_name="package",
    )

    p_pst = k_sub.add_parser("status", help="Show manifest, skill fingerprint currency, preferences, and unread feed")
    p_pst.add_argument("--fetch-remote", action="store_true", help="Check official remote for newer release/branch manifest")
    _add_common_flags(p_pst)
    p_pst.set_defaults(handler=_cmd_package_status, command_name="package status")

    p_pver = k_sub.add_parser("verify", help="Verify updates/manifest.json JAR hashes, skill fingerprints, and feed")
    p_pver.add_argument("--allow-non-official-remote", action="store_true", help="Allow verification on a non-official fork remote")
    _add_common_flags(p_pver)
    p_pver.set_defaults(handler=_cmd_package_verify, command_name="package verify")

    p_pskl = k_sub.add_parser("install-skill", help="Install verified cma-work skill copies with shadow backups")
    p_pskl.add_argument("--agent", choices=["codex", "claude", "all"], default="all", help="Target skill copy (default: all)")
    p_pskl.add_argument("--destination", help="Override Codex user skills root")
    p_pskl.add_argument("--claude-destination", help="Override Claude Code user skills root")
    p_pskl.add_argument("--force", action="store_true", help="Reinstall even if fingerprint is already current")
    p_pskl.add_argument("--dry-run", action="store_true", help="Verify and report without modifying files")
    _add_common_flags(p_pskl)
    p_pskl.set_defaults(handler=_cmd_package_install_skill, command_name="package install-skill")

    p_pjar = k_sub.add_parser("install-jar", help="Install verified CMA package JAR into stopped Prism instance(s)")
    p_pjar.add_argument("--id", "--instance", dest="id", action="append", help="Exact Prism folder ID or display name (repeatable)")
    p_pjar.add_argument("--ids", help="Comma-separated Prism instance IDs or display names")
    p_pjar.add_argument("--jar", help="Explicit manifest-verified JAR path (omit to auto-match instance loader/MC version)")
    p_pjar.add_argument("--force", action="store_true", help="Override loader/MC version fit check (running-client and -slim.jar gates still apply)")
    p_pjar.add_argument("--dry-run", action="store_true", help="Verify and plan without modifying mods/")
    _add_common_flags(p_pjar)
    p_pjar.set_defaults(handler=_cmd_package_install_jar, command_name="package install-jar")

    p_ppref = k_sub.add_parser("preference", help="Show or update JAR install policy, channel, and managed instances")
    p_ppref.add_argument("--jar-policy", choices=["automatic", "ask"], help="JAR install policy")
    p_ppref.add_argument("--channel", choices=["stable", "development"], help="Update channel")
    p_ppref.add_argument("--instance", action="append", help="Managed Prism instance name (repeatable)")
    p_ppref.add_argument("--prism-root", help="Optional Prism root associated with added instances")
    p_ppref.add_argument("--replace-instances", action="store_true", help="Replace existing managed instance list")
    _add_common_flags(p_ppref)
    p_ppref.set_defaults(handler=_cmd_package_preference, command_name="package preference")

    # redact <path...>
    p_red = subparsers.add_parser("redact", help="Redact CMA bearer tokens and secret fields from files or directories")
    p_red.add_argument("paths", nargs="+", help="File or directory path(s) to redact (directories scanned recursively; '-' for stdin)")
    p_red.add_argument("--in-place", action="store_true", help="Overwrite files atomically in place when secrets are found")
    p_red.add_argument("--config-file", help="JSON config file to extract secret value(s) from (avoids putting secrets in CLI argv)")
    p_red.add_argument("--json-path", action="append", help="Dot-separated JSON path within --config-file (repeatable; e.g. twitch.accessToken)")
    p_red.add_argument("--since-minutes", type=float, default=None, help="Only scan files modified within the last N minutes")
    p_red.add_argument("--max-bytes", type=int, default=314572800, help="Skip files larger than this byte limit (default: 314572800)")
    p_red.add_argument("--extra-token-file", action="append", help="File containing secret token(s) to scrub, one per line (repeatable)")
    p_red.add_argument("--stdin-tokens", action="store_true", help="Read secret token(s) to scrub from stdin, one per line")
    p_red.add_argument("--extra-token", action="append", help="Additional literal secret token to scrub (optional/discouraged; leaks to argv)")
    _add_common_flags(p_red)
    p_red.set_defaults(handler=_cmd_redact, command_name="redact")
