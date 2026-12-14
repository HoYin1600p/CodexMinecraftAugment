"""Context-isolated agent evidence sessions, gap reporting, audit sync, and privacy checks."""

from __future__ import annotations

import argparse
import errno
import hashlib
import json
import os
import random
import re
import shutil
import socket
import stat
import subprocess
import sys
import time
import uuid
import zipfile
from datetime import datetime, timezone
from pathlib import Path
from typing import Any, Sequence

from . import __version__
from .config import (
    FILE_ATTRIBUTE_REPARSE_POINT,
    CmaPaths,
    assert_no_reparse_components,
    assert_path_within,
    atomic_write_text,
    game_root_hash,
    is_reparse_or_symlink,
    is_windows,
    resolve_paths,
    resolve_prism_root,
    resolve_shadow_workspace,
)
from .contract import (
    CmaError,
    EXIT_OK,
    SafetyError,
    UsageError,
    emit_success,
)
from .process import (
    format_iso_utc,
    get_live_pid_info,
    is_same_process_alive,
    list_candidate_processes,
    parse_utc_timestamp,
)
from .redact import redact_obj, redact_text

EVENT_TYPES = ("finding", "source", "decision", "change", "test", "note", "handoff")
OUTCOMES = ("complete", "partial", "blocked")
GAP_REVIEWS = ("no_gaps", "reported")
GAP_PHASES = ("pre-launch", "launcher", "client-startup", "in-client", "shutdown", "agent-workflow")
WINDOWS_GAP_PHASES = ("pre-launch", "launcher", "client-startup", "in-client", "shutdown")
WINDOWS_CONTROL_VALUES = ("not-used", "required", "used", "failed")
GAP_CATEGORIES = ("capability", "failure", "verification", "fallback", "known-exemption", "local-setup")
CLIENT_DISPOSITIONS = (
    "none",
    "closed",
    "lingering-after-shutdown",
    "kept-open-owner-request",
    "kept-open-owner-playing",
)

PRIVATE_PATHS = (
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

SHUTDOWN_MARKERS = (
    "[net.minecraft.client.Minecraft/]: Stopping!",
    "[Render thread/INFO]: Stopping!",
    "[minecraft/Minecraft]: Stopping!",
)

_SAFE_ID_RE = re.compile(r"^[A-Za-z0-9._-]+$")
_ALL_DOTS_RE = re.compile(r"^\.+$")
_CTRL_CHARS_RE = re.compile(r"[\x00-\x1f\x7f]")
_HEX64_RE = re.compile(r"^[0-9a-f]{64}$")
_CREDENTIAL_RE = re.compile(
    r"(?i)(bearer\s+[a-z0-9._-]+|(?:password|bridge-token|credential)\s*[=:]\s*\S+)"
)
_WINDOWS_GAP_UNSAFE_RE = re.compile(
    r"(?i)(bridge[_-]?token|bearer\s+[a-z0-9._-]+|(?:password|secret|api[_-]?key|credential)\s*[=:]"
    r"|ghp_[a-z0-9]{20,}|github_pat_[a-z0-9_]{20,}|[a-z]:\\users\\|/home/[^/]+/|/users/[^/]+/)"
)
_PUBLIC_AGENT_FORBIDDEN_RE = re.compile(r"(?i)\b(Claude|Codex|OpenAI|assistant|AI)\b")
_GAP_ID_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$")
_INSTANCE_ARG_RE = re.compile(
    r"""(?i)(?:^|[\s'"])(?P<flag>--?(?:instance(?:name)?|ids?))['"]?(?:\s*=\s*|\s+)"""
    r"""(?:'((?:[^']|'')+)'|"([^"]+)"|([^\s'"`;]+))"""
)
_INSTANCES_QUOTED_PATH_RE = re.compile(
    r"""(?i)(?:'[^'\r\n]*?(?:[\\/]|^)instances[\\/]+([^\\/'\r\n]+)[\\/][^'\r\n]*'"""
    r"""|"[^"\r\n]*?(?:[\\/]|^)instances[\\/]+([^\\/"\r\n]+)[\\/][^"\r\n]*")"""
)
_INSTANCES_PATH_RE = re.compile(r"""(?i)[\\/]instances[\\/]+([^\\/'"\s]+)[\\/]""")
_GLOBAL_FLAG_SEQ = r"""(?:\s+(?:--json|(?:--repo|--prism|--shadow)(?:=|\s+)(?:'[^']*'|"[^"]*"|\S+)))*"""
_QUIT_CMD_RE = re.compile(
    r"""(?i)(?:"""
    r"""cma-instance\.ps1['"]?\s+['"]?quit['"]?"""
    r"""|(?:^|[\s'"&|;(])(?:[^\s'"`]*[\\/])?cma(?:\.(?:cmd|exe|bat|ps1))?['"]?"""
    + _GLOBAL_FLAG_SEQ
    + r"""\s+['"]?instance['"]?"""
    + _GLOBAL_FLAG_SEQ
    + r"""\s+['"]?quit['"]?"""
    r"""|(?:^|[\s'"&|;(])(?:[^\s'"`]*[\\/])?(?:python(?:3(?:\.\d+)?)?(?:\.exe)?|py(?:\.exe)?)['"]?"""
    r"""(?:\s+-[A-Za-z0-9.]+)*\s+-m\s+cma_cli"""
    + _GLOBAL_FLAG_SEQ
    + r"""\s+['"]?instance['"]?"""
    + _GLOBAL_FLAG_SEQ
    + r"""\s+['"]?quit['"]?"""
    r""")(?:\s|$|[;&|)])"""
)


def _read_token_file_nofollow(path: Path, *, stop_at: Path | None = None) -> str | None:
    """Safely read a <=4 KiB regular token file using reparse check + O_NOFOLLOW + fstat."""
    p = Path(os.path.abspath(str(path)))
    eff_stop = Path(os.path.abspath(str(stop_at))) if stop_at is not None else p
    assert_no_reparse_components(p, stop_at=eff_stop)
    flags = os.O_RDONLY | getattr(os, "O_BINARY", 0) | getattr(os, "O_NOFOLLOW", 0)
    try:
        fd = os.open(str(p), flags)
    except OSError:
        return None
    try:
        st = os.fstat(fd)
        if stat.S_ISLNK(st.st_mode) or bool(getattr(st, "st_file_attributes", 0) & FILE_ATTRIBUTE_REPARSE_POINT):
            return None
        if not stat.S_ISREG(st.st_mode) or st.st_size > 4096:
            return None
        with os.fdopen(fd, "rb", closefd=False) as handle:
            raw = handle.read(4097)
        if len(raw) > 4096:
            return None
        return raw.decode("utf-8", errors="replace")
    except OSError:
        return None
    finally:
        try:
            os.close(fd)
        except OSError:
            pass


def discover_bridge_tokens(
    prism_root: Path | str | None = None,
    *,
    max_instances: int | None = None,
    stop_at: Path | None = None,
) -> list[str]:
    """Best-effort discovery of active CMA bridge tokens for output/log redaction."""
    tokens: list[str] = []
    seen: set[str] = set()

    def _add(raw: str) -> None:
        cleaned = raw.strip()
        if cleaned and 8 <= len(cleaned) <= 512 and cleaned not in seen:
            seen.add(cleaned)
            tokens.append(cleaned)

    env_tok = os.environ.get("CMA_BRIDGE_TOKEN", "")
    if env_tok:
        _add(env_tok)

    env_tok_file = (os.environ.get("CMA_TOKEN_FILE") or "").strip()
    if env_tok_file:
        try:
            tf_path = Path(os.path.abspath(str(Path(env_tok_file).expanduser())))
            text = _read_token_file_nofollow(tf_path, stop_at=stop_at)
            if text is not None:
                _add(text)
        except (OSError, SafetyError):
            pass

    try:
        proot = Path(os.path.abspath(str(Path(prism_root).expanduser()))) if prism_root else resolve_prism_root()
    except Exception:
        return tokens

    # Resolve instances_dir through the shared get_instances_dir() helper whenever prismlauncher.cfg exists
    # so symlinked configs, last-wins InstanceDir parsing, and relative/absolute paths match auth exactly.
    from .instance import get_instances_dir

    cfg_path = proot / "prismlauncher.cfg"
    if cfg_path.is_file():
        try:
            instances_dir = get_instances_dir(proot)
        except (OSError, CmaError):
            return tokens
    else:
        instances_dir = proot / "instances"
        if not instances_dir.is_dir():
            return tokens

    try:
        dir_entries: list[tuple[str, Path]] = []
        with os.scandir(instances_dir) as it:
            for entry in it:
                try:
                    if not entry.is_dir(follow_symlinks=True):
                        continue
                except OSError:
                    continue
                dir_entries.append((entry.name.lower(), Path(entry.path)))
        dir_entries.sort(key=lambda item: item[0])
        if max_instances is not None:
            dir_entries = dir_entries[: max(0, int(max_instances))]
        for _name_key, inst_path in dir_entries:
            for game_root_cand in (inst_path / "minecraft", inst_path / ".minecraft"):
                tok_path = game_root_cand / "config" / "cma" / "bridge-token.txt"
                eff_stop = stop_at if stop_at is not None else game_root_cand
                try:
                    text = _read_token_file_nofollow(tok_path, stop_at=eff_stop)
                    if text is None:
                        continue
                    for ln in text.splitlines():
                        if ln.strip():
                            _add(ln)
                            break
                except (OSError, SafetyError):
                    continue
    except OSError:
        return tokens
    return tokens


def _utc_now() -> datetime:
    return datetime.now(timezone.utc)


def _iso_utc(dt: datetime | None = None) -> str:
    cur = dt or _utc_now()
    return cur.astimezone(timezone.utc).strftime("%Y-%m-%dT%H:%M:%S.%f")[:-3] + "Z"


def _iso_local() -> str:
    return datetime.now().astimezone().isoformat(timespec="milliseconds")


def _stamp_utc(dt: datetime | None = None) -> str:
    cur = dt or _utc_now()
    return cur.astimezone(timezone.utc).strftime("%Y-%m-%dT%H-%M-%S.%f")[:-3] + "Z"


def _sha256_text(text: str) -> str:
    return hashlib.sha256(text.encode("utf-8")).hexdigest()


def _sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as handle:
        while True:
            chunk = handle.read(65536)
            if not chunk:
                break
            h.update(chunk)
    return h.hexdigest()


def _safe_name(value: str, max_length: int = 80) -> str:
    cleaned = re.sub(r"[^a-z0-9._-]+", "-", value.strip().lower()).strip("-")
    if not cleaned:
        cleaned = "session"
    return cleaned[:max_length]


def _checkout_sha256(repo_root: Path) -> str:
    normalized = os.path.abspath(str(repo_root)).replace("\\", "/").rstrip("/").lower()
    return _sha256_text(normalized)


def get_session_context(repo_root: Path) -> dict[str, str]:
    """Resolve context key matching scripts/agent/AgentLog.Common.ps1."""
    kind = "checkout"
    value = ""
    if os.environ.get("CMA_SESSION_CONTEXT"):
        kind = "explicit"
        value = os.environ["CMA_SESSION_CONTEXT"]
    elif os.environ.get("CODEX_THREAD_ID"):
        kind = "codex-thread"
        value = os.environ["CODEX_THREAD_ID"]
    elif os.environ.get("CLAUDE_CODE_SESSION_ID"):
        kind = "claude-session"
        value = os.environ["CLAUDE_CODE_SESSION_ID"]

    if len(value) > 256 or _CTRL_CHARS_RE.search(value) or (kind != "checkout" and not value.strip()):
        raise UsageError(f"CMA evidence context selector ({kind}) must be 1-256 printable characters.")

    checkout_sha = _checkout_sha256(repo_root)
    key = _sha256_text(f"cma-session-context/v1\n{checkout_sha}\n{kind}\n{value}")[:32]
    return {"kind": kind, "key": key, "checkoutSha256": checkout_sha}


def evidence_root(paths: CmaPaths) -> Path:
    return paths.shadow_workspace / "logs" / "agent-evidence"


def context_pointer_path(paths: CmaPaths) -> Path:
    ctx = get_session_context(paths.repo_root)
    return evidence_root(paths) / "active" / f"{ctx['key']}.json"


def legacy_pointer_path(paths: CmaPaths) -> Path:
    return evidence_root(paths) / "active-session.json"


def workflow_gaps_root(paths: CmaPaths) -> Path:
    return paths.shadow_workspace / "logs" / "workflow-gaps"


def archives_root(paths: CmaPaths) -> Path:
    return paths.shadow_workspace / "artifacts" / "agent-archives"


def client_runtime_root(paths: CmaPaths) -> Path:
    return paths.shadow_workspace / "logs" / "client-runtime"


def _assert_shadow_path(paths: CmaPaths, target: Path) -> Path:
    return assert_path_within(paths.shadow_workspace, target)


def create_exclusive_text(path: Path, text: str) -> None:
    """Atomically claim and write a new UTF-8 file using O_CREAT | O_EXCL | O_WRONLY."""
    assert_no_reparse_components(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    assert_no_reparse_components(path.parent)
    flags = os.O_CREAT | os.O_EXCL | os.O_WRONLY | getattr(os, "O_BINARY", 0)
    data = text.encode("utf-8")
    fd = os.open(str(path), flags, 0o600)
    try:
        with os.fdopen(fd, "wb") as handle:
            handle.write(data)
            handle.flush()
            os.fsync(handle.fileno())
    except Exception:
        try:
            path.unlink(missing_ok=True)
        except OSError:
            pass
        raise


def append_jsonl_locked(path: Path, record: dict[str, Any], *, max_attempts: int = 100) -> None:
    """Append one JSON line under a sibling .lock file with bounded retry (interop with PS FileShare.Read)."""
    target = Path(os.path.abspath(str(path)))
    assert_no_reparse_components(target)
    target.parent.mkdir(parents=True, exist_ok=True)
    assert_no_reparse_components(target.parent)
    lock_path = target.parent / f"{target.name}.lock"
    assert_no_reparse_components(lock_path)

    line = (json.dumps(record, ensure_ascii=False, separators=(",", ":")) + "\n").encode("utf-8")
    lock_flags = os.O_CREAT | os.O_RDWR | getattr(os, "O_BINARY", 0)
    data_flags = os.O_CREAT | os.O_APPEND | os.O_WRONLY | getattr(os, "O_BINARY", 0)

    for attempt in range(1, max_attempts + 1):
        lock_fd: int | None = None
        locked = False
        try:
            lock_fd = os.open(str(lock_path), lock_flags, 0o600)
            if is_windows():
                import msvcrt

                os.lseek(lock_fd, 0, os.SEEK_SET)
                msvcrt.locking(lock_fd, msvcrt.LK_NBLCK, 1)
            else:
                import fcntl

                fcntl.flock(lock_fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
            locked = True

            data_fd = os.open(str(target), data_flags, 0o600)
            with os.fdopen(data_fd, "ab") as data_handle:
                data_handle.write(line)
                data_handle.flush()
                os.fsync(data_handle.fileno())
            return
        except OSError as exc:
            if attempt >= max_attempts:
                raise CmaError(
                    f"Could not acquire exclusive lock or append to {target} after {max_attempts} attempts: {exc}",
                    code="lock_timeout",
                ) from exc
            time.sleep(random.uniform(0.01, 0.06))
        finally:
            if lock_fd is not None:
                if locked:
                    try:
                        if is_windows():
                            import msvcrt

                            os.lseek(lock_fd, 0, os.SEEK_SET)
                            msvcrt.locking(lock_fd, msvcrt.LK_UNLCK, 1)
                        else:
                            import fcntl

                            fcntl.flock(lock_fd, fcntl.LOCK_UN)
                    except OSError:
                        pass
                try:
                    os.close(lock_fd)
                except OSError:
                    pass


def _read_session_pointer(paths: CmaPaths, pointer_path: Path) -> dict[str, Any]:
    pointer_abs = Path(os.path.abspath(str(pointer_path)))
    _assert_shadow_path(paths, pointer_abs)
    try:
        state = json.loads(pointer_abs.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as exc:
        raise SafetyError(f"Malformed CMA evidence session pointer: {pointer_abs}", code="malformed_pointer") from exc
    if not isinstance(state, dict) or not state.get("sessionId") or not state.get("sessionDirectory"):
        raise SafetyError(f"Malformed CMA evidence session pointer: {pointer_abs}", code="malformed_pointer")

    session_id = str(state["sessionId"])
    work_root = Path(os.path.abspath(str(evidence_root(paths) / "work")))
    assert_no_reparse_components(work_root, stop_at=paths.shadow_workspace)
    session_dir = Path(os.path.abspath(str(state["sessionDirectory"])))
    assert_no_reparse_components(session_dir, stop_at=paths.shadow_workspace)
    if (
        not _SAFE_ID_RE.match(session_id)
        or _ALL_DOTS_RE.match(session_id)
        or session_dir.name != session_id
        or os.path.normcase(str(session_dir.parent)) != os.path.normcase(str(work_root))
    ):
        raise SafetyError(
            "Active evidence session points outside its exact external work directory.",
            code="invalid_session_dir",
        )

    for rel in ("", "events.jsonl", "metadata.json", "commands", "artifacts"):
        candidate = session_dir / rel if rel else session_dir
        _assert_shadow_path(paths, candidate)
    return state


def _assert_scoped_pointer(paths: CmaPaths, state: dict[str, Any]) -> None:
    ctx = get_session_context(paths.repo_root)
    for field in ("schemaVersion", "contextKind", "contextKey", "checkoutSha256"):
        if field not in state:
            raise SafetyError(f"Evidence session pointer lacks {field}; refusing to use it.", code="invalid_pointer")
    if (
        str(state["schemaVersion"]) != "2"
        or str(state["contextKind"]) != ctx["kind"]
        or str(state["contextKey"]) != ctx["key"]
        or str(state["checkoutSha256"]) != ctx["checkoutSha256"]
    ):
        raise SafetyError(
            "Evidence session pointer belongs to a different context; refusing to use it.",
            code="context_mismatch",
        )
    meta_path = Path(str(state["sessionDirectory"])) / "metadata.json"
    try:
        metadata = json.loads(meta_path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as exc:
        raise SafetyError("Evidence session metadata is missing or malformed.", code="invalid_metadata") from exc
    binding = metadata.get("sessionContext") if isinstance(metadata, dict) else None
    bound_key = binding.get("key") if isinstance(binding, dict) else None
    if str(metadata.get("sessionId", "")) != str(state["sessionId"]) or str(bound_key or "") != ctx["key"]:
        raise SafetyError(
            "Evidence session metadata is bound to a different session or context.",
            code="metadata_mismatch",
        )


def _legacy_session_owned(paths: CmaPaths, state: dict[str, Any]) -> bool:
    meta_path = Path(str(state["sessionDirectory"])) / "metadata.json"
    try:
        metadata = json.loads(meta_path.read_text(encoding="utf-8"))
        owner = metadata.get("repository")
        if not isinstance(owner, str) or not owner.strip():
            return False
        return _checkout_sha256(Path(owner)) == _checkout_sha256(paths.repo_root)
    except (OSError, json.JSONDecodeError):
        return False


def active_pointer_file(paths: CmaPaths) -> Path:
    scoped = context_pointer_path(paths)
    legacy = legacy_pointer_path(paths)
    pin = os.environ.get("CMA_LEGACY_SESSION_ID", "")
    if not pin or not legacy.is_file():
        return scoped
    if scoped.exists():
        raise SafetyError(
            "CMA_LEGACY_SESSION_ID is set but this context also has its own evidence session; unset one.",
            code="ambiguous_session",
        )
    state = _read_session_pointer(paths, legacy)
    if str(state["sessionId"]) != pin or not _legacy_session_owned(paths, state):
        raise SafetyError(
            "CMA_LEGACY_SESSION_ID does not name the legacy evidence session owned by this checkout.",
            code="invalid_legacy_pin",
        )
    return legacy


def get_active_session(paths: CmaPaths) -> tuple[Path, dict[str, Any]]:
    ptr = active_pointer_file(paths)
    if not ptr.is_file():
        raise UsageError("No active CMA agent evidence session. Run `cma session start` first.")
    state = _read_session_pointer(paths, ptr)
    if ptr != legacy_pointer_path(paths):
        _assert_scoped_pointer(paths, state)
    session_dir = Path(str(state["sessionDirectory"]))
    if not session_dir.is_dir():
        raise CmaError(f"Active CMA session directory is missing: {session_dir}", code="missing_session_dir")
    return ptr, state


def write_event(
    paths: CmaPaths,
    session: dict[str, Any],
    event_type: str,
    message: str,
    data: dict[str, Any] | None = None,
    *,
    extra_tokens: list[str] | None = None,
) -> dict[str, Any]:
    tokens = extra_tokens if extra_tokens is not None else discover_bridge_tokens(paths.prism_root)
    event = {
        "schemaVersion": 1,
        "timestampUtc": _iso_utc(),
        "timestampLocal": _iso_local(),
        "sessionId": str(session["sessionId"]),
        "agent": str(session["agent"]),
        "type": event_type,
        "message": redact_text(message, extra_tokens=tokens),
        "data": redact_obj(data or {}, extra_tokens=tokens),
    }
    events_path = Path(str(session["sessionDirectory"])) / "events.jsonl"
    _assert_shadow_path(paths, events_path)
    append_jsonl_locked(events_path, event)
    return event


def read_session_events(session: dict[str, Any]) -> list[dict[str, Any]]:
    events_path = Path(str(session["sessionDirectory"])) / "events.jsonl"
    if not events_path.is_file():
        return []
    events: list[dict[str, Any]] = []
    for raw_line in events_path.read_text(encoding="utf-8", errors="replace").splitlines():
        raw_line = raw_line.strip()
        if not raw_line:
            continue
        try:
            obj = json.loads(raw_line)
            if isinstance(obj, dict):
                events.append(obj)
        except json.JSONDecodeError:
            continue
    return events


def get_open_commands(session: dict[str, Any]) -> list[dict[str, Any]]:
    events = read_session_events(session)
    ended: set[str] = set()
    for ev in events:
        if ev.get("type") == "command.end":
            data = ev.get("data")
            if isinstance(data, dict) and data.get("commandId"):
                ended.add(str(data["commandId"]))
    open_cmds: list[dict[str, Any]] = []
    for ev in events:
        if ev.get("type") != "command.start":
            continue
        data = ev.get("data")
        if not isinstance(data, dict) or not data.get("commandId"):
            continue
        cmd_id = str(data["commandId"])
        if cmd_id in ended:
            continue
        wpid = data.get("wrapperProcessId")
        wstart = data.get("wrapperStartedUtc")
        alive: bool | None = None
        if isinstance(wpid, int) and wpid > 0:
            if isinstance(wstart, str) and wstart.strip():
                if parse_utc_timestamp(wstart) is None:
                    alive = None
                else:
                    alive = is_same_process_alive(wpid, wstart)
            else:
                alive = is_same_process_alive(wpid)
        open_cmds.append(
            {
                "commandId": cmd_id,
                "startedAtUtc": str(ev.get("timestampUtc", "")),
                "command": str(ev.get("message", "")),
                "transcript": str(data.get("transcript", "")),
                "alive": alive,
            }
        )
    return open_cmds


def reconcile_interrupted_commands(paths: CmaPaths, session: dict[str, Any]) -> dict[str, list[str]]:
    interrupted: list[str] = []
    running: list[str] = []
    for item in get_open_commands(session):
        if item["alive"] is True:
            running.append(item["commandId"])
            continue
        write_event(
            paths,
            session,
            "command.end",
            item["command"],
            {
                "commandId": item["commandId"],
                "interrupted": True,
                "reason": "wrapper_identity_unrecorded" if item["alive"] is None else "wrapper_terminated",
                "exitCode": None,
                "succeeded": False,
                "transcript": item["transcript"],
                "reconciledAtUtc": _iso_utc(),
            },
        )
        interrupted.append(item["commandId"])
    return {"interrupted": interrupted, "running": running}


def _parse_iso(ts: str) -> datetime | None:
    if not ts:
        return None
    try:
        norm = ts.strip()
        if norm.endswith("Z"):
            norm = norm[:-1] + "+00:00"
        # Python 3.10 fromisoformat rejects 7-digit (.NET/PowerShell) fractional seconds.
        norm = re.sub(r"(\.\d{6})\d+", r"\1", norm)
        dt = datetime.fromisoformat(norm)
        if dt.tzinfo is None:
            dt = dt.replace(tzinfo=timezone.utc)
        return dt.astimezone(timezone.utc)
    except ValueError:
        return None


def get_stale_sessions(paths: CmaPaths, idle_minutes: int = 120) -> list[dict[str, Any]]:
    active_dir = evidence_root(paths) / "active"
    if not active_dir.is_dir():
        return []
    own_abs = os.path.normcase(os.path.abspath(str(context_pointer_path(paths))))
    now = _utc_now()
    stale: list[dict[str, Any]] = []
    for entry in sorted(active_dir.glob("*.json")):
        if os.path.normcase(os.path.abspath(str(entry))) == own_abs:
            continue
        try:
            state = _read_session_pointer(paths, entry)
        except Exception:
            continue
        events = read_session_events(state)
        last_ts = str(events[-1].get("timestampUtc", "")) if events else str(state.get("startedAtUtc", ""))
        last_dt = _parse_iso(last_ts)
        if last_dt is None:
            continue
        idle_min = (now - last_dt).total_seconds() / 60.0
        if idle_min < idle_minutes:
            continue
        open_cmds = get_open_commands(state)
        if any(cmd["alive"] is True for cmd in open_cmds):
            continue
        stale.append(
            {
                "sessionId": str(state["sessionId"]),
                "agent": str(state.get("agent", "")),
                "purpose": str(state.get("purpose", "")),
                "lastEventUtc": _iso_utc(last_dt),
                "idleHours": round(idle_min / 60.0, 1),
                "openCommands": len(open_cmds),
                "pointerPath": str(entry),
            }
        )
    return stale


def _run_git(repo_root: Path, args: list[str], *, timeout: int = 60) -> tuple[int, str, str]:
    try:
        res = subprocess.run(
            ["git", "-C", str(repo_root), *args],
            stdin=subprocess.DEVNULL,
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            timeout=timeout,
            check=False,
        )
        return res.returncode, res.stdout, res.stderr
    except subprocess.TimeoutExpired as exc:
        raise CmaError(
            f"Git command timed out after {timeout}s: git {' '.join(args)}",
            code="git_timeout",
        ) from exc
    except OSError as exc:
        return 1, "", str(exc)


def _git_snapshot(repo_root: Path, commands: list[list[str]]) -> str:
    blocks: list[str] = []
    for cmd in commands:
        _, out, err = _run_git(repo_root, cmd)
        combined = (out + ("\n" + err if err.strip() else "")).rstrip()
        blocks.append(f"COMMAND: git {' '.join(cmd)}")
        blocks.append(combined)
        blocks.append("")
    return "\n".join(blocks).rstrip() + "\n"


def _assert_no_reparse_in_tree(root: Path) -> None:
    assert_no_reparse_components(root)
    for dirpath, dirnames, filenames in os.walk(root, followlinks=False):
        dp = Path(dirpath)
        for name in (*dirnames, *filenames):
            p = dp / name
            if is_reparse_or_symlink(p):
                raise SafetyError(
                    f"Refusing to archive evidence containing a symlink or junction: {p}",
                    code="reparse_point_rejected",
                )


def _session_workflow_gap_dir(paths: CmaPaths, session_id: str) -> Path:
    if not _SAFE_ID_RE.match(session_id) or _ALL_DOTS_RE.match(session_id):
        raise UsageError(f"Invalid evidence session ID: {session_id}")
    gap_dir = workflow_gaps_root(paths) / session_id
    _assert_shadow_path(paths, gap_dir)
    return gap_dir


def _load_verified_session_gaps(paths: CmaPaths, session_id: str) -> list[dict[str, Any]]:
    gap_dir = _session_workflow_gap_dir(paths, session_id)
    if not gap_dir.is_dir():
        return []
    reports: list[dict[str, Any]] = []
    for file_path in sorted(gap_dir.glob("*.json")):
        if is_reparse_or_symlink(file_path) or file_path.stat().st_size > 131072:
            raise SafetyError(f"Unsafe or oversized private workflow report: {file_path}", code="invalid_gap_report")
        try:
            record = json.loads(file_path.read_text(encoding="utf-8"))
        except (OSError, json.JSONDecodeError) as exc:
            raise SafetyError(f"Malformed private workflow report: {file_path}", code="invalid_gap_report") from exc
        if not isinstance(record, dict):
            raise SafetyError(f"Malformed private workflow report: {file_path}", code="invalid_gap_report")
        try:
            parsed_id = str(uuid.UUID(str(record.get("id", ""))))
        except ValueError as exc:
            raise SafetyError(f"Invalid report UUID in {file_path}", code="invalid_gap_report") from exc
        if (
            file_path.stem != parsed_id
            or record.get("schemaVersion") != 1
            or record.get("type") != "workflow_gap"
            or str(record.get("evidenceSession", "")) != session_id
            or not str(record.get("expected", "")).strip()
            or not str(record.get("actual", "")).strip()
            or not isinstance(record.get("attemptedRoutes"), list)
            or len(record["attemptedRoutes"]) == 0
        ):
            raise SafetyError(f"Private workflow report failed verification: {file_path}", code="invalid_gap_report")
        reports.append(record)
    return reports


def _extract_command_instance_names(command_text: str) -> set[str]:
    names: set[str] = set()
    for match in _INSTANCE_ARG_RE.finditer(command_text):
        flag = (match.group("flag") or "").lower()
        val = match.group(2) or match.group(3) or match.group(4) or ""
        val = val.replace("''", "'").strip()
        if not val or val.startswith("$"):
            continue
        if flag.endswith("ids") and "," in val:
            for item in val.split(","):
                cleaned = item.strip().strip("'\"")
                if cleaned and not cleaned.startswith("$"):
                    names.add(cleaned)
        else:
            names.add(val)
    for match in _INSTANCES_QUOTED_PATH_RE.finditer(command_text):
        val = (match.group(1) or match.group(2) or "").strip()
        if val:
            names.add(val)
    for match in _INSTANCES_PATH_RE.finditer(command_text):
        val = match.group(1).strip()
        if val:
            names.add(val)
    return names


def _session_touched_instances_and_cutoffs(session: dict[str, Any]) -> tuple[list[str], dict[str, datetime]]:
    events = read_session_events(session)
    names_by_lower: dict[str, str] = {}
    latest_cmd: dict[str, tuple[str, bool]] = {}
    cutoffs: dict[str, datetime] = {}

    for ev in events:
        ev_type = ev.get("type")
        data = ev.get("data") if isinstance(ev.get("data"), dict) else {}
        cmd_id = str(data.get("commandId", ""))
        if ev_type == "command.start":
            msg = str(ev.get("message", ""))
            is_quit = bool(_QUIT_CMD_RE.search(msg))
            for name in _extract_command_instance_names(msg):
                low = name.lower()
                names_by_lower.setdefault(low, name)
                latest_cmd[low] = (cmd_id, is_quit)
                cutoffs.pop(low, None)
        elif ev_type == "command.end" and cmd_id:
            if bool(data.get("succeeded")):
                ts = _parse_iso(str(ev.get("timestampUtc", "")))
                if ts is not None:
                    for low, (last_id, was_quit) in list(latest_cmd.items()):
                        if last_id == cmd_id and was_quit:
                            cutoffs[low] = ts

    return sorted(names_by_lower.values(), key=str.lower), cutoffs


def _logged_shutdown(instance_root: str) -> bool:
    if not instance_root:
        return False
    root = Path(instance_root)
    for sub in ("minecraft", ".minecraft", ""):
        log_path = (root / sub / "logs" / "latest.log") if sub else (root / "logs" / "latest.log")
        if log_path.is_file():
            try:
                content = log_path.read_text(encoding="utf-8", errors="replace")
                if any(marker in content for marker in SHUTDOWN_MARKERS):
                    return True
            except OSError:
                continue
    return False


def _extract_instance_root_from_cmdline(command_line: str, instance_name: str) -> str:
    escaped = re.escape(instance_name)
    root_patterns = (
        rf'(?i)--gameDir\s+"([^"]+[\\/]instances[\\/]+{escaped})[\\/]',
        rf"(?i)--gameDir\s+'([^']+[\\/]instances[\\/]+{escaped})[\\/]",
        rf"(?i)--gameDir\s+((?:(?!--|\s-[A-Za-z]).)+?[\\/]instances[\\/]+{escaped})[\\/]",
        rf'(?i)="([^"]+[\\/]instances[\\/]+{escaped})[\\/]',
        rf"(?i)='([^']+[\\/]instances[\\/]+{escaped})[\\/]",
        rf'(?i)=([^"=;]*?[\\/]instances[\\/]+{escaped})[\\/]',
    )
    for pat in root_patterns:
        m = re.search(pat, command_line)
        if m:
            return m.group(1).strip()
    return ""


def _discover_running_touched_clients(
    paths: CmaPaths,
    touched_names: list[str],
    cutoffs: dict[str, datetime],
) -> tuple[list[dict[str, Any]], list[dict[str, Any]]]:
    if not touched_names:
        return [], []
    touched_low = {n.lower() for n in touched_names}

    # Fail closed if OS process enumeration fails.
    try:
        candidate_procs = list_candidate_processes()
    except CmaError:
        raise
    except Exception as exc:
        raise CmaError(
            f"Failed to enumerate running Minecraft processes for client disposition check: {exc}",
            code="process_enumeration_failed",
        ) from exc

    raw_instances: list[dict[str, Any]] = []
    prism_cfg_exists = (paths.prism_root / "prismlauncher.cfg").is_file()
    if prism_cfg_exists:
        from . import instance as _instance_mod

        list_fn = getattr(_instance_mod, "list_instances", None)
        if not callable(list_fn):
            raise CmaError("cma_cli.instance.list_instances is unavailable.", code="client_discovery_failed")
        try:
            res = list_fn(prism_root=paths.prism_root, shadow_workspace=paths.shadow_workspace)
        except CmaError:
            raise
        except Exception as exc:
            raise CmaError(
                f"Failed to enumerate Prism instances for client disposition check: {exc}",
                code="client_discovery_failed",
            ) from exc
        if isinstance(res, dict) and isinstance(res.get("instances"), list):
            raw_instances = [x for x in res["instances"] if isinstance(x, dict)]
        elif isinstance(res, list):
            raw_instances = [x for x in res if isinstance(x, dict)]

    running: list[dict[str, Any]] = []
    relaunched: list[dict[str, Any]] = []
    seen_keys: set[tuple[str, int]] = set()
    extra_match_names: dict[str, str] = {n.lower(): n for n in touched_names}

    def _record_match(
        matched_name: str,
        pid: int,
        inst_root: str,
        start_dt: datetime | None,
        cutoff_keys: tuple[str, ...],
    ) -> None:
        dedup = (matched_name.lower(), pid)
        if dedup in seen_keys:
            return
        seen_keys.add(dedup)
        cutoff: datetime | None = None
        for ck in cutoff_keys:
            if ck and ck in cutoffs:
                cutoff = cutoffs[ck]
                break
        entry = {
            "instance": matched_name,
            "processId": pid,
            "instanceRoot": inst_root,
            "startTimeUtc": _iso_utc(start_dt) if start_dt else None,
        }
        if cutoff is not None and start_dt is not None and start_dt > cutoff:
            relaunched.append(entry)
        else:
            running.append(entry)

    for inst in raw_instances:
        folder = str(
            inst.get("instanceId")
            or inst.get("folderId")
            or inst.get("folder")
            or inst.get("id")
            or ""
        )
        display = str(inst.get("name") or inst.get("displayName") or "")
        matched_name = ""
        if folder.lower() in touched_low:
            matched_name = folder
        elif display.lower() in touched_low:
            matched_name = display
        if not matched_name:
            continue
        if folder:
            extra_match_names.setdefault(folder.lower(), folder)
        is_running = bool(inst.get("running"))
        pids_raw = inst.get("pids") or inst.get("processIds")
        pid_val = inst.get("pid") or inst.get("processId")
        if not is_running and not pids_raw and not pid_val:
            continue

        inst_root = str(
            inst.get("instancePath")
            or inst.get("instanceRoot")
            or inst.get("path")
            or inst.get("gameRoot")
            or ""
        )
        start_dt = parse_utc_timestamp(inst.get("processStartTimeUtc") or inst.get("startTimeUtc") or "")
        pids: list[int] = []
        if isinstance(pids_raw, list):
            for p in pids_raw:
                if isinstance(p, int) and p > 0:
                    pids.append(p)
        elif isinstance(pid_val, int) and pid_val > 0:
            pids.append(pid_val)
        if not pids:
            pids = [0]

        for pid in pids:
            _record_match(
                matched_name,
                pid,
                inst_root,
                start_dt,
                (matched_name.lower(), folder.lower(), display.lower()),
            )

    # Direct process command-line cross-check (catches portable Prism roots or custom InstanceDir).
    for name in extra_match_names.values():
        pat = re.compile(rf"(?i)[\\/]instances[\\/]+{re.escape(name)}[\\/]")
        for proc in candidate_procs:
            cmdline = proc.command_line or ""
            if not pat.search(cmdline):
                continue
            inst_root = _extract_instance_root_from_cmdline(cmdline, name)
            start_dt = proc.start_time_utc
            if start_dt is None and proc.pid > 0:
                live = get_live_pid_info(proc.pid)
                if live is not None:
                    start_dt = live.start_time_utc
            _record_match(name, proc.pid, inst_root, start_dt, (name.lower(),))

    return running, relaunched


def _assert_client_disposition(
    paths: CmaPaths,
    session: dict[str, Any],
    disposition: str,
    client_note: str,
) -> dict[str, Any]:
    if disposition not in CLIENT_DISPOSITIONS:
        raise UsageError(f"Unknown --client-disposition '{disposition}'. Use: {', '.join(CLIENT_DISPOSITIONS)}")
    kept_open = disposition.startswith("kept-open-")
    lingering = disposition == "lingering-after-shutdown"
    if kept_open and not client_note.strip():
        raise SafetyError(
            f"--client-disposition {disposition} requires --client-note naming the instance and owner instruction.",
            code="client_note_required",
        )
    if lingering and not client_note.strip():
        raise SafetyError(
            "--client-disposition lingering-after-shutdown requires --client-note naming each lingering PID.",
            code="client_note_required",
        )

    touched, cutoffs = _session_touched_instances_and_cutoffs(session)
    running, relaunched = _discover_running_touched_clients(paths, touched, cutoffs)

    if lingering:
        if not running:
            raise SafetyError(
                "--client-disposition lingering-after-shutdown needs a client that is still running; use closed.",
                code="no_lingering_client",
            )
        for client in running:
            if not _logged_shutdown(str(client.get("instanceRoot", ""))):
                raise SafetyError(
                    f"{client['instance']} (PID {client['processId']}) has not logged a full shutdown ('Stopping!'). "
                    "Quit it cleanly first via `cma instance quit`.",
                    code="shutdown_not_logged",
                )
            pid = int(client["processId"])
            if pid > 0 and not re.search(rf"(?<!\d){pid}(?!\d)", client_note):
                raise SafetyError(
                    f"--client-note must name the lingering PID {pid} of {client['instance']} so the owner can end it.",
                    code="lingering_pid_missing",
                )
    elif not kept_open and running:
        desc = ", ".join(f"{c['instance']} (PID {c['processId']})" for c in running)
        raise SafetyError(
            f"Minecraft is still running for an instance this session touched: {desc}. "
            "Quit it via `cma instance quit` and verify exit before finishing, or pass "
            "--client-disposition lingering-after-shutdown / kept-open-owner-request / kept-open-owner-playing with --client-note.",
            code="client_still_running",
        )

    return {
        "disposition": disposition,
        "note": client_note,
        "instances": touched,
        "runningClients": [{"instance": c["instance"], "processId": c["processId"]} for c in running],
        "startedAfterSessionQuit": [
            {"instance": c["instance"], "processId": c["processId"], "startTimeUtc": c["startTimeUtc"]}
            for c in relaunched
        ],
    }


def _file_is_prefix(prefix_path: Path, full_path: Path) -> bool:
    if prefix_path.stat().st_size > full_path.stat().st_size:
        return False
    with prefix_path.open("rb") as pf, full_path.open("rb") as ff:
        while True:
            pb = pf.read(65536)
            if not pb:
                return True
            fb = ff.read(len(pb))
            if fb != pb:
                return False


def _legacy_runtime_root(explicit: str | None = None) -> Path:
    if explicit:
        return Path(explicit).expanduser().resolve()
    env_rt = os.environ.get("CMA_RUNTIME_ROOT")
    if env_rt:
        return Path(env_rt).expanduser().resolve()
    if is_windows():
        local = os.environ.get("LOCALAPPDATA") or str(Path.home() / "AppData" / "Local")
        return Path(local) / "CodexMinecraftAugment" / "runtime"
    xdg = os.environ.get("XDG_STATE_HOME")
    base = Path(xdg) if xdg else (Path.home() / ".local" / "state")
    return base / "codex-minecraft-augment"


def sync_audit_history(
    paths: CmaPaths,
    *,
    game_root: str | None = None,
    runtime_root: str | None = None,
) -> dict[str, Any]:
    dest_root = client_runtime_root(paths)
    _assert_shadow_path(paths, dest_root)
    dest_instances = dest_root / "instances"
    _assert_shadow_path(paths, dest_instances)
    dest_instances.mkdir(parents=True, exist_ok=True)

    src_runtime = _legacy_runtime_root(runtime_root)
    src_instances_dir = src_runtime / "instances"
    source_dirs: list[Path] = []
    if game_root:
        raw_game_root = Path(os.path.abspath(str(Path(game_root).expanduser())))
        assert_no_reparse_components(raw_game_root)
        key = game_root_hash(raw_game_root)
        candidate = src_instances_dir / key
        if candidate.is_dir():
            source_dirs.append(candidate)
    elif src_instances_dir.is_dir():
        for child in sorted(src_instances_dir.iterdir()):
            if child.is_dir() and _HEX64_RE.match(child.name):
                source_dirs.append(child)

    results: list[dict[str, Any]] = []
    for src_inst in source_dirs:
        if is_reparse_or_symlink(src_inst):
            raise SafetyError(
                f"Refusing to sync audit history from symlink or reparse point: {src_inst}",
                code="reparse_point_rejected",
            )
        src_audit = src_inst / "audit.jsonl"
        if is_reparse_or_symlink(src_audit):
            raise SafetyError(
                f"Refusing to sync audit history from symlink or reparse point: {src_audit}",
                code="reparse_point_rejected",
            )
        if not src_audit.is_file():
            continue
        dst_dir = dest_instances / src_inst.name
        _assert_shadow_path(paths, dst_dir)
        dst_dir.mkdir(parents=True, exist_ok=True)
        dst_audit = dst_dir / "audit.jsonl"
        _assert_shadow_path(paths, dst_audit)
        src_len = src_audit.stat().st_size

        if not dst_audit.is_file():
            shutil.copy2(src_audit, dst_audit, follow_symlinks=False)
            op = "copied"
        else:
            dst_len = dst_audit.stat().st_size
            if dst_len < src_len and _file_is_prefix(dst_audit, src_audit):
                with src_audit.open("rb") as sf, dst_audit.open("ab") as df:
                    sf.seek(dst_len)
                    shutil.copyfileobj(sf, df, 65536)
                    df.flush()
                    os.fsync(df.fileno())
                op = "extended"
            elif src_len <= dst_len and _file_is_prefix(src_audit, dst_audit):
                op = "already_retained"
            else:
                src_hash = _sha256_file(src_audit)
                imports_dir = dst_dir / "imports"
                _assert_shadow_path(paths, imports_dir)
                imports_dir.mkdir(parents=True, exist_ok=True)
                import_path = imports_dir / f"{src_hash}-audit.jsonl"
                _assert_shadow_path(paths, import_path)
                if not import_path.is_file():
                    shutil.copy2(src_audit, import_path, follow_symlinks=False)
                    op = "preserved_divergent_import"
                else:
                    op = "divergent_import_already_retained"

        reg_path = src_inst / "runtime" / "bridge-instance.json"
        if reg_path.is_file() and not is_reparse_or_symlink(reg_path):
            try:
                reg = json.loads(reg_path.read_text(encoding="utf-8"))
                meta = {
                    "schemaVersion": 1,
                    "instanceKey": src_inst.name,
                    "instanceId": str(reg.get("instanceId", "")),
                    "gameRoot": str(reg.get("gameRoot", "")),
                    "synchronizedAtUtc": _iso_utc(),
                }
                meta_dst = dst_dir / "instance.json"
                _assert_shadow_path(paths, meta_dst)
                atomic_write_text(meta_dst, json.dumps(meta, indent=2) + "\n")
            except (OSError, json.JSONDecodeError):
                pass

        results.append(
            {
                "instanceKey": src_inst.name,
                "operation": op,
                "sourceBytes": src_len,
                "retainedBytes": dst_audit.stat().st_size,
                "destination": str(dst_audit),
            }
        )

    return {
        "schemaVersion": 1,
        "historyRoot": str(dest_root),
        "sourceRuntimeRoot": str(src_runtime),
        "outsideRepository": True,
        "synchronized": len(results),
        "instances": results,
    }


def _resolve_from_args(args: argparse.Namespace, *, ensure_shadow: bool = False) -> CmaPaths:
    paths = resolve_paths(
        repo=getattr(args, "repo", None),
        prism=getattr(args, "prism", None),
        shadow=getattr(args, "shadow", None),
        ensure_shadow=ensure_shadow,
    )
    if ensure_shadow:
        resolve_shadow_workspace(paths.repo_root, shadow_root=paths.shadow_root, ensure=True)
    return paths


def _as_json(args: argparse.Namespace) -> bool:
    return bool(getattr(args, "json", False) or getattr(args, "global_json", False))


# --- Subcommand handlers ---


def _cmd_start(args: argparse.Namespace) -> int:
    agent_val = (args.agent or "").strip()
    purpose_val = (args.purpose or "").strip()
    if not agent_val:
        raise UsageError("--agent must not be blank.")
    if not purpose_val:
        raise UsageError("--purpose must not be blank.")

    paths = _resolve_from_args(args, ensure_shadow=True)
    ctx = get_session_context(paths.repo_root)
    ptr = active_pointer_file(paths)
    _assert_shadow_path(paths, ptr)

    reused = False
    if ptr.is_file():
        _, state = get_active_session(paths)
        if getattr(args, "no_reuse", False):
            raise SafetyError(
                f"A CMA evidence session is already active for this context ({state.get('sessionId')}); "
                "refusing to reuse because --no-reuse was specified.",
                code="session_already_active",
            )
        if str(state.get("agent", "")).lower() != agent_val.lower():
            raise SafetyError(
                f"Another agent's CMA evidence session is active ({state.get('agent')}: {state.get('sessionId')}). "
                "Wait until it finishes; do not reuse it.",
                code="session_owned_by_other_agent",
            )
        reused = True
        session_id = str(state["sessionId"])
        session_dir = Path(str(state["sessionDirectory"]))
    else:
        now = _utc_now()
        purpose_val = redact_text(purpose_val, extra_tokens=discover_bridge_tokens(paths.prism_root))
        agent_safe = _safe_name(agent_val, 32)
        purpose_safe = _safe_name(purpose_val, 48)
        session_id = f"{_stamp_utc(now)}-{agent_safe}-{purpose_safe}-{uuid.uuid4().hex[:8]}"
        session_dir = evidence_root(paths) / "work" / session_id
        _assert_shadow_path(paths, session_dir)
        if session_dir.exists():
            raise SafetyError(f"Refusing to reuse an existing evidence directory: {session_dir}", code="dir_exists")

        state = {
            "schemaVersion": 2,
            "sessionId": session_id,
            "agent": agent_val,
            "purpose": purpose_val,
            "sessionDirectory": str(session_dir),
            "startedAtUtc": _iso_utc(now),
            "contextKind": ctx["kind"],
            "contextKey": ctx["key"],
            "checkoutSha256": ctx["checkoutSha256"],
        }

        # Populate session directory and metadata.json BEFORE publishing the active pointer so an
        # interrupted start (Ctrl+C / kill) can never lock out the context with a dangling pointer.
        try:
            (session_dir / "commands").mkdir(parents=True, exist_ok=True)
            (session_dir / "artifacts").mkdir(parents=True, exist_ok=True)
            _, branch_out, _ = _run_git(paths.repo_root, ["branch", "--show-current"])
            _, commit_out, _ = _run_git(paths.repo_root, ["rev-parse", "HEAD"])
            branch = branch_out.strip()
            commit = commit_out.strip()
            metadata = {
                "schemaVersion": 1,
                "sessionId": session_id,
                "agent": state["agent"],
                "purpose": state["purpose"],
                "startedAtUtc": state["startedAtUtc"],
                "startedAtLocal": _iso_local(),
                "repository": str(paths.repo_root),
                "branch": branch,
                "startingCommit": commit,
                "machine": socket.gethostname(),
                "processId": os.getpid(),
                "pythonVersion": sys.version.split()[0],
                "sessionContext": {"kind": ctx["kind"], "key": ctx["key"]},
            }
            atomic_write_text(session_dir / "metadata.json", json.dumps(metadata, indent=2) + "\n")
            git_start = _git_snapshot(
                paths.repo_root,
                [
                    ["status", "--short", "--branch"],
                    ["log", "-5", "--oneline", "--decorate"],
                    ["diff", "--stat"],
                ],
            )
            atomic_write_text(session_dir / "git-start.txt", git_start)
            write_event(
                paths,
                state,
                "session.start",
                state["purpose"],
                {
                    "branch": branch,
                    "startingCommit": commit,
                    "contextKind": ctx["kind"],
                    "bootstrapCommands": [
                        "git status --short --branch",
                        "git log -5 --oneline --decorate",
                        "git diff --stat",
                    ],
                },
            )
        except BaseException:
            shutil.rmtree(session_dir, ignore_errors=True)
            raise

        try:
            create_exclusive_text(ptr, json.dumps(state, indent=2) + "\n")
        except FileExistsError as exc:
            shutil.rmtree(session_dir, ignore_errors=True)
            raise SafetyError(
                "A CMA evidence session is already active or starting for this context; this start wrote no evidence.",
                code="session_already_active",
            ) from exc

        def _rollback_new_pointer(startup_exc: BaseException) -> None:
            if reused:
                return
            try:
                current = _read_session_pointer(paths, ptr)
            except Exception as rollback_exc:
                note = (
                    f"Active pointer {ptr} was preserved because ownership validation failed "
                    f"during rollback: {rollback_exc}"
                )
                if isinstance(startup_exc, CmaError):
                    merged = dict(startup_exc.details) if isinstance(startup_exc.details, dict) else {}
                    if startup_exc.details is not None and not isinstance(startup_exc.details, dict):
                        merged["cause"] = startup_exc.details
                    merged["pointerPreserved"] = True
                    merged["pointerPath"] = str(ptr)
                    merged["pointerRollbackError"] = str(rollback_exc)
                    startup_exc.details = merged
                base_msg = str(startup_exc)
                startup_exc.args = (f"{base_msg}; {note}" if base_msg else note,)
                return
            if current.get("sessionId") == session_id:
                ptr.unlink(missing_ok=True)

    def _resolve_feed_agent(agent_label: str) -> str:
        low = (agent_label or "").lower()
        if "claude" in low:
            return "claude"
        if "codex" in low:
            return "codex"
        return "cli"

    update_check: dict[str, Any] | None = None
    audit_sync: dict[str, Any]
    try:
        if args.skip_update_check:
            write_event(
                paths,
                state,
                "note",
                "User explicitly skipped the CMA package update check for this task.",
                {
                    "reference": "Current user request",
                    "details": "No remote manifest/feed check, repository update, skill sync, or JAR replacement was attempted.",
                },
            )
        else:
            try:
                from .package_ops import get_package_status

                feed_agent = _resolve_feed_agent(str(state.get("agent") or ""))
                pkg = get_package_status(
                    paths.repo_root,
                    fetch_remote=True,
                    shadow_workspace=paths.shadow_workspace,
                    agent=feed_agent,
                )
                unread_entries = list(pkg.get("newEntries") or [])
                remote_status = str(pkg.get("remoteStatus") or "not_checked")
                onboarding_q = str(pkg.get("onboardingQuestion") or "")
                skill_current = (
                    pkg.get("installedClaudeSkillCurrent")
                    if feed_agent == "claude"
                    else pkg.get("installedSkillCurrent")
                )
                update_available = bool(
                    remote_status == "update_available"
                    or not skill_current
                    or bool(unread_entries)
                )
                max_inline_unread = 5
                compact_unread = unread_entries[:max_inline_unread]
                update_check = {
                    "checked": True,
                    "feedAgent": feed_agent,
                    "packageVersion": pkg.get("packageVersion"),
                    "sequence": pkg.get("sequence"),
                    "installedSkillCurrent": pkg.get("installedSkillCurrent"),
                    "installedClaudeSkillCurrent": pkg.get("installedClaudeSkillCurrent"),
                    "updateChannel": pkg.get("updateChannel"),
                    "jarInstallPolicy": pkg.get("jarInstallPolicy"),
                    "onboardingQuestion": onboarding_q,
                    "remoteStatus": remote_status,
                    "remoteSequence": pkg.get("remoteSequence", 0),
                    "remoteError": pkg.get("remoteError", ""),
                    "unreadCount": len(unread_entries),
                    "unreadEntries": compact_unread,
                    "unreadEntriesTruncated": len(unread_entries) > max_inline_unread,
                    "updateAvailable": update_available,
                }
                write_event(
                    paths,
                    state,
                    "note",
                    (
                        f"Startup package check (agent={feed_agent}): seq={pkg.get('sequence')} "
                        f"remote={remote_status} unread={len(unread_entries)} "
                        f"skillCurrent={skill_current} policy={pkg.get('jarInstallPolicy') or 'unset'}"
                    ),
                    {"reference": "updates/manifest.json", "updateCheck": update_check},
                )
            except SafetyError:
                raise
            except Exception as exc:
                update_check = {"checked": False, "error": redact_text(str(exc), extra_tokens=discover_bridge_tokens(paths.prism_root))}
                write_event(
                    paths,
                    state,
                    "note",
                    f"Startup package check could not complete: {update_check['error']}",
                    {"reference": "updates/manifest.json", "updateCheck": update_check},
                )

        try:
            audit_sync = sync_audit_history(paths)
            write_event(
                paths,
                state,
                "note",
                f"Startup audit history sync completed (synchronized={audit_sync.get('synchronized', 0)}).",
                {"reference": "shadow-workspace/logs/client-runtime", "auditSync": audit_sync},
            )
        except SafetyError:
            raise
        except Exception as exc:
            audit_sync = {"synced": False, "error": redact_text(str(exc), extra_tokens=discover_bridge_tokens(paths.prism_root))}
            write_event(
                paths,
                state,
                "note",
                f"Startup audit history sync could not complete: {audit_sync['error']}",
                {"reference": "shadow-workspace/logs/client-runtime", "auditSync": audit_sync},
            )
    except BaseException as exc:
        if not reused:
            _rollback_new_pointer(exc)
        raise

    data = {
        "sessionId": session_id,
        "agent": state["agent"],
        "purpose": state["purpose"],
        "reused": reused,
        "sessionDirectory": str(session_dir),
        "pointerPath": str(ptr),
        "contextKind": ctx["kind"],
        "contextKey": ctx["key"],
        "shadowWorkspace": str(paths.shadow_workspace),
        "skipUpdateCheck": bool(args.skip_update_check),
        "updateCheck": update_check,
        "auditSync": audit_sync,
    }
    action = "Reused" if reused else "Started"
    text_lines = [
        f"{action} CMA agent evidence session: {session_id}",
        f"Evidence directory: {session_dir}",
    ]
    if update_check and update_check.get("checked"):
        unread_list = update_check.get("unreadEntries") or []
        total_unread = int(update_check.get("unreadCount", len(unread_list)) or 0)
        if unread_list:
            feed_agent = str(update_check.get("feedAgent") or "cli")
            preview_limit = 5
            if total_unread <= preview_limit:
                text_lines.append(f"Unread CMA updates ({total_unread}, agent={feed_agent}):")
            else:
                text_lines.append(
                    f"Unread CMA updates ({total_unread} total, showing first {preview_limit}, agent={feed_agent}):"
                )
            for entry in unread_list[:preview_limit]:
                text_lines.append(
                    f"  #{entry.get('sequence')} ({entry.get('packageVersion', '')}): {entry.get('summary', '')}"
                )
            if total_unread > preview_limit:
                remaining = total_unread - preview_limit
                text_lines.append(
                    f"  ... and {remaining} more unread update(s); run `cma update check --agent {feed_agent}` "
                    f"to view all and `cma update ack --agent {feed_agent}` after reviewing."
                )
            else:
                text_lines.append(f"  Run `cma update ack --agent {feed_agent}` after reviewing.")
        if update_check.get("remoteStatus") == "update_available":
            text_lines.append(
                f"Remote update available: sequence #{update_check.get('remoteSequence')} "
                "(run `cma update check` / `cma update apply`)."
            )
        if update_check.get("onboardingQuestion"):
            text_lines.append(f"Onboarding required: {update_check['onboardingQuestion']}")
    return emit_success("session start", data, as_json=_as_json(args), text="\n".join(text_lines))


def _cmd_status(args: argparse.Namespace) -> int:
    paths = _resolve_from_args(args, ensure_shadow=False)
    ctx = get_session_context(paths.repo_root)
    ptr = active_pointer_file(paths)
    stale = get_stale_sessions(paths)

    if not ptr.is_file():
        data = {
            "active": False,
            "sessionId": None,
            "agent": None,
            "purpose": None,
            "startedAtUtc": None,
            "directory": None,
            "eventCount": 0,
            "commandCount": 0,
            "artifactCount": 0,
            "openCommands": 0,
            "openCommandIds": [],
            "contextKind": ctx["kind"],
            "contextKey": ctx["key"],
            "shadowWorkspace": str(paths.shadow_workspace),
            "workspacePath": str(paths.shadow_workspace),
            "evidenceRoot": str(evidence_root(paths)),
            "staleSessions": stale,
        }
        text = (
            f"No active CMA evidence session (context={ctx['kind']}:{ctx['key'][:8]}).\n"
            f"Shadow workspace: {paths.shadow_workspace}"
        )
        return emit_success("session status", data, as_json=_as_json(args), text=text)

    _, session = get_active_session(paths)
    session_dir = Path(str(session["sessionDirectory"]))
    events = read_session_events(session)
    cmd_dir = session_dir / "commands"
    art_dir = session_dir / "artifacts"
    cmd_count = sum(1 for p in cmd_dir.iterdir() if p.is_file()) if cmd_dir.is_dir() else 0
    art_count = sum(1 for p in art_dir.rglob("*") if p.is_file()) if art_dir.is_dir() else 0
    open_cmds = get_open_commands(session)

    data = {
        "active": True,
        "sessionId": str(session["sessionId"]),
        "agent": str(session["agent"]),
        "purpose": str(session["purpose"]),
        "startedAtUtc": str(session["startedAtUtc"]),
        "directory": str(session_dir),
        "eventCount": len(events),
        "commandCount": cmd_count,
        "artifactCount": art_count,
        "openCommands": len(open_cmds),
        "openCommandIds": [c["commandId"] for c in open_cmds],
        "contextKind": ctx["kind"],
        "contextKey": ctx["key"],
        "shadowWorkspace": str(paths.shadow_workspace),
        "workspacePath": str(paths.shadow_workspace),
        "evidenceRoot": str(evidence_root(paths)),
        "staleSessions": stale,
    }
    lines = [
        f"Session: {data['sessionId']}",
        f"Agent: {data['agent']} | Purpose: {data['purpose']}",
        f"Events: {data['eventCount']} | Commands: {data['commandCount']} | Artifacts: {data['artifactCount']} | OpenCommands: {data['openCommands']}",
        f"Directory: {data['directory']}",
        f"Shadow workspace: {data['shadowWorkspace']}",
    ]
    for s in stale:
        lines.append(
            f"WARNING: Stale session (owner decision needed): {s['sessionId']} agent={s['agent']} idle={s['idleHours']}h openCommands={s['openCommands']}"
        )
    return emit_success("session status", data, as_json=_as_json(args), text="\n".join(lines))


def _cmd_workspace_path(args: argparse.Namespace) -> int:
    paths = _resolve_from_args(args, ensure_shadow=bool(getattr(args, "ensure", False)))
    data = {
        "shadowWorkspace": str(paths.shadow_workspace),
        "workspacePath": str(paths.shadow_workspace),
        "evidenceRoot": str(evidence_root(paths)),
        "clientRuntimeRoot": str(client_runtime_root(paths)),
        "archivesRoot": str(archives_root(paths)),
    }
    return emit_success("session workspace-path", data, as_json=_as_json(args), text=str(paths.shadow_workspace))


def _cmd_session_id(args: argparse.Namespace) -> int:
    paths = _resolve_from_args(args, ensure_shadow=False)
    _, session = get_active_session(paths)
    sid = str(session["sessionId"])
    return emit_success("session id", {"sessionId": sid}, as_json=_as_json(args), text=sid)


def _resolve_shell_executable(shell_choice: str, *, for_ps1: bool = False) -> tuple[str, str]:
    """Return (kind, executable_path) for session run shell execution."""
    choice = (shell_choice or "auto").strip().lower()
    if choice == "auto":
        if for_ps1 or is_windows():
            for kind, candidates in (
                ("pwsh", ("pwsh", "pwsh.exe")),
                ("powershell", ("powershell.exe", "powershell")),
            ):
                for cand in candidates:
                    found = shutil.which(cand)
                    if found:
                        return kind, found
            if for_ps1:
                raise CmaError(
                    "Cannot execute .ps1 script: neither `pwsh` nor `powershell` was found on PATH.",
                    code="shell_not_found",
                )
            comspec = os.environ.get("COMSPEC") or shutil.which("cmd.exe") or "cmd.exe"
            return "cmd", comspec
        sh_exe = shutil.which("sh") or "/bin/sh"
        return "sh", sh_exe

    if choice == "pwsh":
        found = shutil.which("pwsh") or shutil.which("pwsh.exe")
        if not found:
            raise UsageError("Requested --shell pwsh, but `pwsh` was not found on PATH.")
        return "pwsh", found
    if choice == "powershell":
        found = shutil.which("powershell.exe") or shutil.which("powershell")
        if not found:
            raise UsageError("Requested --shell powershell, but `powershell` was not found on PATH.")
        return "powershell", found
    if choice == "cmd":
        found = os.environ.get("COMSPEC") or shutil.which("cmd.exe")
        if not found:
            raise UsageError("Requested --shell cmd, but `cmd.exe` was not found.")
        return "cmd", found
    if choice == "sh":
        found = shutil.which("sh") or ("/bin/sh" if os.path.exists("/bin/sh") else None)
        if not found:
            raise UsageError("Requested --shell sh, but `sh` was not found.")
        return "sh", found
    raise UsageError(f"Unsupported --shell '{shell_choice}'. Use: auto, pwsh, powershell, cmd, sh.")


def _parse_json_string_array(raw: str, flag_name: str) -> list[str]:
    text = (raw or "").lstrip("\ufeff").strip()
    if not text:
        return []
    try:
        parsed = json.loads(text)
    except json.JSONDecodeError as exc:
        raise UsageError(f"{flag_name} must be a JSON array of strings: {exc}") from exc
    if not isinstance(parsed, list) or not all(isinstance(x, str) for x in parsed):
        raise UsageError(f"{flag_name} must be a JSON array of strings.")
    return list(parsed)


def _cmd_run(args: argparse.Namespace) -> int:
    paths = _resolve_from_args(args, ensure_shadow=False)
    _, session = get_active_session(paths)

    raw_cmd = list(args.cmd or [])
    if raw_cmd and raw_cmd[0] == "--":
        raw_cmd = raw_cmd[1:]
    cmd_str = getattr(args, "command", None)
    file_arg = getattr(args, "file", None)
    shell_choice = getattr(args, "shell", "auto") or "auto"
    arg_list_json = getattr(args, "argument_list_json", "") or ""

    modes = sum(bool(x) for x in (cmd_str is not None, file_arg is not None, bool(raw_cmd) and file_arg is None))
    if cmd_str is not None and file_arg is not None:
        raise UsageError("Pass only one of --command <str>, --file <script>, or `-- <cmd...>`.")
    if cmd_str is not None and raw_cmd:
        raise UsageError("Pass either --command <str> or `-- <cmd...>`, not both.")
    if modes == 0:
        raise UsageError("Specify a command via `-- <cmd...>`, `--command <str>`, or `--file <script>`.")
    if arg_list_json and file_arg is None:
        raise UsageError("--argument-list-json is only valid with --file.")

    cwd = Path(os.path.abspath(str(Path(args.cwd).expanduser()))) if args.cwd else paths.repo_root
    if not cwd.is_dir():
        raise UsageError(f"Working directory does not exist: {cwd}")

    started_utc = _utc_now()
    started_local = _iso_local()
    cmd_id = f"{_stamp_utc(started_utc)}-{uuid.uuid4().hex[:8]}"
    transcript_rel = f"commands/{cmd_id}.log"
    transcript_path = Path(str(session["sessionDirectory"])) / "commands" / f"{cmd_id}.log"
    _assert_shadow_path(paths, transcript_path)

    tokens = discover_bridge_tokens(paths.prism_root)
    script_info: dict[str, Any] | None = None
    exec_argv: list[str]

    if file_arg is not None:
        script_path = Path(os.path.abspath(str(Path(file_arg).expanduser())))
        assert_no_reparse_components(script_path)
        if not script_path.is_file():
            raise UsageError(f"--file must name an existing script file: {script_path}")
        script_bytes = script_path.read_bytes()
        script_hash = hashlib.sha256(script_bytes).hexdigest()
        suffix = script_path.suffix or ".script"
        script_copy_rel: str | None = f"commands/{cmd_id}.script{suffix}"
        script_copy_path = Path(str(session["sessionDirectory"])) / script_copy_rel
        _assert_shadow_path(paths, script_copy_path)
        script_copy_path.parent.mkdir(parents=True, exist_ok=True)
        # Retain a redacted UTF-8 copy (preserving original SHA-256 for provenance) so secrets never leak into ZIP archives.
        if b"\x00" in script_bytes:
            script_copy_rel = None
            script_text = "<binary script omitted from redacted copy>"
        else:
            raw_script_text = script_bytes.decode("utf-8", errors="replace").lstrip("\ufeff")
            script_text = redact_text(raw_script_text, extra_tokens=tokens)
            atomic_write_text(script_copy_path, script_text)

        script_args = _parse_json_string_array(arg_list_json, "--argument-list-json") + raw_cmd
        is_ps1 = script_path.suffix.lower() == ".ps1"
        shell_kind, shell_exe = _resolve_shell_executable(shell_choice, for_ps1=is_ps1)
        if shell_kind in ("pwsh", "powershell"):
            exec_argv = [shell_exe, "-NoLogo", "-NoProfile", "-NonInteractive", "-File", str(script_path), *script_args]
        elif shell_kind == "cmd":
            exec_argv = [shell_exe, "/d", "/c", str(script_path), *script_args]
        else:
            exec_argv = [shell_exe, str(script_path), *script_args]

        quoted_args = " ".join(subprocess.list2cmdline([a]) for a in script_args)
        invocation = f"& '{str(script_path).replace(chr(39), chr(39) * 2)}'" + (f" {quoted_args}" if quoted_args else "")
        copy_label = script_copy_rel or "omitted"
        display_cmd = (
            f"{invocation}\n# script sha256: {script_hash} bytes: {len(script_bytes)} copy: {copy_label}\n{script_text}"
        )
        script_info = {
            "path": str(script_path),
            "sha256": script_hash,
            "bytes": len(script_bytes),
            "copy": script_copy_rel,
            "redactedCopy": script_copy_rel is not None,
            "argumentList": script_args,
        }
    elif cmd_str is not None:
        shell_kind, shell_exe = _resolve_shell_executable(shell_choice, for_ps1=False)
        if shell_kind in ("pwsh", "powershell"):
            exec_argv = [shell_exe, "-NoLogo", "-NoProfile", "-NonInteractive", "-Command", cmd_str]
        elif shell_kind == "cmd":
            exec_argv = [shell_exe, "/d", "/s", "/c", cmd_str]
        else:
            exec_argv = [shell_exe, "-c", cmd_str]
        display_cmd = cmd_str
    else:
        exec_argv = raw_cmd
        display_cmd = subprocess.list2cmdline(raw_cmd)

    live_self = get_live_pid_info(os.getpid())
    wrapper_started_utc = (
        format_iso_utc(live_self.start_time_utc)
        if (live_self is not None and live_self.start_time_utc is not None)
        else _iso_utc(started_utc)
    )

    write_event(
        paths,
        session,
        "command.start",
        display_cmd,
        {
            "commandId": cmd_id,
            "workingDirectory": str(cwd),
            "transcript": transcript_rel,
            "script": script_info,
            "wrapperProcessId": os.getpid(),
            "wrapperStartedUtc": wrapper_started_utc,
        },
        extra_tokens=tokens,
    )

    env = os.environ.copy()
    t0 = time.monotonic()
    try:
        proc = subprocess.run(
            exec_argv,
            shell=False,
            cwd=str(cwd),
            env=env,
            stdin=subprocess.DEVNULL,
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            check=False,
        )
        stdout_text = proc.stdout or ""
        stderr_text = proc.stderr or ""
        exit_code = int(proc.returncode)
    except OSError as exc:
        stdout_text = ""
        stderr_text = str(exc) + "\n"
        exit_code = 1
    duration_ms = int((time.monotonic() - t0) * 1000)

    # Refresh token list after child execution in case a new bridge-token.txt was generated.
    post_tokens = discover_bridge_tokens(paths.prism_root)
    if post_tokens:
        merged_tokens = list(dict.fromkeys([*tokens, *post_tokens]))
    else:
        merged_tokens = tokens

    redacted_out = redact_text(stdout_text, extra_tokens=merged_tokens)
    redacted_err = redact_text(stderr_text, extra_tokens=merged_tokens)
    as_json = _as_json(args)
    if not as_json:
        if redacted_out:
            sys.stdout.write(redacted_out)
            if not redacted_out.endswith("\n"):
                sys.stdout.write("\n")
        if redacted_err:
            sys.stderr.write(redacted_err)
            if not redacted_err.endswith("\n"):
                sys.stderr.write("\n")

    # Child command may have finished/archived this session itself.
    still_active = False
    try:
        _, current = get_active_session(paths)
        still_active = str(current["sessionId"]) == str(session["sessionId"])
    except Exception:
        still_active = False

    if not still_active:
        if as_json:
            payload = {
                "ok": exit_code == 0,
                "command": "session run",
                "data": redact_obj(
                    {
                        "commandId": cmd_id,
                        "sessionId": str(session["sessionId"]),
                        "sessionClosedDuringCommand": True,
                        "durationMilliseconds": duration_ms,
                        "exitCode": exit_code,
                        "succeeded": exit_code == 0,
                        "stdout": redacted_out,
                        "stderr": redacted_err,
                    },
                    extra_tokens=merged_tokens,
                ),
                "error": None if exit_code == 0 else {"code": "command_failed", "message": f"Command exited with code {exit_code}"},
            }
            sys.stdout.write(json.dumps(payload, indent=2, ensure_ascii=True) + "\n")
        else:
            sys.stderr.write(
                f"CMA evidence session {session['sessionId']} closed during this command; "
                "its end record was not added to the archived session.\n"
            )
        return exit_code

    header = {
        "schemaVersion": 1,
        "commandId": cmd_id,
        "sessionId": str(session["sessionId"]),
        "startedAtUtc": _iso_utc(started_utc),
        "startedAtLocal": started_local,
        "workingDirectory": str(cwd),
        "command": redact_text(display_cmd, extra_tokens=merged_tokens),
        "script": redact_obj(script_info, extra_tokens=merged_tokens) if script_info is not None else None,
        "durationMilliseconds": duration_ms,
        "exitCode": exit_code,
        "succeeded": exit_code == 0,
    }
    transcript_body = (
        json.dumps(header, indent=2, ensure_ascii=False)
        + "\n--- STDOUT ---\n"
        + redacted_out.rstrip("\r\n")
        + "\n--- STDERR ---\n"
        + redacted_err.rstrip("\r\n")
        + "\n"
    )
    atomic_write_text(transcript_path, transcript_body)
    write_event(
        paths,
        session,
        "command.end",
        display_cmd,
        {
            "commandId": cmd_id,
            "durationMilliseconds": duration_ms,
            "exitCode": exit_code,
            "succeeded": exit_code == 0,
            "transcript": transcript_rel,
        },
        extra_tokens=merged_tokens,
    )
    if as_json:
        run_data = {
            "commandId": cmd_id,
            "sessionId": str(session["sessionId"]),
            "workingDirectory": str(cwd),
            "durationMilliseconds": duration_ms,
            "exitCode": exit_code,
            "succeeded": exit_code == 0,
            "transcript": transcript_rel,
            "transcriptPath": str(transcript_path),
            "stdout": redacted_out,
            "stderr": redacted_err,
        }
        payload = {
            "ok": exit_code == 0,
            "command": "session run",
            "data": redact_obj(run_data, extra_tokens=merged_tokens),
            "error": None if exit_code == 0 else {"code": "command_failed", "message": f"Command exited with code {exit_code}"},
        }
        sys.stdout.write(json.dumps(payload, indent=2, ensure_ascii=True) + "\n")
    return exit_code


def _cmd_event(args: argparse.Namespace) -> int:
    paths = _resolve_from_args(args, ensure_shadow=False)
    _, session = get_active_session(paths)
    if not args.message.strip():
        raise UsageError("--message must not be blank.")
    tokens = discover_bridge_tokens(paths.prism_root)
    ev = write_event(
        paths,
        session,
        args.type,
        args.message,
        {"reference": args.reference or "", "details": args.details or ""},
        extra_tokens=tokens,
    )
    data = {
        "recorded": True,
        "sessionId": str(session["sessionId"]),
        "type": args.type,
        "timestampUtc": ev["timestampUtc"],
        "message": ev["message"],
    }
    return emit_success(
        "session event",
        data,
        as_json=_as_json(args),
        text=f"Recorded CMA agent event: {args.type}",
        tokens=tokens,
    )


def _copy_tree_no_symlinks(src: Path, dest: Path) -> None:
    """Recursively copy a directory while refusing any symlink or NTFS reparse point."""
    if is_reparse_or_symlink(src):
        raise SafetyError(
            f"Refusing to copy artifact symlink or reparse point: {src}",
            code="reparse_point_rejected",
        )
    dest.mkdir(parents=True, exist_ok=False)
    for dirpath, dirnames, filenames in os.walk(src, followlinks=False):
        cur_src = Path(dirpath)
        rel_dir = cur_src.relative_to(src)
        cur_dst = dest / rel_dir if str(rel_dir) != "." else dest
        for dname in dirnames:
            d_src = cur_src / dname
            if is_reparse_or_symlink(d_src):
                raise SafetyError(
                    f"Refusing to copy artifact containing symlink or reparse point: {d_src}",
                    code="reparse_point_rejected",
                )
            (cur_dst / dname).mkdir(parents=True, exist_ok=True)
        for fname in filenames:
            f_src = cur_src / fname
            if is_reparse_or_symlink(f_src):
                raise SafetyError(
                    f"Refusing to copy artifact containing symlink or reparse point: {f_src}",
                    code="reparse_point_rejected",
                )
            shutil.copy2(f_src, cur_dst / fname, follow_symlinks=False)


def _cmd_artifact(args: argparse.Namespace) -> int:
    paths = _resolve_from_args(args, ensure_shadow=False)
    _, session = get_active_session(paths)
    src = Path(os.path.abspath(str(Path(args.path).expanduser())))
    assert_no_reparse_components(src)
    if is_reparse_or_symlink(src):
        raise SafetyError(
            f"Refusing to retain artifact symlink or reparse point: {src}",
            code="reparse_point_rejected",
        )
    if not src.exists():
        raise UsageError(f"Artifact source path does not exist: {src}")
    if not args.description.strip():
        raise UsageError("--description must not be blank.")

    stamp = _stamp_utc()
    leaf = _safe_name(src.name, 100)
    suffix = uuid.uuid4().hex[:8]
    dest = Path(str(session["sessionDirectory"])) / "artifacts" / f"{stamp}-{suffix}-{leaf}"
    _assert_shadow_path(paths, dest)
    dest.parent.mkdir(parents=True, exist_ok=True)
    if dest.exists():
        raise SafetyError(f"Artifact destination already exists: {dest}", code="artifact_collision")

    if src.is_dir():
        _assert_no_reparse_in_tree(src)
        _copy_tree_no_symlinks(src, dest)
        files_meta: list[dict[str, Any]] = []
        for src_file in sorted(p for p in src.rglob("*") if p.is_file()):
            rel = src_file.relative_to(src)
            dst_file = dest / rel
            src_hash = _sha256_file(src_file)
            dst_hash = _sha256_file(dst_file)
            if src_hash != dst_hash:
                raise CmaError(f"Artifact SHA-256 verification failed for {rel}", code="sha256_mismatch")
            files_meta.append(
                {
                    "path": rel.as_posix(),
                    "bytes": dst_file.stat().st_size,
                    "sha256": dst_hash,
                }
            )
        artifact_data: dict[str, Any] = {
            "sourcePath": str(src),
            "archivePath": f"artifacts/{dest.name}",
            "directory": True,
            "files": files_meta,
        }
    else:
        src_hash = _sha256_file(src)
        shutil.copy2(src, dest, follow_symlinks=False)
        dst_hash = _sha256_file(dest)
        if src_hash != dst_hash:
            dest.unlink(missing_ok=True)
            raise CmaError(f"Artifact SHA-256 verification failed for {src.name}", code="sha256_mismatch")
        artifact_data = {
            "sourcePath": str(src),
            "archivePath": f"artifacts/{dest.name}",
            "directory": False,
            "bytes": dest.stat().st_size,
            "sha256": dst_hash,
        }

    tokens = discover_bridge_tokens(paths.prism_root)
    write_event(paths, session, "artifact", args.description, artifact_data, extra_tokens=tokens)
    out = {
        "retained": True,
        "sessionId": str(session["sessionId"]),
        "destination": str(dest),
        **artifact_data,
    }
    return emit_success(
        "session artifact",
        out,
        as_json=_as_json(args),
        text=f"Retained artifact: {dest}",
        tokens=tokens,
    )


def _assert_safe_windows_gap_text(name: str, value: str, max_len: int, *, allow_empty: bool = False) -> str:
    cleaned = value.strip()
    if not cleaned:
        if allow_empty:
            return ""
        raise UsageError(f"{name} is required for public Windows-control gap records.")
    if len(cleaned) > max_len:
        raise UsageError(f"{name} exceeds {max_len} characters.")
    if _WINDOWS_GAP_UNSAFE_RE.search(cleaned):
        raise SafetyError(
            f"{name} appears to contain a credential or private machine path. Sanitize it before reporting.",
            code="unsafe_gap_text",
        )
    return cleaned


def _sanitize_public_gap_text(text: str) -> str:
    """Match scripts/limitations/CmaGapPrivacy.Common.ps1 ConvertTo-CmaPublicGapText."""
    if len(text) > 12000:
        raise UsageError("Gap field exceeds its public submission limit (12000 chars).")
    safe = re.sub(r"(?i)[a-z]:[\\/][^\r\n]*", "[local path redacted]", text)
    safe = re.sub(r"(?i)(?:/Users/|/home/|\\\\)[^\s]+", "[local path redacted]", safe)
    safe = re.sub(r"(?i)\b(?:github_pat_[A-Za-z0-9_]+|gh[pousr]_[A-Za-z0-9_]+)\b", "[credential redacted]", safe)
    safe = re.sub(
        r"(?i)(Bearer\s+|(?:token|password|secret|api[_-]?key)\s*[:=]\s*)[^\s,;]+",
        r"\1[credential redacted]",
        safe,
    )
    safe = re.sub(r"(?i)https?://[^\s/@]+:[^\s/@]+@", "https://[credentials-redacted]@", safe)
    safe = re.sub(r"\b[A-Fa-f0-9]{32,}\b", "[identifier redacted]", safe)
    for env_user in (os.environ.get("USERNAME"), os.environ.get("USER")):
        if env_user and len(env_user) >= 3:
            safe = re.sub(rf"(?i)\b{re.escape(env_user)}\b", "[local account redacted]", safe)
    if re.search(r"(?i)\.cma-local-history|bridge-token\.txt|agent-evidence|\.cma-agent-evidence", safe):
        raise SafetyError(
            "Private evidence references cannot be submitted. Summarize the capability gap without evidence contents or links.",
            code="private_evidence_in_public_gap",
        )
    return safe


def _submit_windows_gap(
    paths: CmaPaths,
    gap_id: str,
    *,
    submit: bool,
    user_approved: bool,
    github_repo: str = "HoYin1600p/CodexMinecraftAugment",
    log_path: str = "",
    outbox_root: str = "",
) -> dict[str, Any]:
    """Parity with scripts/limitations/Submit-CmaWindowsControlGap.ps1."""
    if not _GAP_ID_RE.match(gap_id):
        raise UsageError(f"Invalid Windows-control gap ID: {gap_id}")
    jsonl_path = (
        Path(os.path.abspath(str(Path(log_path).expanduser())))
        if log_path.strip()
        else (paths.repo_root / "limitations" / "windows-control-gaps.jsonl")
    )
    assert_no_reparse_components(jsonl_path)
    if not jsonl_path.is_file():
        raise UsageError(f"Windows-control gap log does not exist: {jsonl_path}")

    record: dict[str, Any] | None = None
    for line in jsonl_path.read_text(encoding="utf-8").splitlines():
        if not line.strip():
            continue
        try:
            cand = json.loads(line)
        except json.JSONDecodeError:
            continue
        if isinstance(cand, dict) and str(cand.get("id", "")) == gap_id and str(cand.get("type", "")) == "gap":
            record = cand
    if record is None:
        raise UsageError(f"Windows-control gap was not found: {gap_id}")

    latest_checked = record.get("latestStableChecked")
    if not isinstance(latest_checked, bool):
        raise SafetyError("latestStableChecked must be an explicit boolean.", code="invalid_gap_record")

    sanitized: dict[str, str] = {}
    for field in ("task", "cmaVersion", "skillVersion", "phase", "windowsAction", "outcome", "suggestedCapability"):
        val = record.get(field)
        if not isinstance(val, str):
            raise SafetyError(f"Invalid gap field: {field}", code="invalid_gap_record")
        sanitized[field] = _sanitize_public_gap_text(val)

    raw_routes = record.get("attemptedRoutes")
    if not isinstance(raw_routes, list) or len(raw_routes) > 32:
        raise SafetyError("Invalid or too many attemptedRoutes entries (max 32).", code="invalid_gap_record")
    safe_routes = [_sanitize_public_gap_text(str(r)) for r in raw_routes]

    if outbox_root.strip():
        outbox = Path(os.path.abspath(str(Path(outbox_root).expanduser())))
        assert_no_reparse_components(outbox)
    else:
        outbox = paths.shadow_workspace / "logs" / "gap-outbox"
        _assert_shadow_path(paths, outbox)
    outbox.mkdir(parents=True, exist_ok=True)
    body_path = outbox / f"{gap_id}.md"
    assert_no_reparse_components(body_path)
    if not outbox_root.strip():
        _assert_shadow_path(paths, body_path)

    routes_md = "\n".join(f"- {r}" for r in safe_routes)
    verification = (
        "The reporting agent recorded a latest-stable check."
        if latest_checked
        else "Latest stable was not established. This is a provisional local report, not a confirmed latest-stable limitation."
    )
    body = (
        "## CMA Windows-control gap\n\n"
        f"**Gap ID:** {gap_id}\n"
        f"**CMA version:** `{sanitized['cmaVersion']}`\n"
        f"**Skill version:** `{sanitized['skillVersion']}`\n"
        f"**Phase:** `{sanitized['phase']}`\n\n"
        "### Intended task\n\n"
        f"{sanitized['task']}\n\n"
        "### Structured routes attempted\n\n"
        f"{routes_md}\n\n"
        "### Windows control required\n\n"
        f"{sanitized['windowsAction']}\n\n"
        "### Outcome\n\n"
        f"{sanitized['outcome']}\n\n"
        "### Suggested CMA capability\n\n"
        f"{sanitized['suggestedCapability']}\n\n"
        f"{verification} Review all supplied text for machine paths, credentials, bridge tokens, and private evidence before approving submission.\n"
    )
    atomic_write_text(body_path, body)

    if not submit:
        return {
            "submitted": False,
            "requiresApproval": True,
            "gapId": gap_id,
            "bodyPath": str(body_path),
        }
    if not user_approved:
        raise SafetyError(
            "GitHub submission requires explicit user approval and --user-approved.",
            code="approval_required",
        )
    title = "[CMA gap] " + sanitized["task"][:100]
    try:
        res = subprocess.run(
            ["gh", "issue", "create", "--repo", github_repo, "--title", title, "--body-file", str(body_path)],
            stdin=subprocess.DEVNULL,
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            timeout=60,
            check=False,
        )
    except subprocess.TimeoutExpired as exc:
        raise CmaError("GitHub issue submission timed out.", code="gh_timeout") from exc
    except OSError as exc:
        raise CmaError(f"GitHub CLI (`gh`) invocation failed: {exc}", code="gh_failed") from exc
    if res.returncode != 0:
        raise CmaError(f"GitHub issue submission failed: {(res.stderr or res.stdout).strip()}", code="gh_failed")
    return {
        "submitted": True,
        "gapId": gap_id,
        "url": (res.stdout or "").strip(),
        "bodyPath": str(body_path),
    }


def _execute_gap(
    args: argparse.Namespace,
    *,
    extra_tokens: Sequence[str] | None = None,
) -> tuple[dict[str, Any], str, list[str]]:
    """Core workflow-gap filing logic shared by CLI (`_cmd_gap`) and MCP (`cma_session_gap`)."""
    paths = _resolve_from_args(args, ensure_shadow=True)

    # Standalone submission / draft mode for an existing Windows-control gap ID.
    submit_gap_id = (getattr(args, "submit_gap_id", "") or "").strip()
    if submit_gap_id:
        sub_res = _submit_windows_gap(
            paths,
            submit_gap_id,
            submit=bool(getattr(args, "submit", False)),
            user_approved=bool(getattr(args, "user_approved", False)),
            github_repo=(getattr(args, "github_repo", "") or "HoYin1600p/CodexMinecraftAugment").strip(),
            log_path=getattr(args, "log_path", "") or "",
            outbox_root=getattr(args, "outbox_root", "") or "",
        )
        msg = (
            f"Submitted Windows-control gap {submit_gap_id}: {sub_res.get('url', '')}"
            if sub_res.get("submitted")
            else f"Drafted sanitized Windows-control gap submission: {sub_res['bodyPath']} (requires explicit user approval + --submit --user-approved)"
        )
        return sub_res, msg, []

    _, session = get_active_session(paths)

    related_id = ""
    prior_report: dict[str, Any] | None = None
    if args.repeat_of:
        try:
            related_id = str(uuid.UUID(args.repeat_of.strip()))
        except ValueError as exc:
            raise UsageError(f"--repeat-of must be a valid report UUID: {args.repeat_of}") from exc
        gap_root = workflow_gaps_root(paths)
        matches = list(gap_root.rglob(f"{related_id}.json")) if gap_root.is_dir() else []
        if len(matches) != 1:
            raise UsageError(
                f"Expected one workflow-gap report {related_id} under {gap_root}, found {len(matches)}."
            )
        prior_path = matches[0]
        _assert_shadow_path(paths, prior_path)
        if is_reparse_or_symlink(prior_path):
            raise SafetyError(f"Prior workflow-gap report is a symlink or reparse point: {prior_path}", code="reparse_point_rejected")
        try:
            loaded = json.loads(prior_path.read_text(encoding="utf-8"))
        except (OSError, json.JSONDecodeError) as exc:
            raise SafetyError(f"Prior workflow-gap report is malformed: {prior_path}", code="invalid_gap_report") from exc
        if not isinstance(loaded, dict):
            raise SafetyError(f"Prior workflow-gap report is malformed: {prior_path}", code="invalid_gap_report")
        prior_report = loaded

    task = (args.task or (str(prior_report.get("task", "")) if prior_report else "")).strip()
    phase = (args.phase or (str(prior_report.get("phase", "")) if prior_report else "")).strip()
    expected = (args.expected or (str(prior_report.get("expected", "")) if prior_report else "")).strip()
    actual = (args.actual or "").strip()
    cma_version = (
        args.cma_version
        or (str(prior_report.get("cmaVersion", "")) if prior_report else "")
        or __version__
    ).strip()
    update_status = (
        args.update_status
        or (f"Repeat of {related_id}" if related_id else "")
        or "not-checked"
    ).strip()
    category = (args.category or (str(prior_report.get("category", "capability")) if prior_report else "capability")).strip()

    for field_name, val in (
        ("--task", task),
        ("--phase", phase),
        ("--expected", expected),
        ("--actual", actual),
        ("--cma-version", cma_version),
        ("--update-status", update_status),
    ):
        if not val:
            raise UsageError(f"Required workflow-gap field {field_name} must not be blank.")
    if phase not in GAP_PHASES:
        raise UsageError(f"Invalid --phase '{phase}'. Allowed: {', '.join(GAP_PHASES)}")
    if category not in GAP_CATEGORIES:
        raise UsageError(f"Invalid --category '{category}'. Allowed: {', '.join(GAP_CATEGORIES)}")

    attempted_from_json = _parse_json_string_array(getattr(args, "attempted_json", "") or "", "--attempted-json")
    attempted_routes = [r.strip() for r in [*(args.attempted or []), *attempted_from_json] if r and r.strip()]
    if not attempted_routes and prior_report and isinstance(prior_report.get("attemptedRoutes"), list):
        attempted_routes = [str(r).strip() for r in prior_report["attemptedRoutes"] if str(r).strip()]
    if not attempted_routes:
        raise UsageError("At least one attempted structured route is required (--attempted or --attempted-json).")

    suggested_list = [s.strip() for s in (args.suggested or []) if s and s.strip()]
    suggested_str = "; ".join(suggested_list) if suggested_list else (
        str(prior_report.get("suggestedCapability", "")) if prior_report else ""
    )
    workaround = (args.workaround or (str(prior_report.get("workaround", "")) if prior_report else "")).strip()

    explicit_wc = (getattr(args, "windows_control", "") or "").strip()
    wants_public_windows_gap = bool(args.windows and args.windows_action and args.windows_action.strip())
    if explicit_wc:
        if explicit_wc not in WINDOWS_CONTROL_VALUES:
            raise UsageError(f"Invalid --windows-control '{explicit_wc}'. Allowed: {', '.join(WINDOWS_CONTROL_VALUES)}")
        if wants_public_windows_gap and explicit_wc == "not-used":
            raise UsageError("--windows with --windows-action conflicts with --windows-control not-used.")
        win_ctrl_status = explicit_wc
    elif wants_public_windows_gap:
        win_ctrl_status = "used"
    elif args.windows:
        win_ctrl_status = "required"
    elif prior_report and str(prior_report.get("windowsControl", "")) in WINDOWS_CONTROL_VALUES:
        win_ctrl_status = str(prior_report["windowsControl"])
    else:
        win_ctrl_status = "not-used"

    manifest_skill_version = ""
    manifest_path = paths.repo_root / "updates" / "manifest.json"
    if manifest_path.is_file():
        try:
            manifest_data = json.loads(manifest_path.read_text(encoding="utf-8"))
            manifest_skill_version = str(manifest_data.get("skill", {}).get("version", ""))
        except (OSError, json.JSONDecodeError):
            pass

    # Validate ALL public --windows fields BEFORE writing the private gap file!
    win_record: dict[str, Any] | None = None
    win_gap_id: str | None = None
    if wants_public_windows_gap:
        if phase not in WINDOWS_GAP_PHASES:
            raise UsageError(f"--windows gap phase must be one of: {', '.join(WINDOWS_GAP_PHASES)}")
        latest_stable_checked = bool(getattr(args, "latest_stable_checked", False))
        if not latest_stable_checked:
            raise UsageError(
                "--windows with --windows-action requires --latest-stable-checked after verifying the latest stable CMA package."
            )
        safe_task = _assert_safe_windows_gap_text("Task", task, 500)
        safe_cma_ver = _assert_safe_windows_gap_text("CmaVersion", cma_version, 200)
        safe_skill_ver = _assert_safe_windows_gap_text("SkillVersion", manifest_skill_version or "unknown", 200)
        safe_win_action = _assert_safe_windows_gap_text("WindowsAction", args.windows_action, 1000)
        safe_outcome = _assert_safe_windows_gap_text("Outcome", args.outcome or actual, 1000)
        safe_session = _assert_safe_windows_gap_text("EvidenceSession", str(session["sessionId"]), 300)
        safe_routes = [_assert_safe_windows_gap_text("AttemptedRoutes entry", r, 500) for r in attempted_routes]
        safe_suggested = _assert_safe_windows_gap_text("SuggestedCapability", suggested_str, 1000, allow_empty=True)
        win_gap_id = str(uuid.uuid4())
        win_record = {
            "schemaVersion": 1,
            "id": win_gap_id,
            "type": "gap",
            "timestamp": _iso_utc(),
            "status": "unreviewed",
            "task": safe_task,
            "phase": phase,
            "cmaVersion": safe_cma_ver,
            "skillVersion": safe_skill_ver,
            "attemptedRoutes": safe_routes,
            "windowsAction": safe_win_action,
            "outcome": safe_outcome,
            "evidenceSession": safe_session,
            "suggestedCapability": safe_suggested,
            "latestStableChecked": latest_stable_checked,
            "sourceIssue": "",
            "relatedId": related_id,
        }
    elif getattr(args, "submit", False) or getattr(args, "draft_submission", False):
        raise UsageError("--submit / --draft-submission requires either --submit-gap-id <id> or --windows with --windows-action.")

    report_id = str(uuid.uuid4())
    record = {
        "schemaVersion": 1,
        "id": report_id,
        "type": "workflow_gap",
        "timestamp": _iso_utc(),
        "status": "unreviewed",
        "private": True,
        "evidenceSession": str(session["sessionId"]),
        "agent": str(session["agent"]),
        "task": task,
        "phase": phase,
        "category": category,
        "expected": expected,
        "actual": actual,
        "attemptedRoutes": attempted_routes,
        "cmaVersion": cma_version,
        "repositorySkillVersion": manifest_skill_version,
        "updateStatus": update_status,
        "windowsControl": win_ctrl_status,
        "workaround": workaround,
        "suggestedCapability": suggested_str,
        "relatedReportId": related_id,
        "evidenceReferences": [r.strip() for r in (args.evidence or []) if r and r.strip()],
        "upstreamClassification": "not-established",
    }

    encoded = json.dumps(record, indent=2, ensure_ascii=False) + "\n"
    if len(encoded) > 60000 or len(encoded.encode("utf-8")) > 120000:
        raise UsageError("Keep the gap report compact; reference private evidence files instead of embedding logs.")
    tokens = list(discover_bridge_tokens(paths.prism_root))
    if extra_tokens:
        for tok in extra_tokens:
            if isinstance(tok, str) and tok and tok not in tokens:
                tokens.append(tok)
    win_encoded = json.dumps(win_record, ensure_ascii=False) if win_record is not None else ""
    if (
        _CREDENTIAL_RE.search(encoded)
        or any(tok and len(tok) >= 8 and tok in encoded for tok in tokens)
        or (win_encoded and any(tok and len(tok) >= 8 and tok in win_encoded for tok in tokens))
    ):
        raise SafetyError(
            "Do not include credentials, even in a private report. Reference the evidence session instead.",
            code="credential_in_gap",
        )

    gap_dir = _session_workflow_gap_dir(paths, str(session["sessionId"]))
    gap_dir.mkdir(parents=True, exist_ok=True)
    gap_path = gap_dir / f"{report_id}.json"
    _assert_shadow_path(paths, gap_path)
    create_exclusive_text(gap_path, encoded)

    verified = [r for r in _load_verified_session_gaps(paths, str(session["sessionId"])) if r["id"] == report_id]
    if len(verified) != 1:
        raise CmaError("Private workflow-gap report read-back verification failed.", code="gap_verify_failed")

    write_event(
        paths,
        session,
        "finding",
        "Filed private CMA workflow gap",
        {
            "reportId": report_id,
            "reportPath": str(gap_path),
            "category": category,
            "updateStatus": update_status,
        },
        extra_tokens=tokens,
    )

    win_gap_appended = False
    win_gap_path: Path | None = None
    submission: dict[str, Any] | None = None
    if win_record is not None and win_gap_id is not None:
        log_override = (getattr(args, "log_path", "") or "").strip()
        win_gap_path = (
            Path(os.path.abspath(str(Path(log_override).expanduser())))
            if log_override
            else (paths.repo_root / "limitations" / "windows-control-gaps.jsonl")
        )
        append_jsonl_locked(win_gap_path, win_record)
        win_gap_appended = True
        if getattr(args, "submit", False) or getattr(args, "draft_submission", False):
            submission = _submit_windows_gap(
                paths,
                win_gap_id,
                submit=bool(getattr(args, "submit", False)),
                user_approved=bool(getattr(args, "user_approved", False)),
                github_repo=(getattr(args, "github_repo", "") or "HoYin1600p/CodexMinecraftAugment").strip(),
                log_path=str(win_gap_path),
                outbox_root=getattr(args, "outbox_root", "") or "",
            )

    result = {
        "filed": True,
        "id": report_id,
        "path": str(gap_path),
        "private": True,
        "windowsControl": win_ctrl_status,
        "upstreamClassification": "not-established",
        "windowsGapAppended": win_gap_appended,
        "windowsGapPath": str(win_gap_path) if win_gap_path else None,
        "windowsGapId": win_gap_id,
        "submission": submission,
    }
    text = f"Filed private CMA workflow gap: {report_id}\nPath: {gap_path}"
    if win_gap_appended:
        text += f"\nAppended sanitized Windows-control gap: {win_gap_path}"
    if submission is not None:
        if submission.get("submitted"):
            text += f"\nSubmitted GitHub issue: {submission.get('url', '')}"
        else:
            text += f"\nDrafted submission body: {submission.get('bodyPath', '')}"
    return result, text, tokens


def _cmd_gap(args: argparse.Namespace) -> int:
    result, text, tokens = _execute_gap(args)
    return emit_success("session gap", result, as_json=_as_json(args), text=text, tokens=tokens)


def _table_cell(value: str) -> str:
    return re.sub(r"\r?\n", " ", value).replace("|", r"\|").strip()


def _cmd_fingerprint(args: argparse.Namespace) -> int:
    paths = _resolve_from_args(args, ensure_shadow=False)
    purpose = args.purpose.strip()
    if not purpose:
        raise UsageError("--purpose must not be blank.")
    agent_label = (args.agent or "HoY").strip()
    if _PUBLIC_AGENT_FORBIDDEN_RE.search(agent_label):
        raise SafetyError(
            "Public fingerprints require a human contributor label; keep tool attribution in private evidence.",
            code="invalid_public_agent",
        )
    commit = (args.commit or "This commit").strip()

    evidence_session = (args.evidence_session or "").strip()
    if not evidence_session:
        _, session = get_active_session(paths)
        evidence_session = str(session["sessionId"])

    primary = paths.repo_root / "history" / "CHANGE_FINGERPRINTS.md"
    fallback = paths.repo_root / "docs" / "agent" / "CHANGE_FINGERPRINTS.md"
    fp_path = primary if primary.is_file() else fallback
    if not fp_path.is_file():
        raise UsageError(f"Change fingerprint file not found at {primary} or {fallback}")

    raw = fp_path.read_text(encoding="utf-8")
    eol = "\r\n" if "\r\n" in raw else "\n"
    header = (
        f"| UTC time | Agent | Purpose/change | Evidence session | Commit |{eol}"
        f"| --- | --- | --- | --- | --- |{eol}"
    )
    count = raw.count(header)
    if count != 1:
        raise CmaError(f"Expected exactly one fingerprint table header in {fp_path}, found {count}.", code="malformed_table")

    ts = _utc_now().strftime("%Y-%m-%dT%H:%M:%SZ")
    row = (
        f"| {ts} | {_table_cell(agent_label)} | {_table_cell(purpose)} | "
        f"`Private verification retained externally` | {_table_cell(commit)} |"
    )
    updated = raw.replace(header, header + row + eol, 1)
    atomic_write_text(fp_path, updated)

    data = {
        "path": str(fp_path),
        "row": row,
        "evidenceSession": evidence_session,
        "timestampUtc": ts,
    }
    return emit_success("session fingerprint", data, as_json=_as_json(args), text=f"Prepended fingerprint row in {fp_path}")


def _cmd_sync_audit(args: argparse.Namespace) -> int:
    paths = _resolve_from_args(args, ensure_shadow=True)
    result = sync_audit_history(paths, game_root=args.game_root, runtime_root=args.runtime_root)
    text = f"Synchronized {result['synchronized']} audit file(s) into {result['historyRoot']}"
    return emit_success("session sync-audit", result, as_json=_as_json(args), text=text)


def _cmd_check_private(args: argparse.Namespace) -> int:
    paths = _resolve_from_args(args, ensure_shadow=False)
    rc, out, err = _run_git(paths.repo_root, ["ls-files", "--cached", "--", *PRIVATE_PATHS])
    if rc != 0:
        raise CmaError(f"Cannot verify tracked private paths: {err.strip()}", code="git_failed")
    tracked = [line.strip() for line in out.splitlines() if line.strip()]
    if tracked:
        raise SafetyError(
            "Private CMA history/support material is staged or tracked. Publication is blocked.",
            code="private_paths_tracked",
            details={"tracked": tracked},
        )

    history_hits: list[str] = []
    if args.include_history:
        rc2, out2, err2 = _run_git(paths.repo_root, ["rev-list", "--all", "--", *PRIVATE_PATHS])
        if rc2 != 0:
            raise CmaError(f"Cannot verify reachable private-history paths: {err2.strip()}", code="git_failed")
        history_hits = [line.strip() for line in out2.splitlines() if line.strip()]
        if history_hits:
            raise SafetyError(
                "Private CMA paths exist in reachable Git history. Publication is blocked; do not rewrite history without approval.",
                code="private_paths_in_history",
                details={"reachableCount": len(history_hits), "sample": history_hits[:20]},
            )

    data = {
        "privatePathsSafe": True,
        "historyChecked": bool(args.include_history),
        "violations": [],
    }
    text = f"Private path check passed (historyChecked={bool(args.include_history)})."
    return emit_success("session check-private", data, as_json=_as_json(args), text=text)


def _sha256_zip_member(zf: zipfile.ZipFile, member_name: str) -> str:
    h = hashlib.sha256()
    with zf.open(member_name, "r") as stream:
        while True:
            chunk = stream.read(65536)
            if not chunk:
                break
            h.update(chunk)
    return h.hexdigest()


def _cmd_finish(args: argparse.Namespace) -> int:
    paths = _resolve_from_args(args, ensure_shadow=True)
    summary = args.summary.strip()
    if not summary:
        raise UsageError("--summary must not be blank.")

    target_session_id = (getattr(args, "session_id", "") or "").strip()
    stale_close = bool(target_session_id)
    stale_meta: dict[str, Any] | None = None
    git_repo = paths.repo_root

    if stale_close:
        if not getattr(args, "owner_approved_stale_close", False):
            raise SafetyError(
                "Closing another session requires --owner-approved-stale-close after the owner has approved it.",
                code="stale_close_not_approved",
            )
        stale_idle_minutes = int(getattr(args, "stale_idle_minutes", 120))
        if stale_idle_minutes < 1 or stale_idle_minutes > 100000:
            raise UsageError("--stale-idle-minutes must be between 1 and 100000.")
        stale_matches = [
            s for s in get_stale_sessions(paths, idle_minutes=stale_idle_minutes)
            if s["sessionId"] == target_session_id
        ]
        if len(stale_matches) != 1:
            raise SafetyError(
                f"Session {target_session_id} is not an active stale session of another context "
                f"(idle >= {stale_idle_minutes} min, no live command).",
                code="not_stale_session",
            )
        ptr = Path(str(stale_matches[0]["pointerPath"]))
        session = _read_session_pointer(paths, ptr)
        meta_path = Path(str(session["sessionDirectory"])) / "metadata.json"
        _assert_shadow_path(paths, meta_path)
        try:
            metadata = json.loads(meta_path.read_text(encoding="utf-8"))
        except (OSError, json.JSONDecodeError) as exc:
            raise SafetyError("Stale session metadata is missing or malformed; refusing to close it.", code="invalid_metadata") from exc
        binding = metadata.get("sessionContext") if isinstance(metadata, dict) else None
        bound_key = binding.get("key") if isinstance(binding, dict) else None
        if str(metadata.get("sessionId", "")) != target_session_id or str(bound_key or "") != str(session.get("contextKey", "")):
            raise SafetyError(
                "Stale session metadata does not match its pointer; refusing to close it.",
                code="metadata_mismatch",
            )
        meta_repo = metadata.get("repository")
        if isinstance(meta_repo, str) and meta_repo.strip() and Path(meta_repo).is_dir():
            git_repo = Path(meta_repo)
        ctx = get_session_context(paths.repo_root)
        stale_meta = {
            "ownerApproved": True,
            "closedByAgentContext": ctx["kind"],
            "idleHours": stale_matches[0]["idleHours"],
        }
    else:
        ptr, session = get_active_session(paths)

    session_id = str(session["sessionId"])
    session_dir = Path(str(session["sessionDirectory"]))
    _assert_no_reparse_in_tree(session_dir)

    # 1. Enforce client disposition before closing
    clients = _assert_client_disposition(paths, session, args.client_disposition, args.client_note or "")

    # 2. Enforce gap-review consistency
    reports = _load_verified_session_gaps(paths, session_id)
    if args.gap_review == "reported" and not reports:
        raise SafetyError(
            "No verified private workflow reports exist for this evidence session. Run `cma session gap` first.",
            code="gap_review_mismatch",
        )
    if args.gap_review == "no_gaps" and reports:
        raise SafetyError(
            "This evidence session contains verified workflow-gap reports; finish with `--gap-review reported`.",
            code="gap_review_mismatch",
        )

    tokens = discover_bridge_tokens(paths.prism_root)
    write_event(
        paths,
        session,
        "finding",
        "Completed mandatory CMA workflow-gap review",
        {"review": args.gap_review, "reportIds": [r["id"] for r in reports]},
        extra_tokens=tokens,
    )
    write_event(
        paths,
        session,
        "finding",
        "Completed mandatory Minecraft client disposition check",
        clients,
        extra_tokens=tokens,
    )

    # Lightweight final audit sync (non-fatal if no legacy runtime exists, NEVER swallow SafetyError!)
    try:
        sync_audit_history(paths)
    except SafetyError:
        raise
    except Exception:
        pass

    # 3. Reconcile interrupted commands and record session.end
    ended = _utc_now()
    reconciled = reconcile_interrupted_commands(paths, session)
    if reconciled["interrupted"]:
        sys.stderr.write(
            f"Recorded {len(reconciled['interrupted'])} interrupted command(s) whose wrapper ended without command.end.\n"
        )
    end_data: dict[str, Any] = {
        "outcome": args.outcome,
        "interruptedCommands": reconciled["interrupted"],
        "runningCommandsAtClose": reconciled["running"],
    }
    if stale_meta is not None:
        end_data["staleClose"] = stale_meta
    write_event(
        paths,
        session,
        "session.end",
        summary,
        end_data,
        extra_tokens=tokens,
    )

    # 4. Capture git-end.txt
    git_end = _git_snapshot(
        git_repo,
        [
            ["status", "--short", "--branch"],
            ["log", "-5", "--oneline", "--decorate"],
            ["diff", "--stat", "HEAD"],
            ["diff", "--check"],
        ],
    )
    atomic_write_text(session_dir / "git-end.txt", git_end)

    # 5. Generate summary.md and timeline.md
    events = read_session_events(session)
    cmd_dir = session_dir / "commands"
    art_dir = session_dir / "artifacts"
    cmd_count = sum(1 for p in cmd_dir.iterdir() if p.is_file()) if cmd_dir.is_dir() else 0
    art_count = sum(1 for p in art_dir.rglob("*") if p.is_file()) if art_dir.is_dir() else 0

    summary_lines = [
        "# CMA Agent Evidence Session",
        "",
        f"- Session: {session_id}",
        f"- Agent: {session['agent']}",
        f"- Purpose: {session['purpose']}",
        f"- Started UTC: {session['startedAtUtc']}",
        f"- Ended UTC: {_iso_utc(ended)}",
        f"- Outcome: {args.outcome}",
        f"- Gap review: {args.gap_review}",
        f"- Client disposition: {args.client_disposition}",
        f"- Commands retained: {cmd_count}",
        f"- Events retained: {len(events)}",
        f"- Artifact files retained: {art_count}",
        f"- Interrupted commands reconciled: {len(reconciled['interrupted'])}",
        f"- Commands still running at close: {len(reconciled['running'])}",
    ]
    if stale_close:
        summary_lines.append("- Closed as an owner-approved stale session by another context")
    summary_lines.extend(["", "## Summary", "", redact_text(summary, extra_tokens=tokens), ""])
    atomic_write_text(session_dir / "summary.md", "\n".join(summary_lines))

    timeline_lines = ["# CMA Agent Session Timeline", ""]
    for ev in events:
        line = f"- [{ev.get('timestampUtc', '')}] {ev.get('type', '')}: {ev.get('message', '')}"
        ev_data = ev.get("data")
        if isinstance(ev_data, dict) and ev_data.get("transcript"):
            line += f" (transcript: {ev_data['transcript']})"
        timeline_lines.append(line)
    atomic_write_text(session_dir / "timeline.md", "\n".join(timeline_lines) + "\n")

    # 6. Build manifest.json (SHA-256 per file excluding manifest.json and events.jsonl.lock)
    manifest_path = session_dir / "manifest.json"
    events_lock_path = session_dir / "events.jsonl.lock"
    all_files = sorted(
        (p for p in session_dir.rglob("*") if p.is_file() and p != manifest_path and p != events_lock_path),
        key=lambda p: p.relative_to(session_dir).as_posix(),
    )
    manifest_entries: list[dict[str, Any]] = []
    expected_hashes: dict[str, str] = {}
    for file_path in all_files:
        rel_posix = file_path.relative_to(session_dir).as_posix()
        digest = _sha256_file(file_path)
        expected_hashes[rel_posix] = digest
        manifest_entries.append(
            {
                "path": rel_posix,
                "bytes": file_path.stat().st_size,
                "sha256": digest,
            }
        )
    manifest = {
        "schemaVersion": 1,
        "sessionId": session_id,
        "generatedAtUtc": _iso_utc(),
        "files": manifest_entries,
    }
    atomic_write_text(manifest_path, json.dumps(manifest, indent=2, ensure_ascii=False) + "\n")
    expected_hashes["manifest.json"] = _sha256_file(manifest_path)

    # 7. Create verified ZIP archive exclusively ("x" mode prevents TOCTOU race)
    arch_root = archives_root(paths)
    date_dir = arch_root / ended.strftime("%Y-%m-%d")
    _assert_shadow_path(paths, date_dir)
    date_dir.mkdir(parents=True, exist_ok=True)

    files_to_zip = sorted(
        (p for p in session_dir.rglob("*") if p.is_file() and p != events_lock_path),
        key=lambda p: p.relative_to(session_dir).as_posix(),
    )
    archive_path: Path | None = None
    zf_handle: zipfile.ZipFile | None = None
    for attempt in range(0, 1000):
        candidate = date_dir / (f"{session_id}.zip" if attempt == 0 else f"{session_id}.retry-{attempt}.zip")
        _assert_shadow_path(paths, candidate)
        try:
            zf_handle = zipfile.ZipFile(candidate, "x", compression=zipfile.ZIP_DEFLATED)
            archive_path = candidate
            break
        except FileExistsError:
            continue
    if zf_handle is None or archive_path is None:
        raise CmaError("Could not allocate a unique archive ZIP path after 1000 attempts.", code="archive_path_exhausted")

    with zf_handle as zf:
        for file_path in files_to_zip:
            zf.write(file_path, arcname=file_path.relative_to(session_dir).as_posix())

    # 8. Strictly verify ZIP integrity and streamed SHA-256 of every archived entry BEFORE releasing pointer!
    with zipfile.ZipFile(archive_path, "r") as zf:
        bad_member = zf.testzip()
        if bad_member is not None:
            raise CmaError(f"Archive CRC verification failed on member: {bad_member}", code="archive_corrupt")
        names = set(zf.namelist())
        if len(names) < 5:
            raise CmaError(f"Archive verification failed; too few entries: {len(names)}", code="archive_incomplete")
        required = {"summary.md", "timeline.md", "manifest.json", "metadata.json", "events.jsonl"}
        missing = required - names
        if missing:
            raise CmaError(f"Archive missing required files: {sorted(missing)}", code="archive_incomplete")
        for rel_name, expected_sha in expected_hashes.items():
            if rel_name not in names:
                raise CmaError(f"Archive missing expected file: {rel_name}", code="archive_incomplete")
            actual_sha = _sha256_zip_member(zf, rel_name)
            if actual_sha != expected_sha:
                raise CmaError(f"Archive SHA-256 mismatch for {rel_name}", code="archive_corrupt")
        entry_count = len(names)

    archive_sha = _sha256_file(archive_path)
    index_record = {
        "schemaVersion": 1,
        "archivedAtUtc": _iso_utc(ended),
        "sessionId": session_id,
        "agent": str(session["agent"]),
        "purpose": str(session["purpose"]),
        "outcome": args.outcome,
        "archive": archive_path.relative_to(arch_root).as_posix(),
        "bytes": archive_path.stat().st_size,
        "sha256": archive_sha,
        "entries": entry_count,
    }
    append_jsonl_locked(arch_root / "index.jsonl", index_record)

    # 9. Release active pointer ONLY after ZIP verification and index append succeeded!
    if str(_read_session_pointer(paths, ptr).get("sessionId")) != session_id:
        raise SafetyError(
            f"Evidence pointer changed during close; leaving it and {session_dir} intact.",
            code="pointer_changed",
        )
    ptr.unlink()

    data = {
        "archived": True,
        "sessionId": session_id,
        "staleClose": stale_close,
        "outcome": args.outcome,
        "gapReview": args.gap_review,
        "clientDisposition": args.client_disposition,
        "archivePath": str(archive_path),
        "originalDirectory": str(session_dir),
        "sha256": archive_sha,
        "entries": entry_count,
    }
    text = (
        f"Archived CMA agent evidence: {archive_path}\n"
        f"Original evidence retained: {session_dir}\n"
        f"SHA256: {archive_sha}\n"
        f"Entries: {entry_count}"
    )
    return emit_success("session finish", data, as_json=_as_json(args), text=text, tokens=tokens)


def _add_json_flag(parser: argparse.ArgumentParser) -> None:
    parser.add_argument("--json", action="store_true", default=argparse.SUPPRESS, help="Emit structured JSON envelope.")


def register_session(subparsers: argparse._SubParsersAction[argparse.ArgumentParser]) -> None:
    """Register `cma session <op>` subcommands."""
    sp = subparsers.add_parser(
        "session",
        help="Context-isolated evidence sessions, logged commands, gaps, fingerprints, and privacy checks.",
        description="Manage CMA agent evidence sessions strictly inside the external shadow workspace.",
    )
    sub = sp.add_subparsers(dest="session_op", metavar="<op>")
    sub.required = True

    # start
    p_start = sub.add_parser("start", help="Start or reuse a same-agent evidence session for this context.")
    p_start.add_argument("--agent", required=True, help="Agent name (e.g. 'Codex', 'Claude Code').")
    p_start.add_argument("--purpose", required=True, help="Specific task purpose for this session.")
    p_start.add_argument("--skip-update-check", action="store_true", help="Record explicit user skip of update check.")
    p_start.add_argument("--no-reuse", action="store_true", help="Fail instead of reusing an existing same-agent session.")
    _add_json_flag(p_start)
    p_start.set_defaults(handler=_cmd_start, command_label="session start")

    # status
    p_status = sub.add_parser("status", help="Show active session counts, open commands, and shadow paths.")
    _add_json_flag(p_status)
    p_status.set_defaults(handler=_cmd_status, command_label="session status")

    # workspace-path (for shims and tools)
    p_ws = sub.add_parser("workspace-path", help="Print the verified external shadow workspace path.")
    p_ws.add_argument("--ensure", action="store_true", help="Create shadow workspace directories if missing.")
    _add_json_flag(p_ws)
    p_ws.set_defaults(handler=_cmd_workspace_path, command_label="session workspace-path")

    # id (convenience equivalent of `cma session-id`)
    p_id = sub.add_parser("id", help="Print the active evidence session ID (exits non-zero when none).")
    _add_json_flag(p_id)
    p_id.set_defaults(handler=_cmd_session_id, command_label="session id")

    # run
    p_run = sub.add_parser(
        "run",
        help="Run a logged subprocess (`cma session run -- <cmd...>`, `--command <str>`, or `--file <script.ps1>`).",
    )
    p_run.add_argument("--command", default=None, help="Shell command string (defaults to pwsh/powershell on Windows).")
    p_run.add_argument("--file", default=None, help="Script file (e.g. .ps1) to execute, hash, copy, and log.")
    p_run.add_argument(
        "--argument-list-json",
        default="",
        help="JSON array of string arguments for --file (e.g. '[\"-Instance\",\"MyPack\"]').",
    )
    p_run.add_argument(
        "--shell",
        default="auto",
        choices=("auto", "pwsh", "powershell", "cmd", "sh"),
        help="Shell interpreter for --command or --file (default: auto).",
    )
    p_run.add_argument("--cwd", default=None, help="Working directory (defaults to CMA repo root).")
    _add_json_flag(p_run)
    p_run.add_argument("cmd", nargs=argparse.REMAINDER, help="Command and arguments (or script args for --file) after `--`.")
    p_run.set_defaults(handler=_cmd_run, command_label="session run")

    # event
    p_ev = sub.add_parser("event", help="Record a structured event in the active session.")
    p_ev.add_argument("--type", required=True, choices=EVENT_TYPES, help="Event category.")
    p_ev.add_argument("--message", required=True, help="Concise event message.")
    p_ev.add_argument("--reference", default="", help="Optional file/URL/command reference.")
    p_ev.add_argument("--details", default="", help="Optional extra details.")
    _add_json_flag(p_ev)
    p_ev.set_defaults(handler=_cmd_event, command_label="session event")

    # artifact
    p_art = sub.add_parser("artifact", help="Copy a file or directory into session artifacts with SHA-256 verification.")
    p_art.add_argument("--path", required=True, help="Source file or directory to retain.")
    p_art.add_argument("--description", required=True, help="Description of the retained artifact.")
    _add_json_flag(p_art)
    p_art.set_defaults(handler=_cmd_artifact, command_label="session artifact")

    # gap
    p_gap = sub.add_parser("gap", help="File a private workflow-gap report, optional sanitized Windows gap, or submit draft.")
    p_gap.add_argument("--task", default="", help="Task being performed (optional if --repeat-of resolves prior).")
    p_gap.add_argument("--phase", default="", choices=("", *GAP_PHASES), help="Workflow phase.")
    p_gap.add_argument("--expected", default="", help="Expected CMA behavior.")
    p_gap.add_argument("--actual", default="", help="Actual observed failure/limitation.")
    p_gap.add_argument("--cma-version", default="", help="CMA version tested.")
    p_gap.add_argument("--update-status", default="", help="Package update check status.")
    p_gap.add_argument("--category", default="", choices=("", *GAP_CATEGORIES), help="Gap category (default: capability).")
    p_gap.add_argument("--attempted", action="append", default=[], help="Attempted structured CMA route (repeatable, required).")
    p_gap.add_argument("--attempted-json", default="", help="JSON array of attempted structured CMA routes.")
    p_gap.add_argument("--windows", action="store_true", help="Mark Windows control used/required.")
    p_gap.add_argument(
        "--windows-control",
        default="",
        choices=("", *WINDOWS_CONTROL_VALUES),
        help="Explicit windowsControl value (not-used, required, used, failed).",
    )
    p_gap.add_argument("--windows-action", default="", help="Sanitized Windows action (triggers public JSONL append with --windows).")
    p_gap.add_argument(
        "--latest-stable-checked",
        action="store_true",
        help="Confirm the latest stable CMA package was checked (required with --windows + --windows-action).",
    )
    p_gap.add_argument("--outcome", default="", help="Sanitized outcome for public Windows-control gap record.")
    p_gap.add_argument("--workaround", default="", help="Workaround applied, if any.")
    p_gap.add_argument("--suggested", nargs="+", default=[], help="Suggested CMA capability improvement(s).")
    p_gap.add_argument("--repeat-of", default="", help="Prior workflow-gap report UUID (must exist under shadow workflow-gaps).")
    p_gap.add_argument("--evidence", action="append", default=[], help="Evidence reference (repeatable).")
    p_gap.add_argument("--submit-gap-id", default="", help="Existing Windows-control gap ID to draft/submit (Submit-CmaWindowsControlGap parity).")
    p_gap.add_argument("--draft-submission", action="store_true", help="Write sanitized Markdown submission draft to shadow gap-outbox.")
    p_gap.add_argument("--submit", action="store_true", help="Submit sanitized Windows-control gap to GitHub via `gh` (requires --user-approved).")
    p_gap.add_argument("--user-approved", action="store_true", help="Confirm explicit user approval for GitHub issue submission.")
    p_gap.add_argument("--github-repo", default="HoYin1600p/CodexMinecraftAugment", help="Target GitHub repository for --submit.")
    p_gap.add_argument("--outbox-root", default="", help="Override sanitized gap-outbox directory.")
    p_gap.add_argument("--log-path", default="", help="Override windows-control-gaps.jsonl path.")
    _add_json_flag(p_gap)
    p_gap.set_defaults(handler=_cmd_gap, command_label="session gap")

    # fingerprint
    p_fp = sub.add_parser("fingerprint", help="Prepend a newest-first change row to CHANGE_FINGERPRINTS.md.")
    p_fp.add_argument("--purpose", required=True, help="Summary of the change/purpose.")
    p_fp.add_argument("--commit", default="This commit", help="Commit SHA or label (default: 'This commit').")
    p_fp.add_argument("--agent", default="HoY", help="Human contributor label (default: 'HoY').")
    p_fp.add_argument("--evidence-session", default="", help="Explicit evidence session ID (defaults to active).")
    _add_json_flag(p_fp)
    p_fp.set_defaults(handler=_cmd_fingerprint, command_label="session fingerprint")

    # sync-audit
    p_sync = sub.add_parser("sync-audit", help="Copy legacy external audit.jsonl files into shadow client-runtime.")
    p_sync.add_argument("--game-root", default=None, help="Sync only this Minecraft game root.")
    p_sync.add_argument("--runtime-root", default=None, help="Override legacy source runtime root.")
    _add_json_flag(p_sync)
    p_sync.set_defaults(handler=_cmd_sync_audit, command_label="session sync-audit")

    # check-private
    p_priv = sub.add_parser("check-private", help="Fail (exit 2) if prohibited private paths are tracked or in history.")
    p_priv.add_argument("--include-history", action="store_true", help="Also scan reachable Git history.")
    _add_json_flag(p_priv)
    p_priv.set_defaults(handler=_cmd_check_private, command_label="session check-private")

    # finish
    p_fin = sub.add_parser("finish", help="Verify gap review + client disposition, archive verified ZIP, and close session.")
    p_fin.add_argument("--outcome", required=True, choices=OUTCOMES, help="Final task outcome.")
    p_fin.add_argument("--summary", required=True, help="Concise final summary.")
    p_fin.add_argument("--gap-review", required=True, choices=GAP_REVIEWS, help="Confirm whether workflow gaps were filed.")
    p_fin.add_argument("--client-disposition", required=True, choices=CLIENT_DISPOSITIONS, help="State of any Minecraft client touched.")
    p_fin.add_argument("--client-note", default="", help="Required for lingering-after-shutdown (PID) or kept-open-*.")
    p_fin.add_argument("--session-id", default="", help="Target another context's stale session ID (requires --owner-approved-stale-close).")
    p_fin.add_argument("--owner-approved-stale-close", action="store_true", help="Confirm owner approval to close another context's stale session.")
    p_fin.add_argument("--stale-idle-minutes", type=int, default=120, help="Minimum idle minutes required for stale session close (default: 120).")
    _add_json_flag(p_fin)
    p_fin.set_defaults(handler=_cmd_finish, command_label="session finish")
