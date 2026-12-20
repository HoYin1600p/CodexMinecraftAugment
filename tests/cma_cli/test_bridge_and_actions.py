"""Tests for cma_cli.bridge and cma_cli.actions against a local loopback mock HTTPv1 server."""

from __future__ import annotations

import contextlib
import gc
import hashlib
import http.server
import io
import json
import os
import sys
import tempfile
import threading
import unittest
import urllib.error
import urllib.parse
import uuid
import warnings
from pathlib import Path
from typing import Any
from unittest import mock

REPO_ROOT = Path(__file__).resolve().parents[2]
if str(REPO_ROOT) not in sys.path:
    sys.path.insert(0, str(REPO_ROOT))

from cma_cli import cli  # noqa: E402
from cma_cli.bridge import BridgeClient, BridgeConnection, validate_loopback_url  # noqa: E402
from cma_cli.contract import BridgeError, EXIT_BRIDGE, EXIT_OK, EXIT_USAGE, SafetyError, UsageError  # noqa: E402

VALID_TOKEN = "T0k3n_AbCdEfGhIjKlMnOpQrStUvWxYz0123456789_"
LEASE_TOKEN = "LeaseToken_SecretValue_0123456789ABCDEF"


def _run_cli(
    argv: list[str],
    *,
    env_overrides: dict[str, str] | None = None,
    stdin_text: str | None = None,
) -> tuple[int, str, str]:
    stdout_buf = io.StringIO()
    stderr_buf = io.StringIO()
    with mock.patch.dict(os.environ, env_overrides or {}, clear=False):
        with contextlib.redirect_stdout(stdout_buf), contextlib.redirect_stderr(stderr_buf):
            if stdin_text is not None:
                with mock.patch.object(sys, "stdin", io.StringIO(stdin_text)):
                    rc = cli.main(argv)
            else:
                rc = cli.main(argv)
    return rc, stdout_buf.getvalue(), stderr_buf.getvalue()


class _MockBridgeState:
    def __init__(self, token: str) -> None:
        self.lock = threading.Lock()
        self.token = token
        self.requests: list[dict[str, Any]] = []
        self.armed = True
        self.max_event_wait_millis = 25000
        self.arm_status = 200
        self.arm_response: dict[str, Any] | None = None
        self.control_status_code = 200
        self.control_claim_code = 200
        self.control_renew_code = 200
        self.control_release_code = 200
        self.redirect_paths: dict[str, tuple[int, str]] = {}
        self.redirect_target_hits = 0
        self.echo_secret_on_path: dict[str, int] = {}
        self.action_polls_before_done = 1
        self.action_terminal_status = "SUCCEEDED"
        self.action_store: dict[str, dict[str, Any]] = {}
        self.plan_429_remaining = 0
        self.plan_429_retry_after = "0.2"
        self.plan_polls_before_done = 1
        self.plan_store: dict[str, dict[str, Any]] = {}
        self.artifacts: dict[str, dict[str, Any]] = {}


class _MockBridgeHandler(http.server.BaseHTTPRequestHandler):
    state: _MockBridgeState

    def log_message(self, format: str, *args: object) -> None:  # noqa: A002
        return

    def _send_json(self, code: int, payload: Any, headers: dict[str, str] | None = None) -> None:
        body = json.dumps(payload).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        for k, v in (headers or {}).items():
            self.send_header(k, v)
        self.end_headers()
        self.wfile.write(body)

    def _send_bytes(self, code: int, data: bytes, headers: dict[str, str] | None = None) -> None:
        self.send_response(code)
        self.send_header("Content-Length", str(len(data)))
        for k, v in (headers or {}).items():
            self.send_header(k, v)
        self.end_headers()
        self.wfile.write(data)

    def _handle(self, method: str) -> None:
        st = self.state
        parsed = urllib.parse.urlsplit(self.path)
        path = parsed.path
        query = urllib.parse.parse_qs(parsed.query)

        raw_len = int(self.headers.get("Content-Length") or "0")
        raw_body = self.rfile.read(raw_len) if raw_len > 0 else b""
        json_body: Any = None
        if raw_body:
            try:
                json_body = json.loads(raw_body.decode("utf-8"))
            except json.JSONDecodeError:
                json_body = raw_body.decode("utf-8", errors="replace")

        with st.lock:
            st.requests.append(
                {
                    "method": method,
                    "path": path,
                    "query": query,
                    "headers": {k.lower(): v for k, v in self.headers.items()},
                    "body": json_body,
                }
            )
            if path == "/redirect-target":
                st.redirect_target_hits += 1
                self._send_json(200, {"ok": True})
                return

            if path in st.redirect_paths:
                code, loc = st.redirect_paths[path]
                self.send_response(code)
                self.send_header("Location", loc)
                self.send_header("Content-Length", "0")
                self.end_headers()
                return

            auth = self.headers.get("Authorization") or ""
            if auth != f"Bearer {st.token}":
                self._send_json(401, {"error": "unauthorized", "message": "Invalid bearer token"})
                return

            if path in st.echo_secret_on_path:
                err_code = st.echo_secret_on_path[path]
                leaked_lease = json_body.get("leaseToken") if isinstance(json_body, dict) else None
                msg = f"Failed for Bearer {st.token}"
                if leaked_lease:
                    msg += f" with lease {leaked_lease}"
                self._send_json(
                    err_code,
                    {
                        "error": "leaked_error",
                        "message": msg,
                        "details": {
                            "rawHeader": f"Authorization: Bearer {st.token}",
                            "leaseToken": leaked_lease or LEASE_TOKEN,
                            "nested": [f"token={st.token}"],
                        },
                    },
                )
                return

            if method == "GET" and path == "/v1/health":
                self._send_json(200, {"protocolVersion": 1, "healthy": True})
                return

            if method == "GET" and path == "/v1/status":
                self._send_json(
                    200,
                    {
                        "protocolVersion": 1,
                        "running": True,
                        "armed": st.armed,
                        "multiplayerConnected": False,
                        "allowMultiplayerControl": False,
                        "queueDepth": 0,
                        "maxEventWaitMillis": st.max_event_wait_millis,
                    },
                )
                return

            if method == "POST" and path == "/v1/auth/arm":
                if st.arm_status != 200:
                    self._send_json(
                        st.arm_status,
                        st.arm_response or {"error": "multiplayer_blocked", "message": "Multiplayer control is disabled"},
                    )
                    return
                st.armed = True
                self._send_json(200, {"armed": True, "allowMultiplayerControl": False, "message": "armed"})
                return

            if method == "POST" and path == "/v1/auth/disarm":
                st.armed = False
                self._send_json(200, {"armed": False, "allowMultiplayerControl": False, "message": "disarmed"})
                return

            if method == "GET" and path == "/v1/control":
                if st.control_status_code != 200:
                    self._send_json(st.control_status_code, {"error": "control_error", "message": "unsupported"})
                    return
                self._send_json(200, {"protocolVersion": 1, "active": False})
                return

            if method == "POST" and path == "/v1/control/claim":
                if st.control_claim_code != 200:
                    self._send_json(
                        st.control_claim_code,
                        {"error": "claim_rejected", "message": f"claim status {st.control_claim_code}"},
                    )
                    return
                self._send_json(
                    200,
                    {
                        "protocolVersion": 1,
                        "leaseToken": LEASE_TOKEN,
                        "ownerId": json_body.get("ownerId"),
                        "ttlMillis": 30000,
                    },
                )
                return

            if method == "POST" and path == "/v1/control/renew":
                if st.control_renew_code != 200:
                    self._send_json(
                        st.control_renew_code,
                        {"error": "renew_rejected", "message": f"renew failed for {json_body.get('leaseToken')}"},
                    )
                    return
                self._send_json(200, {"protocolVersion": 1, "renewed": True, "ttlMillis": 30000})
                return

            if method == "POST" and path == "/v1/control/release":
                if st.control_release_code != 200:
                    self._send_json(
                        st.control_release_code,
                        {"error": "release_rejected", "message": f"release failed for {json_body.get('leaseToken')}"},
                    )
                    return
                self._send_json(200, {"protocolVersion": 1, "released": True})
                return

            if method == "POST" and path == "/v1/reset":
                st.armed = False
                self._send_json(200, {"protocolVersion": 1, "resetScheduled": True, "message": "reset scheduled"})
                return

            if method == "GET" and path == "/v1/events":
                self._send_json(200, {"protocolVersion": 1, "events": [], "latestSequence": 0})
                return

            if method == "POST" and path == "/v1/actions":
                req_id = str(json_body["requestId"])
                st.action_store[req_id] = {
                    "requestId": req_id,
                    "action": json_body["action"],
                    "arguments": json_body.get("arguments", {}),
                    "polls": 0,
                }
                self._send_json(202, {"protocolVersion": 1, "requestId": req_id, "status": "QUEUED"})
                return

            if method == "GET" and path.startswith("/v1/requests/"):
                req_id = path.split("/v1/requests/", 1)[1]
                entry = st.action_store.get(req_id)
                if entry is None:
                    self._send_json(404, {"error": "not_found", "message": "request not found"})
                    return
                entry["polls"] += 1
                if entry["polls"] <= st.action_polls_before_done:
                    self._send_json(
                        200,
                        {
                            "protocolVersion": 1,
                            "requestId": req_id,
                            "action": entry["action"],
                            "result": {"status": "RUNNING"},
                        },
                    )
                    return
                self._send_json(
                    200,
                    {
                        "protocolVersion": 1,
                        "requestId": req_id,
                        "cmaRequestId": "cma-1",
                        "action": entry["action"],
                        "result": {
                            "status": st.action_terminal_status,
                            "message": "ok" if st.action_terminal_status == "SUCCEEDED" else "action failed",
                            "data": {"echo": entry["arguments"]},
                        },
                    },
                )
                return

            if method == "POST" and path == "/v1/plans":
                if st.plan_429_remaining > 0:
                    st.plan_429_remaining -= 1
                    self._send_json(
                        429,
                        {"error": "rate_limited", "message": "slow down"},
                        headers={"Retry-After": st.plan_429_retry_after},
                    )
                    return
                pid = str(json_body["planId"])
                plan_obj = json_body["plan"]
                steps = plan_obj.get("steps") or []
                events = []
                for idx, step in enumerate(steps, start=1):
                    events.append(
                        {
                            "sequence": idx,
                            "type": "step.succeeded",
                            "data": {"stepId": step.get("id", f"s{idx}"), "action": step.get("action", "command")},
                        }
                    )
                st.plan_store[pid] = {
                    "planId": pid,
                    "name": plan_obj.get("name", "mock-plan"),
                    "status": "RUNNING",
                    "polls": 0,
                    "steps": steps,
                    "events": events,
                }
                self._send_json(202, {"protocolVersion": 1, "planId": pid, "status": "QUEUED"})
                return

            if method == "GET" and path == "/v1/plans":
                plans = [
                    {"planId": p["planId"], "name": p["name"], "status": p["status"]}
                    for p in st.plan_store.values()
                ]
                self._send_json(200, {"protocolVersion": 1, "plans": plans})
                return

            if method == "POST" and path.startswith("/v1/plans/") and path.endswith("/cancel"):
                pid = path[len("/v1/plans/") : -len("/cancel")]
                entry = st.plan_store.get(pid)
                if entry is None:
                    self._send_json(404, {"error": "not_found", "message": "plan not found"})
                    return
                entry["status"] = "CANCELLED"
                self._send_json(200, {"protocolVersion": 1, "planId": pid, "cancellationAccepted": True})
                return

            if method == "GET" and path.startswith("/v1/plans/") and path.endswith("/events"):
                pid = path[len("/v1/plans/") : -len("/events")]
                entry = st.plan_store.get(pid)
                if entry is None:
                    self._send_json(404, {"error": "not_found", "message": "plan not found"})
                    return
                after = int((query.get("after") or ["0"])[0])
                evs = [e for e in entry["events"] if e["sequence"] > after]
                latest = entry["events"][-1]["sequence"] if entry["events"] else 0
                self._send_json(
                    200,
                    {
                        "protocolVersion": 1,
                        "planId": pid,
                        "events": evs,
                        "latestSequence": latest,
                        "truncated": False,
                    },
                )
                return

            if method == "GET" and path.startswith("/v1/plans/"):
                pid = path[len("/v1/plans/") :]
                entry = st.plan_store.get(pid)
                if entry is None:
                    self._send_json(404, {"error": "not_found", "message": "plan not found"})
                    return
                entry["polls"] += 1
                if entry["status"] == "RUNNING" and entry["polls"] > st.plan_polls_before_done:
                    entry["status"] = "SUCCEEDED"
                self._send_json(
                    200,
                    {
                        "protocolVersion": 1,
                        "plan": {
                            "planId": pid,
                            "name": entry["name"],
                            "status": entry["status"],
                            "message": "completed" if entry["status"] == "SUCCEEDED" else "in progress",
                        },
                    },
                )
                return

            if method == "GET" and path.startswith("/v1/artifacts/"):
                art_id = path[len("/v1/artifacts/") :]
                art = st.artifacts.get(art_id)
                if art is None:
                    self._send_json(404, {"error": "not_found", "message": f"artifact {art_id} not found"})
                    return
                headers = {
                    "Content-Type": art.get("contentType", "application/octet-stream"),
                    "X-CMA-Artifact-Id": art_id,
                    "X-CMA-Artifact-Category": art.get("category", "test"),
                }
                if art.get("shaHeader") is not None:
                    headers["X-CMA-Artifact-SHA256"] = art["shaHeader"]
                self._send_bytes(200, art["bytes"], headers=headers)
                return

            self._send_json(404, {"error": "not_found", "message": f"unhandled {method} {path}"})

    def do_GET(self) -> None:  # noqa: N802
        self._handle("GET")

    def do_POST(self) -> None:  # noqa: N802
        self._handle("POST")


class TestLoopbackUrlValidation(unittest.TestCase):
    def test_validate_loopback_url_accepts_valid_ipv4_loopback(self) -> None:
        self.assertEqual(validate_loopback_url("http://127.0.0.1:47653"), "http://127.0.0.1:47653")
        self.assertEqual(validate_loopback_url("http://127.0.0.1:1/"), "http://127.0.0.1:1")
        self.assertEqual(validate_loopback_url("  HTTP://127.0.0.1:65535  "), "http://127.0.0.1:65535")

    def test_validate_loopback_url_refuses_unsafe_variants(self) -> None:
        bad_urls = [
            "",
            "http://localhost:47653",
            "http://[::1]:47653",
            "https://127.0.0.1:47653",
            "http://192.168.1.10:47653",
            "http://0.0.0.0:47653",
            "http://127.0.0.2:47653",
            "http://example.com:47653",
            "http://user:pass@127.0.0.1:47653",
            "http://user@127.0.0.1:47653",
            "http://127.0.0.1:47653/v1/status",
            "http://127.0.0.1:47653/?x=1",
            "http://127.0.0.1:47653/#frag",
            "http://127.0.0.1",
            "http://127.0.0.1:0",
            "http://127.0.0.1:65536",
            "http://127.0.0.1:\u0664\u0667\u0666\u0665\u0663",  # Arabic-Indic digits
            "http://127.0.0.1:\uff14\uff17\uff16\uff15\uff13",  # Fullwidth digits
        ]
        for url in bad_urls:
            with self.subTest(url=url):
                with self.assertRaises(SafetyError) as cm:
                    validate_loopback_url(url)
                self.assertEqual(cm.exception.error_code, "unsafe_bridge_url")


class TestBridgeMockServer(unittest.TestCase):
    def setUp(self) -> None:
        self._tmp = tempfile.TemporaryDirectory(prefix="cma_bridge_test_")
        self.tmp_path = Path(self._tmp.name)
        self.token_file = self.tmp_path / "bridge-token.txt"
        self.token_file.write_text(VALID_TOKEN + "\n", encoding="utf-8")

        self.cfg_path = self.tmp_path / "config" / "config.json"
        self.prism_root = self.tmp_path / "prism"
        self.shadow_root = self.tmp_path / "shadow"
        self.runtime_root = self.tmp_path / "runtime"
        for d in (self.prism_root, self.shadow_root, self.runtime_root):
            d.mkdir(parents=True, exist_ok=True)
        self.env = {
            "CMA_CLI_CONFIG": str(self.cfg_path),
            "CMA_PRISM_ROOT": str(self.prism_root),
            "CMA_SHADOW_ROOT": str(self.shadow_root),
            "CMA_RUNTIME_ROOT": str(self.runtime_root),
            "CMA_REPO_ROOT": str(REPO_ROOT),
        }

        self.state = _MockBridgeState(VALID_TOKEN)

        class _BoundHandler(_MockBridgeHandler):
            state = self.state

        self.server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), _BoundHandler)
        self.port = self.server.server_address[1]
        self.base_url = f"http://127.0.0.1:{self.port}"
        self._thread = threading.Thread(target=self.server.serve_forever, kwargs={"poll_interval": 0.02}, daemon=True)
        self._thread.start()
        self.client = BridgeClient(BridgeConnection(base_url=self.base_url, token=VALID_TOKEN))

    def tearDown(self) -> None:
        self.server.shutdown()
        self.server.server_close()
        self._thread.join(timeout=3)
        self._tmp.cleanup()

    def _target_flags(self) -> list[str]:
        return ["--base-url", self.base_url, "--token-file", str(self.token_file)]

    def test_redirects_301_302_307_are_refused_and_never_followed(self) -> None:
        for code in (301, 302, 303, 307, 308):
            with self.subTest(redirect_code=code):
                self.state.redirect_paths["/v1/health"] = (code, f"{self.base_url}/redirect-target")
                with self.assertRaises(SafetyError) as cm:
                    self.client.health()
                self.assertEqual(cm.exception.error_code, "redirect_refused")
        # 307 on POST is also refused and never followed
        self.state.redirect_paths["/v1/auth/arm"] = (307, f"{self.base_url}/redirect-target")
        with self.assertRaises(SafetyError) as cm_post:
            self.client.arm()
        self.assertEqual(cm_post.exception.error_code, "redirect_refused")
        self.state.redirect_paths.clear()
        self.assertEqual(self.state.redirect_target_hits, 0)

        # HTTP_PROXY / HTTPS_PROXY env vars MUST be ignored by the loopback client
        from unittest import mock

        with mock.patch.dict(os.environ, {"HTTP_PROXY": "http://127.0.0.1:1", "HTTPS_PROXY": "http://127.0.0.1:1"}, clear=False):
            health = self.client.health()
            self.assertTrue(health.get("healthy"))

    def test_auth_arm_disarm_leases_and_reset(self) -> None:
        # arm 200
        res = self.client.arm()
        self.assertTrue(res["armed"])

        # arm 403 multiplayer gate
        self.state.arm_status = 403
        with self.assertRaises(BridgeError) as cm403:
            self.client.arm()
        self.assertEqual(cm403.exception.status_code, 403)
        self.assertEqual(cm403.exception.error_code, "forbidden")
        self.state.arm_status = 200

        # disarm 200
        res_dis = self.client.disarm()
        self.assertFalse(res_dis["armed"])

        # lease claim/renew/release 200
        claimed = self.client.control_claim()
        self.assertEqual(claimed["leaseToken"], LEASE_TOKEN)
        self.assertTrue(self.client.control_renew(LEASE_TOKEN)["renewed"])
        self.assertTrue(self.client.control_release(LEASE_TOKEN)["released"])

    def test_cli_lease_handle_claim_call_renew_release_without_token_leak(self) -> None:
        # Claim via CLI -> gets private leaseHandle, raw LEASE_TOKEN never printed
        rc_c, out_c, err_c = _run_cli(
            ["auth", "lease", "claim", *self._target_flags(), "--json"],
            env_overrides=self.env,
        )
        self.assertEqual(rc_c, EXIT_OK, err_c)
        self.assertNotIn(LEASE_TOKEN, out_c)
        self.assertNotIn(LEASE_TOKEN, err_c)
        data_c = json.loads(out_c)["data"]
        handle = data_c["leaseHandle"]
        self.assertTrue(handle.startswith("lease-"))

        # Use handle in `cma call --lease-handle` -> server receives real LEASE_TOKEN
        rc_call, out_call, err_call = _run_cli(
            ["call", "state.full", "--lease-handle", handle, *self._target_flags(), "--json"],
            env_overrides=self.env,
        )
        self.assertEqual(rc_call, EXIT_OK, err_call)
        self.assertNotIn(LEASE_TOKEN, out_call)
        self.assertNotIn(LEASE_TOKEN, err_call)
        last_action_req = [r for r in self.state.requests if r["path"] == "/v1/actions"][-1]
        self.assertEqual(last_action_req["body"].get("leaseToken"), LEASE_TOKEN)

        # Use handle in `cma plan run --lease-handle` and `cma plan commands --lease-handle`
        plan_json = json.dumps({"schemaVersion": 1, "name": "leased-plan", "steps": [{"action": "wait", "arguments": {"ticks": 1}}]})
        rc_pr, out_pr, err_pr = _run_cli(
            ["plan", "run", "--plan", plan_json, "--lease-handle", handle, *self._target_flags(), "--json"],
            env_overrides=self.env,
        )
        self.assertEqual(rc_pr, EXIT_OK, out_pr + err_pr)
        self.assertNotIn(LEASE_TOKEN, out_pr)
        self.assertNotIn(LEASE_TOKEN, err_pr)
        last_plan_req = [r for r in self.state.requests if r["path"] == "/v1/plans"][-1]
        self.assertEqual(last_plan_req["body"].get("leaseToken"), LEASE_TOKEN)

        cmd_file = self.tmp_path / "leased_cmds.txt"
        cmd_file.write_text("/say hello\n", encoding="utf-8", newline="\n")
        rc_pc, out_pc, err_pc = _run_cli(
            ["plan", "commands", "--file", str(cmd_file), "--lease-handle", handle, *self._target_flags(), "--json"],
            env_overrides=self.env,
        )
        self.assertEqual(rc_pc, EXIT_OK, out_pc + err_pc)
        self.assertNotIn(LEASE_TOKEN, out_pc)
        self.assertNotIn(LEASE_TOKEN, err_pc)
        last_cmd_plan_req = [r for r in self.state.requests if r["path"] == "/v1/plans"][-1]
        self.assertEqual(last_cmd_plan_req["body"].get("leaseToken"), LEASE_TOKEN)

        # Cross-bridge safety: handle issued for server A MUST be rejected for server B BEFORE any HTTP dispatch
        state_b = _MockBridgeState(VALID_TOKEN)

        class _BoundHandlerB(_MockBridgeHandler):
            state = state_b

        server_b = http.server.ThreadingHTTPServer(("127.0.0.1", 0), _BoundHandlerB)
        port_b = server_b.server_address[1]
        base_url_b = f"http://127.0.0.1:{port_b}"
        thread_b = threading.Thread(target=server_b.serve_forever, kwargs={"poll_interval": 0.02}, daemon=True)
        thread_b.start()
        try:
            target_b = ["--base-url", base_url_b, "--token-file", str(self.token_file)]
            cross_cmds = [
                ["call", "state.full", "--lease-handle", handle, *target_b, "--json"],
                ["call", "state.full", "--lease", handle, *target_b, "--json"],
                ["auth", "lease", "renew", "--lease-handle", handle, *target_b, "--json"],
                ["auth", "lease", "release", "--lease", handle, *target_b, "--json"],
                ["plan", "run", "--plan", plan_json, "--lease-handle", handle, *target_b, "--json"],
            ]
            for argv in cross_cmds:
                rc_x, out_x, err_x = _run_cli(argv, env_overrides=self.env)
                self.assertEqual(rc_x, EXIT_USAGE, f"{argv} unexpectedly returned {rc_x}: {out_x} {err_x}")
                self.assertEqual(json.loads(out_x)["error"]["code"], "lease_bridge_mismatch")
                self.assertNotIn(LEASE_TOKEN, out_x)
                self.assertNotIn(LEASE_TOKEN, err_x)
            self.assertEqual(len(state_b.requests), 0, "Cross-bridge handle must fail before any HTTP request to target B")
        finally:
            server_b.shutdown()
            server_b.server_close()
            thread_b.join(timeout=3)

        # Same-URL different-credential safety: different bearer token on same loopback URL MUST fail before HTTP dispatch
        other_token_file = self.tmp_path / "other-bridge-token.txt"
        other_token_file.write_text(("B" * 43) + "\n", encoding="utf-8")
        same_url_other_cred = ["--base-url", self.base_url, "--token-file", str(other_token_file)]
        req_before_cred = len(self.state.requests)
        other_cred_cmds = [
            ["call", "state.full", "--lease-handle", handle, *same_url_other_cred, "--json"],
            ["call", "state.full", "--lease", handle, *same_url_other_cred, "--json"],
            ["auth", "lease", "renew", "--lease-handle", handle, *same_url_other_cred, "--json"],
            ["auth", "lease", "release", "--lease", handle, *same_url_other_cred, "--json"],
            ["plan", "run", "--plan", plan_json, "--lease-handle", handle, *same_url_other_cred, "--json"],
            ["plan", "run", "--plan", plan_json, "--lease", handle, *same_url_other_cred, "--json"],
            ["plan", "commands", "--file", str(cmd_file), "--lease", handle, *same_url_other_cred, "--json"],
        ]
        for argv in other_cred_cmds:
            rc_c2, out_c2, err_c2 = _run_cli(argv, env_overrides=self.env)
            self.assertEqual(rc_c2, EXIT_USAGE, f"{argv} unexpectedly returned {rc_c2}: {out_c2} {err_c2}")
            self.assertEqual(json.loads(out_c2)["error"]["code"], "lease_bridge_mismatch")
            self.assertNotIn(LEASE_TOKEN, out_c2)
            self.assertNotIn(LEASE_TOKEN, err_c2)
        self.assertEqual(
            len(self.state.requests),
            req_before_cred,
            "Same-URL credential mismatch must reject lease handle before any HTTP dispatch",
        )

        # Reserved generated handle format (`lease-<16 hex>`, case-insensitive) MUST return lease_handle_not_found on miss via `--lease` too
        missing_handle = "lease-0123456789abcdef"
        missing_upper = "LEASE-0123456789ABCDEF"
        req_before_miss = len(self.state.requests)
        miss_cmds = [
            ["call", "state.full", "--lease", missing_handle, *self._target_flags(), "--json"],
            ["call", "state.full", "--lease", missing_upper, *self._target_flags(), "--json"],
            ["call", "state.full", "--lease-handle", missing_handle, *self._target_flags(), "--json"],
            ["plan", "run", "--plan", plan_json, "--lease", missing_handle, *self._target_flags(), "--json"],
            ["plan", "commands", "--file", str(cmd_file), "--lease", missing_handle, *self._target_flags(), "--json"],
        ]
        for argv in miss_cmds:
            rc_m, out_m, err_m = _run_cli(argv, env_overrides=self.env)
            self.assertEqual(rc_m, EXIT_USAGE, f"{argv} unexpectedly returned {rc_m}: {out_m} {err_m}")
            self.assertEqual(json.loads(out_m)["error"]["code"], "lease_handle_not_found")
        self.assertEqual(
            len(self.state.requests),
            req_before_miss,
            "Missing reserved lease handle must reject before any HTTP dispatch",
        )

        # Renew via handle on issuing server A
        rc_r, out_r, err_r = _run_cli(
            ["auth", "lease", "renew", "--lease-handle", handle, *self._target_flags(), "--json"],
            env_overrides=self.env,
        )
        self.assertEqual(rc_r, EXIT_OK, err_r)
        self.assertNotIn(LEASE_TOKEN, out_r)
        self.assertNotIn(LEASE_TOKEN, err_r)

        # Release via handle -> succeeds and removes stored private lease file
        rc_rel, out_rel, err_rel = _run_cli(
            ["auth", "lease", "release", "--lease-handle", handle, *self._target_flags(), "--json"],
            env_overrides=self.env,
        )
        self.assertEqual(rc_rel, EXIT_OK, err_rel)
        self.assertNotIn(LEASE_TOKEN, out_rel)
        self.assertNotIn(LEASE_TOKEN, err_rel)

        # Re-using released handle fails cleanly
        rc_again, out_again, _ = _run_cli(
            ["auth", "lease", "renew", "--lease-handle", handle, *self._target_flags(), "--json"],
            env_overrides=self.env,
        )
        self.assertEqual(rc_again, EXIT_USAGE)
        self.assertEqual(json.loads(out_again)["error"]["code"], "lease_handle_not_found")

    def test_readme_auth_config_command_enables_bridge_on_fresh_instance(self) -> None:
        inst_dir = self.prism_root / "instances" / "FreshPack"
        (inst_dir / ".minecraft").mkdir(parents=True, exist_ok=True)
        (self.prism_root / "prismlauncher.cfg").write_text("[General]\nInstanceDir=instances\n", encoding="utf-8")
        (inst_dir / "instance.cfg").write_text("[General]\nname=FreshPack\n", encoding="utf-8")
        (inst_dir / "mmc-pack.json").write_text(
            json.dumps({"components": [{"uid": "net.minecraft", "version": "1.18.2"}]}),
            encoding="utf-8",
        )
        from unittest import mock
        from cma_cli import instance as instance_mod

        with mock.patch.object(instance_mod, "list_candidate_processes", return_value=[]):
            rc, out, err = _run_cli(
                [
                    "auth",
                    "config",
                    "--instance",
                    "FreshPack",
                    "--enable",
                    "--port",
                    "47653",
                    "--auto-arm",
                    "true",
                    "--suppress-mouse-grab",
                    "true",
                    "--json",
                ],
                env_overrides=self.env,
            )
        self.assertEqual(rc, EXIT_OK, out + err)
        settings = json.loads(out)["data"]["settings"]
        self.assertTrue(settings["enabled"])
        self.assertEqual(settings["port"], 47653)
        self.assertTrue(settings["autoArmOnStart"])
        self.assertTrue(settings["suppressMouseGrab"])

        # lease claim 409, 423, 503
        for http_code, err_code in ((409, "control_conflict"), (423, "bridge_disarmed"), (503, "control_unsupported")):
            with self.subTest(claim_code=http_code):
                self.state.control_claim_code = http_code
                with self.assertRaises(BridgeError) as cm:
                    self.client.control_claim()
                self.assertEqual(cm.exception.status_code, http_code)
                self.assertEqual(cm.exception.error_code, err_code)
        self.state.control_claim_code = 200

        # renew & release 503
        self.state.control_renew_code = 503
        with self.assertRaises(BridgeError) as cm_r503:
            self.client.control_renew(LEASE_TOKEN)
        self.assertEqual(cm_r503.exception.status_code, 503)
        self.assertEqual(cm_r503.exception.error_code, "control_unsupported")
        self.state.control_renew_code = 200

        self.state.control_release_code = 503
        with self.assertRaises(BridgeError) as cm_rel503:
            self.client.control_release(LEASE_TOKEN)
        self.assertEqual(cm_rel503.exception.status_code, 503)
        self.assertEqual(cm_rel503.exception.error_code, "control_unsupported")
        self.state.control_release_code = 200

        # reset via CLI: blocked without --confirm, succeeds with --confirm
        rc_no, out_no, _ = _run_cli(["reset", *self._target_flags(), "--json"], env_overrides=self.env)
        self.assertEqual(rc_no, EXIT_USAGE)
        self.assertEqual(json.loads(out_no)["error"]["code"], "confirm_required")

        rc_yes, out_yes, _ = _run_cli(["reset", "--confirm", *self._target_flags(), "--json"], env_overrides=self.env)
        self.assertEqual(rc_yes, EXIT_OK)
        self.assertTrue(json.loads(out_yes)["data"]["resetScheduled"])

    def test_bearer_and_lease_tokens_redacted_in_errors_and_cli_output(self) -> None:
        self.state.echo_secret_on_path["/v1/auth/arm"] = 500
        with self.assertRaises(BridgeError) as cm:
            self.client.arm()
        self.assertNotIn(VALID_TOKEN, str(cm.exception))
        self.assertNotIn(VALID_TOKEN, json.dumps(cm.exception.details))
        self.assertNotIn(LEASE_TOKEN, json.dumps(cm.exception.details))
        self.assertIn("<redacted>", str(cm.exception))

        # CLI JSON error output never leaks token
        rc_j, out_j, err_j = _run_cli(["auth", "arm", *self._target_flags(), "--json"], env_overrides=self.env)
        self.assertEqual(rc_j, EXIT_BRIDGE)
        self.assertNotIn(VALID_TOKEN, out_j)
        self.assertNotIn(VALID_TOKEN, err_j)
        self.assertNotIn(LEASE_TOKEN, out_j)

        # CLI text error output never leaks token
        rc_t, out_t, err_t = _run_cli(["auth", "arm", *self._target_flags()], env_overrides=self.env)
        self.assertEqual(rc_t, EXIT_BRIDGE)
        self.assertNotIn(VALID_TOKEN, out_t)
        self.assertNotIn(VALID_TOKEN, err_t)

        # Also verify renew error redacts both bearer and lease token
        self.state.echo_secret_on_path["/v1/control/renew"] = 409
        with self.assertRaises(BridgeError) as cm_ren:
            self.client.control_renew(LEASE_TOKEN)
        self.assertNotIn(VALID_TOKEN, str(cm_ren.exception))
        self.assertNotIn(LEASE_TOKEN, str(cm_ren.exception))
        self.assertNotIn(LEASE_TOKEN, json.dumps(cm_ren.exception.details))

    def test_call_action_and_cli_params_file_and_bom_stdin(self) -> None:
        # Direct BridgeClient.call_action
        res = self.client.call_action("state.full", {"compact": True})
        self.assertEqual(res["status"], "SUCCEEDED")
        self.assertEqual(res["data"]["echo"], {"compact": True})

        # CLI --params inline JSON
        rc1, out1, err1 = _run_cli(
            ["call", "state.full", "--params", '{"inline": 1}', *self._target_flags(), "--json"],
            env_overrides=self.env,
        )
        self.assertEqual(rc1, EXIT_OK, err1)
        self.assertEqual(json.loads(out1)["data"]["data"]["echo"], {"inline": 1})

        # CLI --params-file (UTF-8 with BOM)
        params_file = self.tmp_path / "params.json"
        params_file.write_bytes(b"\xef\xbb\xbf" + json.dumps({"fromFile": "ok"}).encode("utf-8"))
        rc2, out2, err2 = _run_cli(
            ["call", "state.full", "--params-file", str(params_file), *self._target_flags(), "--json"],
            env_overrides=self.env,
        )
        self.assertEqual(rc2, EXIT_OK, err2)
        self.assertEqual(json.loads(out2)["data"]["data"]["echo"], {"fromFile": "ok"})

        # CLI --params - via stdin with UTF-8 BOM \ufeff
        rc3, out3, err3 = _run_cli(
            ["call", "state.full", "--params", "-", *self._target_flags(), "--json"],
            env_overrides=self.env,
            stdin_text='\ufeff{"fromStdin": true, "depth": 3}',
        )
        self.assertEqual(rc3, EXIT_OK, err3)
        self.assertEqual(json.loads(out3)["data"]["data"]["echo"], {"fromStdin": True, "depth": 3})

        # CLI failed action returns EXIT_BRIDGE (3)
        self.state.action_terminal_status = "FAILED"
        rc4, out4, _ = _run_cli(
            ["call", "state.full", *self._target_flags(), "--json"],
            env_overrides=self.env,
        )
        self.assertEqual(rc4, EXIT_BRIDGE)
        self.assertFalse(json.loads(out4)["ok"])
        self.assertEqual(json.loads(out4)["error"]["code"], "action_failed")

    def test_plan_run_commands_retry_status_wait_cancel_and_list(self) -> None:
        # 1. plan run --no-wait and plan wait
        plan_file = self.tmp_path / "plan.json"
        plan_file.write_text(
            json.dumps(
                {
                    "schemaVersion": 1,
                    "name": "smoke-plan",
                    "steps": [{"id": "s1", "action": "command", "arguments": {"command": "/say hi"}}],
                }
            ),
            encoding="utf-8",
        )
        rc_nw, out_nw, err_nw = _run_cli(
            ["plan", "run", "--file", str(plan_file), "--no-wait", *self._target_flags(), "--json"],
            env_overrides=self.env,
        )
        self.assertEqual(rc_nw, EXIT_OK, err_nw)
        plan_id_1 = json.loads(out_nw)["data"]["planId"]
        uuid.UUID(plan_id_1)

        # plan status --events
        rc_st, out_st, err_st = _run_cli(
            ["plan", "status", plan_id_1, "--events", *self._target_flags(), "--json"],
            env_overrides=self.env,
        )
        self.assertEqual(rc_st, EXIT_OK, err_st)
        st_data = json.loads(out_st)["data"]
        self.assertEqual(st_data["plan"]["planId"], plan_id_1)
        self.assertEqual(len(st_data["events"]["events"]), 1)

        # plan wait --events
        rc_w, out_w, err_w = _run_cli(
            ["plan", "wait", plan_id_1, "--events", *self._target_flags(), "--json"],
            env_overrides=self.env,
        )
        self.assertEqual(rc_w, EXIT_OK, err_w)
        w_data = json.loads(out_w)["data"]
        self.assertEqual(w_data["plan"]["status"], "SUCCEEDED")
        self.assertEqual(w_data["events"]["latestSequence"], 1)

        # 2. plan run (synchronous wait)
        rc_run, out_run, err_run = _run_cli(
            ["plan", "run", "--file", str(plan_file), *self._target_flags(), "--json"],
            env_overrides=self.env,
        )
        self.assertEqual(rc_run, EXIT_OK, err_run)
        self.assertEqual(json.loads(out_run)["data"]["plan"]["status"], "SUCCEEDED")

        # 3. plan commands with chunking + HTTP 429 Retry-After retry
        cmds_file = self.tmp_path / "cmds.txt"
        cmds_file.write_text(
            "\n".join(
                [
                    "# Leading comment",
                    "",
                    "/say one",
                    "/say two",
                    "# Middle comment",
                    "/say three",
                    "/say four",
                    "/say five",
                ]
            )
            + "\n",
            encoding="utf-8",
        )
        self.state.plan_429_remaining = 1
        self.state.plan_429_retry_after = "0.2"
        self.state.plan_polls_before_done = 0

        rc_cmd, out_cmd, err_cmd = _run_cli(
            ["plan", "commands", "--file", str(cmds_file), "--chunk", "2", *self._target_flags(), "--json"],
            env_overrides=self.env,
        )
        self.assertEqual(rc_cmd, EXIT_OK, err_cmd)
        cmd_data = json.loads(out_cmd)["data"]
        self.assertEqual(cmd_data["totalCommands"], 5)
        self.assertEqual(cmd_data["chunkCount"], 3)
        self.assertEqual([c["steps"] for c in cmd_data["chunks"]], [2, 2, 1])
        self.assertEqual(cmd_data["ok"], 5)
        self.assertEqual(cmd_data["failed"], 0)
        self.assertEqual(self.state.plan_429_remaining, 0)

        # 4. plan cancel
        self.state.plan_polls_before_done = 5
        rc_csub, out_csub, _ = _run_cli(
            ["plan", "run", "--file", str(plan_file), "--no-wait", *self._target_flags(), "--json"],
            env_overrides=self.env,
        )
        self.assertEqual(rc_csub, EXIT_OK)
        cancel_pid = json.loads(out_csub)["data"]["planId"]

        rc_can, out_can, err_can = _run_cli(
            ["plan", "cancel", cancel_pid, *self._target_flags(), "--json"],
            env_overrides=self.env,
        )
        self.assertEqual(rc_can, EXIT_OK, err_can)
        self.assertTrue(json.loads(out_can)["data"]["cancellationAccepted"])

        # 5. plan list
        rc_lst, out_lst, err_lst = _run_cli(
            ["plan", "list", "--limit", "20", *self._target_flags(), "--json"],
            env_overrides=self.env,
        )
        self.assertEqual(rc_lst, EXIT_OK, err_lst)
        listed_ids = {p["planId"] for p in json.loads(out_lst)["data"]["plans"]}
        self.assertIn(plan_id_1, listed_ids)
        self.assertIn(cancel_pid, listed_ids)

    def test_max_event_wait_millis_zero_clamping(self) -> None:
        self.state.max_event_wait_millis = 0
        self.state.action_polls_before_done = 0
        self.state.plan_polls_before_done = 0

        # Trigger status cache and verify waitMillis is clamped to 0 across endpoints
        self.client.events(after=0, limit=16, wait_millis=10000)
        sub = self.client.submit_action("state.full", {})
        self.client.get_request(sub["requestId"], wait_millis=15000)
        psub = self.client.submit_plan({"schemaVersion": 1, "name": "p", "steps": []})
        self.client.get_plan(psub["planId"], wait_millis=15000)
        self.client.plan_events(psub["planId"], wait_millis=15000)

        wait_queries = [
            (r["path"], r["query"].get("waitMillis"))
            for r in self.state.requests
            if "waitMillis" in r["query"]
        ]
        self.assertGreaterEqual(len(wait_queries), 4)
        for path, values in wait_queries:
            self.assertEqual(values, ["0"], f"Expected waitMillis=0 on {path}, got {values}")

    def test_download_artifact_uppercase_hex64_and_sha256_verification(self) -> None:
        payload = b"mock-artifact-binary-payload-1234567890"
        actual_sha = hashlib.sha256(payload).hexdigest().lower()
        upper_id = actual_sha.upper()
        lower_id = actual_sha.lower()

        self.state.artifacts[upper_id] = {
            "bytes": payload,
            "shaHeader": actual_sha,
            "contentType": "application/octet-stream",
            "category": "screenshots",
        }

        dest = self.tmp_path / "downloaded.bin"
        meta = self.client.download_artifact(lower_id, dest)
        self.assertTrue(meta["verified"])
        self.assertEqual(meta["artifactId"], upper_id)
        self.assertEqual(meta["sha256"], actual_sha)
        self.assertEqual(dest.read_bytes(), payload)

        # Verify request path used UPPERCASE hex64
        art_reqs = [r["path"] for r in self.state.requests if r["path"].startswith("/v1/artifacts/")]
        self.assertEqual(art_reqs[-1], f"/v1/artifacts/{upper_id}")

        # Reject non-hex64 artifact_id
        with self.assertRaises(UsageError):
            self.client.download_artifact("not-a-sha256", self.tmp_path / "bad.bin")

        # Reject SHA-256 mismatch and do not write corrupted file
        bad_id = ("ab" * 32).upper()
        self.state.artifacts[bad_id] = {
            "bytes": b"tampered-bytes",
            "shaHeader": "00" * 32,
            "contentType": "application/octet-stream",
        }
        bad_dest = self.tmp_path / "corrupt.bin"
        with self.assertRaises(BridgeError) as cm:
            self.client.download_artifact(bad_id.lower(), bad_dest)
        self.assertEqual(cm.exception.error_code, "sha256_mismatch")
        self.assertFalse(bad_dest.exists())

    def test_request_raw_closes_http_error_on_failure_and_429_retry_without_resource_warning(self) -> None:
        class _SpyHTTPError(urllib.error.HTTPError):
            def __init__(self, code: int, body: bytes, hdrs: dict[str, str] | None = None) -> None:
                from email.message import Message

                msg = Message()
                for k, v in (hdrs or {}).items():
                    msg[k] = v
                super().__init__("http://127.0.0.1/v1/test", code, "err", msg, io.BytesIO(body))
                self.close_calls = 0

            def close(self) -> None:
                self.close_calls += 1
                super().close()

        # 1. HTTP 500 closes HTTPError cleanly before raising BridgeError.
        err_500 = _SpyHTTPError(500, b'{"error":"boom","message":"internal error"}')
        with mock.patch.object(self.client._opener, "open", side_effect=err_500):
            with self.assertRaises(BridgeError) as cm500:
                self.client._request_raw("GET", "/v1/status", retry_429=False)
        self.assertEqual(cm500.exception.status_code, 500)
        self.assertGreaterEqual(err_500.close_calls, 1)

        # 2. HTTP 429 retry closes the first HTTPError before sleeping/retrying.
        err_429 = _SpyHTTPError(429, b'{"error":"rate_limited"}', {"Retry-After": "0"})

        class _OkResp:
            headers: dict[str, str] = {}

            def __init__(self) -> None:
                self._buf = io.BytesIO(b'{"ok":true}')

            def getcode(self) -> int:
                return 200

            def read(self, size: int = -1) -> bytes:
                return self._buf.read(size)

            def __enter__(self) -> "_OkResp":
                return self

            def __exit__(self, *_args: object) -> None:
                return None

        calls = {"n": 0}

        def _retry_open(*_args: object, **_kwargs: object) -> Any:
            calls["n"] += 1
            if calls["n"] == 1:
                raise err_429
            return _OkResp()

        with (
            mock.patch.object(self.client._opener, "open", side_effect=_retry_open),
            mock.patch("cma_cli.bridge.time.sleep") as mock_sleep,
        ):
            status, _headers, body = self.client._request_raw("GET", "/v1/status", retry_429=True, max_429_wait=5.0)
        self.assertEqual(status, 200)
        self.assertEqual(body, b'{"ok":true}')
        self.assertGreaterEqual(err_429.close_calls, 1)
        mock_sleep.assert_called_once()

        # 3. Live loopback HTTP 500 emits zero ResourceWarning on GC.
        self.state.arm_status = 500
        with warnings.catch_warnings():
            warnings.simplefilter("error", ResourceWarning)
            with self.assertRaises(BridgeError) as cm_live:
                self.client.arm()
            self.assertEqual(cm_live.exception.status_code, 500)
            gc.collect()


class TestOfflineActionsCatalog(unittest.TestCase):
    def setUp(self) -> None:
        self._tmp = tempfile.TemporaryDirectory(prefix="cma_actions_test_")
        self.tmp_path = Path(self._tmp.name)
        self.env = {
            "CMA_CLI_CONFIG": str(self.tmp_path / "config.json"),
            "CMA_PRISM_ROOT": str(self.tmp_path / "prism"),
            "CMA_SHADOW_ROOT": str(self.tmp_path / "shadow"),
            "CMA_REPO_ROOT": str(REPO_ROOT),
        }

    def tearDown(self) -> None:
        self._tmp.cleanup()

    def test_actions_list_schema_and_search_across_all_11_manifest_editions(self) -> None:
        manifest = json.loads((REPO_ROOT / "protocol" / "manifest.json").read_text(encoding="utf-8"))
        editions = manifest["editions"]
        self.assertEqual(len(editions), 11)

        counts_by_edition: dict[str, int] = {}
        for edition_key, entry in editions.items():
            golden = json.loads((REPO_ROOT / "protocol" / entry["file"]).read_text(encoding="utf-8"))
            expected_count = len(golden["schemas"])

            with self.subTest(edition=edition_key, op="list"):
                rc, out, err = _run_cli(
                    ["actions", "list", "--offline", "--edition", edition_key, "--json"],
                    env_overrides=self.env,
                )
                self.assertEqual(rc, EXIT_OK, err)
                data = json.loads(out)["data"]
                self.assertEqual(data["source"], "offline")
                self.assertEqual(data["edition"], edition_key)
                self.assertEqual(data["count"], expected_count)
                self.assertEqual(data["count"], entry["actionCount"])
                counts_by_edition[edition_key] = data["count"]

            with self.subTest(edition=edition_key, op="schema"):
                rc, out, err = _run_cli(
                    ["actions", "schema", "teleport.safe", "--offline", "--edition", edition_key, "--json"],
                    env_overrides=self.env,
                )
                self.assertEqual(rc, EXIT_OK, err)
                data = json.loads(out)["data"]
                self.assertEqual(data["source"], "offline")
                self.assertEqual(data["edition"], edition_key)
                self.assertEqual(data["schema"]["name"], "teleport.safe")

            with self.subTest(edition=edition_key, op="search"):
                rc, out, err = _run_cli(
                    ["actions", "search", "vault", "--offline", "--edition", edition_key, "--json"],
                    env_overrides=self.env,
                )
                self.assertEqual(rc, EXIT_OK, err)
                data = json.loads(out)["data"]
                self.assertEqual(data["source"], "offline")
                self.assertEqual(data["edition"], edition_key)
                if edition_key == "root-1.18.2":
                    self.assertGreater(data["count"], 0)
                    self.assertTrue(any(m["name"].startswith("vault.") for m in data["matches"]))
                else:
                    self.assertEqual(data["count"], 0)

        self.assertEqual(counts_by_edition["root-1.18.2"], 193)
        self.assertGreaterEqual(counts_by_edition["26.1"], 111)
        self.assertEqual(counts_by_edition["26.1"], counts_by_edition["1.20.1"] + 1)

    def test_offline_edition_gating_and_unsupported_action_errors(self) -> None:
        # 1. Default offline list emits explicit default header & [root-1.18.2 only] tag in text mode.
        rc_txt, out_txt, err_txt = _run_cli(
            ["actions", "list", "--offline"],
            env_overrides=self.env,
        )
        self.assertEqual(rc_txt, EXIT_OK, err_txt)
        self.assertIn("root-1.18.2 (default", out_txt)
        self.assertIn("[root-1.18.2 only]", out_txt)

        # 2. Offline list JSON exposes availableEditions, supportedEditions, editionRestricted.
        rc_j, out_j, err_j = _run_cli(
            ["actions", "list", "--offline", "--json"],
            env_overrides=self.env,
        )
        self.assertEqual(rc_j, EXIT_OK, err_j)
        data = json.loads(out_j)["data"]
        self.assertIn("availableEditions", data)
        self.assertEqual(len(data["availableEditions"]), 11)
        by_name = {row["name"]: row for row in data["actions"]}
        self.assertEqual(by_name["vault.status"]["supportedEditions"], ["root-1.18.2"])
        self.assertTrue(by_name["vault.status"]["editionRestricted"])
        self.assertFalse(by_name["benchmark.run"]["editionRestricted"])
        self.assertEqual(len(by_name["benchmark.run"]["supportedEditions"]), 11)
        self.assertFalse(by_name["teleport.safe"]["editionRestricted"])
        self.assertEqual(len(by_name["teleport.safe"]["supportedEditions"]), 11)

        # 3. Offline search JSON exposes availableEditions & per-match edition metadata.
        rc_s, out_s, err_s = _run_cli(
            ["actions", "search", "vault", "--offline", "--json"],
            env_overrides=self.env,
        )
        self.assertEqual(rc_s, EXIT_OK, err_s)
        s_data = json.loads(out_s)["data"]
        self.assertEqual(len(s_data["availableEditions"]), 11)
        v_matches = {m["name"]: m for m in s_data["matches"]}
        self.assertIn("vault.status", v_matches)
        self.assertTrue(v_matches["vault.status"]["editionRestricted"])
        self.assertEqual(v_matches["vault.status"]["supportedEditions"], ["root-1.18.2"])

        # 4. Offline schema text shows `editions: ... (not in: ...)`.
        rc_sc, out_sc, err_sc = _run_cli(
            ["actions", "schema", "vault.status", "--offline", "--edition", "root-1.18.2"],
            env_overrides=self.env,
        )
        self.assertEqual(rc_sc, EXIT_OK, err_sc)
        self.assertIn("editions: root-1.18.2 (not in:", out_sc)
        self.assertIn("26.1", out_sc)

        # 5. Offline schema for root-only action on 26.1 raises structured `unsupported_action`.
        rc_u, out_u, err_u = _run_cli(
            ["actions", "schema", "vault.status", "--offline", "--edition", "26.1", "--json"],
            env_overrides=self.env,
        )
        self.assertEqual(rc_u, 2)
        err_payload = json.loads(out_u if out_u.strip() else err_u)
        self.assertEqual(err_payload["error"]["code"], "unsupported_action")
        self.assertIn("offline catalogs list it in:", err_payload["error"]["message"])
        self.assertNotIn("(supported in:", err_payload["error"]["message"])
        self.assertIn("root-1.18.2", err_payload["error"]["message"])

        # 6. Completely unknown action still returns `unknown_action`.
        rc_unk, out_unk, err_unk = _run_cli(
            ["actions", "schema", "totally.fake.action", "--offline", "--edition", "26.1", "--json"],
            env_overrides=self.env,
        )
        self.assertEqual(rc_unk, 2)
        unk_payload = json.loads(out_unk if out_unk.strip() else err_unk)
        self.assertEqual(unk_payload["error"]["code"], "unknown_action")

    def test_bridge_build_http_error_maps_unsupported_action_and_enriches_editions(self) -> None:
        conn = BridgeConnection(base_url="http://127.0.0.1:47653", token="A" * 43)
        client = BridgeClient(conn)

        # Structured errorCode from new JARs.
        body_struct = json.dumps(
            {
                "error": "Bad Request",
                "message": "Action 'vault.status' is not supported by edition '26.1'",
                "errorCode": "unsupported_action",
                "action": "vault.status",
                "edition": "26.1",
            }
        ).encode("utf-8")
        err_struct = client._build_http_error("POST", "/v1/actions", 400, body_struct)
        self.assertEqual(err_struct.error_code, "unsupported_action")
        self.assertIn("offline catalogs list it in:", str(err_struct))
        self.assertNotIn("(supported in:", str(err_struct))
        self.assertIn("root-1.18.2", str(err_struct))
        self.assertEqual(err_struct.details["supportedEditions"], ["root-1.18.2"])

        # Legacy HTTP 400 "Unknown action: vault.status"
        body_legacy_400 = json.dumps({"message": "Unknown action: vault.status"}).encode("utf-8")
        err_400 = client._build_http_error("POST", "/v1/actions", 400, body_legacy_400)
        self.assertEqual(err_400.error_code, "unsupported_action")
        self.assertIn("offline catalogs list it in:", str(err_400))
        self.assertNotIn("(supported in:", str(err_400))
        self.assertIn("root-1.18.2", str(err_400))
        self.assertEqual(err_400.details["supportedEditions"], ["root-1.18.2"])

        # Legacy HTTP 404 on /v1/actions/{name} with "Unknown action schema"
        body_legacy_404 = json.dumps({"message": "Unknown action schema"}).encode("utf-8")
        err_404_path = client._build_http_error("GET", "/v1/actions/vault.status", 404, body_legacy_404)
        self.assertEqual(err_404_path.error_code, "unsupported_action")
        self.assertIn("offline catalogs list it in:", str(err_404_path))
        self.assertNotIn("(supported in:", str(err_404_path))
        self.assertIn("root-1.18.2", str(err_404_path))
        self.assertEqual(err_404_path.details["supportedEditions"], ["root-1.18.2"])

        # Legacy HTTP 404 on /v1/actions/schema?name=vault.status with "Unknown action schema"
        err_404_qs = client._build_http_error("GET", "/v1/actions/schema?name=vault.status", 404, body_legacy_404)
        self.assertEqual(err_404_qs.error_code, "unsupported_action")
        self.assertEqual(err_404_qs.details["supportedEditions"], ["root-1.18.2"])


if __name__ == "__main__":
    unittest.main()
