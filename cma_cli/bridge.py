"""Loopback HTTP/1.1 bridge client, live instance resolution, and CLI commands."""

from __future__ import annotations

import argparse
import hashlib
import hmac
import json
import os
import re
import sys
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
from collections import deque
from dataclasses import dataclass
from pathlib import Path
from typing import Any

from . import PROTOCOL_VERSION
from .config import (
    assert_no_reparse_components,
    assert_path_within,
    atomic_write_text,
    edit_bridge_toml,
    get_cli_config_path,
    is_windows,
    read_bridge_toml,
    resolve_instance_runtime_root,
    resolve_paths,
    resolve_prism_root,
    resolve_shadow_root,
)
from .contract import (
    EXIT_FAIL,
    BridgeError,
    CmaError,
    SafetyError,
    UsageError,
    emit_error,
    emit_success,
)
from .process import (
    get_live_pid_info,
    is_same_process_alive,
    parse_utc_timestamp,
)
from .redact import is_valid_bridge_token, redact_obj, redact_text

TERMINAL_ACTION_STATUSES = frozenset({"SUCCEEDED", "FAILED", "CANCELLED", "TIMED_OUT"})
TERMINAL_PLAN_STATUSES = frozenset({"SUCCEEDED", "FAILED", "CANCELLED", "NEEDS_ATTENTION", "TIMED_OUT"})
MAX_COMMAND_CHUNK_BYTES = 60000
POST_BUDGET_PER_MINUTE = 200
DEFAULT_BRIDGE_PORT = 47653
_PID_START_TOLERANCE_SECONDS = 3.0
_ASCII_DIGITS_RE = re.compile(r"[0-9]+")
_ASCII_INT_RE = re.compile(r"-?[0-9]+")
_HEX_SHA256_RE = re.compile(r"[0-9A-Fa-f]{64}")


@dataclass(frozen=True)
class BridgeConnection:
    """Resolved loopback connection parameters for a live CMA bridge."""

    base_url: str
    token: str
    instance_id: str | None = None
    game_root: Path | None = None
    pid: int | None = None
    start_time_utc: str | None = None
    token_file: Path | None = None
    runtime_root: Path | None = None
    registry_path: Path | None = None

    def __repr__(self) -> str:
        return (
            f"BridgeConnection(base_url={self.base_url!r}, token='<redacted>', "
            f"instance_id={self.instance_id!r}, game_root={str(self.game_root)!r}, "
            f"pid={self.pid!r}, start_time_utc={self.start_time_utc!r})"
        )


def validate_loopback_url(url: str) -> str:
    """Strictly require http://127.0.0.1:<port> (rejecting localhost, IPv6, non-HTTP, or remote hosts)."""
    raw = (url or "").strip()
    if not raw:
        raise SafetyError("Bridge base URL cannot be empty.", code="unsafe_bridge_url")
    parsed = urllib.parse.urlsplit(raw)
    if parsed.scheme.lower() != "http":
        raise SafetyError(
            f"Bridge URL must use http:// scheme (got '{parsed.scheme or raw}').",
            code="unsafe_bridge_url",
        )
    if parsed.username is not None or parsed.password is not None:
        raise SafetyError("Bridge URL must not embed credentials.", code="unsafe_bridge_url")
    # Inspect raw netloc host strictly so 'localhost', '::1', '0.0.0.0', or hex/octal aliases are rejected.
    host_port = parsed.netloc
    if ":" not in host_port:
        raise SafetyError(
            f"Bridge URL must specify an explicit port on 127.0.0.1 (got '{raw}').",
            code="unsafe_bridge_url",
        )
    host_raw, port_raw = host_port.rsplit(":", 1)
    if host_raw != "127.0.0.1":
        raise SafetyError(
            f"Bridge URL host must be literal IPv4 127.0.0.1 (got '{host_raw}').",
            code="unsafe_bridge_url",
        )
    if not _ASCII_DIGITS_RE.fullmatch(port_raw):
        raise SafetyError(f"Bridge URL port must be numeric (got '{port_raw}').", code="unsafe_bridge_url")
    port = int(port_raw)
    if port < 1 or port > 65535:
        raise SafetyError(f"Bridge URL port must be in 1..65535 (got {port}).", code="unsafe_bridge_url")
    if parsed.path not in ("", "/") or parsed.query or parsed.fragment:
        raise SafetyError(
            f"Bridge base URL must not include path, query, or fragment (got '{raw}').",
            code="unsafe_bridge_url",
        )
    return f"http://127.0.0.1:{port}"


def load_bridge_token(token_file: str | Path) -> str:
    """Read and validate the 256-bit base64url bridge bearer token without ever echoing it."""
    path = Path(token_file).expanduser()
    if not path.is_file():
        raise BridgeError(
            f"Bridge token file not found: {path}. Launch the instance with CMA enabled first.",
            code="token_missing",
        )
    try:
        token = path.read_text(encoding="utf-8").strip()
    except OSError as exc:
        raise BridgeError(f"Unable to read bridge token file {path}: {exc}", code="token_unreadable") from exc
    if not is_valid_bridge_token(token):
        raise BridgeError(
            f"Bridge token file is malformed (expected 43-char base64url token): {path}",
            code="token_invalid",
        )
    return token


def token_sha256_prefix(token: str, length: int = 12) -> str:
    """Return a non-sensitive SHA-256 hex prefix of the bearer token for status diagnostics."""
    return hashlib.sha256(token.encode("utf-8")).hexdigest()[:length]


def _attr(obj: Any, *names: str, default: Any = None) -> Any:
    """Read attribute or dict key cleanly across dataclass/dict shapes."""
    for name in names:
        if isinstance(obj, dict):
            if name in obj and obj[name] is not None:
                return obj[name]
        else:
            val = getattr(obj, name, None)
            if val is not None:
                return val
    return default


def _is_process_alive(pid: int, *, expected_start_time: str | None = None) -> bool:
    """Verify PID is alive and (when expected_start_time is supplied) matches within +/-3s.

    Fails closed whenever expected_start_time is non-empty and unparseable, or when
    the live process start time cannot be verified.
    """
    if pid <= 0:
        return False
    if expected_start_time is not None:
        expected_text = (
            expected_start_time.strip() if isinstance(expected_start_time, str) else expected_start_time
        )
        if expected_text:
            expected_dt = parse_utc_timestamp(expected_text)
            if expected_dt is None:
                return False
            info = get_live_pid_info(pid)
            if info is None or info.start_time_utc is None:
                return False
            return is_same_process_alive(
                pid,
                expected_dt,
                tolerance_seconds=_PID_START_TOLERANCE_SECONDS,
                pid_lookup=lambda _p: info,
            )
    return is_same_process_alive(pid, None, tolerance_seconds=_PID_START_TOLERANCE_SECONDS)


def _resolve_shadow_workspace_best_effort(
    *,
    repo: str | Path | None = None,
    prism: str | Path | None = None,
    shadow: str | Path | None = None,
) -> Path:
    try:
        return resolve_paths(repo=repo, prism=prism, shadow=shadow).shadow_workspace
    except CmaError:
        return resolve_shadow_root(shadow) / "CodexMinecraftAugment"


def _read_registry_json(game_root: Path, shadow_workspace: Path | None) -> tuple[Path, dict[str, Any] | None]:
    rt_root = resolve_instance_runtime_root(game_root, shadow_workspace=shadow_workspace)
    reg_path = rt_root / "runtime" / "bridge-instance.json"
    if not reg_path.is_file() and shadow_workspace is not None:
        alt_rt = resolve_instance_runtime_root(game_root, shadow_workspace=None)
        alt_path = alt_rt / "runtime" / "bridge-instance.json"
        if alt_path.is_file():
            rt_root = alt_rt
            reg_path = alt_path
    if not reg_path.is_file():
        return reg_path, None
    try:
        data = json.loads(reg_path.read_text(encoding="utf-8"))
        return reg_path, data if isinstance(data, dict) else None
    except (OSError, json.JSONDecodeError) as exc:
        raise BridgeError(f"Failed to parse CMA runtime registry {reg_path}: {exc}", code="registry_corrupt") from exc


def resolve_bridge(
    instance_id: str | None = None,
    base_url: str | None = None,
    token_file: str | Path | None = None,
    prism_root: str | Path | None = None,
    expected_pid: int | None = None,
    expected_start_time: str | None = None,
    *,
    shadow_workspace: Path | None = None,
) -> BridgeConnection:
    """Resolve a live CMA bridge from a Prism instance ID or explicit loopback URL + token file."""
    resolved_id: str | None = None
    game_root: Path | None = None
    runtime_root: Path | None = None
    registry_path: Path | None = None
    pid: int | None = None
    start_time_utc: str | None = None

    effective_url = (base_url or "").strip() or None
    effective_token_file: Path | None = Path(token_file).expanduser() if token_file else None

    if instance_id:
        p_root = resolve_prism_root(prism_root)
        s_ws = shadow_workspace or _resolve_shadow_workspace_best_effort(prism=p_root)
        from .instance import resolve_instance  # Lazy import to avoid circular dependency

        inst = resolve_instance(instance_id, p_root, s_ws)
        resolved_id = str(_attr(inst, "instance_id", "instanceId", "id", "name", default=instance_id))
        raw_game_root = _attr(inst, "game_root", "gameRoot")
        if not raw_game_root:
            raise BridgeError(f"Resolved instance '{resolved_id}' has no gameRoot.", code="instance_invalid")
        game_root = Path(raw_game_root)
        reg_path, reg = _read_registry_json(game_root, s_ws)
        registry_path = reg_path
        runtime_root = reg_path.parent.parent

        if reg is None:
            if not effective_url:
                raise BridgeError(
                    f"CMA runtime registry not found for '{resolved_id}' ({reg_path}). Launch the instance first.",
                    code="bridge_not_running",
                )
        else:
            raw_pid = reg.get("processId")
            pid = int(raw_pid) if isinstance(raw_pid, int) and raw_pid > 0 else None
            raw_started = reg.get("processStartedAt")
            start_time_utc = str(raw_started) if raw_started else None
            process_active = reg.get("processActive", True)
            alive = bool(process_active) and (pid is not None and _is_process_alive(pid, expected_start_time=start_time_utc))
            if not alive and not effective_url:
                raise BridgeError(
                    f"CMA runtime registry for '{resolved_id}' is stale (PID {pid} is not running). "
                    "Launch the instance first.",
                    code="bridge_stale",
                )
            if not effective_url:
                bridge_block = reg.get("bridge") if isinstance(reg.get("bridge"), dict) else {}
                addr = str(bridge_block.get("address") or "").strip()
                if not addr:
                    raise BridgeError(
                        f"CMA runtime registry for '{resolved_id}' has no bridge address.",
                        code="bridge_address_missing",
                    )
                effective_url = addr if addr.startswith("http://") else f"http://{addr}"

        if effective_token_file is None:
            effective_token_file = game_root / "config" / "cma" / "bridge-token.txt"
    else:
        if not effective_url:
            effective_url = (os.environ.get("CMA_BASE_URL") or "").strip() or None
        if effective_token_file is None:
            env_tok = (os.environ.get("CMA_TOKEN_FILE") or "").strip()
            if env_tok:
                effective_token_file = Path(env_tok).expanduser()
        if not effective_url or effective_token_file is None:
            raise UsageError(
                "Specify --instance <id>, or provide both --base-url and --token-file "
                "(or set CMA_BASE_URL and CMA_TOKEN_FILE)."
            )

    # Enforce PID / start-time session identity guard when requested (fail closed).
    expected_start = expected_start_time.strip() if isinstance(expected_start_time, str) else expected_start_time
    if expected_start == "":
        expected_start = None
    if expected_pid is not None:
        if expected_pid <= 0:
            raise UsageError(f"expected_pid must be a positive integer (got {expected_pid}).")
        if pid is None or pid != expected_pid:
            raise SafetyError(
                f"CMA client session changed (active PID={pid}, expected PID={expected_pid}); refusing request.",
                code="session_identity_mismatch",
            )
        if not _is_process_alive(pid, expected_start_time=expected_start):
            raise SafetyError(
                f"CMA client process PID={pid} failed liveness/start-time verification; refusing request.",
                code="session_identity_mismatch",
            )
    elif expected_start is not None:
        exp_ts = parse_utc_timestamp(expected_start)
        if exp_ts is None:
            raise SafetyError(
                f"Invalid or unparseable expected start time '{expected_start}'; refusing request.",
                code="session_identity_mismatch",
            )
        if pid is not None:
            if not _is_process_alive(pid, expected_start_time=expected_start):
                raise SafetyError(
                    f"CMA client process start time mismatch for PID={pid}; refusing request.",
                    code="session_identity_mismatch",
                )
        elif start_time_utc:
            act_ts = parse_utc_timestamp(start_time_utc)
            if act_ts is None or abs((act_ts - exp_ts).total_seconds()) > _PID_START_TOLERANCE_SECONDS:
                raise SafetyError(
                    "CMA client session start time mismatch; refusing request.",
                    code="session_identity_mismatch",
                )
        else:
            raise SafetyError(
                "Cannot verify expected start time (active client PID and start time unavailable); refusing request.",
                code="session_identity_mismatch",
            )

    validated_url = validate_loopback_url(effective_url)
    token = load_bridge_token(effective_token_file)
    return BridgeConnection(
        base_url=validated_url,
        token=token,
        instance_id=resolved_id,
        game_root=game_root,
        pid=pid,
        start_time_utc=start_time_utc,
        token_file=effective_token_file,
        runtime_root=runtime_root,
        registry_path=registry_path,
    )


def _atomic_write_bytes(path: Path, data: bytes) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    fd, tmp_name = tempfile.mkstemp(dir=str(path.parent), prefix=f".{path.name}.", suffix=".tmp")
    tmp_path = Path(tmp_name)
    try:
        with os.fdopen(fd, "wb") as handle:
            handle.write(data)
        os.replace(str(tmp_path), str(path))
    except Exception:
        try:
            tmp_path.unlink(missing_ok=True)
        except OSError:
            pass
        raise


def _parse_retry_after(headers: Any, default_seconds: float) -> float:
    raw = headers.get("Retry-After") if headers is not None else None
    if not raw:
        return default_seconds
    raw_str = str(raw).strip()
    try:
        val = float(raw_str)
        return max(0.2, min(60.0, val))
    except ValueError:
        return default_seconds


def _is_hex_sha256(value: str) -> bool:
    return bool(_HEX_SHA256_RE.fullmatch(value))


class _NoRedirectHandler(urllib.request.HTTPRedirectHandler):
    """Refuse all HTTP 3xx redirects so requests can never escape 127.0.0.1."""

    def redirect_request(self, req: Any, fp: Any, code: int, msg: str, headers: Any, newurl: str) -> Any:
        raise SafetyError(
            "Bridge HTTP redirect refused (loopback-only invariant)",
            code="redirect_refused",
        )

    def http_error_302(self, req: Any, fp: Any, code: int, msg: str, headers: Any) -> Any:
        if fp is not None:
            try:
                fp.close()
            except OSError:
                pass
        newurl = ""
        if headers is not None:
            newurl = str(headers.get("location") or headers.get("uri") or "")
        return self.redirect_request(req, fp, code, msg, headers, newurl)

    http_error_301 = http_error_303 = http_error_307 = http_error_308 = http_error_302


class BridgeClient:
    """Strict loopback HTTP/1.1 client for the CMA bridge (stdlib urllib.request, zero proxies)."""

    def __init__(self, connection: BridgeConnection, *, socket_timeout: float = 35.0):
        validated = validate_loopback_url(connection.base_url)
        if not is_valid_bridge_token(connection.token):
            raise BridgeError("BridgeConnection contains an invalid bearer token.", code="token_invalid")
        self.conn = BridgeConnection(
            base_url=validated,
            token=connection.token,
            instance_id=connection.instance_id,
            game_root=connection.game_root,
            pid=connection.pid,
            start_time_utc=connection.start_time_utc,
            token_file=connection.token_file,
            runtime_root=connection.runtime_root,
            registry_path=connection.registry_path,
        )
        self.socket_timeout = float(socket_timeout)
        # Build OpenerDirector explicitly with only loopback-safe HTTP handlers (no HTTPS/File/redirect/proxy).
        opener = urllib.request.OpenerDirector()
        for handler in (
            urllib.request.ProxyHandler({}),
            urllib.request.HTTPHandler(),
            _NoRedirectHandler(),
            urllib.request.HTTPDefaultErrorHandler(),
            urllib.request.HTTPErrorProcessor(),
        ):
            opener.add_handler(handler)
        self._opener = opener
        self._post_times: deque[float] = deque()
        self._max_event_wait_ms: int | None = None

    def _pace_post(self) -> None:
        while True:
            now = time.monotonic()
            while self._post_times and (now - self._post_times[0]) >= 60.0:
                self._post_times.popleft()
            if len(self._post_times) < POST_BUDGET_PER_MINUTE:
                self._post_times.append(now)
                return
            wait_s = max(0.05, 60.0 - (now - self._post_times[0]))
            time.sleep(wait_s)

    def _request_raw(
        self,
        method: str,
        path: str,
        *,
        json_body: Any = None,
        timeout: float | None = None,
        accept: str = "application/json",
        retry_429: bool = False,
        max_429_wait: float = 60.0,
        rate_limit_delay: float = 5.0,
    ) -> tuple[int, dict[str, str], bytes]:
        if not path.startswith("/"):
            path = "/" + path
        url = self.conn.base_url + path
        body_bytes: bytes | None = None
        if method == "POST":
            if json_body is None:
                body_bytes = b"{}"
            else:
                body_bytes = json.dumps(json_body, ensure_ascii=False, separators=(",", ":")).encode("utf-8")

        deadline_429 = time.monotonic() + max_429_wait
        eff_timeout = self.socket_timeout if timeout is None else float(timeout)

        while True:
            if method == "POST":
                self._pace_post()
            req = urllib.request.Request(url=url, data=body_bytes, method=method)
            req.add_unredirected_header("Authorization", f"Bearer {self.conn.token}")
            req.add_unredirected_header("Accept", accept)
            req.add_unredirected_header("Connection", "close")
            if body_bytes is not None:
                req.add_unredirected_header("Content-Type", "application/json; charset=utf-8")
                req.add_unredirected_header("Content-Length", str(len(body_bytes)))

            try:
                with self._opener.open(req, timeout=eff_timeout) as resp:
                    status = int(resp.getcode() or 200)
                    headers = {k.lower(): v for k, v in resp.headers.items()}
                    return status, headers, resp.read()
            except urllib.error.HTTPError as exc:
                try:
                    status = int(exc.code)
                    err_headers = exc.headers
                    try:
                        raw_body = exc.read()
                    except OSError:
                        raw_body = b""
                finally:
                    exc.close()
                if status == 429 and retry_429 and time.monotonic() < deadline_429:
                    delay = _parse_retry_after(err_headers, rate_limit_delay)
                    remaining = deadline_429 - time.monotonic()
                    if remaining > 0:
                        time.sleep(min(delay, remaining))
                        continue
                raise self._build_http_error(method, path, status, raw_body) from None
            except (urllib.error.URLError, TimeoutError, OSError) as exc:
                reason = redact_text(str(exc), extra_tokens=[self.conn.token])
                raise BridgeError(
                    f"CMA bridge request {method} {path} failed ({self.conn.base_url}): {reason}",
                    status_code=None,
                    code="bridge_unreachable",
                ) from None

    def _build_http_error(self, method: str, path: str, status: int, raw_body: bytes) -> BridgeError:
        text_body = raw_body.decode("utf-8", errors="replace").strip()
        parsed: dict[str, Any] | None = None
        if text_body:
            try:
                obj = json.loads(text_body)
                if isinstance(obj, dict):
                    parsed = obj
            except json.JSONDecodeError:
                parsed = None

        server_msg = ""
        server_err = ""
        if parsed is not None:
            server_msg = str(parsed.get("message") or "").strip()
            server_err = str(parsed.get("error") or "").strip()
        elif text_body:
            server_msg = text_body

        detail = server_msg or server_err or f"HTTP {status}"
        detail = redact_text(detail, extra_tokens=[self.conn.token])

        code = f"http_{status}"
        if status == 401:
            code = "unauthorized"
            detail = f"Unauthorized (401): {detail}"
        elif status == 403:
            code = "forbidden"
        elif status == 409:
            code = "conflict"
        elif status == 423:
            code = "bridge_disarmed"
        elif status == 429:
            code = "rate_limited"
        elif status == 503:
            code = "service_unavailable"

        redacted_details = (
            redact_obj(parsed, extra_tokens=[self.conn.token]) if parsed is not None else None
        )
        return BridgeError(
            f"{method} {path} returned HTTP {status}: {detail}",
            status_code=status,
            code=code,
            details=redacted_details,
        )

    def _request_json(
        self,
        method: str,
        path: str,
        *,
        json_body: Any = None,
        timeout: float | None = None,
        retry_429: bool = False,
        max_429_wait: float = 60.0,
        rate_limit_delay: float = 5.0,
    ) -> dict[str, Any]:
        status, _, data = self._request_raw(
            method,
            path,
            json_body=json_body,
            timeout=timeout,
            accept="application/json",
            retry_429=retry_429,
            max_429_wait=max_429_wait,
            rate_limit_delay=rate_limit_delay,
        )
        if not data:
            return {"protocolVersion": PROTOCOL_VERSION, "status": status}
        try:
            parsed = json.loads(data.decode("utf-8"))
        except (UnicodeDecodeError, json.JSONDecodeError) as exc:
            reason = redact_text(str(exc), extra_tokens=[self.conn.token])
            raise BridgeError(
                f"Invalid JSON returned by {method} {path}: {reason}",
                status_code=status,
                code="invalid_response_json",
            ) from None
        if not isinstance(parsed, dict):
            return {"protocolVersion": PROTOCOL_VERSION, "data": parsed}
        return parsed

    # --- Lifecycle, discovery, auth & control ---

    def health(self) -> dict[str, Any]:
        return self._request_json("GET", "/v1/health")

    def status(self) -> dict[str, Any]:
        data = self._request_json("GET", "/v1/status")
        raw_max = data.get("maxEventWaitMillis")
        if isinstance(raw_max, int) and not isinstance(raw_max, bool) and raw_max >= 0:
            self._max_event_wait_ms = int(raw_max)
        return data

    def actions_index(self) -> dict[str, Any]:
        return self._request_json("GET", "/v1/actions?index=true")

    def actions_full(self) -> dict[str, Any]:
        return self._request_json("GET", "/v1/actions")

    def action_schema(self, name: str) -> dict[str, Any]:
        action_name = (name or "").strip()
        if not action_name:
            raise UsageError("Action name cannot be empty.")
        encoded = urllib.parse.quote(action_name, safe="")
        return self._request_json("GET", f"/v1/actions/{encoded}")

    def arm(self) -> dict[str, Any]:
        return self._request_json("POST", "/v1/auth/arm", json_body={})

    def disarm(self) -> dict[str, Any]:
        return self._request_json("POST", "/v1/auth/disarm", json_body={})

    def control_status(self) -> dict[str, Any]:
        try:
            return self._request_json("GET", "/v1/control")
        except BridgeError as exc:
            if exc.status_code == 503:
                raise BridgeError(
                    "Background control leases (/v1/control) are unsupported on this edition "
                    "(available on root Forge 1.18.2 only).",
                    status_code=503,
                    code="control_unsupported",
                    details=exc.details,
                ) from None
            raise

    def control_claim(self, owner_id: str | None = None, *, request_id: str | None = None) -> dict[str, Any]:
        owner = _validate_uuid(owner_id, "owner_id") if owner_id else str(uuid.uuid4())
        req_id = _validate_uuid(request_id, "request_id") if request_id else str(uuid.uuid4())
        body = {
            "protocolVersion": PROTOCOL_VERSION,
            "ownerId": owner,
            "requestId": req_id,
        }
        try:
            return self._request_json("POST", "/v1/control/claim", json_body=body)
        except BridgeError as exc:
            if exc.status_code == 503:
                raise BridgeError(
                    "Background control claim failed (503): background control leases are only "
                    "supported on root Forge 1.18.2 (not on standalone editions).",
                    status_code=503,
                    code="control_unsupported",
                    details=exc.details,
                ) from None
            if exc.status_code == 409:
                raise BridgeError(
                    f"Background control claim rejected (409): background control may be disabled "
                    f"(set [control] allowBackgroundControl = true via `cma auth config --allow-bg-control true`) "
                    f"or another lease is already active. Detail: {exc}",
                    status_code=409,
                    code="control_conflict",
                    details=exc.details,
                ) from None
            if exc.status_code == 423:
                raise BridgeError(
                    f"Background control claim blocked (423): bridge is disarmed, on disallowed multiplayer, "
                    f"or reset is pending. Arm first with `cma auth arm`. Detail: {exc}",
                    status_code=423,
                    code="bridge_disarmed",
                    details=exc.details,
                ) from None
            raise

    def control_renew(self, lease_token: str) -> dict[str, Any]:
        tok = (lease_token or "").strip()
        if not tok:
            raise UsageError("lease_token is required for control_renew.")
        body = {"protocolVersion": PROTOCOL_VERSION, "leaseToken": tok}
        try:
            return self._request_json("POST", "/v1/control/renew", json_body=body)
        except BridgeError as exc:
            redacted_details = redact_obj(exc.details, extra_tokens=[self.conn.token, tok]) if exc.details is not None else None
            if exc.status_code == 503:
                raise BridgeError(
                    "Background control renew failed (503): unsupported on this edition (root Forge 1.18.2 only).",
                    status_code=503,
                    code="control_unsupported",
                    details=redacted_details,
                ) from None
            raise BridgeError(
                redact_text(str(exc), extra_tokens=[self.conn.token, tok]),
                status_code=exc.status_code,
                code=exc.error_code,
                details=redacted_details,
            ) from None

    def control_release(self, lease_token: str) -> dict[str, Any]:
        tok = (lease_token or "").strip()
        if not tok:
            raise UsageError("lease_token is required for control_release.")
        body = {"protocolVersion": PROTOCOL_VERSION, "leaseToken": tok}
        try:
            return self._request_json("POST", "/v1/control/release", json_body=body)
        except BridgeError as exc:
            redacted_details = redact_obj(exc.details, extra_tokens=[self.conn.token, tok]) if exc.details is not None else None
            if exc.status_code == 503:
                raise BridgeError(
                    "Background control release failed (503): unsupported on this edition (root Forge 1.18.2 only).",
                    status_code=503,
                    code="control_unsupported",
                    details=redacted_details,
                ) from None
            raise BridgeError(
                redact_text(str(exc), extra_tokens=[self.conn.token, tok]),
                status_code=exc.status_code,
                code=exc.error_code,
                details=redacted_details,
            ) from None

    def reset(self) -> dict[str, Any]:
        return self._request_json("POST", "/v1/reset", json_body={})

    def events(
        self,
        *,
        after: int = 0,
        limit: int = 64,
        wait_millis: int = 0,
    ) -> dict[str, Any]:
        aft = int(after)
        if aft < 0:
            raise UsageError(f"after must be >= 0, got {after}.")
        lim = max(1, min(512, int(limit)))
        wait_ms = self._effective_wait_millis(wait_millis)
        return self._request_json(
            "GET",
            f"/v1/events?after={aft}&limit={lim}&waitMillis={wait_ms}",
            timeout=max(self.socket_timeout, (wait_ms / 1000.0) + 15.0),
        )

    def results(self, *, limit: int = 64) -> dict[str, Any]:
        lim = max(1, min(256, int(limit)))
        return self._request_json("GET", f"/v1/results?limit={lim}")

    # --- Actions ---

    def cancel_request(self, request_id: str) -> dict[str, Any]:
        req_id = _validate_uuid(request_id, "request_id")
        return self._request_json("POST", f"/v1/requests/{req_id}/cancel", json_body={})

    def get_request(self, request_id: str, *, wait_millis: int = 0) -> dict[str, Any]:
        req_id = _validate_uuid(request_id, "request_id")
        wait_ms = self._effective_wait_millis(wait_millis)
        return self._request_json(
            "GET",
            f"/v1/requests/{req_id}?waitMillis={wait_ms}",
            timeout=max(self.socket_timeout, (wait_ms / 1000.0) + 15.0),
        )

    def submit_action(
        self,
        action: str,
        arguments: dict[str, Any] | None = None,
        *,
        timeout_ticks: int = 1200,
        lease_token: str | None = None,
        expected_screen_epoch: int | None = None,
        request_id: str | None = None,
    ) -> dict[str, Any]:
        action_name = (action or "").strip()
        if not action_name:
            raise UsageError("Action name cannot be empty.")
        if arguments is None:
            args_obj: dict[str, Any] = {}
        elif isinstance(arguments, dict):
            args_obj = arguments
        else:
            raise UsageError("Action arguments must be a JSON object.")
        if timeout_ticks < 1:
            raise UsageError(f"timeout_ticks must be >= 1, got {timeout_ticks}.")

        req_id = _validate_uuid(request_id, "request_id") if request_id else str(uuid.uuid4())
        payload: dict[str, Any] = {
            "protocolVersion": PROTOCOL_VERSION,
            "requestId": req_id,
            "action": action_name,
            "arguments": args_obj,
            "timeoutTicks": int(timeout_ticks),
        }
        if lease_token is not None:
            payload["leaseToken"] = lease_token
        if expected_screen_epoch is not None:
            payload["expectedScreenEpoch"] = int(expected_screen_epoch)

        try:
            resp = self._request_json("POST", "/v1/actions", json_body=payload)
        except BridgeError as exc:
            if lease_token:
                extra = [self.conn.token, lease_token]
                raise BridgeError(
                    redact_text(str(exc), extra_tokens=extra),
                    status_code=exc.status_code,
                    code=exc.error_code,
                    details=redact_obj(exc.details, extra_tokens=extra) if exc.details is not None else None,
                ) from None
            raise
        if "requestId" not in resp:
            resp["requestId"] = req_id
        return resp

    def call_action(
        self,
        action: str,
        arguments: dict[str, Any] | None = None,
        *,
        timeout_ticks: int = 1200,
        wall_timeout: float = 180.0,
        lease_token: str | None = None,
        expected_screen_epoch: int | None = None,
        request_id: str | None = None,
    ) -> dict[str, Any]:
        action_name = (action or "").strip()
        if not action_name:
            raise UsageError("Action name cannot be empty.")
        if wall_timeout <= 0:
            raise UsageError(f"wall_timeout must be > 0, got {wall_timeout}.")

        submitted = self.submit_action(
            action_name,
            arguments,
            timeout_ticks=timeout_ticks,
            lease_token=lease_token,
            expected_screen_epoch=expected_screen_epoch,
            request_id=request_id,
        )
        req_id = str(submitted["requestId"])

        deadline = time.monotonic() + float(wall_timeout)
        poll_cap = self._effective_wait_millis(10000)

        while True:
            remaining_s = deadline - time.monotonic()
            if remaining_s <= 0:
                break
            wait_ms = max(0, min(poll_cap, int(remaining_s * 1000)))
            resp = self.get_request(req_id, wait_millis=wait_ms)
            res = resp.get("result")
            if isinstance(res, dict):
                st = str(res.get("status") or "").upper()
                if st in TERMINAL_ACTION_STATUSES or (st and st not in {"QUEUED", "RUNNING"}):
                    out: dict[str, Any] = {
                        "requestId": resp.get("requestId", req_id),
                        "cmaRequestId": resp.get("cmaRequestId"),
                        "action": resp.get("action", action_name),
                        **res,
                    }
                    if "incidents" not in out and "incidents" in resp:
                        out["incidents"] = resp["incidents"]
                    return out
            if wait_ms == 0:
                sleep_s = min(0.05, max(0.0, deadline - time.monotonic()))
                if sleep_s > 0:
                    time.sleep(sleep_s)

        try:
            self.cancel_request(req_id)
        except BridgeError:
            pass
        raise BridgeError(
            f"CMA action '{action_name}' exceeded wall-clock timeout of {wall_timeout}s (cancel requested).",
            status_code=None,
            code="action_timeout",
            details={"requestId": req_id, "action": action_name, "wallTimeout": wall_timeout},
        )

    # --- Plans ---

    def _effective_wait_millis(self, requested_ms: int = 10000) -> int:
        req = max(0, int(requested_ms))
        if req == 0:
            return 0
        if self._max_event_wait_ms is None:
            try:
                self.status()
            except BridgeError:
                self._max_event_wait_ms = 25000
        cap = 25000 if self._max_event_wait_ms is None else max(0, int(self._max_event_wait_ms))
        return max(0, min(req, cap))

    def submit_plan(
        self,
        plan_obj: dict[str, Any],
        *,
        lease_token: str | None = None,
        plan_id: str | None = None,
        retry_429: bool = True,
        rate_limit_delay: float = 5.0,
    ) -> dict[str, Any]:
        if not isinstance(plan_obj, dict):
            raise UsageError("Plan payload must be a JSON object.")
        pid = _validate_uuid(plan_id, "plan_id") if plan_id else str(uuid.uuid4())
        body: dict[str, Any] = {
            "protocolVersion": PROTOCOL_VERSION,
            "planId": pid,
            "plan": plan_obj,
        }
        if lease_token is not None:
            body["leaseToken"] = lease_token
        try:
            resp = self._request_json(
                "POST",
                "/v1/plans",
                json_body=body,
                retry_429=retry_429,
                max_429_wait=180.0,
                rate_limit_delay=rate_limit_delay,
            )
        except BridgeError as exc:
            if lease_token:
                extra = [self.conn.token, lease_token]
                raise BridgeError(
                    redact_text(str(exc), extra_tokens=extra),
                    status_code=exc.status_code,
                    code=exc.error_code,
                    details=redact_obj(exc.details, extra_tokens=extra) if exc.details is not None else None,
                ) from None
            raise
        if "planId" not in resp:
            resp["planId"] = pid
        return resp

    def get_plan(self, plan_id: str, *, wait_millis: int = 0) -> dict[str, Any]:
        pid = _validate_uuid(plan_id, "plan_id")
        wait_ms = self._effective_wait_millis(wait_millis)
        return self._request_json(
            "GET",
            f"/v1/plans/{pid}?waitMillis={wait_ms}",
            timeout=max(self.socket_timeout, (wait_ms / 1000.0) + 15.0),
        )

    def plan_events(
        self,
        plan_id: str,
        *,
        after: int = 0,
        limit: int = 512,
        wait_millis: int = 0,
    ) -> dict[str, Any]:
        pid = _validate_uuid(plan_id, "plan_id")
        wait_ms = self._effective_wait_millis(wait_millis)
        lim = max(1, min(512, int(limit)))
        aft = max(0, int(after))
        return self._request_json(
            "GET",
            f"/v1/plans/{pid}/events?after={aft}&limit={lim}&waitMillis={wait_ms}",
            timeout=max(self.socket_timeout, (wait_ms / 1000.0) + 15.0),
        )

    def wait_plan(
        self,
        plan_id: str,
        *,
        wall_timeout: float = 600.0,
        poll_wait_millis: int = 10000,
    ) -> dict[str, Any]:
        pid = _validate_uuid(plan_id, "plan_id")
        if wall_timeout <= 0:
            raise UsageError(f"wall_timeout must be > 0, got {wall_timeout}.")
        cap = self._effective_wait_millis(poll_wait_millis)
        deadline = time.monotonic() + float(wall_timeout)
        while True:
            remaining_s = deadline - time.monotonic()
            if remaining_s <= 0:
                break
            wait_ms = max(0, min(cap, int(remaining_s * 1000)))
            snapshot = self.get_plan(pid, wait_millis=wait_ms)
            plan_block = snapshot.get("plan") if isinstance(snapshot.get("plan"), dict) else {}
            st = str(plan_block.get("status") or "").upper()
            if st in TERMINAL_PLAN_STATUSES:
                return snapshot
            if wait_ms == 0:
                sleep_s = min(0.05, max(0.0, deadline - time.monotonic()))
                if sleep_s > 0:
                    time.sleep(sleep_s)
        try:
            self.cancel_plan(pid)
        except BridgeError:
            pass
        raise BridgeError(
            f"Plan {pid} did not reach a terminal status within {wall_timeout}s (cancel requested).",
            status_code=None,
            code="plan_timeout",
            details={"planId": pid, "wallTimeout": wall_timeout},
        )

    def cancel_plan(self, plan_id: str) -> dict[str, Any]:
        pid = _validate_uuid(plan_id, "plan_id")
        return self._request_json("POST", f"/v1/plans/{pid}/cancel", json_body={}, retry_429=True)

    def list_plans(self, *, limit: int = 32) -> dict[str, Any]:
        lim = max(1, min(256, int(limit)))
        return self._request_json("GET", f"/v1/plans?limit={lim}")

    def _collect_plan_step_outcomes(self, plan_id: str) -> dict[str, Any]:
        failed: list[dict[str, str]] = []
        succeeded = 0
        complete = True
        after = 0
        while True:
            batch = self.plan_events(plan_id, after=after, limit=512, wait_millis=0)
            if bool(batch.get("truncated")):
                complete = False
            events = batch.get("events") or []
            for ev in events:
                if not isinstance(ev, dict):
                    continue
                ev_type = str(ev.get("type") or "")
                ev_data = ev.get("data") if isinstance(ev.get("data"), dict) else {}
                if ev_type == "step.succeeded":
                    succeeded += 1
                elif ev_type in {"step.failed", "step.stalled"}:
                    failed.append(
                        {
                            "stepId": str(ev_data.get("stepId") or ""),
                            "reason": str(ev_data.get("reason") or ""),
                        }
                    )
                seq = ev.get("sequence")
                if isinstance(seq, int):
                    after = seq
            latest = int(batch.get("latestSequence") or 0)
            if len(events) < 512 or after >= latest:
                break
        return {"failed": failed, "succeeded": succeeded, "complete": complete}

    def run_commands_file(
        self,
        file_path: str | Path,
        *,
        chunk: int = 150,
        feedback_ticks: int = 3,
        on_failure: str = "continue",
        lease_token: str | None = None,
        chunk_timeout: float = 600.0,
        rate_limit_delay: float = 5.0,
    ) -> dict[str, Any]:
        if chunk < 1 or chunk > 500:
            raise UsageError(f"chunk must be in 1..500, got {chunk}.")
        if feedback_ticks < 1 or feedback_ticks > 1200:
            raise UsageError(f"feedback_ticks must be in 1..1200, got {feedback_ticks}.")
        if on_failure not in {"continue", "stop"}:
            raise UsageError(f"on_failure must be 'continue' or 'stop', got '{on_failure}'.")

        path = Path(file_path).expanduser().resolve()
        if not path.is_file():
            raise UsageError(f"Commands file not found: {path}")

        entries: list[dict[str, Any]] = []
        try:
            raw_lines = path.read_text(encoding="utf-8-sig").splitlines()
        except (OSError, UnicodeDecodeError) as exc:
            raise UsageError(f"Failed to read commands file {path}: {exc}") from exc
        for idx, raw in enumerate(raw_lines, start=1):
            line = raw.strip()
            if not line or line.startswith("#"):
                continue
            entries.append({"line": idx, "command": line})
        if not entries:
            raise UsageError(f"No commands found in {path} (blank lines and # comments are skipped).")

        # Pack into chunks strictly under MAX_COMMAND_CHUNK_BYTES (60 KiB) and <= chunk steps.
        chunks: list[dict[str, Any]] = []
        cur_steps: list[dict[str, Any]] = []
        cur_entries: list[dict[str, Any]] = []
        cur_bytes = 0
        for entry in entries:
            step = {
                "id": f"L{entry['line']}",
                "action": "command",
                "arguments": {"command": entry["command"], "feedbackTicks": int(feedback_ticks)},
                "onFailure": on_failure,
            }
            step_bytes = len(json.dumps(step, ensure_ascii=False, separators=(",", ":")).encode("utf-8")) + 1
            if step_bytes > MAX_COMMAND_CHUNK_BYTES:
                raise UsageError(
                    f"Command on line {entry['line']} exceeds single-step byte budget ({step_bytes} bytes)."
                )
            if cur_steps and (len(cur_steps) >= chunk or (cur_bytes + step_bytes) > MAX_COMMAND_CHUNK_BYTES):
                chunks.append({"steps": cur_steps, "entries": cur_entries})
                cur_steps = []
                cur_entries = []
                cur_bytes = 0
            cur_steps.append(step)
            cur_entries.append(entry)
            cur_bytes += step_bytes
        if cur_steps:
            chunks.append({"steps": cur_steps, "entries": cur_entries})

        # Fail fast if bridge is unreachable or token invalid; also cache maxEventWaitMillis.
        self.status()

        summaries: list[dict[str, Any]] = []
        total_chunks = len(chunks)
        halt = False
        for idx, batch in enumerate(chunks, start=1):
            first_line = batch["entries"][0]["line"]
            last_line = batch["entries"][-1]["line"]
            if halt:
                summaries.append(
                    {
                        "chunk": idx,
                        "of": total_chunks,
                        "firstLine": first_line,
                        "lastLine": last_line,
                        "steps": len(batch["steps"]),
                        "ok": 0,
                        "failed": 0,
                        "status": "NOT_RUN",
                        "planId": "",
                        "message": "Skipped after an earlier failure.",
                        "outcomeComplete": True,
                        "failures": [],
                    }
                )
                continue

            pid = str(uuid.uuid4())
            plan_obj = {
                "schemaVersion": 1,
                "name": f"cma-commands-{idx}",
                "defaults": {"timeoutTicks": 200, "maxAttempts": 1},
                "steps": batch["steps"],
            }
            chunk_res: dict[str, Any] = {
                "chunk": idx,
                "of": total_chunks,
                "firstLine": first_line,
                "lastLine": last_line,
                "steps": len(batch["steps"]),
                "ok": 0,
                "failed": 0,
                "status": "NOT_RUN",
                "planId": pid,
                "message": "",
                "outcomeComplete": True,
                "failures": [],
            }
            try:
                self.submit_plan(
                    plan_obj,
                    lease_token=lease_token,
                    plan_id=pid,
                    retry_429=True,
                    rate_limit_delay=rate_limit_delay,
                )
                snapshot = self.wait_plan(pid, wall_timeout=chunk_timeout)
                plan_block = snapshot.get("plan") if isinstance(snapshot.get("plan"), dict) else {}
                chunk_res["status"] = str(plan_block.get("status") or "UNKNOWN")
                chunk_res["message"] = str(plan_block.get("message") or "")
                outcome = self._collect_plan_step_outcomes(pid)
                by_step = {f"L{e['line']}": e for e in batch["entries"]}
                failures: list[dict[str, Any]] = []
                for fail in outcome["failed"]:
                    entry_match = by_step.get(fail["stepId"])
                    failures.append(
                        {
                            "line": entry_match["line"] if entry_match else 0,
                            "command": entry_match["command"] if entry_match else "",
                            "reason": fail["reason"],
                        }
                    )
                chunk_res["failures"] = failures
                chunk_res["failed"] = len(failures)
                chunk_res["ok"] = max(0, len(batch["steps"]) - len(failures))
                chunk_res["outcomeComplete"] = bool(outcome["complete"])
                if chunk_res["status"] != "SUCCEEDED" and chunk_res["failed"] == 0:
                    chunk_res["ok"] = int(outcome["succeeded"])
                    chunk_res["failed"] = max(0, len(batch["steps"]) - chunk_res["ok"])
            except BridgeError as exc:
                chunk_res["status"] = "TIMED_OUT" if exc.error_code == "plan_timeout" else "REQUEST_FAILED"
                chunk_res["message"] = redact_text(str(exc), extra_tokens=[self.conn.token])
                chunk_res["failed"] = len(batch["steps"])
                chunk_res["ok"] = 0
                if exc.status_code is not None:
                    chunk_res["httpStatus"] = exc.status_code

            summaries.append(chunk_res)
            chunk_broken = chunk_res["status"] in {"REQUEST_FAILED", "TIMED_OUT", "CANCELLED", "NEEDS_ATTENTION"}
            if chunk_broken or (chunk_res["failed"] > 0 and on_failure == "stop"):
                halt = True

        ok_steps = sum(int(s["ok"]) for s in summaries)
        failed_steps = sum(int(s["failed"]) for s in summaries)
        not_run = sum(1 for s in summaries if s["status"] == "NOT_RUN")
        return {
            "file": str(path),
            "totalCommands": len(entries),
            "chunkCount": total_chunks,
            "ok": ok_steps,
            "failed": failed_steps,
            "notRunChunks": not_run,
            "chunks": summaries,
        }

    # --- Observations & artifacts ---

    def latest_observation(self) -> dict[str, Any]:
        return self._request_json("GET", "/v1/observations/latest")

    def download_latest_image(self, output_path: str | Path) -> dict[str, Any]:
        _, headers, data = self._request_raw("GET", "/v1/observations/latest/image", accept="image/jpeg")
        expected_sha = (headers.get("x-cma-image-sha256") or "").strip().lower()
        if not expected_sha:
            etag = (headers.get("etag") or "").strip().strip('"').lower()
            if _is_hex_sha256(etag):
                expected_sha = etag
        actual_sha = hashlib.sha256(data).hexdigest().lower()
        if not expected_sha:
            raise BridgeError(
                "Bridge response for /v1/observations/latest/image omitted X-CMA-Image-SHA256 header.",
                code="sha256_missing",
            )
        if actual_sha != expected_sha:
            raise BridgeError(
                f"Observation image SHA-256 mismatch (header={expected_sha}, actual={actual_sha}).",
                code="sha256_mismatch",
            )
        dest = Path(output_path).expanduser().resolve()
        _atomic_write_bytes(dest, data)
        frame_raw = headers.get("x-cma-frame-id")
        frame_id = (
            int(frame_raw.strip())
            if frame_raw and _ASCII_INT_RE.fullmatch(frame_raw.strip())
            else frame_raw
        )
        return {
            "path": str(dest),
            "bytes": len(data),
            "sha256": actual_sha,
            "frameId": frame_id,
            "verified": True,
        }

    def list_artifacts(self, category: str = "", limit: int = 128) -> dict[str, Any]:
        cat = (category or "").strip()
        if not cat:
            return self._request_json("GET", "/v1/artifacts")
        lim = max(1, min(512, int(limit)))
        qs = urllib.parse.urlencode({"category": cat, "limit": lim})
        return self._request_json("GET", f"/v1/artifacts?{qs}")

    def download_artifact(
        self,
        artifact_id: str,
        output_path: str | Path,
        *,
        expected_sha256: str | None = None,
    ) -> dict[str, Any]:
        art_id_raw = (artifact_id or "").strip()
        if not art_id_raw:
            raise UsageError("artifact_id cannot be empty.")
        if not _is_hex_sha256(art_id_raw):
            raise UsageError(
                f"artifact_id must be a 64-character hexadecimal SHA-256 ID (got '{art_id_raw}')."
            )
        art_id = art_id_raw.upper()
        encoded = urllib.parse.quote(art_id, safe="")
        _, headers, data = self._request_raw("GET", f"/v1/artifacts/{encoded}", accept="*/*")
        actual_sha = hashlib.sha256(data).hexdigest().lower()

        header_sha = (headers.get("x-cma-artifact-sha256") or "").strip().lower()
        if not header_sha:
            etag = (headers.get("etag") or "").strip().strip('"').lower()
            if _is_hex_sha256(etag):
                header_sha = etag

        expected = ((expected_sha256 or "").strip() or header_sha).lower()
        if expected and actual_sha != expected:
            raise BridgeError(
                f"Artifact '{art_id}' SHA-256 mismatch (expected={expected}, actual={actual_sha}).",
                code="sha256_mismatch",
            )

        dest = Path(output_path).expanduser().resolve()
        _atomic_write_bytes(dest, data)
        disk_sha = hashlib.sha256(dest.read_bytes()).hexdigest().lower()
        if disk_sha != actual_sha:
            raise BridgeError(
                f"Artifact '{art_id}' post-write SHA-256 verification failed ({disk_sha} != {actual_sha}).",
                code="sha256_mismatch",
            )
        return {
            "artifactId": headers.get("x-cma-artifact-id") or art_id,
            "category": headers.get("x-cma-artifact-category") or "",
            "path": str(dest),
            "bytes": len(data),
            "sha256": actual_sha,
            "contentType": headers.get("content-type") or "",
            "verified": bool(expected),
        }


# --- CLI parsing helpers ---


def _validate_uuid(value: str, label: str) -> str:
    try:
        return str(uuid.UUID(str(value).strip()))
    except (ValueError, AttributeError) as exc:
        raise UsageError(f"{label} must be a valid UUID (got '{value}').") from exc


def _parse_bool_arg(raw: str) -> bool:
    low = str(raw).strip().lower()
    if low in {"true", "1", "yes", "on"}:
        return True
    if low in {"false", "0", "no", "off"}:
        return False
    raise argparse.ArgumentTypeError(f"Expected true or false, got '{raw}'.")


def _add_json_flag(parser: argparse.ArgumentParser) -> None:
    parser.add_argument(
        "--json",
        action="store_true",
        default=argparse.SUPPRESS,
        help="Emit structured JSON envelope.",
    )


def _add_bridge_target_flags(parser: argparse.ArgumentParser, *, include_session_guard: bool = False) -> None:
    parser.add_argument("--instance", dest="instance", default=None, help="Prism instance ID or exact display name.")
    parser.add_argument(
        "--base-url",
        dest="base_url",
        default=None,
        help="Explicit loopback bridge URL (strictly http://127.0.0.1:<port>).",
    )
    parser.add_argument(
        "--token-file",
        dest="token_file",
        default=None,
        help="Path to config/cma/bridge-token.txt (never echoed).",
    )
    if include_session_guard:
        parser.add_argument(
            "--expected-pid",
            dest="expected_pid",
            type=int,
            default=None,
            help="Refuse dispatch if active bridge PID differs.",
        )
        parser.add_argument(
            "--expected-start-time",
            dest="expected_start_time",
            default=None,
            help="Refuse dispatch if active bridge process start time (ISO-8601 UTC) differs.",
        )


def _as_json(args: argparse.Namespace) -> bool:
    return bool(getattr(args, "json", False))


def _resolve_from_args(args: argparse.Namespace) -> BridgeConnection:
    instance_id = getattr(args, "instance", None)
    repo = getattr(args, "repo", None)
    prism = getattr(args, "prism", None)
    shadow = getattr(args, "shadow", None)
    shadow_ws: Path | None = None
    if instance_id:
        shadow_ws = _resolve_shadow_workspace_best_effort(repo=repo, prism=prism, shadow=shadow)
    return resolve_bridge(
        instance_id=instance_id,
        base_url=getattr(args, "base_url", None),
        token_file=getattr(args, "token_file", None),
        prism_root=prism,
        expected_pid=getattr(args, "expected_pid", None),
        expected_start_time=getattr(args, "expected_start_time", None),
        shadow_workspace=shadow_ws,
    )


def _load_json_object_input(inline: str | None, file_path: str | None, *, label: str) -> dict[str, Any]:
    if inline is not None and file_path is not None:
        raise UsageError(f"Pass either --{label} or --{label}-file, not both.")
    if inline is None and file_path is None:
        return {}
    if file_path is not None:
        path = Path(file_path).expanduser()
        if not path.is_file():
            raise UsageError(f"JSON file not found: {path}")
        try:
            raw = path.read_text(encoding="utf-8-sig")
        except (OSError, UnicodeDecodeError) as exc:
            raise UsageError(f"Failed to read JSON file {path}: {exc}") from exc
    elif inline == "-":
        try:
            raw = sys.stdin.read()
        except (OSError, UnicodeDecodeError) as exc:
            raise UsageError(f"Failed to read JSON from stdin for --{label}: {exc}") from exc
    else:
        raw = inline
    raw = raw.lstrip("\ufeff")
    try:
        parsed = json.loads(raw)
    except json.JSONDecodeError as exc:
        raise UsageError(f"Invalid JSON for --{label}: {exc}") from exc
    if not isinstance(parsed, dict):
        raise UsageError(f"--{label} must decode to a JSON object.")
    return parsed


# --- CLI handlers ---


def _handle_status(args: argparse.Namespace) -> int:
    as_json = _as_json(args)
    tokens: list[str] = []
    paths_info: dict[str, Any] = {}
    try:
        paths = resolve_paths(
            repo=getattr(args, "repo", None),
            prism=getattr(args, "prism", None),
            shadow=getattr(args, "shadow", None),
        )
        paths_info = {
            "repoRoot": str(paths.repo_root),
            "prismRoot": str(paths.prism_root),
            "shadowRoot": str(paths.shadow_root),
            "shadowWorkspace": str(paths.shadow_workspace),
            "configFile": str(paths.config_file),
        }
    except CmaError as exc:
        paths_info = {
            "repoRoot": None,
            "prismRoot": str(resolve_prism_root(getattr(args, "prism", None))),
            "shadowRoot": str(resolve_shadow_root(getattr(args, "shadow", None))),
            "warning": str(exc),
        }

    payload: dict[str, Any] = {"paths": paths_info, "bridge": None}
    lines = [
        f"repo:   {paths_info.get('repoRoot') or '(not found)'}",
        f"prism:  {paths_info.get('prismRoot')}",
        f"shadow: {paths_info.get('shadowWorkspace') or paths_info.get('shadowRoot')}",
    ]

    if getattr(args, "instance", None) or getattr(args, "base_url", None) or getattr(args, "token_file", None):
        conn = _resolve_from_args(args)
        tokens.append(conn.token)
        client = BridgeClient(conn)
        health = client.health()
        status_data = client.status()
        local_cfg = read_bridge_toml(conn.game_root / "config" / "cma" / "cma-client.toml") if conn.game_root else None
        payload["bridge"] = {
            "baseUrl": conn.base_url,
            "instanceId": conn.instance_id,
            "pid": conn.pid,
            "startTimeUtc": conn.start_time_utc,
            "tokenSha256Prefix": token_sha256_prefix(conn.token),
            "health": health,
            "status": status_data,
            "localConfig": local_cfg,
        }
        lines.extend(
            [
                f"bridge: {conn.base_url} (instance={conn.instance_id or 'direct'}, pid={conn.pid or 'n/a'})",
                f"state:  running={status_data.get('running')} armed={status_data.get('armed')} "
                f"mp={status_data.get('multiplayerConnected')} queue={status_data.get('queueDepth')}",
                f"token:  sha256:{token_sha256_prefix(conn.token)}...",
            ]
        )

    return emit_success("status", payload, as_json=as_json, text="\n".join(lines), tokens=tokens)


def _handle_auth_status(args: argparse.Namespace) -> int:
    as_json = _as_json(args)
    tokens: list[str] = []
    inst_ref = getattr(args, "instance", None)
    base_url = getattr(args, "base_url", None)
    token_file = getattr(args, "token_file", None)

    local_cfg: dict[str, Any] | None = None
    game_root: Path | None = None
    resolved_id: str | None = inst_ref
    token_prefix: str | None = None
    live_status: dict[str, Any] | None = None
    control_info: dict[str, Any] | None = None
    live_error: str | None = None
    conn: BridgeConnection | None = None

    if inst_ref and not base_url:
        p_root = resolve_prism_root(getattr(args, "prism", None))
        s_ws = _resolve_shadow_workspace_best_effort(
            repo=getattr(args, "repo", None),
            prism=p_root,
            shadow=getattr(args, "shadow", None),
        )
        from .instance import resolve_instance

        inst = resolve_instance(inst_ref, p_root, s_ws)
        resolved_id = str(_attr(inst, "instance_id", "instanceId", "id", "name", default=inst_ref))
        raw_gr = _attr(inst, "game_root", "gameRoot")
        if raw_gr:
            game_root = Path(raw_gr)
            local_cfg = read_bridge_toml(game_root / "config" / "cma" / "cma-client.toml")
            tok_path = Path(token_file).expanduser() if token_file else (game_root / "config" / "cma" / "bridge-token.txt")
            if tok_path.is_file():
                try:
                    raw_tok = load_bridge_token(tok_path)
                    tokens.append(raw_tok)
                    token_prefix = token_sha256_prefix(raw_tok)
                except BridgeError:
                    token_prefix = None

    try:
        conn = _resolve_from_args(args)
        tokens.append(conn.token)
        token_prefix = token_sha256_prefix(conn.token)
        if conn.game_root and local_cfg is None:
            game_root = conn.game_root
            local_cfg = read_bridge_toml(conn.game_root / "config" / "cma" / "cma-client.toml")
        client = BridgeClient(conn)
        live_status = client.status()
        try:
            control_info = {"supported": True, **client.control_status()}
        except BridgeError as exc:
            reason = redact_text(str(exc), extra_tokens=tokens)
            if exc.status_code == 503:
                control_info = {"supported": False, "reason": reason}
            else:
                control_info = {"supported": False, "statusCode": exc.status_code, "reason": reason}
    except BridgeError as exc:
        if not inst_ref or base_url:
            raise
        live_error = redact_text(str(exc), extra_tokens=tokens)

    data: dict[str, Any] = {
        "instanceId": resolved_id,
        "baseUrl": conn.base_url if conn else None,
        "live": live_status is not None,
        "liveError": live_error,
        "status": live_status,
        "control": control_info,
        "localConfig": local_cfg,
        "tokenPresent": token_prefix is not None,
        "tokenSha256Prefix": token_prefix,
    }
    lines = [
        f"instance: {resolved_id or 'direct'}",
        f"live:     {data['live']}" + (f" ({conn.base_url})" if conn else f" ({live_error})"),
        f"token:    {'sha256:' + token_prefix + '...' if token_prefix else 'missing'}",
    ]
    if live_status:
        lines.append(
            f"bridge:   armed={live_status.get('armed')} mp={live_status.get('multiplayerConnected')} "
            f"allowMp={live_status.get('allowMultiplayerControl')} queue={live_status.get('queueDepth')}"
        )
    if control_info:
        lines.append(f"control:  supported={control_info.get('supported')}")
    if local_cfg:
        lines.append(
            f"toml:     enabled={local_cfg.get('enabled')} port={local_cfg.get('port')} "
            f"autoArm={local_cfg.get('autoArmOnStart')} allowMp={local_cfg.get('allowMultiplayerControl')} "
            f"suppressMouseGrab={local_cfg.get('suppressMouseGrab')} allowBg={local_cfg.get('allowBackgroundControl')}"
        )
    return emit_success("auth status", data, as_json=as_json, text="\n".join(lines), tokens=tokens)


def _handle_auth_config(args: argparse.Namespace) -> int:
    as_json = _as_json(args)
    bridge_updates: dict[str, Any] = {}
    control_updates: dict[str, Any] = {}

    if args.enable:
        bridge_updates["enabled"] = True
    elif args.disable:
        bridge_updates["enabled"] = False
    if args.port is not None:
        bridge_updates["port"] = int(args.port)
    if args.auto_arm is not None:
        bridge_updates["autoArmOnStart"] = args.auto_arm
    if args.allow_mp is not None:
        bridge_updates["allowMultiplayerControl"] = args.allow_mp
    if args.suppress_mouse_grab is not None:
        bridge_updates["suppressMouseGrab"] = args.suppress_mouse_grab
    if args.allow_bg_control is not None:
        control_updates["allowBackgroundControl"] = args.allow_bg_control

    if not bridge_updates and not control_updates:
        raise UsageError(
            "Specify at least one setting to change (--port, --enable, --disable, --auto-arm, "
            "--allow-mp, --suppress-mouse-grab, --allow-bg-control)."
        )

    p_root = resolve_prism_root(getattr(args, "prism", None))
    s_ws = _resolve_shadow_workspace_best_effort(
        repo=getattr(args, "repo", None),
        prism=p_root,
        shadow=getattr(args, "shadow", None),
    )
    from .instance import list_instances, resolve_instance

    inst = resolve_instance(args.instance, p_root, s_ws, strict_process_check=True)
    resolved_id = str(_attr(inst, "instance_id", "instanceId", "id", "name", default=args.instance))
    raw_gr = _attr(inst, "game_root", "gameRoot")
    if not raw_gr:
        raise UsageError(f"Resolved instance '{resolved_id}' has no gameRoot.")
    game_root = Path(os.path.abspath(str(raw_gr)))
    raw_ip = _attr(inst, "instance_path", "instancePath")
    instances_root = Path(os.path.abspath(str(raw_ip))).parent if raw_ip else game_root.parent
    assert_no_reparse_components(game_root, stop_at=instances_root)

    # Safety gate 1: refuse editing config of a running instance.
    is_running = bool(_attr(inst, "running", default=False))
    if not is_running:
        _, reg = _read_registry_json(game_root, s_ws)
        if reg and reg.get("processActive"):
            reg_pid = reg.get("processId")
            if isinstance(reg_pid, int) and reg_pid > 0 and _is_process_alive(
                reg_pid, expected_start_time=reg.get("processStartedAt")
            ):
                is_running = True
    if is_running:
        raise SafetyError(
            f"Refusing to edit cma-client.toml while instance '{resolved_id}' is running. "
            "Quit the client first (`cma instance quit --id ...`).",
            code="instance_running",
        )

    toml_path = game_root / "config" / "cma" / "cma-client.toml"
    current = read_bridge_toml(toml_path)
    eff_enabled = bool(bridge_updates.get("enabled", current.get("enabled", False)))
    raw_eff_port = bridge_updates.get("port", current.get("port", 0))
    if isinstance(raw_eff_port, bool):
        eff_port = 0
    else:
        try:
            eff_port = int(raw_eff_port or 0)
        except (TypeError, ValueError):
            eff_port = 0
    if eff_enabled and eff_port == 0:
        eff_port = DEFAULT_BRIDGE_PORT

    # Safety gate 2: reject duplicate enabled bridge port across Prism instances.
    if eff_enabled and eff_port > 0:
        for other in list_instances(p_root, s_ws):
            other_id = str(_attr(other, "instance_id", "instanceId", "id", "name", default=""))
            other_gr = _attr(other, "game_root", "gameRoot")
            if not other_gr:
                continue
            if os.path.normcase(os.path.abspath(str(other_gr))) == os.path.normcase(os.path.abspath(str(game_root))):
                continue
            try:
                other_cfg = read_bridge_toml(Path(other_gr) / "config" / "cma" / "cma-client.toml")
            except OSError:
                continue
            if not other_cfg.get("enabled"):
                continue
            raw_other_port = other_cfg.get("port")
            if isinstance(raw_other_port, bool):
                continue
            try:
                other_port = int(raw_other_port or 0)
            except (TypeError, ValueError):
                continue
            if other_port == 0:
                other_port = DEFAULT_BRIDGE_PORT
            if other_port == eff_port:
                raise SafetyError(
                    f"Bridge port {eff_port} is already enabled on Prism instance '{other_id}'. "
                    "Choose a unique loopback port per instance.",
                    code="duplicate_bridge_port",
                )

    result = edit_bridge_toml(
        toml_path,
        bridge_updates=bridge_updates,
        control_updates=control_updates,
        dry_run=bool(args.dry_run),
    )
    payload = {"instanceId": resolved_id, **result}
    s = result["settings"]
    mode = "dry-run" if args.dry_run else "updated"
    text = (
        f"cma-client.toml ({mode}) for {resolved_id}: "
        f"enabled={s['enabled']} port={s['port']} autoArm={s['autoArmOnStart']} "
        f"allowMp={s['allowMultiplayerControl']} suppressMouseGrab={s['suppressMouseGrab']} "
        f"allowBg={s['allowBackgroundControl']}"
    )
    return emit_success("auth config", payload, as_json=as_json, text=text)


def _handle_auth_arm(args: argparse.Namespace) -> int:
    as_json = _as_json(args)
    conn = _resolve_from_args(args)
    client = BridgeClient(conn)
    res = client.arm()
    text = f"armed={res.get('armed')} allowMultiplayerControl={res.get('allowMultiplayerControl')} ({res.get('message', '')})"
    return emit_success("auth arm", res, as_json=as_json, text=text, tokens=[conn.token])


def _handle_auth_disarm(args: argparse.Namespace) -> int:
    as_json = _as_json(args)
    conn = _resolve_from_args(args)
    client = BridgeClient(conn)
    res = client.disarm()
    text = f"armed={res.get('armed')} allowMultiplayerControl={res.get('allowMultiplayerControl')} ({res.get('message', '')})"
    return emit_success("auth disarm", res, as_json=as_json, text=text, tokens=[conn.token])


_LEASE_HANDLE_RE = re.compile(r"^[A-Za-z0-9._-]{1,64}$")
_GENERATED_LEASE_HANDLE_RE = re.compile(r"^lease-[0-9a-f]{16}$", re.IGNORECASE)


def _bridge_credential_fingerprint(token: str) -> str:
    return hashlib.sha256((token or "").encode("utf-8")).hexdigest()


def _lease_store_dir(conn: BridgeConnection) -> Path:
    if conn.runtime_root is not None:
        base = Path(os.path.abspath(str(conn.runtime_root))) / "runtime" / "leases"
    else:
        base = Path(os.path.abspath(str(get_cli_config_path().parent))) / "leases"
    assert_no_reparse_components(base)
    return base


def _save_private_lease(
    conn: BridgeConnection,
    lease_token: str,
    *,
    owner_id: str | None = None,
    payload: dict[str, Any] | None = None,
) -> tuple[str, Path]:
    store_dir = _lease_store_dir(conn)
    store_dir.mkdir(parents=True, exist_ok=True)
    if not is_windows():
        try:
            os.chmod(store_dir, 0o700)
        except OSError:
            pass
    handle = f"lease-{uuid.uuid4().hex[:16]}"
    lease_path = assert_path_within(store_dir, store_dir / f"{handle}.json")
    record = {
        "handle": handle,
        "leaseToken": lease_token,
        "ownerId": owner_id or (payload or {}).get("ownerId"),
        "baseUrl": conn.base_url,
        "instanceId": conn.instance_id,
        "bridgeTokenSha256": _bridge_credential_fingerprint(conn.token),
    }
    atomic_write_text(lease_path, json.dumps(record, indent=2) + "\n")
    if not is_windows():
        try:
            os.chmod(lease_path, 0o600)
        except OSError:
            pass
    return handle, lease_path


def _validate_stored_lease_binding(conn: BridgeConnection, handle: str, data: dict[str, Any]) -> str:
    stored_url = str(data.get("baseUrl") or "").strip().rstrip("/")
    target_url = (conn.base_url or "").strip().rstrip("/")
    if not stored_url or stored_url.lower() != target_url.lower():
        raise SafetyError(
            f"Refusing to use lease handle '{handle}' on bridge {target_url}: it was issued for {stored_url or '<unknown>'}.",
            code="lease_bridge_mismatch",
        )
    stored_inst = str(data.get("instanceId") or "").strip()
    target_inst = str(conn.instance_id or "").strip()
    if stored_inst and target_inst and stored_inst.lower() != target_inst.lower():
        raise SafetyError(
            f"Refusing to use lease handle '{handle}' on instance '{target_inst}': it was issued for '{stored_inst}'.",
            code="lease_bridge_mismatch",
        )
    stored_fp = str(data.get("bridgeTokenSha256") or "").strip().lower()
    target_fp = _bridge_credential_fingerprint(conn.token)
    if not stored_fp or not hmac.compare_digest(stored_fp, target_fp):
        raise SafetyError(
            f"Refusing to use lease handle '{handle}': issuing bridge credential does not match target bridge.",
            code="lease_bridge_mismatch",
        )
    tok = str(data.get("leaseToken") or "").strip()
    if not tok:
        raise UsageError(f"Stored lease '{handle}' has no leaseToken.", code="lease_handle_invalid")
    return tok


def _resolve_lease_input(
    conn: BridgeConnection,
    *,
    lease_handle: str | None = None,
    lease_token: str | None = None,
    required: bool = False,
) -> tuple[str | None, Path | None]:
    handle = (lease_handle or "").strip()
    raw_tok = (lease_token or "").strip()
    if handle:
        if not _LEASE_HANDLE_RE.fullmatch(handle):
            raise UsageError(f"Invalid --lease-handle '{handle}'.", code="invalid_lease_handle")
        store_dir = _lease_store_dir(conn)
        lease_path = assert_path_within(store_dir, store_dir / f"{handle}.json")
        if not lease_path.is_file():
            raise UsageError(f"Stored lease handle not found: {handle}", code="lease_handle_not_found")
        try:
            data = json.loads(lease_path.read_text(encoding="utf-8"))
        except (OSError, json.JSONDecodeError) as exc:
            raise UsageError(f"Failed to read stored lease '{handle}': {exc}", code="lease_handle_invalid") from exc
        if not isinstance(data, dict):
            raise UsageError(f"Stored lease '{handle}' is malformed.", code="lease_handle_invalid")
        tok = _validate_stored_lease_binding(conn, handle, data)
        return tok, lease_path
    if raw_tok:
        if _GENERATED_LEASE_HANDLE_RE.fullmatch(raw_tok):
            store_dir = _lease_store_dir(conn)
            candidate = assert_path_within(store_dir, store_dir / f"{raw_tok}.json")
            if not candidate.is_file():
                raise UsageError(f"Stored lease handle not found: {raw_tok}", code="lease_handle_not_found")
            try:
                data = json.loads(candidate.read_text(encoding="utf-8"))
            except (OSError, json.JSONDecodeError) as exc:
                raise UsageError(f"Failed to read stored lease '{raw_tok}': {exc}", code="lease_handle_invalid") from exc
            if not isinstance(data, dict):
                raise UsageError(f"Stored lease '{raw_tok}' is malformed.", code="lease_handle_invalid")
            tok = _validate_stored_lease_binding(conn, raw_tok, data)
            return tok, candidate
        return raw_tok, None
    if required:
        raise UsageError("Specify --lease-handle <handle> (returned by `cma auth lease claim`) or --lease <token>.")
    return None, None


def _handle_auth_lease(args: argparse.Namespace) -> int:
    as_json = _as_json(args)
    conn = _resolve_from_args(args)
    client = BridgeClient(conn)
    op = args.lease_op
    tokens = [conn.token]
    if op == "status":
        res = client.control_status()
        text = json.dumps(res, indent=2, ensure_ascii=False)
    elif op == "claim":
        res = client.control_claim(args.owner)
        lease_tok = res.get("leaseToken") or (res.get("lease") or {}).get("leaseToken")
        if isinstance(lease_tok, str) and lease_tok.strip():
            tokens.append(lease_tok.strip())
            handle, _ = _save_private_lease(conn, lease_tok.strip(), owner_id=args.owner, payload=res)
            res = dict(res)
            res["leaseHandle"] = handle
            text = (
                f"lease claimed: leaseHandle={handle} "
                f"(token stored privately; pass --lease-handle {handle} to renew/release/call)"
            )
        else:
            text = json.dumps(res, indent=2)
    elif op == "renew":
        tok, _ = _resolve_lease_input(
            conn,
            lease_handle=getattr(args, "lease_handle", None),
            lease_token=getattr(args, "lease", None),
            required=True,
        )
        assert tok is not None
        tokens.append(tok)
        res = client.control_renew(tok)
        text = "lease renewed"
    elif op == "release":
        tok, lease_path = _resolve_lease_input(
            conn,
            lease_handle=getattr(args, "lease_handle", None),
            lease_token=getattr(args, "lease", None),
            required=True,
        )
        assert tok is not None
        tokens.append(tok)
        res = client.control_release(tok)
        if lease_path is not None:
            try:
                lease_path.unlink(missing_ok=True)
            except OSError:
                pass
        text = "lease release accepted"
    else:
        raise UsageError(f"Unknown lease operation: {op}")
    return emit_success(f"auth lease {op}", res, as_json=as_json, text=text, tokens=tokens)


def _handle_reset(args: argparse.Namespace) -> int:
    as_json = _as_json(args)
    if not args.confirm:
        raise SafetyError(
            "Emergency reset requires --confirm. This cancels active actions/plans and schedules input cleanup.",
            code="confirm_required",
        )
    conn = _resolve_from_args(args)
    client = BridgeClient(conn)
    res = client.reset()
    text = f"reset accepted on {conn.base_url}: {res.get('message', 'scheduled')}"
    return emit_success("reset", res, as_json=as_json, text=text, tokens=[conn.token])


def _handle_call(args: argparse.Namespace) -> int:
    as_json = _as_json(args)
    params = _load_json_object_input(args.params, args.params_file, label="params")
    conn = _resolve_from_args(args)
    lease_tok, _ = _resolve_lease_input(
        conn,
        lease_handle=getattr(args, "lease_handle", None),
        lease_token=getattr(args, "lease", None),
        required=False,
    )
    tokens = [conn.token] + ([lease_tok] if lease_tok else [])
    client = BridgeClient(conn)
    res = client.call_action(
        args.action,
        params,
        timeout_ticks=args.timeout_ticks,
        wall_timeout=args.wall_timeout,
        lease_token=lease_tok,
        expected_screen_epoch=args.screen_epoch,
    )
    status = str(res.get("status") or "").upper()
    if status != "SUCCEEDED":
        msg = redact_text(
            str(res.get("message") or f"Action '{args.action}' ended with status {status}"),
            extra_tokens=tokens,
        )
        err = BridgeError(
            msg,
            status_code=None,
            code=f"action_{status.lower()}",
            details=redact_obj(res, extra_tokens=tokens),
        )
        return emit_error("call", err, as_json=as_json, tokens=tokens)

    lines = [f"{res.get('action', args.action)}: {status}" + (f" - {res.get('message')}" if res.get("message") else "")]
    if res.get("data") is not None:
        lines.append(json.dumps(res["data"], indent=2, ensure_ascii=False))
    incidents = res.get("incidents")
    if isinstance(incidents, list) and incidents:
        lines.append(f"incidents ({len(incidents)}): {json.dumps(incidents, ensure_ascii=False)}")
    return emit_success("call", res, as_json=as_json, text="\n".join(lines), tokens=tokens)


def _format_plan_events_lines(events_resp: Any) -> list[str]:
    if not isinstance(events_resp, dict):
        return []
    events = events_resp.get("events") or []
    latest = events_resp.get("latestSequence")
    truncated = bool(events_resp.get("truncated"))
    header = f"events ({len(events)}"
    if latest is not None:
        header += f", latestSequence={latest}"
    if truncated:
        header += ", truncated=true"
    header += "):"
    lines = [header]
    for ev in events:
        if not isinstance(ev, dict):
            continue
        seq = ev.get("sequence", "?")
        ev_type = ev.get("type", "?")
        ev_data = ev.get("data")
        summary = ""
        if isinstance(ev_data, dict) and ev_data:
            parts: list[str] = []
            for key, label in (
                ("stepId", "step"),
                ("action", "action"),
                ("status", "status"),
                ("reason", "reason"),
                ("message", "message"),
            ):
                if ev_data.get(key):
                    parts.append(f"{label}={ev_data[key]}")
            if parts:
                summary = " " + " ".join(parts)
            else:
                summary = " " + json.dumps(ev_data, ensure_ascii=False, separators=(",", ":"))
        lines.append(f"  #{seq} {ev_type}{summary}")
    return lines


def _handle_plan_run(args: argparse.Namespace) -> int:
    as_json = _as_json(args)
    if args.plan is None and args.file is None:
        raise UsageError("Specify --file <plan.json> or --plan <json|->.")
    plan_obj = _load_json_object_input(args.plan, args.file, label="plan")
    conn = _resolve_from_args(args)
    lease_tok, _ = _resolve_lease_input(
        conn,
        lease_handle=getattr(args, "lease_handle", None),
        lease_token=getattr(args, "lease", None),
        required=False,
    )
    tokens = [conn.token] + ([lease_tok] if lease_tok else [])
    client = BridgeClient(conn)
    submitted = client.submit_plan(plan_obj, lease_token=lease_tok)
    plan_id = str(submitted["planId"])
    if args.no_wait:
        text = f"plan submitted: {plan_id}"
        return emit_success("plan run", submitted, as_json=as_json, text=text, tokens=tokens)
    snapshot = client.wait_plan(plan_id, wall_timeout=args.wall_timeout)
    plan_block = snapshot.get("plan") if isinstance(snapshot.get("plan"), dict) else {}
    st = str(plan_block.get("status") or "UNKNOWN")
    msg = str(plan_block.get("message") or "")
    if st != "SUCCEEDED":
        err = BridgeError(
            redact_text(f"Plan {plan_id} finished with status {st}: {msg}".strip(), extra_tokens=tokens),
            code=f"plan_{st.lower()}",
            details=redact_obj(snapshot, extra_tokens=tokens),
        )
        return emit_error("plan run", err, as_json=as_json, tokens=tokens)
    text = f"plan {plan_id}: {st}" + (f" - {msg}" if msg else "")
    return emit_success("plan run", snapshot, as_json=as_json, text=text, tokens=tokens)


def _handle_plan_commands(args: argparse.Namespace) -> int:
    as_json = _as_json(args)
    conn = _resolve_from_args(args)
    lease_tok, _ = _resolve_lease_input(
        conn,
        lease_handle=getattr(args, "lease_handle", None),
        lease_token=getattr(args, "lease", None),
        required=False,
    )
    tokens = [conn.token] + ([lease_tok] if lease_tok else [])
    client = BridgeClient(conn)
    summary = client.run_commands_file(
        args.file,
        chunk=args.chunk,
        feedback_ticks=args.feedback_ticks,
        on_failure=args.on_failure,
        lease_token=lease_tok,
        chunk_timeout=args.chunk_timeout,
    )
    lines = [
        f"commands: {summary['totalCommands']} command(s) in {summary['chunkCount']} chunk(s)",
    ]
    for ch in summary["chunks"]:
        approx = "" if ch.get("outcomeComplete", True) else " (journal truncated)"
        lines.append(
            f"  chunk {ch['chunk']}/{ch['of']} lines {ch['firstLine']}-{ch['lastLine']}: "
            f"{ch['steps']} steps, {ch['ok']} ok, {ch['failed']} failed [{ch['status']}]{approx}"
        )
        for fail in ch.get("failures", [])[:5]:
            lines.append(f"    line {fail['line']}: {fail['command']} -> {fail['reason']}")
        extra = len(ch.get("failures", [])) - 5
        if extra > 0:
            lines.append(f"    ... {extra} more failed step(s)")
    lines.append(
        f"total: {summary['totalCommands']} commands, {summary['ok']} ok, "
        f"{summary['failed']} failed, {summary['notRunChunks']} chunk(s) not run"
    )

    if summary["failed"] > 0 or summary["notRunChunks"] > 0:
        if not as_json:
            sys.stdout.write(redact_text("\n".join(lines), extra_tokens=tokens) + "\n")
        err = CmaError(
            f"Command plan finished with {summary['failed']} failed step(s) and {summary['notRunChunks']} skipped chunk(s).",
            code="plan_commands_failed",
            details=redact_obj(summary, extra_tokens=tokens),
            exit_code=EXIT_FAIL,
        )
        return emit_error("plan commands", err, as_json=as_json, tokens=tokens)
    return emit_success("plan commands", summary, as_json=as_json, text="\n".join(lines), tokens=tokens)


def _handle_plan_status(args: argparse.Namespace) -> int:
    as_json = _as_json(args)
    conn = _resolve_from_args(args)
    client = BridgeClient(conn)
    snapshot = client.get_plan(args.plan_id, wait_millis=args.wait_millis)
    payload: dict[str, Any] = dict(snapshot)
    plan_block = snapshot.get("plan") if isinstance(snapshot.get("plan"), dict) else {}
    lines = [
        f"plan {args.plan_id}: status={plan_block.get('status')} "
        f"message={plan_block.get('message', '')}".rstrip()
    ]
    if args.events:
        events_resp = client.plan_events(
            args.plan_id,
            after=args.after,
            limit=args.limit,
            wait_millis=args.wait_millis,
        )
        payload["events"] = events_resp
        lines.extend(_format_plan_events_lines(events_resp))
    return emit_success("plan status", payload, as_json=as_json, text="\n".join(lines), tokens=[conn.token])


def _handle_plan_wait(args: argparse.Namespace) -> int:
    as_json = _as_json(args)
    conn = _resolve_from_args(args)
    client = BridgeClient(conn)
    snapshot = client.wait_plan(
        args.plan_id,
        wall_timeout=args.timeout,
        poll_wait_millis=args.wait_millis,
    )
    payload: dict[str, Any] = dict(snapshot)
    plan_block = snapshot.get("plan") if isinstance(snapshot.get("plan"), dict) else {}
    st = str(plan_block.get("status") or "UNKNOWN")
    msg = str(plan_block.get("message") or "")
    lines = [f"plan {args.plan_id}: status={st}" + (f" message={msg}" if msg else "")]
    if args.events:
        events_resp = client.plan_events(
            args.plan_id,
            after=args.after,
            limit=args.limit,
            wait_millis=0,
        )
        payload["events"] = events_resp
        lines.extend(_format_plan_events_lines(events_resp))
    return emit_success("plan wait", payload, as_json=as_json, text="\n".join(lines), tokens=[conn.token])


def _handle_plan_cancel(args: argparse.Namespace) -> int:
    as_json = _as_json(args)
    conn = _resolve_from_args(args)
    client = BridgeClient(conn)
    res = client.cancel_plan(args.plan_id)
    text = f"plan {args.plan_id}: cancellationAccepted={res.get('cancellationAccepted')}"
    return emit_success("plan cancel", res, as_json=as_json, text=text, tokens=[conn.token])


def _handle_plan_list(args: argparse.Namespace) -> int:
    as_json = _as_json(args)
    conn = _resolve_from_args(args)
    client = BridgeClient(conn)
    res = client.list_plans(limit=args.limit)
    plans = res.get("plans") or []
    lines = [f"plans ({len(plans)}):"]
    for p in plans:
        if isinstance(p, dict):
            lines.append(f"  {p.get('planId', '?')}  {p.get('status', '?'):<16}  {p.get('name', '')}")
    return emit_success("plan list", res, as_json=as_json, text="\n".join(lines), tokens=[conn.token])


# --- Subcommand registration ---


def register_bridge_commands(subparsers: argparse._SubParsersAction) -> None:
    """Register `status`, `auth`, `reset`, `call`, and `plan` subcommands on the root parser."""
    fmt = argparse.RawDescriptionHelpFormatter

    # 1. cma status
    p_status = subparsers.add_parser(
        "status",
        help="Show CLI paths and optional live bridge status.",
        description="Display resolved CMA paths (repo, Prism, shadow workspace) and, when targeted, live /v1/status.",
        formatter_class=fmt,
        epilog=(
            "Exit codes: 0=ok, 1=error, 2=usage/safety, 3=bridge\n"
            "Safety: strictly IPv4 127.0.0.1; bearer token is never printed (SHA-256 prefix only).\n"
            "Examples:\n"
            "  cma status --json\n"
            "  cma status --instance VaultHunters --json"
        ),
    )
    _add_bridge_target_flags(p_status)
    _add_json_flag(p_status)
    p_status.set_defaults(handler=_handle_status, command_label="status")

    # 2. cma auth
    p_auth = subparsers.add_parser(
        "auth",
        help="Inspect/edit bridge config, arm/disarm over HTTP, and manage control leases.",
        description="Manage CMA bridge authentication, local cma-client.toml settings, and background control leases.",
        formatter_class=fmt,
        epilog=(
            "Exit codes: 0=ok, 1=error, 2=usage/safety, 3=bridge\n"
            "Examples:\n"
            "  cma auth status --instance VaultHunters\n"
            "  cma auth config --instance VaultHunters --enable --port 47653 --suppress-mouse-grab true\n"
            "  cma auth arm --instance VaultHunters"
        ),
    )
    auth_sub = p_auth.add_subparsers(dest="auth_op", metavar="<op>")
    auth_sub.required = True

    p_auth_status = auth_sub.add_parser(
        "status",
        help="Show live /v1/status, /v1/control, local TOML, and token SHA-256 prefix.",
        formatter_class=fmt,
        epilog="Example:\n  cma auth status --instance VaultHunters --json",
    )
    _add_bridge_target_flags(p_auth_status)
    _add_json_flag(p_auth_status)
    p_auth_status.set_defaults(handler=_handle_auth_status, command_label="auth status")

    p_auth_config = auth_sub.add_parser(
        "config",
        help="Edit [bridge]/[control] in cma-client.toml for a stopped Prism instance.",
        description="Safely edit config/cma/cma-client.toml (refuses running instances and duplicate enabled ports).",
        formatter_class=fmt,
        epilog=(
            "Exit codes: 0=ok, 2=safety/usage (running instance or duplicate port)\n"
            "Example:\n"
            "  cma auth config --instance VaultHunters --enable --port 47653 --auto-arm true --dry-run"
        ),
    )
    p_auth_config.add_argument("--instance", required=True, help="Prism instance ID or exact display name.")
    p_auth_config.add_argument("--port", type=int, default=None, help="Loopback TCP port (1..65535).")
    en_group = p_auth_config.add_mutually_exclusive_group()
    en_group.add_argument("--enable", action="store_true", help="Set [bridge] enabled = true.")
    en_group.add_argument("--disable", action="store_true", help="Set [bridge] enabled = false.")
    p_auth_config.add_argument("--auto-arm", type=_parse_bool_arg, default=None, metavar="true|false", help="Set autoArmOnStart.")
    p_auth_config.add_argument("--allow-mp", type=_parse_bool_arg, default=None, metavar="true|false", help="Set allowMultiplayerControl.")
    p_auth_config.add_argument(
        "--suppress-mouse-grab",
        type=_parse_bool_arg,
        default=None,
        metavar="true|false",
        help="Set suppressMouseGrab.",
    )
    p_auth_config.add_argument(
        "--allow-bg-control",
        type=_parse_bool_arg,
        default=None,
        metavar="true|false",
        help="Set [control] allowBackgroundControl (root 1.18.2 only).",
    )
    p_auth_config.add_argument("--dry-run", action="store_true", help="Preview changes without modifying disk.")
    _add_json_flag(p_auth_config)
    p_auth_config.set_defaults(handler=_handle_auth_config, command_label="auth config")

    p_auth_arm = auth_sub.add_parser(
        "arm",
        help="Arm the live bridge via POST /v1/auth/arm.",
        formatter_class=fmt,
        epilog="Example:\n  cma auth arm --instance VaultHunters --json",
    )
    _add_bridge_target_flags(p_auth_arm, include_session_guard=True)
    _add_json_flag(p_auth_arm)
    p_auth_arm.set_defaults(handler=_handle_auth_arm, command_label="auth arm")

    p_auth_disarm = auth_sub.add_parser(
        "disarm",
        help="Disarm the live bridge via POST /v1/auth/disarm.",
        formatter_class=fmt,
        epilog="Example:\n  cma auth disarm --instance VaultHunters --json",
    )
    _add_bridge_target_flags(p_auth_disarm, include_session_guard=True)
    _add_json_flag(p_auth_disarm)
    p_auth_disarm.set_defaults(handler=_handle_auth_disarm, command_label="auth disarm")

    p_auth_lease = auth_sub.add_parser(
        "lease",
        help="Manage exclusive background control leases (/v1/control*, root 1.18.2 only).",
        formatter_class=fmt,
        epilog=(
            "Safety: root Forge 1.18.2 only (editions return HTTP 503); requires allowBackgroundControl=true.\n"
            "Example:\n"
            "  cma auth lease claim --instance VaultHunters --json"
        ),
    )
    lease_sub = p_auth_lease.add_subparsers(dest="lease_op", metavar="<status|claim|renew|release>")
    lease_sub.required = True

    for op_name, op_help in (
        ("status", "Read /v1/control lease status."),
        ("claim", "Claim an exclusive lease via POST /v1/control/claim."),
        ("renew", "Renew an active lease via POST /v1/control/renew."),
        ("release", "Release an active lease via POST /v1/control/release."),
    ):
        lp = lease_sub.add_parser(op_name, help=op_help, formatter_class=fmt)
        _add_bridge_target_flags(lp, include_session_guard=(op_name != "status"))
        if op_name == "claim":
            lp.add_argument("--owner", default=None, help="Owner UUID (auto-generated if omitted).")
        if op_name in {"renew", "release"}:
            lp.add_argument(
                "--lease-handle",
                default=None,
                help="Private lease handle returned by `cma auth lease claim` (recommended; keeps token out of argv).",
            )
            lp.add_argument(
                "--lease",
                default=None,
                help="Active leaseToken (or stored leaseHandle).",
            )
        _add_json_flag(lp)
        lp.set_defaults(handler=_handle_auth_lease, command_label=f"auth lease {op_name}")

    # 3. cma reset
    p_reset = subparsers.add_parser(
        "reset",
        help="Emergency bridge reset via POST /v1/reset (requires --confirm).",
        description="Revoke in-flight authorization, cancel active actions/plans, and schedule input/state cleanup.",
        formatter_class=fmt,
        epilog=(
            "Exit codes: 0=ok, 2=missing --confirm or usage/safety, 3=bridge\n"
            "Example:\n"
            "  cma reset --confirm --instance VaultHunters --json"
        ),
    )
    p_reset.add_argument("--confirm", action="store_true", help="Required safety flag acknowledging emergency reset.")
    _add_bridge_target_flags(p_reset, include_session_guard=True)
    _add_json_flag(p_reset)
    p_reset.set_defaults(handler=_handle_reset, command_label="reset")

    # 4. cma call
    p_call = subparsers.add_parser(
        "call",
        help="Invoke a bridge action and wait for its terminal result.",
        description=(
            "Submit an action to POST /v1/actions and long-poll GET /v1/requests/{id} until terminal.\n"
            "Tip: pass `--params -` to read JSON from stdin so Windows cmd.exe never mangles quotes or %/^/&/|."
        ),
        formatter_class=fmt,
        epilog=(
            "Exit codes: 0=SUCCEEDED, 2=usage/safety, 3=bridge/action failure or timeout\n"
            "Examples:\n"
            "  cma call agent.context --instance VaultHunters --json\n"
            "  echo {\"compact\":true} | cma call state.full --params - --instance VaultHunters --json"
        ),
    )
    p_call.add_argument("action", help="Bridge action name (e.g. state.full, agent.context, move).")
    p_call.add_argument(
        "--params",
        default=None,
        help="JSON object string of action arguments, or '-' to read JSON from stdin.",
    )
    p_call.add_argument("--params-file", default=None, help="Path to a UTF-8 JSON file of action arguments.")
    _add_bridge_target_flags(p_call, include_session_guard=True)
    p_call.add_argument(
        "--lease-handle",
        default=None,
        help="Optional private lease handle returned by `cma auth lease claim` (root 1.18.2).",
    )
    p_call.add_argument("--lease", default=None, help="Optional background-control leaseToken or handle (root 1.18.2).")
    p_call.add_argument(
        "--screen-epoch",
        type=int,
        default=None,
        help="Expected screen epoch (required for background ui.* actions with --lease).",
    )
    p_call.add_argument("--timeout-ticks", type=int, default=1200, help="Client-thread tick timeout (default: 1200).")
    p_call.add_argument("--wall-timeout", type=float, default=180.0, help="Wall-clock timeout seconds (default: 180).")
    _add_json_flag(p_call)
    p_call.set_defaults(handler=_handle_call, command_label="call")

    # 5. cma plan
    p_plan = subparsers.add_parser(
        "plan",
        help="Run, monitor, wait for, cancel, or list native multi-step execution plans.",
        description="Drive CMA native plans (/v1/plans) including chunked slash-command batch files.",
        formatter_class=fmt,
        epilog=(
            "Exit codes: 0=ok, 1=step failure, 2=usage/safety, 3=bridge\n"
            "Examples:\n"
            "  cma plan commands --file setup.txt --instance VaultHunters --json\n"
            "  cma plan wait <plan-uuid> --instance VaultHunters --events --json\n"
            "  cma plan list --instance VaultHunters"
        ),
    )
    plan_sub = p_plan.add_subparsers(dest="plan_op", metavar="<run|commands|status|wait|cancel|list>")
    plan_sub.required = True

    p_plan_run = plan_sub.add_parser(
        "run",
        help="Submit a native plan JSON and wait for completion (or --no-wait).",
        formatter_class=fmt,
        epilog="Example:\n  cma plan run --file plan.json --instance VaultHunters --json",
    )
    p_plan_run.add_argument("--file", default=None, help="Path to plan JSON file.")
    p_plan_run.add_argument("--plan", default=None, help="Inline plan JSON object, or '-' for stdin.")
    _add_bridge_target_flags(p_plan_run, include_session_guard=True)
    p_plan_run.add_argument(
        "--lease-handle",
        default=None,
        help="Optional private lease handle returned by `cma auth lease claim` (root 1.18.2).",
    )
    p_plan_run.add_argument("--lease", default=None, help="Optional background-control leaseToken or handle.")
    p_plan_run.add_argument("--no-wait", action="store_true", help="Return immediately after HTTP 202 submission.")
    p_plan_run.add_argument("--wall-timeout", type=float, default=600.0, help="Wall-clock wait timeout seconds (default: 600).")
    _add_json_flag(p_plan_run)
    p_plan_run.set_defaults(handler=_handle_plan_run, command_label="plan run")

    p_plan_cmd = plan_sub.add_parser(
        "commands",
        help="Execute a slash-command text file in paced <60 KiB native plan chunks.",
        formatter_class=fmt,
        epilog="Example:\n  cma plan commands --file commands.txt --chunk 150 --instance VaultHunters --json",
    )
    p_plan_cmd.add_argument("--file", required=True, help="UTF-8 file with one slash command per line (# comments ignored).")
    _add_bridge_target_flags(p_plan_cmd, include_session_guard=True)
    p_plan_cmd.add_argument(
        "--lease-handle",
        default=None,
        help="Optional private lease handle returned by `cma auth lease claim` (root 1.18.2).",
    )
    p_plan_cmd.add_argument("--lease", default=None, help="Optional background-control leaseToken or handle.")
    p_plan_cmd.add_argument("--chunk", type=int, default=150, help="Max commands per chunk (1..500, default: 150).")
    p_plan_cmd.add_argument("--feedback-ticks", type=int, default=3, help="Feedback ticks per command (default: 3).")
    p_plan_cmd.add_argument(
        "--on-failure",
        choices=("continue", "stop"),
        default="continue",
        help="Behavior when a command step fails (default: continue).",
    )
    p_plan_cmd.add_argument("--chunk-timeout", type=float, default=600.0, help="Per-chunk timeout seconds (default: 600).")
    _add_json_flag(p_plan_cmd)
    p_plan_cmd.set_defaults(handler=_handle_plan_commands, command_label="plan commands")

    p_plan_status = plan_sub.add_parser(
        "status",
        help="Inspect a native plan snapshot (and optionally its event journal).",
        formatter_class=fmt,
        epilog="Example:\n  cma plan status <plan-uuid> --instance VaultHunters --events --json",
    )
    p_plan_status.add_argument("plan_id", help="Plan UUID.")
    _add_bridge_target_flags(p_plan_status)
    p_plan_status.add_argument("--wait-millis", type=int, default=0, help="Long-poll duration in ms (default: 0).")
    p_plan_status.add_argument("--events", action="store_true", help="Include /v1/plans/{id}/events in output.")
    p_plan_status.add_argument("--after", type=int, default=0, help="Event sequence cursor when --events is set.")
    p_plan_status.add_argument("--limit", type=int, default=64, help="Max events to return when --events is set (1..512, default: 64).")
    _add_json_flag(p_plan_status)
    p_plan_status.set_defaults(handler=_handle_plan_status, command_label="plan status")

    p_plan_wait = plan_sub.add_parser(
        "wait",
        help="Wait until a native plan reaches a terminal status (optionally including its events).",
        formatter_class=fmt,
        epilog="Example:\n  cma plan wait <plan-uuid> --instance VaultHunters --timeout 300 --events --json",
    )
    p_plan_wait.add_argument("plan_id", help="Plan UUID.")
    _add_bridge_target_flags(p_plan_wait, include_session_guard=True)
    p_plan_wait.add_argument(
        "--timeout",
        "--wall-timeout",
        dest="timeout",
        type=float,
        default=600.0,
        help="Wall-clock wait timeout seconds (default: 600).",
    )
    p_plan_wait.add_argument(
        "--wait-millis",
        type=int,
        default=10000,
        help="Per-poll long-poll duration in ms (clamped to bridge maxEventWaitMillis; default: 10000).",
    )
    p_plan_wait.add_argument("--events", action="store_true", help="Include /v1/plans/{id}/events in output.")
    p_plan_wait.add_argument("--after", type=int, default=0, help="Event sequence cursor when --events is set.")
    p_plan_wait.add_argument("--limit", type=int, default=64, help="Max events to return when --events is set (1..512, default: 64).")
    _add_json_flag(p_plan_wait)
    p_plan_wait.set_defaults(handler=_handle_plan_wait, command_label="plan wait")

    p_plan_cancel = plan_sub.add_parser(
        "cancel",
        help="Request cancellation of an active native plan.",
        formatter_class=fmt,
        epilog="Example:\n  cma plan cancel <plan-uuid> --instance VaultHunters --json",
    )
    p_plan_cancel.add_argument("plan_id", help="Plan UUID.")
    _add_bridge_target_flags(p_plan_cancel, include_session_guard=True)
    _add_json_flag(p_plan_cancel)
    p_plan_cancel.set_defaults(handler=_handle_plan_cancel, command_label="plan cancel")

    p_plan_list = plan_sub.add_parser(
        "list",
        help="List recent native plans and plan-engine capabilities.",
        formatter_class=fmt,
        epilog="Example:\n  cma plan list --instance VaultHunters --limit 32 --json",
    )
    _add_bridge_target_flags(p_plan_list)
    p_plan_list.add_argument("--limit", type=int, default=32, help="Max plans to return (1..256, default: 32).")
    _add_json_flag(p_plan_list)
    p_plan_list.set_defaults(handler=_handle_plan_list, command_label="plan list")
