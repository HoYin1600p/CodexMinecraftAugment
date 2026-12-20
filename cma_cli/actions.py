"""Action catalog discovery from live /v1/actions or offline protocol golden schemas."""

from __future__ import annotations

import argparse
import difflib
import json
import logging
from pathlib import Path
from typing import Any

from .bridge import BridgeClient, resolve_bridge
from .config import resolve_paths, resolve_prism_root, resolve_shadow_root
from .contract import BridgeError, CmaError, SafetyError, UsageError, emit_success

DEFAULT_OFFLINE_EDITION = "root-1.18.2"

_LOG = logging.getLogger(__name__)
_EDITION_MATRIX_CACHE: dict[tuple[str, int], tuple[list[str], dict[str, list[str]]]] = {}


def action_edition_matrix(
    repo: str | Path | None = None,
) -> tuple[list[str], dict[str, list[str]]]:
    """Return `(all_editions, {action_name_lower: [supporting_editions...]})` from protocol/manifest.json."""
    proto_dir, manifest = load_protocol_manifest(repo)
    manifest_path = proto_dir / "manifest.json"
    try:
        mtime_ns = manifest_path.stat().st_mtime_ns
    except OSError:
        mtime_ns = 0
    cache_key = (str(proto_dir.resolve()), mtime_ns)
    cached = _EDITION_MATRIX_CACHE.get(cache_key)
    if cached is not None:
        return list(cached[0]), {k: list(v) for k, v in cached[1].items()}

    editions_map: dict[str, Any] = manifest["editions"]
    all_editions = list(editions_map.keys())
    matrix: dict[str, list[str]] = {}
    for ed_key in all_editions:
        entry = editions_map[ed_key]
        schema_file = proto_dir / str(entry["file"])
        if not schema_file.is_file():
            continue
        try:
            raw = json.loads(schema_file.read_text(encoding="utf-8"))
        except (OSError, json.JSONDecodeError):
            continue
        for schema in raw.get("schemas") or []:
            if isinstance(schema, dict):
                aname = str(schema.get("name") or "").strip().lower()
                if aname:
                    matrix.setdefault(aname, []).append(ed_key)
    _EDITION_MATRIX_CACHE[cache_key] = (all_editions, matrix)
    return list(all_editions), {k: list(v) for k, v in matrix.items()}


def _unsupported_or_unknown_action_error(
    action_name: str,
    edition: str,
    by_name: dict[str, Any],
    *,
    repo: str | Path | None = None,
) -> UsageError:
    needle = action_name.strip().lower()
    try:
        _, matrix = action_edition_matrix(repo=repo)
        supported = matrix.get(needle, [])
    except (CmaError, OSError, json.JSONDecodeError, KeyError, TypeError, ValueError):
        supported = []
    if supported:
        supported_str = ", ".join(supported)
        return UsageError(
            f"Action '{action_name}' is not supported by edition '{edition}' (offline catalogs list it in: {supported_str}).",
            code="unsupported_action",
            details={
                "action": action_name,
                "edition": edition,
                "supportedEditions": supported,
            },
        )
    suggestions = difflib.get_close_matches(needle, list(by_name.keys()), n=5, cutoff=0.45)
    hint = f" Did you mean: {', '.join(suggestions)}?" if suggestions else ""
    return UsageError(
        f"Unknown action '{action_name}' in edition '{edition}'.{hint}",
        code="unknown_action",
    )


def _protocol_dir(repo: str | Path | None = None) -> Path:
    try:
        root = resolve_paths(repo=repo).repo_root
        candidate = root / "protocol"
        if (candidate / "manifest.json").is_file():
            return candidate
    except CmaError:
        pass
    pkg_candidate = Path(__file__).resolve().parent.parent / "protocol"
    if (pkg_candidate / "manifest.json").is_file():
        return pkg_candidate
    raise UsageError(
        "Cannot locate protocol/manifest.json. Pass --repo <cma-repo> or query a live bridge with --instance."
    )


def load_protocol_manifest(repo: str | Path | None = None) -> tuple[Path, dict[str, Any]]:
    proto_dir = _protocol_dir(repo)
    manifest_path = proto_dir / "manifest.json"
    try:
        data = json.loads(manifest_path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as exc:
        raise UsageError(f"Failed to read {manifest_path}: {exc}") from exc
    if not isinstance(data, dict) or not isinstance(data.get("editions"), dict):
        raise UsageError(f"Malformed protocol manifest: {manifest_path}")
    return proto_dir, data


def list_offline_editions(repo: str | Path | None = None) -> list[str]:
    _, manifest = load_protocol_manifest(repo)
    return list(manifest["editions"].keys())


def load_offline_catalog(edition: str | None = None, *, repo: str | Path | None = None) -> dict[str, Any]:
    """Load an exported golden action schema catalog from protocol/actions-*.json."""
    proto_dir, manifest = load_protocol_manifest(repo)
    editions: dict[str, Any] = manifest["editions"]
    chosen = (edition or DEFAULT_OFFLINE_EDITION).strip()
    if chosen not in editions:
        valid = ", ".join(editions.keys())
        raise UsageError(f"Unknown edition '{chosen}'. Valid offline editions: {valid}")
    entry = editions[chosen]
    schema_file = proto_dir / str(entry["file"])
    if not schema_file.is_file():
        raise UsageError(f"Golden schema file missing for edition '{chosen}': {schema_file}")
    try:
        raw = json.loads(schema_file.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as exc:
        raise UsageError(f"Failed to parse golden schema {schema_file}: {exc}") from exc
    return {
        "source": "offline",
        "edition": chosen,
        "protocolVersion": raw.get("protocolVersion", manifest.get("protocolVersion", 1)),
        "schemaFile": str(schema_file),
        "actions": raw.get("actions") or [],
        "readOnlyActions": raw.get("readOnlyActions") or [],
        "schemas": raw.get("schemas") or [],
    }


def _resolve_shadow_workspace_best_effort(
    *,
    repo: str | Path | None = None,
    prism: str | Path | None = None,
    shadow: str | Path | None = None,
) -> Path:
    try:
        return resolve_paths(repo=repo, prism=prism, shadow=shadow).shadow_workspace
    except SafetyError:
        raise
    except CmaError:
        return resolve_shadow_root(shadow) / "CodexMinecraftAugment"


def _infer_edition_for_instance(
    instance_id: str,
    prism_root: str | Path | None,
    shadow: str | Path | None,
    repo: str | Path | None = None,
    *,
    shadow_workspace: Path | None = None,
) -> str:
    """Map an explicitly requested Prism instance's MC version + loader to a manifest edition key.

    Propagates explicit target resolution errors (`instance_not_found`, `ambiguous_instance`, `SafetyError`)
    and asks for an explicit `edition` when the resolved instance uses an unsupported Minecraft version.
    """
    p_root = resolve_prism_root(prism_root)
    s_ws = shadow_workspace or _resolve_shadow_workspace_best_effort(repo=repo, prism=p_root, shadow=shadow)
    from .instance import resolve_instance

    inst = resolve_instance(instance_id, p_root, s_ws)
    mc = str(
        (inst.get("minecraftVersion") if isinstance(inst, dict) else getattr(inst, "minecraft_version", None))
        or (inst.get("minecraft_version") if isinstance(inst, dict) else getattr(inst, "minecraftVersion", ""))
        or ""
    ).strip()
    loader = str(
        (inst.get("loader") if isinstance(inst, dict) else getattr(inst, "loader", "")) or ""
    ).strip().lower()
    if mc == "1.18.2":
        return "1.18.2-fabric" if loader == "fabric" else "root-1.18.2"
    if mc in {"1.19.2", "1.20.1", "1.20.4", "1.20.6", "1.21.1", "1.21.4", "1.21.8", "1.21.9"}:
        return mc
    if mc.startswith("26."):
        return "26.1"
    raise UsageError(
        f"Cannot infer CMA edition for instance '{instance_id}' (Minecraft '{mc or 'unknown'}', loader '{loader or 'unknown'}'); "
        "pass an explicit `edition`.",
        code="unsupported_edition",
    )


def lookup_offline_schema(
    action_name: str,
    edition: str | None = None,
    *,
    repo: str | Path | None = None,
) -> dict[str, Any]:
    """Look up a single action schema directly from the golden offline catalog."""
    needle = (action_name or "").strip().lower()
    if not needle:
        raise UsageError("Action name cannot be empty.")
    cat = load_offline_catalog(edition, repo=repo)
    schemas = cat["schemas"]
    by_name = {str(s.get("name", "")).lower(): s for s in schemas if isinstance(s, dict)}
    match = by_name.get(needle)
    if match is None:
        raise _unsupported_or_unknown_action_error(action_name, cat["edition"], by_name, repo=repo)
    result: dict[str, Any] = {
        "source": "offline",
        "edition": cat["edition"],
        "protocolVersion": cat["protocolVersion"],
        "schemaFile": cat["schemaFile"],
        "schema": match,
    }
    try:
        all_eds, matrix = action_edition_matrix(repo=repo)
        supported = matrix.get(needle, [cat["edition"]])
        result["availableEditions"] = all_eds
        result["supportedEditions"] = supported
        result["editionRestricted"] = len(supported) < len(all_eds)
    except (CmaError, OSError, json.JSONDecodeError, KeyError, TypeError, ValueError) as exc:
        _LOG.debug("Offline edition matrix unavailable: %s", exc)
    return result


def _load_catalog(
    *,
    instance: str | None = None,
    base_url: str | None = None,
    token_file: str | None = None,
    edition: str | None = None,
    offline: bool = False,
    repo: str | Path | None = None,
    prism: str | Path | None = None,
    shadow: str | Path | None = None,
    shadow_workspace: Path | None = None,
) -> tuple[dict[str, Any], list[str]]:
    """Load catalog from live bridge (authoritative) or offline golden schemas (only when offline/untargeted)."""
    targeted = bool(instance or base_url or token_file)
    if targeted and edition and not offline:
        raise UsageError("Do not combine --edition with live --instance/--base-url unless --offline is also set.")

    if targeted:
        try:
            shadow_ws = (
                shadow_workspace
                if shadow_workspace is not None
                else (_resolve_shadow_workspace_best_effort(repo=repo, prism=prism, shadow=shadow) if instance else None)
            )
            conn = resolve_bridge(
                instance_id=instance,
                base_url=base_url,
                token_file=token_file,
                prism_root=prism,
                shadow_workspace=shadow_ws,
            )
            client = BridgeClient(conn)
            live = client.actions_full()
            return (
                {
                    "source": "live",
                    "baseUrl": conn.base_url,
                    "instanceId": conn.instance_id,
                    "edition": live.get("edition") or "root-1.18.2",
                    "protocolVersion": live.get("protocolVersion", 1),
                    "actions": live.get("actions") or [],
                    "readOnlyActions": live.get("readOnlyActions") or [],
                    "schemas": live.get("schemas") or [],
                },
                [conn.token],
            )
        except BridgeError as exc:
            if not offline:
                raise BridgeError(
                    f"{exc} (Live /v1/actions is authoritative; pass --offline to fall back to exported golden schemas.)",
                    status_code=exc.status_code,
                    code=exc.error_code,
                    details=exc.details,
                ) from None
            fallback_edition = edition or (
                _infer_edition_for_instance(instance, prism, shadow, repo=repo) if instance else DEFAULT_OFFLINE_EDITION
            )
            cat = load_offline_catalog(fallback_edition, repo=repo)
            cat["source"] = "offline_fallback"
            cat["fallbackReason"] = str(exc)
            return cat, []

    return load_offline_catalog(edition, repo=repo), []


def _load_single_schema(
    action_name: str,
    *,
    instance: str | None = None,
    base_url: str | None = None,
    token_file: str | None = None,
    edition: str | None = None,
    offline: bool = False,
    repo: str | Path | None = None,
    prism: str | Path | None = None,
    shadow: str | Path | None = None,
    shadow_workspace: Path | None = None,
) -> tuple[dict[str, Any], list[str]]:
    needle = (action_name or "").strip().lower()
    if not needle:
        raise UsageError("Action name cannot be empty.")

    targeted = bool(instance or base_url or token_file)
    if targeted and edition and not offline:
        raise UsageError("Do not combine --edition with live --instance/--base-url unless --offline is also set.")

    if targeted:
        try:
            shadow_ws = (
                shadow_workspace
                if shadow_workspace is not None
                else (_resolve_shadow_workspace_best_effort(repo=repo, prism=prism, shadow=shadow) if instance else None)
            )
            conn = resolve_bridge(
                instance_id=instance,
                base_url=base_url,
                token_file=token_file,
                prism_root=prism,
                shadow_workspace=shadow_ws,
            )
            client = BridgeClient(conn)
            live_resp = client.action_schema(needle)
            schema = live_resp.get("schema") if isinstance(live_resp.get("schema"), dict) else live_resp
            return (
                {
                    "source": "live",
                    "baseUrl": conn.base_url,
                    "instanceId": conn.instance_id,
                    "edition": live_resp.get("edition") or "live",
                    "schema": schema,
                },
                [conn.token],
            )
        except BridgeError as exc:
            if not offline or exc.status_code == 404:
                if exc.status_code == 404:
                    if exc.error_code == "unsupported_action":
                        raise UsageError(
                            str(exc),
                            code="unsupported_action",
                            details=exc.details,
                        ) from None
                    raise UsageError(
                        f"Action '{action_name}' not found on live bridge. Use `cma actions search` to discover actions.",
                        code="unknown_action",
                    ) from None
                raise BridgeError(
                    f"{exc} (Pass --offline to fall back to exported golden schemas.)",
                    status_code=exc.status_code,
                    code=exc.error_code,
                    details=exc.details,
                ) from None

    fallback_edition = edition or (
        _infer_edition_for_instance(instance, prism, shadow, repo=repo) if (instance and offline) else DEFAULT_OFFLINE_EDITION
    )
    cat = load_offline_catalog(fallback_edition, repo=repo)
    schemas = cat["schemas"]
    by_name = {str(s.get("name", "")).lower(): s for s in schemas if isinstance(s, dict)}
    match = by_name.get(needle)
    if match is None:
        raise _unsupported_or_unknown_action_error(action_name, cat["edition"], by_name, repo=repo)
    result: dict[str, Any] = {
        "source": "offline_fallback" if targeted else "offline",
        "edition": cat["edition"],
        "schemaFile": cat.get("schemaFile"),
        "schema": match,
    }
    try:
        all_eds, matrix = action_edition_matrix(repo=repo)
        supported = matrix.get(needle, [cat["edition"]])
        result["availableEditions"] = all_eds
        result["supportedEditions"] = supported
        result["editionRestricted"] = len(supported) < len(all_eds)
    except (CmaError, OSError, json.JSONDecodeError, KeyError, TypeError, ValueError) as exc:
        _LOG.debug("Offline edition matrix unavailable: %s", exc)
    return result, []


def _compact_action_row(
    schema: dict[str, Any],
    *,
    all_editions: list[str] | None = None,
    edition_matrix: dict[str, list[str]] | None = None,
) -> dict[str, Any]:
    args = schema.get("arguments") or []
    required = [a["name"] for a in args if isinstance(a, dict) and a.get("required")]
    name = str(schema.get("name", ""))
    row: dict[str, Any] = {
        "name": name,
        "category": schema.get("category", ""),
        "readOnly": bool(schema.get("readOnly", False)),
        "required": required,
        "focusRequirement": schema.get("focusRequirement", "none"),
        "summary": schema.get("summary", ""),
    }
    if all_editions is not None and edition_matrix is not None:
        supported = edition_matrix.get(name.lower(), [])
        row["supportedEditions"] = supported
        row["editionRestricted"] = bool(supported) and len(supported) < len(all_editions)
    return row


def _edition_tag(row: dict[str, Any]) -> str:
    if not row.get("editionRestricted"):
        return ""
    supported = row.get("supportedEditions") or []
    if len(supported) == 1:
        return f" [{supported[0]} only]"
    if supported:
        return f" [editions: {', '.join(supported)}]"
    return ""


def _format_actions_table(rows: list[dict[str, Any]], *, header: str) -> str:
    if not rows:
        return f"{header}\n(no matching actions)"
    name_w = max(len(r["name"]) for r in rows)
    cat_w = max(len(r["category"]) for r in rows)
    lines = [header]
    for r in rows:
        mode = "ro" if r["readOnly"] else "rw"
        req = f" req=[{','.join(r['required'])}]" if r["required"] else ""
        tag = _edition_tag(r)
        lines.append(f"  {r['name']:<{name_w}}  {r['category']:<{cat_w}}  {mode}  {r['summary']}{req}{tag}")
    return "\n".join(lines)


def _format_schema_detail(payload: dict[str, Any]) -> str:
    s = payload["schema"]
    name = s.get("name", "")
    lines = [
        f"action:   {name}  (source={payload['source']}, edition={payload['edition']})",
        (
            f"category: {s.get('category', '')}  readOnly={bool(s.get('readOnly', False))}  "
            f"focus={s.get('focusRequirement', 'none')}"
        ),
    ]
    supported = payload.get("supportedEditions")
    available = payload.get("availableEditions")
    if isinstance(supported, list) and supported:
        missing = [e for e in (available or []) if e not in supported]
        ed_line = f"editions: {', '.join(supported)}"
        if missing:
            ed_line += f" (not in: {', '.join(missing)})"
        lines.append(ed_line)
    lines.append(f"summary:  {s.get('summary', '')}")
    args = s.get("arguments") or []
    if not args:
        lines.append("arguments: (none)")
        lines.append(f"example:  cma call {name} --instance <id> --json")
        return "\n".join(lines)

    lines.append("arguments:")
    sample_obj: dict[str, Any] = {}
    for arg in args:
        if not isinstance(arg, dict):
            continue
        aname = str(arg.get("name", ""))
        atype = str(arg.get("type", "any"))
        req = "required" if arg.get("required") else "optional"
        extras: list[str] = []
        if arg.get("defaultValue") is not None:
            extras.append(f"default={json.dumps(arg['defaultValue'])}")
        if arg.get("minimum") is not None or arg.get("maximum") is not None:
            extras.append(f"range={arg.get('minimum')}..{arg.get('maximum')}")
        enums = arg.get("enumValues") or []
        if enums:
            extras.append(f"enum=[{','.join(str(v) for v in enums)}]")
        extra_str = f" ({'; '.join(extras)})" if extras else ""
        lines.append(f"  - {aname}: {atype} [{req}]{extra_str} - {arg.get('description', '')}")
        if arg.get("required"):
            if enums:
                sample_obj[aname] = enums[0]
            elif atype in {"integer", "long"}:
                sample_obj[aname] = arg.get("minimum") if arg.get("minimum") is not None else 1
            elif atype in {"number", "double", "float"}:
                sample_obj[aname] = 1.0
            elif atype == "boolean":
                sample_obj[aname] = True
            else:
                sample_obj[aname] = f"<{aname}>"

    sample_json = json.dumps(sample_obj, separators=(",", ":"))
    if sample_obj:
        lines.append(f"example:  cma call {name} --params-file params.json --instance <id> --json")
        lines.append(f"          # or pipe via stdin (--params -) with JSON: {sample_json}")
    else:
        lines.append(f"example:  cma call {name} --instance <id> --json")
        lines.append("          # optional args: --params-file params.json or --params - (stdin JSON)")
    return "\n".join(lines)


# --- CLI handlers ---


def _as_json(args: argparse.Namespace) -> bool:
    return bool(getattr(args, "json", False))


def _handle_actions_list(args: argparse.Namespace) -> int:
    as_json = _as_json(args)
    cat, tokens = _load_catalog(
        instance=args.instance,
        base_url=args.base_url,
        token_file=args.token_file,
        edition=args.edition,
        offline=args.offline,
        repo=getattr(args, "repo", None),
        prism=getattr(args, "prism", None),
        shadow=getattr(args, "shadow", None),
    )
    schemas = [s for s in cat["schemas"] if isinstance(s, dict)]
    if args.category:
        want = args.category.strip().lower()
        schemas = [s for s in schemas if str(s.get("category", "")).lower() == want]
    if args.read_only:
        schemas = [s for s in schemas if bool(s.get("readOnly", False))]
    all_editions: list[str] | None = None
    edition_matrix: dict[str, list[str]] | None = None
    if str(cat.get("source", "")).startswith("offline"):
        try:
            all_editions, edition_matrix = action_edition_matrix(repo=getattr(args, "repo", None))
        except (CmaError, OSError, json.JSONDecodeError, KeyError, TypeError, ValueError):
            all_editions, edition_matrix = None, None
    schemas.sort(key=lambda s: (str(s.get("category", "")), str(s.get("name", ""))))
    rows = [
        _compact_action_row(s, all_editions=all_editions, edition_matrix=edition_matrix)
        for s in schemas
    ]
    categories = sorted({r["category"] for r in rows if r["category"]})

    data: dict[str, Any] = {
        "source": cat["source"],
        "edition": cat["edition"],
        "count": len(rows),
        "categories": categories,
        "actions": rows,
    }
    if all_editions is not None:
        data["availableEditions"] = all_editions
    if "fallbackReason" in cat:
        data["fallbackReason"] = cat["fallbackReason"]
    if str(cat.get("source", "")).startswith("offline") and not args.edition and cat["edition"] == DEFAULT_OFFLINE_EDITION:
        ed_note = f"edition={cat['edition']} (default; pass --edition <name>)"
    else:
        ed_note = f"edition={cat['edition']}"
    header = f"actions ({len(rows)}) [source={cat['source']}, {ed_note}]:"
    return emit_success(
        "actions list",
        data,
        as_json=as_json,
        text=_format_actions_table(rows, header=header),
        tokens=tokens,
    )


def _handle_actions_schema(args: argparse.Namespace) -> int:
    as_json = _as_json(args)
    payload, tokens = _load_single_schema(
        args.action,
        instance=args.instance,
        base_url=args.base_url,
        token_file=args.token_file,
        edition=args.edition,
        offline=args.offline,
        repo=getattr(args, "repo", None),
        prism=getattr(args, "prism", None),
        shadow=getattr(args, "shadow", None),
    )
    return emit_success(
        "actions schema",
        payload,
        as_json=as_json,
        text=_format_schema_detail(payload),
        tokens=tokens,
    )


def _handle_actions_search(args: argparse.Namespace) -> int:
    as_json = _as_json(args)
    query = (args.query or "").strip()
    if not query:
        raise UsageError("Search query cannot be empty.")
    terms = [t for t in query.lower().split() if t]

    cat, tokens = _load_catalog(
        instance=args.instance,
        base_url=args.base_url,
        token_file=args.token_file,
        edition=args.edition,
        offline=args.offline,
        repo=getattr(args, "repo", None),
        prism=getattr(args, "prism", None),
        shadow=getattr(args, "shadow", None),
    )

    all_editions: list[str] | None = None
    edition_matrix: dict[str, list[str]] | None = None
    if str(cat.get("source", "")).startswith("offline"):
        try:
            all_editions, edition_matrix = action_edition_matrix(repo=getattr(args, "repo", None))
        except (CmaError, OSError, json.JSONDecodeError, KeyError, TypeError, ValueError):
            all_editions, edition_matrix = None, None

    scored: list[tuple[int, str, dict[str, Any]]] = []
    for schema in cat["schemas"]:
        if not isinstance(schema, dict):
            continue
        if args.category and str(schema.get("category", "")).lower() != args.category.strip().lower():
            continue
        name = str(schema.get("name", ""))
        name_low = name.lower()
        category_low = str(schema.get("category", "")).lower()
        summary_low = str(schema.get("summary", "")).lower()
        args_blob = " ".join(
            f"{a.get('name', '')} {a.get('description', '')}"
            for a in (schema.get("arguments") or [])
            if isinstance(a, dict)
        ).lower()
        haystack = f"{name_low} {category_low} {summary_low} {args_blob}"
        if not all(t in haystack for t in terms):
            continue
        # Lower rank score sorts first.
        if name_low == query.lower():
            rank = 0
        elif all(t in name_low for t in terms):
            rank = 1
        elif all(t in f"{name_low} {category_low} {summary_low}" for t in terms):
            rank = 2
        else:
            rank = 3
        scored.append(
            (
                rank,
                name_low,
                _compact_action_row(schema, all_editions=all_editions, edition_matrix=edition_matrix),
            )
        )

    scored.sort(key=lambda item: (item[0], item[1]))
    matches = [item[2] for item in scored]
    data: dict[str, Any] = {
        "source": cat["source"],
        "edition": cat["edition"],
        "query": query,
        "count": len(matches),
        "matches": matches,
    }
    if all_editions is not None:
        data["availableEditions"] = all_editions
    if "fallbackReason" in cat:
        data["fallbackReason"] = cat["fallbackReason"]
    if str(cat.get("source", "")).startswith("offline") and not args.edition and cat["edition"] == DEFAULT_OFFLINE_EDITION:
        ed_note = f"edition={cat['edition']} (default; pass --edition <name>)"
    else:
        ed_note = f"edition={cat['edition']}"
    header = f"search '{query}' ({len(matches)} match(es)) [source={cat['source']}, {ed_note}]:"
    return emit_success(
        "actions search",
        data,
        as_json=as_json,
        text=_format_actions_table(matches, header=header),
        tokens=tokens,
    )


# --- Registration ---


def _add_catalog_flags(parser: argparse.ArgumentParser) -> None:
    parser.add_argument("--instance", default=None, help="Query live /v1/actions from this Prism instance (authoritative).")
    parser.add_argument("--base-url", default=None, help="Query live /v1/actions from explicit http://127.0.0.1:<port>.")
    parser.add_argument("--token-file", default=None, help="Token file paired with --base-url.")
    parser.add_argument(
        "--edition",
        default=None,
        help="Offline golden edition (root-1.18.2, 1.18.2-fabric, 1.20.1, 1.21.1, 1.21.8, 1.21.9, 26.1).",
    )
    parser.add_argument(
        "--offline",
        action="store_true",
        help="Use offline protocol/actions-*.json (or allow fallback when live bridge is unreachable).",
    )
    parser.add_argument(
        "--json",
        action="store_true",
        default=argparse.SUPPRESS,
        help="Emit structured JSON envelope.",
    )


def register_actions(subparsers: argparse._SubParsersAction) -> None:
    """Register `cma actions <list|schema|search>` subcommands."""
    fmt = argparse.RawDescriptionHelpFormatter
    p_actions = subparsers.add_parser(
        "actions",
        help="List, inspect, or search CMA bridge actions (live or offline schemas).",
        description=(
            "Discover CMA bridge action schemas. Queries live GET /v1/actions when --instance or --base-url "
            "is supplied (authoritative), or loads protocol/actions-*.json offline."
        ),
        formatter_class=fmt,
        epilog=(
            "Exit codes: 0=ok, 2=usage/unknown action, 3=live bridge unreachable\n"
            "Safety: live mode never silently falls back to offline schemas unless --offline is explicitly passed.\n"
            "Examples:\n"
            "  cma actions list --edition root-1.18.2 --category vault\n"
            "  cma actions schema observe.capture --instance VaultHunters --json\n"
            "  cma actions search teleport --edition 26.1"
        ),
    )
    act_sub = p_actions.add_subparsers(dest="actions_op", metavar="<list|schema|search>")
    act_sub.required = True

    p_list = act_sub.add_parser(
        "list",
        help="List available actions, optionally filtered by category or read-only.",
        formatter_class=fmt,
        epilog=(
            "Exit codes: 0=ok, 2=usage, 3=bridge\n"
            "Examples:\n"
            "  cma actions list --instance VaultHunters --json\n"
            "  cma actions list --edition 26.1 --category screen"
        ),
    )
    _add_catalog_flags(p_list)
    p_list.add_argument("--category", default=None, help="Filter by action category (case-insensitive).")
    p_list.add_argument("--read-only", action="store_true", help="Show only read-only actions.")
    p_list.set_defaults(handler=_handle_actions_list, command_label="actions list")

    p_schema = act_sub.add_parser(
        "schema",
        help="Show the full argument schema and example call for one action.",
        formatter_class=fmt,
        epilog=(
            "Exit codes: 0=ok, 2=unknown action/usage, 3=bridge\n"
            "Examples:\n"
            "  cma actions schema screen.create_world --edition 26.1\n"
            "  cma actions schema state.full --instance VaultHunters --json"
        ),
    )
    p_schema.add_argument("action", help="Exact action name (case-insensitive).")
    _add_catalog_flags(p_schema)
    p_schema.set_defaults(handler=_handle_actions_schema, command_label="actions schema")

    p_search = act_sub.add_parser(
        "search",
        help="Search actions by keyword across name, category, summary, and arguments.",
        formatter_class=fmt,
        epilog=(
            "Exit codes: 0=ok, 2=usage, 3=bridge\n"
            "Examples:\n"
            '  cma actions search "click text" --edition root-1.18.2\n'
            "  cma actions search replay --offline --json"
        ),
    )
    p_search.add_argument("query", help="Search keywords (all space-separated terms must match).")
    _add_catalog_flags(p_search)
    p_search.add_argument("--category", default=None, help="Restrict search to one category.")
    p_search.set_defaults(handler=_handle_actions_search, command_label="actions search")
