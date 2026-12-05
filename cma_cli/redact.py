"""Shared secret and bearer-token validation & redaction utilities."""

from __future__ import annotations

import re
from typing import Any, Iterable

TOKEN_RE = re.compile(r"^[A-Za-z0-9_-]{43}$")
_AUTH_HEADER_RE = re.compile(
    r"(?i)(Authorization\s*:\s*(?:[A-Za-z][A-Za-z0-9_.-]*\s+)?)([^\r\n]+)"
)
_JSON_TOKEN_FIELD_RE = re.compile(
    r'(?i)("(?:token|bearerToken|bridgeToken|leaseToken|authorization|password|secret|api_?key|accessToken|refreshToken)"\s*:\s*")((?:\\.|[^"\\])+)(")'
)
_INLINE_BEARER_RE = re.compile(r"(?i)(Bearer\s+)([A-Za-z0-9_.-]{24,})")
_KV_SECRET_RE = re.compile(
    r"(?i)((?:[A-Za-z0-9_.-]*[_.-])?(?:password|passwd|secret|api[_-]?key|bridge[_-]?token|bearer[_-]?token|lease[_-]?token|access[_-]?token|refresh[_-]?token)\s*[=:]\s*)"
    r"(\"(?:\\.|[^\"\\])*\"|'[^']*'|[^\s,;\"'&]+)"
)
_BARE_TOKEN_KV_RE = re.compile(
    r"(?i)((?<![A-Za-z0-9_-])token\s*[=:]\s*)(\"(?:\\.|[^\"\\])*\"|'[^']*'|[^\s,;\"'&]+)"
)
_CLI_SECRET_FLAG_RE = re.compile(
    r"(?i)((?:^|(?<=\s))--(?:(?:bridge|bearer|lease|access|refresh)[-_])?(?:token|password|passwd|secret)(?:\s+))"
    r"(\"(?:\\.|[^\"\\])*\"|'[^']*'|[^\s,;\"']+)"
)
_GITHUB_PAT_RE = re.compile(r"\b(?:ghp_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,})\b")

REDACTED = "<redacted>"
_SECRET_KEYS = frozenset({
    "token",
    "bearertoken",
    "bridgetoken",
    "leasetoken",
    "authorization",
    "password",
    "secret",
    "apikey",
    "api_key",
    "accesstoken",
    "refreshtoken",
})


def is_valid_bridge_token(value: str) -> bool:
    return bool(TOKEN_RE.match(value.strip()))


def redact_text(text: str, *, extra_tokens: Iterable[str] | None = None) -> str:
    if not text:
        return text
    result = text
    if extra_tokens:
        for tok in extra_tokens:
            if tok and len(tok) >= 8:
                result = result.replace(tok, REDACTED)
    result = _AUTH_HEADER_RE.sub(r"\1" + REDACTED, result)
    result = _JSON_TOKEN_FIELD_RE.sub(r"\1" + REDACTED + r"\3", result)
    result = _INLINE_BEARER_RE.sub(r"\1" + REDACTED, result)
    result = _KV_SECRET_RE.sub(r"\1" + REDACTED, result)
    result = _BARE_TOKEN_KV_RE.sub(r"\1" + REDACTED, result)
    result = _CLI_SECRET_FLAG_RE.sub(r"\1" + REDACTED, result)
    result = _GITHUB_PAT_RE.sub(REDACTED, result)
    return result


def redact_obj(value: Any, *, extra_tokens: Iterable[str] | None = None) -> Any:
    tok_list = [t for t in (extra_tokens or ()) if t and len(t) >= 8]
    if isinstance(value, str):
        return redact_text(value, extra_tokens=tok_list)
    if isinstance(value, list):
        return [redact_obj(v, extra_tokens=tok_list) for v in value]
    if isinstance(value, tuple):
        return [redact_obj(v, extra_tokens=tok_list) for v in value]
    if isinstance(value, dict):
        out: dict[Any, Any] = {}
        for k, v in value.items():
            key_lower = str(k).lower()
            if key_lower in _SECRET_KEYS and isinstance(v, str) and v:
                out[k] = REDACTED
            else:
                out[k] = redact_obj(v, extra_tokens=tok_list)
        return out
    return value
