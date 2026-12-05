"""Shared CLI exit codes, error types, and JSON output envelope."""

from __future__ import annotations

import json
import sys
from typing import Any

from .redact import redact_obj, redact_text

EXIT_OK = 0
EXIT_FAIL = 1
EXIT_USAGE = 2
EXIT_BRIDGE = 3


class CmaError(Exception):
    """Base error with deterministic CLI exit code and machine-readable code."""

    exit_code: int = EXIT_FAIL
    error_code: str = "cma_error"

    def __init__(self, message: str, *, code: str | None = None, details: Any = None, exit_code: int | None = None):
        super().__init__(message)
        if code is not None:
            self.error_code = code
        if exit_code is not None:
            self.exit_code = exit_code
        self.details = details


class UsageError(CmaError):
    exit_code = EXIT_USAGE
    error_code = "invalid_usage"


class SafetyError(CmaError):
    exit_code = EXIT_USAGE
    error_code = "safety_blocked"


class BridgeError(CmaError):
    exit_code = EXIT_BRIDGE
    error_code = "bridge_error"

    def __init__(
        self,
        message: str,
        *,
        status_code: int | None = None,
        code: str = "bridge_error",
        details: Any = None,
    ):
        super().__init__(message, code=code, details=details, exit_code=EXIT_BRIDGE)
        self.status_code = status_code


def emit_success(command: str, data: Any, *, as_json: bool = False, text: str | None = None, tokens: list[str] | None = None) -> int:
    """Emit structured JSON or concise human-readable text with redaction."""
    if as_json:
        payload = {
            "ok": True,
            "command": command,
            "data": redact_obj(data, extra_tokens=tokens),
            "error": None,
        }
        sys.stdout.write(json.dumps(payload, indent=2, ensure_ascii=True) + "\n")
    elif text is not None:
        sys.stdout.write(redact_text(text, extra_tokens=tokens).rstrip("\n") + "\n")
    else:
        sys.stdout.write(json.dumps(redact_obj(data, extra_tokens=tokens), indent=2, ensure_ascii=True) + "\n")
    return EXIT_OK


def emit_error(command: str, err: Exception, *, as_json: bool = False, tokens: list[str] | None = None) -> int:
    """Emit a redacted error payload and return its exit code."""
    if isinstance(err, CmaError):
        exit_code = err.exit_code
        error_code = err.error_code
        details = err.details
        status_code = getattr(err, "status_code", None)
    else:
        exit_code = EXIT_FAIL
        error_code = type(err).__name__
        details = None
        status_code = None

    safe_command = redact_text(command, extra_tokens=tokens)
    msg = redact_text(str(err), extra_tokens=tokens)
    if as_json:
        err_obj: dict[str, Any] = {"code": error_code, "message": msg}
        if status_code is not None:
            err_obj["statusCode"] = status_code
        if details is not None:
            err_obj["details"] = redact_obj(details, extra_tokens=tokens)
        payload = {"ok": False, "command": safe_command, "data": None, "error": err_obj}
        sys.stdout.write(json.dumps(payload, indent=2, ensure_ascii=True) + "\n")
    else:
        sys.stderr.write(f"cma {safe_command}: [{error_code}] {msg}\n")
    return exit_code
