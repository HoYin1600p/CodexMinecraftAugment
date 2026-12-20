"""CWD-independent configuration, shadow workspace enforcement, and strict TOML editor."""

from __future__ import annotations

import hashlib
import json
import os
import re
import shutil
import stat
import subprocess
import sys
import tempfile
import threading
import time
import uuid
from dataclasses import dataclass
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

from .contract import SafetyError, UsageError

FILE_ATTRIBUTE_REPARSE_POINT = 0x400


@dataclass(frozen=True)
class CmaPaths:
    repo_root: Path
    prism_root: Path
    shadow_root: Path
    shadow_workspace: Path
    config_file: Path


def is_windows() -> bool:
    return os.name == "nt"


def _expand_windows_short_path(abs_path: str) -> str:
    """Expand Windows 8.3 short names (e.g. RUNNER~1) without following symlinks/junctions."""
    if not is_windows() or not abs_path:
        return abs_path
    try:
        import ctypes

        kernel32 = ctypes.windll.kernel32
        get_long = kernel32.GetLongPathNameW
        get_long.argtypes = [ctypes.c_wchar_p, ctypes.c_wchar_p, ctypes.c_uint32]
        get_long.restype = ctypes.c_uint32

        cur = Path(abs_path)
        tail: list[str] = []
        while not os.path.lexists(str(cur)):
            parent = cur.parent
            if parent == cur:
                return abs_path
            tail.append(cur.name)
            cur = parent

        prefix = str(cur)
        buf_len = max(len(prefix) + 64, 512)
        buf = ctypes.create_unicode_buffer(buf_len)
        res = get_long(prefix, buf, buf_len)
        if res > buf_len:
            buf = ctypes.create_unicode_buffer(res + 1)
            res = get_long(prefix, buf, res + 1)
        if res == 0:
            return abs_path
        expanded = Path(buf.value)
        for seg in reversed(tail):
            expanded = expanded / seg
        return str(expanded)
    except Exception:
        return abs_path


def _abs_path_no_follow(path: str | Path) -> Path:
    abs_str = os.path.abspath(str(Path(path).expanduser()))
    if is_windows():
        abs_str = _expand_windows_short_path(abs_str)
    return Path(abs_str)


def get_cli_config_path() -> Path:
    override = os.environ.get("CMA_CLI_CONFIG")
    if override:
        return Path(override).expanduser().resolve()
    if is_windows():
        base = os.environ.get("LOCALAPPDATA") or str(Path.home() / "AppData" / "Local")
        return Path(base) / "CMA" / "config.json"
    xdg = os.environ.get("XDG_CONFIG_HOME")
    base = Path(xdg) if xdg else (Path.home() / ".config")
    return base / "cma" / "config.json"


def load_cli_config() -> dict[str, Any]:
    path = get_cli_config_path()
    if not path.is_file():
        return {}
    try:
        data = json.loads(path.read_text(encoding="utf-8"))
        return data if isinstance(data, dict) else {}
    except (OSError, json.JSONDecodeError):
        return {}


def save_cli_config(data: dict[str, Any]) -> Path:
    path = get_cli_config_path()
    path.parent.mkdir(parents=True, exist_ok=True)
    atomic_write_text(path, json.dumps(data, indent=2, sort_keys=True) + "\n")
    return path


def is_reparse_or_symlink(path: Path) -> bool:
    try:
        st = os.lstat(path)
    except OSError:
        return False
    if stat.S_ISLNK(st.st_mode):
        return True
    attrs = getattr(st, "st_file_attributes", 0)
    return bool(attrs & FILE_ATTRIBUTE_REPARSE_POINT)


def assert_no_reparse_components(path: Path, *, stop_at: Path | None = None) -> None:
    """Fail closed if path or any existing parent up to stop_at is a symlink or NTFS junction."""
    cur = Path(os.path.abspath(str(path)))
    stop = Path(os.path.abspath(str(stop_at))) if stop_at is not None else None
    while True:
        if cur.exists() or cur.is_symlink():
            if is_reparse_or_symlink(cur):
                raise SafetyError(
                    f"Refusing path containing symlink or NTFS reparse point: {cur}",
                    code="reparse_point_rejected",
                )
        if stop is not None and cur == stop:
            break
        if cur.parent == cur:
            break
        cur = cur.parent


_WINDOWS_RESERVED_DEVICE_NAMES = frozenset(
    {"CON", "PRN", "AUX", "NUL", "CONIN$", "CONOUT$"}
    | {f"COM{i}" for i in range(1, 10)}
    | {f"LPT{i}" for i in range(1, 10)}
    | {f"COM{s}" for s in ("\u00b9", "\u00b2", "\u00b3")}
    | {f"LPT{s}" for s in ("\u00b9", "\u00b2", "\u00b3")}
)
_EXPORT_CONTROL_CHARS_RE = re.compile(r"[\x00-\x1f]")
_EXPORT_FORBIDDEN_CHARS_RE = re.compile(r'[\x00-\x1f<>:"|?*]')


def validate_export_relative_path(relative_path: str) -> Path:
    """Validate a relative export path before touching the filesystem.

    Rejects root/dot segments, parent traversal, absolute paths, Windows reserved device
    names (with or without extensions), alternate data streams (`:`), control chars, and trailing dots/spaces.
    """
    if not isinstance(relative_path, str):
        raise UsageError("relative_path must be a non-empty relative path.", code="invalid_export_path")
    if "\x00" in relative_path:
        raise UsageError("relative_path must be a non-empty relative path.", code="invalid_export_path")
    if _EXPORT_CONTROL_CHARS_RE.search(relative_path):
        raise SafetyError(
            "Export path must not contain control characters.",
            code="invalid_export_path",
        )
    raw = relative_path.strip()
    if not raw:
        raise UsageError("relative_path must be a non-empty relative path.", code="invalid_export_path")
    if relative_path.endswith((" ", "\t", ".")):
        raise SafetyError(
            "Export path component must not end with a dot or space.",
            code="invalid_export_path",
        )
    if raw.startswith(("/", "\\")) or re.match(r"^[A-Za-z]:", raw):
        raise SafetyError(
            "relative_path must be relative to the approved export root (absolute paths are refused).",
            code="export_path_outside_root",
        )
    if raw.endswith(("/", "\\")):
        raise SafetyError(
            "relative_path must name a file, not a directory.",
            code="invalid_export_path",
        )
    segments = re.split(r"[/\\]", raw)
    clean_parts: list[str] = []
    for seg in segments:
        if not seg:
            raise SafetyError(
                "relative_path must not contain empty path components.",
                code="invalid_export_path",
            )
        if seg == "..":
            raise SafetyError(
                "relative_path must not escape the approved export root.",
                code="export_path_outside_root",
            )
        if seg == ".":
            raise SafetyError(
                "relative_path must not contain '.' or target the export root itself.",
                code="invalid_export_path",
            )
        if ":" in seg or _EXPORT_FORBIDDEN_CHARS_RE.search(seg):
            raise SafetyError(
                f"Export path component contains forbidden characters or alternate data stream syntax: {seg!r}",
                code="invalid_export_path",
            )
        if seg.endswith((".", " ")):
            raise SafetyError(
                f"Export path component must not end with a dot or space: {seg!r}",
                code="invalid_export_path",
            )
        stem = seg.split(".", 1)[0].rstrip(" ").upper()
        if stem in _WINDOWS_RESERVED_DEVICE_NAMES:
            raise SafetyError(
                f"Export path component uses a reserved Windows device name: {seg!r}",
                code="invalid_export_path",
            )
        clean_parts.append(seg)
    rel = Path(*clean_parts)
    if rel.is_absolute():
        raise SafetyError(
            "relative_path must not escape the approved export root.",
            code="export_path_outside_root",
        )
    return rel


def assert_path_within(root: Path, target: Path, *, strict: bool = False) -> Path:
    """Resolve target and ensure it stays inside root (strictly inside when strict=True) with no reparse escapes."""
    root_abs = Path(os.path.abspath(str(root)))
    target_abs = Path(os.path.abspath(str(target)))
    assert_no_reparse_components(target_abs, stop_at=root_abs)
    try:
        rel = target_abs.relative_to(root_abs)
    except ValueError as exc:
        raise SafetyError(
            f"Path escapes allowed root ({root_abs}): {target_abs}",
            code="path_escape",
        ) from exc
    if strict and (target_abs == root_abs or rel == Path(".")):
        raise SafetyError(
            f"Path must be strictly inside allowed root ({root_abs}): {target_abs}",
            code="invalid_export_path",
        )
    return target_abs


def is_cma_repo_root(path: Path) -> bool:
    return (
        (path / "updates" / "manifest.json").is_file()
        and (
            (path / "cma_cli" / "cli.py").is_file()
            or (path / "scripts" / "agent" / "Start-CmaAgentSession.ps1").is_file()
        )
    )


def resolve_canonical_git_root(path: Path) -> Path:
    try:
        res = subprocess.run(
            ["git", "-C", str(path), "rev-parse", "--path-format=absolute", "--git-common-dir"],
            stdin=subprocess.DEVNULL,
            capture_output=True,
            text=True,
            timeout=5,
            check=False,
        )
        if res.returncode == 0 and res.stdout.strip():
            common = Path(res.stdout.strip().rstrip("/\\"))
            main = common.parent
            if is_cma_repo_root(main):
                return main
    except (OSError, subprocess.SubprocessError):
        pass
    return path.resolve()


def resolve_repo_root(explicit: str | Path | None = None) -> Path:
    """Resolve CMA checkout root independently of current working directory."""
    if explicit:
        p = Path(explicit).expanduser().resolve()
        if not is_cma_repo_root(p):
            raise UsageError(f"Explicit repo path is not a CMA checkout: {p}")
        return p

    for env_key in ("CMA_REPO_ROOT", "CMA_ROOT"):
        val = os.environ.get(env_key)
        if val:
            p = Path(val).expanduser().resolve()
            if not is_cma_repo_root(p):
                raise UsageError(f"{env_key} does not point to a valid CMA checkout: {p}")
            return p

    # Current directory or ancestor
    cur = Path.cwd().resolve()
    for parent in (cur, *cur.parents):
        if is_cma_repo_root(parent):
            return parent

    # Enclosing package location (installed via .pth / editable install)
    pkg_repo = Path(__file__).resolve().parent.parent
    if is_cma_repo_root(pkg_repo):
        return pkg_repo

    # Persisted CLI config
    cfg = load_cli_config()
    saved_repo = cfg.get("repoRoot")
    if isinstance(saved_repo, str) and saved_repo.strip():
        p = Path(saved_repo).expanduser().resolve()
        if is_cma_repo_root(p):
            return p

    # Legacy package state.json fallback
    for state_path in _legacy_state_paths():
        if state_path.is_file():
            try:
                state = json.loads(state_path.read_text(encoding="utf-8"))
                saved = state.get("repositoryRoot")
                if isinstance(saved, str) and saved.strip():
                    p = Path(saved).expanduser().resolve()
                    if is_cma_repo_root(p):
                        return resolve_canonical_git_root(p)
            except (OSError, json.JSONDecodeError):
                pass

    raise UsageError(
        "Cannot locate the CMA repository. Run `cma self-install`, set CMA_REPO_ROOT, or pass --repo.",
        code="repo_not_found",
    )


def _legacy_state_paths() -> list[Path]:
    paths: list[Path] = []
    if is_windows():
        local = os.environ.get("LOCALAPPDATA") or str(Path.home() / "AppData" / "Local")
        paths.append(Path(local) / "CodexMinecraftAugment" / "package" / "state.json")
    else:
        xdg = os.environ.get("XDG_STATE_HOME")
        base = Path(xdg) if xdg else (Path.home() / ".local" / "state")
        paths.append(base / "CodexMinecraftAugment" / "package" / "state.json")
    return paths


def resolve_prism_root(explicit: str | Path | None = None) -> Path:
    if explicit:
        return Path(explicit).expanduser().resolve()
    env_val = os.environ.get("CMA_PRISM_ROOT")
    if env_val:
        return Path(env_val).expanduser().resolve()
    cfg = load_cli_config()
    saved = cfg.get("prismRoot")
    if isinstance(saved, str) and saved.strip():
        return Path(saved).expanduser().resolve()
    if is_windows():
        appdata = os.environ.get("APPDATA") or str(Path.home() / "AppData" / "Roaming")
        return Path(appdata) / "PrismLauncher"
    xdg_data = os.environ.get("XDG_DATA_HOME")
    xdg_candidate = (
        (Path(xdg_data) / "PrismLauncher") if xdg_data else (Path.home() / ".local" / "share" / "PrismLauncher")
    )
    if sys.platform == "darwin":
        candidates = [
            Path.home() / "Library" / "Application Support" / "PrismLauncher",
            xdg_candidate,
        ]
    else:
        candidates = [
            xdg_candidate,
            Path.home() / ".var" / "app" / "org.prismlauncher.PrismLauncher" / "data" / "PrismLauncher",
        ]
    for c in candidates:
        if c.is_dir():
            return c
    return candidates[0]


def resolve_shadow_root(explicit: str | Path | None = None) -> Path:
    if explicit:
        raw = _abs_path_no_follow(explicit)
        assert_no_reparse_components(raw)
        return raw
    for env_key in ("CMA_SHADOW_ROOT", "CMA_CODEX_WORKSPACES_ROOT"):
        val = (os.environ.get(env_key) or "").strip()
        if val:
            raw = _abs_path_no_follow(val)
            assert_no_reparse_components(raw)
            return raw
    cfg = load_cli_config()
    saved = cfg.get("shadowWorkspaceRoot")
    if isinstance(saved, str) and saved.strip():
        raw = _abs_path_no_follow(saved)
        assert_no_reparse_components(raw)
        return raw
    ws_env = (os.environ.get("WORKSPACES") or "").strip()
    if ws_env:
        raw = _abs_path_no_follow(ws_env)
        assert_no_reparse_components(raw)
        return raw
    if is_windows():
        local = os.environ.get("LOCALAPPDATA") or str(Path.home() / "AppData" / "Local")
        raw = _abs_path_no_follow(Path(local) / "codex-workspaces")
        assert_no_reparse_components(raw)
        return raw
    xdg = os.environ.get("XDG_DATA_HOME")
    base = Path(xdg) if xdg else (Path.home() / ".local" / "share")
    raw = _abs_path_no_follow(base / "codex-workspaces")
    assert_no_reparse_components(raw)
    return raw


_GIT_ORIGIN_CACHE_LOCK = threading.Lock()
_GIT_ORIGIN_CACHE: dict[str, tuple[float, tuple[str, str]]] = {}
_GIT_ORIGIN_CACHE_TTL_SECONDS = 60.0


def _clear_git_origin_cache() -> None:
    with _GIT_ORIGIN_CACHE_LOCK:
        _GIT_ORIGIN_CACHE.clear()


def _git_origin_identity(repo_root: Path) -> tuple[str, str]:
    cache_key = os.path.abspath(str(repo_root))
    now = time.monotonic()
    with _GIT_ORIGIN_CACHE_LOCK:
        cached = _GIT_ORIGIN_CACHE.get(cache_key)
        if cached is not None and (now - cached[0]) < _GIT_ORIGIN_CACHE_TTL_SECONDS:
            return cached[1]
    remote = ""
    try:
        res = subprocess.run(
            ["git", "-C", str(repo_root), "remote", "get-url", "origin"],
            stdin=subprocess.DEVNULL,
            capture_output=True,
            text=True,
            timeout=5,
            check=False,
        )
        if res.returncode == 0:
            remote = res.stdout.strip()
    except (OSError, subprocess.SubprocessError):
        remote = ""
    identity = re.sub(r"\.git$", "", remote)
    ssh_m = re.match(r"^git@([^:]+):(.+)$", identity)
    if ssh_m:
        identity = f"https://{ssh_m.group(1)}/{ssh_m.group(2)}"
    if re.match(r"^https?://", identity, re.IGNORECASE):
        from urllib.parse import urlsplit, urlunsplit
        parts = urlsplit(identity)
        host = parts.hostname or ""
        netloc = f"{host}:{parts.port}" if parts.port else host
        identity = urlunsplit((parts.scheme.lower(), netloc, parts.path.rstrip("/"), "", "")).rstrip("/")
    name = identity.rsplit("/", 1)[-1] if remote else repo_root.name
    if not re.match(r"^[A-Za-z0-9._-]+$", name):
        name = "CodexMinecraftAugment"
    result = (name, identity)
    if remote:
        with _GIT_ORIGIN_CACHE_LOCK:
            if len(_GIT_ORIGIN_CACHE) >= 64:
                _GIT_ORIGIN_CACHE.clear()
            _GIT_ORIGIN_CACHE[cache_key] = (now, result)
    return result


def checkout_sha256(repo_root: Path) -> str:
    norm = str(_abs_path_no_follow(repo_root)).replace("\\", "/").rstrip("/").lower()
    return hashlib.sha256(norm.encode("utf-8")).hexdigest()


def _verify_existing_shadow_workspace(
    ws: Path,
    marker_path: Path,
    *,
    ws_name: str,
    remote_identity: str,
    chk_hash: str,
) -> bool:
    """Verify an existing shadow workspace marker; return True if workspace already exists and matches."""
    if not ws.exists():
        return False
    if not ws.is_dir() or not marker_path.is_file():
        raise SafetyError(
            f"Existing shadow workspace has no identity marker at {ws}; verify it before use. "
            "If it is an empty or log-only directory created by an older `launch`/`ready` run (e.g. v0.3.33), "
            "inspect and remove it or initialize a clean shadow root from a repository checkout.",
            code="shadow_collision",
        )
    try:
        marker = json.loads(marker_path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as exc:
        raise SafetyError(f"Malformed shadow workspace identity marker: {marker_path}", code="shadow_collision") from exc
    if (
        not isinstance(marker, dict)
        or marker.get("repositoryName") != ws_name
        or marker.get("remoteIdentity") != remote_identity
        or (not remote_identity and marker.get("normalizedGitRootSha256") != chk_hash)
    ):
        raise SafetyError(
            f"Shadow workspace identity collision at {ws}; choose a distinct external workspace.",
            code="shadow_collision",
        )
    return True


def resolve_shadow_workspace(repo_root: Path, *, shadow_root: Path | None = None, ensure: bool = False) -> Path:
    """Resolve and verify the repo's external shadow workspace (never inside any Git repo)."""
    sroot = resolve_shadow_root(shadow_root)
    repo_abs = _abs_path_no_follow(repo_root)
    ws_name, remote_identity = _git_origin_identity(repo_abs)
    ws = _abs_path_no_follow(sroot / ws_name)
    try:
        ws.relative_to(repo_abs)
        raise SafetyError(
            f"Shadow workspace must never live inside the Git repository: {ws}",
            code="shadow_inside_repo",
        )
    except ValueError:
        pass
    # Walk every ancestor to ensure shadow workspace is outside ALL Git repositories and reparse points.
    cur = ws
    while True:
        if (cur / ".git").exists():
            raise SafetyError(
                f"Shadow workspace must never live inside a Git repository: {ws}",
                code="shadow_inside_repo",
            )
        if cur.parent == cur:
            break
        cur = cur.parent
    assert_no_reparse_components(ws)
    marker_path = ws / "workspace-identity.json"
    chk_hash = checkout_sha256(repo_abs)
    existed = _verify_existing_shadow_workspace(
        ws,
        marker_path,
        ws_name=ws_name,
        remote_identity=remote_identity,
        chk_hash=chk_hash,
    )
    if not existed and ensure:
        sroot.mkdir(parents=True, exist_ok=True)
        assert_no_reparse_components(sroot)
        stage = sroot / f".cma-ws-init-{uuid.uuid4().hex}"
        stage_created = False
        try:
            stage.mkdir(parents=False, exist_ok=False)
            stage_created = True
            atomic_write_text(
                stage / "workspace-identity.json",
                json.dumps(
                    {
                        "repositoryName": ws_name,
                        "remoteIdentity": remote_identity,
                        "normalizedGitRootSha256": chk_hash,
                    },
                    indent=2,
                )
                + "\n",
            )
            for sub in ("logs", "artifacts", "scratch", "temp"):
                (stage / sub).mkdir(parents=True, exist_ok=True)
            try:
                os.rename(str(stage), str(ws))
                stage_created = False
            except OSError:
                # Another initializer or external directory appeared concurrently; clean up stage and verify `ws`.
                shutil.rmtree(stage, ignore_errors=True)
                stage_created = False
                assert_no_reparse_components(ws)
                if not _verify_existing_shadow_workspace(
                    ws,
                    marker_path,
                    ws_name=ws_name,
                    remote_identity=remote_identity,
                    chk_hash=chk_hash,
                ):
                    raise
        except BaseException:
            if stage_created:
                shutil.rmtree(stage, ignore_errors=True)
            raise
    if ensure:
        assert_no_reparse_components(ws)
        for sub in ("logs", "artifacts", "scratch", "temp"):
            (ws / sub).mkdir(parents=True, exist_ok=True)
    return ws


def ensure_shadow_workspace_for_write(
    shadow_workspace: Path,
    *,
    repo_root: Path | None = None,
    shadow_root: Path | None = None,
) -> Path | None:
    """Validate and prepare a shadow workspace before creating subdirectories such as `logs/`.

    - Rejects reparse points and any path inside a `.git` repository.
    - When `repo_root` is provided, delegates to `resolve_shadow_workspace(..., ensure=True)`
      so `workspace-identity.json` is atomically written before any subdir is created.
    - In standalone mode (`repo_root is None`), verifies an existing directory's
      `workspace-identity.json` (failing closed with `shadow_collision` on unrecognized
      directories) and returns `None` when the workspace does not yet exist so callers
      omit `log_dir` instead of creating a markerless directory.
    """
    ws = _abs_path_no_follow(shadow_workspace)
    assert_no_reparse_components(ws)
    cur = ws
    while True:
        if (cur / ".git").exists():
            raise SafetyError(
                f"Shadow workspace must never live inside a Git repository: {ws}",
                code="shadow_inside_repo",
            )
        if cur.parent == cur:
            break
        cur = cur.parent

    if repo_root is not None:
        eff_root = _abs_path_no_follow(shadow_root) if shadow_root is not None else ws.parent
        resolved = resolve_shadow_workspace(repo_root, shadow_root=eff_root, ensure=True)
        if resolved != ws:
            raise SafetyError(
                f"Resolved shadow workspace {resolved} does not match expected {ws}; "
                "verify --shadow and repository identity.",
                code="shadow_collision",
            )
        return resolved

    if not ws.exists():
        return None

    marker_path = ws / "workspace-identity.json"
    if not ws.is_dir() or not marker_path.is_file():
        raise SafetyError(
            f"Existing shadow workspace has no identity marker at {ws}; verify it before use. "
            "If it is an empty or log-only directory created by an older `launch`/`ready` run (e.g. v0.3.33), "
            "inspect and remove it or initialize a clean shadow root from a repository checkout.",
            code="shadow_collision",
        )
    assert_no_reparse_components(marker_path, stop_at=ws)
    try:
        marker = json.loads(marker_path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as exc:
        raise SafetyError(
            f"Malformed shadow workspace identity marker: {marker_path}",
            code="shadow_collision",
        ) from exc
    if (
        not isinstance(marker, dict)
        or not isinstance(marker.get("repositoryName"), str)
        or not marker["repositoryName"].strip()
        or marker["repositoryName"] != ws.name
        or "remoteIdentity" not in marker
        or "normalizedGitRootSha256" not in marker
    ):
        raise SafetyError(
            f"Malformed shadow workspace identity marker: {marker_path}",
            code="shadow_collision",
        )
    return ws


def resolve_paths(
    *,
    repo: str | Path | None = None,
    prism: str | Path | None = None,
    shadow: str | Path | None = None,
    ensure_shadow: bool = False,
) -> CmaPaths:
    repo_root = resolve_repo_root(repo)
    prism_root = resolve_prism_root(prism)
    sroot = resolve_shadow_root(shadow)
    ws = resolve_shadow_workspace(repo_root, shadow_root=sroot, ensure=ensure_shadow)
    return CmaPaths(
        repo_root=repo_root,
        prism_root=prism_root,
        shadow_root=sroot,
        shadow_workspace=ws,
        config_file=get_cli_config_path(),
    )


def game_root_hash(game_root: Path) -> str:
    """Compute the exact SHA-256 directory key CMA uses for runtime & audit directories."""
    raw = str(_abs_path_no_follow(game_root)).rstrip("\\/").replace("\\", "/")
    if is_windows():
        raw = raw.lower()
    return hashlib.sha256(raw.encode("utf-8")).hexdigest()


def resolve_instance_runtime_root(game_root: Path, *, shadow_workspace: Path | None = None) -> Path:
    """Locate the external per-instance CMA runtime root matching cma-runtime-paths.ps1."""
    key = game_root_hash(game_root)
    env_rt = os.environ.get("CMA_RUNTIME_ROOT")
    if env_rt:
        base_rt = _abs_path_no_follow(env_rt)
    elif is_windows():
        local = os.environ.get("LOCALAPPDATA") or str(Path.home() / "AppData" / "Local")
        base_rt = _abs_path_no_follow(Path(local) / "CodexMinecraftAugment" / "runtime")
    else:
        xdg = os.environ.get("XDG_STATE_HOME")
        base = Path(xdg) if xdg else (Path.home() / ".local" / "state")
        base_rt = _abs_path_no_follow(base / "codex-minecraft-augment")

    legacy_instance = base_rt / "instances" / key

    pointer = game_root / "config" / "cma" / "shadow-runtime-root.txt"
    if shadow_workspace is not None and pointer.is_file():
        try:
            if pointer.stat().st_size <= 16384:
                configured = pointer.read_text(encoding="utf-8").strip()
                expected = _abs_path_no_follow(shadow_workspace / "logs" / "client-runtime")
                if configured and _abs_path_no_follow(configured) == expected:
                    # Prefer shadow runtime root unless an active legacy instance is still running.
                    legacy_reg = legacy_instance / "runtime" / "bridge-instance.json"
                    legacy_running = False
                    if legacy_reg.is_file():
                        try:
                            data = json.loads(legacy_reg.read_text(encoding="utf-8"))
                            pid = int(data.get("processId") or 0)
                            reg_root = str(data.get("gameRoot") or "")
                            if pid > 0 and _abs_path_no_follow(reg_root) == _abs_path_no_follow(game_root):
                                from .process import get_live_pid_info
                                legacy_running = get_live_pid_info(pid) is not None
                        except (OSError, ValueError, json.JSONDecodeError):
                            legacy_running = False
                    if not legacy_running:
                        return expected / "instances" / key
        except OSError:
            pass

    if legacy_instance.is_dir():
        return legacy_instance
    if shadow_workspace is not None:
        shadow_candidate = shadow_workspace / "logs" / "client-runtime" / "instances" / key
        if shadow_candidate.is_dir():
            return shadow_candidate
    return legacy_instance


def atomic_write_text(path: Path, content: str) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    fd, tmp_name = tempfile.mkstemp(dir=str(path.parent), prefix=f".{path.name}.", suffix=".tmp")
    tmp_path = Path(tmp_name)
    try:
        with os.fdopen(fd, "w", encoding="utf-8", newline="") as handle:
            handle.write(content)
        os.replace(str(tmp_path), str(path))
    except Exception:
        try:
            tmp_path.unlink(missing_ok=True)
        except OSError:
            pass
        raise


# --- Strict comment/EOL-preserving TOML reader & editor for config/cma/cma-client.toml ---

_SECTION_RE = re.compile(r"^\s*\[([^\[\]]+)\]\s*(?:#.*)?$")
_KEY_VAL_RE = re.compile(
    r'^(\s*)([A-Za-z0-9_.-]+|"(?:\\.|[^"\\])*"|\'[^\']*\')(\s*=\s*)((?:"(?:\\.|[^"\\])*"|\'[^\']*\'|[^#\r\n])*?)(\s*(?:#.*)?)$'
)
_TOML_LINE_SPLIT_RE = re.compile(r"\r\n|\n|\r")

BRIDGE_KEYS = {"enabled", "port", "autoArmOnStart", "allowMultiplayerControl", "suppressMouseGrab"}
CONTROL_KEYS = {"allowBackgroundControl"}


def _split_toml_lines(raw: str) -> list[str]:
    """Split lines ONLY on ASCII CR/LF (never U+2028/U+2029 inside string values)."""
    if not raw:
        return []
    parts = _TOML_LINE_SPLIT_RE.split(raw)
    if parts and parts[-1] == "" and raw.endswith(("\n", "\r")):
        parts.pop()
    return parts


def _unquote_toml_key(raw_key: str) -> str:
    k = raw_key.strip()
    if len(k) >= 2 and k[0] == '"' and k[-1] == '"':
        try:
            return str(json.loads(k))
        except json.JSONDecodeError:
            return k[1:-1]
    if len(k) >= 2 and k[0] == "'" and k[-1] == "'":
        return k[1:-1]
    return k


def read_bridge_toml(toml_path: Path) -> dict[str, Any]:
    """Read `[bridge]` and `[control]` keys from cma-client.toml without third-party deps."""
    result: dict[str, Any] = {
        "configured": toml_path.is_file(),
        "enabled": False,
        "port": 0,
        "autoArmOnStart": False,
        "allowMultiplayerControl": False,
        "suppressMouseGrab": False,
        "allowBackgroundControl": False,
    }
    if not toml_path.is_file():
        return result
    raw = toml_path.read_bytes().decode("utf-8-sig")
    section = ""
    for line in _split_toml_lines(raw):
        sec_m = _SECTION_RE.match(line)
        if sec_m:
            section = sec_m.group(1).strip()
            continue
        kv_m = _KEY_VAL_RE.match(line)
        if not kv_m:
            continue
        key = _unquote_toml_key(kv_m.group(2))
        val_raw = kv_m.group(4).strip()
        if section == "bridge" and key in BRIDGE_KEYS:
            result[key] = _parse_toml_scalar(val_raw)
        elif section == "control" and key in CONTROL_KEYS:
            result[key] = _parse_toml_scalar(val_raw)
    return result


def _parse_toml_scalar(raw: str) -> Any:
    low = raw.lower()
    if low == "true":
        return True
    if low == "false":
        return False
    if re.match(r"^-?\d+$", raw):
        return int(raw)
    if (raw.startswith('"') and raw.endswith('"')) or (raw.startswith("'") and raw.endswith("'")):
        return raw[1:-1]
    return raw


def _format_toml_scalar(value: Any) -> str:
    if isinstance(value, bool):
        return "true" if value else "false"
    if isinstance(value, int):
        return str(value)
    return json.dumps(str(value))


def edit_bridge_toml(
    toml_path: Path,
    *,
    bridge_updates: dict[str, Any] | None = None,
    control_updates: dict[str, Any] | None = None,
    dry_run: bool = False,
) -> dict[str, Any]:
    """Strictly edit [bridge] and/or [control] preserving comments, unrelated sections, and EOLs."""
    b_up = {k: v for k, v in (bridge_updates or {}).items() if v is not None}
    c_up = {k: v for k, v in (control_updates or {}).items() if v is not None}
    for k in b_up:
        if k not in BRIDGE_KEYS:
            raise UsageError(f"Unsupported [bridge] key: {k}")
    for k in c_up:
        if k not in CONTROL_KEYS:
            raise UsageError(f"Unsupported [control] key: {k}")
    if "port" in b_up:
        port_val = int(b_up["port"])
        if port_val < 1 or port_val > 65535:
            raise UsageError(f"Bridge port must be in 1..65535, got {port_val}")
        b_up["port"] = port_val

    toml_path = Path(os.path.abspath(str(toml_path)))
    assert_no_reparse_components(toml_path)
    existed = toml_path.is_file()
    has_bom = False
    if existed:
        raw_bytes = toml_path.read_bytes()
        has_bom = raw_bytes.startswith(b"\xef\xbb\xbf")
        raw = raw_bytes[3:].decode("utf-8") if has_bom else raw_bytes.decode("utf-8")
        eol = "\r\n" if "\r\n" in raw else "\n"
        lines = _split_toml_lines(raw)
    else:
        raw = ""
        eol = "\n"
        lines = []

    # Reject duplicate [bridge]/[control] headers or dotted bridge.*/control.* keys
    seen_sections: dict[str, int] = {}
    for idx, line in enumerate(lines):
        sec_m = _SECTION_RE.match(line)
        if sec_m:
            sec = sec_m.group(1).strip()
            if sec in {"bridge", "control"}:
                if sec in seen_sections:
                    raise SafetyError(
                        f"Duplicate [{sec}] section in {toml_path} (lines {seen_sections[sec] + 1} and {idx + 1})",
                        code="malformed_toml",
                    )
                seen_sections[sec] = idx
            continue
        kv_m = _KEY_VAL_RE.match(line)
        if kv_m:
            k = kv_m.group(2).strip()
            if k.startswith(("bridge.", "control.")):
                raise SafetyError(
                    f"Unsupported dotted key '{k}' in {toml_path}; edit manually.",
                    code="malformed_toml",
                )

    lines = _apply_section_updates(lines, "bridge", b_up, toml_path)
    lines = _apply_section_updates(lines, "control", c_up, toml_path)
    new_content = eol.join(lines) + (eol if lines else "")
    bom_prefix = "\ufeff" if has_bom else ""

    backup_path: Path | None = None
    if not dry_run:
        if existed:
            stamp = datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%SZ")
            backup_dir = toml_path.parent / ".cma-backups" / f"config-{stamp}"
            assert_no_reparse_components(backup_dir)
            backup_dir.mkdir(parents=True, exist_ok=True)
            backup_path = backup_dir / toml_path.name
            assert_no_reparse_components(backup_path)
            atomic_write_text(backup_path, bom_prefix + raw)
        assert_no_reparse_components(toml_path)
        atomic_write_text(toml_path, bom_prefix + new_content)

    after = read_bridge_toml(toml_path) if not dry_run else _parse_preview(new_content)
    return {
        "path": str(toml_path),
        "dryRun": dry_run,
        "backup": str(backup_path) if backup_path else None,
        "settings": after,
    }


def _apply_section_updates(lines: list[str], section_name: str, updates: dict[str, Any], toml_path: Path) -> list[str]:
    if not updates:
        return lines
    out = list(lines)
    sec_start: int | None = None
    sec_end = len(out)
    for idx, line in enumerate(out):
        sec_m = _SECTION_RE.match(line)
        if sec_m:
            name = sec_m.group(1).strip()
            if name == section_name:
                sec_start = idx
            elif sec_start is not None:
                sec_end = idx
                break

    if sec_start is None:
        if out and out[-1].strip():
            out.append("")
        out.append(f"[{section_name}]")
        for key, val in updates.items():
            out.append(f"\t{key} = {_format_toml_scalar(val)}")
        return out

    found_keys: dict[str, int] = {}
    for idx in range(sec_start + 1, sec_end):
        kv_m = _KEY_VAL_RE.match(out[idx])
        if not kv_m:
            continue
        raw_key = kv_m.group(2).strip()
        key = _unquote_toml_key(raw_key)
        if key in updates:
            if key in found_keys:
                raise SafetyError(
                    f"Duplicate key '{key}' in [{section_name}] of {toml_path}",
                    code="malformed_toml",
                )
            found_keys[key] = idx
            out[idx] = f"{kv_m.group(1)}{raw_key}{kv_m.group(3)}{_format_toml_scalar(updates[key])}{kv_m.group(5)}"

    insert_pos = sec_end
    while insert_pos > sec_start + 1 and not out[insert_pos - 1].strip():
        insert_pos -= 1
    for key, val in updates.items():
        if key not in found_keys:
            out.insert(insert_pos, f"\t{key} = {_format_toml_scalar(val)}")
            insert_pos += 1
    return out


def _parse_preview(content: str) -> dict[str, Any]:
    with tempfile.NamedTemporaryFile("w", encoding="utf-8", suffix=".toml", delete=False) as tf:
        tf.write(content)
        tmp = Path(tf.name)
    try:
        return read_bridge_toml(tmp)
    finally:
        tmp.unlink(missing_ok=True)
