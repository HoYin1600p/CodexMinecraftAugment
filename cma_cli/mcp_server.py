"""Zero-dependency Python 3.10+ MCP (Model Context Protocol) stdio server for CMA (`cma mcp`)."""

from __future__ import annotations

import argparse
import base64
import hashlib
import io
import json
import math
import os
import re
import shlex
import sys
import threading
import time
import urllib.parse
import uuid
from collections import deque
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, BinaryIO, Callable, Iterable, TextIO

from . import __version__
from .actions import (
    DEFAULT_OFFLINE_EDITION,
    _infer_edition_for_instance,
    load_offline_catalog,
    load_protocol_manifest,
    lookup_offline_schema,
)
from .bridge import (
    BridgeClient,
    BridgeConnection,
    _resolve_lease_input,
    _save_private_lease,
    extract_observation_image_sha,
    resolve_bridge,
    validate_observation_correlation,
)
from .config import (
    assert_no_reparse_components,
    assert_path_within,
    ensure_shadow_workspace_for_write,
    is_windows,
    read_bridge_toml,
    resolve_paths,
    resolve_prism_root,
    resolve_shadow_root,
    validate_export_relative_path,
)
from .contract import BridgeError, CmaError, EXIT_OK, SafetyError, UsageError, emit_success
from .guides import TOPIC_ORDER, get_guide, list_guides, search_guides
from .instance import (
    _ready_instance,
    launch_instance,
    list_instances,
    quit_instance,
    resolve_instance,
)
from .process import parse_utc_timestamp
from .redact import redact_obj, redact_text
from .session import (
    EVENT_TYPES,
    GAP_CATEGORIES,
    GAP_PHASES,
    WINDOWS_CONTROL_VALUES,
    _execute_gap,
    active_pointer_file,
    discover_bridge_tokens,
    evidence_root,
    get_active_session,
    get_session_context,
    get_stale_sessions,
    read_session_events,
    write_event,
)

SUPPORTED_PROTOCOL_VERSIONS = ("2025-03-26", "2024-11-05")
DEFAULT_PROTOCOL_VERSION = "2025-03-26"
DEFAULT_MAX_IMAGE_BYTES = 4 * 1024 * 1024  # 4 MiB inline MCP ImageContent cap
DEFAULT_MCP_MAX_DOWNLOAD_BYTES = 32 * 1024 * 1024  # 32 MiB bounded MCP stream/download cap
DEFAULT_MAX_FRAME_BYTES = 2 * 1024 * 1024  # 2 MiB JSON-RPC stdio line cap
MAX_INLINE_TEXT_BYTES = 256 * 1024  # 256 KiB inline text artifact cap
_MAX_OBSERVE_FRAME_RETRIES = 3
_MAX_STDIO_WORKERS = 8
_MAX_RESET_WORKERS = 2
_MAX_OUTSTANDING_REQUESTS = 32
_MAX_PRIORITY_OUTSTANDING = 4
_MAX_BATCH_SIZE = 64
_MAX_BATCH_RESPONSE_BYTES = 16 * 1024 * 1024  # 16 MiB per-batch aggregate JSON-RPC response budget
_MAX_TOTAL_BATCH_RESPONSE_BYTES = 32 * 1024 * 1024  # 32 MiB server-wide retained batch response budget
_SHUTDOWN_GRACE_SECONDS = 5.0
_NON_BLANK_PATTERN = r"[\s\S]*\S[\s\S]*"
_POWERSHELL_SINGLE_QUOTES = ("'", "\u2018", "\u2019", "\u201a", "\u201b")

_MUTATING_BRIDGE_TOOLS = frozenset(
    {
        "cma_call",
        "cma_plan_run",
        "cma_plan_commands",
        "cma_auth_arm",
        "cma_lease",
        "cma_observe",
        "cma_export",
        "cma_set_default_instance",
        "cma_instance_launch",
        "cma_instance_ready",
        "cma_instance_quit",
    }
)


class _WorkHandle:
    """Cancellable task handle executed on `_BoundedDaemonPool`."""

    def __init__(self, fn: Callable[[], Any], on_done: Callable[[_WorkHandle], None]) -> None:
        self._fn: Callable[[], Any] | None = fn
        self._on_done: Callable[[_WorkHandle], None] | None = on_done
        self._state: str = "queued"  # queued | running | done | cancelled
        self._done_event = threading.Event()
        self._result: Any = None
        self._exc: BaseException | None = None
        self._cb_lock = threading.Lock()
        self._cb_fired = False

    def cancelled(self) -> bool:
        return self._state == "cancelled"

    def done(self) -> bool:
        return self._done_event.is_set()

    def result(self) -> Any:
        if self._exc is not None:
            raise self._exc
        return self._result

    def _fire_done(self) -> None:
        with self._cb_lock:
            if self._cb_fired:
                return
            self._cb_fired = True
            cb = self._on_done
            self._on_done = None
        if cb is not None:
            cb(self)


class _BoundedDaemonPool:
    """Fixed-size daemon-thread worker pool with a hard physical (queued + running) occupancy cap.

    - Uses `daemon=True` threads so Python exits immediately after `serve_stdio` EOF grace expires.
    - Cancelling a queued handle removes it immediately from the queue, drops references, and frees physical capacity.
    - Running handles retain their physical occupancy slot until execution finishes.
    """

    def __init__(self, *, max_workers: int, max_outstanding: int, thread_name_prefix: str) -> None:
        self._max_workers = max(1, int(max_workers))
        self._max_outstanding = max(1, int(max_outstanding))
        self._cond = threading.Condition(threading.Lock())
        self._queue: deque[_WorkHandle] = deque()
        self._running: set[_WorkHandle] = set()
        self._shutdown = False
        self._workers: list[threading.Thread] = []
        for idx in range(self._max_workers):
            t = threading.Thread(
                target=self._worker_loop,
                name=f"{thread_name_prefix}-{idx}",
                daemon=True,
            )
            t.start()
            self._workers.append(t)

    def physical_occupancy(self) -> int:
        with self._cond:
            return len(self._queue) + len(self._running)

    def queued_count(self) -> int:
        with self._cond:
            return len(self._queue)

    def submit(self, fn: Callable[[], Any], on_done: Callable[[_WorkHandle], None]) -> _WorkHandle | None:
        handle = _WorkHandle(fn, on_done)
        with self._cond:
            if self._shutdown or (len(self._queue) + len(self._running)) >= self._max_outstanding:
                return None
            self._queue.append(handle)
            self._cond.notify()
        return handle

    def cancel(self, handle: _WorkHandle | None) -> bool:
        if handle is None:
            return False
        removed = False
        with self._cond:
            if handle._state == "queued":
                try:
                    self._queue.remove(handle)
                except ValueError:
                    return False
                handle._state = "cancelled"
                handle._fn = None
                handle._done_event.set()
                removed = True
        if removed:
            try:
                handle._fire_done()
            except KeyboardInterrupt:
                raise
            except BaseException:
                pass
        return removed

    def _worker_loop(self) -> None:
        while True:
            with self._cond:
                while not self._queue and not self._shutdown:
                    self._cond.wait()
                if not self._queue and self._shutdown:
                    return
                handle = self._queue.popleft()
                handle._state = "running"
                fn = handle._fn
                handle._fn = None
                self._running.add(handle)

            fatal_exc: BaseException | None = None
            try:
                if fn is not None:
                    handle._result = fn()
            except KeyboardInterrupt as exc:
                handle._exc = exc
                fatal_exc = exc
            except BaseException as exc:
                handle._exc = exc
            finally:
                with self._cond:
                    self._running.discard(handle)
                    handle._state = "done"
                    handle._done_event.set()
                try:
                    handle._fire_done()
                except (KeyboardInterrupt, SystemExit):
                    raise
                except BaseException:
                    pass
            if fatal_exc is not None:
                raise fatal_exc

    def shutdown(self, *, wait_timeout: float) -> None:
        drained: list[_WorkHandle] = []
        running_snap: list[_WorkHandle] = []
        with self._cond:
            self._shutdown = True
            while self._queue:
                h = self._queue.popleft()
                h._state = "cancelled"
                h._fn = None
                h._done_event.set()
                drained.append(h)
            running_snap = list(self._running)
            self._cond.notify_all()
        for h in drained:
            try:
                h._fire_done()
            except (KeyboardInterrupt, SystemExit):
                raise
            except BaseException:
                pass
        deadline = time.monotonic() + max(0.0, float(wait_timeout))
        for h in running_snap:
            rem = deadline - time.monotonic()
            if rem <= 0:
                break
            h._done_event.wait(timeout=rem)


@dataclass
class _InflightEntry:
    cancel_event: threading.Event
    abort_event: threading.Event
    handle: _WorkHandle | None = None
    priority: bool = False
    is_mutation: bool = False
    admitted_reset_seq: int = 0
    target_key: str | None = None
    target_keys: set[str] = field(default_factory=set)
    started: bool = False
    reset_superseded: bool = False
    reset_aborted: bool = False
    allocated_reset_seq: int | None = None


def _reject_non_json_constant(token: str) -> Any:
    raise ValueError(f"Non-standard JSON numeric constant is not allowed: {token}")


def _parse_strict_json_float(token: str) -> float:
    val = float(token)
    if not math.isfinite(val):
        raise ValueError(f"JSON numeric value overflows finite float range: {token}")
    return val


def _assert_finite_numbers(value: Any, path: str = "arguments") -> None:
    """Recursively reject non-finite floats (NaN/Infinity/-Infinity) even inside untyped objects/arrays."""
    stack: list[tuple[Any, str]] = [(value, path)]
    while stack:
        cur, cur_path = stack.pop()
        if isinstance(cur, float):
            if not math.isfinite(cur):
                raise UsageError(f"{cur_path} must be a finite number.", code="invalid_arguments")
        elif isinstance(cur, dict):
            for k, v in cur.items():
                if isinstance(v, (float, dict, list, tuple)):
                    stack.append((v, f"{cur_path}.{k}"))
        elif isinstance(cur, (list, tuple)):
            for idx, item in enumerate(cur):
                if isinstance(item, (float, dict, list, tuple)):
                    stack.append((item, f"{cur_path}[{idx}]"))

_IMAGE_MIME_TYPES = frozenset({"image/png", "image/jpeg", "image/jpg", "image/webp", "image/gif"})
_TEXT_MIME_PREFIXES = ("text/", "application/json", "application/xml", "application/javascript")

_JSONRPC_PARSE_ERROR = -32700
_JSONRPC_INVALID_REQUEST = -32600
_JSONRPC_METHOD_NOT_FOUND = -32601
_JSONRPC_INVALID_PARAMS = -32602
_JSONRPC_INTERNAL_ERROR = -32603

_ALLOWED_EVENT_TYPES = frozenset(EVENT_TYPES)
_RESERVED_LIFECYCLE_ACTIONS = frozenset({"client.quit"})
_LIFECYCLE_TOOL_NAMES = frozenset({"cma_instance_launch", "cma_instance_ready", "cma_instance_quit"})
_STRICT_MCP_LEASE_HANDLE_RE = re.compile(r"^lease-[0-9a-f]{16}$")
_HEX64_RE = re.compile(r"^[0-9a-fA-F]{64}$")
_CTRL_CHARS_RE = re.compile(r"[\x00-\x1f\x7f]")


def _is_valid_jsonrpc_id(value: Any) -> bool:
    """MCP request IDs MUST be non-null string or integer (explicitly rejecting bool/float/compound)."""
    if isinstance(value, bool):
        return False
    return isinstance(value, (str, int))


def _validate_against_schema(value: Any, schema: dict[str, Any], path: str = "arguments") -> None:
    """Strict pre-dispatch JSON Schema validator (enforces types, bounds, enums, and additionalProperties)."""
    expected_type = schema.get("type")
    if expected_type is not None:
        allowed_types = [expected_type] if isinstance(expected_type, str) else list(expected_type)
        matched = False
        for t in allowed_types:
            if t == "null" and value is None:
                matched = True
            elif t == "boolean" and isinstance(value, bool):
                matched = True
            elif t == "integer" and isinstance(value, int) and not isinstance(value, bool):
                matched = True
            elif t == "number" and isinstance(value, (int, float)) and not isinstance(value, bool):
                if not math.isfinite(float(value)):
                    raise UsageError(f"{path} must be a finite number.", code="invalid_arguments")
                matched = True
            elif t == "string" and isinstance(value, str):
                matched = True
            elif t == "array" and isinstance(value, list):
                matched = True
            elif t == "object" and isinstance(value, dict):
                matched = True
        if not matched:
            want = " or ".join(allowed_types)
            raise UsageError(
                f"{path} must be of type {want} (got {type(value).__name__}).",
                code="invalid_arguments",
            )

    if value is None:
        return

    if "enum" in schema and value not in schema["enum"]:
        raise UsageError(
            f"{path} must be one of {schema['enum']!r}.",
            code="invalid_arguments",
        )

    if isinstance(value, str):
        if "minLength" in schema and len(value) < int(schema["minLength"]):
            raise UsageError(f"{path} must have length >= {schema['minLength']}.", code="invalid_arguments")
        if "maxLength" in schema and len(value) > int(schema["maxLength"]):
            raise UsageError(f"{path} must have length <= {schema['maxLength']}.", code="invalid_arguments")
        if "pattern" in schema and not re.fullmatch(str(schema["pattern"]), value):
            raise UsageError(f"{path} does not match required format.", code="invalid_arguments")

    if isinstance(value, (int, float)) and not isinstance(value, bool):
        if "minimum" in schema and value < schema["minimum"]:
            raise UsageError(f"{path} must be >= {schema['minimum']}.", code="invalid_arguments")
        if "exclusiveMinimum" in schema and value <= schema["exclusiveMinimum"]:
            raise UsageError(f"{path} must be > {schema['exclusiveMinimum']}.", code="invalid_arguments")
        if "maximum" in schema and value > schema["maximum"]:
            raise UsageError(f"{path} must be <= {schema['maximum']}.", code="invalid_arguments")

    if isinstance(value, list):
        if "minItems" in schema and len(value) < int(schema["minItems"]):
            raise UsageError(f"{path} must contain at least {schema['minItems']} item(s).", code="invalid_arguments")
        item_schema = schema.get("items")
        if isinstance(item_schema, dict):
            for idx, item in enumerate(value):
                _validate_against_schema(item, item_schema, f"{path}[{idx}]")

    if isinstance(value, dict):
        props = schema.get("properties")
        req = schema.get("required") or []
        for req_key in req:
            if req_key not in value:
                raise UsageError(f"Missing required argument '{req_key}'.", code="invalid_arguments")
        if schema.get("additionalProperties") is False and isinstance(props, dict):
            unknown = sorted(k for k in value.keys() if k not in props)
            if unknown:
                raise UsageError(
                    f"Unknown argument(s) for {path}: {', '.join(unknown)}.",
                    code="invalid_arguments",
                )
        if isinstance(props, dict):
            for k, v in value.items():
                if k in props and isinstance(props[k], dict):
                    _validate_against_schema(v, props[k], f"{path}.{k}")


def _assert_action_allowed_on_generic_surface(action_name: str) -> None:
    low = (action_name or "").strip().lower()
    if low in _RESERVED_LIFECYCLE_ACTIONS:
        raise SafetyError(
            f"Action '{action_name}' is reserved for the gated `cma_instance_quit` tool "
            "(requires `cma mcp --allow-lifecycle` and explicit `confirm: true`) and cannot be dispatched via generic action/plan tools.",
            code="lifecycle_action_blocked",
        )


def _assert_plan_actions_allowed(plan_obj: dict[str, Any]) -> None:
    """Recursively inspect plan `steps` and `cleanup` (and nested step arrays) to block reserved lifecycle actions."""
    stack: list[Any] = [plan_obj]
    while stack:
        cur = stack.pop()
        if isinstance(cur, dict):
            act = cur.get("action")
            if isinstance(act, str) and act.strip():
                _assert_action_allowed_on_generic_surface(act)
            for key in ("steps", "cleanup", "onFailure", "then", "else"):
                child = cur.get(key)
                if isinstance(child, (list, dict)):
                    stack.append(child)
        elif isinstance(cur, list):
            for item in cur:
                if isinstance(item, (list, dict)):
                    stack.append(item)


def _toml_basic_string(value: str) -> str:
    """Encode a Python str as a valid TOML 1.0 basic string (using \\UXXXXXXXX for non-BMP chars)."""
    out: list[str] = ['"']
    for ch in value:
        code = ord(ch)
        if ch == "\\":
            out.append("\\\\")
        elif ch == '"':
            out.append('\\"')
        elif ch == "\b":
            out.append("\\b")
        elif ch == "\t":
            out.append("\\t")
        elif ch == "\n":
            out.append("\\n")
        elif ch == "\f":
            out.append("\\f")
        elif ch == "\r":
            out.append("\\r")
        elif code < 0x20 or code == 0x7F:
            out.append(f"\\u{code:04x}")
        elif code > 0xFFFF:
            out.append(f"\\U{code:08X}")
        else:
            out.append(ch)
    out.append('"')
    return "".join(out)


def _toml_string_array(values: list[str]) -> str:
    return "[" + ", ".join(_toml_basic_string(v) for v in values) + "]"


def _quote_shell_arg(arg: str, *, windows: bool) -> str:
    """Quote a literal CLI argument safely without letting the target shell expand variables or operators."""
    if not windows:
        return shlex.quote(arg)
    # PowerShell single-quoted string treats $ ` % & | ; < > ^ ! " literally;
    # ALL five PowerShell single-quote delimiters (' U+2018 U+2019 U+201A U+201B) must be doubled.
    if arg == "":
        return "''"
    if re.fullmatch(r"[A-Za-z0-9._:\\/-]+", arg):
        return arg
    escaped = arg
    for q in _POWERSHELL_SINGLE_QUOTES:
        if q in escaped:
            escaped = escaped.replace(q, q + q)
    return "'" + escaped + "'"


def _input_schema(
    properties: dict[str, Any],
    *,
    required: list[str] | None = None,
) -> dict[str, Any]:
    schema: dict[str, Any] = {
        "type": "object",
        "properties": properties,
        "additionalProperties": False,
    }
    if required:
        schema["required"] = list(required)
    return schema


def _tool_def(
    name: str,
    *,
    description: str,
    annotations: dict[str, bool],
    input_schema: dict[str, Any],
) -> dict[str, Any]:
    return {
        "name": name,
        "description": description,
        "annotations": dict(annotations),
        "inputSchema": input_schema,
    }


def _target_props(*, include_session_guard: bool = False) -> dict[str, Any]:
    props: dict[str, Any] = {
        "instance": {
            "type": "string",
            "minLength": 1,
            "pattern": _NON_BLANK_PATTERN,
            "description": "Optional Prism instance folder ID or exact display name (defaults to session default or unambiguous sole running bridge).",
        },
    }
    if include_session_guard:
        props["expected_pid"] = {
            "type": "integer",
            "minimum": 1,
            "description": "Optional fail-closed guard: refuse dispatch if active bridge PID differs.",
        }
        props["expected_start_time"] = {
            "type": "string",
            "minLength": 1,
            "pattern": _NON_BLANK_PATTERN,
            "description": "Optional fail-closed guard: refuse dispatch if active bridge start time (ISO-8601 UTC) differs.",
        }
    return props


def _extract_observation_image_sha(obs: dict[str, Any]) -> str | None:
    """Delegate to shared observation metadata digest extractor (checks all digest fields for conflicts)."""
    return extract_observation_image_sha(obs)


def _read_bounded_frame(stream: BinaryIO, max_frame_bytes: int) -> tuple[str, bytes]:
    """Read one LF-delimited raw byte frame from `stream`, draining oversized lines without buffering."""
    buf = bytearray()
    oversized = False
    while True:
        chunk = stream.readline(min(65536, max_frame_bytes + 1))
        if not chunk:
            if not buf and not oversized:
                return "eof", b""
            return ("too_large", b"") if oversized else ("ok", bytes(buf))
        ends_line = chunk.endswith(b"\n")
        if not oversized:
            if len(buf) + len(chunk) > max_frame_bytes:
                oversized = True
                buf.clear()
            else:
                buf.extend(chunk)
        if ends_line:
            return ("too_large", b"") if oversized else ("ok", bytes(buf))


def _read_bounded_text_frame(stream: TextIO, max_frame_bytes: int) -> tuple[str, str]:
    """Read one LF-delimited text frame from `stream`, enforcing `max_frame_bytes` in UTF-8 even when ending in LF."""
    parts: list[str] = []
    total_bytes = 0
    oversized = False
    while True:
        chunk = stream.readline(min(65536, max_frame_bytes + 1))
        if not chunk:
            if not parts and not oversized:
                return "eof", ""
            return ("too_large", "") if oversized else ("ok", "".join(parts))
        ends_line = chunk.endswith("\n")
        if not oversized:
            total_bytes += len(chunk.encode("utf-8"))
            if total_bytes > max_frame_bytes:
                oversized = True
                parts.clear()
            else:
                parts.append(chunk)
        if ends_line:
            return ("too_large", "") if oversized else ("ok", "".join(parts))


class CmaMcpServer:
    """Stateless-by-default Tier-1 MCP stdio server wrapping hardened `cma_cli` primitives."""

    def __init__(
        self,
        *,
        repo: str | Path | None = None,
        prism: str | Path | None = None,
        shadow: str | Path | None = None,
        default_instance: str | None = None,
        allow_lifecycle: bool = False,
        max_image_bytes: int = DEFAULT_MAX_IMAGE_BYTES,
        max_download_bytes: int = DEFAULT_MCP_MAX_DOWNLOAD_BYTES,
        max_frame_bytes: int = DEFAULT_MAX_FRAME_BYTES,
        max_outstanding_requests: int = _MAX_OUTSTANDING_REQUESTS,
        max_batch_size: int = _MAX_BATCH_SIZE,
        max_batch_response_bytes: int = _MAX_BATCH_RESPONSE_BYTES,
        max_total_batch_response_bytes: int = _MAX_TOTAL_BATCH_RESPONSE_BYTES,
        shutdown_timeout: float = _SHUTDOWN_GRACE_SECONDS,
        export_root: str | Path | None = None,
    ) -> None:
        self.repo = str(repo) if repo is not None else None
        self.prism = str(prism) if prism is not None else None
        self.shadow = str(shadow) if shadow is not None else None
        self.default_instance: str | None = (default_instance or "").strip() or None
        self.allow_lifecycle = bool(allow_lifecycle)
        self.max_image_bytes = max(1024, int(max_image_bytes))
        self.max_download_bytes = max(self.max_image_bytes, int(max_download_bytes))
        self.max_frame_bytes = max(1024, int(max_frame_bytes))
        self.max_outstanding_requests = max(1, int(max_outstanding_requests))
        self.max_batch_size = max(1, int(max_batch_size))
        self.max_batch_response_bytes = max(256, int(max_batch_response_bytes))
        self.max_total_batch_response_bytes = max(256, int(max_total_batch_response_bytes))
        self._shutdown_timeout = max(0.05, float(shutdown_timeout))
        self.export_root: Path | None = (
            Path(os.path.abspath(str(Path(export_root).expanduser()))) if export_root is not None else None
        )
        if self.export_root is not None:
            assert_no_reparse_components(self.export_root)

        self._lifecycle_state: str = "uninitialized"
        self.protocol_version = DEFAULT_PROTOCOL_VERSION

        self._tls = threading.local()
        self._write_lock = threading.Lock()
        self._inflight_lock = threading.Lock()
        self._reset_lock = threading.Lock()
        self._batch_budget_lock = threading.Lock()
        self._retained_batch_bytes: int = 0
        self._export_root_lock = threading.RLock()
        self._active_ids: set[str | int] = set()
        self._inflight: dict[str | int, _InflightEntry] = {}
        self._reset_seq: int = 0
        self._target_reset_seq: dict[str, int] = {}
        self._last_work_pool: _BoundedDaemonPool | None = None

        self._tool_defs, self._tool_handlers, self._tool_schemas = self._build_tools()

    @property
    def initialized(self) -> bool:
        return self._lifecycle_state == "ready"

    # --- Thread-local call context (redaction + cancellation + per-target reset barrier) ---

    def _begin_call_context(
        self,
        cancel_event: threading.Event | None = None,
        *,
        abort_event: threading.Event | None = None,
        admitted_reset_seq: int | None = None,
        target_key: str | None = None,
        allocated_reset_seq: int | None = None,
        inflight_entry: _InflightEntry | None = None,
    ) -> None:
        self._tls.sensitive_tokens = []
        self._tls.cancel_event = cancel_event
        self._tls.abort_event = abort_event if abort_event is not None else cancel_event
        self._tls.admitted_reset_seq = admitted_reset_seq
        self._tls.target_key = target_key
        self._tls.target_keys = {target_key.strip().lower()} if isinstance(target_key, str) and target_key.strip() else set()
        self._tls.allocated_reset_seq = allocated_reset_seq
        self._tls.inflight_entry = inflight_entry

    def _end_call_context(self) -> None:
        self._tls.sensitive_tokens = []
        self._tls.cancel_event = None
        self._tls.abort_event = None
        self._tls.admitted_reset_seq = None
        self._tls.target_key = None
        self._tls.target_keys = set()
        self._tls.allocated_reset_seq = None
        self._tls.inflight_entry = None

    def _record_sensitive(self, *tokens: str | None) -> None:
        bucket = getattr(self._tls, "sensitive_tokens", None)
        if not isinstance(bucket, list):
            bucket = []
            self._tls.sensitive_tokens = bucket
        for tok in tokens:
            if isinstance(tok, str) and tok:
                bucket.append(tok)

    def _current_cancel_event(self) -> threading.Event | None:
        ev = getattr(self._tls, "abort_event", None)
        if isinstance(ev, threading.Event):
            return ev
        ev2 = getattr(self._tls, "cancel_event", None)
        return ev2 if isinstance(ev2, threading.Event) else None

    def _is_reset_superseded_current(self) -> bool:
        ent = getattr(self._tls, "inflight_entry", None)
        if not isinstance(ent, _InflightEntry):
            return False
        with self._inflight_lock:
            return ent.reset_superseded

    def _is_reset_aborted_current(self) -> bool:
        ent = getattr(self._tls, "inflight_entry", None)
        if not isinstance(ent, _InflightEntry):
            return False
        with self._inflight_lock:
            return ent.reset_aborted or ent.started

    def _make_reset_error(self, operation: str, *, aborted: bool) -> BridgeError:
        if aborted:
            return BridgeError(
                f"MCP {operation} was aborted by a subsequent cma_reset on the same target.",
                status_code=None,
                code="reset_aborted",
                details={"sideEffectsPossible": True},
            )
        return BridgeError(
            f"MCP {operation} was invalidated by a subsequent cma_reset on the same target.",
            status_code=None,
            code="reset_superseded",
            details={"sideEffectsPossible": False},
        )

    def _record_entry_target_keys(self, keys: Iterable[str | None]) -> list[str]:
        norm = [k.strip().lower() for k in keys if isinstance(k, str) and k.strip()]
        concrete = [k for k in norm if k != "__implicit__"]
        ent = getattr(self._tls, "inflight_entry", None)
        if isinstance(ent, _InflightEntry):
            with self._inflight_lock:
                if concrete:
                    ent.target_keys = set(concrete)
                    ent.target_key = concrete[0]
                elif norm:
                    ent.target_keys.update(norm)
                return list(ent.target_keys)
        ctx_keys = getattr(self._tls, "target_keys", None)
        if isinstance(ctx_keys, set):
            if concrete:
                ctx_keys.clear()
                ctx_keys.update(concrete)
                self._tls.target_key = concrete[0]
            elif norm:
                ctx_keys.update(norm)
            return list(ctx_keys)
        return concrete if concrete else norm

    def _check_reset_barrier(self, target_keys: Iterable[str | None], operation: str = "request") -> None:
        ent = getattr(self._tls, "inflight_entry", None)
        if isinstance(ent, _InflightEntry):
            with self._inflight_lock:
                if ent.reset_superseded:
                    aborted = ent.reset_aborted or ent.started
                    raise self._make_reset_error(operation, aborted=aborted)
        admitted_seq = getattr(self._tls, "admitted_reset_seq", None)
        if admitted_seq is None:
            return
        keys = [k.strip().lower() for k in target_keys if isinstance(k, str) and k.strip()]
        if not keys:
            return
        tripped = False
        with self._reset_lock:
            for k in keys:
                if k == "__implicit__":
                    continue
                if self._target_reset_seq.get(k, 0) > admitted_seq:
                    tripped = True
                    break
            if not tripped and self._target_reset_seq.get("__implicit__", 0) > admitted_seq:
                tripped = True
        if tripped:
            aborted = False
            if isinstance(ent, _InflightEntry):
                with self._inflight_lock:
                    ent.reset_superseded = True
                    aborted = ent.reset_aborted or ent.started
                    ent.reset_aborted = aborted
                    ent.abort_event.set()
            raise self._make_reset_error(operation, aborted=aborted)

    def _check_cancelled(self, operation: str = "request", *, target_keys: Iterable[str | None] = ()) -> None:
        all_keys: list[str | None] = list(target_keys)
        ent = getattr(self._tls, "inflight_entry", None)
        if isinstance(ent, _InflightEntry):
            with self._inflight_lock:
                all_keys.extend(ent.target_keys)
        else:
            ctx_key = getattr(self._tls, "target_key", None)
            if ctx_key:
                all_keys.append(ctx_key)
            ctx_keys = getattr(self._tls, "target_keys", None)
            if isinstance(ctx_keys, set):
                all_keys.extend(ctx_keys)
        self._check_reset_barrier(all_keys, operation=operation)
        ev = self._current_cancel_event()
        if ev is not None and ev.is_set():
            if self._is_reset_superseded_current():
                raise self._make_reset_error(operation, aborted=self._is_reset_aborted_current())
            raise BridgeError(
                f"MCP {operation} was cancelled before execution.",
                status_code=None,
                code="cancelled",
                details={"cancelledBeforeSubmit": True},
            )

    def _is_mutating_tool_call(self, msg: Any) -> bool:
        if not isinstance(msg, dict) or msg.get("method") != "tools/call":
            return False
        params = msg.get("params")
        if not isinstance(params, dict):
            return False
        name = params.get("name")
        if not isinstance(name, str):
            return False
        tool_name = name.strip()
        if tool_name == "cma_plan_cancel":
            return False
        if tool_name not in _MUTATING_BRIDGE_TOOLS:
            return False
        args = params.get("arguments")
        if not isinstance(args, dict):
            return True
        if tool_name == "cma_auth_arm" and args.get("action") == "disarm":
            return False
        if tool_name == "cma_lease" and args.get("operation") in {"status", "release"}:
            return False
        if tool_name == "cma_observe" and not bool(args.get("capture", False)):
            return False
        return True

    def _extract_request_target_key(self, args: dict[str, Any] | None) -> str:
        if isinstance(args, dict):
            raw = args.get("instance")
            if isinstance(raw, str) and raw.strip():
                return raw.strip().lower()
        if self.default_instance:
            return self.default_instance.strip().lower()
        return "__implicit__"

    def _apply_reset_barrier(
        self,
        target_keys: Iterable[str | None],
        *,
        reset_seq: int | None = None,
        work_pool: _BoundedDaemonPool | None = None,
    ) -> int:
        norm_keys = {k.strip().lower() for k in target_keys if isinstance(k, str) and k.strip()}
        if not norm_keys:
            norm_keys = {"__implicit__"}
        with self._reset_lock:
            if reset_seq is None:
                self._reset_seq += 1
                seq = self._reset_seq
            else:
                seq = int(reset_seq)
            for k in norm_keys:
                if seq > self._target_reset_seq.get(k, 0):
                    self._target_reset_seq[k] = seq

        # Supersede/abort any older queued or running mutating entries targeting any matching canonical key.
        # Unresolved "__implicit__" entries are left to resolve concrete keys and re-check `_target_reset_seq`
        # before dispatching any bridge/instance side effects, so resets on B never cancel queued implicit A.
        to_cancel: list[_WorkHandle] = []
        # Defensive wildcard fallback if a barrier call ever lacks concrete keys.
        implicit_reset = "__implicit__" in norm_keys
        with self._inflight_lock:
            for ent in self._inflight.values():
                if ent.priority or not ent.is_mutation:
                    continue
                if ent.admitted_reset_seq >= seq:
                    continue
                ent_keys = ent.target_keys
                if not ent_keys and ent.target_key:
                    ent_keys = {ent.target_key}
                if (ent_keys & norm_keys) or implicit_reset:
                    ent.reset_superseded = True
                    if ent.started:
                        ent.reset_aborted = True
                    ent.abort_event.set()
                    if ent.handle is not None:
                        to_cancel.append(ent.handle)
        pool = work_pool if work_pool is not None else self._last_work_pool
        if pool is not None:
            for h in to_cancel:
                pool.cancel(h)
        return seq

    def _validate_optional_expected_start_time(self, args: dict[str, Any]) -> str | None:
        if "expected_start_time" not in args:
            return None
        raw = args.get("expected_start_time")
        if not isinstance(raw, str) or not raw.strip():
            raise UsageError(
                "expected_start_time must be a non-empty ISO-8601 UTC timestamp.",
                code="invalid_arguments",
            )
        cleaned = raw.strip()
        if parse_utc_timestamp(cleaned) is None:
            raise UsageError(
                "expected_start_time must be a valid ISO-8601 UTC timestamp.",
                code="invalid_arguments",
            )
        return cleaned

    def _extract_optional_lease_handle(self, args: dict[str, Any]) -> str | None:
        if "lease_handle" not in args:
            return None
        raw = args.get("lease_handle")
        if not isinstance(raw, str) or not raw.strip():
            raise UsageError("lease_handle must not be blank.", code="invalid_arguments")
        cleaned = raw.strip()
        if not _STRICT_MCP_LEASE_HANDLE_RE.fullmatch(cleaned):
            self._record_sensitive(cleaned)
            raise UsageError(
                "Invalid lease_handle format; expected private handle returned by `cma_lease(operation='claim')`.",
                code="invalid_lease_handle",
            )
        return cleaned

    # --- Resolution helpers ---

    def _resolve_prism_and_shadow(self, *, ensure_shadow: bool = False) -> tuple[Path, Path]:
        with self._export_root_lock:
            prism_root = resolve_prism_root(self.prism)
            try:
                paths = resolve_paths(
                    repo=self.repo,
                    prism=prism_root,
                    shadow=self.shadow,
                    ensure_shadow=ensure_shadow,
                )
                return prism_root, paths.shadow_workspace
            except SafetyError:
                raise
            except CmaError as exc:
                if self.repo is None and exc.error_code == "repo_not_found":
                    # Repository-less mode: mirror _resolve_cli_roots without creating a cwd-named workspace.
                    shadow_ws = resolve_shadow_root(self.shadow) / "CodexMinecraftAugment"
                    assert_no_reparse_components(shadow_ws)
                    if ensure_shadow:
                        ensure_shadow_workspace_for_write(shadow_ws, repo_root=None)
                    return prism_root, shadow_ws
                raise

    def _resolve_export_root(self, *, ensure: bool = False) -> Path:
        if self.export_root is not None:
            assert_no_reparse_components(self.export_root)
            return self.export_root
        with self._export_root_lock:
            _, shadow_ws = self._resolve_prism_and_shadow(ensure_shadow=ensure)
            if ensure and not shadow_ws.exists():
                raise SafetyError(
                    f"Shadow workspace does not exist at {shadow_ws} in repository-less mode; "
                    "pass --export-root, pass --repo, or initialize the shadow workspace from a CMA checkout "
                    "before exporting.",
                    code="shadow_uninitialized",
                )
            root = shadow_ws / "mcp-exports"
            assert_no_reparse_components(root)
            return root

    def _resolve_export_destination(self, relative_path: str, *, ensure_root: bool = False) -> tuple[Path, Path]:
        rel = validate_export_relative_path(relative_path)
        root = self._resolve_export_root(ensure=ensure_root)
        dest = assert_path_within(root, root / rel, strict=True)
        assert_no_reparse_components(dest)
        return root, dest

    def _resolve_target_instance(
        self,
        args: dict[str, Any],
        *,
        allow_env_fallback: bool = True,
        prism_root: Path | None = None,
        shadow_ws: Path | None = None,
    ) -> str | None:
        if "instance" in args:
            raw = args.get("instance")
            if not isinstance(raw, str) or not raw.strip():
                raise UsageError("instance must not be blank.", code="invalid_arguments")
            return raw.strip()
        if self.default_instance:
            return self.default_instance
        # Unambiguous sole running bridge discovery.
        if prism_root is None or shadow_ws is None:
            prism_root, shadow_ws = self._resolve_prism_and_shadow()
        records = list_instances(prism_root, shadow_ws)
        running_bridges = [
            rec
            for rec in records
            if rec.get("running")
            and (
                (isinstance(rec.get("bridge"), dict) and rec["bridge"].get("enabled"))
                or (isinstance(rec.get("cmaRuntime"), dict) and rec["cmaRuntime"].get("bridge"))
            )
        ]
        if len(running_bridges) == 1:
            return str(running_bridges[0]["instanceId"])
        if len(running_bridges) > 1:
            ids = ", ".join(str(r["instanceId"]) for r in running_bridges)
            raise UsageError(
                f"Multiple running CMA bridges found ({ids}); pass `instance` or call `cma_set_default_instance`.",
                code="ambiguous_instance",
            )
        if allow_env_fallback and (os.environ.get("CMA_BASE_URL") or "").strip() and (os.environ.get("CMA_TOKEN_FILE") or "").strip():
            return None
        raise UsageError(
            "No running CMA bridge found and no `instance` or default instance was specified.",
            code="instance_required",
        )

    def _resolve_bridge_client(self, args: dict[str, Any]) -> tuple[BridgeClient, BridgeConnection]:
        expected_start = self._validate_optional_expected_start_time(args)
        expected_pid = args.get("expected_pid")
        if "instance" in args:
            raw_inst = args.get("instance")
            if not isinstance(raw_inst, str) or not raw_inst.strip():
                raise UsageError("instance must not be blank.", code="invalid_arguments")
        prism_root, shadow_ws = self._resolve_prism_and_shadow()
        inst_ref = self._resolve_target_instance(
            args,
            allow_env_fallback=True,
            prism_root=prism_root,
            shadow_ws=shadow_ws,
        )
        conn = resolve_bridge(
            instance_id=inst_ref,
            prism_root=prism_root,
            shadow_workspace=shadow_ws,
            expected_pid=expected_pid,
            expected_start_time=expected_start,
        )
        self._record_sensitive(conn.token)
        # Record only canonical target keys (instance_id and live base_url) onto the inflight entry
        # BEFORE re-checking _target_reset_seq so any concurrent reset either observes our canonical keys
        # or is observed by this check, and resolved entries discard "__implicit__" / non-canonical aliases.
        all_keys = self._record_entry_target_keys([conn.instance_id, conn.base_url])
        if getattr(self._tls, "admitted_reset_seq", None) is not None:
            self._check_reset_barrier(all_keys, operation="bridge_dispatch")
        return BridgeClient(conn), conn

    def _resolve_mcp_lease(self, conn: BridgeConnection, lease_handle: str) -> tuple[str, Path | None]:
        """Strictly validate private `lease-<16hex>` format at MCP boundary; never echo rejected input, preserve valid public handle."""
        raw = (lease_handle or "").strip()
        if not _STRICT_MCP_LEASE_HANDLE_RE.fullmatch(raw):
            self._record_sensitive(raw)
            raise UsageError(
                "Invalid lease_handle format; expected private handle returned by `cma_lease(operation='claim')`.",
                code="invalid_lease_handle",
            )
        try:
            tok, lease_path = _resolve_lease_input(conn, lease_handle=raw, required=True)
        except UsageError as exc:
            if exc.error_code in {"lease_handle_not_found", "invalid_lease_handle", "lease_handle_invalid"}:
                self._record_sensitive(raw)
                raise UsageError(
                    "Private lease_handle was not found or is invalid for this bridge.",
                    code=exc.error_code,
                ) from None
            raise
        assert tok is not None
        self._record_sensitive(tok)
        return tok, lease_path

    def _discovered_tokens(self, extra: list[str] | None = None) -> list[str]:
        tokens: list[str] = []
        bucket = getattr(self._tls, "sensitive_tokens", None)
        if isinstance(bucket, list):
            tokens.extend(t for t in bucket if t)
        if extra:
            tokens.extend(t for t in extra if t)
        try:
            tokens.extend(discover_bridge_tokens(self.prism))
        except Exception:
            pass
        return tokens

    def _redact_result_text(self, payload: Any, *, extra_tokens: list[str] | None = None) -> str:
        toks = self._discovered_tokens(extra_tokens)
        if isinstance(payload, str):
            return redact_text(payload, extra_tokens=toks)
        safe_obj = redact_obj(payload, extra_tokens=toks)
        return json.dumps(safe_obj, indent=2, ensure_ascii=True)

    def _text_tool_result(
        self,
        payload: Any,
        *,
        extra_tokens: list[str] | None = None,
        is_error: bool = False,
    ) -> dict[str, Any]:
        return {
            "content": [{"type": "text", "text": self._redact_result_text(payload, extra_tokens=extra_tokens)}],
            "isError": bool(is_error),
        }

    def _error_tool_result(self, exc: Exception, *, extra_tokens: list[str] | None = None) -> dict[str, Any]:
        toks = self._discovered_tokens(extra_tokens)
        code = exc.error_code if isinstance(exc, CmaError) else type(exc).__name__
        err_obj: dict[str, Any] = {
            "ok": False,
            "error": {
                "code": redact_text(str(code), extra_tokens=toks),
                "message": redact_text(str(exc), extra_tokens=toks),
            },
        }
        status_code = getattr(exc, "status_code", None)
        if status_code is not None:
            err_obj["error"]["statusCode"] = status_code
        details = getattr(exc, "details", None)
        if details is not None:
            err_obj["error"]["details"] = redact_obj(details, extra_tokens=toks)
        return {
            "content": [{"type": "text", "text": json.dumps(err_obj, indent=2, ensure_ascii=True)}],
            "isError": True,
        }

    # --- Tool catalog ---

    def _build_tools(
        self,
    ) -> tuple[list[dict[str, Any]], dict[str, Callable[[dict[str, Any]], dict[str, Any]]], dict[str, dict[str, Any]]]:
        defs: list[dict[str, Any]] = []
        handlers: dict[str, Callable[[dict[str, Any]], dict[str, Any]]] = {}
        schemas: dict[str, dict[str, Any]] = {}

        def _reg(defn: dict[str, Any], fn: Callable[[dict[str, Any]], dict[str, Any]]) -> None:
            defs.append(defn)
            handlers[defn["name"]] = fn
            schemas[defn["name"]] = defn["inputSchema"]

        # 1. Instances & health
        _reg(
            _tool_def(
                "cma_instances",
                description="Discover Prism Launcher instances, running status, MC version, loader, bridge port, PID, and current MCP default (never exposes tokens).",
                annotations={
                    "readOnlyHint": True,
                    "destructiveHint": False,
                    "idempotentHint": True,
                    "openWorldHint": False,
                },
                input_schema=_input_schema(
                    {
                        "running_only": {"type": "boolean", "description": "If true, return only currently running instances."},
                        "query": {"type": "string", "minLength": 1, "description": "Optional case-insensitive substring filter matching instanceId or display name."},
                    }
                ),
            ),
            self._tool_instances,
        )
        _reg(
            _tool_def(
                "cma_set_default_instance",
                description="Select or clear the default Prism instance ID/name used when bridge tools omit `instance`.",
                annotations={
                    "readOnlyHint": False,
                    "destructiveHint": False,
                    "idempotentHint": True,
                    "openWorldHint": False,
                },
                input_schema=_input_schema(
                    {
                        "instance": {
                            "type": ["string", "null"],
                            "description": "Prism instance ID/name to set as default, or null/empty string to clear.",
                        },
                    }
                ),
            ),
            self._tool_set_default_instance,
        )
        _reg(
            _tool_def(
                "cma_status",
                description="Query live bridge /v1/health, /v1/status (armed, multiplayer gate, queue, PlayerSafety, recentIncidents), /v1/control capability, and local TOML summary.",
                annotations={
                    "readOnlyHint": True,
                    "destructiveHint": False,
                    "idempotentHint": True,
                    "openWorldHint": False,
                },
                input_schema=_input_schema(_target_props()),
            ),
            self._tool_status,
        )

        # 2. Action discovery & dispatch
        _reg(
            _tool_def(
                "cma_actions_list",
                description="List or search CMA actions from authoritative live /v1/actions (or explicit offline=true + edition fallback to protocol/*.json).",
                annotations={
                    "readOnlyHint": True,
                    "destructiveHint": False,
                    "idempotentHint": True,
                    "openWorldHint": False,
                },
                input_schema=_input_schema(
                    {
                        **_target_props(),
                        "category": {"type": "string", "minLength": 1, "description": "Optional prefix/category filter (e.g. 'world', 'screen', 'vault')."},
                        "read_only": {"type": "boolean", "description": "If true, include only read-only actions."},
                        "query": {"type": "string", "minLength": 1, "description": "Optional case-insensitive multi-term search over action names, categories, summaries, descriptions, and arguments."},
                        "offline": {"type": "boolean", "description": "If true, read exported golden protocol/*.json schemas instead of live bridge."},
                        "edition": {"type": "string", "minLength": 1, "description": "Offline edition key (e.g. 'root-1.18.2', '26.1') when offline=true."},
                    }
                ),
            ),
            self._tool_actions_list,
        )
        _reg(
            _tool_def(
                "cma_action_schema",
                description="Fetch full argument schema, constraints, and defaults for one CMA action (live /v1/actions/{name} or explicit offline=true).",
                annotations={
                    "readOnlyHint": True,
                    "destructiveHint": False,
                    "idempotentHint": True,
                    "openWorldHint": False,
                },
                input_schema=_input_schema(
                    {
                        **_target_props(),
                        "action": {"type": "string", "minLength": 1, "description": "Exact CMA action name (e.g. 'screen.inspect', 'world.use.block')."},
                        "offline": {"type": "boolean", "description": "If true, allow golden protocol/*.json schema lookup."},
                        "edition": {"type": "string", "minLength": 1, "description": "Offline edition key when offline=true."},
                    },
                    required=["action"],
                ),
            ),
            self._tool_action_schema,
        )
        _reg(
            _tool_def(
                "cma_call",
                description="Submit any allowlisted non-lifecycle CMA action and wait for terminal result + attached PlayerSafety incidents. Never auto-arms; reserves `client.quit` for `cma_instance_quit`.",
                annotations={
                    "readOnlyHint": False,
                    "destructiveHint": True,
                    "idempotentHint": False,
                    "openWorldHint": True,
                },
                input_schema=_input_schema(
                    {
                        **_target_props(include_session_guard=True),
                        "action": {"type": "string", "minLength": 1, "description": "Exact CMA action name."},
                        "arguments": {"type": "object", "description": "Action argument object matching its schema."},
                        "timeout_ticks": {"type": "integer", "minimum": 1, "maximum": 144000, "description": "Action timeout in client ticks (1..144000; when omitted, derives from arguments.timeoutTicks/maximumTicks or explicit wall_timeout, else defaults to 200)."},
                        "wall_timeout": {"type": "number", "exclusiveMinimum": 0, "maximum": 86400, "description": "Max wall-clock wait seconds (<= 86400, default 180)."},
                        "lease_handle": {"type": "string", "minLength": 1, "pattern": _NON_BLANK_PATTERN, "description": "Optional private lease handle (`lease-<16hex>`) from cma_lease(claim)."},
                        "expected_screen_epoch": {"type": "integer", "minimum": 0, "maximum": 9007199254740991, "description": "Optional non-negative screenEpoch guard for GUI mutations."},
                    },
                    required=["action"],
                ),
            ),
            self._tool_call,
        )
        _reg(
            _tool_def(
                "cma_events",
                description="Poll bridge events from GET /v1/events with optional bounded long-poll waitMillis.",
                annotations={
                    "readOnlyHint": True,
                    "destructiveHint": False,
                    "idempotentHint": True,
                    "openWorldHint": False,
                },
                input_schema=_input_schema(
                    {
                        **_target_props(),
                        "after": {"type": "integer", "minimum": 0, "maximum": 9007199254740991, "description": "Return events strictly after this sequence number (default 0)."},
                        "limit": {"type": "integer", "minimum": 1, "maximum": 512, "description": "Maximum events to return (1..512, default 128)."},
                        "wait_millis": {"type": "integer", "minimum": 0, "maximum": 60000, "description": "Optional long-poll wait in ms (0..60000, clamped to bridge maxEventWaitMillis, default 0)."},
                    }
                ),
            ),
            self._tool_events,
        )

        # 3. Observation, artifacts & bounded export
        _reg(
            _tool_def(
                "cma_observe",
                description="Read latest observation metadata and optional frame-matched inline JPEG screenshot (MCP ImageContent, SHA-256 verified, bounded by --max-image-bytes). When capture=true, triggers observe.capture which writes latest.jpg, latest.json, and capture history.",
                annotations={
                    "readOnlyHint": False,
                    "destructiveHint": False,
                    "idempotentHint": False,
                    "openWorldHint": False,
                },
                input_schema=_input_schema(
                    {
                        **_target_props(),
                        "capture": {"type": "boolean", "description": "If true, submit observe.capture (writes observation files/history) before reading latest observation (default false)."},
                        "source": {"type": "string", "enum": ["world", "window"], "description": "Capture source when capture=true ('world' = main render target, 'window' = composited back buffer)."},
                        "reason": {"type": "string", "minLength": 1, "description": "Optional capture reason tag when capture=true."},
                        "include_image": {"type": "boolean", "description": "If true, attach frame-matched JPEG as native MCP ImageContent (default false)."},
                    }
                ),
            ),
            self._tool_observe,
        )
        _reg(
            _tool_def(
                "cma_artifacts_list",
                description="List approved bridge artifacts (screenshots, hover captures, diagnostics) from GET /v1/artifacts.",
                annotations={
                    "readOnlyHint": True,
                    "destructiveHint": False,
                    "idempotentHint": True,
                    "openWorldHint": False,
                },
                input_schema=_input_schema(
                    {
                        **_target_props(),
                        "category": {"type": "string", "minLength": 1, "description": "Optional artifact category filter."},
                        "limit": {"type": "integer", "minimum": 1, "maximum": 512, "description": "Maximum artifacts to return (1..512, default 128)."},
                    }
                ),
            ),
            self._tool_artifacts_list,
        )
        _reg(
            _tool_def(
                "cma_artifact_read",
                description="Read-only bounded fetch of an approved bridge artifact (inline MCP ImageContent for images or bounded text). Reports `verified=true` only when checked against `expected_sha256` or a bridge SHA-256 header.",
                annotations={
                    "readOnlyHint": True,
                    "destructiveHint": False,
                    "idempotentHint": True,
                    "openWorldHint": False,
                },
                input_schema=_input_schema(
                    {
                        **_target_props(),
                        "artifact_id": {"type": "string", "minLength": 64, "maxLength": 64, "description": "64-hex artifact ID from cma_artifacts_list or action result."},
                        "expected_sha256": {"type": "string", "minLength": 64, "maxLength": 64, "description": "Optional expected 64-hex SHA-256 digest for end-to-end verification."},
                        "inline_image": {"type": "boolean", "description": "If true and artifact is an image <= max_image_bytes, attach native MCP ImageContent (default true)."},
                    },
                    required=["artifact_id"],
                ),
            ),
            self._tool_artifact_read,
        )
        _reg(
            _tool_def(
                "cma_export",
                description="Stream an observation screenshot or bridge artifact to a relative path inside the approved shadow export root (`<shadow>/mcp-exports` or `--export-root`). Defaults to create-new (`overwrite=false`) and requires verified SHA-256 for artifacts unless `allow_unverified=true`.",
                annotations={
                    "readOnlyHint": False,
                    "destructiveHint": True,
                    "idempotentHint": False,
                    "openWorldHint": False,
                },
                input_schema=_input_schema(
                    {
                        **_target_props(),
                        "kind": {"type": "string", "enum": ["observation", "artifact"], "description": "Whether to export the latest observation JPEG or a bridge artifact."},
                        "relative_path": {"type": "string", "minLength": 1, "description": "Relative file path inside the approved export root (no absolute paths or '..')."},
                        "overwrite": {"type": "boolean", "description": "If true, allow atomically replacing an existing file inside the export root (default false)."},
                        "artifact_id": {"type": "string", "minLength": 64, "maxLength": 64, "description": "64-hex artifact ID (required when kind='artifact')."},
                        "expected_sha256": {"type": "string", "minLength": 64, "maxLength": 64, "description": "Optional expected 64-hex SHA-256 digest."},
                        "allow_unverified": {"type": "boolean", "description": "For kind='artifact', permit saving when the bridge omits a digest header and no expected_sha256 was provided (default false)."},
                        "capture": {"type": "boolean", "description": "For kind='observation', run observe.capture before exporting (default false)."},
                        "source": {"type": "string", "enum": ["world", "window"], "description": "For kind='observation' with capture=true, capture source ('world' or 'window')."},
                        "reason": {"type": "string", "minLength": 1, "description": "For kind='observation' with capture=true, capture reason tag."},
                    },
                    required=["kind", "relative_path"],
                ),
            ),
            self._tool_export,
        )

        # 4. Native plans & command batches
        _reg(
            _tool_def(
                "cma_plan_run",
                description="Submit a native CMA plan (POST /v1/plans) and optionally wait for terminal completion (reserves `client.quit` for `cma_instance_quit`).",
                annotations={
                    "readOnlyHint": False,
                    "destructiveHint": True,
                    "idempotentHint": False,
                    "openWorldHint": True,
                },
                input_schema=_input_schema(
                    {
                        **_target_props(include_session_guard=True),
                        "plan": {"type": "object", "description": "Native plan JSON object (name, steps, optional cleanup/retry)."},
                        "no_wait": {"type": "boolean", "description": "If true, return immediately after 202 acceptance without waiting (default false)."},
                        "wall_timeout": {"type": "number", "exclusiveMinimum": 0, "maximum": 86400, "description": "Max wait seconds when no_wait=false (<= 86400, default 600)."},
                        "lease_handle": {"type": "string", "minLength": 1, "pattern": _NON_BLANK_PATTERN, "description": "Optional private lease handle (`lease-<16hex>`)."},
                    },
                    required=["plan"],
                ),
            ),
            self._tool_plan_run,
        )
        _reg(
            _tool_def(
                "cma_plan_commands",
                description="Run an inline batch of Minecraft slash commands via chunked native plans (<60 KiB per chunk, automatic 429 pacing).",
                annotations={
                    "readOnlyHint": False,
                    "destructiveHint": True,
                    "idempotentHint": False,
                    "openWorldHint": True,
                },
                input_schema=_input_schema(
                    {
                        **_target_props(include_session_guard=True),
                        "commands": {
                            "type": "array",
                            "items": {"type": "string"},
                            "minItems": 1,
                            "description": "Inline list of Minecraft slash commands.",
                        },
                        "chunk": {"type": "integer", "minimum": 1, "maximum": 500, "description": "Max commands per chunk (1..500, default 150)."},
                        "feedback_ticks": {"type": "integer", "minimum": 1, "maximum": 1200, "description": "Feedback ticks per command step (1..1200, default 3)."},
                        "on_failure": {"type": "string", "enum": ["continue", "stop"], "description": "Failure policy across steps/chunks (default 'continue')."},
                        "chunk_timeout": {"type": "number", "exclusiveMinimum": 0, "maximum": 7200, "description": "Wall-clock timeout per chunk in seconds (<= 7200, default 600)."},
                        "lease_handle": {"type": "string", "minLength": 1, "pattern": _NON_BLANK_PATTERN, "description": "Optional private lease handle (`lease-<16hex>`)."},
                    },
                    required=["commands"],
                ),
            ),
            self._tool_plan_commands,
        )
        _reg(
            _tool_def(
                "cma_plan_status",
                description="List recent plans or inspect one plan snapshot (and optionally its events).",
                annotations={
                    "readOnlyHint": True,
                    "destructiveHint": False,
                    "idempotentHint": True,
                    "openWorldHint": False,
                },
                input_schema=_input_schema(
                    {
                        **_target_props(),
                        "plan_id": {"type": "string", "minLength": 1, "description": "Optional plan UUID; omit to list recent plans."},
                        "include_events": {"type": "boolean", "description": "If true and plan_id is given, also fetch plan events (default false)."},
                        "after": {"type": "integer", "minimum": 0, "maximum": 9007199254740991, "description": "Event sequence cursor when include_events=true (default 0)."},
                        "limit": {"type": "integer", "minimum": 1, "maximum": 512, "description": "Max plans/events to return (default 32 for list, 128 for events)."},
                        "wait_millis": {"type": "integer", "minimum": 0, "maximum": 60000, "description": "Optional long-poll wait ms on single plan snapshot (0..60000, default 0)."},
                    }
                ),
            ),
            self._tool_plan_status,
        )
        _reg(
            _tool_def(
                "cma_plan_cancel",
                description="Request cooperative cancellation of an active native plan (POST /v1/plans/{id}/cancel).",
                annotations={
                    "readOnlyHint": False,
                    "destructiveHint": True,
                    "idempotentHint": True,
                    "openWorldHint": False,
                },
                input_schema=_input_schema(
                    {
                        **_target_props(),
                        "plan_id": {"type": "string", "minLength": 1, "description": "Plan UUID to cancel."},
                    },
                    required=["plan_id"],
                ),
            ),
            self._tool_plan_cancel,
        )

        # 5. Auth, lease & emergency reset
        _reg(
            _tool_def(
                "cma_auth_arm",
                description="Explicitly arm or disarm the running loopback bridge (POST /v1/auth/arm|disarm). Respects local allowMultiplayerControl=false gate.",
                annotations={
                    "readOnlyHint": False,
                    "destructiveHint": False,
                    "idempotentHint": True,
                    "openWorldHint": False,
                },
                input_schema=_input_schema(
                    {
                        **_target_props(include_session_guard=True),
                        "action": {"type": "string", "enum": ["arm", "disarm"], "description": "Whether to arm or disarm the bridge."},
                    },
                    required=["action"],
                ),
            ),
            self._tool_auth_arm,
        )
        _reg(
            _tool_def(
                "cma_lease",
                description="Manage root Forge 1.18.2 background-control leases (/v1/control) using private handles only (raw leaseToken is never returned).",
                annotations={
                    "readOnlyHint": False,
                    "destructiveHint": True,
                    "idempotentHint": False,
                    "openWorldHint": False,
                },
                input_schema=_input_schema(
                    {
                        **_target_props(include_session_guard=True),
                        "operation": {"type": "string", "enum": ["status", "claim", "renew", "release"], "description": "Lease operation."},
                        "owner_id": {"type": "string", "minLength": 1, "description": "Optional owner UUID when operation='claim' (auto-generated if omitted)."},
                        "lease_handle": {"type": "string", "minLength": 1, "pattern": _NON_BLANK_PATTERN, "description": "Private lease handle (`lease-<16hex>`) required for renew/release."},
                    },
                    required=["operation"],
                ),
            ),
            self._tool_lease,
        )
        _reg(
            _tool_def(
                "cma_reset",
                description="Emergency stop (POST /v1/reset): cancels active/queued work, releases all CMA input, stops Baritone (all editions). Strictly requires confirm=true.",
                annotations={
                    "readOnlyHint": False,
                    "destructiveHint": True,
                    "idempotentHint": False,
                    "openWorldHint": False,
                },
                input_schema=_input_schema(
                    {
                        **_target_props(include_session_guard=True),
                        "confirm": {"type": "boolean", "description": "Must be explicitly true to execute emergency reset."},
                    },
                    required=["confirm"],
                ),
            ),
            self._tool_reset,
        )

        # 6. Offline guides
        _reg(
            _tool_def(
                "cma_guide",
                description="Read, list, or search built-in concise offline CMA guides (`commands`, `mcp`, `plans`, `testing`, `safety`, etc.).",
                annotations={
                    "readOnlyHint": True,
                    "destructiveHint": False,
                    "idempotentHint": True,
                    "openWorldHint": False,
                },
                input_schema=_input_schema(
                    {
                        "action": {"type": "string", "enum": ["list", "read", "search"], "description": "Operation (default 'list')."},
                        "topic": {"type": "string", "minLength": 1, "description": "Topic name when action='read'."},
                        "query": {"type": "string", "minLength": 1, "description": "Search query when action='search'."},
                    }
                ),
            ),
            self._tool_guide,
        )

        # 7. Evidence session tools (read status + log events/gaps into an existing active session)
        _reg(
            _tool_def(
                "cma_session_status",
                description="Check active CMA evidence session status for the current context (read-only).",
                annotations={
                    "readOnlyHint": True,
                    "destructiveHint": False,
                    "idempotentHint": True,
                    "openWorldHint": False,
                },
                input_schema=_input_schema({}),
            ),
            self._tool_session_status,
        )
        _reg(
            _tool_def(
                "cma_session_event",
                description="Append a structured event (source, change, test, decision, note, finding, handoff) to the active CMA evidence session.",
                annotations={
                    "readOnlyHint": False,
                    "destructiveHint": False,
                    "idempotentHint": False,
                    "openWorldHint": False,
                },
                input_schema=_input_schema(
                    {
                        "type": {
                            "type": "string",
                            "enum": sorted(_ALLOWED_EVENT_TYPES),
                            "description": "Event type.",
                        },
                        "message": {"type": "string", "minLength": 1, "description": "Concise event description."},
                        "reference": {"type": "string", "description": "Optional file/URL/command reference."},
                        "details": {"type": "string", "description": "Optional additional details."},
                    },
                    required=["type", "message"],
                ),
            ),
            self._tool_session_event,
        )
        _reg(
            _tool_def(
                "cma_session_gap",
                description="File a private CMA workflow-gap report into the active evidence session. New gaps require task, phase, expected, actual, and attempted (non-empty); cma_version defaults to the running CMA version and update_status defaults to 'not-checked' when omitted. Repeat gaps with repeat_of (prior gap UUID) require actual and inherit omitted fields.",
                annotations={
                    "readOnlyHint": False,
                    "destructiveHint": False,
                    "idempotentHint": False,
                    "openWorldHint": False,
                },
                input_schema=_input_schema(
                    {
                        "task": {"type": "string", "minLength": 1, "description": "Intended task being performed (required for new gaps)."},
                        "phase": {
                            "type": "string",
                            "enum": list(GAP_PHASES),
                            "description": "Workflow phase (required for new gaps).",
                        },
                        "expected": {"type": "string", "minLength": 1, "description": "Expected CMA behavior (required for new gaps)."},
                        "actual": {"type": "string", "minLength": 1, "description": "Actual failure or blockage observed (always required)."},
                        "attempted": {
                            "type": "array",
                            "items": {"type": "string", "minLength": 1},
                            "minItems": 1,
                            "description": "Non-empty list of CMA routes/actions attempted first (required for new gaps).",
                        },
                        "cma_version": {"type": "string", "minLength": 1, "description": "Optional observed CMA version (defaults to active cma_cli.__version__)."},
                        "update_status": {"type": "string", "minLength": 1, "description": "Optional package/update check status (defaults to 'not-checked')."},
                        "category": {
                            "type": "string",
                            "enum": list(GAP_CATEGORIES),
                            "description": "Gap category (default 'capability').",
                        },
                        "workaround": {"type": "string", "description": "Optional workaround used."},
                        "suggested": {
                            "type": ["string", "array"],
                            "items": {"type": "string", "minLength": 1},
                            "description": "Optional suggested CMA capability (string or list of strings).",
                        },
                        "windows_control": {
                            "type": "string",
                            "enum": list(WINDOWS_CONTROL_VALUES),
                            "description": "Whether Windows desktop control fallback was used (default 'not-used').",
                        },
                        "repeat_of": {"type": "string", "minLength": 1, "description": "Optional prior gap report UUID; inherits omitted metadata fields."},
                        "evidence": {
                            "type": "array",
                            "items": {"type": "string", "minLength": 1},
                            "description": "Optional non-empty evidence references.",
                        },
                    },
                    required=["actual"],
                ),
            ),
            self._tool_session_gap,
        )

        # 8. Gated Prism lifecycle tools (ONLY exposed & callable when --allow-lifecycle is explicitly passed!)
        if self.allow_lifecycle:
            _reg(
                _tool_def(
                    "cma_instance_launch",
                    description="[GATED --allow-lifecycle] Launch an authorized Prism instance via PrismLauncher --launch. Requires confirm=true.",
                    annotations={
                        "readOnlyHint": False,
                        "destructiveHint": False,
                        "idempotentHint": False,
                        "openWorldHint": True,
                    },
                    input_schema=_input_schema(
                        {
                            "instance": {"type": "string", "minLength": 1, "pattern": _NON_BLANK_PATTERN, "description": "Prism instance folder ID or exact display name."},
                            "confirm": {"type": "boolean", "description": "Must be explicitly true (confirms owner authorization for launching this instance)."},
                            "wait_seconds": {"type": "integer", "minimum": 0, "maximum": 1800, "description": "Optional seconds to wait for JVM spawn (0..1800, default 0)."},
                            "offline_name": {"type": "string", "minLength": 3, "maxLength": 16, "description": "Optional offline Minecraft username (3-16 chars)."},
                            "server": {"type": "string", "minLength": 1, "description": "Optional private/loopback server address."},
                            "dry_run": {"type": "boolean", "description": "If true, validate without launching."},
                        },
                        required=["instance", "confirm"],
                    ),
                ),
                self._tool_instance_launch,
            )
            _reg(
                _tool_def(
                    "cma_instance_ready",
                    description="[GATED --allow-lifecycle] Ensure an authorized Prism instance is running with a live bridge, optionally entering or creating a world.",
                    annotations={
                        "readOnlyHint": False,
                        "destructiveHint": False,
                        "idempotentHint": False,
                        "openWorldHint": True,
                    },
                    input_schema=_input_schema(
                        {
                            "instance": {"type": "string", "minLength": 1, "pattern": _NON_BLANK_PATTERN, "description": "Prism instance folder ID or exact display name."},
                            "confirm": {"type": "boolean", "description": "Must be explicitly true (confirms owner authorization for launching/readying this instance)."},
                            "menu_only": {"type": "boolean", "description": "If true, stop once the bridge is ready at the title screen (default false)."},
                            "world_name": {"type": "string", "minLength": 1, "description": "Optional exact singleplayer world name to enter."},
                            "world_folder_id": {"type": "string", "minLength": 1, "pattern": _NON_BLANK_PATTERN, "description": "Optional exact singleplayer save folder ID to enter (disambiguates copied worlds with duplicate LevelName)."},
                            "world_index": {"type": "integer", "minimum": 0, "maximum": 2147483647, "description": "Optional 0-based singleplayer world index."},
                            "timeout_seconds": {"type": "integer", "minimum": 10, "maximum": 7200, "description": "Timeout in seconds (10..7200, default 300)."},
                            "no_observe": {"type": "boolean", "description": "If true, skip GPU framebuffer observation and use semantic readiness checks (screen.inspect + state.full)."},
                        },
                        required=["instance", "confirm"],
                    ),
                ),
                self._tool_instance_ready,
            )
            _reg(
                _tool_def(
                    "cma_instance_quit",
                    description="[GATED --allow-lifecycle] Gracefully quit a running Prism instance via client.quit and verify exact PID exit (never force-kills). Requires confirm=true.",
                    annotations={
                        "readOnlyHint": False,
                        "destructiveHint": True,
                        "idempotentHint": False,
                        "openWorldHint": False,
                    },
                    input_schema=_input_schema(
                        {
                            "instance": {"type": "string", "minLength": 1, "pattern": _NON_BLANK_PATTERN, "description": "Prism instance folder ID or exact display name."},
                            "confirm": {"type": "boolean", "description": "Must be explicitly true (confirms owner authorization to quit this client)."},
                            "expected_pid": {"type": "integer", "minimum": 1, "description": "Optional positive exact PID guard."},
                            "expected_start_time": {"type": "string", "minLength": 1, "pattern": _NON_BLANK_PATTERN, "description": "Optional exact start time (ISO-8601 UTC) guard."},
                            "timeout_seconds": {"type": "integer", "minimum": 1, "maximum": 600, "description": "Graceful exit wait seconds (1..600, default 60)."},
                        },
                        required=["instance", "confirm"],
                    ),
                ),
                self._tool_instance_quit,
            )

        return defs, handlers, schemas

    # --- Tool implementations ---

    def _tool_instances(self, args: dict[str, Any]) -> dict[str, Any]:
        prism_root, shadow_ws = self._resolve_prism_and_shadow()
        records = list_instances(prism_root, shadow_ws)
        running_only = bool(args.get("running_only", False))
        query = (args.get("query") or "").strip().lower()
        items: list[dict[str, Any]] = []
        for rec in records:
            if running_only and not rec.get("running"):
                continue
            if query:
                iid = str(rec.get("instanceId") or "").lower()
                nm = str(rec.get("name") or "").lower()
                if query not in iid and query not in nm:
                    continue
            bridge = rec.get("bridge") if isinstance(rec.get("bridge"), dict) else {}
            items.append(
                {
                    "instanceId": rec.get("instanceId"),
                    "name": rec.get("name"),
                    "minecraftVersion": rec.get("minecraftVersion"),
                    "loader": rec.get("loader"),
                    "running": bool(rec.get("running")),
                    "pid": rec.get("pid"),
                    "startTimeUtc": rec.get("processStartTimeUtc"),
                    "bridgeEnabled": bool(bridge.get("enabled", False)),
                    "bridgePort": bridge.get("port"),
                    "isDefault": bool(
                        self.default_instance
                        and self.default_instance.lower()
                        in {str(rec.get("instanceId") or "").lower(), str(rec.get("name") or "").lower()}
                    ),
                }
            )
        return self._text_tool_result(
            {
                "defaultInstance": self.default_instance,
                "count": len(items),
                "instances": items,
            }
        )

    def _tool_set_default_instance(self, args: dict[str, Any]) -> dict[str, Any]:
        raw = args.get("instance")
        if raw is None or not raw.strip():
            self._check_cancelled("set_default_instance")
            self.default_instance = None
            return self._text_tool_result({"defaultInstance": None, "cleared": True})
        ref = raw.strip()
        prism_root, shadow_ws = self._resolve_prism_and_shadow()
        rec = resolve_instance(ref, prism_root, shadow_ws)
        all_keys = self._record_entry_target_keys([rec.get("instanceId")])
        self._check_cancelled("set_default_instance", target_keys=all_keys)
        self.default_instance = str(rec["instanceId"])
        bridge = rec.get("bridge") if isinstance(rec.get("bridge"), dict) else {}
        return self._text_tool_result(
            {
                "defaultInstance": self.default_instance,
                "name": rec["name"],
                "running": bool(rec["running"]),
                "bridgeEnabled": bool(bridge.get("enabled", False)),
                "bridgePort": bridge.get("port"),
            }
        )

    def _tool_status(self, args: dict[str, Any]) -> dict[str, Any]:
        client, conn = self._resolve_bridge_client(args)
        health = client.health()
        status = client.status()
        control_info: dict[str, Any]
        try:
            control_info = {"supported": True, "status": client.control_status()}
        except BridgeError as exc:
            control_info = {"supported": False, "statusCode": exc.status_code, "message": str(exc)}
        toml_summary: dict[str, Any] | None = None
        if conn.token_file is not None:
            toml_path = conn.token_file.parent / "cma-client.toml"
            if toml_path.is_file():
                toml_summary = read_bridge_toml(toml_path)
        token_prefix = hashlib.sha256(conn.token.encode("utf-8")).hexdigest()[:12]
        return self._text_tool_result(
            {
                "instanceId": conn.instance_id,
                "baseUrl": conn.base_url,
                "pid": conn.pid,
                "startTimeUtc": conn.start_time_utc,
                "process": {
                    "pid": conn.pid,
                    "startTimeUtc": conn.start_time_utc,
                    "running": bool(conn.pid),
                },
                "tokenSha256Prefix": token_prefix,
                "health": health,
                "status": status,
                "control": control_info,
                "toml": toml_summary,
            },
            extra_tokens=[conn.token],
        )

    def _resolve_offline_edition(self, args: dict[str, Any]) -> str:
        if "instance" in args:
            raw_inst = args.get("instance")
            if not isinstance(raw_inst, str) or not raw_inst.strip():
                raise UsageError("instance must not be blank.", code="invalid_arguments")
        edition = (args.get("edition") or "").strip() or None
        if edition is not None:
            return edition
        inst_ref = (args.get("instance") or "").strip() or self.default_instance
        if inst_ref:
            prism_root, shadow_ws = self._resolve_prism_and_shadow()
            return _infer_edition_for_instance(
                inst_ref,
                prism_root,
                self.shadow,
                repo=self.repo,
                shadow_workspace=shadow_ws,
            )
        return DEFAULT_OFFLINE_EDITION

    def _tool_actions_list(self, args: dict[str, Any]) -> dict[str, Any]:
        offline = bool(args.get("offline", False))
        edition = (args.get("edition") or "").strip() or None
        if offline:
            chosen_edition = self._resolve_offline_edition(args)
            cat = load_offline_catalog(chosen_edition, repo=self.repo)
            toks: list[str] = []
        else:
            if edition is not None:
                raise UsageError(
                    "Do not combine `edition` with live catalog lookup unless `offline=true`.",
                    code="invalid_arguments",
                )
            client, conn = self._resolve_bridge_client(args)
            live = client.actions_full()
            cat = {
                "source": "live",
                "baseUrl": conn.base_url,
                "instanceId": conn.instance_id,
                "edition": live.get("edition") or "root-1.18.2",
                "protocolVersion": live.get("protocolVersion", 1),
                "actions": live.get("actions") or [],
                "readOnlyActions": live.get("readOnlyActions") or [],
                "schemas": live.get("schemas") or [],
            }
            toks = [conn.token]
        self._record_sensitive(*toks)
        category = (args.get("category") or "").strip().lower()
        read_only = bool(args.get("read_only", False))
        query = (args.get("query") or "").strip().lower()
        terms = [t for t in query.split() if t]
        ro_set = {str(a).lower() for a in (cat.get("readOnlyActions") or [])}
        schema_by_name = {
            str(s.get("name") or "").lower(): s
            for s in (cat.get("schemas") or [])
            if isinstance(s, dict) and s.get("name")
        }
        names: list[str] = []
        raw_actions = cat.get("actions") or []
        for entry in raw_actions:
            name = str(entry.get("name") if isinstance(entry, dict) else entry).strip()
            if not name:
                continue
            low = name.lower()
            s = schema_by_name.get(low, {})
            cat_field = str(s.get("category") or "").lower()
            if category and not (low == category or low.startswith(category + ".") or cat_field == category):
                continue
            if read_only and low not in ro_set and not bool(s.get("readOnly", False)):
                continue
            if terms:
                args_blob = " ".join(
                    f"{a.get('name', '')} {a.get('description', '')}"
                    for a in (s.get("arguments") or [])
                    if isinstance(a, dict)
                ).lower()
                haystack = " ".join(
                    [
                        low,
                        cat_field,
                        str(s.get("summary") or "").lower(),
                        str(s.get("description") or "").lower(),
                        args_blob,
                    ]
                )
                if not all(t in haystack for t in terms):
                    continue
            names.append(name)
        return self._text_tool_result(
            {
                "source": cat.get("source"),
                "edition": cat.get("edition"),
                "count": len(names),
                "actions": names,
            },
            extra_tokens=toks,
        )

    def _tool_action_schema(self, args: dict[str, Any]) -> dict[str, Any]:
        action = args["action"].strip()
        if not action:
            raise UsageError("action must not be blank.", code="invalid_arguments")
        offline = bool(args.get("offline", False))
        edition = (args.get("edition") or "").strip() or None
        if offline:
            chosen_edition = self._resolve_offline_edition(args)
            data = lookup_offline_schema(action, chosen_edition, repo=self.repo)
            return self._text_tool_result(data)
        if edition is not None:
            raise UsageError(
                "Do not combine `edition` with live schema lookup unless `offline=true`.",
                code="invalid_arguments",
            )
        client, conn = self._resolve_bridge_client(args)
        needle = action.lower()
        try:
            live_resp = client.action_schema(needle)
        except BridgeError as exc:
            if exc.status_code == 404:
                raise UsageError(
                    f"Action '{action}' not found on live bridge. Use `cma_actions_list` to discover actions.",
                    code="unknown_action",
                ) from None
            raise
        schema = live_resp.get("schema") if isinstance(live_resp.get("schema"), dict) else live_resp
        data = {
            "source": "live",
            "baseUrl": conn.base_url,
            "instanceId": conn.instance_id,
            "edition": live_resp.get("edition") or "live",
            "schema": schema,
        }
        return self._text_tool_result(data, extra_tokens=[conn.token])

    def _tool_call(self, args: dict[str, Any]) -> dict[str, Any]:
        action = args["action"].strip()
        if not action:
            raise UsageError("action must not be blank.", code="invalid_arguments")
        _assert_action_allowed_on_generic_surface(action)
        arguments = args.get("arguments")
        if arguments is None:
            arguments = {}
        explicit_wall = "wall_timeout" in args and args["wall_timeout"] is not None
        wall_timeout = float(args["wall_timeout"]) if explicit_wall else 180.0
        if "timeout_ticks" in args and args["timeout_ticks"] is not None:
            timeout_ticks = int(args["timeout_ticks"])
        else:
            derived = 200
            for inner_key in ("timeoutTicks", "maximumTicks"):
                inner_val = arguments.get(inner_key)
                if isinstance(inner_val, (int, float)) and not isinstance(inner_val, bool) and inner_val > 0:
                    derived = max(derived, int(inner_val) + 200)
            if explicit_wall:
                derived = max(derived, int(wall_timeout * 20))
            timeout_ticks = min(144000, max(1, derived))
        if not explicit_wall:
            wall_timeout = min(86400.0, max(180.0, (timeout_ticks / 20.0) + 30.0))
        expected_epoch = args.get("expected_screen_epoch")
        lease_handle = self._extract_optional_lease_handle(args)
        client, conn = self._resolve_bridge_client(args)
        lease_token = self._resolve_mcp_lease(conn, lease_handle)[0] if lease_handle else None
        extra_tokens = [conn.token] + ([lease_token] if lease_token else [])
        self._check_cancelled(f"call({action})")
        res = client.call_action(
            action,
            arguments,
            timeout_ticks=timeout_ticks,
            wall_timeout=wall_timeout,
            lease_token=lease_token,
            expected_screen_epoch=expected_epoch,
            cancel_event=self._current_cancel_event(),
        )
        terminal_ok = str(res.get("status") or "").upper() == "SUCCEEDED"
        return self._text_tool_result(res, extra_tokens=extra_tokens, is_error=not terminal_ok)

    def _tool_events(self, args: dict[str, Any]) -> dict[str, Any]:
        client, conn = self._resolve_bridge_client(args)
        after = int(args.get("after", 0))
        limit = int(args.get("limit", 128))
        wait_millis = int(args.get("wait_millis", 0))
        res = client.events(after=after, limit=limit, wait_millis=wait_millis)
        return self._text_tool_result(res, extra_tokens=[conn.token])

    def _capture_observation_if_requested(
        self,
        client: BridgeClient,
        args: dict[str, Any],
    ) -> dict[str, Any] | None:
        if not bool(args.get("capture", False)):
            return None
        cap_args: dict[str, Any] = {}
        src = (args.get("source") or "").strip()
        if src:
            cap_args["source"] = src
        reason = (args.get("reason") or "").strip()
        if reason:
            cap_args["reason"] = reason
        return client.call_action("observe.capture", cap_args, cancel_event=self._current_cancel_event())

    def _fetch_frame_matched_observation(
        self,
        client: BridgeClient,
        *,
        include_image: bool,
    ) -> tuple[dict[str, Any], bytes | None, dict[str, Any] | None]:
        if not include_image:
            return client.latest_observation(), None, None

        last_err: BridgeError | None = None
        for _ in range(_MAX_OBSERVE_FRAME_RETRIES):
            obs = client.latest_observation()
            obs_sha = _extract_observation_image_sha(obs)
            img_bytes, meta = client.fetch_latest_image_bytes(max_bytes=self.max_download_bytes)
            try:
                validate_observation_correlation(
                    obs_frame=obs.get("frameId"),
                    img_frame=meta.get("frameId"),
                    meta_sha=obs_sha,
                    actual_sha=meta["sha256"],
                    require_correlation=True,
                )
                return obs, img_bytes, meta
            except BridgeError as exc:
                if exc.error_code == "observation_frame_mismatch":
                    last_err = exc
                    continue
                raise
        assert last_err is not None
        raise last_err

    def _tool_observe(self, args: dict[str, Any]) -> dict[str, Any]:
        client, conn = self._resolve_bridge_client(args)
        capture_res = self._capture_observation_if_requested(client, args)
        if capture_res is not None and str(capture_res.get("status") or "").upper() != "SUCCEEDED":
            return self._text_tool_result(
                {"capture": capture_res, "observation": None},
                extra_tokens=[conn.token],
                is_error=True,
            )

        include_image = bool(args.get("include_image", False))
        obs, img_bytes, img_meta = self._fetch_frame_matched_observation(client, include_image=include_image)

        content: list[dict[str, Any]] = []
        image_meta: dict[str, Any] | None = None
        if include_image and img_bytes is not None and img_meta is not None:
            image_meta = dict(img_meta)
            if len(img_bytes) <= self.max_image_bytes:
                content.append(
                    {
                        "type": "image",
                        "data": base64.b64encode(img_bytes).decode("ascii"),
                        "mimeType": img_meta["contentType"] or "image/jpeg",
                    }
                )
                image_meta["inlineIncluded"] = True
            else:
                image_meta["inlineIncluded"] = False
                image_meta["inlineOmittedReason"] = (
                    f"Image size ({len(img_bytes)} bytes) exceeds max_image_bytes ({self.max_image_bytes}); "
                    "use `cma_export(kind='observation', relative_path=...)` to write it under the approved export root."
                )

        payload: dict[str, Any] = {"observation": obs}
        if capture_res is not None:
            payload["capture"] = capture_res
        if image_meta is not None:
            payload["image"] = image_meta
        content.insert(0, {"type": "text", "text": self._redact_result_text(payload, extra_tokens=[conn.token])})
        return {"content": content, "isError": False}

    def _tool_artifacts_list(self, args: dict[str, Any]) -> dict[str, Any]:
        client, conn = self._resolve_bridge_client(args)
        category = (args.get("category") or "").strip()
        limit = int(args.get("limit", 128))
        res = client.list_artifacts(category=category, limit=limit)
        return self._text_tool_result(res, extra_tokens=[conn.token])

    def _tool_artifact_read(self, args: dict[str, Any]) -> dict[str, Any]:
        art_id = args["artifact_id"].strip()
        if not _HEX64_RE.fullmatch(art_id):
            raise UsageError("artifact_id must be a 64-character hexadecimal SHA-256 ID.", code="invalid_arguments")
        expected_sha = (args.get("expected_sha256") or "").strip() or None
        if expected_sha is not None and not _HEX64_RE.fullmatch(expected_sha):
            raise UsageError("expected_sha256 must be a 64-character hexadecimal SHA-256 digest.", code="invalid_arguments")
        inline_image = bool(args.get("inline_image", True))

        client, conn = self._resolve_bridge_client(args)
        raw_bytes, meta = client.fetch_artifact_bytes(
            art_id,
            expected_sha256=expected_sha,
            max_bytes=self.max_download_bytes,
        )
        info = dict(meta)
        content: list[dict[str, Any]] = []

        ctype = (meta.get("contentType") or "").lower()
        is_image = ctype in _IMAGE_MIME_TYPES or raw_bytes[:8] == b"\x89PNG\r\n\x1a\n" or raw_bytes[:3] == b"\xff\xd8\xff"
        if is_image and inline_image:
            mime = ctype if ctype in _IMAGE_MIME_TYPES else ("image/png" if raw_bytes[:8] == b"\x89PNG\r\n\x1a\n" else "image/jpeg")
            if len(raw_bytes) <= self.max_image_bytes:
                content.append(
                    {
                        "type": "image",
                        "data": base64.b64encode(raw_bytes).decode("ascii"),
                        "mimeType": mime,
                    }
                )
                info["inlineIncluded"] = True
            else:
                info["inlineIncluded"] = False
                info["inlineOmittedReason"] = (
                    f"Artifact image ({len(raw_bytes)} bytes) exceeds max_image_bytes ({self.max_image_bytes}); "
                    "use `cma_export(kind='artifact', ...)`."
                )
        elif any(ctype.startswith(p) for p in _TEXT_MIME_PREFIXES) and len(raw_bytes) <= MAX_INLINE_TEXT_BYTES:
            info["text"] = raw_bytes.decode("utf-8", errors="replace")

        content.insert(0, {"type": "text", "text": self._redact_result_text(info, extra_tokens=[conn.token])})
        return {"content": content, "isError": False}

    def _tool_export(self, args: dict[str, Any]) -> dict[str, Any]:
        kind = args["kind"]
        # Validate relative_path syntax/components and non-overwrite check BEFORE initializing directories or contacting bridge.
        _, pre_dest = self._resolve_export_destination(args["relative_path"], ensure_root=False)
        overwrite = bool(args.get("overwrite", False))
        if pre_dest.is_dir():
            raise SafetyError(
                f"Export destination is an existing directory: {pre_dest}",
                code="invalid_export_path",
            )
        if not overwrite and pre_dest.exists():
            raise SafetyError(
                f"Destination file already exists: {pre_dest} (pass overwrite=true to replace an existing file).",
                code="file_exists",
            )
        expected_sha = (args.get("expected_sha256") or "").strip() or None
        if expected_sha is not None and not _HEX64_RE.fullmatch(expected_sha):
            raise UsageError("expected_sha256 must be a 64-character hexadecimal SHA-256 digest.", code="invalid_arguments")

        if kind == "artifact":
            art_id = (args.get("artifact_id") or "").strip()
            if not _HEX64_RE.fullmatch(art_id):
                raise UsageError(
                    "artifact_id (64-hex SHA-256 ID) is required when kind='artifact'.",
                    code="invalid_arguments",
                )
            allow_unverified = bool(args.get("allow_unverified", False))
            self._check_cancelled("export(artifact)")
            client, conn = self._resolve_bridge_client(args)
            self._check_cancelled("export(artifact)")
            export_root, dest = self._resolve_export_destination(args["relative_path"], ensure_root=True)
            res = client.stream_artifact_to_file(
                art_id,
                dest,
                expected_sha256=expected_sha,
                allow_unverified=allow_unverified,
                overwrite=overwrite,
                max_bytes=self.max_download_bytes,
                export_root=export_root,
                cancel_event=self._current_cancel_event(),
            )
            return self._text_tool_result({"kind": "artifact", **res}, extra_tokens=[conn.token])

        # kind == "observation"
        self._check_cancelled("export(observation)")
        client, conn = self._resolve_bridge_client(args)
        self._check_cancelled("export(observation)")
        capture_res = self._capture_observation_if_requested(client, args)
        if capture_res is not None and str(capture_res.get("status") or "").upper() != "SUCCEEDED":
            return self._text_tool_result(
                {"kind": "observation", "capture": capture_res, "exported": False},
                extra_tokens=[conn.token],
                is_error=True,
            )

        self._check_cancelled("export(observation)")
        export_root, dest = self._resolve_export_destination(args["relative_path"], ensure_root=True)
        last_err: BridgeError | None = None
        for _ in range(_MAX_OBSERVE_FRAME_RETRIES):
            self._check_cancelled("export(observation)")
            obs = client.latest_observation()
            obs_frame = obs.get("frameId")
            obs_frame_str = str(obs_frame).strip() if obs_frame is not None and str(obs_frame).strip() else None
            meta_sha = _extract_observation_image_sha(obs)
            try:
                saved = client.stream_latest_image_to_file(
                    dest,
                    overwrite=overwrite,
                    max_bytes=self.max_download_bytes,
                    expected_frame_id=obs_frame_str,
                    expected_sha256=expected_sha,
                    metadata_sha256=meta_sha,
                    require_correlation=True,
                    export_root=export_root,
                    cancel_event=self._current_cancel_event(),
                )
                payload: dict[str, Any] = {"kind": "observation", "observation": obs, "export": saved}
                if capture_res is not None:
                    payload["capture"] = capture_res
                return self._text_tool_result(payload, extra_tokens=[conn.token])
            except BridgeError as exc:
                if exc.error_code == "observation_frame_mismatch":
                    last_err = exc
                    continue
                raise
        assert last_err is not None
        raise last_err

    def _tool_plan_run(self, args: dict[str, Any]) -> dict[str, Any]:
        plan_obj = args["plan"]
        _assert_plan_actions_allowed(plan_obj)
        no_wait = bool(args.get("no_wait", False))
        wall_timeout = float(args.get("wall_timeout", 600.0))
        if wall_timeout <= 0:
            raise UsageError("wall_timeout must be > 0.", code="invalid_arguments")
        lease_handle = self._extract_optional_lease_handle(args)
        client, conn = self._resolve_bridge_client(args)
        lease_token = self._resolve_mcp_lease(conn, lease_handle)[0] if lease_handle else None
        extra_tokens = [conn.token] + ([lease_token] if lease_token else [])
        self._check_cancelled("plan_run")
        accepted = client.submit_plan(plan_obj, lease_token=lease_token, cancel_event=self._current_cancel_event())
        if no_wait:
            return self._text_tool_result(accepted, extra_tokens=extra_tokens)
        final = client.wait_plan(
            str(accepted["planId"]),
            wall_timeout=wall_timeout,
            cancel_event=self._current_cancel_event(),
        )
        plan_status = str((final.get("plan") or {}).get("status") or "").upper()
        return self._text_tool_result(final, extra_tokens=extra_tokens, is_error=(plan_status != "SUCCEEDED"))

    def _tool_plan_commands(self, args: dict[str, Any]) -> dict[str, Any]:
        commands = args.get("commands")
        if not isinstance(commands, list) or not commands:
            raise UsageError("`commands` must be a non-empty list of command strings.", code="invalid_arguments")
        chunk = int(args.get("chunk", 150))
        feedback_ticks = int(args.get("feedback_ticks", 3))
        on_failure = (args.get("on_failure") or "continue").strip()
        chunk_timeout = float(args.get("chunk_timeout", 600.0))
        lease_handle = self._extract_optional_lease_handle(args)

        client, conn = self._resolve_bridge_client(args)
        lease_token = self._resolve_mcp_lease(conn, lease_handle)[0] if lease_handle else None
        extra_tokens = [conn.token] + ([lease_token] if lease_token else [])
        self._check_cancelled("plan_commands")

        res = client.run_commands_list(
            commands,
            source_label="<mcp-inline>",
            chunk=chunk,
            feedback_ticks=feedback_ticks,
            on_failure=on_failure,
            lease_token=lease_token,
            chunk_timeout=chunk_timeout,
            cancel_event=self._current_cancel_event(),
        )
        had_failures = int(res.get("failed", 0)) > 0 or int(res.get("notRunChunks", 0)) > 0
        return self._text_tool_result(res, extra_tokens=extra_tokens, is_error=had_failures)

    def _tool_plan_status(self, args: dict[str, Any]) -> dict[str, Any]:
        client, conn = self._resolve_bridge_client(args)
        plan_id = (args.get("plan_id") or "").strip()
        if not plan_id:
            limit = int(args.get("limit", 32))
            res = client.list_plans(limit=limit)
            return self._text_tool_result(res, extra_tokens=[conn.token])
        wait_millis = int(args.get("wait_millis", 0))
        snap = client.get_plan(plan_id, wait_millis=wait_millis)
        out: dict[str, Any] = {"plan": snap}
        if bool(args.get("include_events", False)):
            after = int(args.get("after", 0))
            limit = int(args.get("limit", 128))
            out["events"] = client.plan_events(plan_id, after=after, limit=limit, wait_millis=0)
        return self._text_tool_result(out, extra_tokens=[conn.token])

    def _tool_plan_cancel(self, args: dict[str, Any]) -> dict[str, Any]:
        plan_id = args["plan_id"].strip()
        if not plan_id:
            raise UsageError("plan_id is required.", code="invalid_arguments")
        client, conn = self._resolve_bridge_client(args)
        self._check_cancelled("plan_cancel")
        res = client.cancel_plan(plan_id, cancel_event=self._current_cancel_event())
        return self._text_tool_result(res, extra_tokens=[conn.token])

    def _tool_auth_arm(self, args: dict[str, Any]) -> dict[str, Any]:
        action = args["action"]
        client, conn = self._resolve_bridge_client(args)
        self._check_cancelled(f"auth_{action}")
        res = client.arm() if action == "arm" else client.disarm()
        return self._text_tool_result(res, extra_tokens=[conn.token])

    def _tool_lease(self, args: dict[str, Any]) -> dict[str, Any]:
        op = args["operation"]
        if op in {"renew", "release"}:
            lease_handle_pre = self._extract_optional_lease_handle(args)
            if not lease_handle_pre:
                raise UsageError(f"lease_handle is required for operation='{op}'.", code="invalid_arguments")
        elif "lease_handle" in args:
            self._extract_optional_lease_handle(args)
        if op == "claim" and "owner_id" in args:
            try:
                uuid.UUID(args["owner_id"].strip())
            except ValueError as exc:
                raise UsageError("owner_id must be a valid UUID.", code="invalid_arguments") from exc

        client, conn = self._resolve_bridge_client(args)
        if op == "status":
            res = client.control_status()
            return self._text_tool_result(res, extra_tokens=[conn.token])
        if op == "claim":
            owner_id = (args.get("owner_id") or "").strip() or None
            self._check_cancelled("lease(claim)")
            res = client.control_claim(owner_id=owner_id)
            raw_tok = str(res.get("leaseToken") or "").strip()
            self._record_sensitive(raw_tok)
            extra = [conn.token] + ([raw_tok] if raw_tok else [])
            out = {k: v for k, v in res.items() if k != "leaseToken"}
            if raw_tok:
                handle, _ = _save_private_lease(conn, raw_tok, owner_id=owner_id, payload=res)
                out["leaseHandle"] = handle
                out["leaseStoredPrivately"] = True
            return self._text_tool_result(out, extra_tokens=extra)

        lease_handle = args["lease_handle"].strip()
        lease_token, lease_path = self._resolve_mcp_lease(conn, lease_handle)
        extra = [conn.token, lease_token]
        if op == "renew":
            self._check_cancelled("lease(renew)")
            res = client.control_renew(lease_token)
            out = {k: v for k, v in res.items() if k != "leaseToken"}
            out["leaseHandle"] = lease_handle
            return self._text_tool_result(out, extra_tokens=extra)
        self._check_cancelled("lease(release)")
        res = client.control_release(lease_token)
        if lease_path is not None:
            try:
                lease_path.unlink(missing_ok=True)
            except OSError:
                pass
        out = {k: v for k, v in res.items() if k != "leaseToken"}
        out["leaseHandle"] = lease_handle
        return self._text_tool_result(out, extra_tokens=extra)

    def _tool_reset(self, args: dict[str, Any]) -> dict[str, Any]:
        if args.get("confirm") is not True:
            raise UsageError("cma_reset requires explicit `confirm: true`.", code="confirm_required")
        # Validate target & session identity (expected_pid / expected_start_time) BEFORE applying any reset barrier.
        client, conn = self._resolve_bridge_client(args)
        self._check_cancelled("reset")
        alloc_seq = getattr(self._tls, "allocated_reset_seq", None)
        self._apply_reset_barrier(
            [conn.instance_id, conn.base_url],
            reset_seq=alloc_seq,
        )
        res = client.reset()
        return self._text_tool_result(res, extra_tokens=[conn.token])

    def _tool_guide(self, args: dict[str, Any]) -> dict[str, Any]:
        action = args.get("action", "list")
        if action == "list":
            return self._text_tool_result({"topics": list_guides()})
        if action == "read":
            topic = (args.get("topic") or "").strip()
            if not topic:
                raise UsageError("topic is required when action='read'.", code="invalid_arguments")
            card = get_guide(topic)
            return self._text_tool_result(card["content"])
        if action == "search":
            query = (args.get("query") or "").strip()
            if not query:
                raise UsageError("query is required when action='search'.", code="invalid_arguments")
            return self._text_tool_result(search_guides(query))
        raise UsageError("action must be 'list', 'read', or 'search'.", code="invalid_arguments")

    def _tool_session_status(self, _args: dict[str, Any]) -> dict[str, Any]:
        paths = resolve_paths(repo=self.repo, prism=self.prism, shadow=self.shadow, ensure_shadow=False)
        ctx = get_session_context(paths.repo_root)
        ptr = active_pointer_file(paths)
        stale = get_stale_sessions(paths)
        if not ptr.is_file():
            return self._text_tool_result(
                {
                    "active": False,
                    "sessionId": None,
                    "contextKind": ctx["kind"],
                    "contextKey": ctx["key"],
                    "shadowWorkspace": str(paths.shadow_workspace),
                    "staleSessionCount": len(stale),
                }
            )
        _, state = get_active_session(paths)
        events = read_session_events(state)
        return self._text_tool_result(
            {
                "active": True,
                "sessionId": state.get("sessionId"),
                "agent": state.get("agent"),
                "purpose": state.get("purpose"),
                "startedAtUtc": state.get("startedAtUtc"),
                "directory": state.get("sessionDirectory"),
                "eventCount": len(events),
                "contextKind": ctx["kind"],
                "contextKey": ctx["key"],
                "shadowWorkspace": str(paths.shadow_workspace),
                "evidenceRoot": str(evidence_root(paths)),
                "staleSessionCount": len(stale),
            }
        )

    def _tool_session_event(self, args: dict[str, Any]) -> dict[str, Any]:
        ev_type = args["type"].strip()
        message = args["message"].strip()
        if not message:
            raise UsageError("message must not be blank.", code="invalid_arguments")
        paths = resolve_paths(repo=self.repo, prism=self.prism, shadow=self.shadow, ensure_shadow=False)
        _, session = get_active_session(paths)
        tokens = self._discovered_tokens()
        self._check_cancelled("session_event")
        ev = write_event(
            paths,
            session,
            ev_type,
            message,
            {
                "reference": (args.get("reference") or "").strip(),
                "details": (args.get("details") or "").strip(),
            },
            extra_tokens=tokens,
        )
        return self._text_tool_result(ev, extra_tokens=tokens)

    def _tool_session_gap(self, args: dict[str, Any]) -> dict[str, Any]:
        actual = args["actual"].strip()
        if not actual:
            raise UsageError("actual must not be blank.", code="invalid_arguments")
        repeat_of = (args.get("repeat_of") or "").strip()
        if repeat_of:
            try:
                uuid.UUID(repeat_of)
            except ValueError as exc:
                raise UsageError("repeat_of must be a valid gap report UUID.", code="invalid_arguments") from exc
        else:
            for req_field in ("task", "phase", "expected"):
                if not (args.get(req_field) or "").strip():
                    raise UsageError(
                        f"New workflow-gap reports require non-blank `{req_field}` (or pass `repeat_of` to inherit from a prior report).",
                        code="invalid_arguments",
                    )
            attempted_list = [a.strip() for a in (args.get("attempted") or []) if a.strip()]
            if not attempted_list:
                raise UsageError(
                    "New workflow-gap reports require a non-empty `attempted` array of CMA routes.",
                    code="invalid_arguments",
                )

        raw_suggested = args.get("suggested")
        if isinstance(raw_suggested, str):
            suggested_list = [raw_suggested.strip()] if raw_suggested.strip() else []
        elif isinstance(raw_suggested, list):
            suggested_list = [s.strip() for s in raw_suggested if isinstance(s, str) and s.strip()]
        else:
            suggested_list = []
        ns = argparse.Namespace(
            repo=self.repo,
            prism=self.prism,
            shadow=self.shadow,
            json=True,
            global_json=True,
            task=(args.get("task") or "").strip(),
            phase=(args.get("phase") or "").strip(),
            expected=(args.get("expected") or "").strip(),
            actual=actual,
            attempted=[a.strip() for a in (args.get("attempted") or []) if a.strip()],
            attempted_json="",
            cma_version=(args.get("cma_version") or "").strip(),
            update_status=(args.get("update_status") or "").strip(),
            category=(args.get("category") or "").strip(),
            workaround=(args.get("workaround") or "").strip(),
            suggested=suggested_list,
            windows_control=(args.get("windows_control") or "").strip(),
            repeat_of=repeat_of,
            evidence=[e.strip() for e in (args.get("evidence") or []) if e.strip()],
            windows=False,
            windows_action="",
            outcome="",
            latest_stable_checked=False,
            submit_gap_id="",
            submit=False,
            draft_submission=False,
            user_approved=False,
            github_repo="",
            log_path="",
            outbox_root="",
        )
        self._check_cancelled("session_gap")
        result, _text, tokens = _execute_gap(ns, extra_tokens=self._discovered_tokens())
        self._record_sensitive(*tokens)
        return self._text_tool_result(result, extra_tokens=tokens)

    # --- Gated Prism lifecycle tools (--allow-lifecycle) ---

    def _require_lifecycle(self) -> None:
        if not self.allow_lifecycle:
            raise SafetyError(
                "Prism lifecycle tools are disabled. Start `cma mcp --allow-lifecycle` only when explicitly authorized.",
                code="lifecycle_disabled",
            )

    def _tool_instance_launch(self, args: dict[str, Any]) -> dict[str, Any]:
        self._require_lifecycle()
        if args.get("confirm") is not True:
            raise UsageError("cma_instance_launch requires explicit `confirm: true`.", code="confirm_required")
        ref = args["instance"].strip()
        if not ref:
            raise UsageError("instance must not be blank.", code="invalid_arguments")
        dry_run = bool(args.get("dry_run", False))
        prism_root, shadow_ws = self._resolve_prism_and_shadow(ensure_shadow=not dry_run)
        inst = resolve_instance(ref, prism_root, shadow_ws)
        all_keys = self._record_entry_target_keys([inst.get("instanceId")])
        self._check_cancelled("instance_launch", target_keys=all_keys)
        res = launch_instance(
            inst,
            prism_root=prism_root,
            shadow_workspace=shadow_ws,
            repo_root=self.repo,
            offline_name=(args.get("offline_name") or "").strip(),
            server=(args.get("server") or "").strip(),
            wait_seconds=int(args.get("wait_seconds", 0)),
            dry_run=dry_run,
            cancel_event=self._current_cancel_event(),
        )
        return self._text_tool_result(res)

    def _tool_instance_ready(self, args: dict[str, Any]) -> dict[str, Any]:
        self._require_lifecycle()
        if args.get("confirm") is not True:
            raise UsageError("cma_instance_ready requires explicit `confirm: true`.", code="confirm_required")
        ref = args["instance"].strip()
        if not ref:
            raise UsageError("instance must not be blank.", code="invalid_arguments")
        prism_root, shadow_ws = self._resolve_prism_and_shadow(ensure_shadow=True)
        inst = resolve_instance(ref, prism_root, shadow_ws)
        all_keys = self._record_entry_target_keys([inst.get("instanceId")])
        self._check_cancelled("instance_ready", target_keys=all_keys)
        res = _ready_instance(
            inst,
            prism_root=prism_root,
            shadow_workspace=shadow_ws,
            repo_root=self.repo,
            menu_only=bool(args.get("menu_only", False)),
            world_name=(args.get("world_name") or "").strip(),
            world_folder_id=(args.get("world_folder_id") or "").strip(),
            world_index=args.get("world_index"),
            timeout_seconds=int(args.get("timeout_seconds", 300)),
            skip_observe=bool(args.get("no_observe", False)),
            cancel_event=self._current_cancel_event(),
        )
        return self._text_tool_result(res)

    def _tool_instance_quit(self, args: dict[str, Any]) -> dict[str, Any]:
        self._require_lifecycle()
        if args.get("confirm") is not True:
            raise UsageError("cma_instance_quit requires explicit `confirm: true`.", code="confirm_required")
        ref = args["instance"].strip()
        if not ref:
            raise UsageError("instance must not be blank.", code="invalid_arguments")
        expected_start = self._validate_optional_expected_start_time(args)
        expected_pid = args.get("expected_pid")
        prism_root, shadow_ws = self._resolve_prism_and_shadow()
        inst = resolve_instance(ref, prism_root, shadow_ws)
        all_keys = self._record_entry_target_keys([inst.get("instanceId")])
        self._check_cancelled("instance_quit", target_keys=all_keys)
        res = quit_instance(
            inst,
            prism_root=prism_root,
            shadow_workspace=shadow_ws,
            timeout_seconds=int(args.get("timeout_seconds", 60)),
            expected_pid=int(expected_pid) if expected_pid is not None else 0,
            expected_start_time=expected_start,
            cancel_event=self._current_cancel_event(),
        )
        return self._text_tool_result(res)

    # --- Resources ---

    def _list_resources(self) -> list[dict[str, Any]]:
        resources: list[dict[str, Any]] = [
            {
                "uri": "cma://instances",
                "name": "Prism Instances",
                "description": "Redacted list of discovered Prism Launcher instances and bridge ports.",
                "mimeType": "application/json",
            },
            {
                "uri": "cma://guides",
                "name": "CMA Topic Guides Index",
                "description": "Index of all built-in offline CMA reference cards.",
                "mimeType": "application/json",
            },
            {
                "uri": "cma://protocol/editions",
                "name": "CMA Protocol Editions Manifest",
                "description": "Supported CMA editions and golden action counts (protocol/manifest.json).",
                "mimeType": "application/json",
            },
        ]
        for topic in TOPIC_ORDER:
            card = get_guide(topic)
            resources.append(
                {
                    "uri": f"cma://guides/{topic}",
                    "name": f"CMA Guide: {topic}",
                    "description": card["summary"],
                    "mimeType": "text/markdown",
                }
            )
        return resources

    def _list_resource_templates(self) -> list[dict[str, Any]]:
        return [
            {
                "uriTemplate": "cma://instances/{instance_id}/status",
                "name": "Instance Bridge Status",
                "description": "Live /v1/health and /v1/status for a running CMA instance.",
                "mimeType": "application/json",
            },
            {
                "uriTemplate": "cma://instances/{instance_id}/actions",
                "name": "Instance Action Index",
                "description": "Live /v1/actions catalog for a running CMA instance.",
                "mimeType": "application/json",
            },
            {
                "uriTemplate": "cma://instances/{instance_id}/observation/latest",
                "name": "Instance Latest Observation",
                "description": "Latest observation JSON metadata (frameId, screenEpoch, widgets, PlayerSafety).",
                "mimeType": "application/json",
            },
            {
                "uriTemplate": "cma://guides/{topic}",
                "name": "CMA Guide Topic",
                "description": "Built-in concise CMA topic card (Markdown).",
                "mimeType": "text/markdown",
            },
            {
                "uriTemplate": "cma://protocol/editions/{edition}",
                "name": "Offline Golden Action Catalog",
                "description": "Exported golden protocol/actions-<edition>.json schema catalog.",
                "mimeType": "application/json",
            },
        ]

    def _read_resource(self, uri: str) -> dict[str, Any]:
        raw_uri = (uri or "").strip()
        parsed = urllib.parse.urlparse(raw_uri)
        if parsed.scheme != "cma":
            raise UsageError("Unsupported resource URI scheme; expected `cma://...`.")
        if parsed.query or parsed.fragment or parsed.params:
            raise UsageError("Resource URIs must not contain query parameters or fragments.")
        host = parsed.netloc.lower()
        parts = [urllib.parse.unquote(p) for p in parsed.path.split("/") if p]

        if host == "guides":
            if not parts:
                return {
                    "contents": [
                        {
                            "uri": "cma://guides",
                            "mimeType": "application/json",
                            "text": self._redact_result_text({"topics": list_guides()}),
                        }
                    ]
                }
            if len(parts) == 1:
                card = get_guide(parts[0])
                canonical = f"cma://guides/{urllib.parse.quote(card['topic'], safe='')}"
                return {
                    "contents": [
                        {
                            "uri": canonical,
                            "mimeType": "text/markdown",
                            "text": self._redact_result_text(card["content"]),
                        }
                    ]
                }

        if host == "protocol" and parts and parts[0] == "editions":
            if len(parts) == 1:
                _, manifest = load_protocol_manifest(self.repo)
                return {
                    "contents": [
                        {
                            "uri": "cma://protocol/editions",
                            "mimeType": "application/json",
                            "text": self._redact_result_text(manifest),
                        }
                    ]
                }
            if len(parts) == 2:
                cat = load_offline_catalog(parts[1], repo=self.repo)
                canonical = f"cma://protocol/editions/{urllib.parse.quote(str(cat['edition']), safe='')}"
                return {
                    "contents": [
                        {
                            "uri": canonical,
                            "mimeType": "application/json",
                            "text": self._redact_result_text(cat),
                        }
                    ]
                }

        if host == "instances":
            if not parts:
                res = self._tool_instances({})
                return {
                    "contents": [
                        {
                            "uri": "cma://instances",
                            "mimeType": "application/json",
                            "text": res["content"][0]["text"],
                        }
                    ]
                }
            inst_id = parts[0]
            enc_id = urllib.parse.quote(inst_id, safe="")
            if len(parts) == 2 and parts[1] == "status":
                res = self._tool_status({"instance": inst_id})
                return {
                    "contents": [
                        {
                            "uri": f"cma://instances/{enc_id}/status",
                            "mimeType": "application/json",
                            "text": res["content"][0]["text"],
                        }
                    ]
                }
            if len(parts) == 2 and parts[1] == "actions":
                res = self._tool_actions_list({"instance": inst_id})
                return {
                    "contents": [
                        {
                            "uri": f"cma://instances/{enc_id}/actions",
                            "mimeType": "application/json",
                            "text": res["content"][0]["text"],
                        }
                    ]
                }
            if len(parts) == 3 and parts[1] == "observation" and parts[2] == "latest":
                res = self._tool_observe({"instance": inst_id, "include_image": False})
                return {
                    "contents": [
                        {
                            "uri": f"cma://instances/{enc_id}/observation/latest",
                            "mimeType": "application/json",
                            "text": res["content"][0]["text"],
                        }
                    ]
                }

        raise UsageError("Unknown CMA resource URI.")

    # --- Prompts ---

    def _list_prompts(self) -> list[dict[str, Any]]:
        return [
            {
                "name": "cma_preflight",
                "description": "Preflight checklist: discover instances, check bridge status & safety guide, and fetch live action index before acting.",
                "arguments": [
                    {"name": "instance", "description": "Optional Prism instance ID or name.", "required": False},
                ],
            },
            {
                "name": "cma_inspect_scene",
                "description": "Capture and inspect the current Minecraft scene with fresh screenEpoch, PlayerSafety state, and optional screenshot image.",
                "arguments": [
                    {"name": "instance", "description": "Optional Prism instance ID or name.", "required": False},
                    {"name": "include_image", "description": "Set 'true' to attach inline JPEG image.", "required": False},
                ],
            },
            {
                "name": "cma_plan_batch",
                "description": "Author and submit a single native CMA plan or command batch instead of one action per model turn.",
                "arguments": [
                    {"name": "goal", "description": "In-game task or setup to perform.", "required": True},
                    {"name": "instance", "description": "Optional Prism instance ID or name.", "required": False},
                ],
            },
        ]

    def _sanitize_prompt_arg(self, raw: Any, *, field_name: str, strip_newlines: bool = True) -> str:
        if raw is None:
            return ""
        if not isinstance(raw, str):
            raise UsageError(f"Prompt argument '{field_name}' must be a string.")
        val = raw.strip()
        if strip_newlines:
            val = _CTRL_CHARS_RE.sub(" ", val).strip()
        return redact_text(val, extra_tokens=self._discovered_tokens())

    def _get_prompt(self, name: str, arguments: dict[str, Any]) -> dict[str, Any]:
        inst_raw = arguments.get("instance")
        inst = self._sanitize_prompt_arg(inst_raw, field_name="instance") if inst_raw is not None else ""
        if not inst:
            inst = self._sanitize_prompt_arg(self.default_instance or "<instance>", field_name="instance")
        if name == "cma_preflight":
            text = (
                f"Perform a CMA preflight for target `{inst}`:\n"
                "1. Read `cma://guides/safety` (or call `cma_guide(action='read', topic='safety')`).\n"
                "2. Call `cma_instances` and `cma_status` to verify running state, armed flag, multiplayer gate, and PlayerSafety.\n"
                "3. Call `cma_actions_list` against the live bridge before choosing actions (never guess schemas from another edition).\n"
                "4. File any encountered CMA capability gap via `cma_session_gap` promptly."
            )
            return {
                "description": "CMA preflight workflow",
                "messages": [{"role": "user", "content": {"type": "text", "text": self._redact_result_text(text)}}],
            }
        if name == "cma_inspect_scene":
            inc_raw = self._sanitize_prompt_arg(arguments.get("include_image"), field_name="include_image") or "true"
            inc = inc_raw.lower() in {"true", "1", "yes"}
            text = (
                f"Inspect the current scene on `{inst}`:\n"
                f"1. Call `cma_observe(instance='{inst}', capture=true, include_image={str(inc).lower()})`.\n"
                "2. Check `screenEpoch`, visible widgets, and `PlayerSafety` (`overVoid`, `alive`, `onGround`).\n"
                "3. Only rely on semantic widget/slot IDs and fresh `screenEpoch` values for any follow-up GUI click."
            )
            return {
                "description": "CMA scene inspection workflow",
                "messages": [{"role": "user", "content": {"type": "text", "text": self._redact_result_text(text)}}],
            }
        if name == "cma_plan_batch":
            goal = self._sanitize_prompt_arg(arguments.get("goal"), field_name="goal", strip_newlines=False)
            if not goal:
                raise UsageError("goal argument is required for prompt cma_plan_batch.")
            text = (
                f"Execute the following goal on `{inst}` using a batched native CMA plan rather than 1-action-per-turn:\n"
                f"Goal: {goal}\n"
                "1. Check `cma_action_schema` for each action you plan to include.\n"
                "2. Read `cma://guides/plans` for 64 KiB payload limits, `retry.allowMutating`, and guaranteed `cleanup`.\n"
                "3. Submit via `cma_plan_run` (or `cma_plan_commands` for slash-command batches) and inspect the terminal result."
            )
            return {
                "description": "CMA batched native plan workflow",
                "messages": [{"role": "user", "content": {"type": "text", "text": self._redact_result_text(text)}}],
            }
        raise UsageError(f"Unknown prompt: {name}")

    # --- JSON-RPC 2.0 dispatcher ---

    def _validate_initialize_params(self, params: dict[str, Any]) -> str:
        proto = params.get("protocolVersion")
        if not isinstance(proto, str) or not proto.strip():
            raise UsageError("initialize requires a non-empty string `protocolVersion`.")
        caps = params.get("capabilities")
        if not isinstance(caps, dict):
            raise UsageError("initialize requires an object `capabilities`.")
        cinfo = params.get("clientInfo")
        if not isinstance(cinfo, dict):
            raise UsageError("initialize requires an object `clientInfo`.")
        cname = cinfo.get("name")
        cver = cinfo.get("version")
        if not isinstance(cname, str) or not cname.strip() or not isinstance(cver, str) or not cver.strip():
            raise UsageError("initialize `clientInfo` requires non-empty strings `name` and `version`.")
        req_ver = proto.strip()
        return req_ver if req_ver in SUPPORTED_PROTOCOL_VERSIONS else DEFAULT_PROTOCOL_VERSION

    def _handle_notification(
        self,
        method: str,
        params: dict[str, Any],
        *,
        work_pool: _BoundedDaemonPool | None = None,
        reset_pool: _BoundedDaemonPool | None = None,
    ) -> None:
        if method == "notifications/initialized":
            if self._lifecycle_state == "awaiting_initialized":
                self._lifecycle_state = "ready"
            return
        if method == "notifications/cancelled":
            target_id = params.get("requestId")
            if _is_valid_jsonrpc_id(target_id):
                with self._inflight_lock:
                    entry = self._inflight.get(target_id)
                if entry is not None:
                    entry.cancel_event.set()
                    entry.abort_event.set()
                    handle = entry.handle
                    if handle is not None:
                        pool = (reset_pool if entry.priority else work_pool) or self._last_work_pool
                        if pool is not None:
                            pool.cancel(handle)

    def handle_message(
        self,
        msg: Any,
        *,
        in_batch: bool = False,
        cancel_event: threading.Event | None = None,
        abort_event: threading.Event | None = None,
        admitted_reset_seq: int | None = None,
        target_key: str | None = None,
        allocated_reset_seq: int | None = None,
        inflight_entry: _InflightEntry | None = None,
        work_pool: _BoundedDaemonPool | None = None,
        reset_pool: _BoundedDaemonPool | None = None,
    ) -> dict[str, Any] | None:
        if not isinstance(msg, dict) or msg.get("jsonrpc") != "2.0" or not isinstance(msg.get("method"), str) or not msg["method"].strip():
            raw_id = msg.get("id") if isinstance(msg, dict) else None
            safe_id = raw_id if _is_valid_jsonrpc_id(raw_id) else None
            return self._jsonrpc_error(safe_id, _JSONRPC_INVALID_REQUEST, "Invalid JSON-RPC 2.0 request.")

        method = msg["method"]
        has_id = "id" in msg
        req_id = msg.get("id")
        if has_id and not _is_valid_jsonrpc_id(req_id):
            return self._jsonrpc_error(None, _JSONRPC_INVALID_REQUEST, "Invalid JSON-RPC 2.0 request id (must be string or integer).")

        params = msg.get("params")
        if params is None:
            params = {}
        if not isinstance(params, dict):
            if not has_id:
                return None
            return self._jsonrpc_error(req_id, _JSONRPC_INVALID_PARAMS, "Request params must be a JSON object.")

        # Notifications are distinguished strictly by absence of `id`.
        if not has_id:
            self._handle_notification(method, params, work_pool=work_pool, reset_pool=reset_pool)
            return None

        self._begin_call_context(
            cancel_event=cancel_event,
            abort_event=abort_event,
            admitted_reset_seq=admitted_reset_seq,
            target_key=target_key,
            allocated_reset_seq=allocated_reset_seq,
            inflight_entry=inflight_entry,
        )
        try:
            if cancel_event is not None and cancel_event.is_set():
                return None

            if method == "ping":
                return self._jsonrpc_ok(req_id, {})

            if method == "initialize":
                if in_batch:
                    return self._jsonrpc_error(req_id, _JSONRPC_INVALID_REQUEST, "initialize must not be sent inside a JSON-RPC batch.")
                if self._lifecycle_state != "uninitialized":
                    return self._jsonrpc_error(req_id, _JSONRPC_INVALID_REQUEST, "Server is already initialized.")
                self.protocol_version = self._validate_initialize_params(params)
                self._lifecycle_state = "awaiting_initialized"
                return self._jsonrpc_ok(
                    req_id,
                    {
                        "protocolVersion": self.protocol_version,
                        "capabilities": {
                            "tools": {"listChanged": False},
                            "resources": {"subscribe": False, "listChanged": False},
                            "prompts": {"listChanged": False},
                        },
                        "serverInfo": {"name": "cma", "version": __version__},
                    },
                )

            if method.startswith("notifications/"):
                return self._jsonrpc_error(req_id, _JSONRPC_METHOD_NOT_FOUND, f"Unsupported MCP method: {method}")

            if self._lifecycle_state == "uninitialized":
                return self._jsonrpc_error(req_id, _JSONRPC_INVALID_REQUEST, "Server not initialized; call `initialize` first.")
            if self._lifecycle_state == "awaiting_initialized":
                return self._jsonrpc_error(
                    req_id,
                    _JSONRPC_INVALID_REQUEST,
                    "Server awaiting `notifications/initialized` before handling operational requests.",
                )

            if method == "tools/list":
                return self._jsonrpc_ok(req_id, {"tools": self._tool_defs})
            if method == "tools/call":
                raw_name = params.get("name")
                if not isinstance(raw_name, str) or not raw_name.strip():
                    return self._jsonrpc_error(req_id, _JSONRPC_INVALID_PARAMS, "tools/call requires a non-empty string `name`.")
                name = raw_name.strip()
                tool_args = params.get("arguments")
                if tool_args is None:
                    tool_args = {}
                if not isinstance(tool_args, dict):
                    return self._jsonrpc_error(req_id, _JSONRPC_INVALID_PARAMS, "tools/call `arguments` must be an object.")
                handler = self._tool_handlers.get(name)
                if handler is None:
                    if name in _LIFECYCLE_TOOL_NAMES:
                        return self._jsonrpc_ok(
                            req_id,
                            self._error_tool_result(
                                SafetyError(
                                    f"Tool '{name}' is gated behind `cma mcp --allow-lifecycle` and is disabled in this session.",
                                    code="lifecycle_disabled",
                                )
                            ),
                        )
                    return self._jsonrpc_error(req_id, _JSONRPC_INVALID_PARAMS, f"Unknown MCP tool: {name}")
                if cancel_event is not None and cancel_event.is_set():
                    return None
                try:
                    _assert_finite_numbers(tool_args, path=name)
                    _validate_against_schema(tool_args, self._tool_schemas[name], path=name)
                    if cancel_event is not None and cancel_event.is_set():
                        return None
                    if self._is_mutating_tool_call(msg):
                        req_key = target_key or self._extract_request_target_key(tool_args)
                        self._check_reset_barrier([req_key], operation=name)
                    if inflight_entry is not None:
                        with self._inflight_lock:
                            if inflight_entry.reset_superseded:
                                raise self._make_reset_error(name, aborted=inflight_entry.reset_aborted)
                            inflight_entry.started = True
                    result = handler(tool_args)
                except BridgeError as exc:
                    if exc.error_code == "cancelled" and cancel_event is not None and cancel_event.is_set():
                        return None
                    if exc.error_code == "cancelled" and self._is_reset_superseded_current():
                        result = self._error_tool_result(
                            self._make_reset_error(name, aborted=self._is_reset_aborted_current())
                        )
                    else:
                        result = self._error_tool_result(exc)
                except Exception as exc:
                    if cancel_event is not None and cancel_event.is_set():
                        return None
                    result = self._error_tool_result(exc)
                if cancel_event is not None and cancel_event.is_set():
                    return None
                return self._jsonrpc_ok(req_id, result)
            if method == "resources/list":
                return self._jsonrpc_ok(req_id, {"resources": self._list_resources()})
            if method == "resources/templates/list":
                return self._jsonrpc_ok(req_id, {"resourceTemplates": self._list_resource_templates()})
            if method == "resources/read":
                uri = params.get("uri")
                if not isinstance(uri, str) or not uri.strip():
                    return self._jsonrpc_error(req_id, _JSONRPC_INVALID_PARAMS, "resources/read requires a non-empty string `uri`.")
                if cancel_event is not None and cancel_event.is_set():
                    return None
                res_obj = self._read_resource(uri)
                if cancel_event is not None and cancel_event.is_set():
                    return None
                return self._jsonrpc_ok(req_id, res_obj)
            if method == "prompts/list":
                return self._jsonrpc_ok(req_id, {"prompts": self._list_prompts()})
            if method == "prompts/get":
                pname = params.get("name")
                pargs = params.get("arguments")
                if pargs is None:
                    pargs = {}
                if not isinstance(pname, str) or not pname.strip() or not isinstance(pargs, dict):
                    return self._jsonrpc_error(req_id, _JSONRPC_INVALID_PARAMS, "prompts/get requires string `name` and object `arguments`.")
                return self._jsonrpc_ok(req_id, self._get_prompt(pname.strip(), pargs))

            return self._jsonrpc_error(req_id, _JSONRPC_METHOD_NOT_FOUND, f"Unsupported MCP method: {method}")
        except UsageError as exc:
            return self._jsonrpc_error(req_id, _JSONRPC_INVALID_PARAMS, str(exc))
        except Exception as exc:
            if cancel_event is not None and cancel_event.is_set():
                return None
            return self._jsonrpc_error(req_id, _JSONRPC_INTERNAL_ERROR, str(exc))
        finally:
            self._end_call_context()

    def handle_payload(self, decoded: Any) -> dict[str, Any] | list[dict[str, Any]] | None:
        """Handle a decoded JSON-RPC 2.0 single object or batch array."""
        if isinstance(decoded, list):
            if self._lifecycle_state != "uninitialized" and self.protocol_version == "2024-11-05":
                return self._jsonrpc_error(
                    None,
                    _JSONRPC_INVALID_REQUEST,
                    "JSON-RPC batches are not supported under negotiated protocolVersion 2024-11-05.",
                )
            if not decoded:
                return self._jsonrpc_error(None, _JSONRPC_INVALID_REQUEST, "Empty JSON-RPC batch is invalid.")
            if len(decoded) > self.max_batch_size:
                return self._jsonrpc_error(
                    None,
                    _JSONRPC_INVALID_REQUEST,
                    f"JSON-RPC batch size ({len(decoded)}) exceeds maximum allowed ({self.max_batch_size}).",
                )
            responses: list[dict[str, Any]] = []
            total_bytes = 2
            eff_budget = min(self.max_batch_response_bytes, self.max_total_batch_response_bytes)
            for item in decoded:
                resp = self.handle_message(item, in_batch=True)
                if resp is not None:
                    encoded_len = len(json.dumps(resp, ensure_ascii=True, separators=(",", ":"), allow_nan=False).encode("ascii")) + 1
                    if total_bytes + encoded_len > eff_budget:
                        return self._jsonrpc_error(
                            None,
                            _JSONRPC_INTERNAL_ERROR,
                            f"JSON-RPC batch aggregate response exceeded maximum allowed size ({eff_budget} bytes).",
                        )
                    total_bytes += encoded_len
                    responses.append(resp)
            return responses if responses else None
        return self.handle_message(decoded, in_batch=False)

    def _jsonrpc_ok(self, req_id: Any, result: dict[str, Any]) -> dict[str, Any]:
        return {"jsonrpc": "2.0", "id": req_id, "result": result}

    def _jsonrpc_error(self, req_id: Any, code: int, message: str) -> dict[str, Any]:
        safe_id = req_id if _is_valid_jsonrpc_id(req_id) else None
        safe_msg = redact_text(message, extra_tokens=self._discovered_tokens())
        return {
            "jsonrpc": "2.0",
            "id": safe_id,
            "error": {"code": int(code), "message": safe_msg},
        }

    def _write_json_frame(self, out_stream: Any, payload: dict[str, Any] | list[dict[str, Any]]) -> None:
        line = json.dumps(payload, ensure_ascii=True, separators=(",", ":"), allow_nan=False) + "\n"
        with self._write_lock:
            if hasattr(out_stream, "write"):
                if isinstance(out_stream, io.TextIOBase) or hasattr(out_stream, "encoding"):
                    out_stream.write(line)
                else:
                    out_stream.write(line.encode("ascii"))
                out_stream.flush()

    def _should_dispatch_async(self, msg: Any) -> bool:
        if not isinstance(msg, dict):
            return False
        if "id" not in msg or not _is_valid_jsonrpc_id(msg.get("id")):
            return False
        method = msg.get("method")
        if not isinstance(method, str):
            return False
        return self._lifecycle_state == "ready" and method in {"tools/call", "resources/read"}

    def _is_priority_reset_request(self, msg: Any) -> bool:
        if not isinstance(msg, dict) or msg.get("method") != "tools/call":
            return False
        params = msg.get("params")
        if not isinstance(params, dict):
            return False
        name = params.get("name")
        return isinstance(name, str) and name.strip() == "cma_reset"

    def _is_priority_request(self, msg: Any) -> bool:
        """Route emergency safety operations (`cma_reset` and `cma_auth_arm(action='disarm')`) on the priority lane."""
        if not isinstance(msg, dict) or msg.get("method") != "tools/call":
            return False
        params = msg.get("params")
        if not isinstance(params, dict):
            return False
        name = params.get("name")
        if not isinstance(name, str):
            return False
        tool_name = name.strip()
        if tool_name == "cma_reset":
            return True
        if tool_name == "cma_auth_arm":
            args = params.get("arguments")
            if isinstance(args, dict) and args.get("action") == "disarm":
                return True
        return False

    def _is_confirmed_reset_request(self, msg: Any) -> bool:
        if not self._is_priority_reset_request(msg):
            return False
        params = msg.get("params")
        args = params.get("arguments") if isinstance(params, dict) else None
        return isinstance(args, dict) and args.get("confirm") is True

    def _reset_superseded_response(
        self,
        req_id: str | int,
        msg: dict[str, Any],
        *,
        aborted: bool = False,
    ) -> dict[str, Any]:
        params = msg.get("params") if isinstance(msg.get("params"), dict) else {}
        tool_name = str(params.get("name") or "request").strip() or "request"
        return self._jsonrpc_ok(
            req_id,
            self._error_tool_result(self._make_reset_error(tool_name, aborted=aborted)),
        )

    def serve_stdio(
        self,
        stdin: BinaryIO | TextIO | None = None,
        stdout: BinaryIO | TextIO | None = None,
    ) -> int:
        # Use raw binary buffers on real stdio so Windows cp1252 NEVER corrupts UTF-8 frames.
        if stdin is None:
            in_bin: BinaryIO | None = getattr(sys.stdin, "buffer", None)
            in_txt: TextIO | None = None if in_bin is not None else sys.stdin
        elif isinstance(stdin, io.TextIOBase) or hasattr(stdin, "encoding"):
            in_bin = None
            in_txt = stdin  # type: ignore[assignment]
        else:
            in_bin = stdin  # type: ignore[assignment]
            in_txt = None

        if stdout is None:
            out_stream: Any = getattr(sys.stdout, "buffer", sys.stdout)
        else:
            out_stream = stdout

        work_pool = _BoundedDaemonPool(
            max_workers=min(_MAX_STDIO_WORKERS, self.max_outstanding_requests),
            max_outstanding=self.max_outstanding_requests,
            thread_name_prefix="cma-mcp",
        )
        reset_pool = _BoundedDaemonPool(
            max_workers=min(_MAX_RESET_WORKERS, _MAX_PRIORITY_OUTSTANDING),
            max_outstanding=_MAX_PRIORITY_OUTSTANDING,
            thread_name_prefix="cma-mcp-reset",
        )
        self._last_work_pool = work_pool
        shutting_down = threading.Event()

        def _cleanup_worker_entry(rid: str | int, entry: _InflightEntry, *, release_id: bool) -> None:
            with self._inflight_lock:
                if self._inflight.get(rid) is entry:
                    self._inflight.pop(rid, None)
                if release_id:
                    self._active_ids.discard(rid)

        def _make_inflight_entry(msg: dict[str, Any], is_priority: bool) -> _InflightEntry:
            params = msg.get("params") if isinstance(msg.get("params"), dict) else {}
            tool_args = params.get("arguments") if isinstance(params.get("arguments"), dict) else {}
            is_mut = self._is_mutating_tool_call(msg)
            tkey = self._extract_request_target_key(tool_args) if (is_mut or is_priority) else None
            # Never apply the reset barrier at raw admission before schema & identity validation.
            # Only reserve a monotonic sequence number so a validated reset supersedes strictly older work.
            with self._reset_lock:
                cur_seq = self._reset_seq
                alloc_seq: int | None = None
                if self._is_confirmed_reset_request(msg):
                    self._reset_seq += 1
                    alloc_seq = self._reset_seq
            return _InflightEntry(
                cancel_event=threading.Event(),
                abort_event=threading.Event(),
                priority=is_priority,
                is_mutation=is_mut,
                admitted_reset_seq=cur_seq,
                target_key=tkey,
                target_keys={tkey} if tkey else set(),
                allocated_reset_seq=alloc_seq,
            )

        def _dispatch_single_async(msg: dict[str, Any]) -> None:
            req_id = msg["id"]
            is_priority = self._is_priority_request(msg)
            with self._inflight_lock:
                is_dup = req_id in self._active_ids
                if not is_dup:
                    self._active_ids.add(req_id)
            if is_dup:
                self._write_json_frame(
                    out_stream,
                    self._jsonrpc_error(
                        None,
                        _JSONRPC_INVALID_REQUEST,
                        f"Duplicate active JSON-RPC request id: {req_id!r}.",
                    ),
                )
                return
            entry = _make_inflight_entry(msg, is_priority)
            with self._inflight_lock:
                self._inflight[req_id] = entry

            def _worker(m: dict[str, Any] = msg, ent: _InflightEntry = entry) -> dict[str, Any] | None:
                if ent.cancel_event.is_set() or shutting_down.is_set():
                    return None
                with self._inflight_lock:
                    superseded = ent.reset_superseded
                    aborted = ent.reset_aborted or ent.started
                if superseded:
                    return self._reset_superseded_response(m["id"], m, aborted=aborted)
                return self.handle_message(
                    m,
                    in_batch=False,
                    cancel_event=ent.cancel_event,
                    abort_event=ent.abort_event,
                    admitted_reset_seq=ent.admitted_reset_seq if ent.is_mutation else None,
                    target_key=ent.target_key,
                    allocated_reset_seq=ent.allocated_reset_seq,
                    inflight_entry=ent,
                    work_pool=work_pool,
                    reset_pool=reset_pool,
                )

            def _on_done(h: _WorkHandle, rid: str | int = req_id, ent: _InflightEntry = entry, m: dict[str, Any] = msg) -> None:
                try:
                    if ent.cancel_event.is_set() or shutting_down.is_set():
                        return
                    with self._inflight_lock:
                        superseded = ent.reset_superseded
                        aborted = ent.reset_aborted or ent.started
                    if superseded:
                        self._write_json_frame(out_stream, self._reset_superseded_response(rid, m, aborted=aborted))
                        return
                    if h.cancelled():
                        return
                    try:
                        resp = h.result()
                    except KeyboardInterrupt:
                        raise
                    except BaseException as exc:
                        if not ent.cancel_event.is_set() and not shutting_down.is_set():
                            try:
                                self._write_json_frame(
                                    out_stream,
                                    self._jsonrpc_error(
                                        rid,
                                        _JSONRPC_INTERNAL_ERROR,
                                        f"Internal server error ({type(exc).__name__})",
                                    ),
                                )
                            except Exception:
                                pass
                        return
                    if resp is not None and not ent.cancel_event.is_set() and not shutting_down.is_set():
                        try:
                            self._write_json_frame(out_stream, resp)
                        except Exception as exc:
                            self._write_json_frame(
                                out_stream,
                                self._jsonrpc_error(rid, _JSONRPC_INTERNAL_ERROR, str(exc)),
                            )
                finally:
                    _cleanup_worker_entry(rid, ent, release_id=True)

            target_pool = reset_pool if is_priority else work_pool
            cap = _MAX_PRIORITY_OUTSTANDING if is_priority else self.max_outstanding_requests
            handle = target_pool.submit(_worker, _on_done)
            if handle is None:
                _cleanup_worker_entry(req_id, entry, release_id=True)
                self._write_json_frame(
                    out_stream,
                    self._jsonrpc_error(
                        req_id,
                        _JSONRPC_INVALID_REQUEST,
                        f"Server busy: maximum outstanding requests ({cap}) exceeded.",
                    ),
                )
                return
            with self._inflight_lock:
                entry.handle = handle
                should_cancel = entry.cancel_event.is_set() or entry.reset_superseded
            if should_cancel:
                target_pool.cancel(handle)

        def _dispatch_batch(items: list[Any]) -> None:
            if self._lifecycle_state != "uninitialized" and self.protocol_version == "2024-11-05":
                self._write_json_frame(
                    out_stream,
                    self._jsonrpc_error(
                        None,
                        _JSONRPC_INVALID_REQUEST,
                        "JSON-RPC batches are not supported under negotiated protocolVersion 2024-11-05.",
                    ),
                )
                return
            if not items:
                self._write_json_frame(
                    out_stream,
                    self._jsonrpc_error(None, _JSONRPC_INVALID_REQUEST, "Empty JSON-RPC batch is invalid."),
                )
                return
            if len(items) > self.max_batch_size:
                self._write_json_frame(
                    out_stream,
                    self._jsonrpc_error(
                        None,
                        _JSONRPC_INVALID_REQUEST,
                        f"JSON-RPC batch size ({len(items)}) exceeds maximum allowed ({self.max_batch_size}).",
                    ),
                )
                return

            slots: list[dict[str, Any] | None] = [None] * len(items)
            batch_lock = threading.Lock()
            remaining = [1]  # sentinel decremented after submission loop
            batch_bytes = [2]  # []
            retained_for_batch = [0]
            batch_overflowed = [False]
            batch_aborted = [False]
            batch_overflow_reason = [
                f"JSON-RPC batch aggregate response exceeded maximum allowed size ({self.max_batch_response_bytes} bytes)."
            ]
            reserved_batch_ids: list[str | int] = []
            async_members: list[tuple[_BoundedDaemonPool, _InflightEntry]] = []

            def _release_batch_budget_locked() -> None:
                held = retained_for_batch[0]
                if held > 0:
                    retained_for_batch[0] = 0
                    with self._batch_budget_lock:
                        self._retained_batch_bytes = max(0, self._retained_batch_bytes - held)

            def _record_slot_locked(slot_i: int, resp: dict[str, Any] | None) -> list[tuple[_BoundedDaemonPool, _InflightEntry]]:
                if resp is None or batch_overflowed[0] or batch_aborted[0]:
                    return []
                try:
                    encoded_len = (
                        len(json.dumps(resp, ensure_ascii=True, separators=(",", ":"), allow_nan=False).encode("ascii")) + 1
                    )
                except Exception as exc:
                    batch_overflowed[0] = True
                    batch_overflow_reason[0] = f"JSON-RPC batch member response serialization failed: {exc}"
                    for i in range(len(slots)):
                        slots[i] = None
                    _release_batch_budget_locked()
                    return list(async_members)
                per_batch_over = (batch_bytes[0] + encoded_len) > self.max_batch_response_bytes
                global_over = False
                if not per_batch_over:
                    with self._batch_budget_lock:
                        if (self._retained_batch_bytes + encoded_len) > self.max_total_batch_response_bytes:
                            global_over = True
                        else:
                            self._retained_batch_bytes += encoded_len
                            retained_for_batch[0] += encoded_len
                if per_batch_over or global_over:
                    batch_overflowed[0] = True
                    if global_over:
                        batch_overflow_reason[0] = (
                            f"JSON-RPC server-wide retained batch response budget ({self.max_total_batch_response_bytes} bytes) exceeded."
                        )
                    for i in range(len(slots)):
                        slots[i] = None
                    _release_batch_budget_locked()
                    return list(async_members)
                batch_bytes[0] += encoded_len
                slots[slot_i] = resp
                return []

            def _cancel_members(members: list[tuple[_BoundedDaemonPool, _InflightEntry]]) -> None:
                for pool, ent in members:
                    ent.cancel_event.set()
                    ent.abort_event.set()
                    if ent.handle is not None:
                        pool.cancel(ent.handle)

            def _maybe_flush_batch() -> None:
                with batch_lock:
                    remaining[0] -= 1
                    if remaining[0] != 0:
                        return
                    aborted = batch_aborted[0]
                    overflowed = batch_overflowed[0]
                    overflow_msg = batch_overflow_reason[0]
                    out = [] if (aborted or overflowed) else [r for r in slots if r is not None]
                    for i in range(len(slots)):
                        slots[i] = None
                    _release_batch_budget_locked()
                try:
                    if not aborted and not shutting_down.is_set():
                        if overflowed:
                            self._write_json_frame(
                                out_stream,
                                self._jsonrpc_error(
                                    None,
                                    _JSONRPC_INTERNAL_ERROR,
                                    overflow_msg,
                                ),
                            )
                        elif out:
                            self._write_json_frame(out_stream, out)
                except Exception as exc:
                    if not shutting_down.is_set():
                        try:
                            self._write_json_frame(
                                out_stream,
                                self._jsonrpc_error(None, _JSONRPC_INTERNAL_ERROR, str(exc)),
                            )
                        except Exception:
                            pass
                finally:
                    with self._inflight_lock:
                        for rid in reserved_batch_ids:
                            self._active_ids.discard(rid)

            try:
                for idx, item in enumerate(items):
                    has_valid_id = isinstance(item, dict) and "id" in item and _is_valid_jsonrpc_id(item.get("id"))
                    cand_id = item["id"] if has_valid_id else None
                    if has_valid_id:
                        with self._inflight_lock:
                            is_dup = cand_id in self._active_ids
                            if not is_dup:
                                self._active_ids.add(cand_id)
                                reserved_batch_ids.append(cand_id)
                        if is_dup:
                            with batch_lock:
                                to_cancel = _record_slot_locked(
                                    idx,
                                    self._jsonrpc_error(
                                        None,
                                        _JSONRPC_INVALID_REQUEST,
                                        f"Duplicate active JSON-RPC request id: {cand_id!r}.",
                                    ),
                                )
                            if to_cancel:
                                _cancel_members(to_cancel)
                            continue

                    with batch_lock:
                        already_overflowed = batch_overflowed[0] or batch_aborted[0]
                    if already_overflowed:
                        continue

                    if self._should_dispatch_async(item):
                        rid = item["id"]
                        is_prio = self._is_priority_request(item)
                        ent = _make_inflight_entry(item, is_prio)
                        with self._inflight_lock:
                            self._inflight[rid] = ent

                        with batch_lock:
                            remaining[0] += 1

                        def _member_worker(m: dict[str, Any] = item, member_ent: _InflightEntry = ent) -> dict[str, Any] | None:
                            if member_ent.cancel_event.is_set() or shutting_down.is_set():
                                return None
                            with self._inflight_lock:
                                superseded = member_ent.reset_superseded
                                aborted = member_ent.reset_aborted or member_ent.started
                            if superseded:
                                return self._reset_superseded_response(m["id"], m, aborted=aborted)
                            return self.handle_message(
                                m,
                                in_batch=True,
                                cancel_event=member_ent.cancel_event,
                                abort_event=member_ent.abort_event,
                                admitted_reset_seq=member_ent.admitted_reset_seq if member_ent.is_mutation else None,
                                target_key=member_ent.target_key,
                                allocated_reset_seq=member_ent.allocated_reset_seq,
                                inflight_entry=member_ent,
                                work_pool=work_pool,
                                reset_pool=reset_pool,
                            )

                        def _member_done(
                            h: _WorkHandle,
                            slot_i: int = idx,
                            member_id: str | int = rid,
                            member_ent: _InflightEntry = ent,
                            m: dict[str, Any] = item,
                        ) -> None:
                            # Worker finished, but batch ID remains reserved in self._active_ids until aggregate delivery!
                            to_cancel_local: list[tuple[_BoundedDaemonPool, _InflightEntry]] = []
                            try:
                                with self._inflight_lock:
                                    superseded = member_ent.reset_superseded
                                    aborted = member_ent.reset_aborted or member_ent.started
                                _cleanup_worker_entry(member_id, member_ent, release_id=False)
                                if not member_ent.cancel_event.is_set() and not shutting_down.is_set():
                                    res: dict[str, Any] | None = None
                                    if superseded:
                                        res = self._reset_superseded_response(member_id, m, aborted=aborted)
                                    elif not h.cancelled():
                                        try:
                                            res = h.result()
                                        except KeyboardInterrupt:
                                            raise
                                        except BaseException as exc:
                                            res = self._jsonrpc_error(
                                                member_id,
                                                _JSONRPC_INTERNAL_ERROR,
                                                f"Internal server error ({type(exc).__name__})",
                                            )
                                    if res is not None and not member_ent.cancel_event.is_set():
                                        with batch_lock:
                                            to_cancel_local = _record_slot_locked(slot_i, res)
                            except KeyboardInterrupt:
                                raise
                            except BaseException as exc:
                                _cleanup_worker_entry(member_id, member_ent, release_id=False)
                                with batch_lock:
                                    if not batch_overflowed[0]:
                                        batch_overflowed[0] = True
                                        batch_overflow_reason[0] = f"JSON-RPC batch member completion failed: {exc}"
                                    for i in range(len(slots)):
                                        slots[i] = None
                                    _release_batch_budget_locked()
                                    to_cancel_local = list(async_members)
                            finally:
                                if to_cancel_local:
                                    _cancel_members(to_cancel_local)
                                _maybe_flush_batch()

                        tpool = reset_pool if is_prio else work_pool
                        cap = _MAX_PRIORITY_OUTSTANDING if is_prio else self.max_outstanding_requests
                        handle = tpool.submit(_member_worker, _member_done)
                        if handle is None:
                            _cleanup_worker_entry(rid, ent, release_id=False)
                            with batch_lock:
                                remaining[0] -= 1
                                to_cancel = _record_slot_locked(
                                    idx,
                                    self._jsonrpc_error(
                                        rid,
                                        _JSONRPC_INVALID_REQUEST,
                                        f"Server busy: maximum outstanding requests ({cap}) exceeded.",
                                    ),
                                )
                            if to_cancel:
                                _cancel_members(to_cancel)
                            continue
                        with batch_lock:
                            async_members.append((tpool, ent))
                            if batch_overflowed[0] or batch_aborted[0]:
                                ent.cancel_event.set()
                                ent.abort_event.set()
                        with self._inflight_lock:
                            ent.handle = handle
                            should_cancel = ent.cancel_event.is_set() or ent.reset_superseded
                        if should_cancel:
                            tpool.cancel(handle)
                    else:
                        sync_resp = self.handle_message(
                            item,
                            in_batch=True,
                            work_pool=work_pool,
                            reset_pool=reset_pool,
                        )
                        with batch_lock:
                            to_cancel = _record_slot_locked(idx, sync_resp)
                        if to_cancel:
                            _cancel_members(to_cancel)
            except BaseException:
                with batch_lock:
                    batch_aborted[0] = True
                    for i in range(len(slots)):
                        slots[i] = None
                    _release_batch_budget_locked()
                    to_cancel_abort = list(async_members)
                if to_cancel_abort:
                    _cancel_members(to_cancel_abort)
                raise
            finally:
                _maybe_flush_batch()

        try:
            while True:
                if in_bin is not None:
                    status, raw_bytes = _read_bounded_frame(in_bin, self.max_frame_bytes)
                    if status == "eof":
                        break
                    if status == "too_large":
                        self._write_json_frame(
                            out_stream,
                            self._jsonrpc_error(
                                None,
                                _JSONRPC_INVALID_REQUEST,
                                f"JSON-RPC frame exceeded maximum size ({self.max_frame_bytes} bytes).",
                            ),
                        )
                        continue
                    stripped_bytes = raw_bytes.strip()
                    if not stripped_bytes:
                        continue
                    try:
                        line = stripped_bytes.decode("utf-8", errors="strict")
                    except UnicodeDecodeError as exc:
                        self._write_json_frame(
                            out_stream,
                            self._jsonrpc_error(None, _JSONRPC_PARSE_ERROR, f"Invalid UTF-8 frame: {exc}"),
                        )
                        continue
                else:
                    assert in_txt is not None
                    status, raw_line = _read_bounded_text_frame(in_txt, self.max_frame_bytes)
                    if status == "eof":
                        break
                    if status == "too_large":
                        self._write_json_frame(
                            out_stream,
                            self._jsonrpc_error(
                                None,
                                _JSONRPC_INVALID_REQUEST,
                                f"JSON-RPC frame exceeded maximum size ({self.max_frame_bytes} bytes).",
                            ),
                        )
                        continue
                    line = raw_line.strip()
                    if not line:
                        continue

                try:
                    decoded = json.loads(
                        line,
                        parse_constant=_reject_non_json_constant,
                        parse_float=_parse_strict_json_float,
                    )
                except (json.JSONDecodeError, ValueError, RecursionError) as exc:
                    self._write_json_frame(
                        out_stream,
                        self._jsonrpc_error(None, _JSONRPC_PARSE_ERROR, f"Invalid JSON: {exc}"),
                    )
                    continue

                try:
                    if isinstance(decoded, list):
                        _dispatch_batch(decoded)
                    elif self._should_dispatch_async(decoded):
                        _dispatch_single_async(decoded)
                    else:
                        sync_id: str | int | None = None
                        if isinstance(decoded, dict) and "id" in decoded and _is_valid_jsonrpc_id(decoded.get("id")):
                            cand = decoded["id"]
                            with self._inflight_lock:
                                is_dup = cand in self._active_ids
                                if not is_dup:
                                    self._active_ids.add(cand)
                                    sync_id = cand
                            if is_dup:
                                self._write_json_frame(
                                    out_stream,
                                    self._jsonrpc_error(
                                        None,
                                        _JSONRPC_INVALID_REQUEST,
                                        f"Duplicate active JSON-RPC request id: {cand!r}.",
                                    ),
                                )
                                continue
                        try:
                            resp = self.handle_message(
                                decoded,
                                in_batch=False,
                                work_pool=work_pool,
                                reset_pool=reset_pool,
                            )
                            if resp is not None:
                                self._write_json_frame(out_stream, resp)
                        finally:
                            if sync_id is not None:
                                with self._inflight_lock:
                                    self._active_ids.discard(sync_id)
                except Exception as exc:
                    self._write_json_frame(
                        out_stream,
                        self._jsonrpc_error(None, _JSONRPC_INTERNAL_ERROR, str(exc)),
                    )
        finally:
            shutting_down.set()
            with self._inflight_lock:
                entries_snap = list(self._inflight.values())
            for ent in entries_snap:
                ent.cancel_event.set()
                ent.abort_event.set()
            work_pool.shutdown(wait_timeout=self._shutdown_timeout)
            reset_pool.shutdown(wait_timeout=min(0.5, self._shutdown_timeout))
            with self._batch_budget_lock:
                self._retained_batch_bytes = 0
            if self._last_work_pool is work_pool:
                self._last_work_pool = None
        return EXIT_OK


# --- Read-only MCP client registration helper (`cma mcp config`) ---


def build_mcp_client_config(
    *,
    repo: str | Path | None = None,
    allow_lifecycle: bool = False,
    default_instance: str | None = None,
    export_root: str | Path | None = None,
) -> dict[str, Any]:
    """Generate copy-paste MCP client registration snippets without modifying any user config files."""
    python_exe = os.path.abspath(sys.executable)
    if repo is not None:
        # Fail explicitly when an explicit checkout path is invalid or unsafe (never silently fall back).
        repo_root = resolve_paths(repo=repo).repo_root
    else:
        try:
            repo_root = resolve_paths(repo=None).repo_root
        except SafetyError:
            raise
        except CmaError as exc:
            if exc.error_code != "repo_not_found":
                raise
            repo_root = Path(__file__).resolve().parent.parent
    shim_path = Path(os.path.abspath(str(repo_root / "cma_cli" / "_shim_entry.py")))
    if not shim_path.is_file():
        raise UsageError(
            f"CMA shim entry point not found at {shim_path}; verify `--repo` points to a CMA checkout.",
            code="shim_not_found",
        )
    shim_entry = str(shim_path)
    args: list[str] = ["-B", shim_entry, "mcp"]
    if allow_lifecycle:
        args.append("--allow-lifecycle")
    if default_instance and default_instance.strip():
        args.append(f"--default-instance={default_instance.strip()}")
    if export_root is not None and str(export_root).strip():
        args.append(f"--export-root={os.path.abspath(str(Path(export_root).expanduser()))}")

    mcp_json = {"mcpServers": {"cma": {"command": python_exe, "args": args}}}
    claude_cmd_parts = ["claude", "mcp", "add", "cma", "--", python_exe, *args]
    codex_toml = (
        "[mcp_servers.cma]\n"
        f"command = {_toml_basic_string(python_exe)}\n"
        f"args = {_toml_string_array(args)}\n"
        "required = false\n"
    )
    win = is_windows()
    claude_cmd_rendered = " ".join(_quote_shell_arg(p, windows=win) for p in claude_cmd_parts)
    claude_shell = "pwsh" if win else "sh"
    claude_shell_note = (
        "Rendered for PowerShell 7+ (pwsh). Legacy Windows PowerShell 5.1 mangles embedded double quotes (\") "
        "when invoking native executables; use `mcpJson` / `codexConfigToml` or PowerShell 7+ (`pwsh`) when "
        "paths or instance names contain double quotes."
        if win
        else "Rendered for POSIX sh/bash/zsh."
    )
    return {
        "serverName": "cma",
        "transport": "stdio",
        "command": python_exe,
        "args": args,
        "allowLifecycle": bool(allow_lifecycle),
        "defaultInstance": (default_instance or "").strip() or None,
        "mcpJson": mcp_json,
        "claudeCliCommand": claude_cmd_parts,
        "claudeCliCommandLine": claude_cmd_rendered,
        "claudeCliShell": claude_shell,
        "claudeCliShellNote": claude_shell_note,
        "codexConfigToml": codex_toml,
        "filesModified": [],
    }


def _cmd_mcp_serve(args: argparse.Namespace) -> int:
    max_img = int(getattr(args, "max_image_bytes", DEFAULT_MAX_IMAGE_BYTES))
    max_dl = int(getattr(args, "max_download_bytes", DEFAULT_MCP_MAX_DOWNLOAD_BYTES))
    max_frame = int(getattr(args, "max_frame_bytes", DEFAULT_MAX_FRAME_BYTES))
    if max_img < 1024:
        raise UsageError("--max-image-bytes must be >= 1024.")
    if max_dl < max_img:
        raise UsageError("--max-download-bytes must be >= --max-image-bytes.")
    if max_frame < 1024:
        raise UsageError("--max-frame-bytes must be >= 1024.")
    server = CmaMcpServer(
        repo=getattr(args, "repo", None),
        prism=getattr(args, "prism", None),
        shadow=getattr(args, "shadow", None),
        default_instance=getattr(args, "default_instance", None),
        allow_lifecycle=bool(getattr(args, "allow_lifecycle", False)),
        max_image_bytes=max_img,
        max_download_bytes=max_dl,
        max_frame_bytes=max_frame,
        export_root=getattr(args, "export_root", None),
    )
    return server.serve_stdio()


def _cmd_mcp_config(args: argparse.Namespace) -> int:
    as_json = bool(getattr(args, "json", False))
    cfg = build_mcp_client_config(
        repo=getattr(args, "repo", None),
        allow_lifecycle=bool(getattr(args, "allow_lifecycle", False)),
        default_instance=getattr(args, "default_instance", None),
        export_root=getattr(args, "export_root", None),
    )
    client = str(getattr(args, "client", "all") or "all").lower()
    if client == "json":
        text = json.dumps(cfg["mcpJson"], indent=2)
    elif client == "codex":
        text = cfg["codexConfigToml"].rstrip("\n")
    elif client == "claude":
        text = cfg["claudeCliCommandLine"]
    else:
        claude_heading = (
            "## Claude Code CLI (PowerShell 7+ / pwsh; for legacy Windows PowerShell 5.1 with embedded \", use MCP JSON or Codex TOML above)"
            if cfg.get("claudeCliShell") == "pwsh"
            else "## Claude Code CLI"
        )
        text = (
            "# Read-only CMA MCP stdio registration snippets (no files were modified):\n\n"
            "## Generic MCP JSON (Antigravity / Cursor / Claude Desktop)\n"
            + json.dumps(cfg["mcpJson"], indent=2)
            + "\n\n## Codex (~/.codex/config.toml)\n"
            + cfg["codexConfigToml"].rstrip("\n")
            + f"\n\n{claude_heading}\n"
            + cfg["claudeCliCommandLine"]
        )
    return emit_success("mcp config", cfg, as_json=as_json, text=text)


def register_mcp(subparsers: argparse._SubParsersAction[argparse.ArgumentParser]) -> None:
    """Register `cma mcp` (stdio MCP server) and `cma mcp config` (read-only registration snippets)."""
    p = subparsers.add_parser(
        "mcp",
        help="Run the zero-dependency Tier-1 CMA MCP stdio server or print client registration snippets.",
        description=(
            "Start the CMA Model Context Protocol (MCP) JSON-RPC 2.0 server over stdio.\n"
            "Default mode exposes Tier-1 loopback bridge, observation/image, bounded export, plan, guide, and active-session tools.\n"
            "Pass --allow-lifecycle ONLY when authorized to expose gated Prism launch/ready/quit tools."
        ),
    )
    p.add_argument(
        "--allow-lifecycle",
        action="store_true",
        default=False,
        help="Expose gated Prism lifecycle tools (cma_instance_launch, cma_instance_ready, cma_instance_quit).",
    )
    p.add_argument(
        "--default-instance",
        dest="default_instance",
        default=None,
        help="Optional default Prism instance ID or display name for this MCP session.",
    )
    p.add_argument(
        "--max-image-bytes",
        dest="max_image_bytes",
        type=int,
        default=DEFAULT_MAX_IMAGE_BYTES,
        help="Maximum inline MCP ImageContent size in bytes (default 4194304 = 4 MiB).",
    )
    p.add_argument(
        "--max-download-bytes",
        dest="max_download_bytes",
        type=int,
        default=DEFAULT_MCP_MAX_DOWNLOAD_BYTES,
        help="Maximum download/stream byte limit for images and artifacts (default 33554432 = 32 MiB).",
    )
    p.add_argument(
        "--max-frame-bytes",
        dest="max_frame_bytes",
        type=int,
        default=DEFAULT_MAX_FRAME_BYTES,
        help="Maximum incoming JSON-RPC stdio frame size in bytes (default 2097152 = 2 MiB).",
    )
    p.add_argument(
        "--export-root",
        dest="export_root",
        default=None,
        help="Optional approved root directory for `cma_export` (defaults to `<shadow_workspace>/mcp-exports`).",
    )
    p.set_defaults(handler=_cmd_mcp_serve, command_label="mcp")

    mcp_sub = p.add_subparsers(dest="mcp_command", metavar="<subcommand>")
    cfg_p = mcp_sub.add_parser(
        "config",
        help="Print read-only copy-paste MCP client registration snippets (never edits user config files).",
    )
    cfg_p.add_argument(
        "--client",
        choices=("all", "claude", "codex", "json"),
        default="all",
        help="Target client format (default 'all').",
    )
    cfg_p.add_argument(
        "--allow-lifecycle",
        action="store_true",
        default=argparse.SUPPRESS,
        help="Include --allow-lifecycle in the generated server args.",
    )
    cfg_p.add_argument(
        "--default-instance",
        dest="default_instance",
        default=argparse.SUPPRESS,
        help="Include --default-instance in the generated server args.",
    )
    cfg_p.add_argument(
        "--export-root",
        dest="export_root",
        default=argparse.SUPPRESS,
        help="Include --export-root in the generated server args.",
    )
    cfg_p.set_defaults(handler=_cmd_mcp_config, command_label="mcp config")
