"""Shared secret and bearer-token validation & redaction utilities."""

from __future__ import annotations

import re
from typing import Any, Iterable

TOKEN_RE = re.compile(r"^[A-Za-z0-9_-]{43}$")
# 1. Whole header line: catches any scheme (Custom, MAC, Basic, Bearer, short no-scheme) and Proxy-Authorization;
#    uses [^\r\n]+ so CRLF line endings are preserved intact.
_AUTH_HEADER_LINE_RE = re.compile(
    r"(?im)^([ \t]*(?:Proxy-)?Authorization[ \t]*:[ \t]*(?:[A-Za-z][A-Za-z0-9_-]{0,31}[ \t]+)?)"
    r"([^\r\n]+)"
)
# 2. Quoted/brace header (e.g. curl -H "Authorization: Custom s3cr3t" or {'Proxy-Authorization': 'short'}).
_AUTH_HEADER_QUOTED_RE = re.compile(
    r"(?i)((?<=[\"'{\[])(?:Proxy-)?Authorization[ \t]*:[ \t]*(?:[A-Za-z][A-Za-z0-9_-]{0,31}[ \t]+)?)([^\"'}\r\n]+)"
)
# 3. Mid-line Proxy-Authorization (always an HTTP header, never prose) with optional scheme.
_PROXY_AUTH_INLINE_RE = re.compile(
    r"(?i)((?<=\s)Proxy-Authorization[ \t]*:[ \t]*(?:[A-Za-z][A-Za-z0-9_-]{0,31}[ \t]+)?)"
    r"([^\s\"',;}\r\n]+)"
)
# 4. Mid-line case-sensitive HTTP `Authorization: <Scheme> <val>` after whitespace (preserves lowercase prose).
_AUTH_HEADER_MIDLINE_SCHEME_RE = re.compile(
    r"((?<=\s)Authorization[ \t]*:[ \t]*[A-Za-z][A-Za-z0-9_-]{0,31}[ \t]+)([^\s\"',;}\r\n]+)"
)
# 5. Mid-line case-insensitive known HTTP auth schemes after whitespace.
_AUTH_HEADER_INLINE_KNOWN_RE = re.compile(
    r"(?i)((?<=\s)(?:Proxy-)?Authorization[ \t]*:[ \t]*"
    r"(?:Bearer|Basic|Token|Digest|ApiKey|OAuth|AWS4-HMAC-SHA256|Negotiate)[ \t]+)"
    r"([^\s\"',;}\r\n]+)"
)
# 6. Mid-line no-scheme credential-shaped token (16+ chars) after whitespace.
_AUTH_HEADER_INLINE_TOKEN_RE = re.compile(
    r"(?i)((?<=\s)(?:Proxy-)?Authorization[ \t]*:[ \t]*)"
    r"([A-Za-z0-9_+./=-]{16,})(?=$|[\s\"',;}\r\n])"
)
_JSON_TOKEN_FIELD_RE = re.compile(
    r'(?i)("(?:[A-Za-z0-9_.-]{0,128}?(?:token|secret|password|passwd|api[_-]?key)|(?:proxy[_-]?)?authorization)"[ \t]*:[ \t]*")((?:\\.|[^"\\])+)(")'
)
_PY_DICT_TOKEN_FIELD_RE = re.compile(
    r"(?i)('(?:[A-Za-z0-9_.-]{0,128}?(?:token|secret|password|passwd|api[_-]?key)|(?:proxy[_-]?)?authorization)'[ \t]*:[ \t]*')((?:\\.|[^'\\])+)(')"
)
_INLINE_BEARER_RE = re.compile(r"(?i)(Bearer\s+)([A-Za-z0-9_.-]{24,})")
# Anchored once with bounded key prefix (<=128 chars) to guarantee O(n) linear time on long separator/alnum runs.
_KV_SECRET_RE = re.compile(
    r"(?i)(?<![A-Za-z0-9_.-])([A-Za-z0-9_.-]{0,128}?(?:password|passwd|secret|api[_-]?key|token)\s*[=:]\s*)"
    r"(\"(?:\\.|[^\"\\])*\"|'[^']*'|[^\s,;\"'&]+)"
)
_CLI_SECRET_FLAG_RE = re.compile(
    r"(?i)((?:^|(?<=\s))--(?:(?:bridge|bearer|lease|access|refresh|session|cma)[-_])?(?:token|password|passwd|secret)(?:\s+|=))"
    r"(\"(?:\\.|[^\"\\])*\"|'[^']*'|[^\s,;\"']+)"
)
_GITHUB_PAT_RE = re.compile(r"\b(?:ghp_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,})\b")

REDACTED = "<redacted>"
_KEY_NORM_RE = re.compile(r"[^a-z0-9]")
_EXACT_SECRET_KEYS = frozenset({
    "authorization",
    "proxyauthorization",
    "passwd",
    "password",
    "secret",
    "token",
    "apikey",
})
_NON_SECRET_BOOLEAN_KEYS = frozenset({
    "hastoken",
    "usetoken",
    "requirestoken",
    "istoken",
    "hassecret",
    "usesecret",
    "requiressecret",
    "haspassword",
    "usepassword",
    "requirespassword",
})


def _is_secret_key(key: str) -> bool:
    norm = _KEY_NORM_RE.sub("", key.lower())
    if not norm or norm in _NON_SECRET_BOOLEAN_KEYS:
        return False
    if norm in _EXACT_SECRET_KEYS:
        return True
    return norm.endswith(("token", "secret", "password", "passwd", "apikey"))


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
    result = _AUTH_HEADER_LINE_RE.sub(r"\1" + REDACTED, result)
    result = _AUTH_HEADER_QUOTED_RE.sub(r"\1" + REDACTED, result)
    result = _PROXY_AUTH_INLINE_RE.sub(r"\1" + REDACTED, result)
    result = _AUTH_HEADER_MIDLINE_SCHEME_RE.sub(r"\1" + REDACTED, result)
    result = _AUTH_HEADER_INLINE_KNOWN_RE.sub(r"\1" + REDACTED, result)
    result = _AUTH_HEADER_INLINE_TOKEN_RE.sub(r"\1" + REDACTED, result)
    result = _JSON_TOKEN_FIELD_RE.sub(r"\1" + REDACTED + r"\3", result)
    result = _PY_DICT_TOKEN_FIELD_RE.sub(r"\1" + REDACTED + r"\3", result)
    result = _INLINE_BEARER_RE.sub(r"\1" + REDACTED, result)
    result = _KV_SECRET_RE.sub(r"\1" + REDACTED, result)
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
        # Reserve all keys that remain unchanged after redaction so a redacted secret key
        # never steals or renames a legitimate response property (e.g. literal `<redacted>`).
        key_pairs: list[tuple[Any, Any]] = [
            (k, redact_text(k, extra_tokens=tok_list) if isinstance(k, str) else k)
            for k in value.keys()
        ]
        reserved: set[Any] = {safe_k for orig_k, safe_k in key_pairs if safe_k == orig_k}
        used: set[Any] = set()
        out: dict[Any, Any] = {}
        for (k, safe_k), v in zip(key_pairs, value.values()):
            secret_key = _is_secret_key(str(k))
            if safe_k != k and isinstance(safe_k, str):
                if safe_k in reserved or safe_k in used:
                    suffix = 2
                    while f"{safe_k}_{suffix}" in reserved or f"{safe_k}_{suffix}" in used:
                        suffix += 1
                    safe_k = f"{safe_k}_{suffix}"
            used.add(safe_k)
            if secret_key and isinstance(v, str) and v:
                out[safe_k] = REDACTED
            else:
                out[safe_k] = redact_obj(v, extra_tokens=tok_list)
        return out
    return value
