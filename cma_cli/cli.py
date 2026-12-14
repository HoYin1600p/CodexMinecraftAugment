"""Root CLI entrypoint (`cma`) wiring all subcommand groups with unified error handling."""

from __future__ import annotations

import argparse
import os
import sys
from typing import Any, NoReturn, Sequence

from . import __version__
from .actions import register_actions
from .bridge import register_bridge_commands
from .contract import CmaError, EXIT_FAIL, EXIT_OK, UsageError, emit_error
from .guides import register_guides
from .instance import register_instance
from .mcp_server import register_mcp
from .package_ops import register_package_commands
from .redact import is_valid_bridge_token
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


class _CmaArgumentParser(argparse.ArgumentParser):
    """ArgumentParser subclass that raises UsageError instead of printing raw stderr and exiting."""

    def add_subparsers(self, **kwargs: Any) -> Any:
        kwargs.setdefault("parser_class", _CmaArgumentParser)
        return super().add_subparsers(**kwargs)

    def error(self, message: str) -> NoReturn:
        raise UsageError(message, code="invalid_arguments")


def _configure_stdio_utf8() -> None:
    """Prevent UnicodeEncodeError on Windows cp1252 piped stdout/stderr."""
    for stream in (sys.stdout, sys.stderr):
        reconfigure = getattr(stream, "reconfigure", None)
        if callable(reconfigure):
            try:
                reconfigure(encoding="utf-8", errors="backslashreplace")
            except (OSError, ValueError):
                pass


def build_parser() -> argparse.ArgumentParser:
    """Build the root `cma` ArgumentParser and register every subcommand group."""
    parser = _CmaArgumentParser(
        prog="cma",
        description=(
            "Codex Minecraft Augment (CMA) zero-dependency CLI for instances, loopback HTTPv1 bridge, "
            "actions, native plans, edition targets, package updates, evidence sessions, and guides."
        ),
        epilog="Exit codes: 0=ok, 1=error, 2=usage/safety, 3=bridge (`session run` propagates child exit code)",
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
    register_mcp(subparsers)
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


def _guess_command_label_from_argv(raw_argv: Sequence[str], parser: argparse.ArgumentParser) -> str:
    """Build an error command label strictly from registered parser subcommand names (never echoes raw args)."""
    parts: list[str] = []
    current: argparse.ArgumentParser | None = parser
    for tok in raw_argv:
        if current is None:
            break
        if tok.startswith("-"):
            continue
        sub_choices: dict[str, argparse.ArgumentParser] = {}
        for action in getattr(current, "_actions", ()):
            if isinstance(action, argparse._SubParsersAction):
                sub_choices.update(action.choices)
        if tok in sub_choices:
            parts.append(tok)
            current = sub_choices[tok]
    return " ".join(parts) if parts else "cli"


def _extract_prism_from_argv(raw_argv: Sequence[str]) -> str | None:
    for idx, tok in enumerate(raw_argv):
        if tok == "--prism" and idx + 1 < len(raw_argv):
            return raw_argv[idx + 1]
        if tok.startswith("--prism="):
            return tok.split("=", 1)[1]
    return None


def _handle_broken_pipe() -> int:
    try:
        devnull = os.open(os.devnull, os.O_WRONLY)
        try:
            os.dup2(devnull, sys.stdout.fileno())
        finally:
            os.close(devnull)
    except Exception:
        pass
    return EXIT_FAIL


def _extract_secret_argv_values(raw_argv: Sequence[str]) -> list[str]:
    """Extract secret-flag-adjacent or bridge-token-shaped argv values so error messages never echo them."""
    secrets: list[str] = []
    take_next = False
    secret_flag_hints = ("token", "secret", "password", "passwd", "auth", "lease")
    for tok in raw_argv:
        if take_next:
            take_next = False
            if tok and not tok.startswith("-") and len(tok) >= 8:
                secrets.append(tok)
            continue
        low = tok.lower()
        if low.startswith("-") and not low.endswith("-file"):
            if "=" in tok:
                flag_part, val_part = tok.split("=", 1)
                if any(h in flag_part.lower() for h in secret_flag_hints) and len(val_part) >= 8:
                    secrets.append(val_part)
            elif low in {"-t", "-p"} or any(h in low for h in secret_flag_hints):
                take_next = True
            continue
        if is_valid_bridge_token(tok):
            secrets.append(tok)
    return secrets


def main(argv: Sequence[str] | None = None) -> int:
    _configure_stdio_utf8()
    raw_argv = list(argv) if argv is not None else list(sys.argv[1:])
    parser = build_parser()
    argv_secrets = _extract_secret_argv_values(raw_argv)
    try:
        args = parser.parse_args(raw_argv)
    except UsageError as exc:
        want_json = "--json" in raw_argv
        tokens = discover_bridge_tokens(_extract_prism_from_argv(raw_argv)) + argv_secrets
        try:
            return emit_error(_guess_command_label_from_argv(raw_argv, parser), exc, as_json=want_json, tokens=tokens)
        except BrokenPipeError:
            return _handle_broken_pipe()
    except KeyboardInterrupt:
        want_json = "--json" in raw_argv
        tokens = discover_bridge_tokens(_extract_prism_from_argv(raw_argv)) + argv_secrets
        try:
            return emit_error(
                _guess_command_label_from_argv(raw_argv, parser),
                CmaError("Interrupted by user.", code="interrupted", exit_code=EXIT_FAIL),
                as_json=want_json,
                tokens=tokens,
            )
        except BrokenPipeError:
            return _handle_broken_pipe()

    _normalize_global_flags(args)

    handler = getattr(args, "handler", None)
    if not callable(handler):
        try:
            if args.json:
                return emit_error(
                    _resolve_command_label(args),
                    UsageError("No subcommand specified; run with --help to see available commands.", code="missing_subcommand"),
                    as_json=True,
                )
            parser.print_help()
            return EXIT_OK
        except BrokenPipeError:
            return _handle_broken_pipe()

    command_label = _resolve_command_label(args)
    try:
        result = handler(args)
        return int(result) if isinstance(result, int) else EXIT_OK
    except BrokenPipeError:
        return _handle_broken_pipe()
    except KeyboardInterrupt:
        tokens = discover_bridge_tokens(getattr(args, "prism", None)) + argv_secrets
        try:
            return emit_error(
                command_label,
                CmaError("Interrupted by user.", code="interrupted", exit_code=EXIT_FAIL),
                as_json=bool(args.json),
                tokens=tokens,
            )
        except BrokenPipeError:
            return _handle_broken_pipe()
    except Exception as exc:
        tokens = discover_bridge_tokens(getattr(args, "prism", None)) + argv_secrets
        try:
            return emit_error(command_label, exc, as_json=bool(args.json), tokens=tokens)
        except BrokenPipeError:
            return _handle_broken_pipe()


if __name__ == "__main__":
    raise SystemExit(main())
