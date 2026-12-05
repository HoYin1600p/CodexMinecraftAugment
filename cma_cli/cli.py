"""Root CLI entrypoint (`cma`) wiring all subcommand groups with unified error handling."""

from __future__ import annotations

import argparse
from typing import Sequence

from . import __version__
from .actions import register_actions
from .bridge import register_bridge_commands
from .contract import EXIT_OK, UsageError, emit_error
from .guides import register_guides
from .instance import register_instance
from .package_ops import register_package_commands
from .session import discover_bridge_tokens, register_session
from .targets import register_targets


def _attach_global_flags_recursive(
    parser: argparse.ArgumentParser,
    path_parts: tuple[str, ...] = (),
) -> None:
    """Ensure every subparser supports global flags and carries a canonical command_label."""
    if path_parts:
        existing_opts = getattr(parser, "_option_string_actions", {})
        if "--json" not in existing_opts:
            parser.add_argument(
                "--json",
                action="store_true",
                default=argparse.SUPPRESS,
                help="Emit structured JSON envelope `{ok, command, data, error}`.",
            )
        if "--repo" not in existing_opts:
            parser.add_argument(
                "--repo",
                default=argparse.SUPPRESS,
                help="Explicit CMA repository root (overrides CMA_REPO_ROOT and CWD discovery).",
            )
        if "--prism" not in existing_opts:
            parser.add_argument(
                "--prism",
                default=argparse.SUPPRESS,
                help="Explicit Prism Launcher data directory (overrides CMA_PRISM_ROOT).",
            )
        if "--shadow" not in existing_opts:
            parser.add_argument(
                "--shadow",
                default=argparse.SUPPRESS,
                help="Explicit external shadow workspaces root (overrides CMA_SHADOW_ROOT).",
            )
        defaults = getattr(parser, "_defaults", {})
        if callable(defaults.get("handler")) and not any(
            isinstance(defaults.get(k), str) and defaults[k].strip()
            for k in ("command_label", "command_name", "command")
        ):
            parser.set_defaults(command_label=" ".join(path_parts))

    for action in getattr(parser, "_actions", ()):
        if isinstance(action, argparse._SubParsersAction):
            seen: set[int] = set()
            for name, child in action.choices.items():
                if id(child) in seen:
                    continue
                seen.add(id(child))
                _attach_global_flags_recursive(child, (*path_parts, name))


def build_parser() -> argparse.ArgumentParser:
    """Build the root `cma` ArgumentParser and register every subcommand group."""
    parser = argparse.ArgumentParser(
        prog="cma",
        description=(
            "Codex Minecraft Augment (CMA) zero-dependency CLI for instances, loopback HTTPv1 bridge, "
            "actions, native plans, edition targets, package updates, evidence sessions, and guides."
        ),
        epilog="Exit codes: 0=ok, 1=error, 2=usage/safety, 3=bridge",
        formatter_class=argparse.RawDescriptionHelpFormatter,
    )
    parser.add_argument("--version", action="version", version=f"cma {__version__}")
    parser.add_argument(
        "--json",
        action="store_true",
        dest="global_json",
        default=False,
        help="Emit structured JSON envelope `{ok, command, data, error}`.",
    )
    parser.add_argument(
        "--repo",
        dest="global_repo",
        default=None,
        help="Explicit CMA repository root (overrides CMA_REPO_ROOT and CWD discovery).",
    )
    parser.add_argument(
        "--prism",
        dest="global_prism",
        default=None,
        help="Explicit Prism Launcher data directory (overrides CMA_PRISM_ROOT).",
    )
    parser.add_argument(
        "--shadow",
        dest="global_shadow",
        default=None,
        help="Explicit external shadow workspaces root (overrides CMA_SHADOW_ROOT).",
    )

    subparsers = parser.add_subparsers(dest="top_command", metavar="<command>")
    register_instance(subparsers)
    register_bridge_commands(subparsers)
    register_actions(subparsers)
    register_targets(subparsers)
    register_package_commands(subparsers)
    register_session(subparsers)
    register_guides(subparsers)
    _attach_global_flags_recursive(parser)
    return parser


def _normalize_global_flags(args: argparse.Namespace) -> None:
    """Merge root-level global flags with subcommand-level flags without clobbering."""
    merged_json = bool(getattr(args, "json", False) or getattr(args, "global_json", False))
    args.json = merged_json
    args.global_json = merged_json
    for name in ("repo", "prism", "shadow"):
        sub_val = getattr(args, name, None)
        glob_val = getattr(args, f"global_{name}", None)
        merged = sub_val if sub_val is not None else glob_val
        setattr(args, name, merged)
        setattr(args, f"global_{name}", merged)


def _resolve_command_label(args: argparse.Namespace) -> str:
    for attr in ("command_label", "command_name", "command", "top_command"):
        val = getattr(args, attr, None)
        if isinstance(val, str) and val.strip():
            return val.strip()
    return "cli"


def main(argv: Sequence[str] | None = None) -> int:
    parser = build_parser()
    args = parser.parse_args(list(argv) if argv is not None else None)
    _normalize_global_flags(args)

    handler = getattr(args, "handler", None)
    if not callable(handler):
        parser.print_help()
        return EXIT_OK

    command_label = _resolve_command_label(args)
    try:
        result = handler(args)
        return int(result) if isinstance(result, int) else EXIT_OK
    except Exception as exc:
        tokens = discover_bridge_tokens(getattr(args, "prism", None))
        return emit_error(command_label, exc, as_json=bool(args.json), tokens=tokens)


if __name__ == "__main__":
    raise SystemExit(main())
