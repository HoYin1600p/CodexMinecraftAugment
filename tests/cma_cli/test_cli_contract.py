"""CLI contract tests for cma_cli: stdlib-only imports, LF endings, help, JSON envelope, exit codes, global flags."""

from __future__ import annotations

import argparse
import ast
import contextlib
import gc
import http.server
import io
import json
import os
import subprocess
import sys
import tempfile
import threading
import unittest
import warnings
from pathlib import Path
from unittest import mock

REPO_ROOT = Path(__file__).resolve().parents[2]
if str(REPO_ROOT) not in sys.path:
    sys.path.insert(0, str(REPO_ROOT))

from cma_cli import cli, contract  # noqa: E402

EXPECTED_TOP_COMMANDS = (
    "instance",
    "instances",
    "status",
    "auth",
    "reset",
    "call",
    "plan",
    "actions",
    "targets",
    "doctor",
    "self-install",
    "update",
    "package",
    "redact",
    "session",
    "guide",
    "mcp",
)


def _run_cli(argv: list[str], *, env_overrides: dict[str, str] | None = None) -> tuple[int, str, str]:
    stdout_buf = io.StringIO()
    stderr_buf = io.StringIO()
    with mock.patch.dict(os.environ, env_overrides or {}, clear=False):
        with contextlib.redirect_stdout(stdout_buf), contextlib.redirect_stderr(stderr_buf):
            try:
                rc = cli.main(argv)
            except SystemExit as exc:
                rc = int(exc.code) if isinstance(exc.code, int) else 1
    return rc, stdout_buf.getvalue(), stderr_buf.getvalue()


class _FixedStatusHandler(http.server.BaseHTTPRequestHandler):
    status_code = 500
    payload = {"error": "internal_error", "message": "synthetic bridge failure"}

    def log_message(self, format: str, *args: object) -> None:  # noqa: A002
        return

    def do_GET(self) -> None:  # noqa: N802
        body = json.dumps(self.payload).encode("utf-8")
        self.send_response(self.status_code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    do_POST = do_GET


class TestSourceHygiene(unittest.TestCase):
    def test_zero_third_party_imports_across_cma_cli(self) -> None:
        cma_dir = REPO_ROOT / "cma_cli"
        py_files = sorted(cma_dir.glob("*.py"))
        self.assertGreaterEqual(len(py_files), 10, "Expected cma_cli/*.py modules to exist")

        stdlib_names = set(sys.stdlib_module_names) | set(sys.builtin_module_names)
        violations: list[str] = []

        for py_file in py_files:
            allowed_names = stdlib_names | ({"cma_cli"} if py_file.name == "_shim_entry.py" else set())
            source = py_file.read_text(encoding="utf-8")
            tree = ast.parse(source, filename=str(py_file))
            for node in ast.walk(tree):
                if isinstance(node, ast.Import):
                    for alias in node.names:
                        top = alias.name.split(".")[0]
                        if top not in allowed_names:
                            violations.append(f"{py_file.name}:{node.lineno} import {alias.name}")
                elif isinstance(node, ast.ImportFrom):
                    if node.level > 0:
                        continue
                    if node.module:
                        top = node.module.split(".")[0]
                        if top not in allowed_names:
                            violations.append(f"{py_file.name}:{node.lineno} from {node.module} import ...")

        self.assertEqual(violations, [], f"Non-stdlib imports found in cma_cli: {violations}")

    def test_strict_lf_line_endings_across_cma_cli(self) -> None:
        cma_dir = REPO_ROOT / "cma_cli"
        py_files = sorted(cma_dir.glob("*.py"))
        self.assertGreaterEqual(len(py_files), 10)

        crlf_files: list[str] = []
        for py_file in py_files:
            raw = py_file.read_bytes()
            if b"\r\n" in raw or b"\r" in raw:
                crlf_files.append(py_file.name)

        self.assertEqual(crlf_files, [], f"Files with CRLF/CR line endings: {crlf_files}")


class TestCliContract(unittest.TestCase):
    def setUp(self) -> None:
        self._tmp = tempfile.TemporaryDirectory(prefix="cma_cli_contract_")
        self.tmp_path = Path(self._tmp.name)
        self.cfg_path = self.tmp_path / "config" / "config.json"
        self.prism_root = self.tmp_path / "prism"
        self.shadow_root = self.tmp_path / "shadow"
        self.runtime_root = self.tmp_path / "runtime"
        self.prism_root.mkdir(parents=True, exist_ok=True)
        self.shadow_root.mkdir(parents=True, exist_ok=True)
        self.runtime_root.mkdir(parents=True, exist_ok=True)
        self.env = {
            "CMA_CLI_CONFIG": str(self.cfg_path),
            "CMA_PRISM_ROOT": str(self.prism_root),
            "CMA_SHADOW_ROOT": str(self.shadow_root),
            "CMA_RUNTIME_ROOT": str(self.runtime_root),
            "CMA_REPO_ROOT": str(REPO_ROOT),
        }

    def tearDown(self) -> None:
        self._tmp.cleanup()

    def test_help_exit_zero_on_root_and_all_top_level_commands(self) -> None:
        parser = cli.build_parser()
        sub_actions = [a for a in parser._actions if isinstance(a, argparse._SubParsersAction)]
        self.assertEqual(len(sub_actions), 1)
        registered = set(sub_actions[0].choices.keys())
        self.assertEqual(registered, set(EXPECTED_TOP_COMMANDS))
        self.assertEqual(len(registered), 17)

        rc, out, err = _run_cli(["--help"], env_overrides=self.env)
        self.assertEqual(rc, 0, f"Root --help failed: {err}")
        self.assertIn("usage: cma", out)

        for cmd in EXPECTED_TOP_COMMANDS:
            with self.subTest(command=cmd):
                rc, out, err = _run_cli([cmd, "--help"], env_overrides=self.env)
                self.assertEqual(rc, 0, f"`cma {cmd} --help` failed with rc={rc}, stderr={err}")
                self.assertIn(f"usage: cma {cmd}", out)

        # Compatibility aliases for ergonomics (Gaps #3 & #8)
        rc_alias, out_alias, err_alias = _run_cli(["instance", "install-mod", "--help"], env_overrides=self.env)
        self.assertEqual(rc_alias, 0, f"`cma instance install-mod --help` failed: {err_alias}")
        self.assertIn("--jar", out_alias)

    def test_module_entrypoint_help_subprocess(self) -> None:
        env = dict(os.environ)
        env.update(self.env)
        proc = subprocess.run(
            [sys.executable, "-B", "-m", "cma_cli", "--help"],
            cwd=str(REPO_ROOT),
            env=env,
            capture_output=True,
            text=True,
            timeout=10,
            check=False,
        )
        self.assertEqual(proc.returncode, 0, proc.stderr)
        self.assertIn("usage: cma", proc.stdout)

    def test_json_envelope_success_and_exit_0(self) -> None:
        rc, out, err = _run_cli(["status", "--json"], env_overrides=self.env)
        self.assertEqual(rc, contract.EXIT_OK, err)
        self.assertEqual(err, "")
        payload = json.loads(out)
        self.assertEqual(set(payload.keys()), {"ok", "command", "data", "error"})
        self.assertTrue(payload["ok"])
        self.assertEqual(payload["command"], "status")
        self.assertIsInstance(payload["data"], dict)
        self.assertIsNone(payload["error"])

    def test_json_envelope_and_exit_1_generic_failure(self) -> None:
        def _boom(_args: argparse.Namespace) -> int:
            raise RuntimeError("synthetic unexpected error")

        orig_build = cli.build_parser

        def _patched_build() -> argparse.ArgumentParser:
            p = orig_build()
            sub = [a for a in p._actions if isinstance(a, argparse._SubParsersAction)][0]
            sub.choices["status"].set_defaults(handler=_boom, command_label="status")
            return p

        with mock.patch.object(cli, "build_parser", side_effect=_patched_build):
            rc, out, err = _run_cli(["status", "--json"], env_overrides=self.env)

        self.assertEqual(rc, contract.EXIT_FAIL)
        self.assertEqual(err, "")
        payload = json.loads(out)
        self.assertEqual(set(payload.keys()), {"ok", "command", "data", "error"})
        self.assertFalse(payload["ok"])
        self.assertEqual(payload["command"], "status")
        self.assertIsNone(payload["data"])
        self.assertEqual(payload["error"]["code"], "RuntimeError")
        self.assertIn("synthetic unexpected error", payload["error"]["message"])

    def test_json_envelope_and_exit_2_usage_and_safety(self) -> None:
        # SafetyError: reset without --confirm
        rc, out, err = _run_cli(["reset", "--json"], env_overrides=self.env)
        self.assertEqual(rc, contract.EXIT_USAGE)
        self.assertEqual(err, "")
        payload = json.loads(out)
        self.assertEqual(set(payload.keys()), {"ok", "command", "data", "error"})
        self.assertFalse(payload["ok"])
        self.assertEqual(payload["command"], "reset")
        self.assertIsNone(payload["data"])
        self.assertEqual(payload["error"]["code"], "confirm_required")

        # UsageError: unknown action in offline schema
        rc2, out2, err2 = _run_cli(
            ["actions", "schema", "definitely.not.an.action", "--offline", "--json"],
            env_overrides=self.env,
        )
        self.assertEqual(rc2, contract.EXIT_USAGE)
        self.assertEqual(err2, "")
        payload2 = json.loads(out2)
        self.assertEqual(set(payload2.keys()), {"ok", "command", "data", "error"})
        self.assertFalse(payload2["ok"])
        self.assertEqual(payload2["command"], "actions schema")
        self.assertIsNone(payload2["data"])
        self.assertEqual(payload2["error"]["code"], "unknown_action")

    def test_json_envelope_and_exit_3_bridge_error(self) -> None:
        token_file = self.tmp_path / "bridge-token.txt"
        token_file.write_text("A" * 43 + "\n", encoding="utf-8")

        server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), _FixedStatusHandler)
        thread = threading.Thread(target=server.serve_forever, kwargs={"poll_interval": 0.02}, daemon=True)
        thread.start()
        try:
            port = server.server_address[1]
            with warnings.catch_warnings():
                warnings.simplefilter("error", ResourceWarning)
                rc, out, err = _run_cli(
                    [
                        "auth",
                        "arm",
                        "--base-url",
                        f"http://127.0.0.1:{port}",
                        "--token-file",
                        str(token_file),
                        "--json",
                    ],
                    env_overrides=self.env,
                )
                gc.collect()
        finally:
            server.shutdown()
            server.server_close()
            thread.join(timeout=3)

        self.assertEqual(rc, contract.EXIT_BRIDGE)
        self.assertEqual(err, "")
        payload = json.loads(out)
        self.assertEqual(set(payload.keys()), {"ok", "command", "data", "error"})
        self.assertFalse(payload["ok"])
        self.assertEqual(payload["command"], "auth arm")
        self.assertIsNone(payload["data"])
        self.assertEqual(payload["error"]["statusCode"], 500)
        self.assertEqual(payload["error"]["code"], "http_500")

    def test_global_flags_before_and_after_subcommand(self) -> None:
        alt_prism = self.tmp_path / "alt_prism"
        alt_shadow = self.tmp_path / "alt_shadow"
        alt_prism.mkdir(parents=True, exist_ok=True)
        alt_shadow.mkdir(parents=True, exist_ok=True)

        global_args = [
            "--json",
            "--repo",
            str(REPO_ROOT),
            "--prism",
            str(alt_prism),
            "--shadow",
            str(alt_shadow),
        ]

        rc_before, out_before, err_before = _run_cli([*global_args, "status"], env_overrides=self.env)
        rc_after, out_after, err_after = _run_cli(["status", *global_args], env_overrides=self.env)

        self.assertEqual(rc_before, 0, err_before)
        self.assertEqual(rc_after, 0, err_after)
        data_before = json.loads(out_before)
        data_after = json.loads(out_after)
        self.assertTrue(data_before["ok"])
        self.assertTrue(data_after["ok"])
        self.assertEqual(data_before["data"]["paths"], data_after["data"]["paths"])
        self.assertEqual(Path(data_before["data"]["paths"]["repoRoot"]).resolve(), REPO_ROOT.resolve())
        self.assertEqual(Path(data_before["data"]["paths"]["prismRoot"]).resolve(), alt_prism.resolve())
        self.assertEqual(Path(data_before["data"]["paths"]["shadowRoot"]).resolve(), alt_shadow.resolve())

        # Also verify nested subcommand accepts global flags before or after
        rc_nb, out_nb, err_nb = _run_cli(
            [*global_args, "actions", "list", "--offline", "--edition", "root-1.18.2"],
            env_overrides=self.env,
        )
        rc_na, out_na, err_na = _run_cli(
            ["actions", "list", "--offline", "--edition", "root-1.18.2", *global_args],
            env_overrides=self.env,
        )
        self.assertEqual(rc_nb, 0, err_nb)
        self.assertEqual(rc_na, 0, err_na)
        self.assertEqual(json.loads(out_nb)["data"]["count"], 192)
        self.assertEqual(json.loads(out_na)["data"]["count"], 192)

    def test_piped_subprocess_non_ascii_json_and_text_under_cp1252(self) -> None:
        env = dict(os.environ)
        env.update(self.env)
        # Force legacy Windows codepage to simulate piped stdout on cp1252 hosts.
        env["PYTHONUTF8"] = "0"
        env["PYTHONIOENCODING"] = "cp1252"
        non_ascii_query = "\u2605\u2694\u65e5\u672c\u8a9e"
        proc_json = subprocess.run(
            [sys.executable, "-B", "-m", "cma_cli", "guide", "search", non_ascii_query, "--json"],
            cwd=str(REPO_ROOT),
            env=env,
            capture_output=True,
            timeout=10,
            check=False,
        )
        self.assertEqual(proc_json.returncode, 0, proc_json.stderr.decode("utf-8", errors="replace"))
        payload = json.loads(proc_json.stdout.decode("utf-8"))
        self.assertTrue(payload["ok"])
        self.assertEqual(payload["data"]["query"], non_ascii_query)

        proc_text = subprocess.run(
            [sys.executable, "-B", "-m", "cma_cli", "guide", "search", non_ascii_query],
            cwd=str(REPO_ROOT),
            env=env,
            capture_output=True,
            timeout=10,
            check=False,
        )
        self.assertEqual(proc_text.returncode, 0, proc_text.stderr.decode("utf-8", errors="replace"))
        self.assertIn("No guide topics matched", proc_text.stdout.decode("utf-8", errors="replace"))

    def test_argparse_error_missing_subcommand_and_keyboard_interrupt_follow_contract(self) -> None:
        # Invalid argparse arguments with --json return EXIT_USAGE (2) + JSON error envelope (never raw SystemExit)
        rc_bad, out_bad, err_bad = _run_cli(["--json", "not-a-real-command"], env_overrides=self.env)
        self.assertEqual(rc_bad, contract.EXIT_USAGE)
        self.assertEqual(err_bad, "")
        p_bad = json.loads(out_bad)
        self.assertFalse(p_bad["ok"])
        self.assertEqual(p_bad["error"]["code"], "invalid_arguments")

        # `cma --json` with no subcommand returns EXIT_USAGE (2) + JSON error envelope
        rc_empty, out_empty, err_empty = _run_cli(["--json"], env_overrides=self.env)
        self.assertEqual(rc_empty, contract.EXIT_USAGE)
        self.assertEqual(err_empty, "")
        p_empty = json.loads(out_empty)
        self.assertFalse(p_empty["ok"])
        self.assertEqual(p_empty["error"]["code"], "missing_subcommand")

        # KeyboardInterrupt returns EXIT_FAIL (1) with clean JSON envelope and zero traceback
        from unittest import mock
        from cma_cli import guides as guides_mod

        with mock.patch.object(guides_mod, "list_guides", side_effect=KeyboardInterrupt()):
            rc_int, out_int, err_int = _run_cli(["guide", "list", "--json"], env_overrides=self.env)
        self.assertEqual(rc_int, contract.EXIT_FAIL)
        self.assertEqual(err_int, "")
        p_int = json.loads(out_int)
        self.assertFalse(p_int["ok"])
        self.assertEqual(p_int["error"]["code"], "interrupted")

        # BrokenPipeError returns EXIT_FAIL (1) cleanly without raising a traceback
        with mock.patch.object(guides_mod, "list_guides", side_effect=BrokenPipeError("closed pipe")):
            rc_bp, _, err_bp = _run_cli(["guide", "list", "--json"], env_overrides=self.env)
        self.assertEqual(rc_bp, contract.EXIT_FAIL)
        self.assertEqual(err_bp, "")

        # Argparse error label uses ONLY registered subcommands and error output redacts secret argv values
        leaked_arg = "SuperSecretArgToken123456"
        token_43 = "A" * 43
        for argv, expected_cmd, secret in (
            (["--json", "guide", "--token", leaked_arg, "extra"], "guide", leaked_arg),
            (["--json", "guide", "-t", leaked_arg, "extra"], "guide", leaked_arg),
            (["--json", "guide", "--auth", leaked_arg, "extra"], "guide", leaked_arg),
            (["--json", "guide", token_43, "extra"], "guide", token_43),
            (["--json", "nosuchcmd", token_43], "cli", token_43),
        ):
            with self.subTest(argv=argv):
                rc_sec, out_sec, err_sec = _run_cli(argv, env_overrides=self.env)
                self.assertEqual(rc_sec, contract.EXIT_USAGE)
                self.assertEqual(err_sec, "")
                self.assertNotIn(secret, out_sec)
                p_sec = json.loads(out_sec)
                self.assertEqual(p_sec["command"], expected_cmd)


if __name__ == "__main__":
    unittest.main()
