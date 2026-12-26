"""Comprehensive tests for the zero-dependency Tier-1 CMA MCP stdio server (`cma mcp` / `cma_cli.mcp_server`)."""

from __future__ import annotations

import base64
import contextlib
import errno
import hashlib
import http.server
import io
import json
import os
import shutil
import stat
import subprocess
import sys
import tempfile
import threading
import time
import unittest
import urllib.parse
import uuid
from pathlib import Path
from typing import Any
from unittest import mock

try:
    import tomllib  # Python 3.11+
except ImportError:  # pragma: no cover
    tomllib = None  # type: ignore[assignment]

REPO_ROOT = Path(__file__).resolve().parents[2]
if str(REPO_ROOT) not in sys.path:
    sys.path.insert(0, str(REPO_ROOT))

from cma_cli import actions as actions_mod  # noqa: E402
from cma_cli import bridge as bridge_mod  # noqa: E402
from cma_cli import cli  # noqa: E402
from cma_cli import config as config_mod  # noqa: E402
from cma_cli import guides as guides_mod  # noqa: E402
from cma_cli import instance as instance_mod  # noqa: E402
from cma_cli import mcp_server as mcp_mod  # noqa: E402
from cma_cli import redact as redact_mod  # noqa: E402
from cma_cli import session as session_mod  # noqa: E402
from cma_cli.config import resolve_instance_runtime_root, resolve_paths  # noqa: E402
from cma_cli.contract import EXIT_OK, BridgeError, SafetyError, UsageError  # noqa: E402
from cma_cli.mcp_server import CmaMcpServer, build_mcp_client_config  # noqa: E402

VALID_TOKEN = "McpBridgeT0k3n_AbCdEfGhIjKlMnOpQrStUvWxYz01"  # exact 43-char base64url token
LEASE_TOKEN = "McpLeaseToken_SecretValue_0123456789ABCDEF"
SAMPLE_JPEG = b"\xff\xd8\xff\xe0" + b"\x00\x10JFIF\x00\x01\x01\x00\x00\x01\x00\x01\x00\x00" + (b"\xaa" * 2048) + b"\xff\xd9"
SAMPLE_PNG = b"\x89PNG\r\n\x1a\n" + (b"\x55" * 128)
SAMPLE_JSON_ART = json.dumps({"ok": True, "note": "diagnostic snapshot"}).encode("utf-8")
SAMPLE_UNVERIFIED_BYTES = b"\x89PNG\r\n\x1a\n" + (b"\x77" * 96)

PNG_ART_ID = hashlib.sha256(SAMPLE_PNG).hexdigest().upper()
JSON_ART_ID = hashlib.sha256(SAMPLE_JSON_ART).hexdigest().upper()
# Real Java bridge artifact IDs are SHA-256(category + relativePath), NOT content SHA-256, and omit X-CMA-Artifact-SHA256.
PROD_SHAPE_ART_ID = hashlib.sha256(b"screenshot:hover-001.png").hexdigest().upper()

VALID_INIT_PARAMS = {
    "protocolVersion": "2025-03-26",
    "capabilities": {},
    "clientInfo": {"name": "cma-test-client", "version": "1.0.0"},
}


def _sha256(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


class _MockMcpBridgeState:
    def __init__(self, token: str) -> None:
        self.lock = threading.Lock()
        self.token = token
        self.armed = True
        self.arm_status = 200
        self.requests: list[dict[str, Any]] = []
        self.action_store: dict[str, dict[str, Any]] = {}
        self.plan_store: dict[str, dict[str, Any]] = {}
        self.latest_obs_frame_id: Any = "frame-42"
        self.latest_img_frame_id: Any = "frame-42"
        self.latest_obs_image_sha: str | None = None
        self.latest_obs_extra: dict[str, Any] = {}
        self.latest_image = SAMPLE_JPEG
        self.latest_image_sha = _sha256(SAMPLE_JPEG)
        self.echo_secret_on_action: str | None = None
        self.action_status_by_name: dict[str, str] = {}
        self.plan_terminal_status = "SUCCEEDED"
        self.plan_fail_step = False
        self.stall_plan_event: threading.Event | None = None
        self.chunked_artifact_delay: float = 0.0
        self.artifacts: dict[str, dict[str, Any]] = {
            PNG_ART_ID: {
                "id": PNG_ART_ID,
                "category": "screenshot",
                "contentType": "image/png",
                "bytes": SAMPLE_PNG,
                "sha256": _sha256(SAMPLE_PNG),
                "sendShaHeader": True,
            },
            JSON_ART_ID: {
                "id": JSON_ART_ID,
                "category": "diagnostics",
                "contentType": "application/json",
                "bytes": SAMPLE_JSON_ART,
                "sha256": _sha256(SAMPLE_JSON_ART),
                "sendShaHeader": True,
            },
            PROD_SHAPE_ART_ID: {
                "id": PROD_SHAPE_ART_ID,
                "category": "screenshot",
                "contentType": "image/png",
                "bytes": SAMPLE_UNVERIFIED_BYTES,
                "sha256": _sha256(SAMPLE_UNVERIFIED_BYTES),
                "sendShaHeader": False,  # matches LoopbackHttpTransport.java:782
            },
        }


class _MockMcpBridgeHandler(http.server.BaseHTTPRequestHandler):
    state: _MockMcpBridgeState

    def log_message(self, format: str, *args: object) -> None:  # noqa: A002
        return

    def _send_json(self, code: int, payload: Any) -> None:
        body = json.dumps(payload).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def _send_bytes(self, code: int, data: bytes, headers: dict[str, str]) -> None:
        self.send_response(code)
        self.send_header("Content-Length", str(len(data)))
        for k, v in headers.items():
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
        json_body: Any = json.loads(raw_body.decode("utf-8")) if raw_body else None

        stall_ev: threading.Event | None = None
        with st.lock:
            st.requests.append({"method": method, "path": path, "query": query, "body": json_body})
            if (self.headers.get("Authorization") or "") != f"Bearer {st.token}":
                self._send_json(401, {"error": "unauthorized", "message": "Invalid token"})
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
                        "maxEventWaitMillis": 25000,
                    },
                )
                return
            if method == "GET" and path == "/v1/actions":
                self._send_json(
                    200,
                    {
                        "protocolVersion": 1,
                        "actions": ["observe.capture", "client.state", "command", "gui.click"],
                        "readOnlyActions": ["observe.capture", "client.state"],
                        "schemas": [
                            {
                                "name": "observe.capture",
                                "category": "observation",
                                "readOnly": True,
                                "summary": "Capture framebuffer screenshot with unique-summary-phrase",
                            },
                            {
                                "name": "client.state",
                                "category": "client",
                                "readOnly": True,
                                "summary": "Read client state and PlayerSafety",
                            },
                            {"name": "command", "category": "command", "readOnly": False, "summary": "Run a slash command"},
                            {"name": "gui.click", "category": "screen", "readOnly": False, "summary": "Click a GUI widget"},
                        ],
                    },
                )
                return
            if method == "GET" and path.startswith("/v1/actions/"):
                name = urllib.parse.unquote(path[len("/v1/actions/") :])
                if name == "client.state":
                    self._send_json(200, {"protocolVersion": 1, "schema": {"name": "client.state", "readOnly": True}})
                    return
                self._send_json(404, {"error": "unknown_action", "message": f"Unknown action: {name}"})
                return
            if method == "POST" and path == "/v1/actions":
                action_name = str(json_body["action"])
                if st.echo_secret_on_action == action_name:
                    self._send_json(500, {"error": "boom", "message": f"Failed using Bearer {st.token}"})
                    return
                req_id = str(json_body["requestId"])
                st.action_store[req_id] = {
                    "action": action_name,
                    "arguments": json_body.get("arguments") or {},
                    "expectedScreenEpoch": json_body.get("expectedScreenEpoch"),
                }
                self._send_json(202, {"protocolVersion": 1, "requestId": req_id, "status": "QUEUED"})
                return
            if method == "GET" and path.startswith("/v1/requests/"):
                req_id = path[len("/v1/requests/") :]
                entry = st.action_store.get(req_id)
                if entry is None:
                    self._send_json(404, {"error": "not_found", "message": "not found"})
                    return
                term_status = st.action_status_by_name.get(entry["action"], "SUCCEEDED")
                self._send_json(
                    200,
                    {
                        "protocolVersion": 1,
                        "requestId": req_id,
                        "action": entry["action"],
                        "result": {
                            "status": term_status,
                            "message": "done" if term_status == "SUCCEEDED" else "synthetic failure",
                            "data": {"echo": entry["arguments"], "epoch": entry["expectedScreenEpoch"]},
                        },
                    },
                )
                return
            if method == "GET" and path == "/v1/events":
                self._send_json(
                    200,
                    {
                        "protocolVersion": 1,
                        "events": [{"sequence": 1, "type": "action.completed", "message": "ok"}],
                        "latestSequence": 1,
                    },
                )
                return
            if method == "GET" and path == "/v1/observations/latest":
                obs_body: dict[str, Any] = {
                    "protocolVersion": 1,
                    "screenEpoch": 7,
                    "playerSafety": {"alive": True, "overVoid": False, "onGround": True},
                }
                if st.latest_obs_frame_id is not None:
                    obs_body["frameId"] = st.latest_obs_frame_id
                if st.latest_obs_image_sha is not None:
                    obs_body["imageSha256"] = st.latest_obs_image_sha
                if st.latest_obs_extra:
                    obs_body.update(st.latest_obs_extra)
                self._send_json(200, obs_body)
                return
            if method == "GET" and path == "/v1/observations/latest/image":
                img_hdrs = {
                    "Content-Type": "image/jpeg",
                    "X-CMA-Image-SHA256": st.latest_image_sha,
                }
                if st.latest_img_frame_id is not None:
                    img_hdrs["X-CMA-Frame-Id"] = str(st.latest_img_frame_id)
                self._send_bytes(200, st.latest_image, img_hdrs)
                return
            if method == "GET" and path == "/v1/artifacts":
                items = [
                    {"id": a["id"], "category": a["category"], "contentType": a["contentType"], "sizeBytes": len(a["bytes"])}
                    for a in st.artifacts.values()
                ]
                self._send_json(200, {"protocolVersion": 1, "artifacts": items})
                return
            if method == "GET" and path.startswith("/v1/artifacts/"):
                art_id = path[len("/v1/artifacts/") :]
                art = st.artifacts.get(art_id)
                if art is None:
                    self._send_json(404, {"error": "not_found", "message": "missing artifact"})
                    return
                hdrs = {
                    "Content-Type": art["contentType"],
                    "X-CMA-Artifact-ID": art["id"],
                    "X-CMA-Artifact-Category": art["category"],
                }
                if art.get("sendShaHeader"):
                    hdrs["X-CMA-Artifact-SHA256"] = art["sha256"]
                self._send_bytes(200, art["bytes"], hdrs)
                return
            if method == "POST" and path == "/v1/plans":
                pid = str(json_body["planId"])
                plan_obj = json_body["plan"]
                steps = plan_obj.get("steps") or []
                evs: list[dict[str, Any]] = []
                for idx, step in enumerate(steps, start=1):
                    if st.plan_fail_step and idx == 1:
                        evs.append(
                            {
                                "sequence": idx,
                                "type": "step.failed",
                                "data": {"stepId": step.get("id", f"s{idx}"), "reason": "bad command"},
                            }
                        )
                    else:
                        evs.append({"sequence": idx, "type": "step.succeeded", "data": {"stepId": step.get("id", f"s{idx}")}})
                st.plan_store[pid] = {
                    "planId": pid,
                    "name": plan_obj.get("name", "mcp-plan"),
                    "status": "RUNNING" if st.stall_plan_event is not None else st.plan_terminal_status,
                    "steps": steps,
                    "events": evs,
                }
                self._send_json(202, {"protocolVersion": 1, "planId": pid, "status": "QUEUED"})
                return
            if method == "GET" and path == "/v1/plans":
                plans = [{"planId": p["planId"], "name": p["name"], "status": p["status"]} for p in st.plan_store.values()]
                self._send_json(200, {"protocolVersion": 1, "plans": plans})
                return
            if method == "POST" and path.startswith("/v1/plans/") and path.endswith("/cancel"):
                pid = path[len("/v1/plans/") : -len("/cancel")]
                entry = st.plan_store.get(pid)
                if entry is None:
                    self._send_json(404, {"error": "not_found", "message": "missing plan"})
                    return
                entry["status"] = "CANCELLED"
                if st.stall_plan_event is not None:
                    st.stall_plan_event.set()
                self._send_json(200, {"protocolVersion": 1, "planId": pid, "cancellationAccepted": True})
                return
            if method == "GET" and path.startswith("/v1/plans/") and path.endswith("/events"):
                pid = path[len("/v1/plans/") : -len("/events")]
                entry = st.plan_store.get(pid)
                if entry is None:
                    self._send_json(404, {"error": "not_found", "message": "missing plan"})
                    return
                latest = entry["events"][-1]["sequence"] if entry["events"] else 0
                self._send_json(200, {"protocolVersion": 1, "planId": pid, "events": entry["events"], "latestSequence": latest})
                return
            if method == "GET" and path.startswith("/v1/plans/"):
                pid = path[len("/v1/plans/") :]
                entry = st.plan_store.get(pid)
                if entry is None:
                    self._send_json(404, {"error": "not_found", "message": "missing plan"})
                    return
                if st.stall_plan_event is not None and entry["status"] == "RUNNING":
                    stall_ev = st.stall_plan_event
                else:
                    self._send_json(200, {"protocolVersion": 1, "plan": {"planId": pid, "name": entry["name"], "status": entry["status"]}})
                    return
            if method == "POST" and path == "/v1/auth/arm":
                if st.arm_status != 200:
                    self._send_json(st.arm_status, {"error": "multiplayer_blocked", "message": "Multiplayer disabled"})
                    return
                st.armed = True
                self._send_json(200, {"armed": True})
                return
            if method == "POST" and path == "/v1/auth/disarm":
                st.armed = False
                self._send_json(200, {"armed": False})
                return
            if method == "GET" and path == "/v1/control":
                self._send_json(200, {"protocolVersion": 1, "active": False})
                return
            if method == "POST" and path == "/v1/control/claim":
                self._send_json(
                    200,
                    {"protocolVersion": 1, "leaseToken": LEASE_TOKEN, "ownerId": json_body.get("ownerId"), "ttlMillis": 30000},
                )
                return
            if method == "POST" and path == "/v1/control/renew":
                self._send_json(200, {"protocolVersion": 1, "renewed": True, "ttlMillis": 30000})
                return
            if method == "POST" and path == "/v1/control/release":
                self._send_json(200, {"protocolVersion": 1, "released": True})
                return
            if method == "POST" and path == "/v1/reset":
                st.armed = False
                self._send_json(200, {"protocolVersion": 1, "resetScheduled": True})
                return
            if stall_ev is None:
                self._send_json(404, {"error": "not_found", "message": f"Unhandled {method} {path}"})
                return

        if stall_ev is not None:
            stall_ev.wait(timeout=0.15)
            with st.lock:
                pid = path[len("/v1/plans/") :]
                entry = st.plan_store[pid]
                self._send_json(200, {"protocolVersion": 1, "plan": {"planId": pid, "name": entry["name"], "status": entry["status"]}})

    def do_GET(self) -> None:  # noqa: N802
        self._handle("GET")

    def do_POST(self) -> None:  # noqa: N802
        self._handle("POST")


class TestMcpServerEndToEnd(unittest.TestCase):
    def setUp(self) -> None:
        self._tmp = tempfile.TemporaryDirectory(prefix="cma_mcp_test_")
        self.tmp_root = Path(self._tmp.name).resolve()
        self.prism_root = self.tmp_root / "prism"
        self.shadow_root = self.tmp_root / "shadow"
        self.runtime_root = self.tmp_root / "runtime"
        self.cfg_path = self.tmp_root / "cli-config.json"
        self.prism_root.mkdir(parents=True, exist_ok=True)
        self.shadow_root.mkdir(parents=True, exist_ok=True)
        self.runtime_root.mkdir(parents=True, exist_ok=True)

        self.state = _MockMcpBridgeState(VALID_TOKEN)

        class _BoundHandler(_MockMcpBridgeHandler):
            state = self.state

        self.httpd = http.server.ThreadingHTTPServer(("127.0.0.1", 0), _BoundHandler)
        self.port = int(self.httpd.server_address[1])
        self.thread = threading.Thread(target=self.httpd.serve_forever, kwargs={"poll_interval": 0.02}, daemon=True)
        self.thread.start()

        (self.prism_root / "prismlauncher.cfg").write_text("[General]\n", encoding="utf-8")
        self.instance_id = "CMA_Test_1182"

        # Isolate CMA_RUNTIME_ROOT BEFORE resolving any paths (L4).
        self.env_patch = mock.patch.dict(
            os.environ,
            {
                "CMA_REPO_ROOT": str(REPO_ROOT),
                "CMA_PRISM_ROOT": str(self.prism_root),
                "CMA_SHADOW_ROOT": str(self.shadow_root),
                "CMA_RUNTIME_ROOT": str(self.runtime_root),
                "CMA_CLI_CONFIG": str(self.cfg_path),
                "CMA_SESSION_CONTEXT": f"mcp-test-{uuid.uuid4().hex[:8]}",
            },
            clear=False,
        )
        self.env_patch.start()
        self._create_prism_instance(self.instance_id, "CMA Test 1.18.2", port=self.port, running=True)

    def _create_prism_instance(self, inst_id: str, display_name: str, *, port: int, running: bool) -> Path:
        inst_dir = self.prism_root / "instances" / inst_id
        mc_dir = inst_dir / ".minecraft"
        cfg_dir = mc_dir / "config" / "cma"
        cfg_dir.mkdir(parents=True, exist_ok=True)
        (inst_dir / "instance.cfg").write_text(f"name={display_name}\nInstanceType=OneSix\n", encoding="utf-8")
        (inst_dir / "mmc-pack.json").write_text(
            json.dumps(
                {
                    "components": [
                        {"uid": "net.minecraft", "version": "1.18.2"},
                        {"uid": "net.minecraftforge", "version": "40.2.0"},
                    ]
                }
            ),
            encoding="utf-8",
        )
        (cfg_dir / "cma-client.toml").write_text(f"[bridge]\nenabled = true\nport = {port}\n", encoding="utf-8")
        (cfg_dir / "bridge-token.txt").write_text(VALID_TOKEN + "\n", encoding="utf-8")
        if running:
            shadow_ws = resolve_paths(repo=REPO_ROOT, prism=self.prism_root, shadow=self.shadow_root).shadow_workspace
            rt_root = resolve_instance_runtime_root(mc_dir, shadow_workspace=shadow_ws)
            reg_path = rt_root / "runtime" / "bridge-instance.json"
            reg_path.parent.mkdir(parents=True, exist_ok=True)
            reg_path.write_text(
                json.dumps({"processId": os.getpid(), "processActive": True, "bridge": {"address": f"127.0.0.1:{port}"}}),
                encoding="utf-8",
            )
        return mc_dir

    def tearDown(self) -> None:
        self.env_patch.stop()
        self.httpd.shutdown()
        self.httpd.server_close()
        self.thread.join(timeout=3)
        self._tmp.cleanup()

    def _make_server(
        self,
        *,
        allow_lifecycle: bool = False,
        default_instance: str | None = "__DEFAULT__",
        max_image_bytes: int = 4 * 1024 * 1024,
        max_download_bytes: int = 32 * 1024 * 1024,
        max_frame_bytes: int = 2 * 1024 * 1024,
        export_root: Path | None = None,
        initialize: bool = True,
        protocol_version: str = "2025-03-26",
        shadow: Path | None = None,
    ) -> CmaMcpServer:
        inst = self.instance_id if default_instance == "__DEFAULT__" else default_instance
        srv = CmaMcpServer(
            repo=REPO_ROOT,
            prism=self.prism_root,
            shadow=shadow if shadow is not None else self.shadow_root,
            default_instance=inst,
            allow_lifecycle=allow_lifecycle,
            max_image_bytes=max_image_bytes,
            max_download_bytes=max_download_bytes,
            max_frame_bytes=max_frame_bytes,
            export_root=export_root,
        )
        if initialize:
            params = dict(VALID_INIT_PARAMS, protocolVersion=protocol_version)
            init_resp = srv.handle_message({"jsonrpc": "2.0", "id": 0, "method": "initialize", "params": params})
            assert init_resp is not None and "result" in init_resp, init_resp
            notif_resp = srv.handle_message({"jsonrpc": "2.0", "method": "notifications/initialized"})
            assert notif_resp is None, notif_resp
        return srv

    def _call_tool(self, srv: CmaMcpServer, name: str, arguments: dict[str, Any] | None = None) -> tuple[dict[str, Any], dict[str, Any]]:
        resp = srv.handle_message(
            {
                "jsonrpc": "2.0",
                "id": 1,
                "method": "tools/call",
                "params": {"name": name, "arguments": arguments or {}},
            }
        )
        assert resp is not None and "result" in resp, f"Unexpected JSON-RPC response: {resp}"
        res = resp["result"]
        text_payload = json.loads(res["content"][0]["text"])
        return res, text_payload

    # --- M1, M2, M3, M9: Protocol lifecycle, batches, Windows cp1252 literal UTF-8, bounded frames ---

    def test_stdio_subprocess_cp1252_literal_utf8_bad_utf8_and_batches(self) -> None:
        env = dict(os.environ)
        env["PYTHONUTF8"] = "0"
        env["PYTHONIOENCODING"] = "cp1252"
        env["CMA_REPO_ROOT"] = str(REPO_ROOT)
        env["CMA_PRISM_ROOT"] = str(self.prism_root)
        env["CMA_SHADOW_ROOT"] = str(self.shadow_root)
        env["CMA_RUNTIME_ROOT"] = str(self.runtime_root)
        env["CMA_CLI_CONFIG"] = str(self.cfg_path)

        # Literal UTF-8 bytes (NOT \uXXXX escapes!) for café ★⚔日本語 (M3).
        utf8_prompt_frame = (
            '{"jsonrpc":"2.0","id":7,"method":"prompts/get",'
            '"params":{"name":"cma_plan_batch","arguments":{"goal":"café ★⚔日本語"}}}\n'
        ).encode("utf-8")

        frames: list[bytes] = [
            (json.dumps({"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": VALID_INIT_PARAMS}) + "\n").encode("utf-8"),
            (json.dumps({"jsonrpc": "2.0", "method": "notifications/initialized"}) + "\n").encode("utf-8"),
            # M1: JSON-RPC batch of two pings + silent all-notification batch
            (json.dumps([{"jsonrpc": "2.0", "id": 2, "method": "ping"}, {"jsonrpc": "2.0", "id": 3, "method": "ping"}]) + "\n").encode("utf-8"),
            (json.dumps([{"jsonrpc": "2.0", "method": "notifications/initialized"}]) + "\n").encode("utf-8"),
            (json.dumps({"jsonrpc": "2.0", "id": 4, "method": "tools/list"}) + "\n").encode("utf-8"),
            utf8_prompt_frame,
            # M3: Invalid UTF-8 byte sequence followed by valid recovery ping
            b"\xff\xfe\xfd\n",
            b"{not valid json\n",
            (json.dumps({"jsonrpc": "2.0", "id": 8, "method": "ping"}) + "\n").encode("utf-8"),
        ]
        proc = subprocess.run(
            [sys.executable, "-B", "-m", "cma_cli", "mcp"],
            input=b"".join(frames),
            cwd=str(REPO_ROOT),
            env=env,
            capture_output=True,
            timeout=20,
            check=False,
        )
        self.assertEqual(proc.returncode, 0, proc.stderr.decode("utf-8", errors="replace"))
        self.assertEqual(proc.stderr, b"")
        lines = [ln for ln in proc.stdout.decode("ascii").splitlines() if ln.strip()]
        # 9 frames minus 2 silent notification frames = 7 stdout lines
        self.assertEqual(len(lines), 7, lines)
        resps = [json.loads(ln) for ln in lines]
        self.assertEqual(resps[0]["result"]["protocolVersion"], "2025-03-26")
        # Batch response array with IDs 2 and 3
        self.assertIsInstance(resps[1], list)
        self.assertEqual([r["id"] for r in resps[1]], [2, 3])
        self.assertEqual(len(resps[2]["result"]["tools"]), 22)
        # Literal UTF-8 "café ★⚔日本語" survived cp1252 pipe completely uncorrupted!
        self.assertIn("café ★⚔日本語", resps[3]["result"]["messages"][0]["content"]["text"])
        self.assertEqual(resps[4]["error"]["code"], -32700)
        self.assertEqual(resps[5]["error"]["code"], -32700)
        self.assertEqual(resps[6]["id"], 8)
        self.assertEqual(resps[6]["result"], {})

    def test_protocol_lifecycle_validation_and_batch_rules(self) -> None:
        srv = self._make_server(initialize=False)
        # Pre-initialization: tools/list and tools/call refused, ping allowed (M2)
        r_pre = srv.handle_message({"jsonrpc": "2.0", "id": 1, "method": "tools/list"})
        self.assertEqual(r_pre["error"]["code"], -32600)
        r_ping = srv.handle_message({"jsonrpc": "2.0", "id": 2, "method": "ping"})
        self.assertEqual(r_ping["result"], {})

        # Missing required clientInfo/capabilities in initialize rejected (M2)
        r_bad_init = srv.handle_message({"jsonrpc": "2.0", "id": 3, "method": "initialize", "params": {"protocolVersion": "2025-03-26"}})
        self.assertEqual(r_bad_init["error"]["code"], -32602)

        # initialize inside a batch rejected (M1)
        r_batch_init = srv.handle_payload([{"jsonrpc": "2.0", "id": 4, "method": "initialize", "params": VALID_INIT_PARAMS}])
        self.assertEqual(r_batch_init[0]["error"]["code"], -32600)

        # Empty batch rejected (M1)
        r_empty = srv.handle_payload([])
        self.assertEqual(r_empty["error"]["code"], -32600)

        # Pre-initialization: notifications/initialized cannot skip initialize (R2-L1)
        self.assertIsNone(srv.handle_message({"jsonrpc": "2.0", "method": "notifications/initialized"}))
        r_still_pre = srv.handle_message({"jsonrpc": "2.0", "id": 21, "method": "tools/list"})
        self.assertEqual(r_still_pre["error"]["code"], -32600)

        # Valid initialize transitions to awaiting_initialized; duplicate initialize rejected (M2 / R2-L1)
        r_ok = srv.handle_message({"jsonrpc": "2.0", "id": 5, "method": "initialize", "params": VALID_INIT_PARAMS})
        self.assertEqual(r_ok["result"]["protocolVersion"], "2025-03-26")
        r_dup = srv.handle_message({"jsonrpc": "2.0", "id": 6, "method": "initialize", "params": VALID_INIT_PARAMS})
        self.assertEqual(r_dup["error"]["code"], -32600)

        # R2-L1: In awaiting_initialized, ONLY ping and notifications/initialized are allowed
        r_ping_wait = srv.handle_message({"jsonrpc": "2.0", "id": 61, "method": "ping"})
        self.assertEqual(r_ping_wait["result"], {})
        for blocked_method, blocked_params in (
            ("tools/list", {}),
            ("tools/call", {"name": "cma_guide", "arguments": {"action": "list"}}),
            ("resources/list", {}),
            ("prompts/list", {}),
        ):
            r_wait_rej = srv.handle_message({"jsonrpc": "2.0", "id": 62, "method": blocked_method, "params": blocked_params})
            self.assertEqual(r_wait_rej["error"]["code"], -32600, f"{blocked_method} should be blocked before notifications/initialized")

        # ID-bearing request starting with notifications/ MUST get -32601 (M2)
        r_notif_id = srv.handle_message({"jsonrpc": "2.0", "id": 7, "method": "notifications/initialized"})
        self.assertIsNotNone(r_notif_id)
        self.assertEqual(r_notif_id["error"]["code"], -32601)
        # ID-less notification transitions server to ready and returns None
        self.assertIsNone(srv.handle_message({"jsonrpc": "2.0", "method": "notifications/initialized"}))
        r_ready_tools = srv.handle_message({"jsonrpc": "2.0", "id": 71, "method": "tools/list"})
        self.assertEqual(len(r_ready_tools["result"]["tools"]), 22)

        # Unknown tool in tools/call returns -32602 (M2)
        r_unk_tool = srv.handle_message({"jsonrpc": "2.0", "id": 8, "method": "tools/call", "params": {"name": "no_such_tool"}})
        self.assertEqual(r_unk_tool["error"]["code"], -32602)

        # Invalid compound/bool/null IDs return -32600 with id=None (H4 / M2)
        for bad_id in (True, None, 1.5, [1, 2], {"secret": VALID_TOKEN}):
            r_bad_id = srv.handle_message({"jsonrpc": "2.0", "id": bad_id, "method": "ping"})
            self.assertEqual(r_bad_id["error"]["code"], -32600)
            self.assertIsNone(r_bad_id["id"])
            self.assertNotIn(VALID_TOKEN, json.dumps(r_bad_id))

        # Negotiated 2024-11-05 rejects batches explicitly (M1)
        srv_old = self._make_server(protocol_version="2024-11-05")
        r_old_batch = srv_old.handle_payload([{"jsonrpc": "2.0", "id": 1, "method": "ping"}])
        self.assertEqual(r_old_batch["error"]["code"], -32600)

    # --- H1: Lifecycle gate & client.quit reservation ---

    def test_lifecycle_gate_and_client_quit_blocked_on_generic_surfaces(self) -> None:
        srv_default = self._make_server(allow_lifecycle=False)
        tools_default = [t["name"] for t in srv_default.handle_message({"jsonrpc": "2.0", "id": 1, "method": "tools/list"})["result"]["tools"]]
        self.assertEqual(len(tools_default), 22)
        for gated in ("cma_instance_launch", "cma_instance_ready", "cma_instance_quit"):
            self.assertNotIn(gated, tools_default)
            res, payload = self._call_tool(srv_default, gated, {"instance": self.instance_id, "confirm": True})
            self.assertTrue(res["isError"])
            self.assertEqual(payload["error"]["code"], "lifecycle_disabled")

        # H1: client.quit MUST be blocked on cma_call and cma_plan_run (steps + cleanup) with ZERO HTTP submissions
        for srv in (srv_default, self._make_server(allow_lifecycle=True)):
            before_reqs = len(self.state.requests)
            r_call, p_call = self._call_tool(srv, "cma_call", {"action": "client.quit"})
            self.assertTrue(r_call["isError"])
            self.assertEqual(p_call["error"]["code"], "lifecycle_action_blocked")

            r_plan_step, p_step = self._call_tool(
                srv,
                "cma_plan_run",
                {"plan": {"name": "sneak", "steps": [{"id": "s1", "action": "CLIENT.QUIT"}]}},
            )
            self.assertTrue(r_plan_step["isError"])
            self.assertEqual(p_step["error"]["code"], "lifecycle_action_blocked")

            r_plan_clean, p_clean = self._call_tool(
                srv,
                "cma_plan_run",
                {"plan": {"name": "sneak2", "steps": [], "cleanup": [{"id": "c1", "action": "client.quit"}]}},
            )
            self.assertTrue(r_plan_clean["isError"])
            self.assertEqual(p_clean["error"]["code"], "lifecycle_action_blocked")
            self.assertEqual(len(self.state.requests), before_reqs)

        # Opt-in lifecycle exposes 25 tools, enforces confirm=true and valid expected_pid
        srv_life = self._make_server(allow_lifecycle=True)
        tools_life = [t["name"] for t in srv_life.handle_message({"jsonrpc": "2.0", "id": 1, "method": "tools/list"})["result"]["tools"]]
        self.assertEqual(len(tools_life), 25)
        with mock.patch.object(mcp_mod, "launch_instance", return_value={"launched": True, "dryRun": True}) as m_launch:
            res_ok, data_ok = self._call_tool(
                srv_life,
                "cma_instance_launch",
                {"instance": self.instance_id, "confirm": True, "dry_run": True},
            )
            self.assertFalse(res_ok["isError"], res_ok)
            self.assertTrue(data_ok["launched"])
            m_launch.assert_called_once()

    # --- H2, M5, M6, M9: Strictly read-only observe/artifact_read + bounded cma_export + frame match ---

    def test_readonly_observe_artifact_and_bounded_export_and_frame_mismatch(self) -> None:
        export_root = self.tmp_root / "approved-exports"
        srv = self._make_server(export_root=export_root)

        # H2: All 25 Python tools declare explicit 4-hint boolean annotations; cma_artifact_read is pure read-only, while cma_observe/cma_export are non-read-only because capture/export write files
        tools_by_name = {t["name"]: t for t in srv.handle_message({"jsonrpc": "2.0", "id": 1, "method": "tools/list"})["result"]["tools"]}
        self.assertEqual(
            tools_by_name["cma_observe"]["annotations"],
            {"readOnlyHint": False, "destructiveHint": False, "idempotentHint": False, "openWorldHint": False},
        )
        self.assertIn("writes", tools_by_name["cma_observe"]["description"].lower())
        self.assertTrue(tools_by_name["cma_artifact_read"]["annotations"]["readOnlyHint"])
        for pure_ro in (
            "cma_instances",
            "cma_status",
            "cma_actions_list",
            "cma_action_schema",
            "cma_events",
            "cma_artifacts_list",
            "cma_artifact_read",
            "cma_plan_status",
            "cma_guide",
            "cma_session_status",
        ):
            self.assertEqual(
                tools_by_name[pure_ro]["annotations"],
                {"readOnlyHint": True, "destructiveHint": False, "idempotentHint": True, "openWorldHint": False},
                pure_ro,
            )
        self.assertEqual(
            tools_by_name["cma_export"]["annotations"],
            {"readOnlyHint": False, "destructiveHint": True, "idempotentHint": False, "openWorldHint": False},
        )
        self.assertNotIn("save_path", tools_by_name["cma_observe"]["inputSchema"]["properties"])
        self.assertNotIn("save_path", tools_by_name["cma_artifact_read"]["inputSchema"]["properties"])

        res_rej, _ = self._call_tool(srv, "cma_artifact_read", {"artifact_id": PNG_ART_ID, "save_path": "evil.png"})
        self.assertTrue(res_rej["isError"])

        # H2: cma_export refuses outside-root paths and refuses overwriting existing sentinel by default
        outside_target = self.tmp_root / "outside-sentinel.png"
        outside_target.write_bytes(b"KEEP_ME")
        res_abs, p_abs = self._call_tool(
            srv,
            "cma_export",
            {"kind": "artifact", "artifact_id": PNG_ART_ID, "relative_path": str(outside_target)},
        )
        self.assertTrue(res_abs["isError"])
        self.assertEqual(p_abs["error"]["code"], "export_path_outside_root")
        self.assertEqual(outside_target.read_bytes(), b"KEEP_ME")

        res_trav, p_trav = self._call_tool(
            srv,
            "cma_export",
            {"kind": "artifact", "artifact_id": PNG_ART_ID, "relative_path": "../outside-sentinel.png"},
        )
        self.assertTrue(res_trav["isError"])
        self.assertEqual(p_trav["error"]["code"], "export_path_outside_root")

        sentinel_inside = export_root / "nested" / "sentinel.png"
        sentinel_inside.parent.mkdir(parents=True, exist_ok=True)
        sentinel_inside.write_bytes(b"ORIGINAL_SENTINEL")
        res_exists, p_exists = self._call_tool(
            srv,
            "cma_export",
            {"kind": "artifact", "artifact_id": PNG_ART_ID, "relative_path": "nested/sentinel.png"},
        )
        self.assertTrue(res_exists["isError"])
        self.assertEqual(p_exists["error"]["code"], "file_exists")
        self.assertEqual(sentinel_inside.read_bytes(), b"ORIGINAL_SENTINEL")

        # Valid create-new export succeeds and matches bytes
        res_exp, d_exp = self._call_tool(
            srv,
            "cma_export",
            {"kind": "artifact", "artifact_id": PNG_ART_ID, "relative_path": "nested/fresh.png"},
        )
        self.assertFalse(res_exp["isError"], res_exp)
        self.assertTrue(d_exp["verified"])
        self.assertEqual((export_root / "nested" / "fresh.png").read_bytes(), SAMPLE_PNG)

        # M5: Production Java artifact header shape (no X-CMA-Artifact-SHA256)
        res_prod, d_prod = self._call_tool(srv, "cma_artifact_read", {"artifact_id": PROD_SHAPE_ART_ID})
        self.assertFalse(res_prod["isError"], res_prod)
        self.assertFalse(d_prod["verified"])
        self.assertEqual(d_prod["integrityStatus"], "unverified_no_expected_digest")

        # Export of unverified artifact is refused unless expected_sha256 or allow_unverified=true
        res_unv, p_unv = self._call_tool(
            srv,
            "cma_export",
            {"kind": "artifact", "artifact_id": PROD_SHAPE_ART_ID, "relative_path": "unv.png"},
        )
        self.assertTrue(res_unv["isError"])
        self.assertEqual(p_unv["error"]["code"], "unverified_artifact_export")
        self.assertFalse((export_root / "unv.png").exists())

        # Mismatched expected_sha256 fails without writing file
        res_bad_sha, p_bad_sha = self._call_tool(
            srv,
            "cma_export",
            {
                "kind": "artifact",
                "artifact_id": PROD_SHAPE_ART_ID,
                "relative_path": "badsha.png",
                "expected_sha256": "0" * 64,
            },
        )
        self.assertTrue(res_bad_sha["isError"])
        self.assertEqual(p_bad_sha["error"]["code"], "sha256_mismatch")
        self.assertFalse((export_root / "badsha.png").exists())

        # Matching caller expected_sha256 verifies and writes
        res_good_sha, d_good_sha = self._call_tool(
            srv,
            "cma_export",
            {
                "kind": "artifact",
                "artifact_id": PROD_SHAPE_ART_ID,
                "relative_path": "verified.png",
                "expected_sha256": _sha256(SAMPLE_UNVERIFIED_BYTES),
            },
        )
        self.assertFalse(res_good_sha["isError"], res_good_sha)
        self.assertTrue(d_good_sha["verified"])
        self.assertEqual((export_root / "verified.png").read_bytes(), SAMPLE_UNVERIFIED_BYTES)

        # M6: Frame mismatch between latest observation metadata and JPEG fails closed
        self.state.latest_obs_frame_id = 20
        self.state.latest_img_frame_id = 21
        res_mm, p_mm = self._call_tool(srv, "cma_observe", {"include_image": True})
        self.assertTrue(res_mm["isError"])
        self.assertEqual(p_mm["error"]["code"], "observation_frame_mismatch")
        self.state.latest_obs_frame_id = "frame-42"
        self.state.latest_img_frame_id = "frame-42"

        # M9: Bounded download limit refuses oversized payload cleanly
        srv_dl = self._make_server(max_image_bytes=1024, max_download_bytes=1024)
        res_big, p_big = self._call_tool(srv_dl, "cma_observe", {"include_image": True})
        self.assertTrue(res_big["isError"])
        self.assertEqual(p_big["error"]["code"], "response_too_large")

    # --- H3: Table-driven pre-dispatch schema validation across ALL 25 tools ---

    def test_schema_validation_rejects_extra_keys_and_bad_types_before_dispatch(self) -> None:
        srv = self._make_server(allow_lifecycle=True)
        tools = srv.handle_message({"jsonrpc": "2.0", "id": 1, "method": "tools/list"})["result"]["tools"]
        self.assertEqual(len(tools), 25)

        before_reqs = len(self.state.requests)
        for tool in tools:
            with self.subTest(tool=tool["name"]):
                res, payload = self._call_tool(srv, tool["name"], {"__unexpected_extra_key__": 1})
                self.assertTrue(res["isError"], f"{tool['name']} accepted undeclared key!")
                self.assertEqual(payload["error"]["code"], "invalid_arguments")

        # Specific guard & type regressions from H3 + L1
        bad_cases: list[tuple[str, dict[str, Any]]] = [
            ("cma_guide", {"action": "search", "query": 123}),
            ("cma_instances", {"running_only": "false"}),
            ("cma_reset", {"confirm": "true"}),
            ("cma_instance_quit", {"instance": self.instance_id, "confirm": True, "expected_pid": False}),
            ("cma_instance_quit", {"instance": self.instance_id, "confirm": True, "expected_pid": 0}),
            ("cma_instance_quit", {"instance": self.instance_id, "confirm": True, "expected_pid": -5}),
            ("cma_call", {"action": "client.state", "expected_screen_epoch": -1}),
            ("cma_call", {"action": "client.state", "timeout_ticks": True}),
            ("cma_plan_run", {"plan": {"name": "p", "steps": []}, "wall_timeout": 0}),
            ("cma_observe", {"capture": True, "source": "main"}),  # L1: Java accepts world|window
            ("cma_session_gap", {"actual": "fail", "evidence": [123]}),
        ]
        for name, bad_args in bad_cases:
            with self.subTest(bad_case=name, args=bad_args):
                res, payload = self._call_tool(srv, name, bad_args)
                self.assertTrue(res["isError"], f"Expected rejection for {name} {bad_args}")
                self.assertEqual(payload["error"]["code"], "invalid_arguments")

        # Zero HTTP calls made across all negative schema tests!
        self.assertEqual(len(self.state.requests), before_reqs)

    # --- H4: Strict lease handles, canonical resources, full-envelope secret redaction ---

    def test_private_lease_boundary_and_universal_redaction(self) -> None:
        srv = self._make_server()
        # Accidentally pasting raw LEASE_TOKEN into lease_handle must NOT echo it back
        for tool_name, args in (
            ("cma_lease", {"operation": "renew", "lease_handle": LEASE_TOKEN}),
            ("cma_call", {"action": "client.state", "lease_handle": LEASE_TOKEN}),
            ("cma_plan_run", {"plan": {"name": "p", "steps": []}, "lease_handle": LEASE_TOKEN}),
            ("cma_plan_commands", {"commands": ["/say hi"], "lease_handle": LEASE_TOKEN}),
        ):
            resp = srv.handle_message(
                {"jsonrpc": "2.0", "id": 1, "method": "tools/call", "params": {"name": tool_name, "arguments": args}}
            )
            serialized = json.dumps(resp)
            self.assertNotIn(LEASE_TOKEN, serialized, f"Leaked raw lease token in {tool_name}")
            self.assertTrue(resp["result"]["isError"])

        # Resource URI query string rejected & canonical URI returned
        r_query = srv.handle_message(
            {"jsonrpc": "2.0", "id": 2, "method": "resources/read", "params": {"uri": f"cma://guides/mcp?token={VALID_TOKEN}"}}
        )
        self.assertIn("error", r_query)
        self.assertNotIn(VALID_TOKEN, json.dumps(r_query))

        # Prompt redacts tokens embedded in caller arguments
        r_prompt = srv.handle_message(
            {
                "jsonrpc": "2.0",
                "id": 3,
                "method": "prompts/get",
                "params": {"name": "cma_plan_batch", "arguments": {"goal": f"Run Bearer {VALID_TOKEN}"}},
            }
        )
        self.assertIn("result", r_prompt)
        self.assertNotIn(VALID_TOKEN, json.dumps(r_prompt))

    # --- H5: Unmarked shadow workspace fails closed ---

    def test_unmarked_shadow_workspace_is_never_silently_reused(self) -> None:
        bad_shadow = self.tmp_root / "bad-shadow"
        ws_name, _ = config_mod._git_origin_identity(REPO_ROOT)
        unmarked_dir = bad_shadow / ws_name
        unmarked_dir.mkdir(parents=True, exist_ok=True)
        (unmarked_dir / "existing-owner-file.txt").write_text("do not touch\n", encoding="utf-8")

        srv = self._make_server(allow_lifecycle=True, shadow=bad_shadow)
        res_inst, p_inst = self._call_tool(srv, "cma_instances")
        self.assertTrue(res_inst["isError"])
        self.assertEqual(p_inst["error"]["code"], "shadow_collision")

        with mock.patch.object(mcp_mod, "launch_instance") as m_launch:
            res_launch, p_launch = self._call_tool(
                srv,
                "cma_instance_launch",
                {"instance": self.instance_id, "confirm": True},
            )
            self.assertTrue(res_launch["isError"])
            self.assertEqual(p_launch["error"]["code"], "shadow_collision")
            m_launch.assert_not_called()

    # --- M4: Terminal bridge failures set isError=True ---

    def test_terminal_bridge_failures_set_is_error_true(self) -> None:
        srv = self._make_server()

        # Failed action
        self.state.action_status_by_name["command"] = "FAILED"
        res_act, d_act = self._call_tool(srv, "cma_call", {"action": "command", "arguments": {"command": "bad"}})
        self.assertTrue(res_act["isError"])
        self.assertEqual(d_act["status"], "FAILED")
        self.state.action_status_by_name.clear()

        # Failed fresh capture stops before reading stale /v1/observations/latest
        self.state.action_status_by_name["observe.capture"] = "FAILED"
        obs_before = sum(1 for r in self.state.requests if r["path"] == "/v1/observations/latest")
        res_cap, d_cap = self._call_tool(srv, "cma_observe", {"capture": True, "source": "world", "include_image": True})
        self.assertTrue(res_cap["isError"])
        self.assertIsNone(d_cap["observation"])
        obs_after = sum(1 for r in self.state.requests if r["path"] == "/v1/observations/latest")
        self.assertEqual(obs_before, obs_after)
        self.state.action_status_by_name.clear()

        # Failed plan (wait -> isError=True; no_wait -> isError=False; plan_status -> isError=False)
        self.state.plan_terminal_status = "FAILED"
        res_plan, d_plan = self._call_tool(srv, "cma_plan_run", {"plan": {"name": "fail", "steps": [{"id": "s1", "action": "client.state"}]}})
        self.assertTrue(res_plan["isError"])
        pid = d_plan["plan"]["planId"]

        res_nw, _ = self._call_tool(srv, "cma_plan_run", {"plan": {"name": "async", "steps": []}, "no_wait": True})
        self.assertFalse(res_nw["isError"])

        res_st, _ = self._call_tool(srv, "cma_plan_status", {"plan_id": pid})
        self.assertFalse(res_st["isError"])

        # Failed command batch -> isError=True with counts preserved
        self.state.plan_terminal_status = "SUCCEEDED"
        self.state.plan_fail_step = True
        res_cmd, d_cmd = self._call_tool(srv, "cma_plan_commands", {"commands": ["/badcmd"]})
        self.assertTrue(res_cmd["isError"])
        self.assertEqual(d_cmd["failed"], 1)
        self.state.plan_fail_step = False

    # --- M8 & M9: Concurrent ping during stalled wait + cancellation + oversized frame ---

    def test_concurrent_ping_cancellation_and_oversized_frame_handling(self) -> None:
        self.state.stall_plan_event = threading.Event()
        srv = self._make_server(max_frame_bytes=1024, initialize=False)

        in_r, in_w = os.pipe()
        out_r, out_w = os.pipe()
        in_stream = os.fdopen(in_r, "rb", buffering=0)
        out_stream = os.fdopen(out_w, "wb", buffering=0)
        writer = os.fdopen(in_w, "wb", buffering=0)
        reader = os.fdopen(out_r, "rb", buffering=0)

        srv_thread = threading.Thread(target=srv.serve_stdio, args=(in_stream, out_stream), daemon=True)
        srv_thread.start()
        try:
            def _send(obj: Any) -> None:
                writer.write((json.dumps(obj) + "\n").encode("utf-8"))
                writer.flush()

            def _recv() -> Any:
                line = reader.readline()
                self.assertTrue(line, "Unexpected EOF on server stdout")
                return json.loads(line.decode("ascii"))

            _send({"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": VALID_INIT_PARAMS})
            self.assertEqual(_recv()["id"], 1)
            _send({"jsonrpc": "2.0", "method": "notifications/initialized"})

            # M9: Oversized frame (> 1024 bytes) rejected cleanly and followed by working ping
            writer.write(b'{"jsonrpc":"2.0","id":99,"method":"ping","params":{"pad":"' + (b"x" * 1500) + b'"}}\n')
            writer.flush()
            big_err = _recv()
            self.assertEqual(big_err["error"]["code"], -32600)

            # M8: Start stalled cma_plan_run, then send ping while it's blocked!
            _send(
                {
                    "jsonrpc": "2.0",
                    "id": 10,
                    "method": "tools/call",
                    "params": {"name": "cma_plan_run", "arguments": {"plan": {"name": "stall", "steps": [{"id": "s1", "action": "client.state"}]}}},
                }
            )
            time.sleep(0.1)
            _send({"jsonrpc": "2.0", "id": 11, "method": "ping"})
            ping_resp = _recv()
            self.assertEqual(ping_resp["id"], 11)
            self.assertEqual(ping_resp["result"], {})

            # Cancel stalled request 10 via notifications/cancelled
            _send({"jsonrpc": "2.0", "method": "notifications/cancelled", "params": {"requestId": 10}})
            time.sleep(0.1)
            _send({"jsonrpc": "2.0", "id": 12, "method": "ping"})
            ping2 = _recv()
            self.assertEqual(ping2["id"], 12)
        finally:
            if self.state.stall_plan_event is not None:
                self.state.stall_plan_event.set()
            writer.close()
            srv_thread.join(timeout=5)
            in_stream.close()
            out_stream.close()
            reader.close()
            self.state.stall_plan_event = None

    # --- L1, L2, L3: world/window source, summary search, unambiguous sole running bridge ---

    def test_capture_sources_summary_search_and_auto_instance_discovery(self) -> None:
        srv_auto = self._make_server(default_instance=None)
        # L3: 0 running bridges -> instance_required
        with mock.patch.object(mcp_mod, "list_instances", return_value=[]):
            res_zero, p_zero = self._call_tool(srv_auto, "cma_status")
            self.assertTrue(res_zero["isError"])
            self.assertEqual(p_zero["error"]["code"], "instance_required")

        # L3: 1 running bridge -> auto-selected cleanly!
        running_one = [{"instanceId": self.instance_id, "running": True, "bridge": {"enabled": True, "port": self.port}}]
        with mock.patch.object(mcp_mod, "list_instances", return_value=running_one):
            res_st, d_st = self._call_tool(srv_auto, "cma_status")
            self.assertFalse(res_st["isError"], res_st)
            self.assertEqual(d_st["instanceId"], self.instance_id)

            # L1: Both 'world' and 'window' capture sources work
            for src in ("world", "window"):
                res_obs, _ = self._call_tool(srv_auto, "cma_observe", {"capture": True, "source": src})
                self.assertFalse(res_obs["isError"], res_obs)

            # L2: Action search finds phrase present ONLY in `summary`
            res_q, d_q = self._call_tool(srv_auto, "cma_actions_list", {"query": "unique-summary-phrase"})
            self.assertFalse(res_q["isError"], res_q)
            self.assertEqual(d_q["actions"], ["observe.capture"])

        # L3: 2 running bridges -> ambiguous_instance
        running_two = [
            {"instanceId": self.instance_id, "running": True, "bridge": {"enabled": True, "port": self.port}},
            {"instanceId": "CMA_Test_2", "running": True, "bridge": {"enabled": True, "port": self.port + 1}},
        ]
        with mock.patch.object(mcp_mod, "list_instances", return_value=running_two):
            res_amb, p_amb = self._call_tool(srv_auto, "cma_status")
            self.assertTrue(res_amb["isError"])
            self.assertEqual(p_amb["error"]["code"], "ambiguous_instance")

    # --- Evidence session tools (no global stdout redirect + L4 update isolation) ---

    def test_evidence_session_tools_and_gap_filing(self) -> None:
        srv = self._make_server()
        res, st = self._call_tool(srv, "cma_session_status")
        self.assertFalse(res["isError"])
        self.assertFalse(st["active"])

        out_buf = io.StringIO()
        with mock.patch.object(session_mod, "sync_audit_history", return_value={"synchronized": 0, "historyRoot": ""}):
            with contextlib.redirect_stdout(out_buf):
                rc = cli.main(
                    ["session", "start", "--agent", "mcp-test", "--purpose", "Verify MCP session", "--skip-update-check", "--json"]
                )
        self.assertEqual(rc, EXIT_OK)

        res_ev, ev_data = self._call_tool(srv, "cma_session_event", {"type": "test", "message": "Logged cleanly"})
        self.assertFalse(res_ev["isError"], res_ev)
        self.assertEqual(ev_data["type"], "test")

        res_gap_ok, gap_data = self._call_tool(
            srv,
            "cma_session_gap",
            {
                "task": "Verify MCP gap",
                "phase": "in-client",
                "expected": "Action exists",
                "actual": "Action missing on 1.18.2",
                "attempted": ["cma_actions_list"],
                "cma_version": "0.1.0",
                "update_status": "current",
                "category": "capability",
                "suggested": "Add semantic test action",
                "windows_control": "not-used",
            },
        )
        self.assertFalse(res_gap_ok["isError"], res_gap_ok)
        self.assertTrue(gap_data["filed"])
        saved = json.loads(Path(gap_data["path"]).read_text(encoding="utf-8"))
        self.assertEqual(saved["suggestedCapability"], "Add semantic test action")

    # --- M7: TOML non-BMP encoding, unified shell quoting, explicit bad repo, bootstrap budget ---

    def test_mcp_config_toml_non_bmp_shell_quoting_explicit_repo_and_budget(self) -> None:
        tricky_name = "CMA 🎮 $var 'quote' & test"
        cfg = build_mcp_client_config(repo=REPO_ROOT, allow_lifecycle=True, default_instance=tricky_name)
        self.assertEqual(cfg["filesModified"], [])
        if tomllib is not None:
            parsed_toml = tomllib.loads(cfg["codexConfigToml"])
            self.assertIn(f"--default-instance={tricky_name}", parsed_toml["mcp_servers"]["cma"]["args"])

        # Explicit bad repo MUST fail rather than silently falling back (M7)
        with self.assertRaises(UsageError):
            build_mcp_client_config(repo=self.tmp_root / "definitely-not-a-cma-repo")

        # --client claude and --client all render identical quoted command lines
        buf_claude = io.StringIO()
        with contextlib.redirect_stdout(buf_claude):
            rc1 = cli.main(["mcp", "config", "--client", "claude", "--default-instance", tricky_name])
        self.assertEqual(rc1, EXIT_OK)
        buf_all = io.StringIO()
        with contextlib.redirect_stdout(buf_all):
            rc2 = cli.main(["mcp", "config", "--client", "all", "--default-instance", tricky_name])
        self.assertEqual(rc2, EXIT_OK)
        self.assertIn(buf_claude.getvalue().strip(), buf_all.getvalue())

        # Bootstrap byte budgets remain <= 4,000 B
        agents_bytes = (REPO_ROOT / "AGENTS.md").stat().st_size
        claude_md_bytes = (REPO_ROOT / "CLAUDE.md").stat().st_size
        codex_skill_bytes = (REPO_ROOT / ".agents" / "skills" / "cma-work" / "SKILL.md").stat().st_size
        claude_skill_bytes = (REPO_ROOT / ".claude" / "skills" / "cma-work" / "SKILL.md").stat().st_size
        self.assertLessEqual(agents_bytes + codex_skill_bytes, 4000)
        self.assertLessEqual(agents_bytes + claude_md_bytes + claude_skill_bytes, 4000)

    # --- R2-H1: Explicit whitespace & invalid identity/target/lease guards (no dispatch) ---

    def test_r2_h1_whitespace_and_invalid_guards_prevent_dispatch(self) -> None:
        srv = self._make_server(allow_lifecycle=True)
        before_reqs = len(self.state.requests)

        with mock.patch.object(mcp_mod, "quit_instance") as m_quit:
            for bad_ts in ("   ", "\t\n ", "not-a-timestamp", "2026-99-99T00:00:00Z"):
                res_q, p_q = self._call_tool(
                    srv,
                    "cma_instance_quit",
                    {"instance": self.instance_id, "confirm": True, "expected_start_time": bad_ts},
                )
                self.assertTrue(res_q["isError"], f"quit accepted {bad_ts!r}")
                self.assertEqual(p_q["error"]["code"], "invalid_arguments")

                res_c, p_c = self._call_tool(
                    srv,
                    "cma_call",
                    {"action": "client.state", "expected_start_time": bad_ts},
                )
                self.assertTrue(res_c["isError"], f"call accepted {bad_ts!r}")
                self.assertEqual(p_c["error"]["code"], "invalid_arguments")

                res_p, p_p = self._call_tool(
                    srv,
                    "cma_plan_run",
                    {"plan": {"name": "guard", "steps": [{"id": "s1", "action": "client.state"}]}, "expected_start_time": bad_ts},
                )
                self.assertTrue(res_p["isError"], f"plan accepted {bad_ts!r}")
                self.assertEqual(p_p["error"]["code"], "invalid_arguments")
            m_quit.assert_not_called()

        # Explicit whitespace-only `instance` and `lease_handle` are rejected (never silently dropped)
        for tool_name, bad_args in (
            ("cma_status", {"instance": "   "}),
            ("cma_call", {"action": "client.state", "instance": "   "}),
            ("cma_actions_list", {"instance": "   ", "offline": True}),
            ("cma_call", {"action": "client.state", "lease_handle": "   "}),
            ("cma_plan_run", {"plan": {"name": "p", "steps": []}, "lease_handle": "   "}),
            ("cma_plan_commands", {"commands": ["/say hi"], "lease_handle": "   "}),
            ("cma_lease", {"operation": "status", "lease_handle": "   "}),
        ):
            res, payload = self._call_tool(srv, tool_name, bad_args)
            self.assertTrue(res["isError"], f"{tool_name} accepted {bad_args}")
            self.assertEqual(payload["error"]["code"], "invalid_arguments")

        # Zero bridge HTTP requests across all rejected guard calls!
        self.assertEqual(len(self.state.requests), before_reqs)

        # Direct downstream hardening in bridge.py and instance.py
        with self.assertRaises(SafetyError) as ctx_br:
            bridge_mod.resolve_bridge(
                instance_id=self.instance_id,
                prism_root=self.prism_root,
                expected_start_time="   ",
            )
        self.assertEqual(ctx_br.exception.error_code, "session_identity_mismatch")

        with self.assertRaises(UsageError):
            instance_mod.quit_instance(
                {"name": "t", "instanceId": self.instance_id, "staleRegistryPid": 0, "staleRegistryReason": ""},  # type: ignore[arg-type]
                prism_root=self.prism_root,
                expected_start_time="   ",
            )

        # Clear operation remains explicitly supported ONLY on cma_set_default_instance
        res_clr, d_clr = self._call_tool(srv, "cma_set_default_instance", {"instance": ""})
        self.assertFalse(res_clr["isError"])
        self.assertTrue(d_clr["cleared"])
        self.assertIsNone(srv.default_instance)

    # --- R2-H2: Explicit-target catalog & resource refuse shadow_collision with zero registry/bridge access ---

    def test_r2_h2_catalog_tools_and_resource_refuse_shadow_collision_without_bridge(self) -> None:
        bad_shadow = self.tmp_root / "r2-h2-bad-shadow"
        ws_name, _ = config_mod._git_origin_identity(REPO_ROOT)
        unmarked = bad_shadow / ws_name
        unmarked.mkdir(parents=True, exist_ok=True)
        (unmarked / "sentinel.txt").write_text("keep\n", encoding="utf-8")

        srv = self._make_server(shadow=bad_shadow, default_instance=self.instance_id)
        before_reqs = len(self.state.requests)

        with mock.patch.object(mcp_mod, "resolve_bridge") as m_rb, mock.patch.object(
            actions_mod, "resolve_bridge"
        ) as m_arb:
            # Explicit instance + default instance on cma_actions_list
            for call_args in ({"instance": self.instance_id}, {}):
                res_l, p_l = self._call_tool(srv, "cma_actions_list", call_args)
                self.assertTrue(res_l["isError"])
                self.assertEqual(p_l["error"]["code"], "shadow_collision")

                res_s, p_s = self._call_tool(srv, "cma_action_schema", {"action": "client.state", **call_args})
                self.assertTrue(res_s["isError"])
                self.assertEqual(p_s["error"]["code"], "shadow_collision")

            # Resource cma://instances/{id}/actions also refuses shadow_collision with JSON-RPC error
            r_res = srv.handle_message(
                {
                    "jsonrpc": "2.0",
                    "id": 91,
                    "method": "resources/read",
                    "params": {"uri": f"cma://instances/{self.instance_id}/actions"},
                }
            )
            self.assertIsNotNone(r_res)
            self.assertIn("error", r_res)
            self.assertIn("identity marker", r_res["error"]["message"])

            m_rb.assert_not_called()
            m_arb.assert_not_called()

        self.assertEqual(len(self.state.requests), before_reqs)

        # Shared actions helper directly propagates SafetyError
        with self.assertRaises(SafetyError) as ctx_act:
            actions_mod._resolve_shadow_workspace_best_effort(repo=REPO_ROOT, prism=self.prism_root, shadow=bad_shadow)
        self.assertEqual(ctx_act.exception.error_code, "shadow_collision")

    # --- R2-H3 + R2-M8 + R2-L2: Export validation, parent pinning, atomic publish, safe retraction ---

    def test_r2_h3_m8_l2_export_validation_parent_pinning_atomic_publish_and_retraction(self) -> None:
        export_root = self.tmp_root / "r2-export-root"
        srv = self._make_server(export_root=export_root)
        before_reqs = len(self.state.requests)

        # R2-L2: Reject root equality (`.`), Windows reserved device names, ADS (`:`), trailing dots/spaces BEFORE creating dirs
        invalid_paths = [
            ".",
            "./fresh.png",
            "CON",
            "con.txt",
            "CON .txt",
            "CONIN$",
            "CONOUT$",
            "nested/NUL.png",
            "nested/NUL .png",
            "LPT1.json",
            "com9",
            "PRN.dat",
            "AUX",
            "file.png:stream",
            "nested/a:b.png",
            "trailing-dot.png.",
            "trailing-space.png ",
            "bad-dir./file.png",
            "nested/",
            "a.png\n",
            "a\r.png",
        ]
        for bad_rel in invalid_paths:
            with self.subTest(bad_rel=bad_rel):
                res, payload = self._call_tool(
                    srv,
                    "cma_export",
                    {"kind": "artifact", "artifact_id": PNG_ART_ID, "relative_path": bad_rel},
                )
                self.assertTrue(res["isError"], f"Accepted invalid path {bad_rel!r}")
                self.assertEqual(payload["error"]["code"], "invalid_export_path")
        # Export root was NOT even created and ZERO bridge calls were made
        self.assertFalse(export_root.exists())
        self.assertEqual(len(self.state.requests), before_reqs)

        # R2-H3: Filesystem-adapter test where parent directory (st_dev, st_ino) changes right before commit
        export_root.mkdir(parents=True, exist_ok=True)
        dest_pin = export_root / "pinned.png"
        tmp_pin = export_root / ".cma-pin.tmp"
        tmp_pin.write_bytes(SAMPLE_PNG)
        real_parent_st = os.lstat(export_root)
        pinned_id = (int(real_parent_st.st_dev), int(real_parent_st.st_ino))
        tmp_st = os.lstat(tmp_pin)
        tmp_id = (int(tmp_st.st_dev), int(tmp_st.st_ino))

        class _FakeStat:
            def __init__(self, base: os.stat_result, ino_override: int) -> None:
                self.st_mode = base.st_mode
                self.st_dev = base.st_dev
                self.st_ino = ino_override
                self.st_file_attributes = getattr(base, "st_file_attributes", 0)

        def _mutated_parent_lstat(p: Any) -> Any:
            st = os.lstat(p)
            if Path(os.path.abspath(str(p))) == Path(os.path.abspath(str(export_root))):
                return _FakeStat(st, int(st.st_ino) + 9999)
            return st

        mutated_fs = bridge_mod._ExportFs(lstat=_mutated_parent_lstat)
        with self.assertRaises(SafetyError) as ctx_pin:
            bridge_mod._commit_verified_temp_file(
                tmp_pin,
                dest_pin,
                expected_sha256=_sha256(SAMPLE_PNG),
                overwrite=False,
                pinned_parent_id=pinned_id,
                expected_tmp_id=tmp_id,
                export_root=export_root,
                fs=mutated_fs,
            )
        self.assertEqual(ctx_pin.exception.error_code, "export_parent_changed")
        self.assertFalse(dest_pin.exists())
        tmp_pin.unlink(missing_ok=True)

        # R2-H3 + R2-M8: Post-write SHA-256 mismatch retracts OUR published file, but NEVER unlinks another process's file
        dest_retract = export_root / "retract-me.png"
        tmp_retract = export_root / ".cma-retract.tmp"
        tmp_retract.write_bytes(SAMPLE_PNG)
        with self.assertRaises(BridgeError) as ctx_ret:
            bridge_mod._commit_verified_temp_file(
                tmp_retract,
                dest_retract,
                expected_sha256="0" * 64,
                overwrite=False,
                pinned_parent_id=pinned_id,
                export_root=export_root,
            )
        self.assertEqual(ctx_ret.exception.error_code, "sha256_mismatch")
        self.assertFalse(dest_retract.exists(), "Failed post-write SHA-256 did not retract our published file")

        # Now verify if another process replaces `dest` before retraction, cleanup refuses to unlink the replacement
        dest_swapped = export_root / "swapped.png"
        tmp_swapped = export_root / ".cma-swapped.tmp"
        tmp_swapped.write_bytes(SAMPLE_PNG)

        def _swap_during_sha(path: Path) -> str:
            # Create the replacement BEFORE unlinking/replacing `path` so POSIX filesystems
            # (e.g., ext4 on CI runners) cannot immediately reuse the freed inode number.
            foreign = path.parent / ".cma-foreign-swap.tmp"
            foreign.write_bytes(b"FOREIGN_PROCESS_FILE")
            os.replace(str(foreign), str(path))
            return "f" * 64

        with self.assertRaises(BridgeError) as ctx_sw:
            bridge_mod._commit_verified_temp_file(
                tmp_swapped,
                dest_swapped,
                expected_sha256=_sha256(SAMPLE_PNG),
                overwrite=False,
                pinned_parent_id=pinned_id,
                export_root=export_root,
                sha256_fn=_swap_during_sha,
            )
        self.assertEqual(ctx_sw.exception.error_code, "sha256_mismatch")
        self.assertTrue(dest_swapped.exists(), "Cleanup unlinked another process's replacement file!")
        self.assertEqual(dest_swapped.read_bytes(), b"FOREIGN_PROCESS_FILE")

        # R2-M8: Concurrent reader never observes partial bytes during atomic os.link publication + interrupted publish leaves no dest
        dest_atomic = export_root / "atomic-publish.png"
        observed_sizes: list[int] = []
        stop_poll = threading.Event()

        def _poll_reader() -> None:
            while not stop_poll.is_set():
                try:
                    data = dest_atomic.read_bytes()
                    observed_sizes.append(len(data))
                    if len(data) == len(SAMPLE_PNG):
                        return
                except FileNotFoundError:
                    pass

        poller = threading.Thread(target=_poll_reader, daemon=True)
        poller.start()
        try:
            res_at, _ = self._call_tool(
                srv,
                "cma_export",
                {"kind": "artifact", "artifact_id": PNG_ART_ID, "relative_path": "atomic-publish.png"},
            )
            self.assertFalse(res_at["isError"], res_at)
        finally:
            stop_poll.set()
            poller.join(timeout=2)
        for sz in observed_sizes:
            self.assertEqual(sz, len(SAMPLE_PNG), f"Concurrent reader observed partial size {sz}!")
        self.assertEqual(dest_atomic.read_bytes(), SAMPLE_PNG)

        # Interrupted publication before commit leaves no destination and no temp files, allowing clean retry
        dest_retry = export_root / "interrupted-retry.png"
        with mock.patch.object(bridge_mod, "_commit_verified_temp_file", side_effect=RuntimeError("simulated crash")):
            res_crash, _ = self._call_tool(
                srv,
                "cma_export",
                {"kind": "artifact", "artifact_id": PNG_ART_ID, "relative_path": "interrupted-retry.png"},
            )
            self.assertTrue(res_crash["isError"])
        self.assertFalse(dest_retry.exists())
        leftover_tmps = list(export_root.glob(".cma-stream-*.tmp"))
        self.assertEqual(leftover_tmps, [])
        res_ok2, _ = self._call_tool(
            srv,
            "cma_export",
            {"kind": "artifact", "artifact_id": PNG_ART_ID, "relative_path": "interrupted-retry.png"},
        )
        self.assertFalse(res_ok2["isError"], res_ok2)
        self.assertEqual(dest_retry.read_bytes(), SAMPLE_PNG)

        # R3-H1: If fs.fstat raises on the temp file inside _stream_get_to_temp, fd is closed cleanly (no ResourceWarning)
        # and cleanup FAILS CLOSED rather than unlinking an unverified file identity.
        client_fd, _ = srv._resolve_bridge_client({})

        def _boom_reg_fstat(fd: int) -> os.stat_result:
            st = os.fstat(fd)
            if stat.S_ISREG(st.st_mode):
                raise OSError("fstat boom")
            return st

        boom_fs = bridge_mod._ExportFs(fstat=_boom_reg_fstat)
        with self.assertRaises(OSError):
            client_fd._stream_get_to_temp("/v1/artifacts/x", temp_dir=export_root, fs=boom_fs)
        leftover_unverified = list(export_root.glob(".cma-stream-*.tmp"))
        self.assertEqual(len(leftover_unverified), 1, "Fail-closed cleanup must not unlink without verified file identity")
        for f in leftover_unverified:
            f.unlink(missing_ok=True)

    # --- R2-H4: Structured key redaction + collision suffixes + pre-write gap token check ---

    def test_r2_h4_structured_key_redaction_and_prewrite_gap_token_rejection(self) -> None:
        secret_a = "SYNTH_SECRET_KEY_MARKER_AAAA"
        secret_b = "SYNTH_SECRET_KEY_MARKER_BBBB"
        redacted = redact_mod.redact_obj({secret_a: "val1", secret_b: "val2", "safe": 1}, extra_tokens=[secret_a, secret_b])
        self.assertNotIn(secret_a, json.dumps(redacted))
        self.assertNotIn(secret_b, json.dumps(redacted))
        self.assertEqual(redacted, {"<redacted>": "val1", "<redacted>_2": "val2", "safe": 1})

        # Verify secret as JSON property name in BOTH successful tool result and error details is redacted while JSON-RPC id survives
        srv = self._make_server()
        srv._tool_handlers["_test_key_leak_ok"] = lambda _a: (
            srv._record_sensitive(secret_a),
            srv._text_tool_result({secret_a: "ok_val", "nested": {secret_a: 42}}),
        )[1]
        srv._tool_schemas["_test_key_leak_ok"] = {"type": "object", "properties": {}, "additionalProperties": False}

        def _raise_with_secret_key(_a: dict[str, Any]) -> dict[str, Any]:
            srv._record_sensitive(secret_a)
            raise BridgeError("boom", code="test_boom", details={secret_a: "err_val"})

        srv._tool_handlers["_test_key_leak_err"] = _raise_with_secret_key
        srv._tool_schemas["_test_key_leak_err"] = {"type": "object", "properties": {}, "additionalProperties": False}

        r_ok = srv.handle_message(
            {"jsonrpc": "2.0", "id": "corr-42", "method": "tools/call", "params": {"name": "_test_key_leak_ok", "arguments": {}}}
        )
        self.assertEqual(r_ok["id"], "corr-42")
        self.assertNotIn(secret_a, json.dumps(r_ok))

        r_err = srv.handle_message(
            {"jsonrpc": "2.0", "id": 99, "method": "tools/call", "params": {"name": "_test_key_leak_err", "arguments": {}}}
        )
        self.assertEqual(r_err["id"], 99)
        self.assertTrue(r_err["result"]["isError"])
        self.assertNotIn(secret_a, json.dumps(r_err))

        # Unlabeled known bridge token in cma_session_gap is rejected BEFORE writing gap file
        out_buf = io.StringIO()
        with mock.patch.object(session_mod, "sync_audit_history", return_value={"synchronized": 0, "historyRoot": ""}):
            with contextlib.redirect_stdout(out_buf):
                rc = cli.main(
                    ["session", "start", "--agent", "mcp-r2-h4", "--purpose", "Verify gap redaction", "--skip-update-check", "--json"]
                )
        self.assertEqual(rc, EXIT_OK)
        paths = resolve_paths(repo=REPO_ROOT, prism=self.prism_root, shadow=self.shadow_root)
        _, active_sess = session_mod.get_active_session(paths)
        gap_dir = session_mod._session_workflow_gap_dir(paths, str(active_sess["sessionId"]))
        before_files = list(gap_dir.glob("*.json")) if gap_dir.exists() else []

        res_gap, p_gap = self._call_tool(
            srv,
            "cma_session_gap",
            {
                "task": "Verify unlabeled token check",
                "phase": "in-client",
                "expected": "No credentials stored",
                "actual": f"Observed unlabeled bridge value {VALID_TOKEN} in output",
                "attempted": ["cma_status"],
                "cma_version": "0.1.0",
                "update_status": "current",
            },
        )
        self.assertTrue(res_gap["isError"])
        self.assertEqual(p_gap["error"]["code"], "credential_in_gap")
        self.assertNotIn(VALID_TOKEN, json.dumps(res_gap))
        after_files = list(gap_dir.glob("*.json")) if gap_dir.exists() else []
        self.assertEqual(before_files, after_files, "Credential-bearing gap file was written to disk!")

        # Env-only CMA_TOKEN_FILE token (not under Prism root) is also discovered & blocked before writing gap file
        env_only_tok = "EnvOnlyBridgeToken_0123456789abcdefghijklmN"
        env_tok_path = self.tmp_root / "env-only-gap-token.txt"
        env_tok_path.write_text(env_only_tok + "\n", encoding="utf-8")
        empty_prism = self.tmp_root / "empty-prism"
        empty_prism.mkdir(parents=True, exist_ok=True)
        with mock.patch.dict(os.environ, {"CMA_TOKEN_FILE": str(env_tok_path)}, clear=False):
            self.assertIn(env_only_tok, session_mod.discover_bridge_tokens(empty_prism))
            srv_env_gap = CmaMcpServer(repo=REPO_ROOT, prism=empty_prism, shadow=self.shadow_root)
            srv_env_gap.handle_message({"jsonrpc": "2.0", "id": 0, "method": "initialize", "params": VALID_INIT_PARAMS})
            srv_env_gap.handle_message({"jsonrpc": "2.0", "method": "notifications/initialized"})
            res_eg, p_eg = self._call_tool(
                srv_env_gap,
                "cma_session_gap",
                {
                    "task": "Verify env-only CMA_TOKEN_FILE gap check",
                    "phase": "in-client",
                    "expected": "No env token stored",
                    "actual": f"Unlabeled env token {env_only_tok} in gap",
                    "attempted": ["cma_status"],
                    "cma_version": "0.1.0",
                    "update_status": "current",
                },
            )
            self.assertTrue(res_eg["isError"])
            self.assertEqual(p_eg["error"]["code"], "credential_in_gap")
            self.assertNotIn(env_only_tok, json.dumps(res_eg))
        self.assertEqual(before_files, list(gap_dir.glob("*.json")) if gap_dir.exists() else [])

    # --- R2-H5 + R2-M1 + R2-M2 + R2-M3: Cancellation, async March batches, bounded work, priority reset, strict JSON ---

    def test_r2_h5_precancelled_requests_prevent_all_side_effects_and_bound_eof(self) -> None:
        export_root = self.tmp_root / "r2-h5-exports"
        srv = self._make_server(allow_lifecycle=True, export_root=export_root)
        self.assertEqual(srv.default_instance, self.instance_id)

        pre_cancel = threading.Event()
        pre_cancel.set()
        before_reqs = len(self.state.requests)

        # Pre-cancelled cma_set_default_instance MUST NOT mutate default_instance
        r_def = srv.handle_message(
            {
                "jsonrpc": "2.0",
                "id": 1,
                "method": "tools/call",
                "params": {"name": "cma_set_default_instance", "arguments": {"instance": None}},
            },
            cancel_event=pre_cancel,
        )
        self.assertIsNone(r_def)
        self.assertEqual(srv.default_instance, self.instance_id)

        # Pre-cancelled mutating calls produce ZERO bridge requests and ZERO files
        with mock.patch.object(mcp_mod, "launch_instance") as m_launch:
            for idx, (tool_name, args) in enumerate(
                [
                    ("cma_call", {"action": "client.state"}),
                    ("cma_plan_run", {"plan": {"name": "c", "steps": [{"id": "s1", "action": "client.state"}]}}),
                    ("cma_plan_commands", {"commands": ["/say hi"]}),
                    ("cma_export", {"kind": "artifact", "artifact_id": PNG_ART_ID, "relative_path": "never.png"}),
                    ("cma_reset", {"confirm": True}),
                    ("cma_instance_launch", {"instance": self.instance_id, "confirm": True}),
                ],
                start=2,
            ):
                resp = srv.handle_message(
                    {"jsonrpc": "2.0", "id": idx, "method": "tools/call", "params": {"name": tool_name, "arguments": args}},
                    cancel_event=pre_cancel,
                )
                self.assertIsNone(resp, f"{tool_name} emitted a response despite pre-cancellation")
            m_launch.assert_not_called()
        self.assertEqual(len(self.state.requests), before_reqs)
        self.assertFalse((export_root / "never.png").exists())

        # Direct pre-side-effect check inside bridge.py (submit_action / submit_plan / run_commands_list)
        client, _ = srv._resolve_bridge_client({})
        with self.assertRaises(BridgeError) as ctx_sa:
            client.submit_action("client.state", {}, cancel_event=pre_cancel)
        self.assertEqual(ctx_sa.exception.error_code, "cancelled")
        with self.assertRaises(BridgeError) as ctx_sp:
            client.submit_plan({"name": "p", "steps": []}, cancel_event=pre_cancel)
        self.assertEqual(ctx_sp.exception.error_code, "cancelled")
        with self.assertRaises(BridgeError) as ctx_rc:
            client.run_commands_list(["/say hi"], cancel_event=pre_cancel)
        self.assertEqual(ctx_rc.exception.error_code, "cancelled")
        self.assertEqual(len(self.state.requests), before_reqs)

    def test_r2_m1_m2_async_batch_bounded_queue_duplicate_id_priority_reset_and_eof_cancel(self) -> None:
        self.state.stall_plan_event = threading.Event()
        srv = self._make_server(initialize=False)
        srv._shutdown_timeout = 0.5

        in_r, in_w = os.pipe()
        out_r, out_w = os.pipe()
        in_stream = os.fdopen(in_r, "rb", buffering=0)
        out_stream = os.fdopen(out_w, "wb", buffering=0)
        writer = os.fdopen(in_w, "wb", buffering=0)
        reader = os.fdopen(out_r, "rb", buffering=0)

        srv_thread = threading.Thread(target=srv.serve_stdio, args=(in_stream, out_stream), daemon=True)
        srv_thread.start()
        try:
            def _send(obj: Any) -> None:
                writer.write((json.dumps(obj) + "\n").encode("utf-8"))
                writer.flush()

            def _recv() -> Any:
                line = reader.readline()
                self.assertTrue(line, "Unexpected EOF on server stdout")
                return json.loads(line.decode("ascii"))

            _send({"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": VALID_INIT_PARAMS})
            self.assertEqual(_recv()["id"], 1)

            # R2-M1: Batch sent in awaiting_initialized containing [notifications/initialized, tools/call(stalled)]
            # transitions to ready and dispatches the slow tools/call asynchronously with cancellation registration!
            _send(
                [
                    {"jsonrpc": "2.0", "method": "notifications/initialized"},
                    {
                        "jsonrpc": "2.0",
                        "id": 101,
                        "method": "tools/call",
                        "params": {"name": "cma_plan_run", "arguments": {"plan": {"name": "stall-batch", "steps": [{"id": "s1", "action": "client.state"}]}}},
                    },
                    {"jsonrpc": "2.0", "id": 102, "method": "ping"},
                ]
            )
            time.sleep(0.1)
            _send({"jsonrpc": "2.0", "id": 103, "method": "ping"})
            p103 = _recv()
            self.assertEqual(p103["id"], 103)
            self.assertEqual(p103["result"], {})

            # R2-M2: Duplicate active request ID (101) rejected on BOTH single sync request AND pure-sync batch!
            _send({"jsonrpc": "2.0", "id": 101, "method": "ping"})
            dup_err = _recv()
            self.assertEqual(dup_err["error"]["code"], -32600)
            self.assertIn("Duplicate", dup_err["error"]["message"])

            _send([{"jsonrpc": "2.0", "id": 101, "method": "ping"}])
            dup_batch_err = _recv()
            self.assertIsInstance(dup_batch_err, list)
            self.assertEqual(dup_batch_err[0]["error"]["code"], -32600)
            self.assertIn("Duplicate", dup_batch_err[0]["error"]["message"])

            # Intra-batch duplicate IDs in a pure-sync batch also rejected
            _send([{"jsonrpc": "2.0", "id": 104, "method": "ping"}, {"jsonrpc": "2.0", "id": 104, "method": "ping"}])
            intra_dup = _recv()
            self.assertEqual(intra_dup[0]["id"], 104)
            self.assertEqual(intra_dup[0]["result"], {})
            self.assertEqual(intra_dup[1]["error"]["code"], -32600)

            # Cancel batch member 101 via notifications/cancelled -> batch finishes returning [ping 102]
            _send({"jsonrpc": "2.0", "method": "notifications/cancelled", "params": {"requestId": 101}})
            batch_resp = _recv()
            self.assertIsInstance(batch_resp, list)
            self.assertEqual([r["id"] for r in batch_resp], [102])

            # R2-M2: Saturate all 8 normal workers with stalled plans -> priority cma_reset STILL responds immediately!
            for wid in range(200, 208):
                _send(
                    {
                        "jsonrpc": "2.0",
                        "id": wid,
                        "method": "tools/call",
                        "params": {"name": "cma_plan_run", "arguments": {"plan": {"name": f"sat-{wid}", "steps": [{"id": "s1", "action": "client.state"}]}}},
                    }
                )
            time.sleep(0.15)
            _send(
                {
                    "jsonrpc": "2.0",
                    "id": 999,
                    "method": "tools/call",
                    "params": {"name": "cma_reset", "arguments": {"confirm": True}},
                }
            )
            reset_resp: dict[str, Any] | None = None
            seen_ids: list[Any] = []
            for _ in range(10):
                frame = _recv()
                self.assertIsInstance(frame, dict)
                seen_ids.append(frame.get("id"))
                if frame.get("id") == 999:
                    reset_resp = frame
                    break
                # Any earlier frame from 200..207 must be reset_aborted (already running) or reset_superseded
                self.assertIn(frame.get("id"), range(200, 208))
                self.assertTrue(frame["result"]["isError"])
                err_payload = json.loads(frame["result"]["content"][0]["text"])["error"]
                self.assertIn(err_payload["code"], {"reset_aborted", "reset_superseded"})
                if err_payload["code"] == "reset_aborted":
                    self.assertTrue(err_payload["details"]["sideEffectsPossible"])
                else:
                    self.assertFalse(err_payload["details"]["sideEffectsPossible"])
            self.assertIsNotNone(reset_resp, f"Did not receive priority reset response; saw {seen_ids}")
            assert reset_resp is not None
            self.assertEqual(reset_resp["id"], 999)
            self.assertFalse(reset_resp["result"]["isError"])

            # R2-H5: Closing stdin (EOF) signals active cancel events and exits within bounded shutdown time
            t0 = time.monotonic()
            writer.close()
            srv_thread.join(timeout=3.0)
            elapsed = time.monotonic() - t0
            self.assertFalse(srv_thread.is_alive(), "Server hung on EOF instead of signalling & bounding shutdown")
            self.assertLess(elapsed, 2.5)
        finally:
            if self.state.stall_plan_event is not None:
                self.state.stall_plan_event.set()
            try:
                writer.close()
            except OSError:
                pass
            srv_thread.join(timeout=3)
            in_stream.close()
            out_stream.close()
            reader.close()
            self.state.stall_plan_event = None

    def test_r2_m2_outstanding_cap_and_r2_m3_strict_json_and_textio_frame_cap(self) -> None:
        # R2-M2: Bounded outstanding work cap rejects excess requests with -32600
        gate = threading.Event()
        srv_cap = self._make_server(initialize=False)
        srv_cap.max_outstanding_requests = 2
        srv_cap._tool_handlers["_test_block"] = lambda _a: (gate.wait(timeout=2.0), srv_cap._text_tool_result({"ok": True}))[1]
        srv_cap._tool_schemas["_test_block"] = {"type": "object", "properties": {}, "additionalProperties": False}

        in_r, in_w = os.pipe()
        out_r, out_w = os.pipe()
        in_stream = os.fdopen(in_r, "rb", buffering=0)
        out_stream = os.fdopen(out_w, "wb", buffering=0)
        writer = os.fdopen(in_w, "wb", buffering=0)
        reader = os.fdopen(out_r, "rb", buffering=0)
        t = threading.Thread(target=srv_cap.serve_stdio, args=(in_stream, out_stream), daemon=True)
        t.start()
        try:
            def _send(obj: Any) -> None:
                writer.write((json.dumps(obj) + "\n").encode("utf-8"))
                writer.flush()

            def _recv() -> Any:
                return json.loads(reader.readline().decode("ascii"))

            _send({"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": VALID_INIT_PARAMS})
            self.assertEqual(_recv()["id"], 1)
            _send({"jsonrpc": "2.0", "method": "notifications/initialized"})
            _send({"jsonrpc": "2.0", "id": 10, "method": "tools/call", "params": {"name": "_test_block", "arguments": {}}})
            _send({"jsonrpc": "2.0", "id": 11, "method": "tools/call", "params": {"name": "_test_block", "arguments": {}}})
            _send({"jsonrpc": "2.0", "id": 12, "method": "tools/call", "params": {"name": "_test_block", "arguments": {}}})
            cap_err = _recv()
            self.assertEqual(cap_err["id"], 12)
            self.assertEqual(cap_err["error"]["code"], -32600)
            self.assertIn("Server busy", cap_err["error"]["message"])
            gate.set()
            r_a = _recv()
            r_b = _recv()
            self.assertEqual({r_a["id"], r_b["id"]}, {10, 11})
        finally:
            gate.set()
            writer.close()
            t.join(timeout=3)
            in_stream.close()
            out_stream.close()
            reader.close()

        # R2-M3: Malformed method types, NaN/Infinity, excessive integer digits (ValueError), RecursionError, and oversized TextIO frame ending in LF
        srv_txt = self._make_server(max_frame_bytes=8192, initialize=False)
        huge_int_frame = '{"jsonrpc":"2.0","id":6,"method":"ping","params":{"n":' + ("9" * 4500) + "}}\n"
        oversized_with_lf = '{"jsonrpc":"2.0","id":77,"method":"ping","params":{"pad":"' + ("x" * 8500) + '"}}\n'
        txt_frames = [
            json.dumps({"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": VALID_INIT_PARAMS}) + "\n",
            json.dumps({"jsonrpc": "2.0", "method": "notifications/initialized"}) + "\n",
            json.dumps({"jsonrpc": "2.0", "id": 2, "method": ["unhashable"]}) + "\n",
            json.dumps({"jsonrpc": "2.0", "id": 3, "method": {"unhashable": 1}}) + "\n",
            '{"jsonrpc":"2.0","id":4,"method":"ping","params":{"x":NaN}}\n',
            '{"jsonrpc":"2.0","id":5,"method":"ping","params":{"x":Infinity}}\n',
            huge_int_frame,
            '{"jsonrpc":"2.0","id":66,"method":"ping","params":{"trigger":"recursion"}}\n',
            oversized_with_lf,
            json.dumps({"jsonrpc": "2.0", "id": 9, "method": "ping"}) + "\n",
        ]
        orig_json_loads = mcp_mod.json.loads

        def _loads_with_recursion_probe(s: str, *args: Any, **kwargs: Any) -> Any:
            if '"trigger":"recursion"' in s:
                raise RecursionError("maximum recursion depth exceeded while decoding a JSON object")
            return orig_json_loads(s, *args, **kwargs)

        in_txt = io.StringIO("".join(txt_frames))
        out_txt = io.StringIO()
        with mock.patch.object(mcp_mod.json, "loads", side_effect=_loads_with_recursion_probe):
            rc = srv_txt.serve_stdio(stdin=in_txt, stdout=out_txt)
        self.assertEqual(rc, EXIT_OK)
        resps = [json.loads(ln) for ln in out_txt.getvalue().splitlines() if ln.strip()]
        self.assertEqual(len(resps), 9, resps)
        self.assertEqual(resps[0]["id"], 1)
        self.assertEqual(resps[1]["error"]["code"], -32600)  # list method
        self.assertEqual(resps[2]["error"]["code"], -32600)  # dict method
        self.assertEqual(resps[3]["error"]["code"], -32700)  # NaN
        self.assertEqual(resps[4]["error"]["code"], -32700)  # Infinity
        self.assertEqual(resps[5]["error"]["code"], -32700)  # >4300-digit integer ValueError
        self.assertEqual(resps[6]["error"]["code"], -32700)  # RecursionError
        self.assertEqual(resps[7]["error"]["code"], -32600)  # oversized TextIO line ending in LF
        self.assertEqual(resps[8]["id"], 9)
        self.assertEqual(resps[8]["result"], {})

    # --- R2-M4: First default export initializes canonical workspace marker cleanly ---

    def test_r2_m4_first_default_export_writes_workspace_marker_and_keeps_status_healthy(self) -> None:
        fresh_shadow = self.tmp_root / "fresh-default-shadow"
        fresh_shadow.mkdir(parents=True, exist_ok=True)
        ws_name, _ = config_mod._git_origin_identity(REPO_ROOT)
        ws_dir = fresh_shadow / ws_name
        self.assertFalse(ws_dir.exists())

        srv = self._make_server(shadow=fresh_shadow, export_root=None)
        # First default export must create workspace-identity.json BEFORE mcp-exports/
        res1, d1 = self._call_tool(
            srv,
            "cma_export",
            {"kind": "artifact", "artifact_id": PNG_ART_ID, "relative_path": "first.png"},
        )
        self.assertFalse(res1["isError"], res1)
        self.assertTrue((ws_dir / "workspace-identity.json").is_file())
        self.assertEqual(Path(d1["path"]).read_bytes(), SAMPLE_PNG)

        # Immediately following cma_status MUST succeed (no shadow_collision!)
        res_st, d_st = self._call_tool(srv, "cma_status")
        self.assertFalse(res_st["isError"], res_st)
        self.assertTrue(d_st["health"]["healthy"])

        # Second default export ALSO succeeds
        res2, d2 = self._call_tool(
            srv,
            "cma_export",
            {"kind": "artifact", "artifact_id": JSON_ART_ID, "relative_path": "second.json"},
        )
        self.assertFalse(res2["isError"], res2)
        self.assertEqual(Path(d2["path"]).read_bytes(), SAMPLE_JSON_ART)

        # Pre-existing unmarked directory STILL fails with shadow_collision
        unmarked_shadow = self.tmp_root / "unmarked-default-shadow"
        (unmarked_shadow / ws_name).mkdir(parents=True, exist_ok=True)
        srv_bad = self._make_server(shadow=unmarked_shadow, export_root=None)
        res_bad, p_bad = self._call_tool(
            srv_bad,
            "cma_export",
            {"kind": "artifact", "artifact_id": PNG_ART_ID, "relative_path": "nope.png"},
        )
        self.assertTrue(res_bad["isError"])
        self.assertEqual(p_bad["error"]["code"], "shadow_collision")

        # Concurrent first default cma_export + cma_status serialize cleanly via RLock without racing marker creation
        race_shadow = self.tmp_root / "race-default-shadow"
        race_shadow.mkdir(parents=True, exist_ok=True)
        srv_race = self._make_server(shadow=race_shadow, export_root=None)
        race_results: list[tuple[str, bool]] = []
        barrier = threading.Barrier(2)

        def _run_export() -> None:
            barrier.wait()
            r, _ = self._call_tool(
                srv_race,
                "cma_export",
                {"kind": "artifact", "artifact_id": PNG_ART_ID, "relative_path": "concurrent.png"},
            )
            race_results.append(("export", r["isError"]))

        def _run_status() -> None:
            barrier.wait()
            r, _ = self._call_tool(srv_race, "cma_status")
            race_results.append(("status", r["isError"]))

        t1 = threading.Thread(target=_run_export)
        t2 = threading.Thread(target=_run_status)
        t1.start()
        t2.start()
        t1.join(timeout=10)
        t2.join(timeout=10)
        self.assertEqual(sorted(race_results), [("export", False), ("status", False)])

    # --- R2-M5: Unified catalog resolution (direct offline golden + env-only live bridge) ---

    def test_r2_m5_catalog_tools_offline_direct_and_env_only_live_target(self) -> None:
        srv = self._make_server(default_instance=self.instance_id)
        before_reqs = len(self.state.requests)

        # offline=True goes STRAIGHT to golden protocol/*.json with ZERO live bridge requests
        res_off_l, d_off_l = self._call_tool(srv, "cma_actions_list", {"offline": True, "edition": "root-1.18.2"})
        self.assertFalse(res_off_l["isError"], res_off_l)
        self.assertEqual(d_off_l["source"], "offline")
        self.assertGreater(d_off_l["count"], 0)

        res_off_s, d_off_s = self._call_tool(
            srv,
            "cma_action_schema",
            {"action": "observe.capture", "offline": True, "edition": "root-1.18.2"},
        )
        self.assertFalse(res_off_s["isError"], res_off_s)
        self.assertEqual(d_off_s["source"], "offline")
        self.assertEqual(len(self.state.requests), before_reqs, "offline=True contacted live bridge!")

        # Env-only target (CMA_BASE_URL + CMA_TOKEN_FILE, zero discovered instances, no default_instance)
        token_file = self.tmp_root / "env-bridge-token.txt"
        token_file.write_text(VALID_TOKEN + "\n", encoding="utf-8")
        srv_env = self._make_server(default_instance=None)
        with mock.patch.object(mcp_mod, "list_instances", return_value=[]), mock.patch.dict(
            os.environ,
            {"CMA_BASE_URL": f"http://127.0.0.1:{self.port}", "CMA_TOKEN_FILE": str(token_file)},
            clear=False,
        ):
            res_live_l, d_live_l = self._call_tool(srv_env, "cma_actions_list")
            self.assertFalse(res_live_l["isError"], res_live_l)
            self.assertEqual(d_live_l["source"], "live")
            self.assertIn("observe.capture", d_live_l["actions"])

            res_live_s, d_live_s = self._call_tool(srv_env, "cma_action_schema", {"action": "client.state"})
            self.assertFalse(res_live_s["isError"], res_live_s)
            self.assertEqual(d_live_s["source"], "live")
            self.assertEqual(d_live_s["schema"]["name"], "client.state")

    # --- R2-M6: Strict observation correlation (missing IDs, digest-only match, contradictory digests) ---

    def test_r2_m6_strict_observation_correlation(self) -> None:
        export_root = self.tmp_root / "r2-m6-exports"
        srv = self._make_server(export_root=export_root)

        # 1. Missing both frameIds AND missing metadata digest -> MUST fail (both observe and export)
        self.state.latest_obs_frame_id = None
        self.state.latest_img_frame_id = None
        self.state.latest_obs_image_sha = None
        res_obs_miss, p_obs_miss = self._call_tool(srv, "cma_observe", {"include_image": True})
        self.assertTrue(res_obs_miss["isError"])
        self.assertEqual(p_obs_miss["error"]["code"], "observation_frame_mismatch")

        res_exp_miss, p_exp_miss = self._call_tool(
            srv,
            "cma_export",
            {"kind": "observation", "relative_path": "missing-corr.jpg"},
        )
        self.assertTrue(res_exp_miss["isError"])
        self.assertEqual(p_exp_miss["error"]["code"], "observation_frame_mismatch")
        self.assertFalse((export_root / "missing-corr.jpg").exists())

        # 2. Missing both frameIds BUT matching metadata image SHA-256 -> digest-only positive correlation succeeds!
        self.state.latest_obs_image_sha = self.state.latest_image_sha
        res_obs_dig, d_obs_dig = self._call_tool(srv, "cma_observe", {"include_image": True})
        self.assertFalse(res_obs_dig["isError"], res_obs_dig)
        self.assertEqual(d_obs_dig["image"]["sha256"], self.state.latest_image_sha)

        res_exp_dig, d_exp_dig = self._call_tool(
            srv,
            "cma_export",
            {"kind": "observation", "relative_path": "digest-only.jpg"},
        )
        self.assertFalse(res_exp_dig["isError"], res_exp_dig)
        self.assertEqual((export_root / "digest-only.jpg").read_bytes(), SAMPLE_JPEG)

        # 3. Contradictory caller expected_sha256 vs metadata digest (even when caller matches downloaded bytes!)
        self.state.latest_obs_frame_id = "frame-99"
        self.state.latest_img_frame_id = "frame-99"
        self.state.latest_obs_image_sha = "a" * 64  # conflicts with actual image bytes!
        res_contra1, p_contra1 = self._call_tool(
            srv,
            "cma_export",
            {
                "kind": "observation",
                "relative_path": "contra1.jpg",
                "expected_sha256": self.state.latest_image_sha,
            },
        )
        self.assertTrue(res_contra1["isError"])
        self.assertEqual(p_contra1["error"]["code"], "observation_frame_mismatch")
        self.assertFalse((export_root / "contra1.jpg").exists())

        # Caller digest conflicts with consistent metadata + image bytes
        self.state.latest_obs_image_sha = self.state.latest_image_sha
        res_contra2, p_contra2 = self._call_tool(
            srv,
            "cma_export",
            {
                "kind": "observation",
                "relative_path": "contra2.jpg",
                "expected_sha256": "b" * 64,
            },
        )
        self.assertTrue(res_contra2["isError"])
        self.assertEqual(p_contra2["error"]["code"], "sha256_mismatch")
        self.assertFalse((export_root / "contra2.jpg").exists())

    # --- R2-M7: Valid public lease handle preserved across claim -> renew -> release ---

    def test_r2_m7_lease_claim_renew_release_preserves_public_handle(self) -> None:
        srv = self._make_server()
        res_claim, d_claim = self._call_tool(srv, "cma_lease", {"operation": "claim"})
        self.assertFalse(res_claim["isError"], res_claim)
        handle = d_claim["leaseHandle"]
        self.assertRegex(handle, r"^lease-[0-9a-f]{16}$")
        self.assertNotIn(LEASE_TOKEN, json.dumps(res_claim))

        res_renew, d_renew = self._call_tool(srv, "cma_lease", {"operation": "renew", "lease_handle": handle})
        self.assertFalse(res_renew["isError"], res_renew)
        self.assertEqual(d_renew["leaseHandle"], handle)
        self.assertNotIn(LEASE_TOKEN, json.dumps(res_renew))

        # Use the exact leaseHandle returned by renew for release!
        res_rel, d_rel = self._call_tool(
            srv,
            "cma_lease",
            {"operation": "release", "lease_handle": d_renew["leaseHandle"]},
        )
        self.assertFalse(res_rel["isError"], res_rel)
        self.assertEqual(d_rel["leaseHandle"], handle)
        self.assertNotIn(LEASE_TOKEN, json.dumps(res_rel))

    # --- R2-M9: PowerShell AST parser verification on typographic apostrophes ---

    def test_r2_m9_windows_powershell_ast_parser_typographic_apostrophes(self) -> None:
        for tricky in ("Ranger\u2019s Realm", "Left\u2018Right\u2019Low\u201aHigh\u201bAscii'End"):
            quoted = mcp_mod._quote_shell_arg(tricky, windows=True)
            self.assertTrue(quoted.startswith("'") and quoted.endswith("'"))
            if config_mod.is_windows():
                cfg = build_mcp_client_config(repo=REPO_ROOT, default_instance=tricky)
                cmd_line = cfg["claudeCliCommandLine"]
                ps_script = (
                    "[Console]::InputEncoding = [Text.Encoding]::UTF8; "
                    "[Console]::OutputEncoding = [Text.Encoding]::UTF8; "
                    "$s = [Console]::In.ReadToEnd(); "
                    "$t = $null; $e = $null; "
                    "$a = [System.Management.Automation.Language.Parser]::ParseInput($s, [ref]$t, [ref]$e); "
                    "$el = $a.EndBlock.Statements[0].PipelineElements[0].CommandElements[-1]; "
                    "Write-Output ($e.Count.ToString() + '|' + $el.Value)"
                )
                proc = subprocess.run(
                    ["powershell", "-NoProfile", "-NonInteractive", "-Command", ps_script],
                    input=cmd_line.encode("utf-8"),
                    capture_output=True,
                    timeout=15,
                    check=False,
                )
                self.assertEqual(proc.returncode, 0, proc.stderr.decode("utf-8", errors="replace"))
                err_count, parsed_val = proc.stdout.decode("utf-8").strip().split("|", 1)
                self.assertEqual(err_count, "0", f"PowerShell parse error on {cmd_line!r}")
                self.assertEqual(parsed_val, f"--default-instance={tricky}")

    # --- R2-M10 + Python 3.14 HTTPError.close() hygiene ---

    def test_r2_m10_cli_64mib_limit_mcp_32mib_default_and_http_error_close(self) -> None:
        self.assertEqual(bridge_mod.DEFAULT_MAX_DOWNLOAD_BYTES, 64 * 1024 * 1024)
        self.assertEqual(mcp_mod.DEFAULT_MCP_MAX_DOWNLOAD_BYTES, 32 * 1024 * 1024)

        client, _ = self._make_server()._resolve_bridge_client({})
        forty_mib = 40 * 1024 * 1024
        sixty_five_mib = 65 * 1024 * 1024

        # Synthetic reader with matching 40 MiB body: allowed by CLI 64 MiB default, rejected by MCP 32 MiB default
        class _SyntheticZeroReader:
            def __init__(self, remaining: int) -> None:
                self._remaining = remaining

            def read(self, n: int = -1) -> bytes:
                if self._remaining <= 0:
                    return b""
                take = self._remaining if n < 0 else min(self._remaining, n)
                self._remaining -= take
                return b"\x00" * take

        data_40 = client._read_bounded(
            _SyntheticZeroReader(forty_mib),
            bridge_mod.DEFAULT_MAX_DOWNLOAD_BYTES,
            headers={"content-length": str(forty_mib)},
            label="cli-40mib",
        )
        self.assertEqual(len(data_40), forty_mib)

        with self.assertRaises(BridgeError) as ctx_cli_over:
            client._read_bounded(
                _SyntheticZeroReader(sixty_five_mib),
                bridge_mod.DEFAULT_MAX_DOWNLOAD_BYTES,
                headers={"content-length": str(sixty_five_mib)},
                label="cli-65mib",
            )
        self.assertEqual(ctx_cli_over.exception.error_code, "response_too_large")

        with self.assertRaises(BridgeError) as ctx_mcp_over:
            client._read_bounded(
                _SyntheticZeroReader(forty_mib),
                mcp_mod.DEFAULT_MCP_MAX_DOWNLOAD_BYTES,
                headers={"content-length": str(forty_mib)},
                label="mcp-40mib",
            )
        self.assertEqual(ctx_mcp_over.exception.error_code, "response_too_large")

        # Spy HTTPError.close() in BOTH _request_raw and _stream_get_to_temp
        import urllib.error

        def _make_spy_http_error() -> tuple[urllib.error.HTTPError, list[bool]]:
            closed: list[bool] = []
            fp = io.BytesIO(b'{"error":"fail","message":"boom"}')
            err = urllib.error.HTTPError("http://127.0.0.1:47653/v1/health", 500, "ERR", {}, fp)  # type: ignore[arg-type]
            orig_close = err.close

            def _spy_close() -> None:
                closed.append(True)
                orig_close()

            err.close = _spy_close  # type: ignore[method-assign]
            return err, closed

        err1, closed1 = _make_spy_http_error()
        with mock.patch.object(client._opener, "open", side_effect=err1):
            with self.assertRaises(BridgeError):
                client._request_raw("GET", "/v1/health")
        self.assertEqual(closed1, [True], "_request_raw did not close HTTPError")

        err2, closed2 = _make_spy_http_error()
        with mock.patch.object(client._opener, "open", side_effect=err2):
            with self.assertRaises(BridgeError):
                client._stream_get_to_temp("/v1/artifacts/test", temp_dir=self.tmp_root)
        self.assertEqual(closed2, [True], "_stream_get_to_temp did not close HTTPError")

    # --- R2-L3: repo_not_found error code distinct from explicit invalid --repo ---

    def test_r2_l3_repo_not_found_error_code_distinct_from_explicit_invalid_repo(self) -> None:
        # Explicit invalid --repo raises invalid_usage (NOT repo_not_found)
        with self.assertRaises(UsageError) as ctx_exp:
            config_mod.resolve_repo_root(self.tmp_root / "not-a-repo")
        self.assertEqual(ctx_exp.exception.error_code, "invalid_usage")

        # Exhausting repository discovery raises repo_not_found
        empty_cwd = self.tmp_root / "isolated-cwd"
        empty_cwd.mkdir(parents=True, exist_ok=True)
        with mock.patch.dict(os.environ, {"CMA_REPO_ROOT": "", "CMA_ROOT": ""}, clear=False), mock.patch.object(
            config_mod, "is_cma_repo_root", return_value=False
        ), mock.patch.object(config_mod, "load_cli_config", return_value={}), mock.patch.object(
            config_mod, "_legacy_state_paths", return_value=[]
        ):
            with self.assertRaises(UsageError) as ctx_miss:
                config_mod.resolve_repo_root(None)
        self.assertEqual(ctx_miss.exception.error_code, "repo_not_found")

    # --- R3-H1 + R3-M4: Handle-bound export pinning, fail-closed cleanup, and verification error retraction ---

    def test_r3_h1_m4_handle_bound_export_pinning_fail_closed_cleanup_and_verify_error_retraction(self) -> None:
        exp_root = self.tmp_root / "r3-h1-exports"
        exp_root.mkdir(parents=True, exist_ok=True)
        dest = exp_root / "nested" / "out.png"

        # 1. Verify OS-enforced parent handle is held open across operations.
        with bridge_mod._prepare_pinned_export_parent(dest, export_root=exp_root) as handle:
            self.assertTrue(handle.is_open)
            if config_mod.is_windows():
                self.assertIsNotNone(handle.win_handle)
                # Windows kernel MUST block renaming the pinned directory while the handle is open!
                with self.assertRaises(OSError):
                    os.rename(str(dest.parent), str(exp_root / "nested_renamed"))
            else:
                self.assertIsNotNone(handle.dir_fd)

        # After closing the handle, directory rename succeeds again (confirming no leaked handle).
        renamed = exp_root / "nested_after_close"
        os.rename(str(dest.parent), str(renamed))
        os.rename(str(renamed), str(dest.parent))

        # On POSIX, also spy on handle-relative dir_fd hooks across stream + commit!
        if bridge_mod._supports_posix_dir_fd():
            seen_ops: list[tuple[str, int]] = []

            def _spy_open_at(name: str, flags: int, mode: int, *, dir_fd: int) -> int:
                seen_ops.append(("open_at", dir_fd))
                return os.open(name, flags, mode, dir_fd=dir_fd)

            def _spy_stat_at(name: str, *, dir_fd: int) -> os.stat_result:
                seen_ops.append(("stat_at", dir_fd))
                return os.stat(name, dir_fd=dir_fd, follow_symlinks=False)

            def _spy_link_at(src: str, dst: str, *, src_dir_fd: int, dst_dir_fd: int) -> None:
                seen_ops.append(("link_at", src_dir_fd))
                os.link(src, dst, src_dir_fd=src_dir_fd, dst_dir_fd=dst_dir_fd, follow_symlinks=False)

            def _spy_unlink_at(name: str, *, dir_fd: int) -> None:
                seen_ops.append(("unlink_at", dir_fd))
                os.unlink(name, dir_fd=dir_fd)

            spy_fs = bridge_mod._ExportFs(
                open_at=_spy_open_at,
                stat_at=_spy_stat_at,
                link_at=_spy_link_at,
                unlink_at=_spy_unlink_at,
            )
            client, _ = self._make_server()._resolve_bridge_client({})
            client.stream_artifact_to_file(PNG_ART_ID, dest, export_root=exp_root, fs=spy_fs)
            op_names = {op for op, _ in seen_ops}
            self.assertTrue({"open_at", "stat_at", "link_at", "unlink_at"}.issubset(op_names), seen_ops)
            self.assertEqual(dest.read_bytes(), SAMPLE_PNG)
            dest.unlink()

        # 2. Fail-closed cleanup: NEVER unlink when expected_file_id is None!
        orphan = dest.parent / "keep-me.tmp"
        orphan.write_bytes(b"precious")
        parent_st = os.lstat(dest.parent)
        parent_id = (int(parent_st.st_dev), int(parent_st.st_ino))
        self.assertFalse(
            bridge_mod._safe_unlink_owned_file(orphan, expected_file_id=None, expected_parent_id=parent_id)
        )
        self.assertTrue(orphan.is_file(), "Fail-closed cleanup unlinked a file with no expected_file_id!")
        orphan.unlink()

        # 3. R3-M4: Verification OSError retracts OUR published file (allowing clean create-new retry)...
        dest_err = dest.parent / "verify-io-err.png"
        tmp_err = dest.parent / ".cma-verify-err.tmp"
        tmp_err.write_bytes(SAMPLE_PNG)

        def _boom_sha(_path: Path) -> str:
            raise OSError("injected post-write read error")

        with self.assertRaises(OSError):
            bridge_mod._commit_verified_temp_file(
                tmp_err,
                dest_err,
                expected_sha256=_sha256(SAMPLE_PNG),
                overwrite=False,
                export_root=exp_root,
                sha256_fn=_boom_sha,
            )
        self.assertFalse(dest_err.exists(), "Verification OSError left an unverified published file behind!")

        # ...while preserving a foreign replacement file if another process swapped `dest` before the OSError!
        dest_foreign = dest.parent / "verify-io-err-foreign.png"
        tmp_foreign = dest.parent / ".cma-verify-foreign.tmp"
        tmp_foreign.write_bytes(SAMPLE_PNG)

        def _swap_then_boom(path: Path) -> str:
            # Create the replacement BEFORE replacing `path` so ext4/tmpfs cannot reuse the freed inode.
            foreign = path.parent / ".cma-foreign-boom.tmp"
            foreign.write_bytes(b"FOREIGN_OWNER_BYTES")
            os.replace(str(foreign), str(path))
            raise OSError("read error after foreign swap")

        with self.assertRaises(OSError):
            bridge_mod._commit_verified_temp_file(
                tmp_foreign,
                dest_foreign,
                expected_sha256=_sha256(SAMPLE_PNG),
                overwrite=False,
                export_root=exp_root,
                sha256_fn=_swap_then_boom,
            )
        self.assertTrue(dest_foreign.is_file(), "Retraction unlinked a foreign file after verification OSError!")
        self.assertEqual(dest_foreign.read_bytes(), b"FOREIGN_OWNER_BYTES")

    # --- R3-H2: Cancellation propagates into 429 retry backoff and lifecycle steps ---

    def test_r3_h2_cancellation_propagates_to_429_backoff_and_lifecycle_steps(self) -> None:
        import urllib.error

        client, _ = self._make_server()._resolve_bridge_client({})
        post_attempts = [0]
        cancel_ev = threading.Event()

        def _always_429(_req: Any, timeout: float | None = None) -> Any:
            post_attempts[0] += 1
            hdrs = {"Retry-After": "30"}
            fp = io.BytesIO(b'{"error":"rate_limited","message":"slow down"}')
            raise urllib.error.HTTPError("http://127.0.0.1:47653/v1/plans", 429, "Too Many Requests", hdrs, fp)  # type: ignore[arg-type]

        timer = threading.Timer(0.08, cancel_ev.set)
        timer.start()
        t0 = time.monotonic()
        try:
            with mock.patch.object(client._opener, "open", side_effect=_always_429):
                with self.assertRaises(BridgeError) as ctx_429:
                    client.submit_plan(
                        {"name": "p429", "steps": [{"id": "s1", "action": "client.state"}]},
                        retry_429=True,
                        rate_limit_delay=30.0,
                        cancel_event=cancel_ev,
                    )
        finally:
            timer.cancel()
        elapsed = time.monotonic() - t0
        self.assertEqual(ctx_429.exception.error_code, "cancelled")
        self.assertEqual(post_attempts[0], 1, "Cancelled plan retried POST after 429!")
        self.assertLess(elapsed, 1.0, f"429 backoff was not interruptible (elapsed={elapsed:.2f}s)")

        # Lifecycle step cancellation in _ready_instance: cancel between observation check and enter_world
        ready_cancel = threading.Event()
        step_calls: list[str] = []

        class _FakeClient:
            socket_timeout = 5.0

            def call_action(self, action: str, arguments: dict[str, Any], **_kw: Any) -> dict[str, Any]:
                step_calls.append(action)
                if action == "observe.capture":
                    ready_cancel.set()
                return {"status": "SUCCEEDED", "message": "ok", "data": {}}

            def latest_observation(self) -> dict[str, Any]:
                return {"player": {"present": False}}

        inst_rec = instance_mod.resolve_instance(self.instance_id, self.prism_root, self.shadow_root / config_mod._git_origin_identity(REPO_ROOT)[0])
        with mock.patch.object(
            instance_mod,
            "_probe_instance_bridge",
            return_value=(mock.MagicMock(), _FakeClient(), {"healthy": True}),
        ):
            with self.assertRaises(BridgeError) as ctx_ready:
                instance_mod._ready_instance(
                    inst_rec,
                    prism_root=self.prism_root,
                    timeout_seconds=30,
                    cancel_event=ready_cancel,
                )
        self.assertEqual(ctx_ready.exception.error_code, "cancelled")
        self.assertEqual(step_calls, ["observe.capture"], f"Later world-entry action ran after cancel: {step_calls}")

        # Lifecycle step cancellation in quit_instance: cancel between bridge quit failure and WM_CLOSE fallback
        quit_cancel = threading.Event()
        fake_inst = dict(inst_rec)
        fake_inst["running"] = True
        fake_inst["pid"] = os.getpid()
        fake_inst["processStartTimeUtc"] = ""

        class _LiveInfo:
            name = "javaw.exe"
            start_time_utc = None

        def _fail_bridge_then_cancel(*_a: Any, **_kw: Any) -> Any:
            quit_cancel.set()
            raise BridgeError("bridge unreachable", code="bridge_unreachable")

        with mock.patch.object(instance_mod, "get_live_pid_info", return_value=_LiveInfo()), mock.patch.object(
            instance_mod, "is_same_process_alive", return_value=True
        ), mock.patch.object(
            instance_mod, "_open_bridge_client", side_effect=_fail_bridge_then_cancel
        ), mock.patch.object(
            instance_mod, "close_main_window"
        ) as m_wm_close:
            with self.assertRaises(BridgeError) as ctx_quit:
                instance_mod.quit_instance(
                    fake_inst,  # type: ignore[arg-type]
                    prism_root=self.prism_root,
                    timeout_seconds=10,
                    cancel_event=quit_cancel,
                )
        self.assertEqual(ctx_quit.exception.error_code, "cancelled")
        m_wm_close.assert_not_called()

    # --- R3-H3: Per-target reset barrier invalidates older queued mutations while keeping stdin open ---

    def test_r3_h3_per_target_reset_barrier_invalidates_older_queued_mutations(self) -> None:
        srv = self._make_server(initialize=False)
        # Single ordinary worker so queued mutations wait deterministically while blocker holds the worker.
        srv.max_outstanding_requests = 8
        blocker_started = threading.Event()
        release_blocker = threading.Event()
        events_log: list[tuple[str, str]] = []
        log_lock = threading.Lock()

        def _inert_block(_args: dict[str, Any]) -> dict[str, Any]:
            blocker_started.set()
            release_blocker.wait(timeout=5.0)
            return srv._text_tool_result({"blocked": "released"})

        def _inert_arm(args: dict[str, Any]) -> dict[str, Any]:
            inst = str(args.get("instance") or "")
            with log_lock:
                events_log.append(("arm", inst))
            return srv._text_tool_result({"armed": True, "instance": inst})

        def _inert_reset(args: dict[str, Any]) -> dict[str, Any]:
            inst = str(args.get("instance") or "")
            srv._apply_reset_barrier([inst], reset_seq=getattr(srv._tls, "allocated_reset_seq", None))
            with log_lock:
                events_log.append(("reset", inst))
            return srv._text_tool_result({"reset": True, "instance": inst})

        srv._tool_handlers["_test_hold"] = _inert_block
        srv._tool_schemas["_test_hold"] = {"type": "object", "properties": {}, "additionalProperties": False}
        srv._tool_handlers["cma_auth_arm"] = _inert_arm
        srv._tool_handlers["cma_reset"] = _inert_reset

        in_r, in_w = os.pipe()
        out_r, out_w = os.pipe()
        in_stream = os.fdopen(in_r, "rb", buffering=0)
        out_stream = os.fdopen(out_w, "wb", buffering=0)
        writer = os.fdopen(in_w, "wb", buffering=0)
        reader = os.fdopen(out_r, "rb", buffering=0)

        with mock.patch.object(mcp_mod, "_MAX_STDIO_WORKERS", 1):
            t = threading.Thread(target=srv.serve_stdio, args=(in_stream, out_stream), daemon=True)
            t.start()

            def _send(obj: Any) -> None:
                writer.write((json.dumps(obj) + "\n").encode("utf-8"))
                writer.flush()

            def _recv() -> Any:
                raw = reader.readline()
                self.assertTrue(raw, "Unexpected EOF from MCP server")
                return json.loads(raw.decode("utf-8"))

            try:
                _send({"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": VALID_INIT_PARAMS})
                _recv()
                _send({"jsonrpc": "2.0", "method": "notifications/initialized"})

                # 1. Occupy the sole ordinary worker.
                _send({"jsonrpc": "2.0", "id": 10, "method": "tools/call", "params": {"name": "_test_hold", "arguments": {}}})
                self.assertTrue(blocker_started.wait(timeout=2.0))

                # 2. Queue an older arm on target 'alpha' and an independent arm on target 'beta'.
                _send({"jsonrpc": "2.0", "id": 11, "method": "tools/call", "params": {"name": "cma_auth_arm", "arguments": {"action": "arm", "instance": "alpha"}}})
                _send({"jsonrpc": "2.0", "id": 12, "method": "tools/call", "params": {"name": "cma_auth_arm", "arguments": {"action": "arm", "instance": "beta"}}})
                time.sleep(0.05)

                # 3. Priority reset on 'alpha' while keeping stdin OPEN!
                _send({"jsonrpc": "2.0", "id": 13, "method": "tools/call", "params": {"name": "cma_reset", "arguments": {"confirm": True, "instance": "alpha"}}})

                # 4. Collect both the reset response (id 13) and invalidated older arm (id 11) BEFORE releasing blocker!
                early: dict[int, Any] = {}
                for _ in range(2):
                    r = _recv()
                    early[r["id"]] = r
                self.assertIn(13, early)
                self.assertFalse(early[13]["result"]["isError"])
                self.assertIn(11, early)
                self.assertTrue(early[11]["result"]["isError"])
                self.assertEqual(json.loads(early[11]["result"]["content"][0]["text"])["error"]["code"], "reset_superseded")

                # 5. Now submit a LATER arm on 'alpha' AFTER reset and release the blocker (stdin STILL open!).
                _send({"jsonrpc": "2.0", "id": 14, "method": "tools/call", "params": {"name": "cma_auth_arm", "arguments": {"action": "arm", "instance": "alpha"}}})
                release_blocker.set()

                later: dict[int, Any] = {}
                for _ in range(3):
                    r = _recv()
                    later[r["id"]] = r
                self.assertFalse(later[10]["result"]["isError"])
                self.assertFalse(later[12]["result"]["isError"])
                self.assertFalse(later[14]["result"]["isError"])

                # Older alpha arm NEVER ran; reset ran first, then beta arm + later alpha arm ran!
                self.assertEqual(events_log[0], ("reset", "alpha"))
                self.assertEqual(events_log.count(("arm", "alpha")), 1)
                self.assertEqual(events_log.count(("arm", "beta")), 1)
            finally:
                release_blocker.set()
                try:
                    writer.close()
                except OSError:
                    pass
                t.join(timeout=3.0)
                in_stream.close()
                out_stream.close()
                reader.close()

    # --- R3-H4: Unified credential-file symlink policy across bridge auth and redaction ---

    def test_r3_h4_unified_credential_symlink_policy(self) -> None:
        real_tok_file = self.tmp_root / "real-bridge-token.txt"
        synth_tok = "R3H4SynthT0k3n_AbCdEfGhIjKlMnOpQrStUvWxYz99"
        real_tok_file.write_text(synth_tok + "\n", encoding="utf-8")

        # Ordinary file is accepted by bridge.load_bridge_token AND discovered by session.discover_bridge_tokens.
        self.assertEqual(bridge_mod.load_bridge_token(real_tok_file), synth_tok)
        with mock.patch.dict(os.environ, {"CMA_TOKEN_FILE": str(real_tok_file)}, clear=False):
            discovered = session_mod.discover_bridge_tokens(self.prism_root)
            self.assertIn(synth_tok, discovered)

        # Symlink / reparse point MUST be refused consistently by BOTH bridge.load_bridge_token and session.discover_bridge_tokens!
        sym_tok_file = self.tmp_root / "sym-bridge-token.txt"
        real_symlink_created = False
        try:
            os.symlink(str(real_tok_file), str(sym_tok_file))
            real_symlink_created = True
        except (OSError, NotImplementedError):
            real_symlink_created = False

        if real_symlink_created:
            with self.assertRaises(SafetyError) as ctx_sym:
                bridge_mod.load_bridge_token(sym_tok_file)
            self.assertEqual(ctx_sym.exception.error_code, "reparse_point_rejected")
            with mock.patch.dict(os.environ, {"CMA_TOKEN_FILE": str(sym_tok_file)}, clear=False):
                self.assertNotIn(synth_tok, session_mod.discover_bridge_tokens(self.prism_root))
        else:
            # Even when Windows lacks SeCreateSymbolicLinkPrivilege, verify via is_reparse_or_symlink mock
            with mock.patch.object(config_mod, "is_reparse_or_symlink", side_effect=lambda p: Path(p) == real_tok_file):
                with self.assertRaises(SafetyError) as ctx_mock_sym:
                    bridge_mod.load_bridge_token(real_tok_file)
                self.assertEqual(ctx_mock_sym.exception.error_code, "reparse_point_rejected")
                with mock.patch.dict(os.environ, {"CMA_TOKEN_FILE": str(real_tok_file)}, clear=False):
                    self.assertNotIn(synth_tok, session_mod.discover_bridge_tokens(self.prism_root))

    # --- R3-M1: Bounded real subprocess exit on EOF ---

    def test_r3_m1_eof_bounded_subprocess_exit(self) -> None:
        script = (
            "import sys, time\n"
            f"sys.path.insert(0, {str(REPO_ROOT)!r})\n"
            "from cma_cli.mcp_server import CmaMcpServer\n"
            "srv = CmaMcpServer(shutdown_timeout=0.05)\n"
            "def _stuck(_args):\n"
            "    sys.stderr.write('STARTED\\n'); sys.stderr.flush()\n"
            "    time.sleep(1.5)\n"
            "    return srv._text_tool_result({'done': True})\n"
            "srv._tool_handlers['_stuck'] = _stuck\n"
            "srv._tool_schemas['_stuck'] = {'type': 'object', 'properties': {}, 'additionalProperties': False}\n"
            "sys.exit(srv.serve_stdio())\n"
        )
        proc = subprocess.Popen(
            [sys.executable, "-B", "-c", script],
            stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
        )
        assert proc.stdin is not None and proc.stdout is not None and proc.stderr is not None
        try:
            proc.stdin.write((json.dumps({"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": VALID_INIT_PARAMS}) + "\n").encode("utf-8"))
            proc.stdin.flush()
            init_line = proc.stdout.readline()
            self.assertTrue(init_line)
            proc.stdin.write((json.dumps({"jsonrpc": "2.0", "method": "notifications/initialized"}) + "\n").encode("utf-8"))
            proc.stdin.write((json.dumps({"jsonrpc": "2.0", "id": 2, "method": "tools/call", "params": {"name": "_stuck", "arguments": {}}}) + "\n").encode("utf-8"))
            proc.stdin.flush()
            started = proc.stderr.readline().decode("utf-8", errors="replace").strip()
            self.assertEqual(started, "STARTED")

            t0 = time.monotonic()
            proc.stdin.close()
            rc = proc.wait(timeout=3.0)
            elapsed = time.monotonic() - t0
            self.assertEqual(rc, 0)
            self.assertLess(elapsed, 0.5, f"Subprocess hung at interpreter shutdown after EOF (elapsed={elapsed:.2f}s)")
        finally:
            if proc.poll() is None:
                proc.kill()
                proc.wait(timeout=2.0)
            proc.stdout.close()
            proc.stderr.close()

    # --- R3-M2 + R3-M3: Batch ID reservation through delivery, physical queue bound, and batch budgets ---

    def test_r3_m2_m3_batch_id_reservation_physical_queue_bound_and_batch_budgets(self) -> None:
        gate = threading.Event()
        started = threading.Event()
        srv = self._make_server(initialize=False)
        srv.max_outstanding_requests = 2
        srv.max_batch_size = 3
        srv.max_batch_response_bytes = 260

        def _slow_tool(_a: dict[str, Any]) -> dict[str, Any]:
            started.set()
            gate.wait(timeout=5.0)
            return srv._text_tool_result({"ok": True})

        def _big_tool(_a: dict[str, Any]) -> dict[str, Any]:
            return srv._text_tool_result({"blob": "x" * 200})

        srv._tool_handlers["_slow"] = _slow_tool
        srv._tool_schemas["_slow"] = {"type": "object", "properties": {}, "additionalProperties": False}
        srv._tool_handlers["_big"] = _big_tool
        srv._tool_schemas["_big"] = {"type": "object", "properties": {}, "additionalProperties": False}

        in_r, in_w = os.pipe()
        out_r, out_w = os.pipe()
        in_stream = os.fdopen(in_r, "rb", buffering=0)
        out_stream = os.fdopen(out_w, "wb", buffering=0)
        writer = os.fdopen(in_w, "wb", buffering=0)
        reader = os.fdopen(out_r, "rb", buffering=0)

        with mock.patch.object(mcp_mod, "_MAX_STDIO_WORKERS", 1):
            t = threading.Thread(target=srv.serve_stdio, args=(in_stream, out_stream), daemon=True)
            t.start()

            def _send(obj: Any) -> None:
                writer.write((json.dumps(obj) + "\n").encode("utf-8"))
                writer.flush()

            def _recv() -> Any:
                raw = reader.readline()
                self.assertTrue(raw)
                return json.loads(raw.decode("utf-8"))

            try:
                _send({"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": VALID_INIT_PARAMS})
                _recv()
                _send({"jsonrpc": "2.0", "method": "notifications/initialized"})

                # R3-M2: Pending batch [ping 11, slow 12] MUST reject intervening ping 11 until batch finishes!
                _send(
                    [
                        {"jsonrpc": "2.0", "id": 11, "method": "ping"},
                        {"jsonrpc": "2.0", "id": 12, "method": "tools/call", "params": {"name": "_slow", "arguments": {}}},
                    ]
                )
                self.assertTrue(started.wait(timeout=2.0))
                _send({"jsonrpc": "2.0", "id": 11, "method": "ping"})
                dup_err = _recv()
                self.assertEqual(dup_err["error"]["code"], -32600)
                self.assertIn("Duplicate", dup_err["error"]["message"])

                # R3-M3: Physical queue bound (max_outstanding_requests=2, 1 running + 1 queued)
                _send({"jsonrpc": "2.0", "id": 13, "method": "tools/call", "params": {"name": "_slow", "arguments": {}}})
                time.sleep(0.05)
                assert srv._last_work_pool is not None
                self.assertEqual(srv._last_work_pool.physical_occupancy(), 2)
                # 3rd concurrent item MUST be rejected with -32600 busy!
                _send({"jsonrpc": "2.0", "id": 14, "method": "tools/call", "params": {"name": "_slow", "arguments": {}}})
                busy_err = _recv()
                self.assertEqual(busy_err["id"], 14)
                self.assertEqual(busy_err["error"]["code"], -32600)

                # Cancelling queued item 13 physically removes it from the queue immediately!
                _send({"jsonrpc": "2.0", "method": "notifications/cancelled", "params": {"requestId": 13}})
                deadline = time.monotonic() + 1.0
                while srv._last_work_pool.physical_occupancy() != 1 and time.monotonic() < deadline:
                    time.sleep(0.01)
                self.assertEqual(srv._last_work_pool.physical_occupancy(), 1)
                self.assertEqual(srv._last_work_pool.queued_count(), 0)

                # Release batch member 12 -> aggregate [11, 12] delivered -> ping 11 now succeeds!
                gate.set()
                batch_resp = _recv()
                self.assertIsInstance(batch_resp, list)
                self.assertEqual([r["id"] for r in batch_resp], [11, 12])
                _send({"jsonrpc": "2.0", "id": 11, "method": "ping"})
                ok_11 = _recv()
                self.assertEqual(ok_11["id"], 11)
                self.assertEqual(ok_11["result"], {})

                # R3-M3: max_batch_size cap (3) rejects batch of 4 with -32600
                _send([{"jsonrpc": "2.0", "id": 20 + i, "method": "ping"} for i in range(4)])
                too_many = _recv()
                self.assertEqual(too_many["error"]["code"], -32600)

                # R3-M3: max_batch_response_bytes cap (260) rejects oversized aggregate with -32603
                _send(
                    [
                        {"jsonrpc": "2.0", "id": 30, "method": "tools/call", "params": {"name": "_big", "arguments": {}}},
                        {"jsonrpc": "2.0", "id": 31, "method": "tools/call", "params": {"name": "_big", "arguments": {}}},
                    ]
                )
                over_bytes = _recv()
                self.assertEqual(over_bytes["error"]["code"], -32603)
                # IDs 30 & 31 were cleanly released after overflow rejection!
                _send({"jsonrpc": "2.0", "id": 30, "method": "ping"})
                self.assertEqual(_recv()["id"], 30)
            finally:
                gate.set()
                try:
                    writer.close()
                except OSError:
                    pass
                t.join(timeout=3.0)
                in_stream.close()
                out_stream.close()
                reader.close()

    # --- R3-M5: Atomic fresh shadow workspace initialization ---

    def test_r3_m5_atomic_shadow_workspace_initialization(self) -> None:
        fresh_shadow = self.tmp_root / "r3-m5-atomic-shadow"
        fresh_shadow.mkdir(parents=True, exist_ok=True)
        ws_name, _ = config_mod._git_origin_identity(REPO_ROOT)
        ws_dir = fresh_shadow / ws_name

        marker_started = threading.Event()
        release_marker = threading.Event()
        orig_atomic_write = config_mod.atomic_write_text

        def _paused_atomic_write(path: Path, text: str) -> None:
            if path.name == "workspace-identity.json":
                marker_started.set()
                release_marker.wait(timeout=5.0)
            orig_atomic_write(path, text)

        srv = self._make_server(shadow=fresh_shadow, export_root=None)
        export_out: list[dict[str, Any]] = []

        def _do_export() -> None:
            r, _ = self._call_tool(
                srv,
                "cma_export",
                {"kind": "artifact", "artifact_id": PNG_ART_ID, "relative_path": "atomic.png"},
            )
            export_out.append(r)

        with mock.patch.object(config_mod, "atomic_write_text", side_effect=_paused_atomic_write):
            th = threading.Thread(target=_do_export, daemon=True)
            th.start()
            self.assertTrue(marker_started.wait(timeout=3.0))
            # While marker write is paused, final ws_dir MUST NOT exist yet, so cma_session_status NEVER sees shadow_collision!
            self.assertFalse(ws_dir.exists(), "Unmarked final shadow workspace directory became visible during init!")
            res_st, d_st = self._call_tool(srv, "cma_session_status")
            self.assertFalse(res_st["isError"], f"Concurrent cma_session_status failed during init: {d_st}")
            release_marker.set()
            th.join(timeout=5.0)

        self.assertEqual(len(export_out), 1)
        self.assertFalse(export_out[0]["isError"], export_out[0])
        self.assertTrue((ws_dir / "workspace-identity.json").is_file())

        # Interrupted initializer MUST NOT leave an unmarked final directory or leftover staging dir!
        abort_shadow = self.tmp_root / "r3-m5-abort-shadow"
        abort_shadow.mkdir(parents=True, exist_ok=True)
        with mock.patch.object(config_mod, "atomic_write_text", side_effect=OSError("disk full")):
            with self.assertRaises(OSError):
                config_mod.resolve_shadow_workspace(REPO_ROOT, shadow_root=abort_shadow, ensure=True)
        self.assertFalse((abort_shadow / ws_name).exists())
        self.assertEqual(list(abort_shadow.glob(".cma-ws-init-*")), [])

    # --- R3-M6: Offline edition inference propagates invalid explicit targets ---

    def test_r3_m6_offline_edition_inference_propagates_invalid_targets(self) -> None:
        srv = self._make_server()
        # 1. Missing explicit instance raises instance_not_found instead of silently substituting root-1.18.2!
        res_miss, p_miss = self._call_tool(srv, "cma_actions_list", {"offline": True, "instance": "definitely-missing-inst"})
        self.assertTrue(res_miss["isError"])
        self.assertEqual(p_miss["error"]["code"], "instance_not_found")

        # 2. Valid instance with unsupported MC version raises unsupported_edition asking for explicit edition!
        unsupported_dir = self.prism_root / "instances" / "legacy-1.12.2"
        (unsupported_dir / "minecraft").mkdir(parents=True, exist_ok=True)
        (unsupported_dir / "instance.cfg").write_text("[General]\nname=Legacy 1.12.2\n", encoding="utf-8")
        (unsupported_dir / "mmc-pack.json").write_text(
            json.dumps({"components": [{"uid": "net.minecraft", "version": "1.12.2"}]}),
            encoding="utf-8",
        )
        res_unsup, p_unsup = self._call_tool(srv, "cma_actions_list", {"offline": True, "instance": "legacy-1.12.2"})
        self.assertTrue(res_unsup["isError"])
        self.assertEqual(p_unsup["error"]["code"], "unsupported_edition")

        # 3. Omitting instance + edition still defaults to DEFAULT_OFFLINE_EDITION (root-1.18.2).
        res_def, d_def = self._call_tool(srv, "cma_actions_list", {"offline": True})
        self.assertFalse(res_def["isError"], res_def)
        self.assertEqual(d_def["edition"], actions_mod.DEFAULT_OFFLINE_EDITION)

    # --- R3-M7: Observation digest-only match and multi-field digest conflict detection ---

    def test_r3_m7_observation_digest_only_match_and_conflicting_metadata_digests(self) -> None:
        srv = self._make_server()
        img_sha = _sha256(SAMPLE_JPEG)
        other_sha = "b" * 64

        # 1. Valid digest match with only image-side frameId (obs omits frameId) MUST SUCCEED on both observe & export!
        orig_obs_frame = self.state.latest_obs_frame_id
        orig_img_frame = self.state.latest_img_frame_id
        orig_obs_sha = self.state.latest_obs_image_sha
        orig_obs_extra = dict(self.state.latest_obs_extra)
        try:
            self.state.latest_obs_frame_id = None
            self.state.latest_img_frame_id = 77
            self.state.latest_obs_image_sha = img_sha
            self.state.latest_obs_extra = {}

            res_obs, d_obs = self._call_tool(srv, "cma_observe", {"include_image": True})
            self.assertFalse(res_obs["isError"], res_obs)
            self.assertEqual(d_obs["image"]["sha256"], img_sha)

            res_exp, d_exp = self._call_tool(
                srv,
                "cma_export",
                {"kind": "observation", "relative_path": "r3-m7-digest-only.jpg"},
            )
            self.assertFalse(res_exp["isError"], res_exp)
            self.assertEqual(Path(d_exp["export"]["path"]).read_bytes(), SAMPLE_JPEG)

            # 2. Conflicting secondary metadata digest field (`imageSha256` != `image.sha256`) MUST be rejected!
            self.state.latest_obs_frame_id = 77
            self.state.latest_img_frame_id = 77
            self.state.latest_obs_image_sha = img_sha
            self.state.latest_obs_extra = {"image": {"sha256": other_sha}}

            res_conf1, p_conf1 = self._call_tool(srv, "cma_observe", {"include_image": True})
            self.assertTrue(res_conf1["isError"])
            self.assertEqual(p_conf1["error"]["code"], "sha256_mismatch")

            res_conf2, p_conf2 = self._call_tool(
                srv,
                "cma_export",
                {"kind": "observation", "relative_path": "r3-m7-conflict.jpg"},
            )
            self.assertTrue(res_conf2["isError"])
            self.assertEqual(p_conf2["error"]["code"], "sha256_mismatch")

            # 3. Both frameIds present and differing MUST STILL be refused even when digest matches!
            self.state.latest_obs_frame_id = 76
            self.state.latest_img_frame_id = 77
            self.state.latest_obs_image_sha = img_sha
            self.state.latest_obs_extra = {}
            res_fm, p_fm = self._call_tool(srv, "cma_observe", {"include_image": True})
            self.assertTrue(res_fm["isError"])
            self.assertEqual(p_fm["error"]["code"], "observation_frame_mismatch")
        finally:
            self.state.latest_obs_frame_id = orig_obs_frame
            self.state.latest_img_frame_id = orig_img_frame
            self.state.latest_obs_image_sha = orig_obs_sha
            self.state.latest_obs_extra = orig_obs_extra

    # --- R3-M8: Shared artifact digest verification across read & export ---

    def test_r3_m8_shared_artifact_digest_verification_read_and_export(self) -> None:
        srv = self._make_server()
        real_sha = _sha256(SAMPLE_PNG)
        bogus_header_sha = "c" * 64
        # Inject an artifact whose bridge header digest disagrees with caller's matching expected_sha256!
        conflict_id = hashlib.sha256(b"r3-m8-conflict").hexdigest().upper()
        self.state.artifacts[conflict_id] = {
            "id": conflict_id,
            "category": "screenshot",
            "contentType": "image/png",
            "bytes": SAMPLE_PNG,
            "sha256": bogus_header_sha,
            "sendShaHeader": True,
        }
        try:
            res_read, p_read = self._call_tool(
                srv,
                "cma_artifact_read",
                {"artifact_id": conflict_id, "expected_sha256": real_sha},
            )
            self.assertTrue(res_read["isError"], "cma_artifact_read ignored conflicting bridge digest header!")
            self.assertEqual(p_read["error"]["code"], "sha256_mismatch")

            res_exp, p_exp = self._call_tool(
                srv,
                "cma_export",
                {"kind": "artifact", "artifact_id": conflict_id, "expected_sha256": real_sha, "relative_path": "r3-m8.png"},
            )
            self.assertTrue(res_exp["isError"])
            self.assertEqual(p_exp["error"]["code"], "sha256_mismatch")
        finally:
            self.state.artifacts.pop(conflict_id, None)

    # --- R3-M9: Reject short HTTP body when Content-Length was declared; allow chunked ---

    def test_r3_m9_short_http_body_rejected_chunked_allowed(self) -> None:
        client, _ = self._make_server()._resolve_bridge_client({})

        class _FakeResp:
            def __init__(self, payload: bytes, headers: dict[str, str]) -> None:
                self._buf = io.BytesIO(payload)
                self.headers = headers

            def getcode(self) -> int:
                return 200

            def read(self, n: int = -1) -> bytes:
                return self._buf.read(n)

            def __enter__(self) -> _FakeResp:
                return self

            def __exit__(self, *_a: Any) -> None:
                self._buf.close()

        # 1. _read_bounded rejects truncated body when Content-Length is declared
        with self.assertRaises(BridgeError) as ctx_mem:
            client._read_bounded(io.BytesIO(b"short"), 1024, headers={"content-length": "100"}, label="test-short")
        self.assertEqual(ctx_mem.exception.error_code, "incomplete_response")

        # 2. _stream_get_to_temp rejects truncated body AND discards temporary file
        short_dir = self.tmp_root / "r3-m9-short"
        short_dir.mkdir(parents=True, exist_ok=True)
        with mock.patch.object(client._opener, "open", return_value=_FakeResp(b"short", {"Content-Length": "100"})):
            with self.assertRaises(BridgeError) as ctx_stream:
                client._stream_get_to_temp("/v1/artifacts/x", temp_dir=short_dir)
        self.assertEqual(ctx_stream.exception.error_code, "incomplete_response")
        self.assertEqual(list(short_dir.glob(".cma-stream-*.tmp")), [])

        # 3. Omitted Content-Length (chunked transfer) succeeds on both readers
        chunked_data = client._read_bounded(io.BytesIO(b"chunked-ok"), 1024, headers={}, label="test-chunked")
        self.assertEqual(chunked_data, b"chunked-ok")
        with mock.patch.object(client._opener, "open", return_value=_FakeResp(b"chunked-ok", {})):
            _, tmp_p, total, _, _ = client._stream_get_to_temp("/v1/artifacts/x", temp_dir=short_dir)
            self.assertEqual(total, len(b"chunked-ok"))
            tmp_p.unlink(missing_ok=True)

    # --- R3-M10 + R3-L3: PowerShell 7+ native argv fidelity & leading-hyphen option tokens ---

    def test_r3_m10_l3_powershell_native_argv_and_leading_hyphen_instance(self) -> None:
        # R3-L3: Leading-hyphen instance name round-trips through real CLI parser cleanly!
        cfg_hyph = build_mcp_client_config(
            repo=REPO_ROOT,
            default_instance="-Survival",
            export_root=self.tmp_root / "-exports",
        )
        self.assertIn("--default-instance=-Survival", cfg_hyph["args"])
        parsed_ns = cli.build_parser().parse_args(cfg_hyph["args"][2:])
        self.assertEqual(parsed_ns.default_instance, "-Survival")
        self.assertTrue(str(parsed_ns.export_root).endswith("-exports"))

        # R3-M10: Windows snippet explicitly scoped to PowerShell 7+ (pwsh) with PS 5.1 note;
        # verify real native argv echo through `pwsh` when installed!
        tricky_quote = 'Pack "Blue"'
        cfg_q = build_mcp_client_config(repo=REPO_ROOT, default_instance=tricky_quote)
        if config_mod.is_windows():
            self.assertEqual(cfg_q["claudeCliShell"], "pwsh")
            self.assertIn("PowerShell 5.1", cfg_q["claudeCliShellNote"])
            pwsh_exe = shutil.which("pwsh")
            if pwsh_exe:
                # Invoke python via pwsh using the exact quoted argument token from _quote_shell_arg
                token_str = f"--default-instance={tricky_quote}"
                quoted_tok = mcp_mod._quote_shell_arg(token_str, windows=True)
                py_q = mcp_mod._quote_shell_arg(sys.executable, windows=True)
                ps_cmd = f"& {py_q} -B -c 'import json, sys; print(json.dumps(sys.argv[1:]))' {quoted_tok}"
                proc = subprocess.run(
                    [pwsh_exe, "-NoProfile", "-NonInteractive", "-Command", ps_cmd],
                    capture_output=True,
                    timeout=15,
                    check=False,
                )
                self.assertEqual(proc.returncode, 0, proc.stderr.decode("utf-8", errors="replace"))
                got_argv = json.loads(proc.stdout.decode("utf-8").strip())
                self.assertEqual(got_argv, [token_str])

    # --- R3-M11: JSON numeric overflow rejected at decode, recursive validation, and bridge transport ---

    def test_r3_m11_json_numeric_overflow_rejected_at_decode_and_transport(self) -> None:
        srv = self._make_server(initialize=False)
        frames = [
            json.dumps({"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": VALID_INIT_PARAMS}),
            json.dumps({"jsonrpc": "2.0", "method": "notifications/initialized"}),
            '{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"cma_call","arguments":{"action":"client.state","arguments":{"nested":[1e500]}}}}',
            json.dumps({"jsonrpc": "2.0", "id": 3, "method": "ping"}),
        ]
        out = io.StringIO()
        srv.serve_stdio(io.StringIO("\n".join(frames) + "\n"), out)
        resps = [json.loads(line) for line in out.getvalue().splitlines() if line.strip()]
        self.assertEqual(len(resps), 3)
        self.assertEqual(resps[1]["error"]["code"], -32700)
        self.assertEqual(resps[2]["id"], 3)
        self.assertEqual(resps[2]["result"], {})

        # Direct handle_message with non-finite float inside nested dict is rejected before bridge dispatch!
        before_reqs = len(self.state.requests)
        res_inf, p_inf = self._call_tool(
            srv,
            "cma_call",
            {"action": "client.state", "arguments": {"nested": {"bad": float("inf")}}},
        )
        self.assertTrue(res_inf["isError"])
        self.assertEqual(p_inf["error"]["code"], "invalid_arguments")
        self.assertEqual(len(self.state.requests), before_reqs)

        # Bridge transport itself refuses non-finite floats (allow_nan=False)!
        client, _ = srv._resolve_bridge_client({})
        with self.assertRaises(UsageError) as ctx_tx:
            client._request_raw("POST", "/v1/actions", json_body={"bad": float("inf")})
        self.assertEqual(ctx_tx.exception.error_code, "invalid_arguments")

    # --- R3-L1: Windows superscript device aliases rejected ---

    def test_r3_l1_windows_superscript_device_aliases_rejected(self) -> None:
        srv = self._make_server()
        for alias in ("COM\u00b9", "COM\u00b2", "COM\u00b3", "LPT\u00b9", "LPT\u00b2", "LPT\u00b3"):
            for bad_path in (alias, f"{alias}.txt", f"{alias.lower()}.png", f"{alias}/shot.png", f"sub/{alias}/a.png"):
                res, payload = self._call_tool(
                    srv,
                    "cma_export",
                    {"kind": "artifact", "artifact_id": PNG_ART_ID, "relative_path": bad_path},
                )
                self.assertTrue(res["isError"], f"Accepted reserved superscript device path {bad_path!r}")
                self.assertEqual(payload["error"]["code"], "invalid_export_path")

    # --- R3-L2: redact_obj reserves unchanged keys before allocating collision suffixes ---

    def test_r3_l2_redact_obj_preserves_legitimate_redacted_keys_both_orders(self) -> None:
        secret1 = "R3L2SecretKeyAlpha_1234567890"
        secret2 = "R3L2SecretKeyBeta__0987654321"
        toks = [secret1, secret2]

        # Secret BEFORE legitimate `<redacted>` key
        d1 = redact_mod.redact_obj({secret1: "secret_val", "<redacted>": "legit_val"}, extra_tokens=toks)
        self.assertEqual(d1["<redacted>"], "legit_val")
        self.assertEqual(d1["<redacted>_2"], "secret_val")

        # Legitimate `<redacted>` key BEFORE secret
        d2 = redact_mod.redact_obj({"<redacted>": "legit_val", secret1: "secret_val"}, extra_tokens=toks)
        self.assertEqual(d2["<redacted>"], "legit_val")
        self.assertEqual(d2["<redacted>_2"], "secret_val")

        # Pre-existing numbered suffix `<redacted>_2` also preserved
        d3 = redact_mod.redact_obj(
            {secret1: "s1", secret2: "s2", "<redacted>": "legit1", "<redacted>_2": "legit2"},
            extra_tokens=toks,
        )
        self.assertEqual(d3["<redacted>"], "legit1")
        self.assertEqual(d3["<redacted>_2"], "legit2")
        self.assertEqual(d3["<redacted>_3"], "s1")
        self.assertEqual(d3["<redacted>_4"], "s2")

    # --- R4-H1: Emergency reset aborts running mutations across display name, implicit, and default change ---

    def test_r4_h1_reset_aborts_running_mutations_across_aliases_implicit_and_default_change(self) -> None:
        from cma_cli.bridge import BridgeClient, BridgeConnection

        fake_tok = "R4H1FakeT0k3n_AbCdEfGhIjKlMnOpQrStUvWxYz123"
        pack_a_conn = BridgeConnection(
            base_url="http://127.0.0.1:47653",
            token=fake_tok,
            instance_id="pack-id",
            display_name="My Pack",
        )
        pack_b_conn = BridgeConnection(
            base_url="http://127.0.0.1:47654",
            token=fake_tok,
            instance_id="other-pack",
            display_name="Other Pack",
        )

        def _fake_resolve_bridge(instance_id: str | None = None, **_kw: Any) -> BridgeConnection:
            ref = (instance_id or "").strip().lower()
            if ref in {"", "pack-id", "my pack"}:
                return pack_a_conn
            if ref in {"other-pack", "other pack"}:
                return pack_b_conn
            raise UsageError(f"Unknown instance: {instance_id}", code="instance_not_found")

        def _fake_list_instances(_prism_root: Path, _shadow_ws: Path) -> list[dict[str, Any]]:
            return [
                {
                    "instanceId": "pack-id",
                    "name": "My Pack",
                    "running": True,
                    "bridge": {"enabled": True, "port": 47653},
                }
            ]

        def _fake_resolve_instance(ref: str, _prism_root: Path, _shadow_ws: Path) -> dict[str, Any]:
            low = ref.strip().lower()
            if low in {"pack-id", "my pack"}:
                return {"instanceId": "pack-id", "name": "My Pack", "running": True, "bridge": {"enabled": True, "port": 47653}}
            if low in {"other-pack", "other pack"}:
                return {"instanceId": "other-pack", "name": "Other Pack", "running": True, "bridge": {"enabled": True, "port": 47654}}
            raise UsageError(f"Unknown instance: {ref}", code="instance_not_found")

        scenarios = [
            # (label, initial_default, mutation_args, change_default_to, reset_args)
            ("display_name_vs_folder_id", None, {"instance": "My Pack"}, None, {"confirm": True, "instance": "pack-id"}),
            ("implicit_vs_explicit", None, {}, None, {"confirm": True, "instance": "pack-id"}),
            ("default_changed_in_between", "pack-id", {}, "other-pack", {"confirm": True, "instance": "pack-id"}),
        ]

        for label, init_default, mut_extra, change_default_to, reset_args in scenarios:
            with self.subTest(scenario=label):
                srv = self._make_server(initialize=False, default_instance=init_default)
                chunk1_entered = threading.Event()
                release_chunk1 = threading.Event()
                timeline: list[str] = []
                tl_lock = threading.Lock()
                posts_after_reset = [0]
                reset_happened = threading.Event()

                def _fake_status(self_client: BridgeClient) -> dict[str, Any]:
                    return {"armed": True, "maxEventWaitMillis": 5000}

                def _fake_submit_plan(
                    self_client: BridgeClient,
                    plan_obj: dict[str, Any],
                    *,
                    cancel_event: threading.Event | None = None,
                    **_kw: Any,
                ) -> dict[str, Any]:
                    if cancel_event is not None and cancel_event.is_set():
                        raise BridgeError("cancelled", code="cancelled")
                    name = str(plan_obj.get("name") or "")
                    with tl_lock:
                        timeline.append(f"post:{name}")
                        if reset_happened.is_set():
                            posts_after_reset[0] += 1
                    return {"planId": str(uuid.uuid4())}

                def _fake_wait_plan(
                    self_client: BridgeClient,
                    plan_id: str,
                    *,
                    cancel_event: threading.Event | None = None,
                    **_kw: Any,
                ) -> dict[str, Any]:
                    if not chunk1_entered.is_set():
                        chunk1_entered.set()
                        # Wait until reset fires (or release_chunk1 is set) before completing chunk 1
                        release_chunk1.wait(timeout=3.0)
                    if cancel_event is not None and cancel_event.is_set():
                        raise BridgeError("cancelled", code="cancelled")
                    return {"plan": {"status": "SUCCEEDED", "message": "ok"}}

                def _fake_collect(self_client: BridgeClient, _plan_id: str) -> dict[str, Any]:
                    return {"failed": [], "succeeded": 1, "complete": True}

                def _fake_reset(self_client: BridgeClient) -> dict[str, Any]:
                    with tl_lock:
                        reset_happened.set()
                        timeline.append("bridge:reset")
                    release_chunk1.set()
                    return {"reset": True}

                in_r, in_w = os.pipe()
                out_r, out_w = os.pipe()
                in_stream = os.fdopen(in_r, "rb", buffering=0)
                out_stream = os.fdopen(out_w, "wb", buffering=0)
                writer = os.fdopen(in_w, "wb", buffering=0)
                reader = os.fdopen(out_r, "rb", buffering=0)

                with mock.patch.object(mcp_mod, "resolve_bridge", side_effect=_fake_resolve_bridge), mock.patch.object(
                    mcp_mod, "list_instances", side_effect=_fake_list_instances
                ), mock.patch.object(
                    mcp_mod, "resolve_instance", side_effect=_fake_resolve_instance
                ), mock.patch.object(
                    BridgeClient, "status", _fake_status
                ), mock.patch.object(
                    BridgeClient, "submit_plan", _fake_submit_plan
                ), mock.patch.object(
                    BridgeClient, "wait_plan", _fake_wait_plan
                ), mock.patch.object(
                    BridgeClient, "_collect_plan_step_outcomes", _fake_collect
                ), mock.patch.object(
                    BridgeClient, "reset", _fake_reset
                ):
                    th = threading.Thread(target=srv.serve_stdio, args=(in_stream, out_stream), daemon=True)
                    th.start()

                    def _send(obj: Any) -> None:
                        writer.write((json.dumps(obj) + "\n").encode("utf-8"))
                        writer.flush()

                    def _recv() -> Any:
                        raw = reader.readline()
                        self.assertTrue(raw, f"Unexpected EOF in {label}")
                        return json.loads(raw.decode("utf-8"))

                    try:
                        _send({"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": VALID_INIT_PARAMS})
                        _recv()
                        _send({"jsonrpc": "2.0", "method": "notifications/initialized"})

                        # Start an 8-chunk command batch (chunk=1 with 8 commands -> 8 chunks)
                        cmd_args = {"commands": [f"/say c{i}" for i in range(1, 9)], "chunk": 1, **mut_extra}
                        _send({"jsonrpc": "2.0", "id": 10, "method": "tools/call", "params": {"name": "cma_plan_commands", "arguments": cmd_args}})
                        self.assertTrue(chunk1_entered.wait(timeout=3.0), f"Chunk 1 never entered in {label}")

                        if change_default_to is not None:
                            _send(
                                {
                                    "jsonrpc": "2.0",
                                    "id": 11,
                                    "method": "tools/call",
                                    "params": {"name": "cma_set_default_instance", "arguments": {"instance": change_default_to}},
                                }
                            )
                            def_resp = _recv()
                            self.assertEqual(def_resp["id"], 11)
                            self.assertFalse(def_resp["result"]["isError"], def_resp)

                        # Send REAL cma_reset while keeping stdin OPEN!
                        _send({"jsonrpc": "2.0", "id": 12, "method": "tools/call", "params": {"name": "cma_reset", "arguments": reset_args}})

                        got: dict[int, Any] = {}
                        for _ in range(2):
                            r = _recv()
                            got[r["id"]] = r

                        self.assertFalse(got[12]["result"]["isError"], f"Reset failed in {label}: {got[12]}")
                        self.assertTrue(got[10]["result"]["isError"], f"Mutation was not aborted in {label}: {got[10]}")
                        err_obj = json.loads(got[10]["result"]["content"][0]["text"])["error"]
                        self.assertEqual(err_obj["code"], "reset_aborted", err_obj)
                        self.assertTrue(err_obj["details"]["sideEffectsPossible"], err_obj)
                        self.assertEqual(posts_after_reset[0], 0, f"Chunks posted after reset in {label}: {timeline}")
                        self.assertEqual(
                            [e for e in timeline if e.startswith("post:")],
                            ["post:cma-commands-1"],
                            f"Unexpected chunk posts in {label}: {timeline}",
                        )
                    finally:
                        release_chunk1.set()
                        try:
                            writer.close()
                        except OSError:
                            pass
                        th.join(timeout=3.0)
                        in_stream.close()
                        out_stream.close()
                        reader.close()

    # --- R4-H2: cma_plan_commands removes `file` completely and rejects all path shapes pre-dispatch ---

    def test_r4_h2_plan_commands_rejects_file_parameter_with_zero_bridge_requests(self) -> None:
        srv = self._make_server()
        schema = srv._tool_schemas["cma_plan_commands"]
        self.assertNotIn("file", schema["properties"])
        self.assertEqual(schema.get("required"), ["commands"])
        self.assertFalse(schema.get("additionalProperties", True))

        secret_file = self.tmp_root / "outside-secret.txt"
        secret_file.write_text("/say leaked-secret\n", encoding="utf-8")
        sym_file = self.tmp_root / "sym-commands.txt"
        try:
            os.symlink(str(secret_file), str(sym_file))
        except (OSError, NotImplementedError):
            pass

        before_reqs = len(self.state.requests)
        for bad_args in (
            {"file": str(secret_file)},
            {"file": "../../etc/passwd"},
            {"file": r"\\attacker-host\share\commands.txt"},
            {"file": str(sym_file)},
            {"commands": ["/say hi"], "file": str(secret_file)},
            {},
        ):
            res, payload = self._call_tool(srv, "cma_plan_commands", bad_args)
            self.assertTrue(res["isError"], f"Expected rejection for {bad_args!r}")
            self.assertEqual(payload["error"]["code"], "invalid_arguments", payload)
        self.assertEqual(len(self.state.requests), before_reqs, "Bridge received request for rejected cma_plan_commands!")

        # L6 guide check: inline-only contract, <= 60 lines, unchanged by redact_text
        mcp_card = guides_mod.get_guide("mcp")
        self.assertNotIn("inline list or file", mcp_card["content"])
        self.assertIn("inline command list in `<60 KiB` chunks", mcp_card["content"])
        self.assertLessEqual(len(mcp_card["content"].splitlines()), 60)
        self.assertEqual(redact_mod.redact_text(mcp_card["content"]), mcp_card["content"])

    # --- R4-M1: Emergency reset exempts disarm/plan_cancel/lease release and prioritizes disarm ---

    def test_r4_m1_reset_exempts_deescalating_ops_and_prioritizes_disarm(self) -> None:
        srv = self._make_server(initialize=False)
        srv.max_outstanding_requests = 8
        blocker_started = threading.Event()
        release_blocker = threading.Event()
        events_log: list[tuple[str, str]] = []
        log_lock = threading.Lock()

        def _hold(_args: dict[str, Any]) -> dict[str, Any]:
            blocker_started.set()
            release_blocker.wait(timeout=5.0)
            return srv._text_tool_result({"held": True})

        def _fake_arm(args: dict[str, Any]) -> dict[str, Any]:
            act = str(args["action"])
            inst = str(args.get("instance") or "")
            with log_lock:
                events_log.append((f"auth:{act}", inst))
            return srv._text_tool_result({"action": act, "instance": inst})

        def _fake_plan_cancel(args: dict[str, Any]) -> dict[str, Any]:
            inst = str(args.get("instance") or "")
            with log_lock:
                events_log.append(("plan_cancel", inst))
            return srv._text_tool_result({"cancelled": True, "planId": args["plan_id"]})

        def _fake_lease(args: dict[str, Any]) -> dict[str, Any]:
            op = str(args["operation"])
            inst = str(args.get("instance") or "")
            with log_lock:
                events_log.append((f"lease:{op}", inst))
            return srv._text_tool_result({"operation": op})

        def _fake_reset(args: dict[str, Any]) -> dict[str, Any]:
            inst = str(args.get("instance") or "")
            srv._apply_reset_barrier([inst], reset_seq=getattr(srv._tls, "allocated_reset_seq", None))
            with log_lock:
                events_log.append(("reset", inst))
            return srv._text_tool_result({"reset": True, "instance": inst})

        srv._tool_handlers["_test_hold"] = _hold
        srv._tool_schemas["_test_hold"] = {"type": "object", "properties": {}, "additionalProperties": False}
        srv._tool_handlers["cma_auth_arm"] = _fake_arm
        srv._tool_handlers["cma_plan_cancel"] = _fake_plan_cancel
        srv._tool_handlers["cma_lease"] = _fake_lease
        srv._tool_handlers["cma_reset"] = _fake_reset

        in_r, in_w = os.pipe()
        out_r, out_w = os.pipe()
        in_stream = os.fdopen(in_r, "rb", buffering=0)
        out_stream = os.fdopen(out_w, "wb", buffering=0)
        writer = os.fdopen(in_w, "wb", buffering=0)
        reader = os.fdopen(out_r, "rb", buffering=0)

        with mock.patch.object(mcp_mod, "_MAX_STDIO_WORKERS", 1):
            th = threading.Thread(target=srv.serve_stdio, args=(in_stream, out_stream), daemon=True)
            th.start()

            def _send(obj: Any) -> None:
                writer.write((json.dumps(obj) + "\n").encode("utf-8"))
                writer.flush()

            def _recv() -> Any:
                raw = reader.readline()
                self.assertTrue(raw)
                return json.loads(raw.decode("utf-8"))

            try:
                _send({"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": VALID_INIT_PARAMS})
                _recv()
                _send({"jsonrpc": "2.0", "method": "notifications/initialized"})

                # 1. Occupy sole ordinary worker
                _send({"jsonrpc": "2.0", "id": 10, "method": "tools/call", "params": {"name": "_test_hold", "arguments": {}}})
                self.assertTrue(blocker_started.wait(timeout=2.0))

                # 2. Queue an arm (mutating), a plan_cancel (de-escalating), a lease release (de-escalating) on alpha
                _send({"jsonrpc": "2.0", "id": 11, "method": "tools/call", "params": {"name": "cma_auth_arm", "arguments": {"action": "arm", "instance": "alpha"}}})
                _send({"jsonrpc": "2.0", "id": 12, "method": "tools/call", "params": {"name": "cma_plan_cancel", "arguments": {"plan_id": str(uuid.uuid4()), "instance": "alpha"}}})
                _send({"jsonrpc": "2.0", "id": 13, "method": "tools/call", "params": {"name": "cma_lease", "arguments": {"operation": "release", "lease_handle": "lease-0123456789abcdef", "instance": "alpha"}}})
                time.sleep(0.05)

                # 3. Issue emergency "disarm, then reset" while ordinary worker is STILL blocked!
                _send({"jsonrpc": "2.0", "id": 14, "method": "tools/call", "params": {"name": "cma_auth_arm", "arguments": {"action": "disarm", "instance": "alpha"}}})
                _send({"jsonrpc": "2.0", "id": 15, "method": "tools/call", "params": {"name": "cma_reset", "arguments": {"confirm": True, "instance": "alpha"}}})

                # Expect disarm (14), reset (15), and superseded arm (11) BEFORE releasing blocker!
                early: dict[int, Any] = {}
                for _ in range(3):
                    r = _recv()
                    early[r["id"]] = r
                self.assertFalse(early[14]["result"]["isError"], early[14])
                self.assertFalse(early[15]["result"]["isError"], early[15])
                self.assertTrue(early[11]["result"]["isError"], early[11])
                err11 = json.loads(early[11]["result"]["content"][0]["text"])["error"]
                self.assertEqual(err11["code"], "reset_superseded")
                self.assertFalse(err11["details"]["sideEffectsPossible"])

                # 4. Release blocker -> plan_cancel (12) and lease release (13) MUST still execute!
                release_blocker.set()
                later: dict[int, Any] = {}
                for _ in range(3):
                    r = _recv()
                    later[r["id"]] = r
                self.assertFalse(later[10]["result"]["isError"])
                self.assertFalse(later[12]["result"]["isError"], later[12])
                self.assertFalse(later[13]["result"]["isError"], later[13])

                self.assertIn(("auth:disarm", "alpha"), events_log)
                self.assertIn(("plan_cancel", "alpha"), events_log)
                self.assertIn(("lease:release", "alpha"), events_log)
                self.assertNotIn(("auth:arm", "alpha"), events_log)
            finally:
                release_blocker.set()
                try:
                    writer.close()
                except OSError:
                    pass
                th.join(timeout=3.0)
                in_stream.close()
                out_stream.close()
                reader.close()

    # --- R4-L1: Bounded numeric schema maxima & BridgeClient pre-submit validation ---

    def test_r4_l1_bounded_numeric_schemas_and_bridge_client_pre_submit_validation(self) -> None:
        srv = self._make_server(allow_lifecycle=True)
        before_reqs = len(self.state.requests)

        over_bound_cases = [
            ("cma_call", {"action": "client.state", "wall_timeout": 1e308}),
            ("cma_call", {"action": "client.state", "wall_timeout": 86401}),
            ("cma_call", {"action": "client.state", "timeout_ticks": 144001}),
            ("cma_call", {"action": "client.state", "expected_screen_epoch": 9007199254740992}),
            ("cma_events", {"after": 9007199254740992}),
            ("cma_events", {"wait_millis": 60001}),
            ("cma_plan_run", {"plan": {"name": "p", "steps": []}, "wall_timeout": 86401}),
            ("cma_plan_commands", {"commands": ["/say hi"], "chunk_timeout": 7201}),
            ("cma_plan_status", {"plan_id": str(uuid.uuid4()), "after": 9007199254740992}),
            ("cma_plan_status", {"plan_id": str(uuid.uuid4()), "wait_millis": 60001}),
            ("cma_instance_ready", {"instance": self.instance_id, "confirm": True, "world_index": 2147483648}),
        ]
        for tool_name, args in over_bound_cases:
            res, payload = self._call_tool(srv, tool_name, args)
            self.assertTrue(res["isError"], f"Expected over-bound rejection for {tool_name}({args})")
            self.assertEqual(payload["error"]["code"], "invalid_arguments", payload)
        self.assertEqual(len(self.state.requests), before_reqs, "Over-bound numeric args reached the bridge!")

        # Direct BridgeClient validation rejects non-finite and >86400 BEFORE submit_action / get_plan!
        client, _ = srv._resolve_bridge_client({})
        with mock.patch.object(client, "submit_action") as m_submit:
            for bad_timeout in (1e308, float("inf"), float("nan"), 86401.0, 0.0, -5.0):
                with self.assertRaises(UsageError):
                    client.call_action("client.state", {}, wall_timeout=bad_timeout)
            m_submit.assert_not_called()

        with mock.patch.object(client, "get_plan") as m_get:
            for bad_timeout in (1e308, float("inf"), float("nan"), 86401.0):
                with self.assertRaises(UsageError):
                    client.wait_plan(str(uuid.uuid4()), wall_timeout=bad_timeout)
            m_get.assert_not_called()

    # --- R4-L2: Reset validates schema & identity before barrier and distinguishes superseded vs aborted ---

    def test_r4_l2_reset_validates_schema_and_identity_before_barrier_and_distinguishes_aborted(self) -> None:
        srv = self._make_server(initialize=False)
        srv.max_outstanding_requests = 8
        blocker_started = threading.Event()
        release_blocker = threading.Event()
        running_mut_started = threading.Event()
        release_running_mut = threading.Event()

        def _hold(_args: dict[str, Any]) -> dict[str, Any]:
            blocker_started.set()
            release_blocker.wait(timeout=5.0)
            return srv._text_tool_result({"held": True})

        def _slow_call(args: dict[str, Any]) -> dict[str, Any]:
            running_mut_started.set()
            ev = srv._current_cancel_event()
            if ev is not None:
                while not release_running_mut.is_set() and not ev.is_set():
                    ev.wait(timeout=0.02)
                if ev.is_set():
                    srv._check_cancelled("call")
            return srv._text_tool_result({"ok": True})

        srv._tool_handlers["_test_hold"] = _hold
        srv._tool_schemas["_test_hold"] = {"type": "object", "properties": {}, "additionalProperties": False}
        srv._tool_handlers["cma_call"] = _slow_call

        in_r, in_w = os.pipe()
        out_r, out_w = os.pipe()
        in_stream = os.fdopen(in_r, "rb", buffering=0)
        out_stream = os.fdopen(out_w, "wb", buffering=0)
        writer = os.fdopen(in_w, "wb", buffering=0)
        reader = os.fdopen(out_r, "rb", buffering=0)

        with mock.patch.object(mcp_mod, "_MAX_STDIO_WORKERS", 1):
            th = threading.Thread(target=srv.serve_stdio, args=(in_stream, out_stream), daemon=True)
            th.start()

            def _send(obj: Any) -> None:
                writer.write((json.dumps(obj) + "\n").encode("utf-8"))
                writer.flush()

            def _recv() -> Any:
                raw = reader.readline()
                self.assertTrue(raw)
                return json.loads(raw.decode("utf-8"))

            try:
                _send({"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": VALID_INIT_PARAMS})
                _recv()
                _send({"jsonrpc": "2.0", "method": "notifications/initialized"})

                # Part 1: Malformed and bad-PID cma_reset MUST leave queued mutation completely untouched!
                _send({"jsonrpc": "2.0", "id": 10, "method": "tools/call", "params": {"name": "_test_hold", "arguments": {}}})
                self.assertTrue(blocker_started.wait(timeout=2.0))
                _send({"jsonrpc": "2.0", "id": 11, "method": "tools/call", "params": {"name": "cma_auth_arm", "arguments": {"action": "arm"}}})
                time.sleep(0.05)

                # Malformed reset (unknown arg) + confirm=False + bad expected_pid
                _send({"jsonrpc": "2.0", "id": 20, "method": "tools/call", "params": {"name": "cma_reset", "arguments": {"confirm": True, "bogus": 1}}})
                r20 = _recv()
                self.assertEqual(r20["id"], 20)
                self.assertTrue(r20["result"]["isError"])
                self.assertEqual(json.loads(r20["result"]["content"][0]["text"])["error"]["code"], "invalid_arguments")

                _send({"jsonrpc": "2.0", "id": 21, "method": "tools/call", "params": {"name": "cma_reset", "arguments": {"confirm": False}}})
                r21 = _recv()
                self.assertEqual(r21["id"], 21)
                self.assertTrue(r21["result"]["isError"])
                self.assertEqual(json.loads(r21["result"]["content"][0]["text"])["error"]["code"], "confirm_required")

                _send({"jsonrpc": "2.0", "id": 22, "method": "tools/call", "params": {"name": "cma_reset", "arguments": {"confirm": True, "expected_pid": 99999999}}})
                r22 = _recv()
                self.assertEqual(r22["id"], 22)
                self.assertTrue(r22["result"]["isError"])
                self.assertEqual(json.loads(r22["result"]["content"][0]["text"])["error"]["code"], "session_identity_mismatch")

                # Release blocker -> queued mutation 11 executes normally!
                release_blocker.set()
                got_p1: dict[int, Any] = {}
                for _ in range(2):
                    r = _recv()
                    got_p1[r["id"]] = r
                self.assertFalse(got_p1[10]["result"]["isError"])
                self.assertFalse(got_p1[11]["result"]["isError"], f"Bad resets touched queued mutation: {got_p1[11]}")

                # Part 2: Distinct reset_aborted (started=True) vs reset_superseded (started=False)
                _send({"jsonrpc": "2.0", "id": 30, "method": "tools/call", "params": {"name": "cma_call", "arguments": {"action": "client.state"}}})
                self.assertTrue(running_mut_started.wait(timeout=2.0))
                _send({"jsonrpc": "2.0", "id": 31, "method": "tools/call", "params": {"name": "cma_auth_arm", "arguments": {"action": "arm"}}})
                time.sleep(0.05)

                _send({"jsonrpc": "2.0", "id": 32, "method": "tools/call", "params": {"name": "cma_reset", "arguments": {"confirm": True}}})
                got_p2: dict[int, Any] = {}
                for _ in range(3):
                    r = _recv()
                    got_p2[r["id"]] = r
                self.assertFalse(got_p2[32]["result"]["isError"], got_p2[32])
                err30 = json.loads(got_p2[30]["result"]["content"][0]["text"])["error"]
                err31 = json.loads(got_p2[31]["result"]["content"][0]["text"])["error"]
                self.assertEqual(err30["code"], "reset_aborted", err30)
                self.assertTrue(err30["details"]["sideEffectsPossible"], err30)
                self.assertEqual(err31["code"], "reset_superseded", err31)
                self.assertFalse(err31["details"]["sideEffectsPossible"], err31)
            finally:
                release_blocker.set()
                release_running_mut.set()
                try:
                    writer.close()
                except OSError:
                    pass
                th.join(timeout=3.0)
                in_stream.close()
                out_stream.close()
                reader.close()

    # --- R4-L3: overwrite=true export preserves previous file on verification error ---

    def test_r4_l3_overwrite_export_preserves_previous_file_on_verification_error(self) -> None:
        exp_root = self.tmp_root / "r4-l3-exports"
        exp_root.mkdir(parents=True, exist_ok=True)
        dest = exp_root / "existing.png"
        orig_bytes = b"ORIGINAL_DESTINATION_CONTENT_12345"
        dest.write_bytes(orig_bytes)

        # 1. Injected post-write OSError during overwrite=True restores original file intact!
        tmp1 = exp_root / ".cma-l3-1.tmp"
        tmp1.write_bytes(SAMPLE_PNG)
        with self.assertRaises(OSError):
            bridge_mod._commit_verified_temp_file(
                tmp1,
                dest,
                expected_sha256=_sha256(SAMPLE_PNG),
                overwrite=True,
                export_root=exp_root,
                sha256_fn=lambda _p: (_ for _ in ()).throw(OSError("injected post-replace read error")),
            )
        self.assertTrue(dest.is_file())
        self.assertEqual(dest.read_bytes(), orig_bytes, "Original file lost after overwrite=True post-write OSError!")
        self.assertEqual(list(exp_root.glob(".cma-bak-*.tmp")), [])

        # 2. Injected post-write SHA-256 mismatch during overwrite=True also restores original file intact!
        tmp2 = exp_root / ".cma-l3-2.tmp"
        tmp2.write_bytes(SAMPLE_PNG)
        with self.assertRaises(BridgeError) as ctx_mm:
            bridge_mod._commit_verified_temp_file(
                tmp2,
                dest,
                expected_sha256=_sha256(SAMPLE_PNG),
                overwrite=True,
                export_root=exp_root,
                sha256_fn=lambda _p: "0" * 64,
            )
        self.assertEqual(ctx_mm.exception.error_code, "sha256_mismatch")
        self.assertEqual(dest.read_bytes(), orig_bytes)
        self.assertEqual(list(exp_root.glob(".cma-bak-*.tmp")), [])

        # 3. Pre-commit temp digest mismatch refuses before replace_entry ever runs!
        tmp3 = exp_root / ".cma-l3-3.tmp"
        tmp3.write_bytes(b"corrupted-temp-bytes")
        with self.assertRaises(BridgeError) as ctx_pre:
            bridge_mod._commit_verified_temp_file(
                tmp3,
                dest,
                expected_sha256=_sha256(SAMPLE_PNG),
                overwrite=True,
                export_root=exp_root,
            )
        self.assertEqual(ctx_pre.exception.error_code, "sha256_mismatch")
        self.assertEqual(dest.read_bytes(), orig_bytes)
        tmp3.unlink(missing_ok=True)
        self.assertEqual(list(exp_root.glob(".cma-bak-*.tmp")), [])

        # 4. Normal overwrite=True succeeds and cleans up backup hard link!
        tmp4 = exp_root / ".cma-l3-4.tmp"
        tmp4.write_bytes(SAMPLE_PNG)
        bridge_mod._commit_verified_temp_file(
            tmp4,
            dest,
            expected_sha256=_sha256(SAMPLE_PNG),
            overwrite=True,
            export_root=exp_root,
        )
        self.assertEqual(dest.read_bytes(), SAMPLE_PNG)
        self.assertEqual(list(exp_root.glob(".cma-bak-*.tmp")), [])

    # --- R4-L4: POSIX component walk uses openat(O_NOFOLLOW | O_DIRECTORY) per segment ---

    def test_r4_l4_posix_component_walk_uses_openat_nofollow_per_segment(self) -> None:
        from pathlib import PurePosixPath
        from types import SimpleNamespace

        dir_mode = stat.S_IFDIR | 0o755
        fake_st: Any = SimpleNamespace(st_mode=dir_mode, st_dev=1, st_ino=100, st_file_attributes=0)
        opened: list[tuple[str, int | None]] = []
        closed_fds: list[int] = []
        next_fd = [100]

        def _fake_os_open(path_str: str, flags: int, *_a: Any, **_kw: Any) -> int:
            fd = next_fd[0]
            next_fd[0] += 1
            opened.append((path_str, None))
            return fd

        def _fake_open_at(part: str, flags: int, mode: int, *, dir_fd: int) -> int:
            fd = next_fd[0]
            next_fd[0] += 1
            opened.append((part, dir_fd))
            return fd

        def _fake_close(fd: int) -> None:
            closed_fds.append(fd)

        spy_fs = bridge_mod._ExportFs(fstat=lambda _fd: fake_st, open_at=_fake_open_at)
        with mock.patch.object(os, "open", side_effect=_fake_os_open), mock.patch.object(os, "close", side_effect=_fake_close):
            final_fd = bridge_mod._posix_open_dir_component_walk(PurePosixPath("/alpha/beta/gamma"), fs=spy_fs)  # type: ignore[arg-type]

        self.assertEqual(final_fd, 103)
        self.assertEqual(opened, [("/", None), ("alpha", 100), ("beta", 101), ("gamma", 102)])
        self.assertEqual(closed_fds, [100, 101, 102])

        # ELOOP on an intermediate component raises reparse_point_rejected and closes open parent fd cleanly!
        closed_err: list[int] = []

        def _eloop_on_beta(part: str, flags: int, mode: int, *, dir_fd: int) -> int:
            if part == "beta":
                raise OSError(errno.ELOOP, "Too many levels of symbolic links")
            return 201

        spy_err_fs = bridge_mod._ExportFs(fstat=lambda _fd: fake_st, open_at=_eloop_on_beta)
        with mock.patch.object(os, "open", return_value=200), mock.patch.object(os, "close", side_effect=closed_err.append):
            with self.assertRaises(SafetyError) as ctx_eloop:
                bridge_mod._posix_open_dir_component_walk(PurePosixPath("/alpha/beta/gamma"), fs=spy_err_fs)  # type: ignore[arg-type]
        self.assertEqual(ctx_eloop.exception.error_code, "reparse_point_rejected")
        self.assertEqual(closed_err, [200, 201])

        # Linux openat(O_DIRECTORY | O_NOFOLLOW) returns ENOTDIR (not ELOOP) on a symlink; verify stat_at maps it to reparse_point_rejected!
        link_st: Any = SimpleNamespace(st_mode=stat.S_IFLNK | 0o777, st_dev=1, st_ino=101, st_file_attributes=0)
        file_st: Any = SimpleNamespace(st_mode=stat.S_IFREG | 0o644, st_dev=1, st_ino=102, st_file_attributes=0)
        closed_enotdir_sym: list[int] = []

        def _enotdir_on_beta(part: str, flags: int, mode: int, *, dir_fd: int) -> int:
            if part == "beta":
                raise OSError(errno.ENOTDIR, "Not a directory")
            return 301

        spy_enotdir_sym = bridge_mod._ExportFs(
            fstat=lambda _fd: fake_st,
            open_at=_enotdir_on_beta,
            stat_at=lambda _part, *, dir_fd: link_st,
        )
        with mock.patch.object(os, "open", return_value=300), mock.patch.object(os, "close", side_effect=closed_enotdir_sym.append):
            with self.assertRaises(SafetyError) as ctx_enotdir_sym:
                bridge_mod._posix_open_dir_component_walk(PurePosixPath("/alpha/beta/gamma"), fs=spy_enotdir_sym)  # type: ignore[arg-type]
        self.assertEqual(ctx_enotdir_sym.exception.error_code, "reparse_point_rejected")
        self.assertEqual(closed_enotdir_sym, [300, 301])

        # ENOTDIR on a regular non-symlink file still raises export_parent_invalid!
        closed_enotdir_file: list[int] = []
        spy_enotdir_file = bridge_mod._ExportFs(
            fstat=lambda _fd: fake_st,
            open_at=_enotdir_on_beta,
            stat_at=lambda _part, *, dir_fd: file_st,
        )
        with mock.patch.object(os, "open", return_value=400), mock.patch.object(os, "close", side_effect=closed_enotdir_file.append):
            with self.assertRaises(SafetyError) as ctx_enotdir_file:
                bridge_mod._posix_open_dir_component_walk(PurePosixPath("/alpha/beta/gamma"), fs=spy_enotdir_file)  # type: ignore[arg-type]
        self.assertEqual(ctx_enotdir_file.exception.error_code, "export_parent_invalid")
        self.assertEqual(closed_enotdir_file, [400, 301])

        # On real POSIX hosts, verify native openat(O_DIRECTORY | O_NOFOLLOW) on an actual symlink ancestor!
        if bridge_mod._supports_posix_dir_fd():
            real_target = self.tmp_root / "r4-l4-real-target"
            (real_target / "b" / "c").mkdir(parents=True, exist_ok=True)
            sym_anc = self.tmp_root / "r4-l4-sym-anc"
            os.symlink(str(real_target), str(sym_anc))
            try:
                with self.assertRaises(SafetyError) as ctx_real_sym:
                    bridge_mod._posix_open_dir_component_walk(sym_anc / "b" / "c")
                self.assertEqual(ctx_real_sym.exception.error_code, "reparse_point_rejected")
            finally:
                sym_anc.unlink(missing_ok=True)

    # --- R4-L5: Shared global retained batch-response byte budget ---

    def test_r4_l5_global_retained_batch_response_budget(self) -> None:
        srv = self._make_server(initialize=False)
        srv.max_outstanding_requests = 8
        srv.max_batch_response_bytes = 600
        srv.max_total_batch_response_bytes = 420
        slow_a_started = threading.Event()
        release_slow_a = threading.Event()
        slow_b_release = threading.Event()

        def _big(_args: dict[str, Any]) -> dict[str, Any]:
            return srv._text_tool_result({"blob": "x" * 180})

        def _slow_a(_args: dict[str, Any]) -> dict[str, Any]:
            slow_a_started.set()
            release_slow_a.wait(timeout=5.0)
            return srv._text_tool_result({"a": "done"})

        def _slow_b(_args: dict[str, Any]) -> dict[str, Any]:
            ev = srv._current_cancel_event()
            if ev is not None:
                ev.wait(timeout=5.0)
            else:
                slow_b_release.wait(timeout=5.0)
            return srv._text_tool_result({"b": "done"})

        for name, fn in (("_big", _big), ("_slow_a", _slow_a), ("_slow_b", _slow_b)):
            srv._tool_handlers[name] = fn
            srv._tool_schemas[name] = {"type": "object", "properties": {}, "additionalProperties": False}

        in_r, in_w = os.pipe()
        out_r, out_w = os.pipe()
        in_stream = os.fdopen(in_r, "rb", buffering=0)
        out_stream = os.fdopen(out_w, "wb", buffering=0)
        writer = os.fdopen(in_w, "wb", buffering=0)
        reader = os.fdopen(out_r, "rb", buffering=0)

        th = threading.Thread(target=srv.serve_stdio, args=(in_stream, out_stream), daemon=True)
        th.start()

        def _send(obj: Any) -> None:
            writer.write((json.dumps(obj) + "\n").encode("utf-8"))
            writer.flush()

        def _recv() -> Any:
            raw = reader.readline()
            self.assertTrue(raw)
            return json.loads(raw.decode("utf-8"))

        try:
            _send({"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": VALID_INIT_PARAMS})
            _recv()
            _send({"jsonrpc": "2.0", "method": "notifications/initialized"})

            # Batch A: fast ~270 B result retained while _slow_a stays pending (fits under per-batch 600 & global 420)
            _send(
                [
                    {"jsonrpc": "2.0", "id": 10, "method": "tools/call", "params": {"name": "_big", "arguments": {}}},
                    {"jsonrpc": "2.0", "id": 11, "method": "tools/call", "params": {"name": "_slow_a", "arguments": {}}},
                ]
            )
            self.assertTrue(slow_a_started.wait(timeout=2.0))
            deadline = time.monotonic() + 2.0
            while srv._retained_batch_bytes == 0 and time.monotonic() < deadline:
                time.sleep(0.01)
            self.assertGreater(srv._retained_batch_bytes, 200)

            # Batch B concurrently pushes retained bytes over 420 -> rejected immediately & sibling cancelled!
            _send(
                [
                    {"jsonrpc": "2.0", "id": 20, "method": "tools/call", "params": {"name": "_big", "arguments": {}}},
                    {"jsonrpc": "2.0", "id": 21, "method": "tools/call", "params": {"name": "_slow_b", "arguments": {}}},
                ]
            )
            over_resp = _recv()
            self.assertIsInstance(over_resp, dict)
            self.assertEqual(over_resp["error"]["code"], -32603)
            self.assertIn("budget", over_resp["error"]["message"].lower())

            # Release Batch A -> delivers normally and drops _retained_batch_bytes back to 0!
            release_slow_a.set()
            batch_a_resp = _recv()
            self.assertIsInstance(batch_a_resp, list)
            self.assertEqual([r["id"] for r in batch_a_resp], [10, 11])
            self.assertEqual(srv._retained_batch_bytes, 0)

            # Subsequent batch now fits cleanly again
            _send([{"jsonrpc": "2.0", "id": 30, "method": "tools/call", "params": {"name": "_big", "arguments": {}}}])
            batch_c_resp = _recv()
            self.assertIsInstance(batch_c_resp, list)
            self.assertEqual(batch_c_resp[0]["id"], 30)
            self.assertEqual(srv._retained_batch_bytes, 0)
        finally:
            release_slow_a.set()
            slow_b_release.set()
            try:
                writer.close()
            except OSError:
                pass
            th.join(timeout=3.0)
            in_stream.close()
            out_stream.close()
            reader.close()

    def test_r4_l5_batch_exception_paths_release_budget_and_active_ids_without_killing_workers(self) -> None:
        srv = self._make_server(initialize=False)
        srv.max_outstanding_requests = 4

        def _ok_tool(_args: dict[str, Any]) -> dict[str, Any]:
            return srv._text_tool_result({"ok": True})

        def _nan_tool(_args: dict[str, Any]) -> dict[str, Any]:
            # Inject an unserializable NaN directly into the raw tool result to test _member_done exception handling
            return {"content": [{"type": "text", "text": "x"}], "bad": float("nan"), "isError": False}

        srv._tool_handlers["_ok"] = _ok_tool
        srv._tool_schemas["_ok"] = {"type": "object", "properties": {}, "additionalProperties": False}
        srv._tool_handlers["_nan"] = _nan_tool
        srv._tool_schemas["_nan"] = {"type": "object", "properties": {}, "additionalProperties": False}

        orig_handle_message = srv.handle_message

        def _boom_on_id_2(msg: Any, *a: Any, **kw: Any) -> Any:
            if isinstance(msg, dict) and msg.get("id") == 102:
                raise RuntimeError("injected sync submission boom")
            return orig_handle_message(msg, *a, **kw)

        in_r, in_w = os.pipe()
        out_r, out_w = os.pipe()
        in_stream = os.fdopen(in_r, "rb", buffering=0)
        out_stream = os.fdopen(out_w, "wb", buffering=0)
        writer = os.fdopen(in_w, "wb", buffering=0)
        reader = os.fdopen(out_r, "rb", buffering=0)

        with mock.patch.object(mcp_mod, "_MAX_STDIO_WORKERS", 1), mock.patch.object(
            srv, "handle_message", side_effect=_boom_on_id_2
        ):
            th = threading.Thread(target=srv.serve_stdio, args=(in_stream, out_stream), daemon=True)
            th.start()

            def _send(obj: Any) -> None:
                writer.write((json.dumps(obj) + "\n").encode("utf-8"))
                writer.flush()

            def _recv() -> Any:
                raw = reader.readline()
                self.assertTrue(raw)
                return json.loads(raw.decode("utf-8"))

            try:
                _send({"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": VALID_INIT_PARAMS})
                _recv()
                _send({"jsonrpc": "2.0", "method": "notifications/initialized"})

                # 1. Submission-loop exception after sync item 101 retains bytes MUST release budget AND active IDs!
                _send([{"jsonrpc": "2.0", "id": 101, "method": "ping"}, {"jsonrpc": "2.0", "id": 102, "method": "ping"}])
                err_sync = _recv()
                self.assertEqual(err_sync["error"]["code"], -32603)
                self.assertEqual(srv._retained_batch_bytes, 0)
                self.assertEqual(srv._active_ids, set())
                # Re-using ID 101 works (proving _active_ids was cleaned up)
                _send({"jsonrpc": "2.0", "id": 101, "method": "ping"})
                self.assertEqual(_recv()["id"], 101)

                # 2. _member_done serialization error (NaN) MUST release budget & IDs and keep sole worker thread alive!
                _send(
                    [
                        {"jsonrpc": "2.0", "id": 201, "method": "tools/call", "params": {"name": "_ok", "arguments": {}}},
                        {"jsonrpc": "2.0", "id": 202, "method": "tools/call", "params": {"name": "_nan", "arguments": {}}},
                    ]
                )
                err_async = _recv()
                self.assertEqual(err_async["error"]["code"], -32603)
                self.assertEqual(srv._retained_batch_bytes, 0)
                self.assertEqual(srv._active_ids, set())

                # Verify sole worker thread survived and still executes async tool calls with reused IDs!
                _send({"jsonrpc": "2.0", "id": 201, "method": "tools/call", "params": {"name": "_ok", "arguments": {}}})
                ok_after = _recv()
                self.assertEqual(ok_after["id"], 201)
                self.assertFalse(ok_after["result"]["isError"])
                self.assertEqual(srv._retained_batch_bytes, 0)
            finally:
                try:
                    writer.close()
                except OSError:
                    pass
                th.join(timeout=3.0)
                in_stream.close()
                out_stream.close()
                reader.close()

    # --- R4-L7: Junctioned Prism parent allowed while symlinked token rejected + PowerShell stdin=DEVNULL ---

    def test_r4_l7_junctioned_prism_parent_allowed_while_symlinked_token_rejected_and_ps_devnull(self) -> None:
        from cma_cli import process as process_mod

        real_prism = self.tmp_root / "r4-l7-real-prism"
        inst_game_root = real_prism / "instances" / "reloc-pack" / "minecraft"
        cma_dir = inst_game_root / "config" / "cma"
        cma_dir.mkdir(parents=True, exist_ok=True)
        (real_prism / "prismlauncher.cfg").write_text("InstanceDir=instances\n", encoding="utf-8")
        tok_val = "R4L7JuncT0k3n_AbCdEfGhIjKlMnOpQrStUvWxYz990"
        real_tok = cma_dir / "bridge-token.txt"
        real_tok.write_text(tok_val + "\n", encoding="utf-8")

        # 1. Junctioned/symlinked Prism parent directory works when stop_at=game_root!
        junc_prism = self.tmp_root / "r4-l7-junc-prism"
        junc_created = False
        if config_mod.is_windows():
            mk = subprocess.run(
                ["cmd", "/c", "mklink", "/J", str(junc_prism), str(real_prism)],
                stdin=subprocess.DEVNULL,
                capture_output=True,
                text=True,
                check=False,
            )
            junc_created = mk.returncode == 0 and junc_prism.is_dir()
        else:
            try:
                os.symlink(str(real_prism), str(junc_prism))
                junc_created = junc_prism.is_dir()
            except OSError:
                junc_created = False

        try:
            if junc_created:
                junc_game_root = junc_prism / "instances" / "reloc-pack" / "minecraft"
                junc_tok = junc_game_root / "config" / "cma" / "bridge-token.txt"
                self.assertEqual(bridge_mod.load_bridge_token(junc_tok, stop_at=junc_game_root), tok_val)
                self.assertIn(tok_val, session_mod.discover_bridge_tokens(junc_prism))
            else:
                with mock.patch.object(
                    config_mod,
                    "is_reparse_or_symlink",
                    side_effect=lambda p: Path(p) == real_prism,
                ):
                    self.assertEqual(bridge_mod.load_bridge_token(real_tok, stop_at=inst_game_root), tok_val)
                    self.assertIn(tok_val, session_mod.discover_bridge_tokens(real_prism))

            # 2. A symlinked/reparse token file inside config/cma/ is STILL rejected by BOTH paths!
            with mock.patch.object(
                config_mod,
                "is_reparse_or_symlink",
                side_effect=lambda p: Path(p) == real_tok,
            ):
                with self.assertRaises(SafetyError) as ctx_tok_sym:
                    bridge_mod.load_bridge_token(real_tok, stop_at=inst_game_root)
                self.assertEqual(ctx_tok_sym.exception.error_code, "reparse_point_rejected")
                self.assertNotIn(tok_val, session_mod.discover_bridge_tokens(real_prism))
        finally:
            if junc_created:
                try:
                    if config_mod.is_windows():
                        os.rmdir(str(junc_prism))
                    else:
                        junc_prism.unlink(missing_ok=True)
                except OSError:
                    pass

        # 3. _list_windows_processes and _list_posix_processes_via_ps both pass stdin=subprocess.DEVNULL!
        fake_res = subprocess.CompletedProcess(args=[], returncode=0, stdout="[]", stderr="")
        with mock.patch.object(process_mod.subprocess, "run", return_value=fake_res) as m_run:
            procs = process_mod._list_windows_processes(process_mod.DEFAULT_GAME_IMAGE_PATTERN)
        self.assertEqual(procs, [])
        m_run.assert_called_once()
        self.assertEqual(m_run.call_args.kwargs.get("stdin"), subprocess.DEVNULL)

        fake_ps = subprocess.CompletedProcess(args=[], returncode=0, stdout="", stderr="")
        with mock.patch.object(process_mod.subprocess, "run", return_value=fake_ps) as m_ps:
            ps_procs = process_mod._list_posix_processes_via_ps(process_mod.DEFAULT_GAME_IMAGE_PATTERN)
        self.assertEqual(ps_procs, [])
        m_ps.assert_called_once()
        self.assertEqual(m_ps.call_args.kwargs.get("stdin"), subprocess.DEVNULL)

    # --- R5-H1: Junctioned/symlinked instance folder accepted by BOTH resolve_bridge and discover_bridge_tokens ---

    def test_r5_h1_junctioned_instance_folder_token_parity(self) -> None:
        r5_prism = self.tmp_root / "r5-h1-prism"
        r5_instances = r5_prism / "instances"
        r5_instances.mkdir(parents=True, exist_ok=True)
        (r5_prism / "prismlauncher.cfg").write_text("InstanceDir=instances\n", encoding="utf-8")

        ext_inst = self.tmp_root / "r5-h1-external-pack"
        ext_game = ext_inst / "minecraft"
        ext_cma = ext_game / "config" / "cma"
        ext_cma.mkdir(parents=True, exist_ok=True)
        (ext_inst / "instance.cfg").write_text("name=Linked Pack\n", encoding="utf-8")
        (ext_cma / "cma-client.toml").write_text("enabled = true\nport = 47659\n", encoding="utf-8")
        tok_val = "R5H1LinkedInstT0k3n_AbCdEfGhIjKlMnOpQrStUvW"
        tok_file = ext_cma / "bridge-token.txt"
        tok_file.write_text(tok_val + "\n", encoding="utf-8")

        linked_inst = r5_instances / "linked"
        link_created = False
        if config_mod.is_windows():
            mk = subprocess.run(
                ["cmd", "/c", "mklink", "/J", str(linked_inst), str(ext_inst)],
                stdin=subprocess.DEVNULL,
                capture_output=True,
                text=True,
                check=False,
            )
            link_created = mk.returncode == 0 and linked_inst.is_dir()
        else:
            os.symlink(str(ext_inst), str(linked_inst))
            link_created = linked_inst.is_dir()
        self.assertTrue(link_created, "Failed to create real junction/symlink for instance folder")
        self.assertTrue(config_mod.is_reparse_or_symlink(linked_inst))

        r5_shadow = self.tmp_root / "r5-h1-shadow"
        r5_shadow.mkdir(parents=True, exist_ok=True)
        try:
            # 1. Both resolve_bridge and discover_bridge_tokens accept the linked instance folder's token!
            conn = bridge_mod.resolve_bridge(
                instance_id="linked",
                base_url="http://127.0.0.1:47659",
                prism_root=r5_prism,
                shadow_workspace=r5_shadow,
            )
            self.assertEqual(conn.token, tok_val)
            self.assertEqual(conn.instance_id, "linked")
            discovered = session_mod.discover_bridge_tokens(r5_prism)
            self.assertIn(tok_val, discovered)

            # 2. A symlinked/reparse token file inside config/cma/ is STILL rejected by BOTH paths!
            linked_tok = linked_inst / "minecraft" / "config" / "cma" / "bridge-token.txt"
            with mock.patch.object(
                config_mod,
                "is_reparse_or_symlink",
                side_effect=lambda p: Path(p) == linked_tok,
            ):
                with self.assertRaises(SafetyError) as ctx_sym:
                    bridge_mod.resolve_bridge(
                        instance_id="linked",
                        base_url="http://127.0.0.1:47659",
                        prism_root=r5_prism,
                        shadow_workspace=r5_shadow,
                    )
                self.assertEqual(ctx_sym.exception.error_code, "reparse_point_rejected")
                self.assertNotIn(tok_val, session_mod.discover_bridge_tokens(r5_prism))

            # 3. Real symlinked/junctioned config/cma directory inside game_root is ALSO rejected by BOTH!
            real_cma_elsewhere = self.tmp_root / "r5-h1-elsewhere-cma"
            real_cma_elsewhere.mkdir(parents=True, exist_ok=True)
            tok_elsewhere = "R5H1ElsewhereT0k3n_AbCdEfGhIjKlMnOpQrStUvWx"
            (real_cma_elsewhere / "bridge-token.txt").write_text(tok_elsewhere + "\n", encoding="utf-8")
            (real_cma_elsewhere / "cma-client.toml").write_text("enabled = true\nport = 47659\n", encoding="utf-8")
            ext_inst_bad = self.tmp_root / "r5-h1-bad-cma-inst"
            (ext_inst_bad / "minecraft" / "config").mkdir(parents=True, exist_ok=True)
            (ext_inst_bad / "instance.cfg").write_text("name=Bad Cma Dir\n", encoding="utf-8")
            bad_cma_link = ext_inst_bad / "minecraft" / "config" / "cma"
            bad_cma_ok = False
            if config_mod.is_windows():
                mk2 = subprocess.run(
                    ["cmd", "/c", "mklink", "/J", str(bad_cma_link), str(real_cma_elsewhere)],
                    stdin=subprocess.DEVNULL,
                    capture_output=True,
                    text=True,
                    check=False,
                )
                bad_cma_ok = mk2.returncode == 0
            else:
                os.symlink(str(real_cma_elsewhere), str(bad_cma_link))
                bad_cma_ok = True
            self.assertTrue(bad_cma_ok)
            bad_inst_link = r5_instances / "linked-bad-cma"
            if config_mod.is_windows():
                subprocess.run(
                    ["cmd", "/c", "mklink", "/J", str(bad_inst_link), str(ext_inst_bad)],
                    stdin=subprocess.DEVNULL,
                    capture_output=True,
                    text=True,
                    check=True,
                )
            else:
                os.symlink(str(ext_inst_bad), str(bad_inst_link))
            try:
                with self.assertRaises(SafetyError) as ctx_bad_dir:
                    bridge_mod.resolve_bridge(
                        instance_id="linked-bad-cma",
                        base_url="http://127.0.0.1:47659",
                        prism_root=r5_prism,
                        shadow_workspace=r5_shadow,
                    )
                self.assertEqual(ctx_bad_dir.exception.error_code, "reparse_point_rejected")
                self.assertNotIn(tok_elsewhere, session_mod.discover_bridge_tokens(r5_prism))
            finally:
                try:
                    if config_mod.is_windows():
                        os.rmdir(str(bad_inst_link))
                        os.rmdir(str(bad_cma_link))
                    else:
                        bad_inst_link.unlink(missing_ok=True)
                        bad_cma_link.unlink(missing_ok=True)
                except OSError:
                    pass
        finally:
            try:
                if config_mod.is_windows():
                    os.rmdir(str(linked_inst))
                else:
                    linked_inst.unlink(missing_ok=True)
            except OSError:
                pass

    # --- R5-L-A: Reset barrier precision preserves independent targets ---

    def test_r5_la_reset_barrier_precision_preserves_independent_targets(self) -> None:
        from cma_cli.bridge import BridgeClient, BridgeConnection

        fake_tok = "R5LAFakeT0k3n_AbCdEfGhIjKlMnOpQrStUvWxYz123"
        pack_a_conn = BridgeConnection(
            base_url="http://127.0.0.1:47653",
            token=fake_tok,
            instance_id="pack-a",
            display_name="Shared Pack",
        )
        pack_b_conn = BridgeConnection(
            base_url="http://127.0.0.1:47654",
            token=fake_tok,
            instance_id="pack-b",
            display_name="Shared Pack",
        )

        def _fake_resolve_bridge(instance_id: str | None = None, **_kw: Any) -> BridgeConnection:
            ref = (instance_id or "").strip().lower()
            if ref in {"", "pack-a"}:
                return pack_a_conn
            if ref == "pack-b":
                return pack_b_conn
            raise UsageError(f"Unknown instance: {instance_id}", code="instance_not_found")

        def _fake_list_instances(_prism_root: Path, _shadow_ws: Path) -> list[dict[str, Any]]:
            return [
                {
                    "instanceId": "pack-a",
                    "name": "Shared Pack",
                    "running": True,
                    "bridge": {"enabled": True, "port": 47653},
                }
            ]

        def _fake_resolve_instance(ref: str, _prism_root: Path, _shadow_ws: Path) -> dict[str, Any]:
            low = ref.strip().lower()
            if low == "pack-a":
                return {"instanceId": "pack-a", "name": "Shared Pack", "running": True, "bridge": {"enabled": True, "port": 47653}}
            if low == "pack-b":
                # Same display name and configured default port 47653 as pack-a!
                return {"instanceId": "pack-b", "name": "Shared Pack", "running": False, "bridge": {"enabled": True, "port": 47653}}
            raise UsageError(f"Unknown instance: {ref}", code="instance_not_found")

        # 1. Explicit B running while implicit reset resolves A -> B finishes ALL 4 chunks!
        # 2. Implicit mutation already resolved to A while reset targets B -> A finishes ALL 4 chunks!
        scenarios = [
            ("explicit_b_vs_implicit_reset_a", {"instance": "pack-b"}, {"confirm": True}),
            ("implicit_a_vs_explicit_reset_b", {}, {"confirm": True, "instance": "pack-b"}),
        ]

        for label, mut_extra, reset_args in scenarios:
            with self.subTest(scenario=label):
                srv = self._make_server(initialize=False, default_instance=None)
                chunk1_entered = threading.Event()
                release_chunk1 = threading.Event()
                posted_chunks: list[str] = []
                tl_lock = threading.Lock()

                def _fake_status(self_client: BridgeClient) -> dict[str, Any]:
                    return {"armed": True, "maxEventWaitMillis": 5000}

                def _fake_submit_plan(
                    self_client: BridgeClient,
                    plan_obj: dict[str, Any],
                    *,
                    cancel_event: threading.Event | None = None,
                    **_kw: Any,
                ) -> dict[str, Any]:
                    if cancel_event is not None and cancel_event.is_set():
                        raise BridgeError("cancelled", code="cancelled")
                    with tl_lock:
                        posted_chunks.append(str(plan_obj.get("name") or ""))
                    return {"planId": str(uuid.uuid4())}

                def _fake_wait_plan(
                    self_client: BridgeClient,
                    plan_id: str,
                    *,
                    cancel_event: threading.Event | None = None,
                    **_kw: Any,
                ) -> dict[str, Any]:
                    if not chunk1_entered.is_set():
                        chunk1_entered.set()
                        release_chunk1.wait(timeout=3.0)
                    if cancel_event is not None and cancel_event.is_set():
                        raise BridgeError("cancelled", code="cancelled")
                    return {"plan": {"status": "SUCCEEDED", "message": "ok"}}

                def _fake_collect(self_client: BridgeClient, _plan_id: str) -> dict[str, Any]:
                    return {"failed": [], "succeeded": 1, "complete": True}

                def _fake_reset(self_client: BridgeClient) -> dict[str, Any]:
                    release_chunk1.set()
                    return {"reset": True}

                in_r, in_w = os.pipe()
                out_r, out_w = os.pipe()
                in_stream = os.fdopen(in_r, "rb", buffering=0)
                out_stream = os.fdopen(out_w, "wb", buffering=0)
                writer = os.fdopen(in_w, "wb", buffering=0)
                reader = os.fdopen(out_r, "rb", buffering=0)

                with mock.patch.object(mcp_mod, "resolve_bridge", side_effect=_fake_resolve_bridge), mock.patch.object(
                    mcp_mod, "list_instances", side_effect=_fake_list_instances
                ), mock.patch.object(
                    BridgeClient, "status", _fake_status
                ), mock.patch.object(
                    BridgeClient, "submit_plan", _fake_submit_plan
                ), mock.patch.object(
                    BridgeClient, "wait_plan", _fake_wait_plan
                ), mock.patch.object(
                    BridgeClient, "_collect_plan_step_outcomes", _fake_collect
                ), mock.patch.object(
                    BridgeClient, "reset", _fake_reset
                ):
                    th = threading.Thread(target=srv.serve_stdio, args=(in_stream, out_stream), daemon=True)
                    th.start()

                    def _send(obj: Any) -> None:
                        writer.write((json.dumps(obj) + "\n").encode("utf-8"))
                        writer.flush()

                    def _recv() -> Any:
                        raw = reader.readline()
                        self.assertTrue(raw, f"Unexpected EOF in {label}")
                        return json.loads(raw.decode("utf-8"))

                    try:
                        _send({"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": VALID_INIT_PARAMS})
                        _recv()
                        _send({"jsonrpc": "2.0", "method": "notifications/initialized"})

                        cmd_args = {"commands": [f"/say c{i}" for i in range(1, 5)], "chunk": 1, **mut_extra}
                        _send({"jsonrpc": "2.0", "id": 10, "method": "tools/call", "params": {"name": "cma_plan_commands", "arguments": cmd_args}})
                        self.assertTrue(chunk1_entered.wait(timeout=3.0), f"Chunk 1 never entered in {label}")

                        _send({"jsonrpc": "2.0", "id": 12, "method": "tools/call", "params": {"name": "cma_reset", "arguments": reset_args}})

                        got: dict[int, Any] = {}
                        for _ in range(2):
                            r = _recv()
                            got[r["id"]] = r

                        self.assertFalse(got[12]["result"]["isError"], f"Reset failed in {label}: {got[12]}")
                        self.assertFalse(got[10]["result"]["isError"], f"Independent mutation aborted in {label}: {got[10]}")
                        self.assertEqual(
                            posted_chunks,
                            ["cma-commands-1", "cma-commands-2", "cma-commands-3", "cma-commands-4"],
                            f"Independent mutation did not finish all chunks in {label}: {posted_chunks}",
                        )
                    finally:
                        release_chunk1.set()
                        try:
                            writer.close()
                        except OSError:
                            pass
                        th.join(timeout=3.0)
                        in_stream.close()
                        out_stream.close()
                        reader.close()

        # 3. Lifecycle tool on pack-b (sharing display name & configured default port 47653 with pack-a)
        #    MUST NOT be aborted by a reset on pack-a!
        srv_lc = self._make_server(initialize=False, allow_lifecycle=True, default_instance=None)
        ready_entered = threading.Event()
        release_ready = threading.Event()

        def _fake_ready_inst(inst: dict[str, Any], *, cancel_event: threading.Event | None = None, **_kw: Any) -> dict[str, Any]:
            ready_entered.set()
            release_ready.wait(timeout=3.0)
            if cancel_event is not None and cancel_event.is_set():
                raise BridgeError("cancelled", code="cancelled")
            return {"ready": True, "instanceId": inst["instanceId"]}

        def _fake_reset_lc(self_client: BridgeClient) -> dict[str, Any]:
            release_ready.set()
            return {"reset": True}

        in_r, in_w = os.pipe()
        out_r, out_w = os.pipe()
        in_stream = os.fdopen(in_r, "rb", buffering=0)
        out_stream = os.fdopen(out_w, "wb", buffering=0)
        writer = os.fdopen(in_w, "wb", buffering=0)
        reader = os.fdopen(out_r, "rb", buffering=0)

        with mock.patch.object(mcp_mod, "resolve_bridge", side_effect=_fake_resolve_bridge), mock.patch.object(
            mcp_mod, "resolve_instance", side_effect=_fake_resolve_instance
        ), mock.patch.object(
            mcp_mod, "_ready_instance", side_effect=_fake_ready_inst
        ), mock.patch.object(
            BridgeClient, "reset", _fake_reset_lc
        ):
            th = threading.Thread(target=srv_lc.serve_stdio, args=(in_stream, out_stream), daemon=True)
            th.start()

            def _send_lc(obj: Any) -> None:
                writer.write((json.dumps(obj) + "\n").encode("utf-8"))
                writer.flush()

            def _recv_lc() -> Any:
                raw = reader.readline()
                self.assertTrue(raw)
                return json.loads(raw.decode("utf-8"))

            try:
                _send_lc({"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": VALID_INIT_PARAMS})
                _recv_lc()
                _send_lc({"jsonrpc": "2.0", "method": "notifications/initialized"})

                _send_lc({"jsonrpc": "2.0", "id": 20, "method": "tools/call", "params": {"name": "cma_instance_ready", "arguments": {"instance": "pack-b", "confirm": True}}})
                self.assertTrue(ready_entered.wait(timeout=3.0))

                _send_lc({"jsonrpc": "2.0", "id": 21, "method": "tools/call", "params": {"name": "cma_reset", "arguments": {"confirm": True, "instance": "pack-a"}}})
                got_lc: dict[int, Any] = {}
                for _ in range(2):
                    r = _recv_lc()
                    got_lc[r["id"]] = r
                self.assertFalse(got_lc[21]["result"]["isError"], got_lc[21])
                self.assertFalse(got_lc[20]["result"]["isError"], f"pack-b ready aborted by pack-a reset: {got_lc[20]}")
            finally:
                release_ready.set()
                try:
                    writer.close()
                except OSError:
                    pass
                th.join(timeout=3.0)
                in_stream.close()
                out_stream.close()
                reader.close()

    # --- R5-L-B: POSIX component walk uses O_PATH/O_SEARCH for intermediate ancestors (traverses search-only dirs) ---

    def test_r5_lb_posix_walk_uses_o_path_for_ancestors_and_traverses_search_only_dir(self) -> None:
        from pathlib import PurePosixPath
        from types import SimpleNamespace

        dir_mode = stat.S_IFDIR | 0o755
        fake_st: Any = SimpleNamespace(st_mode=dir_mode, st_dev=1, st_ino=100, st_file_attributes=0)
        opened_flags: list[tuple[str, int]] = []
        next_fd = [500]

        def _spy_open(path_str: str, flags: int, *_a: Any, **_kw: Any) -> int:
            fd = next_fd[0]
            next_fd[0] += 1
            opened_flags.append((path_str, flags))
            return fd

        def _spy_open_at(part: str, flags: int, mode: int, *, dir_fd: int) -> int:
            fd = next_fd[0]
            next_fd[0] += 1
            opened_flags.append((part, flags))
            return fd

        spy_fs = bridge_mod._ExportFs(fstat=lambda _fd: fake_st, open_at=_spy_open_at)
        fake_o_path = 0x200000
        dir_nofollow = getattr(os, "O_DIRECTORY", 0) | getattr(os, "O_NOFOLLOW", 0)
        with mock.patch.object(os, "O_PATH", fake_o_path, create=True), mock.patch.object(
            os, "open", side_effect=_spy_open
        ), mock.patch.object(os, "close"):
            bridge_mod._posix_open_dir_component_walk(PurePosixPath("/alpha/beta/gamma"), fs=spy_fs)  # type: ignore[arg-type]

        expected_traverse = fake_o_path | dir_nofollow
        expected_final = os.O_RDONLY | dir_nofollow
        self.assertEqual(
            opened_flags,
            [
                ("/", expected_traverse),
                ("alpha", expected_traverse),
                ("beta", expected_traverse),
                ("gamma", expected_final),
            ],
        )

        # Anchor-only root path ("/") uses final_flags directly.
        opened_flags.clear()
        with mock.patch.object(os, "O_PATH", fake_o_path, create=True), mock.patch.object(
            os, "open", side_effect=_spy_open
        ), mock.patch.object(os, "close"):
            bridge_mod._posix_open_dir_component_walk(PurePosixPath("/"), fs=spy_fs)  # type: ignore[arg-type]
        self.assertEqual(opened_flags, [("/", expected_final)])

        # On real POSIX hosts, verify component walk + symlink rejection; when the platform exposes
        # O_PATH / O_SEARCH / O_EXEC (e.g. Linux), also verify traversing a 0o111 search-only ancestor.
        if os.name != "nt" and bridge_mod._supports_posix_dir_fd():
            has_search_open = any(hasattr(os, flag) for flag in ("O_PATH", "O_SEARCH", "O_EXEC"))
            anc = self.tmp_root / "r5-lb-search-only"
            leaf = anc / "sub" / "leaf"
            leaf.mkdir(parents=True, exist_ok=True)
            sym_target = self.tmp_root / "r5-lb-sym-target"
            sym_target.mkdir(parents=True, exist_ok=True)
            sym_child = anc / "sym"
            os.symlink(str(sym_target), str(sym_child))
            if has_search_open:
                os.chmod(anc, 0o111)
            try:
                if has_search_open and hasattr(os, "geteuid") and os.geteuid() != 0:
                    with self.assertRaises(PermissionError):
                        os.open(str(anc), os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
                fd = bridge_mod._posix_open_dir_component_walk(leaf)
                try:
                    st_fd = os.fstat(fd)
                    st_leaf = os.stat(leaf)
                    self.assertEqual((st_fd.st_dev, st_fd.st_ino), (st_leaf.st_dev, st_leaf.st_ino))
                finally:
                    os.close(fd)

                pinned = bridge_mod._open_pinned_existing_dir(leaf)
                pinned.close()

                with self.assertRaises(SafetyError) as ctx_sym:
                    bridge_mod._posix_open_dir_component_walk(sym_child)
                self.assertEqual(ctx_sym.exception.error_code, "reparse_point_rejected")
            finally:
                if has_search_open:
                    os.chmod(anc, 0o755)
                sym_child.unlink(missing_ok=True)

    # --- R5-L-C: Lock-free superseded response building & guarded _fire_done keeps workers alive ---

    def test_r5_lc_lock_free_superseded_response_and_guarded_fire_done(self) -> None:
        # 1. A raising on_done callback in _BoundedDaemonPool MUST NOT kill the worker thread!
        pool = mcp_mod._BoundedDaemonPool(max_workers=1, max_outstanding=4, thread_name_prefix="r5-lc-test")
        try:
            worker_thread = pool._workers[0]
            first_done = threading.Event()
            second_done = threading.Event()
            second_result: list[Any] = []

            def _boom_on_done(_h: mcp_mod._WorkHandle) -> None:
                first_done.set()
                raise BrokenPipeError("simulated broken stdout callback")

            def _ok_on_done(h: mcp_mod._WorkHandle) -> None:
                second_result.append(h.result())
                second_done.set()

            h1 = pool.submit(lambda: "first", _boom_on_done)
            self.assertIsNotNone(h1)
            self.assertTrue(first_done.wait(timeout=2.0))
            assert h1 is not None
            self.assertTrue(h1._done_event.wait(timeout=2.0))

            # Sole worker thread must STILL be alive and serve subsequent tasks!
            h2 = pool.submit(lambda: "second-survived", _ok_on_done)
            self.assertIsNotNone(h2)
            self.assertTrue(second_done.wait(timeout=2.0), "Worker thread died after failing on_done callback!")
            self.assertTrue(worker_thread.is_alive())
            self.assertEqual(second_result, ["second-survived"])
        finally:
            pool.shutdown(wait_timeout=2.0)

        # 2. _worker and _member_worker build _reset_superseded_response OUTSIDE self._inflight_lock!
        srv = self._make_server(initialize=False)
        lock_held_observations: list[bool] = []
        orig_build = srv._reset_superseded_response

        def _spy_build(req_id: str | int, msg: dict[str, Any], *, aborted: bool = False) -> dict[str, Any]:
            acquired = srv._inflight_lock.acquire(blocking=False)
            if acquired:
                srv._inflight_lock.release()
            lock_held_observations.append(not acquired)
            return orig_build(req_id, msg, aborted=aborted)

        blocker_started = threading.Event()
        release_blocker = threading.Event()

        def _hold(_args: dict[str, Any]) -> dict[str, Any]:
            blocker_started.set()
            release_blocker.wait(timeout=5.0)
            return srv._text_tool_result({"held": True})

        def _fake_reset(args: dict[str, Any]) -> dict[str, Any]:
            # Apply barrier without cancelling queued handles so _worker / _member_worker hit the superseded path directly!
            with srv._inflight_lock:
                for ent in srv._inflight.values():
                    if not ent.priority and ent.is_mutation:
                        ent.reset_superseded = True
                        ent.abort_event.set()
            return srv._text_tool_result({"reset": True})

        srv._tool_handlers["_test_hold"] = _hold
        srv._tool_schemas["_test_hold"] = {"type": "object", "properties": {}, "additionalProperties": False}
        srv._tool_handlers["cma_reset"] = _fake_reset

        in_r, in_w = os.pipe()
        out_r, out_w = os.pipe()
        in_stream = os.fdopen(in_r, "rb", buffering=0)
        out_stream = os.fdopen(out_w, "wb", buffering=0)
        writer = os.fdopen(in_w, "wb", buffering=0)
        reader = os.fdopen(out_r, "rb", buffering=0)

        with mock.patch.object(mcp_mod, "_MAX_STDIO_WORKERS", 1), mock.patch.object(
            srv, "_reset_superseded_response", side_effect=_spy_build
        ):
            th = threading.Thread(target=srv.serve_stdio, args=(in_stream, out_stream), daemon=True)
            th.start()

            def _send(obj: Any) -> None:
                writer.write((json.dumps(obj) + "\n").encode("utf-8"))
                writer.flush()

            def _recv() -> Any:
                raw = reader.readline()
                self.assertTrue(raw)
                return json.loads(raw.decode("utf-8"))

            try:
                _send({"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": VALID_INIT_PARAMS})
                _recv()
                _send({"jsonrpc": "2.0", "method": "notifications/initialized"})

                _send({"jsonrpc": "2.0", "id": 10, "method": "tools/call", "params": {"name": "_test_hold", "arguments": {}}})
                self.assertTrue(blocker_started.wait(timeout=2.0))

                # Queue both a single mutation (id 11 -> _worker) and a batch mutation (id 12 -> _member_worker)
                _send({"jsonrpc": "2.0", "id": 11, "method": "tools/call", "params": {"name": "cma_auth_arm", "arguments": {"action": "arm"}}})
                _send([{"jsonrpc": "2.0", "id": 12, "method": "tools/call", "params": {"name": "cma_auth_arm", "arguments": {"action": "arm"}}}])
                time.sleep(0.05)

                # Mark both queued entries superseded without pool.cancel so both workers enter _worker/_member_worker!
                _send({"jsonrpc": "2.0", "id": 13, "method": "tools/call", "params": {"name": "cma_reset", "arguments": {"confirm": True}}})
                r13 = _recv()
                self.assertEqual(r13["id"], 13)
                self.assertFalse(r13["result"]["isError"])

                release_blocker.set()
                got_other: list[Any] = [_recv() for _ in range(3)]
                self.assertEqual(len(got_other), 3)
                self.assertGreaterEqual(len(lock_held_observations), 2)
                self.assertTrue(
                    all(held is False for held in lock_held_observations),
                    f"_inflight_lock was held while building reset_superseded response: {lock_held_observations}",
                )
            finally:
                release_blocker.set()
                try:
                    writer.close()
                except OSError:
                    pass
                th.join(timeout=3.0)
                in_stream.close()
                out_stream.close()
                reader.close()

    def test_live_pipe_stdio_tools_call_does_not_deadlock_on_git_subprocess(self) -> None:
        """Gap #5 P0 regression: live open stdin pipe on Windows/Linux must never deadlock `tools/call` via git subprocess."""
        env = os.environ.copy()
        env["CMA_PRISM_ROOT"] = str(self.prism_root)
        env["CMA_SHADOW_ROOT"] = str(self.shadow_root)
        env["PYTHONUNBUFFERED"] = "1"
        proc = subprocess.Popen(
            [sys.executable, "-B", "-m", "cma_cli", "mcp", "--default-instance", self.instance_id],
            cwd=str(REPO_ROOT),
            env=env,
            stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,
            stderr=subprocess.DEVNULL,
            text=True,
            encoding="utf-8",
            bufsize=1,
        )
        assert proc.stdin is not None and proc.stdout is not None

        def _rpc(msg: dict[str, Any], timeout: float = 10.0) -> dict[str, Any]:
            proc.stdin.write(json.dumps(msg) + "\n")
            proc.stdin.flush()
            out: list[str] = [""]

            def _rd() -> None:
                out[0] = proc.stdout.readline()

            t = threading.Thread(target=_rd, daemon=True)
            t.start()
            t.join(timeout)
            self.assertFalse(t.is_alive(), f"MCP stdio deadlocked waiting for response to {msg}")
            self.assertTrue(out[0], f"MCP stdio closed early on {msg}")
            return json.loads(out[0])

        try:
            r_init = _rpc({"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": VALID_INIT_PARAMS})
            self.assertIn("result", r_init)
            proc.stdin.write(json.dumps({"jsonrpc": "2.0", "method": "notifications/initialized"}) + "\n")
            proc.stdin.flush()
            # Keep stdin open (no EOF!) while calling tools that invoke resolve_paths() -> _git_origin_identity()
            r_sess = _rpc({"jsonrpc": "2.0", "id": 2, "method": "tools/call", "params": {"name": "cma_session_status", "arguments": {}}})
            self.assertEqual(r_sess["id"], 2)
            self.assertFalse(r_sess["result"]["isError"])
            r_inst = _rpc(
                {"jsonrpc": "2.0", "id": 3, "method": "tools/call", "params": {"name": "cma_instances", "arguments": {"query": self.instance_id}}}
            )
            self.assertEqual(r_inst["id"], 3)
            self.assertFalse(r_inst["result"]["isError"])
            inst_payload = json.loads(r_inst["result"]["content"][0]["text"])
            self.assertEqual(inst_payload["count"], 1)
            self.assertEqual(inst_payload["instances"][0]["instanceId"], self.instance_id)
        finally:
            try:
                proc.stdin.close()
            except OSError:
                pass
            try:
                proc.wait(timeout=10)
            except subprocess.TimeoutExpired:
                proc.kill()
                proc.wait(timeout=5)
            if proc.stdout:
                proc.stdout.close()

    def test_unhandled_worker_exception_returns_jsonrpc_internal_error(self) -> None:
        """Gap #6 P0/P1 regression: unhandled worker exceptions in single and batch dispatch must emit -32603, never hang."""
        srv = CmaMcpServer(
            repo=REPO_ROOT,
            prism=self.prism_root,
            shadow=self.shadow_root,
            default_instance=self.instance_id,
            allow_lifecycle=False,
        )
        r_in, w_in = os.pipe()
        r_out, w_out = os.pipe()
        in_stream = os.fdopen(r_in, "rb", buffering=0)
        writer = os.fdopen(w_in, "wb", buffering=0)
        out_stream = os.fdopen(w_out, "wb", buffering=0)
        reader = os.fdopen(r_out, "rb", buffering=0)

        orig_handle = srv.handle_message

        def _exploding_handle(msg: Any, **kwargs: Any) -> Any:
            if isinstance(msg, dict) and msg.get("method") == "tools/call":
                raise RuntimeError(f"synthetic worker crash with secret {VALID_TOKEN}")
            return orig_handle(msg, **kwargs)

        th = threading.Thread(target=srv.serve_stdio, args=(in_stream, out_stream), daemon=True)
        with mock.patch.object(srv, "handle_message", side_effect=_exploding_handle):
            th.start()
            try:
                writer.write((json.dumps({"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": VALID_INIT_PARAMS}) + "\n").encode("utf-8"))
                writer.flush()
                self.assertIn("result", json.loads(reader.readline().decode("utf-8")))
                writer.write((json.dumps({"jsonrpc": "2.0", "method": "notifications/initialized"}) + "\n").encode("utf-8"))
                writer.flush()

                # Single tools/call crash must return JSON-RPC -32603 (and redact token!)
                writer.write((json.dumps({"jsonrpc": "2.0", "id": 20, "method": "tools/call", "params": {"name": "cma_guide", "arguments": {}}}) + "\n").encode("utf-8"))
                writer.flush()
                r20 = json.loads(reader.readline().decode("utf-8"))
                self.assertEqual(r20["id"], 20)
                self.assertEqual(r20["error"]["code"], -32603)
                self.assertNotIn(VALID_TOKEN, json.dumps(r20))

                # Batch tools/call crash must also return JSON-RPC -32603
                writer.write((json.dumps([{"jsonrpc": "2.0", "id": 21, "method": "tools/call", "params": {"name": "cma_guide", "arguments": {}}}]) + "\n").encode("utf-8"))
                writer.flush()
                r21_batch = json.loads(reader.readline().decode("utf-8"))
                self.assertIsInstance(r21_batch, list)
                self.assertEqual(r21_batch[0]["id"], 21)
                self.assertEqual(r21_batch[0]["error"]["code"], -32603)
                self.assertNotIn(VALID_TOKEN, json.dumps(r21_batch))
            finally:
                try:
                    writer.close()
                except OSError:
                    pass
                th.join(timeout=3.0)
                in_stream.close()
                out_stream.close()
                reader.close()

    def test_mcp_live_trial_p1_and_p2_enhancements(self) -> None:
        """Regressions for Gaps #4, #7, #9, #10, #11, #12: status pid, instances query, call timeout_ticks, ready world_folder_id, gap defaults & suggested array."""
        srv = self._make_server(allow_lifecycle=True)

        # Gap #10: cma_status exposes pid, startTimeUtc, and process object
        res_st, p_st = self._call_tool(srv, "cma_status")
        self.assertFalse(res_st["isError"])
        self.assertEqual(p_st["pid"], os.getpid())
        self.assertIn("startTimeUtc", p_st)
        self.assertEqual(p_st["process"]["pid"], os.getpid())
        self.assertTrue(p_st["process"]["running"])

        # Gap #7: cma_instances supports case-insensitive query filter
        res_q1, p_q1 = self._call_tool(srv, "cma_instances", {"query": self.instance_id.upper()})
        self.assertFalse(res_q1["isError"])
        self.assertEqual(p_q1["count"], 1)
        res_q0, p_q0 = self._call_tool(srv, "cma_instances", {"query": "no-such-instance-xyz"})
        self.assertFalse(res_q0["isError"])
        self.assertEqual(p_q0["count"], 0)

        # Gap #11: cma_call derives timeout_ticks and matching wall_timeout when omitted
        captured_timeouts: list[tuple[int, float]] = []
        orig_call_action = mcp_mod.BridgeClient.call_action

        def _spy_call_action(client_self: Any, action: str, arguments: Any = None, **kwargs: Any) -> Any:
            captured_timeouts.append((int(kwargs.get("timeout_ticks", -1)), float(kwargs.get("wall_timeout", -1.0))))
            return orig_call_action(client_self, action, arguments, **kwargs)

        with mock.patch.object(mcp_mod.BridgeClient, "call_action", _spy_call_action):
            self._call_tool(srv, "cma_call", {"action": "client.state", "arguments": {}})
            self._call_tool(srv, "cma_call", {"action": "client.state", "arguments": {"timeoutTicks": 1200}})
            self._call_tool(srv, "cma_call", {"action": "client.state", "arguments": {"timeoutTicks": 6000}})
            self._call_tool(srv, "cma_call", {"action": "client.state", "arguments": {}, "wall_timeout": 90})
            self._call_tool(srv, "cma_call", {"action": "client.state", "arguments": {"timeoutTicks": 1200}, "timeout_ticks": 500})
        self.assertEqual(
            captured_timeouts,
            [(200, 180.0), (1400, 180.0), (6200, 340.0), (1800, 90.0), (500, 180.0)],
        )

        # Gap #9: cma_instance_ready forwards world_folder_id
        with mock.patch.object(mcp_mod, "_ready_instance", return_value={"ready": True}) as ready_mock:
            res_r, _ = self._call_tool(
                srv,
                "cma_instance_ready",
                {"instance": self.instance_id, "confirm": True, "world_folder_id": "CopiedWorld_01"},
            )
            self.assertFalse(res_r["isError"])
            self.assertEqual(ready_mock.call_args.kwargs.get("world_folder_id"), "CopiedWorld_01")

        # Gaps #4 & #12: cma_session_gap defaults cma_version/update_status and accepts suggested as list[str]
        out_buf = io.StringIO()
        with mock.patch.object(session_mod, "sync_audit_history", return_value={"synchronized": 0, "historyRoot": ""}):
            with contextlib.redirect_stdout(out_buf):
                rc = cli.main(
                    ["session", "start", "--agent", "mcp-gap-test", "--purpose", "Verify gap defaults", "--skip-update-check", "--json"]
                )
        self.assertEqual(rc, EXIT_OK)
        res_g, p_g = self._call_tool(
            srv,
            "cma_session_gap",
            {
                "task": "Verify omitted version and suggested array",
                "phase": "in-client",
                "expected": "Defaults applied cleanly",
                "actual": "Synthetic gap test",
                "attempted": ["cma_status"],
                "suggested": ["First suggestion", "Second suggestion"],
            },
        )
        self.assertFalse(res_g["isError"], f"Unexpected gap failure: {p_g}")
        self.assertTrue(p_g["filed"])
        saved_gap = json.loads(Path(p_g["path"]).read_text(encoding="utf-8"))
        self.assertEqual(saved_gap["cmaVersion"], mcp_mod.__version__)
        self.assertEqual(saved_gap["updateStatus"], "not-checked")
        self.assertIn("First suggestion", saved_gap["suggestedCapability"])
        self.assertIn("Second suggestion", saved_gap["suggestedCapability"])

    # --- R6-L1: Queued unresolved implicit request survives unrelated target reset and still aborts on same-target reset ---

    def test_r6_l1_queued_implicit_reset_precision(self) -> None:
        from cma_cli.bridge import BridgeClient, BridgeConnection

        fake_tok = "R6L1FakeT0k3n_AbCdEfGhIjKlMnOpQrStUvWxYz123"
        pack_a_conn = BridgeConnection(
            base_url="http://127.0.0.1:47661",
            token=fake_tok,
            instance_id="pack-a",
            display_name="Pack A",
        )
        pack_b_conn = BridgeConnection(
            base_url="http://127.0.0.1:47662",
            token=fake_tok,
            instance_id="pack-b",
            display_name="Pack B",
        )

        def _fake_resolve_bridge(instance_id: str | None = None, **_kw: Any) -> BridgeConnection:
            ref = (instance_id or "").strip().lower()
            if ref in {"", "pack-a"}:
                return pack_a_conn
            if ref == "pack-b":
                return pack_b_conn
            raise UsageError(f"Unknown instance: {instance_id}", code="instance_not_found")

        def _fake_list_instances(_prism_root: Path, _shadow_ws: Path) -> list[dict[str, Any]]:
            return [
                {
                    "instanceId": "pack-a",
                    "name": "Pack A",
                    "running": True,
                    "bridge": {"enabled": True, "port": 47661},
                }
            ]

        # Scenario 1: Queued implicit mutation (resolves to pack-a) while reset targets pack-b -> runs to completion!
        # Scenario 2: Queued implicit mutation (resolves to pack-a) while reset targets pack-a -> rejected before any submit_plan!
        for label, reset_target, expect_error in (
            ("queued_implicit_a_vs_reset_b", "pack-b", False),
            ("queued_implicit_a_vs_reset_a", "pack-a", True),
        ):
            with self.subTest(scenario=label):
                srv = self._make_server(initialize=False, default_instance=None)
                srv.max_outstanding_requests = 8
                blocker_started = threading.Event()
                release_blocker = threading.Event()
                submitted: list[str] = []

                def _hold(_args: dict[str, Any]) -> dict[str, Any]:
                    blocker_started.set()
                    release_blocker.wait(timeout=5.0)
                    return srv._text_tool_result({"held": True})

                srv._tool_handlers["_test_hold"] = _hold
                srv._tool_schemas["_test_hold"] = {"type": "object", "properties": {}, "additionalProperties": False}

                def _fake_status(self_client: BridgeClient) -> dict[str, Any]:
                    return {"armed": True, "maxEventWaitMillis": 5000}

                def _fake_submit_plan(self_client: BridgeClient, plan_obj: dict[str, Any], **_kw: Any) -> dict[str, Any]:
                    submitted.append(str(plan_obj.get("name") or ""))
                    return {"planId": str(uuid.uuid4())}

                def _fake_wait_plan(self_client: BridgeClient, _plan_id: str, **_kw: Any) -> dict[str, Any]:
                    return {"plan": {"status": "SUCCEEDED", "message": "ok"}}

                def _fake_collect(self_client: BridgeClient, _plan_id: str) -> dict[str, Any]:
                    return {"failed": [], "succeeded": 1, "complete": True}

                def _fake_reset(self_client: BridgeClient) -> dict[str, Any]:
                    return {"reset": True}

                in_r, in_w = os.pipe()
                out_r, out_w = os.pipe()
                in_stream = os.fdopen(in_r, "rb", buffering=0)
                out_stream = os.fdopen(out_w, "wb", buffering=0)
                writer = os.fdopen(in_w, "wb", buffering=0)
                reader = os.fdopen(out_r, "rb", buffering=0)

                with mock.patch.object(mcp_mod, "_MAX_STDIO_WORKERS", 1), mock.patch.object(
                    mcp_mod, "resolve_bridge", side_effect=_fake_resolve_bridge
                ), mock.patch.object(
                    mcp_mod, "list_instances", side_effect=_fake_list_instances
                ), mock.patch.object(
                    BridgeClient, "status", _fake_status
                ), mock.patch.object(
                    BridgeClient, "submit_plan", _fake_submit_plan
                ), mock.patch.object(
                    BridgeClient, "wait_plan", _fake_wait_plan
                ), mock.patch.object(
                    BridgeClient, "_collect_plan_step_outcomes", _fake_collect
                ), mock.patch.object(
                    BridgeClient, "reset", _fake_reset
                ):
                    th = threading.Thread(target=srv.serve_stdio, args=(in_stream, out_stream), daemon=True)
                    th.start()

                    def _send(obj: Any) -> None:
                        writer.write((json.dumps(obj) + "\n").encode("utf-8"))
                        writer.flush()

                    def _recv() -> Any:
                        raw = reader.readline()
                        self.assertTrue(raw, f"Unexpected EOF in {label}")
                        return json.loads(raw.decode("utf-8"))

                    try:
                        _send({"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": VALID_INIT_PARAMS})
                        _recv()
                        _send({"jsonrpc": "2.0", "method": "notifications/initialized"})

                        # Hold sole worker so implicit mutation stays queued & unresolved.
                        _send({"jsonrpc": "2.0", "id": 10, "method": "tools/call", "params": {"name": "_test_hold", "arguments": {}}})
                        self.assertTrue(blocker_started.wait(timeout=3.0))

                        # Queue implicit cma_plan_commands (no `instance`, no default_instance).
                        _send(
                            {
                                "jsonrpc": "2.0",
                                "id": 11,
                                "method": "tools/call",
                                "params": {"name": "cma_plan_commands", "arguments": {"commands": ["/say hi"], "chunk": 1}},
                            }
                        )
                        time.sleep(0.05)

                        # Priority reset on reset_target while worker is still blocked.
                        _send(
                            {
                                "jsonrpc": "2.0",
                                "id": 12,
                                "method": "tools/call",
                                "params": {"name": "cma_reset", "arguments": {"confirm": True, "instance": reset_target}},
                            }
                        )
                        r12 = _recv()
                        self.assertEqual(r12["id"], 12)
                        self.assertFalse(r12["result"]["isError"], r12)

                        # Release worker and collect hold (10) + queued implicit call (11).
                        release_blocker.set()
                        got: dict[int, Any] = {}
                        for _ in range(2):
                            r = _recv()
                            got[r["id"]] = r
                        self.assertFalse(got[10]["result"]["isError"])
                        if expect_error:
                            self.assertTrue(got[11]["result"]["isError"], got[11])
                            err = json.loads(got[11]["result"]["content"][0]["text"])["error"]
                            self.assertIn(err["code"], {"reset_aborted", "reset_superseded"})
                            self.assertEqual(submitted, [], "Queued implicit call targeting reset instance must never submit_plan")
                        else:
                            self.assertFalse(got[11]["result"]["isError"], got[11])
                            self.assertEqual(len(submitted), 1, "Queued implicit call targeting pack-a must run after reset of pack-b")
                    finally:
                        release_blocker.set()
                        try:
                            writer.close()
                        except OSError:
                            pass
                        th.join(timeout=3.0)
                        in_stream.close()
                        out_stream.close()
                        reader.close()

    # --- R6-L2: Token discovery parity for linked prismlauncher.cfg, last-wins InstanceDir, and >200 instances ---

    def test_r6_l2_token_discovery_parity_linked_cfg_last_wins_and_over_200_instances(self) -> None:
        r6_prism = self.tmp_root / "r6-l2-prism"
        r6_prism.mkdir(parents=True, exist_ok=True)
        custom_instances = self.tmp_root / "r6-l2-custom-instances"
        custom_instances.mkdir(parents=True, exist_ok=True)
        r6_shadow = self.tmp_root / "r6-l2-shadow"
        r6_shadow.mkdir(parents=True, exist_ok=True)

        # Create 205 instances so an alphabetical late entry exceeds the legacy 200 cap.
        for i in range(205):
            (custom_instances / f"inst-{i:03d}").mkdir(exist_ok=True)
        target_inst = custom_instances / "zzz-late-pack"
        target_cma = target_inst / "minecraft" / "config" / "cma"
        target_cma.mkdir(parents=True, exist_ok=True)
        (target_inst / "instance.cfg").write_text("name=Late Pack\n", encoding="utf-8")
        (target_cma / "cma-client.toml").write_text("enabled = true\nport = 47669\n", encoding="utf-8")
        tok_val = "R6L2LateCustomDirT0k3n_AbCdEfGhIjKlMnOpQrSt"
        (target_cma / "bridge-token.txt").write_text(tok_val + "\n", encoding="utf-8")

        # prismlauncher.cfg has duplicate InstanceDir entries (last-wins) and uses a real symlink when OS permits.
        real_cfg_path = self.tmp_root / "r6-l2-real-prismlauncher.cfg"
        real_cfg_path.write_text(
            f"InstanceDir=ignored-first\nInstanceDir={custom_instances}\n",
            encoding="utf-8",
        )
        cfg_path = r6_prism / "prismlauncher.cfg"
        created_cfg_symlink = False
        try:
            os.symlink(str(real_cfg_path), str(cfg_path))
            created_cfg_symlink = True
        except (OSError, NotImplementedError):
            cfg_path.write_text(real_cfg_path.read_text(encoding="utf-8"), encoding="utf-8")

        try:
            conn = bridge_mod.resolve_bridge(
                instance_id="zzz-late-pack",
                base_url="http://127.0.0.1:47669",
                prism_root=r6_prism,
                shadow_workspace=r6_shadow,
            )
            self.assertEqual(conn.token, tok_val)
            discovered = session_mod.discover_bridge_tokens(r6_prism)
            self.assertIn(tok_val, discovered)
        finally:
            if created_cfg_symlink:
                cfg_path.unlink(missing_ok=True)

    def test_bounded_daemon_pool_survives_custom_base_exception_and_emits_32603(self) -> None:
        class _CustomBaseBoom(BaseException):
            pass

        # 1. Direct _BoundedDaemonPool resilience: sole worker survives a custom BaseException
        #    even when on_done calls h.result() without catching BaseException.
        pool = mcp_mod._BoundedDaemonPool(max_workers=1, max_outstanding=4, thread_name_prefix="cma-test-base")
        try:
            done1 = threading.Event()
            done2 = threading.Event()
            res2: list[Any] = []

            def _boom_fn() -> Any:
                raise _CustomBaseBoom("direct-pool-boom")

            def _boom_done(h: Any) -> None:
                try:
                    h.result()
                finally:
                    done1.set()

            def _ok_done(h: Any) -> None:
                res2.append(h.result())
                done2.set()

            h1 = pool.submit(_boom_fn, _boom_done)
            self.assertIsNotNone(h1)
            self.assertTrue(done1.wait(timeout=3.0))

            h2 = pool.submit(lambda: "still-alive", _ok_done)
            self.assertIsNotNone(h2)
            self.assertTrue(done2.wait(timeout=3.0), "Sole worker thread died after custom BaseException")
            self.assertEqual(res2, ["still-alive"])
        finally:
            pool.shutdown(wait_timeout=1.0)

        # 2. serve_stdio single & batch async requests on a 1-worker pool:
        #    custom BaseException returns JSON-RPC -32603 and keeps the sole worker alive!
        srv = self._make_server()

        def _raise_custom_base(_args: dict[str, Any]) -> dict[str, Any]:
            raise _CustomBaseBoom("worker-custom-base")

        def _raise_system_exit(_args: dict[str, Any]) -> dict[str, Any]:
            raise SystemExit(1)

        def _return_ok(_args: dict[str, Any]) -> dict[str, Any]:
            return srv._text_tool_result({"ok": True})

        srv._tool_handlers["_test_base_boom"] = _raise_custom_base
        srv._tool_schemas["_test_base_boom"] = {"type": "object", "properties": {}, "additionalProperties": False}
        srv._tool_handlers["_test_sys_exit"] = _raise_system_exit
        srv._tool_schemas["_test_sys_exit"] = {"type": "object", "properties": {}, "additionalProperties": False}
        srv._tool_handlers["_test_ok"] = _return_ok
        srv._tool_schemas["_test_ok"] = {"type": "object", "properties": {}, "additionalProperties": False}

        r_in, w_in = os.pipe()
        r_out, w_out = os.pipe()
        in_stream = os.fdopen(r_in, "rb", buffering=0)
        writer = os.fdopen(w_in, "wb", buffering=0)
        out_stream = os.fdopen(w_out, "wb", buffering=0)
        reader = os.fdopen(r_out, "rb", buffering=0)

        with mock.patch.object(mcp_mod, "_MAX_STDIO_WORKERS", 1):
            th = threading.Thread(target=srv.serve_stdio, args=(in_stream, out_stream), daemon=True)
            th.start()

            def _send(obj: Any) -> None:
                writer.write((json.dumps(obj) + "\n").encode("utf-8"))
                writer.flush()

            def _recv() -> Any:
                raw = reader.readline()
                self.assertTrue(raw, "Unexpected EOF waiting for MCP response")
                return json.loads(raw.decode("utf-8"))

            try:
                _send({"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": VALID_INIT_PARAMS})
                _recv()
                _send({"jsonrpc": "2.0", "method": "notifications/initialized"})

                # Single request raising custom BaseException -> -32603 error frame
                _send({"jsonrpc": "2.0", "id": 10, "method": "tools/call", "params": {"name": "_test_base_boom", "arguments": {}}})
                r10 = _recv()
                self.assertEqual(r10["id"], 10)
                self.assertEqual(r10["error"]["code"], -32603)
                self.assertIn("_CustomBaseBoom", r10["error"]["message"])

                # Follow-up request proves the sole worker thread is still alive
                _send({"jsonrpc": "2.0", "id": 11, "method": "tools/call", "params": {"name": "_test_ok", "arguments": {}}})
                r11 = _recv()
                self.assertEqual(r11["id"], 11)
                self.assertFalse(r11["result"]["isError"])

                # Batch containing a custom BaseException member + a healthy member -> -32603 + ok
                _send(
                    [
                        {"jsonrpc": "2.0", "id": 20, "method": "tools/call", "params": {"name": "_test_base_boom", "arguments": {}}},
                        {"jsonrpc": "2.0", "id": 21, "method": "tools/call", "params": {"name": "_test_ok", "arguments": {}}},
                    ]
                )
                batch_resp = _recv()
                self.assertIsInstance(batch_resp, list)
                by_id = {item["id"]: item for item in batch_resp}
                self.assertEqual(by_id[20]["error"]["code"], -32603)
                self.assertIn("_CustomBaseBoom", by_id[20]["error"]["message"])
                self.assertFalse(by_id[21]["result"]["isError"])

                # Final request proves sole worker is still alive after batch BaseException
                _send({"jsonrpc": "2.0", "id": 22, "method": "tools/call", "params": {"name": "_test_ok", "arguments": {}}})
                r22 = _recv()
                self.assertEqual(r22["id"], 22)
                self.assertFalse(r22["result"]["isError"])

                # SystemExit inside a worker tool returns -32603 and keeps the sole worker alive!
                _send({"jsonrpc": "2.0", "id": 23, "method": "tools/call", "params": {"name": "_test_sys_exit", "arguments": {}}})
                r23 = _recv()
                self.assertEqual(r23["id"], 23)
                self.assertEqual(r23["error"]["code"], -32603)
                self.assertIn("SystemExit", r23["error"]["message"])

                _send({"jsonrpc": "2.0", "id": 24, "method": "tools/call", "params": {"name": "_test_ok", "arguments": {}}})
                r24 = _recv()
                self.assertEqual(r24["id"], 24)
                self.assertFalse(r24["result"]["isError"])
            finally:
                try:
                    writer.close()
                except OSError:
                    pass
                th.join(timeout=3.0)
                in_stream.close()
                out_stream.close()
                reader.close()

    def test_no_repo_shadow_workspace_and_no_observe_forwarding(self) -> None:
        # 1. No-repo mode mirrors _resolve_cli_roots: never creates $WORKSPACES/<basename(cwd)>
        no_repo_shadow = self.tmp_root / "no-repo-shadow"
        no_repo_cwd = self.tmp_root / "unrelated-cwd-name"
        no_repo_cwd.mkdir(parents=True, exist_ok=True)
        srv_norepo = CmaMcpServer(
            repo=None,
            prism=self.prism_root,
            shadow=no_repo_shadow,
            allow_lifecycle=True,
        )
        old_cwd = Path.cwd()
        try:
            os.chdir(no_repo_cwd)
            with mock.patch.object(
                mcp_mod,
                "resolve_paths",
                side_effect=UsageError("Repository not found", code="repo_not_found"),
            ):
                p_root, s_ws = srv_norepo._resolve_prism_and_shadow(ensure_shadow=True)
        finally:
            os.chdir(old_cwd)
        self.assertEqual(p_root, Path(os.path.abspath(str(self.prism_root))))
        expected_ws = Path(os.path.abspath(str(no_repo_shadow))) / "CodexMinecraftAugment"
        self.assertEqual(s_ws, expected_ws)
        self.assertFalse((no_repo_shadow / "unrelated-cwd-name").exists())
        self.assertFalse(expected_ws.exists())

        # Existing markerless CodexMinecraftAugment dir fails closed on ensure_shadow=True
        expected_ws.mkdir(parents=True, exist_ok=True)
        with mock.patch.object(
            mcp_mod,
            "resolve_paths",
            side_effect=UsageError("Repository not found", code="repo_not_found"),
        ):
            with self.assertRaises(SafetyError) as ctx_col:
                srv_norepo._resolve_prism_and_shadow(ensure_shadow=True)
        self.assertEqual(ctx_col.exception.error_code, "shadow_collision")

        # 2. cma_instance_ready exposes no_observe boolean and forwards skip_observe
        srv = self._make_server(allow_lifecycle=True)
        ready_tool = next(t for t in srv._tool_defs if t["name"] == "cma_instance_ready")
        no_obs_schema = ready_tool["inputSchema"]["properties"].get("no_observe")
        self.assertIsInstance(no_obs_schema, dict)
        self.assertEqual(no_obs_schema.get("type"), "boolean")

        with mock.patch.object(mcp_mod, "_ready_instance", return_value={"ready": True}) as ready_mock:
            res_true, _ = self._call_tool(
                srv,
                "cma_instance_ready",
                {"instance": self.instance_id, "confirm": True, "no_observe": True},
            )
            self.assertFalse(res_true["isError"])
            self.assertIs(ready_mock.call_args.kwargs.get("skip_observe"), True)

            res_default, _ = self._call_tool(
                srv,
                "cma_instance_ready",
                {"instance": self.instance_id, "confirm": True},
            )
            self.assertFalse(res_default["isError"])
            self.assertIs(ready_mock.call_args.kwargs.get("skip_observe"), False)

    def test_no_repo_export_fails_closed_without_creating_markerless_shadow(self) -> None:
        fresh_shadow = self.tmp_root / "no-repo-export-shadow"
        expected_ws = Path(os.path.abspath(str(fresh_shadow))) / "CodexMinecraftAugment"
        srv = CmaMcpServer(
            repo=None,
            prism=self.prism_root,
            shadow=fresh_shadow,
            default_instance=self.instance_id,
            allow_lifecycle=True,
        )
        init_resp = srv.handle_message({"jsonrpc": "2.0", "id": 0, "method": "initialize", "params": VALID_INIT_PARAMS})
        assert init_resp is not None and "result" in init_resp, init_resp
        srv.handle_message({"jsonrpc": "2.0", "method": "notifications/initialized"})

        with mock.patch.object(
            mcp_mod,
            "resolve_paths",
            side_effect=UsageError("Repository not found", code="repo_not_found"),
        ):
            # Read-only export root resolution (ensure=False) still works without creating dirs
            ro_root = srv._resolve_export_root(ensure=False)
            self.assertEqual(ro_root, expected_ws / "mcp-exports")
            self.assertFalse(expected_ws.exists())

            # First and second cma_export calls fail closed without creating markerless shadow workspace
            for _ in range(2):
                res_exp, payload_exp = self._call_tool(
                    srv,
                    "cma_export",
                    {
                        "kind": "observation",
                        "relative_path": "shot.png",
                        "instance": self.instance_id,
                    },
                )
                self.assertTrue(res_exp["isError"])
                self.assertEqual(payload_exp["error"]["code"], "shadow_uninitialized")
                self.assertFalse(expected_ws.exists())

            # Subsequent cma_instance_ready succeeds with no shadow_collision
            with mock.patch.object(mcp_mod, "_ready_instance", return_value={"ready": True}) as ready_mock:
                res_ready, _ = self._call_tool(
                    srv,
                    "cma_instance_ready",
                    {"instance": self.instance_id, "confirm": True, "no_observe": True},
                )
            self.assertFalse(res_ready["isError"])
            self.assertIs(ready_mock.call_args.kwargs.get("skip_observe"), True)
            self.assertFalse(expected_ws.exists())

    def test_all_mcp_tools_declare_explicit_boolean_annotations_and_descriptions(self) -> None:
        import re

        hint_keys = ("readOnlyHint", "destructiveHint", "idempotentHint", "openWorldHint")
        expected_python: dict[str, tuple[bool, bool, bool, bool]] = {
            "cma_instances": (True, False, True, False),
            "cma_set_default_instance": (False, False, True, False),
            "cma_status": (True, False, True, False),
            "cma_actions_list": (True, False, True, False),
            "cma_action_schema": (True, False, True, False),
            "cma_call": (False, True, False, True),
            "cma_events": (True, False, True, False),
            "cma_observe": (False, False, False, False),
            "cma_artifacts_list": (True, False, True, False),
            "cma_artifact_read": (True, False, True, False),
            "cma_export": (False, True, False, False),
            "cma_plan_run": (False, True, False, True),
            "cma_plan_commands": (False, True, False, True),
            "cma_plan_status": (True, False, True, False),
            "cma_plan_cancel": (False, True, True, False),
            "cma_auth_arm": (False, False, True, False),
            "cma_lease": (False, True, False, False),
            "cma_reset": (False, True, False, False),
            "cma_guide": (True, False, True, False),
            "cma_session_status": (True, False, True, False),
            "cma_session_event": (False, False, False, False),
            "cma_session_gap": (False, False, False, False),
            "cma_instance_launch": (False, False, False, True),
            "cma_instance_ready": (False, False, False, True),
            "cma_instance_quit": (False, True, False, False),
        }
        srv = self._make_server(allow_lifecycle=True)
        tools = srv.handle_message({"jsonrpc": "2.0", "id": 1, "method": "tools/list"})["result"]["tools"]
        by_name = {t["name"]: t for t in tools}
        self.assertEqual(set(by_name.keys()), set(expected_python.keys()))
        for name, expected_tuple in expected_python.items():
            tool = by_name[name]
            desc = tool.get("description")
            self.assertIsInstance(desc, str, name)
            self.assertTrue(desc.strip(), f"Blank description for {name}")
            ann = tool.get("annotations")
            self.assertIsInstance(ann, dict, f"Missing annotations for {name}")
            self.assertEqual(set(ann.keys()), set(hint_keys), name)
            for key, exp_val in zip(hint_keys, expected_tuple):
                self.assertIs(type(ann[key]), bool, f"{name}.{key} must be exact bool")
                self.assertIs(ann[key], exp_val, f"{name}.{key} mismatch")

        expected_csharp: dict[str, tuple[bool, bool, bool, bool]] = {
            "minecraft_instances": (True, False, True, False),
            "minecraft_attach": (False, False, False, False),
            "minecraft_observe": (False, False, False, False),
            "minecraft_schema": (False, False, False, False),
            "minecraft_act": (False, True, False, True),
            "minecraft_run": (False, True, False, True),
            "minecraft_wait": (False, False, False, False),
            "minecraft_stop": (False, True, False, False),
            "minecraft_report_gap": (False, False, False, False),
            "minecraft_desktop_handoff": (False, True, False, False),
            "minecraft_detach": (False, True, False, False),
        }
        cs_path = REPO_ROOT / "companion" / "MinecraftControl" / "MinecraftTools.cs"
        cs_text = cs_path.read_text(encoding="utf-8")
        pattern = re.compile(
            r'\[McpServerTool\('
            r'Name="(?P<name>minecraft_[a-z_]+)",'
            r'ReadOnly=(?P<ro>true|false),'
            r'Destructive=(?P<dest>true|false),'
            r'Idempotent=(?P<idem>true|false),'
            r'OpenWorld=(?P<ow>true|false)'
            r'\),Description\("(?P<desc>[^"]+)"\)\]'
        )
        found_csharp: dict[str, tuple[bool, bool, bool, bool]] = {}
        for match in pattern.finditer(cs_text):
            tname = match.group("name")
            self.assertTrue(match.group("desc").strip(), f"Blank C# description for {tname}")
            found_csharp[tname] = (
                match.group("ro") == "true",
                match.group("dest") == "true",
                match.group("idem") == "true",
                match.group("ow") == "true",
            )
        self.assertEqual(found_csharp, expected_csharp)

    def test_security_md_matches_mcp_tool_guard_schemas(self) -> None:
        sec_path = REPO_ROOT / "SECURITY.md"
        self.assertTrue(sec_path.is_file(), "SECURITY.md must exist at repository root")
        sec_text = sec_path.read_text(encoding="utf-8")
        for token in (
            "127.0.0.1",
            "allowMultiplayerControl = false",
            "--allow-lifecycle",
            "--export-root",
            "do not enforce them",
        ):
            self.assertIn(token, sec_text, f"SECURITY.md missing expected contract text: {token}")

        srv = self._make_server(allow_lifecycle=True)
        tools = srv.handle_message({"jsonrpc": "2.0", "id": 1, "method": "tools/list"})["result"]["tools"]

        pid_tools = {
            t["name"]
            for t in tools
            if "expected_pid" in t["inputSchema"].get("properties", {})
            and "expected_start_time" in t["inputSchema"].get("properties", {})
        }
        epoch_tools = {
            t["name"]
            for t in tools
            if "expected_screen_epoch" in t["inputSchema"].get("properties", {})
        }
        confirm_tools = {
            t["name"]
            for t in tools
            if "confirm" in t["inputSchema"].get("required", [])
        }

        expected_pid_tools = {
            "cma_call",
            "cma_plan_run",
            "cma_plan_commands",
            "cma_auth_arm",
            "cma_lease",
            "cma_reset",
            "cma_instance_quit",
        }
        expected_epoch_tools = {"cma_call"}
        expected_confirm_tools = {
            "cma_reset",
            "cma_instance_launch",
            "cma_instance_ready",
            "cma_instance_quit",
        }

        self.assertEqual(pid_tools, expected_pid_tools)
        self.assertEqual(epoch_tools, expected_epoch_tools)
        self.assertEqual(confirm_tools, expected_confirm_tools)
        for tool_name in expected_pid_tools | expected_epoch_tools | expected_confirm_tools:
            self.assertIn(f"`{tool_name}`", sec_text, f"SECURITY.md missing guard tool {tool_name}")
        self.assertIn("`minecraft_act`", sec_text)

    def test_privacy_md_and_pyproject_urls_exist(self) -> None:
        privacy_path = REPO_ROOT / "PRIVACY.md"
        self.assertTrue(privacy_path.is_file(), "PRIVACY.md must exist at repository root")
        privacy_text = privacy_path.read_text(encoding="utf-8")
        for token in (
            "127.0.0.1",
            "telemetry",
            "bridge-token.txt",
            "--export-root",
            "CMA-created export",
            "allowMultiplayerControl = false",
            "https://github.com/HoYin1600p/CodexMinecraftAugment/issues",
            "https://github.com/HoYin1600p/CodexMinecraftAugment/security/advisories",
        ):
            self.assertIn(token, privacy_text, f"PRIVACY.md missing expected privacy statement: {token}")

        readme_raw = (REPO_ROOT / "README.md").read_bytes()
        self.assertLessEqual(len(readme_raw), 5_000, "README.md must stay <= 5,000 bytes")
        readme_text = readme_raw.decode("utf-8")
        self.assertIn("SECURITY.md", readme_text)
        self.assertIn("PRIVACY.md", readme_text)

        pyproject_text = (REPO_ROOT / "pyproject.toml").read_text(encoding="utf-8")
        if tomllib is not None:
            urls = tomllib.loads(pyproject_text).get("project", {}).get("urls", {})
        else:  # pragma: no cover - Python 3.10 fallback
            urls = {}
            in_urls = False
            for raw_line in pyproject_text.splitlines():
                line = raw_line.strip()
                if line.startswith("["):
                    in_urls = line == "[project.urls]"
                elif in_urls and "=" in line:
                    k, v = line.split("=", 1)
                    urls[k.strip()] = v.strip().strip('"')
        self.assertEqual(urls.get("Homepage"), "https://github.com/HoYin1600p/CodexMinecraftAugment")
        self.assertEqual(urls.get("Repository"), "https://github.com/HoYin1600p/CodexMinecraftAugment")
        self.assertEqual(urls.get("Issues"), "https://github.com/HoYin1600p/CodexMinecraftAugment/issues")


if __name__ == "__main__":
    unittest.main()
