"""Deterministic, isolated stdlib unittest suite for `cma session` and `cma guide`."""

from __future__ import annotations

import hashlib
import io
import json
import os
import re
import subprocess
import sys
import tempfile
import threading
import unittest
import uuid
import zipfile
from contextlib import redirect_stderr, redirect_stdout
from datetime import datetime, timezone
from pathlib import Path
from typing import Any
from unittest import mock

REPO_ROOT = Path(__file__).resolve().parents[2]
if str(REPO_ROOT) not in sys.path:
    sys.path.insert(0, str(REPO_ROOT))

from cma_cli import cli as cma_cli_main  # noqa: E402
from cma_cli import config as config_mod  # noqa: E402
from cma_cli import guides as guides_mod  # noqa: E402
from cma_cli import session as session_mod  # noqa: E402
from cma_cli.contract import CmaError, EXIT_OK, EXIT_USAGE  # noqa: E402
from cma_cli.process import ProcessInfo  # noqa: E402

EXPECTED_GUIDE_TOPICS: tuple[str, ...] = (
    "testing",
    "benchmarks",
    "gui-epochs",
    "pitfalls",
    "updates",
    "companion",
    "safety",
    "editions",
    "replay",
    "vault",
    "claude",
    "architecture",
)

_ENV_KEYS_TO_CLEAR = (
    "CMA_REPO_ROOT",
    "CMA_ROOT",
    "CMA_SHADOW_ROOT",
    "CMA_CODEX_WORKSPACES_ROOT",
    "CMA_PRISM_ROOT",
    "CMA_SESSION_CONTEXT",
    "CMA_LEGACY_SESSION_ID",
    "CMA_BRIDGE_TOKEN",
    "CMA_CLI_CONFIG",
    "CMA_RUNTIME_ROOT",
    "CODEX_THREAD_ID",
    "CLAUDE_CODE_SESSION_ID",
)


def _sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def _sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as handle:
        while True:
            chunk = handle.read(65536)
            if not chunk:
                break
            h.update(chunk)
    return h.hexdigest()


class IsolatedCmaTestCase(unittest.TestCase):
    """Base TestCase with complete filesystem and environment isolation."""

    def setUp(self) -> None:
        self._tmp = tempfile.TemporaryDirectory(prefix="cma-test-sess-guides-")
        self.tmp_root = Path(self._tmp.name)

        # Synthetic minimal CMA checkout so tests NEVER mutate the real repo.
        self.fake_repo = self.tmp_root / "fake-cma-repo"
        (self.fake_repo / "updates").mkdir(parents=True)
        (self.fake_repo / "cma_cli").mkdir(parents=True)
        (self.fake_repo / "limitations").mkdir(parents=True)
        (self.fake_repo / "updates" / "manifest.json").write_text(
            json.dumps(
                {
                    "sequence": 99,
                    "packageVersion": "0.1.0-test",
                    "skill": {"version": "0.1.0-test"},
                },
                indent=2,
            )
            + "\n",
            encoding="utf-8",
        )
        (self.fake_repo / "cma_cli" / "cli.py").write_text("# stub for repo-root detection\n", encoding="utf-8")

        self.shadow_root = self.tmp_root / "shadow-root"
        self.prism_root = self.tmp_root / "prism-root"
        self.prism_root.mkdir(parents=True)
        self.cli_config = self.tmp_root / "cli-config.json"
        self.legacy_runtime = self.tmp_root / "legacy-runtime"
        self.default_context = f"test-ctx-{uuid.uuid4().hex[:8]}"

    def tearDown(self) -> None:
        self._tmp.cleanup()

    def make_env(
        self,
        *,
        context: str | None = None,
        extra: dict[str, str] | None = None,
    ) -> dict[str, str]:
        env = {k: v for k, v in os.environ.items() if k not in _ENV_KEYS_TO_CLEAR}
        env["CMA_REPO_ROOT"] = str(self.fake_repo)
        env["CMA_SHADOW_ROOT"] = str(self.shadow_root)
        env["CMA_PRISM_ROOT"] = str(self.prism_root)
        env["CMA_SESSION_CONTEXT"] = context if context is not None else self.default_context
        env["CMA_CLI_CONFIG"] = str(self.cli_config)
        env["CMA_RUNTIME_ROOT"] = str(self.legacy_runtime)
        if extra:
            env.update(extra)
        return env

    def run_cma(
        self,
        argv: list[str],
        *,
        context: str | None = None,
        extra_env: dict[str, str] | None = None,
    ) -> tuple[int, str, str]:
        env = self.make_env(context=context, extra=extra_env)
        out_buf = io.StringIO()
        err_buf = io.StringIO()

        def _fake_run_git(_repo_root: Path, git_args: list[str], *, timeout: int = 60) -> tuple[int, str, str]:
            if git_args == ["branch", "--show-current"]:
                return 0, "Refactor\n", ""
            if git_args == ["rev-parse", "HEAD"]:
                return 0, "0" * 40 + "\n", ""
            return 0, "", ""

        def _fake_git_origin(repo_root: Path) -> tuple[str, str]:
            return repo_root.name, ""

        with (
            mock.patch.dict(os.environ, env, clear=True),
            mock.patch.object(config_mod, "_git_origin_identity", side_effect=_fake_git_origin),
            mock.patch.object(session_mod, "_run_git", side_effect=_fake_run_git),
            redirect_stdout(out_buf),
            redirect_stderr(err_buf),
        ):
            try:
                rc = cma_cli_main.main(argv)
            except SystemExit as exc:
                rc = int(exc.code) if isinstance(exc.code, int) else 1
        return rc, out_buf.getvalue(), err_buf.getvalue()

    def run_cma_json(
        self,
        argv: list[str],
        *,
        context: str | None = None,
        extra_env: dict[str, str] | None = None,
    ) -> tuple[int, dict[str, Any], str]:
        full_argv = argv if "--json" in argv else [*argv, "--json"]
        rc, stdout, stderr = self.run_cma(full_argv, context=context, extra_env=extra_env)
        payload = json.loads(stdout)
        return rc, payload, stderr

    def start_session(
        self,
        *,
        agent: str = "TestAgent",
        purpose: str = "Unit test session",
        context: str | None = None,
        extra_args: list[str] | None = None,
    ) -> dict[str, Any]:
        argv = ["session", "start", "--agent", agent, "--purpose", purpose, *(extra_args or [])]
        rc, payload, stderr = self.run_cma_json(argv, context=context)
        self.assertEqual(rc, EXIT_OK, f"session start failed: {payload} / {stderr}")
        self.assertTrue(payload["ok"])
        return payload["data"]


class TestSessionLifecycle(IsolatedCmaTestCase):
    """Tests for `cma session` start, status, id, workspace-path, event, artifact, run, lock, finish, and isolation."""

    def test_start_rejects_blank_agent_and_purpose(self) -> None:
        rc1, p1, _ = self.run_cma_json(["session", "start", "--agent", "   ", "--purpose", "Valid"])
        self.assertEqual(rc1, EXIT_USAGE)
        self.assertFalse(p1["ok"])
        self.assertEqual(p1["error"]["code"], "invalid_usage")

        rc2, p2, _ = self.run_cma_json(["session", "start", "--agent", "Codex", "--purpose", " \t "])
        self.assertEqual(rc2, EXIT_USAGE)
        self.assertFalse(p2["ok"])
        self.assertEqual(p2["error"]["code"], "invalid_usage")

    def test_start_reuse_and_no_reuse_and_other_agent_guard(self) -> None:
        started = self.start_session(agent="Codex", purpose="Reuse test")
        self.assertFalse(started["reused"])

        # Same agent reuses by default.
        reused = self.start_session(agent="Codex", purpose="Second start")
        self.assertTrue(reused["reused"])
        self.assertEqual(reused["sessionId"], started["sessionId"])

        # --no-reuse refuses reuse even for same agent.
        rc_nr, p_nr, _ = self.run_cma_json(
            ["session", "start", "--agent", "Codex", "--purpose", "Fresh only", "--no-reuse"]
        )
        self.assertEqual(rc_nr, EXIT_USAGE)
        self.assertFalse(p_nr["ok"])
        self.assertEqual(p_nr["error"]["code"], "session_already_active")

        # Different agent in same context is refused.
        rc_other, p_other, _ = self.run_cma_json(
            ["session", "start", "--agent", "OtherAgent", "--purpose", "Collision"]
        )
        self.assertEqual(rc_other, EXIT_USAGE)
        self.assertFalse(p_other["ok"])
        self.assertEqual(p_other["error"]["code"], "session_owned_by_other_agent")

    def test_workspace_path_and_workspace_identity_json(self) -> None:
        rc, payload, _ = self.run_cma_json(["session", "workspace-path", "--ensure"])
        self.assertEqual(rc, EXIT_OK)
        ws = Path(payload["data"]["shadowWorkspace"])
        self.assertTrue(str(ws).startswith(str(self.shadow_root)))
        identity_path = ws / "workspace-identity.json"
        self.assertTrue(identity_path.is_file())
        identity = json.loads(identity_path.read_text(encoding="utf-8"))
        self.assertEqual(identity["repositoryName"], self.fake_repo.name)
        self.assertIn("normalizedGitRootSha256", identity)
        self.assertEqual(len(identity["normalizedGitRootSha256"]), 64)

        # Plain text mode returns the exact path.
        rc_txt, stdout_txt, _ = self.run_cma(["session", "workspace-path"])
        self.assertEqual(rc_txt, EXIT_OK)
        self.assertEqual(Path(stdout_txt.strip()), ws)

    def test_status_id_and_event_lifecycle(self) -> None:
        # Before starting: status inactive, id exits 2.
        rc_st0, st0, _ = self.run_cma_json(["session", "status"])
        self.assertEqual(rc_st0, EXIT_OK)
        self.assertFalse(st0["data"]["active"])
        self.assertIsNone(st0["data"]["sessionId"])

        rc_id0, id0, _ = self.run_cma_json(["session", "id"])
        self.assertEqual(rc_id0, EXIT_USAGE)
        self.assertFalse(id0["ok"])

        started = self.start_session(agent="Codex", purpose="Status and events")
        sid = started["sessionId"]

        # workspace-identity.json must exist in the isolated shadow workspace.
        ws = Path(started["shadowWorkspace"])
        self.assertTrue((ws / "workspace-identity.json").is_file())

        # `cma session id` returns active session ID in JSON and plain text.
        rc_id1, id1, _ = self.run_cma_json(["session", "id"])
        self.assertEqual(rc_id1, EXIT_OK)
        self.assertEqual(id1["data"]["sessionId"], sid)

        rc_id_txt, id_txt, _ = self.run_cma(["session", "id"])
        self.assertEqual(rc_id_txt, EXIT_OK)
        self.assertEqual(id_txt.strip(), sid)

        # `cma session event` rejects blank message and records valid events.
        rc_blank, p_blank, _ = self.run_cma_json(["session", "event", "--type", "note", "--message", "   "])
        self.assertEqual(rc_blank, EXIT_USAGE)
        self.assertFalse(p_blank["ok"])

        rc_ev, p_ev, _ = self.run_cma_json(
            [
                "session",
                "event",
                "--type",
                "finding",
                "--message",
                "Observed deterministic state",
                "--reference",
                "unit-test",
                "--details",
                "All assertions green",
            ]
        )
        self.assertEqual(rc_ev, EXIT_OK)
        self.assertTrue(p_ev["data"]["recorded"])
        self.assertEqual(p_ev["data"]["type"], "finding")

        rc_st1, st1, _ = self.run_cma_json(["session", "status"])
        self.assertEqual(rc_st1, EXIT_OK)
        self.assertTrue(st1["data"]["active"])
        self.assertEqual(st1["data"]["sessionId"], sid)
        self.assertGreaterEqual(st1["data"]["eventCount"], 2)  # session.start + finding
        self.assertEqual(st1["data"]["openCommands"], 0)

    def test_artifact_copy_unique_suffix_and_symlink_rejection(self) -> None:
        self.start_session(agent="Codex", purpose="Artifact tests")
        src_file = self.tmp_root / "sample-evidence.txt"
        content = b"deterministic artifact payload\nline2\n"
        src_file.write_bytes(content)
        expected_sha = _sha256_bytes(content)

        # Rapid back-to-back retention of the exact same file must not collide.
        rc1, a1, _ = self.run_cma_json(
            ["session", "artifact", "--path", str(src_file), "--description", "First capture"]
        )
        rc2, a2, _ = self.run_cma_json(
            ["session", "artifact", "--path", str(src_file), "--description", "Second capture"]
        )
        self.assertEqual(rc1, EXIT_OK)
        self.assertEqual(rc2, EXIT_OK)
        dest1 = Path(a1["data"]["destination"])
        dest2 = Path(a2["data"]["destination"])
        self.assertNotEqual(dest1, dest2)
        self.assertTrue(dest1.is_file())
        self.assertTrue(dest2.is_file())
        self.assertEqual(a1["data"]["sha256"], expected_sha)
        self.assertEqual(a2["data"]["sha256"], expected_sha)
        self.assertEqual(_sha256_file(dest1), expected_sha)
        self.assertEqual(_sha256_file(dest2), expected_sha)

        # Reject symlinks (or NTFS directory junctions on Windows without symlink privilege).
        reparse_tested = False
        symlink_path = self.tmp_root / "symlink-evidence.txt"
        try:
            os.symlink(src_file, symlink_path)
        except OSError:
            symlink_path = None
        if symlink_path is not None:
            reparse_tested = True
            rc_sym, p_sym, _ = self.run_cma_json(
                ["session", "artifact", "--path", str(symlink_path), "--description", "Should reject symlink"]
            )
            self.assertEqual(rc_sym, EXIT_USAGE)
            self.assertFalse(p_sym["ok"])
            self.assertEqual(p_sym["error"]["code"], "reparse_point_rejected")

        if os.name == "nt":
            target_dir = self.tmp_root / "junction-target"
            target_dir.mkdir()
            (target_dir / "nested.txt").write_text("hello\n", encoding="utf-8")
            junction_dir = self.tmp_root / "junction-link"
            res = subprocess.run(
                ["cmd", "/d", "/c", "mklink", "/J", str(junction_dir), str(target_dir)],
                capture_output=True,
                text=True,
                check=False,
            )
            if res.returncode == 0 and junction_dir.exists():
                reparse_tested = True
                rc_j, p_j, _ = self.run_cma_json(
                    ["session", "artifact", "--path", str(junction_dir), "--description", "Should reject junction"]
                )
                self.assertEqual(rc_j, EXIT_USAGE)
                self.assertFalse(p_j["ok"])
                self.assertEqual(p_j["error"]["code"], "reparse_point_rejected")

                rc_jf, p_jf, _ = self.run_cma_json(
                    [
                        "session",
                        "artifact",
                        "--path",
                        str(junction_dir / "nested.txt"),
                        "--description",
                        "Should reject file under junction",
                    ]
                )
                self.assertEqual(rc_jf, EXIT_USAGE)
                self.assertEqual(p_jf["error"]["code"], "reparse_point_rejected")

        self.assertTrue(reparse_tested, "Expected at least one real symlink or NTFS junction rejection test to run.")

    def test_run_exit_code_propagation_and_secret_redaction(self) -> None:
        # Place a synthetic Prism bridge-token.txt inside the isolated CMA_PRISM_ROOT.
        bridge_tok = "PrismBridgeTok0123456789abcdefghijkLMNOPQRS"
        tok_file = self.prism_root / "instances" / "TestPack" / "minecraft" / "config" / "cma" / "bridge-token.txt"
        tok_file.parent.mkdir(parents=True, exist_ok=True)
        tok_file.write_text(bridge_tok + "\n", encoding="utf-8")

        started = self.start_session(agent="Codex", purpose="Run exit code and redaction")
        session_dir = Path(started["sessionDirectory"])

        bearer_header_tok = "HeaderBearerSecret0123456789abcdef"
        inline_bearer_tok = "InlineBearerSecret0123456789abcdef"
        password_secret = "UltraSecretPass98765"
        ghp_secret = "ghp_1234567890abcdef1234567890abcdef1234"
        all_secrets = (bridge_tok, bearer_header_tok, inline_bearer_tok, password_secret, ghp_secret)

        child_code = (
            "import sys\n"
            f"sys.stdout.write('Authorization: Bearer {bearer_header_tok}\\n')\n"
            f"sys.stdout.write('password={password_secret} token={bridge_tok}\\n')\n"
            f"sys.stderr.write('Bearer {inline_bearer_tok} pat={ghp_secret} raw={bridge_tok}\\n')\n"
            "sys.exit(7)\n"
        )

        # Plain-text mode: verifies stdout, stderr, transcript, events, and non-zero exit code 7.
        rc, stdout_txt, stderr_txt = self.run_cma(
            ["session", "run", "--", sys.executable, "-c", child_code]
        )
        self.assertEqual(rc, 7)
        self.assertIn("<redacted>", stdout_txt)
        self.assertIn("<redacted>", stderr_txt)
        for secret in all_secrets:
            self.assertNotIn(secret, stdout_txt)
            self.assertNotIn(secret, stderr_txt)

        # Verify saved transcript and events.jsonl contain zero raw secrets.
        transcripts = sorted((session_dir / "commands").glob("*.log"))
        self.assertEqual(len(transcripts), 1)
        transcript_text = transcripts[0].read_text(encoding="utf-8")
        events_text = (session_dir / "events.jsonl").read_text(encoding="utf-8")
        self.assertIn("<redacted>", transcript_text)
        for secret in all_secrets:
            self.assertNotIn(secret, transcript_text)
            self.assertNotIn(secret, events_text)

        # JSON mode also propagates exit code 5 and redacts both stdout/stderr fields.
        rc_j, payload_j, _ = self.run_cma_json(
            [
                "session",
                "run",
                "--json",
                "--",
                sys.executable,
                "-c",
                f"import sys; print('password={password_secret} {bridge_tok}'); "
                f"print('{ghp_secret}', file=sys.stderr); sys.exit(5)",
            ]
        )
        self.assertEqual(rc_j, 5)
        self.assertFalse(payload_j["ok"])
        self.assertEqual(payload_j["data"]["exitCode"], 5)
        self.assertFalse(payload_j["data"]["succeeded"])
        serialized = json.dumps(payload_j)
        self.assertIn("<redacted>", serialized)
        for secret in (password_secret, bridge_tok, ghp_secret):
            self.assertNotIn(secret, serialized)

    def test_sibling_lock_file_allows_concurrent_reads_and_excluded_from_zip(self) -> None:
        started = self.start_session(agent="Codex", purpose="Sibling lock verification")
        session_dir = Path(started["sessionDirectory"])
        events_path = session_dir / "events.jsonl"
        lock_path = session_dir / "events.jsonl.lock"

        self.assertTrue(events_path.is_file())
        self.assertTrue(lock_path.is_file())

        # 1. Verify append_jsonl_locked actually synchronizes on sibling events.jsonl.lock,
        #    while events.jsonl itself remains readable even when events.jsonl.lock is locked.
        lock_flags = os.O_CREAT | os.O_RDWR | getattr(os, "O_BINARY", 0)
        lock_fd = os.open(str(lock_path), lock_flags, 0o600)
        try:
            if os.name == "nt":
                import msvcrt

                os.lseek(lock_fd, 0, os.SEEK_SET)
                msvcrt.locking(lock_fd, msvcrt.LK_NBLCK, 1)
            else:
                import fcntl

                fcntl.flock(lock_fd, fcntl.LOCK_EX | fcntl.LOCK_NB)

            # While sibling lock is held, reading events.jsonl MUST still succeed!
            initial_text = events_path.read_text(encoding="utf-8")
            self.assertIn("session.start", initial_text)

            # And append_jsonl_locked must hit lock_timeout because it respects events.jsonl.lock.
            with self.assertRaises(CmaError) as ctx:
                session_mod.append_jsonl_locked(events_path, {"probe": True}, max_attempts=2)
            self.assertEqual(ctx.exception.error_code, "lock_timeout")
        finally:
            try:
                if os.name == "nt":
                    import msvcrt

                    os.lseek(lock_fd, 0, os.SEEK_SET)
                    msvcrt.locking(lock_fd, msvcrt.LK_UNLCK, 1)
                else:
                    import fcntl

                    fcntl.flock(lock_fd, fcntl.LOCK_UN)
            finally:
                os.close(lock_fd)

        # 2. Concurrent writer + reader threads on events.jsonl must succeed cleanly on Windows.
        errors: list[Exception] = []
        stop_reading = threading.Event()
        read_snapshots = 0

        def _reader() -> None:
            nonlocal read_snapshots
            while not stop_reading.is_set():
                try:
                    raw = events_path.read_text(encoding="utf-8")
                    for line in raw.splitlines():
                        if line.strip():
                            json.loads(line)
                    read_snapshots += 1
                except Exception as exc:
                    errors.append(exc)
                    return

        reader_thread = threading.Thread(target=_reader, daemon=True)
        reader_thread.start()
        try:
            for idx in range(12):
                session_mod.append_jsonl_locked(
                    events_path,
                    {
                        "schemaVersion": 1,
                        "timestampUtc": session_mod._iso_utc(),
                        "timestampLocal": session_mod._iso_local(),
                        "sessionId": started["sessionId"],
                        "agent": "Codex",
                        "type": "note",
                        "message": f"concurrent-event-{idx}",
                        "data": {},
                    },
                )
        finally:
            stop_reading.set()
            reader_thread.join(timeout=5)

        self.assertEqual(errors, [], f"Concurrent read failed: {errors}")
        self.assertGreater(read_snapshots, 0)

        # 3. Finish session and confirm events.jsonl.lock is NOT in manifest.json or archive ZIP.
        rc_fin, fin, _ = self.run_cma_json(
            [
                "session",
                "finish",
                "--outcome",
                "complete",
                "--summary",
                "Lock verified",
                "--gap-review",
                "no_gaps",
                "--client-disposition",
                "none",
            ]
        )
        self.assertEqual(rc_fin, EXIT_OK)
        archive_path = Path(fin["data"]["archivePath"])
        with zipfile.ZipFile(archive_path, "r") as zf:
            names = set(zf.namelist())
            self.assertNotIn("events.jsonl.lock", names)
            self.assertFalse(any(name.endswith(".lock") for name in names))
            manifest = json.loads(zf.read("manifest.json").decode("utf-8"))
            manifest_paths = {entry["path"] for entry in manifest["files"]}
            self.assertNotIn("events.jsonl.lock", manifest_paths)

    def test_finish_enforces_gap_review_gate(self) -> None:
        self.start_session(agent="Codex", purpose="Gap review gate test")

        # Missing --gap-review fails with exit 2 (argparse required flag).
        rc_missing, _, err_missing = self.run_cma(
            [
                "session",
                "finish",
                "--outcome",
                "complete",
                "--summary",
                "Missing gap review",
                "--client-disposition",
                "none",
            ]
        )
        self.assertEqual(rc_missing, EXIT_USAGE)
        self.assertIn("--gap-review", err_missing)

        # Claiming `reported` when no gaps were filed fails with exit 2.
        rc_mismatch1, p_m1, _ = self.run_cma_json(
            [
                "session",
                "finish",
                "--outcome",
                "complete",
                "--summary",
                "No gaps yet",
                "--gap-review",
                "reported",
                "--client-disposition",
                "none",
            ]
        )
        self.assertEqual(rc_mismatch1, EXIT_USAGE)
        self.assertEqual(p_m1["error"]["code"], "gap_review_mismatch")

        # File a real private workflow gap.
        rc_gap, p_gap, _ = self.run_cma_json(
            [
                "session",
                "gap",
                "--task",
                "Verify finish gap gate",
                "--phase",
                "in-client",
                "--expected",
                "Action succeeds",
                "--actual",
                "Action timed out",
                "--cma-version",
                "0.1.0-test",
                "--update-status",
                "Checked",
                "--attempted",
                "cma do observe.status",
            ]
        )
        self.assertEqual(rc_gap, EXIT_OK)
        self.assertTrue(p_gap["data"]["filed"])

        # Claiming `no_gaps` when a verified gap exists fails with exit 2.
        rc_mismatch2, p_m2, _ = self.run_cma_json(
            [
                "session",
                "finish",
                "--outcome",
                "complete",
                "--summary",
                "Wrong gap review",
                "--gap-review",
                "no_gaps",
                "--client-disposition",
                "none",
            ]
        )
        self.assertEqual(rc_mismatch2, EXIT_USAGE)
        self.assertEqual(p_m2["error"]["code"], "gap_review_mismatch")

        # Finishing with `--gap-review reported` succeeds.
        rc_ok, p_ok, _ = self.run_cma_json(
            [
                "session",
                "finish",
                "--outcome",
                "complete",
                "--summary",
                "Gap properly reported",
                "--gap-review",
                "reported",
                "--client-disposition",
                "none",
            ]
        )
        self.assertEqual(rc_ok, EXIT_OK)
        self.assertTrue(p_ok["data"]["archived"])
        self.assertEqual(p_ok["data"]["gapReview"], "reported")

    def test_finish_enforces_client_disposition_gate(self) -> None:
        started = self.start_session(agent="Codex", purpose="Client disposition gate")
        ptr_path = Path(started["pointerPath"])

        # Record a command touching instance `FakePack`.
        rc_cmd, _, _ = self.run_cma(
            ["session", "run", "--", sys.executable, "-c", "pass", "--instance", "FakePack"]
        )
        self.assertEqual(rc_cmd, EXIT_OK)

        inst_root = self.prism_root / "instances" / "FakePack"
        game_dir = inst_root / "minecraft"
        (game_dir / "logs").mkdir(parents=True, exist_ok=True)
        fake_proc = ProcessInfo(
            pid=42424,
            name="javaw",
            command_line=f'javaw.exe -Xmx4G --gameDir "{game_dir}"',
            start_time_utc=datetime(2026, 1, 1, 12, 0, 0, tzinfo=timezone.utc),
        )

        with mock.patch.object(session_mod, "list_candidate_processes", return_value=[fake_proc]):
            # `closed` and `none` MUST fail with exit 2 while touched client is running.
            for disp in ("closed", "none"):
                rc, payload, _ = self.run_cma_json(
                    [
                        "session",
                        "finish",
                        "--outcome",
                        "complete",
                        "--summary",
                        "Attempt premature close",
                        "--gap-review",
                        "no_gaps",
                        "--client-disposition",
                        disp,
                    ]
                )
                self.assertEqual(rc, EXIT_USAGE, f"Expected exit 2 for disposition={disp}")
                self.assertFalse(payload["ok"])
                self.assertEqual(payload["error"]["code"], "client_still_running")
                self.assertTrue(ptr_path.is_file(), "Pointer must remain active when finish is blocked.")

            # `kept-open-owner-request` requires non-blank --client-note.
            rc_ko, p_ko, _ = self.run_cma_json(
                [
                    "session",
                    "finish",
                    "--outcome",
                    "complete",
                    "--summary",
                    "Attempt kept-open without note",
                    "--gap-review",
                    "no_gaps",
                    "--client-disposition",
                    "kept-open-owner-request",
                ]
            )
            self.assertEqual(rc_ko, EXIT_USAGE)
            self.assertEqual(p_ko["error"]["code"], "client_note_required")

            # `lingering-after-shutdown` fails without Stopping! in latest.log.
            rc_ling_no_log, p_lnl, _ = self.run_cma_json(
                [
                    "session",
                    "finish",
                    "--outcome",
                    "complete",
                    "--summary",
                    "Attempt lingering without log",
                    "--gap-review",
                    "no_gaps",
                    "--client-disposition",
                    "lingering-after-shutdown",
                    "--client-note",
                    "FakePack PID 42424 lingering",
                ]
            )
            self.assertEqual(rc_ling_no_log, EXIT_USAGE)
            self.assertEqual(p_lnl["error"]["code"], "shutdown_not_logged")

            # Write Stopping! marker, test missing PID in note -> fails, then with PID -> succeeds.
            (game_dir / "logs" / "latest.log").write_text(
                "[12:00:00] [Render thread/INFO]: Stopping!\n",
                encoding="utf-8",
            )
            rc_ling_no_pid, p_lnp, _ = self.run_cma_json(
                [
                    "session",
                    "finish",
                    "--outcome",
                    "complete",
                    "--summary",
                    "Attempt lingering without PID",
                    "--gap-review",
                    "no_gaps",
                    "--client-disposition",
                    "lingering-after-shutdown",
                    "--client-note",
                    "FakePack still running after quit",
                ]
            )
            self.assertEqual(rc_ling_no_pid, EXIT_USAGE)
            self.assertEqual(p_lnp["error"]["code"], "lingering_pid_missing")

            rc_ok, p_ok, _ = self.run_cma_json(
                [
                    "session",
                    "finish",
                    "--outcome",
                    "complete",
                    "--summary",
                    "Lingering client documented",
                    "--gap-review",
                    "no_gaps",
                    "--client-disposition",
                    "lingering-after-shutdown",
                    "--client-note",
                    "FakePack PID 42424 reported to owner",
                ]
            )
            self.assertEqual(rc_ok, EXIT_OK)
            self.assertTrue(p_ok["data"]["archived"])
            self.assertFalse(ptr_path.exists())

    def test_finish_creates_exclusive_verified_zip_and_cleans_pointer(self) -> None:
        started = self.start_session(agent="Codex", purpose="Archive integrity")
        sid = started["sessionId"]
        ptr_path = Path(started["pointerPath"])
        ws = Path(started["shadowWorkspace"])

        # Add a command run and an artifact so the archive has rich contents.
        rc_run, _, _ = self.run_cma(["session", "run", "--", sys.executable, "-c", "print('ok')"])
        self.assertEqual(rc_run, EXIT_OK)
        art_src = self.tmp_root / "note.txt"
        art_src.write_text("retained evidence content\n", encoding="utf-8")
        rc_art, _, _ = self.run_cma_json(
            ["session", "artifact", "--path", str(art_src), "--description", "Test note"]
        )
        self.assertEqual(rc_art, EXIT_OK)

        # Pre-create <sessionId>.zip in today's archive date directory to verify exclusive ("x") mode
        # does NOT clobber an existing archive and allocates `.retry-1.zip`.
        date_dir = ws / "artifacts" / "agent-archives" / datetime.now(timezone.utc).strftime("%Y-%m-%d")
        date_dir.mkdir(parents=True, exist_ok=True)
        sentinel = date_dir / f"{sid}.zip"
        sentinel.write_bytes(b"preexisting-do-not-overwrite")

        rc_fin, fin, _ = self.run_cma_json(
            [
                "session",
                "finish",
                "--outcome",
                "complete",
                "--summary",
                "Archive verification complete",
                "--gap-review",
                "no_gaps",
                "--client-disposition",
                "none",
            ]
        )
        self.assertEqual(rc_fin, EXIT_OK)
        data = fin["data"]
        self.assertTrue(data["archived"])

        # Pre-existing file remained untouched; exclusive mode allocated retry-1.zip.
        self.assertEqual(sentinel.read_bytes(), b"preexisting-do-not-overwrite")
        archive_path = Path(data["archivePath"])
        self.assertEqual(archive_path.name, f"{sid}.retry-1.zip")
        self.assertTrue(archive_path.is_file())
        self.assertEqual(data["sha256"], _sha256_file(archive_path))

        # Verify ZIP CRC and SHA-256 of every file recorded in manifest.json.
        with zipfile.ZipFile(archive_path, "r") as zf:
            self.assertIsNone(zf.testzip())
            names = set(zf.namelist())
            for req in ("summary.md", "timeline.md", "manifest.json", "metadata.json", "events.jsonl"):
                self.assertIn(req, names)
            self.assertNotIn("events.jsonl.lock", names)
            manifest = json.loads(zf.read("manifest.json").decode("utf-8"))
            self.assertEqual(manifest["sessionId"], sid)
            self.assertGreaterEqual(len(manifest["files"]), 6)
            for entry in manifest["files"]:
                member_bytes = zf.read(entry["path"])
                self.assertEqual(len(member_bytes), entry["bytes"])
                self.assertEqual(_sha256_bytes(member_bytes), entry["sha256"])

        # Verify index.jsonl recorded the archive.
        index_path = ws / "artifacts" / "agent-archives" / "index.jsonl"
        self.assertTrue(index_path.is_file())
        index_entries = [json.loads(ln) for ln in index_path.read_text(encoding="utf-8").splitlines() if ln.strip()]
        self.assertEqual(len(index_entries), 1)
        self.assertEqual(index_entries[0]["sessionId"], sid)
        self.assertEqual(index_entries[0]["sha256"], data["sha256"])

        # Verify active pointer was removed cleanly.
        self.assertFalse(ptr_path.exists())
        rc_st, st, _ = self.run_cma_json(["session", "status"])
        self.assertEqual(rc_st, EXIT_OK)
        self.assertFalse(st["data"]["active"])

    def test_concurrent_session_contexts_are_completely_isolated(self) -> None:
        ctx_a = "concurrent-ctx-alpha"
        ctx_b = "concurrent-ctx-beta"

        start_a = self.start_session(agent="AgentAlpha", purpose="Task Alpha", context=ctx_a)
        start_b = self.start_session(agent="AgentBeta", purpose="Task Beta", context=ctx_b)

        self.assertNotEqual(start_a["sessionId"], start_b["sessionId"])
        self.assertNotEqual(start_a["contextKey"], start_b["contextKey"])
        self.assertNotEqual(start_a["pointerPath"], start_b["pointerPath"])
        self.assertNotEqual(start_a["sessionDirectory"], start_b["sessionDirectory"])

        # Write distinct events into each context.
        rc_ea, _, _ = self.run_cma_json(
            ["session", "event", "--type", "finding", "--message", "ALPHA-ONLY-EVENT"],
            context=ctx_a,
        )
        rc_eb, _, _ = self.run_cma_json(
            ["session", "event", "--type", "finding", "--message", "BETA-ONLY-EVENT"],
            context=ctx_b,
        )
        self.assertEqual(rc_ea, EXIT_OK)
        self.assertEqual(rc_eb, EXIT_OK)

        # Confirm `id` resolves independently per context.
        _, id_a, _ = self.run_cma_json(["session", "id"], context=ctx_a)
        _, id_b, _ = self.run_cma_json(["session", "id"], context=ctx_b)
        self.assertEqual(id_a["data"]["sessionId"], start_a["sessionId"])
        self.assertEqual(id_b["data"]["sessionId"], start_b["sessionId"])

        # Finish context A; context B must remain active and unaffected.
        rc_fa, fin_a, _ = self.run_cma_json(
            [
                "session",
                "finish",
                "--outcome",
                "complete",
                "--summary",
                "Alpha finished",
                "--gap-review",
                "no_gaps",
                "--client-disposition",
                "none",
            ],
            context=ctx_a,
        )
        self.assertEqual(rc_fa, EXIT_OK)
        self.assertTrue(fin_a["data"]["archived"])

        _, st_a, _ = self.run_cma_json(["session", "status"], context=ctx_a)
        _, st_b, _ = self.run_cma_json(["session", "status"], context=ctx_b)
        self.assertFalse(st_a["data"]["active"])
        self.assertTrue(st_b["data"]["active"])
        self.assertEqual(st_b["data"]["sessionId"], start_b["sessionId"])

        # Verify zero cross-contamination in events.jsonl.
        events_a = (Path(start_a["sessionDirectory"]) / "events.jsonl").read_text(encoding="utf-8")
        events_b = (Path(start_b["sessionDirectory"]) / "events.jsonl").read_text(encoding="utf-8")
        self.assertIn("ALPHA-ONLY-EVENT", events_a)
        self.assertNotIn("BETA-ONLY-EVENT", events_a)
        self.assertIn("BETA-ONLY-EVENT", events_b)
        self.assertNotIn("ALPHA-ONLY-EVENT", events_b)

        # Finish context B cleanly too.
        rc_fb, fin_b, _ = self.run_cma_json(
            [
                "session",
                "finish",
                "--outcome",
                "complete",
                "--summary",
                "Beta finished",
                "--gap-review",
                "no_gaps",
                "--client-disposition",
                "none",
            ],
            context=ctx_b,
        )
        self.assertEqual(rc_fb, EXIT_OK)
        self.assertNotEqual(fin_a["data"]["archivePath"], fin_b["data"]["archivePath"])


class TestWorkflowGaps(IsolatedCmaTestCase):
    """Tests for `cma session gap` validation, repeat-of, windows-control, and pre-write checks."""

    def _base_gap_args(self) -> list[str]:
        return [
            "session",
            "gap",
            "--task",
            "Test gap filing",
            "--phase",
            "in-client",
            "--expected",
            "Structured route succeeds",
            "--actual",
            "Action failed unexpectedly",
            "--cma-version",
            "0.1.0-test",
            "--update-status",
            "Checked manifest",
        ]

    def test_gap_requires_attempted_route(self) -> None:
        started = self.start_session(agent="Codex", purpose="Gap attempted required")
        ws = Path(started["shadowWorkspace"])
        gap_dir = ws / "logs" / "workflow-gaps" / started["sessionId"]

        rc, payload, _ = self.run_cma_json(self._base_gap_args())
        self.assertEqual(rc, EXIT_USAGE)
        self.assertFalse(payload["ok"])
        self.assertIn("attempted", payload["error"]["message"].lower())
        self.assertEqual(list(gap_dir.glob("*.json")) if gap_dir.is_dir() else [], [])

    def test_gap_validates_repeat_of_exists_and_inherits_fields(self) -> None:
        self.start_session(agent="Codex", purpose="Gap repeat-of test")

        # Non-UUID --repeat-of fails.
        rc_bad, p_bad, _ = self.run_cma_json(
            [*self._base_gap_args(), "--attempted", "cma do observe.status", "--repeat-of", "not-a-uuid"]
        )
        self.assertEqual(rc_bad, EXIT_USAGE)
        self.assertFalse(p_bad["ok"])

        # Valid UUID that does not exist fails.
        missing_id = str(uuid.uuid4())
        rc_miss, p_miss, _ = self.run_cma_json(
            [*self._base_gap_args(), "--attempted", "cma do observe.status", "--repeat-of", missing_id]
        )
        self.assertEqual(rc_miss, EXIT_USAGE)
        self.assertFalse(p_miss["ok"])

        # Create a real prior report, then repeat it cleanly.
        rc_first, first, _ = self.run_cma_json(
            [*self._base_gap_args(), "--attempted", "cma do observe.status"]
        )
        self.assertEqual(rc_first, EXIT_OK)
        prior_id = first["data"]["id"]

        rc_rep, rep, _ = self.run_cma_json(
            [
                "session",
                "gap",
                "--repeat-of",
                prior_id,
                "--actual",
                "Reproduced the same timeout on retry",
            ]
        )
        self.assertEqual(rc_rep, EXIT_OK)
        rep_path = Path(rep["data"]["path"])
        rep_obj = json.loads(rep_path.read_text(encoding="utf-8"))
        self.assertEqual(rep_obj["relatedReportId"], prior_id)
        self.assertEqual(rep_obj["task"], "Test gap filing")
        self.assertEqual(rep_obj["attemptedRoutes"], ["cma do observe.status"])

    def test_gap_preserves_windows_control_failed(self) -> None:
        self.start_session(agent="Codex", purpose="Gap windows-control failed")

        rc, payload, _ = self.run_cma_json(
            [
                *self._base_gap_args(),
                "--attempted",
                "cma do screen.inspect",
                "--windows-control",
                "failed",
            ]
        )
        self.assertEqual(rc, EXIT_OK)
        self.assertEqual(payload["data"]["windowsControl"], "failed")

        saved = json.loads(Path(payload["data"]["path"]).read_text(encoding="utf-8"))
        self.assertEqual(saved["windowsControl"], "failed")

    def test_windows_gap_requires_latest_stable_checked_and_validates_before_private_write(self) -> None:
        started = self.start_session(agent="Codex", purpose="Windows gap pre-write validation")
        ws = Path(started["shadowWorkspace"])
        gap_dir = ws / "logs" / "workflow-gaps" / started["sessionId"]
        public_log = self.tmp_root / "public-windows-gaps.jsonl"

        # 1. Missing --latest-stable-checked MUST fail BEFORE writing any private gap file.
        rc_no_check, p_nc, _ = self.run_cma_json(
            [
                *self._base_gap_args(),
                "--attempted",
                "cma do ui.click",
                "--windows",
                "--windows-action",
                "Clicked modal button",
                "--log-path",
                str(public_log),
            ]
        )
        self.assertEqual(rc_no_check, EXIT_USAGE)
        self.assertFalse(p_nc["ok"])
        self.assertIn("--latest-stable-checked", p_nc["error"]["message"])
        self.assertEqual(list(gap_dir.glob("*.json")) if gap_dir.is_dir() else [], [])
        self.assertFalse(public_log.exists())

        # 2. Unsafe suggestedCapability (contains secret / private path) MUST fail BEFORE writing private file.
        rc_bad_sug, p_bs, _ = self.run_cma_json(
            [
                *self._base_gap_args(),
                "--attempted",
                "cma do ui.click",
                "--windows",
                "--windows-action",
                "Clicked modal button",
                "--latest-stable-checked",
                "--suggested",
                "Read C:\\Users\\alice\\secret.txt or ghp_1234567890abcdef1234567890abcdef1234",
                "--log-path",
                str(public_log),
            ]
        )
        self.assertEqual(rc_bad_sug, EXIT_USAGE)
        self.assertEqual(p_bs["error"]["code"], "unsafe_gap_text")
        self.assertEqual(list(gap_dir.glob("*.json")) if gap_dir.is_dir() else [], [])
        self.assertFalse(public_log.exists())

        # 3. Unsafe / oversized cmaVersion MUST fail BEFORE writing private file.
        rc_bad_ver, p_bv, _ = self.run_cma_json(
            [
                "session",
                "gap",
                "--task",
                "Test gap filing",
                "--phase",
                "in-client",
                "--expected",
                "Structured route succeeds",
                "--actual",
                "Action failed unexpectedly",
                "--cma-version",
                "C:\\Users\\bob\\builds\\cma.jar",
                "--update-status",
                "Checked manifest",
                "--attempted",
                "cma do ui.click",
                "--windows",
                "--windows-action",
                "Clicked modal button",
                "--latest-stable-checked",
                "--log-path",
                str(public_log),
            ]
        )
        self.assertEqual(rc_bad_ver, EXIT_USAGE)
        self.assertEqual(p_bv["error"]["code"], "unsafe_gap_text")
        self.assertEqual(list(gap_dir.glob("*.json")) if gap_dir.is_dir() else [], [])
        self.assertFalse(public_log.exists())

        # 3b. Oversized suggestedCapability (>1000 chars) and oversized cmaVersion (>200 chars)
        #     MUST also fail BEFORE writing any private gap file.
        rc_long_sug, _, _ = self.run_cma_json(
            [
                *self._base_gap_args(),
                "--attempted",
                "cma do ui.click",
                "--windows",
                "--windows-action",
                "Clicked modal button",
                "--latest-stable-checked",
                "--suggested",
                "x" * 1005,
                "--log-path",
                str(public_log),
            ]
        )
        self.assertEqual(rc_long_sug, EXIT_USAGE)
        self.assertEqual(list(gap_dir.glob("*.json")) if gap_dir.is_dir() else [], [])

        rc_long_ver, _, _ = self.run_cma_json(
            [
                "session",
                "gap",
                "--task",
                "Test gap filing",
                "--phase",
                "in-client",
                "--expected",
                "Structured route succeeds",
                "--actual",
                "Action failed unexpectedly",
                "--cma-version",
                "v" * 205,
                "--update-status",
                "Checked manifest",
                "--attempted",
                "cma do ui.click",
                "--windows",
                "--windows-action",
                "Clicked modal button",
                "--latest-stable-checked",
                "--log-path",
                str(public_log),
            ]
        )
        self.assertEqual(rc_long_ver, EXIT_USAGE)
        self.assertEqual(list(gap_dir.glob("*.json")) if gap_dir.is_dir() else [], [])

        # 4. Valid --windows + --latest-stable-checked writes both private gap and sanitized public JSONL.
        rc_ok, p_ok, _ = self.run_cma_json(
            [
                *self._base_gap_args(),
                "--attempted",
                "cma do ui.click",
                "--windows",
                "--windows-action",
                "Clicked modal confirmation button",
                "--latest-stable-checked",
                "--suggested",
                "Add semantic dialog confirm action",
                "--log-path",
                str(public_log),
            ]
        )
        self.assertEqual(rc_ok, EXIT_OK)
        self.assertTrue(p_ok["data"]["filed"])
        self.assertTrue(p_ok["data"]["windowsGapAppended"])
        self.assertEqual(len(list(gap_dir.glob("*.json"))), 1)
        self.assertTrue(public_log.is_file())
        pub_lines = [json.loads(ln) for ln in public_log.read_text(encoding="utf-8").splitlines() if ln.strip()]
        self.assertEqual(len(pub_lines), 1)
        self.assertTrue(pub_lines[0]["latestStableChecked"])
        self.assertEqual(pub_lines[0]["suggestedCapability"], "Add semantic dialog confirm action")


class TestBuiltInGuides(IsolatedCmaTestCase):
    """Tests for `cma guide` topic cards, search, required always-on rules, and zero legacy commands."""

    def test_guide_list_returns_all_12_expected_topics(self) -> None:
        rc, payload, _ = self.run_cma_json(["guide", "list"])
        self.assertEqual(rc, EXIT_OK)
        self.assertTrue(payload["ok"])
        self.assertEqual(payload["command"], "guide list")
        topics = [row["topic"] for row in payload["data"]["topics"]]
        self.assertEqual(tuple(topics), EXPECTED_GUIDE_TOPICS)
        self.assertEqual(len(topics), 12)

    def test_every_topic_card_is_nonempty_and_concise(self) -> None:
        for topic in EXPECTED_GUIDE_TOPICS:
            rc, payload, _ = self.run_cma_json(["guide", topic])
            self.assertEqual(rc, EXIT_OK, f"Failed to fetch guide topic '{topic}'")
            data = payload["data"]
            content = data["content"]
            lines = content.splitlines()
            self.assertTrue(content.strip(), f"Guide '{topic}' must be non-empty")
            self.assertEqual(data["lines"], len(lines))
            self.assertLessEqual(
                len(lines),
                55,
                f"Guide '{topic}' has {len(lines)} lines, exceeding max 55 lines",
            )

        # Unknown topic exits 2.
        rc_unk, p_unk, _ = self.run_cma_json(["guide", "does-not-exist"])
        self.assertEqual(rc_unk, EXIT_USAGE)
        self.assertFalse(p_unk["ok"])

    def test_guide_search_finds_relevant_topics(self) -> None:
        cases = (
            ("mc-check", "testing"),
            ("screenEpoch", "gui-epochs"),
            ("VaultEndScreen", "vault"),
            ("ReplayMod", "replay"),
            ("shadow-runtime-root.txt", "architecture"),
            ("ClientDisposition", "safety"),
        )
        for keyword, expected_topic in cases:
            rc, payload, _ = self.run_cma_json(["guide", "search", keyword])
            self.assertEqual(rc, EXIT_OK, f"Search failed for {keyword}")
            matched_topics = [m["topic"] for m in payload["data"]["matches"]]
            self.assertIn(
                expected_topic,
                matched_topics,
                f"Expected '{expected_topic}' in search results for '{keyword}', got {matched_topics}",
            )

        # Multi-word search works.
        rc_mw, p_mw, _ = self.run_cma_json(["guide", "search", "Vault", "Hunters"])
        self.assertEqual(rc_mw, EXIT_OK)
        self.assertIn("vault", [m["topic"] for m in p_mw["data"]["matches"]])

        # Empty search exits 2.
        rc_empty, p_empty, _ = self.run_cma_json(["guide", "search"])
        self.assertEqual(rc_empty, EXIT_USAGE)
        self.assertFalse(p_empty["ok"])

    def test_guides_include_all_required_always_on_rules(self) -> None:
        combined = "\n\n".join(
            f"{card.title}\n{card.summary}\n{card.body}" for card in guides_mod.GUIDES.values()
        )
        combined_lower = combined.lower()

        # 1. Vault Hunters scope exclusion.
        self.assertRegex(
            combined_lower,
            r"do not trigger cma merely because a minecraft or vault hunters instance contains cma",
        )
        self.assertIn("exclude unrelated mod coding", combined_lower)

        # 2. Never delete/revert/overwrite files you did not create.
        self.assertRegex(
            combined_lower,
            r"never delete,\s*revert,\s*or overwrite files you did not create",
        )

        # 3. No push/publish without authorization.
        self.assertRegex(combined_lower, r"never push.*without user approval")

        # 4. No -slim JAR & no running-client JAR swap.
        self.assertRegex(combined_lower, r"non-`?-slim`?\s*jar|-slim\.jar")
        self.assertRegex(
            combined_lower,
            r"never (?:hot-swap|replace) a jar (?:used by a running client|while the client runs)",
        )

        # 5. mc-check first.
        self.assertRegex(combined_lower, r"`?mc-check`?\s+first")

        # 6. Mandatory `cma session gap`.
        self.assertIn("cma session gap", combined_lower)
        self.assertIn("mandatory workflow gaps", combined_lower)

        # 7. Every ClientDisposition value documented.
        for disp in session_mod.CLIENT_DISPOSITIONS:
            self.assertIn(disp, combined, f"Missing ClientDisposition value '{disp}' in guides")

        # 8. shadow-runtime-root.txt documented.
        self.assertIn("shadow-runtime-root.txt", combined)

    def test_guides_contain_zero_broken_legacy_commands(self) -> None:
        forbidden_patterns: tuple[tuple[str, str], ...] = (
            ("cma native-plan", r"(?i)\bcma\s+native-plan\b"),
            ("configure-bridge", r"(?i)\bconfigure-bridge\b"),
            ("Set-CmaPackagePreference", r"(?i)\bSet-CmaPackagePreference\b"),
            ("install-mod -Auto", r"(?i)\binstall-mod\s+-Auto\b"),
            ("unprefixed runtime-root.txt", r"(?i)(?<!shadow-)runtime-root\.txt"),
        )
        for topic, card in guides_mod.GUIDES.items():
            full_text = f"{card.title}\n{card.summary}\n{card.body}"
            for label, pattern in forbidden_patterns:
                match = re.search(pattern, full_text)
                self.assertIsNone(
                    match,
                    f"Forbidden legacy reference '{label}' found in guide '{topic}': {match.group(0) if match else ''}",
                )


if __name__ == "__main__":
    unittest.main()
