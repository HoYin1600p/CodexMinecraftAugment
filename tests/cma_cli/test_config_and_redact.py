"""Unit tests for cma_cli.redact and cma_cli.config (strictly isolated in temp dirs)."""

from __future__ import annotations

import hashlib
import json
import os
import shutil
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

REPO_ROOT = Path(__file__).resolve().parents[2]
if str(REPO_ROOT) not in sys.path:
    sys.path.insert(0, str(REPO_ROOT))

from cma_cli import config, redact  # noqa: E402
from cma_cli.contract import SafetyError, UsageError  # noqa: E402


class TestRedact(unittest.TestCase):
    def test_is_valid_bridge_token(self) -> None:
        valid_tokens = [
            "A" * 43,
            "abcdefghijklmnopqrstuvwxyz0123456789_-ABCDE",
            "  " + ("0123456789abcdef_" * 2 + "ABCDEFGHI") + "\n",
        ]
        for tok in valid_tokens:
            with self.subTest(tok=tok):
                self.assertTrue(redact.is_valid_bridge_token(tok))

        invalid_tokens = [
            "",
            "   ",
            "A" * 42,
            "A" * 44,
            "A" * 42 + "+",
            "A" * 42 + "/",
            "A" * 42 + "=",
            "A" * 20 + " " + "B" * 22,
            "A" * 42 + "!",
            "A" * 42 + "\u00e9",
        ]
        for tok in invalid_tokens:
            with self.subTest(tok=tok):
                self.assertFalse(redact.is_valid_bridge_token(tok))

    def test_redact_authorization_bearer_and_inline_bearer(self) -> None:
        secret = "SecretBearerToken_0123456789abcdefghijklmNO"
        text = f"Authorization: Bearer {secret}\nauthorization:  bearer   short_tok.123\nHeader Bearer {secret}"
        out = redact.redact_text(text)
        self.assertNotIn(secret, out)
        self.assertNotIn("short_tok.123", out)
        self.assertIn("Authorization: Bearer <redacted>", out)
        self.assertIn("Header Bearer <redacted>", out)

    def test_redact_json_secret_fields_including_lease_token(self) -> None:
        raw_json = json.dumps(
            {
                "token": "tok_val_123456789",
                "bearerToken": "bt_val_123456789",
                "bridgeToken": "br_val_123456789",
                "leaseToken": "lease_secret_987654321",
                "authorization": "auth_secret_111",
                "password": "my_password_222",
                "secret": "my_secret_333",
                "api_key": "apikey_444",
                "apiKey": "apikey_555",
                "accessToken": "access_666",
                "refreshToken": "refresh_777",
                "safeField": "keep_me",
            }
        )
        redacted_text = redact.redact_text(raw_json)
        for leak in (
            "tok_val_123456789",
            "bt_val_123456789",
            "br_val_123456789",
            "lease_secret_987654321",
            "auth_secret_111",
            "my_password_222",
            "my_secret_333",
            "apikey_444",
            "apikey_555",
            "access_666",
            "refresh_777",
        ):
            self.assertNotIn(leak, redacted_text)
        parsed = json.loads(redacted_text)
        self.assertEqual(parsed["leaseToken"], redact.REDACTED)
        self.assertEqual(parsed["safeField"], "keep_me")

    def test_redact_kv_secret_pairs(self) -> None:
        sample = (
            'password=super_secret_pw; secret="quoted secret value" '
            "api_key='single_quoted_key' bridge-token=br_tok_99999999 "
            "lease-token:lease_tok_88888888 passwd=pw123"
        )
        out = redact.redact_text(sample)
        for leak in (
            "super_secret_pw",
            "quoted secret value",
            "single_quoted_key",
            "br_tok_99999999",
            "lease_tok_88888888",
            "pw123",
        ):
            self.assertNotIn(leak, out)
        self.assertIn("password=<redacted>", out)
        self.assertIn("secret=<redacted>", out)
        self.assertIn("api_key=<redacted>", out)
        self.assertIn("bridge-token=<redacted>", out)

    def test_redact_github_pats(self) -> None:
        ghp = "ghp_" + "A1b2C3d4E5f6G7h8I9j0K1L2"
        pat = "github_pat_" + "11ABCDEFG_0123456789abcdefghijklmnopqrstuvwxyz"
        text = f"Using {ghp} and {pat} for cloning"
        out = redact.redact_text(text)
        self.assertNotIn(ghp, out)
        self.assertNotIn(pat, out)
        self.assertEqual(out, "Using <redacted> and <redacted> for cloning")

    def test_redact_obj_nested_dicts_lists_and_extra_tokens(self) -> None:
        custom_tok = "CustomSensitiveTokenValue_XYZ_987654"
        short_tok = "abc"  # < 8 chars should not be globally substituted
        obj = {
            "status": "ok",
            "leaseToken": "raw_lease_token_value",
            "emptySecret": "",
            "nested": {
                "notes": [
                    f"leaked {custom_tok} here",
                    ("tuple_item", {"bridgeToken": "nested_bridge_tok", "msg": f"abc and {custom_tok}"}),
                ],
                "count": 42,
                "flag": True,
                "nothing": None,
            },
        }
        out = redact.redact_obj(obj, extra_tokens=[custom_tok, short_tok])
        serialized = json.dumps(out)
        self.assertNotIn(custom_tok, serialized)
        self.assertNotIn("raw_lease_token_value", serialized)
        self.assertNotIn("nested_bridge_tok", serialized)
        self.assertEqual(out["leaseToken"], redact.REDACTED)
        self.assertEqual(out["nested"]["notes"][0], "leaked <redacted> here")
        self.assertEqual(out["nested"]["notes"][1][1]["bridgeToken"], redact.REDACTED)
        self.assertEqual(out["nested"]["notes"][1][1]["msg"], "abc and <redacted>")
        self.assertEqual(out["nested"]["count"], 42)
        self.assertIs(out["nested"]["flag"], True)
        self.assertIsNone(out["nested"]["nothing"])

    def test_redact_bare_token_env_var_non_bearer_auth_cli_flag_and_escaped_json(self) -> None:
        samples = [
            ("http://127.0.0.1:47653/v1/status?token=SecretQueryTok99&x=1", "SecretQueryTok99"),
            ("cma call state.full --token SecretCliTok88 --json", "SecretCliTok88"),
            ("cma call state.full --token=SecretEqTok88 --json", "SecretEqTok88"),
            ("token: SecretColonTok77", "SecretColonTok77"),
            ("X-CMA-Token: SecretXCmaTok11", "SecretXCmaTok11"),
            ("X-Token: SecretXTok22", "SecretXTok22"),
            ("session_token=SecretSessTok33", "SecretSessTok33"),
            ("sessionToken=SecretSessTok44", "SecretSessTok44"),
            ("CMA_BRIDGE_TOKEN=SecretEnvTok66", "SecretEnvTok66"),
            ("Authorization: Basic dXNlcjpzZWNyZXQ=", "dXNlcjpzZWNyZXQ="),
            ("Authorization: Token RawSchemeTok123456", "RawSchemeTok123456"),
            ("Authorization: RawNoSchemeSecret123456", "RawNoSchemeSecret123456"),
            ("Authorization: Custom s3cr3tvalue", "s3cr3tvalue"),
            ('Authorization: MAC id="abc", mac="xyz987"', "xyz987"),
            ("Authorization: short123", "short123"),
            ("Proxy-Authorization: Basic dXNlcjpwYXNzd29yZA==", "dXNlcjpwYXNzd29yZA=="),
            ("Proxy-Authorization: abcdef0123456789abcdef", "abcdef0123456789abcdef"),
            ("Proxy-Authorization: shortval", "shortval"),
            ('curl -H "Proxy-Authorization: Custom ProxyCustom99" http://127.0.0.1', "ProxyCustom99"),
            ('curl -H "Authorization: Custom CurlCustom88" http://127.0.0.1', "CurlCustom88"),
            ('{"Proxy-Authorization": "Basic dXNlcjpwYXNzd29yZA=="}', "dXNlcjpwYXNzd29yZA=="),
            ('{"Proxy-Authorization": "Custom JsonProxyCustom77"}', "JsonProxyCustom77"),
            ("{'Authorization': 'shrt'}", "shrt"),
            ("{'Authorization': 'MAC id=1, mac=PyDictMac66'}", "PyDictMac66"),
            ("DEBUG Authorization: Custom MidLineCustom55", "MidLineCustom55"),
            ("Host: x Authorization: Custom MidHostCustom44", "MidHostCustom44"),
            ("DEBUG Proxy-Authorization: Custom MidProxyCustom33", "MidProxyCustom33"),
            (("a_" * 35) + "token=LongKeySecretVal22", "LongKeySecretVal22"),
            ('{"password": "escaped\\"secret\\"val"}', 'escaped\\"secret\\"val'),
            ('{"bridge_token": "JsonBrTok1", "clientSecret": "JsonCliSec2", "X-CMA-Token": "JsonXCma3"}', "JsonBrTok1"),
            ('{"bridge_token": "JsonBrTok1", "clientSecret": "JsonCliSec2", "X-CMA-Token": "JsonXCma3"}', "JsonCliSec2"),
            ('{"bridge_token": "JsonBrTok1", "clientSecret": "JsonCliSec2", "X-CMA-Token": "JsonXCma3"}', "JsonXCma3"),
        ]
        for raw, secret in samples:
            with self.subTest(raw=raw, secret=secret):
                redacted = redact.redact_text(raw)
                self.assertNotIn(secret, redacted)
                self.assertIn(redact.REDACTED, redacted)

        # CRLF preservation on header line redaction
        crlf_hdr = "Authorization: Bearer SecretCrlfTok123456\r\nHost: 127.0.0.1\r\n"
        self.assertEqual(redact.redact_text(crlf_hdr), "Authorization: Bearer <redacted>\r\nHost: 127.0.0.1\r\n")

        # Normalized key redaction in redact_obj (catches snake_case / header / camelCase / user* / issuer* / hash* / Proxy-Authorization)
        obj_out = redact.redact_obj(
            {
                "bridge_token": "ObjBr1",
                "X-Token": "ObjXt2",
                "X-CMA-Token": "ObjXcma3",
                "Proxy-Authorization": "Basic dXNlcjpwYXNz",
                "clientSecret": "ObjCs4",
                "client_secret": "ObjCs5",
                "sessionToken": "ObjSt6",
                "userToken": "ObjUt7",
                "user_token": "ObjUt8",
                "userPassword": "ObjUp9",
                "user_password": "ObjUp10",
                "issuerToken": "ObjIt11",
                "hashedPassword": "ObjHp12",
                "usedToken": "ObjUd13",
                "tokenPath": "/safe/bridge-token.txt",
                "leaseHandle": "lease-0123456789abcdef",
                "hasToken": "yes",
                "useToken": "true",
                "requiresToken": "true",
            }
        )
        for k in (
            "bridge_token",
            "X-Token",
            "X-CMA-Token",
            "Proxy-Authorization",
            "clientSecret",
            "client_secret",
            "sessionToken",
            "userToken",
            "user_token",
            "userPassword",
            "user_password",
            "issuerToken",
            "hashedPassword",
            "usedToken",
        ):
            self.assertEqual(obj_out[k], redact.REDACTED, f"Expected key {k!r} to be redacted")
        self.assertEqual(obj_out["tokenPath"], "/safe/bridge-token.txt")
        self.assertEqual(obj_out["leaseHandle"], "lease-0123456789abcdef")
        self.assertEqual(obj_out["hasToken"], "yes")
        self.assertEqual(obj_out["useToken"], "true")
        self.assertEqual(obj_out["requiresToken"], "true")

        # Ordinary prose mentioning "authorization:" and `--token-file <path>` MUST NOT be redacted
        prose_samples = [
            "- **Prism instance authorization:** NEVER launch, stop, configure, or update without permission.",
            "multiplayer authorization: granted for isolated test instance",
            "cma call state.full --token-file /tmp/bridge-token.txt --json",
        ]
        for prose in prose_samples:
            with self.subTest(prose=prose):
                self.assertEqual(redact.redact_text(prose), prose)

    def test_redact_text_linear_time_on_adversarial_separator_and_uuid_runs(self) -> None:
        import time
        import uuid

        cases = [
            ("20KB-dashes", "-" * 20480),
            ("20KB-x-dash", "x-" * 10240),
            ("20KB-alnum", "a" * 20480),
            ("5KB-uuids", "-".join(str(uuid.uuid4()) for _ in range(145))),
            ("20KB-json-quotes", '{"k": "' + ("-" * 20000) + '"}'),
            ("20KB-unclosed-token-quote", 'token="' + ("a" * 20000)),
            ("15KB-repeated-json-keys", '"a_token": "' * 1200),
        ]
        for label, payload in cases:
            with self.subTest(case=label):
                t0 = time.perf_counter()
                out = redact.redact_text(payload)
                elapsed = time.perf_counter() - t0
                if "token" not in label:
                    self.assertEqual(out, payload)
                self.assertLess(elapsed, 0.5, f"redact_text took {elapsed:.3f}s on {label} (possible ReDoS)")


class TestConfig(unittest.TestCase):
    def setUp(self) -> None:
        self._tmp = tempfile.TemporaryDirectory(prefix="cma_cfg_test_")
        self.tmp_path = Path(self._tmp.name).resolve()

    def tearDown(self) -> None:
        self._tmp.cleanup()

    def test_cli_config_isolated_via_env(self) -> None:
        cfg_file = self.tmp_path / "isolated" / "config.json"
        with mock.patch.dict(os.environ, {"CMA_CLI_CONFIG": str(cfg_file)}, clear=False):
            self.assertEqual(config.get_cli_config_path(), cfg_file.resolve())
            self.assertEqual(config.load_cli_config(), {})
            saved_path = config.save_cli_config({"repoRoot": str(self.tmp_path)})
            self.assertEqual(saved_path, cfg_file.resolve())
            self.assertEqual(config.load_cli_config(), {"repoRoot": str(self.tmp_path)})

    def test_game_root_hash_normalizes_slashes_and_case_on_windows(self) -> None:
        with mock.patch.object(config, "is_windows", return_value=True):
            with mock.patch("os.path.abspath", side_effect=lambda s: s):
                h_back = config.game_root_hash(Path(r"C:\Prism\Instances\VaultHunters\.minecraft\\"))
                h_fwd_lower = config.game_root_hash(Path("c:/prism/instances/vaulthunters/.minecraft/"))
                expected = hashlib.sha256(b"c:/prism/instances/vaulthunters/.minecraft").hexdigest()
                self.assertEqual(h_back, expected)
                self.assertEqual(h_fwd_lower, expected)

        with mock.patch.object(config, "is_windows", return_value=False):
            with mock.patch("os.path.abspath", side_effect=lambda s: s):
                h_upper = config.game_root_hash(Path("/home/user/Prism/Instances/Vault/.minecraft/"))
                h_lower = config.game_root_hash(Path("/home/user/prism/instances/vault/.minecraft"))
                self.assertNotEqual(h_upper, h_lower)
                expected_posix = hashlib.sha256(b"/home/user/Prism/Instances/Vault/.minecraft").hexdigest()
                self.assertEqual(h_upper, expected_posix)

    def test_edit_bridge_toml_preserves_comments_sections_quotes_and_eols(self) -> None:
        for label, eol in (("lf", "\n"), ("crlf", "\r\n")):
            with self.subTest(eol=label):
                toml_path = self.tmp_path / f"case_{label}" / "cma-client.toml"
                toml_path.parent.mkdir(parents=True, exist_ok=True)
                original = eol.join(
                    [
                        "# Top-level header comment",
                        "[unrelated]",
                        '\tcolor = "#ff00ff" # keep hash inside quotes and trailing comment',
                        "\totherNote = 'alpha # beta'",
                        "",
                        "[bridge] # bridge section comment",
                        "\t# Keep this comment above enabled",
                        "\tenabled = false # inline enabled comment",
                        "\tport = 47653 # inline port comment",
                        '\tcustomLabel = "tag #1" # untouched bridge key',
                        "",
                        "[control]",
                        "\tallowBackgroundControl = false # bg comment",
                        "",
                    ]
                )
                toml_path.write_bytes(original.encode("utf-8"))

                result = config.edit_bridge_toml(
                    toml_path,
                    bridge_updates={"enabled": True, "port": 47655, "autoArmOnStart": True},
                    control_updates={"allowBackgroundControl": True},
                )
                self.assertFalse(result["dryRun"])
                self.assertTrue(result["settings"]["enabled"])
                self.assertEqual(result["settings"]["port"], 47655)
                self.assertTrue(result["settings"]["autoArmOnStart"])
                self.assertTrue(result["settings"]["allowBackgroundControl"])

                # Backup created in .cma-backups/ with exact original bytes
                self.assertIsNotNone(result["backup"])
                backup_path = Path(result["backup"])
                self.assertTrue(backup_path.is_file())
                self.assertEqual(backup_path.parent.parent.name, ".cma-backups")
                self.assertEqual(backup_path.read_bytes(), original.encode("utf-8"))

                # Updated content preserves EOL style, comments, quoted '#', and unrelated sections
                updated_bytes = toml_path.read_bytes()
                if eol == "\r\n":
                    self.assertIn(b"\r\n", updated_bytes)
                    self.assertNotIn(b"\n", updated_bytes.replace(b"\r\n", b""))
                else:
                    self.assertNotIn(b"\r\n", updated_bytes)
                    self.assertIn(b"\n", updated_bytes)

                updated_text = updated_bytes.decode("utf-8")
                self.assertIn("# Top-level header comment", updated_text)
                self.assertIn('[unrelated]', updated_text)
                self.assertIn('color = "#ff00ff" # keep hash inside quotes and trailing comment', updated_text)
                self.assertIn("otherNote = 'alpha # beta'", updated_text)
                self.assertIn('customLabel = "tag #1" # untouched bridge key', updated_text)
                self.assertIn("enabled = true # inline enabled comment", updated_text)
                self.assertIn("port = 47655 # inline port comment", updated_text)
                self.assertIn("autoArmOnStart = true", updated_text)
                self.assertIn("allowBackgroundControl = true # bg comment", updated_text)

    def test_edit_bridge_toml_dry_run_does_not_modify_or_backup(self) -> None:
        toml_path = self.tmp_path / "dry_run" / "cma-client.toml"
        toml_path.parent.mkdir(parents=True, exist_ok=True)
        original = "[bridge]\n\tenabled = false\n\tport = 47653\n"
        toml_path.write_text(original, encoding="utf-8", newline="\n")

        res = config.edit_bridge_toml(toml_path, bridge_updates={"enabled": True, "port": 47699}, dry_run=True)
        self.assertTrue(res["dryRun"])
        self.assertIsNone(res["backup"])
        self.assertTrue(res["settings"]["enabled"])
        self.assertEqual(res["settings"]["port"], 47699)
        self.assertEqual(toml_path.read_text(encoding="utf-8"), original)
        self.assertFalse((toml_path.parent / ".cma-backups").exists())

    def test_edit_bridge_toml_preserves_utf8_bom_quoted_keys_u2028_and_lf_new_file(self) -> None:
        # 1. Existing file with UTF-8 BOM + quoted key + U+2028 inside string value
        bom_path = self.tmp_path / "bom_case" / "cma-client.toml"
        bom_path.parent.mkdir(parents=True, exist_ok=True)
        raw_text = '[bridge]\n\t"port" = 47653\n\tnote = "a\u2028b"\n'
        bom_path.write_bytes(b"\xef\xbb\xbf" + raw_text.encode("utf-8"))

        res = config.edit_bridge_toml(bom_path, bridge_updates={"enabled": True, "port": 47701})
        self.assertTrue(res["settings"]["enabled"])
        self.assertEqual(res["settings"]["port"], 47701)
        written = bom_path.read_bytes()
        self.assertTrue(written.startswith(b"\xef\xbb\xbf"), "UTF-8 BOM should be preserved on write")
        decoded = written.decode("utf-8-sig")
        self.assertEqual(decoded.count("[bridge]"), 1, "Must not create duplicate [bridge] section after BOM")
        self.assertIn('"port" = 47701', decoded)
        self.assertIn('note = "a\u2028b"', decoded)

        # 2. Brand-new TOML file uses LF (never CRLF)
        fresh_path = self.tmp_path / "fresh_case" / "cma-client.toml"
        fresh_path.parent.mkdir(parents=True, exist_ok=True)
        config.edit_bridge_toml(fresh_path, bridge_updates={"enabled": True, "port": 47653})
        self.assertNotIn(b"\r\n", fresh_path.read_bytes())

    def test_resolve_shadow_workspace_rejects_reparse_shadow_root(self) -> None:
        import subprocess

        real_shadow = self.tmp_path / "real_shadow_target"
        real_shadow.mkdir(parents=True, exist_ok=True)
        link_shadow = self.tmp_path / "linked_shadow_root"
        if os.name == "nt":
            res = subprocess.run(
                ["cmd.exe", "/c", "mklink", "/J", str(link_shadow), str(real_shadow)],
                capture_output=True,
                text=True,
                check=False,
            )
            if res.returncode != 0:
                self.skipTest(f"mklink /J unavailable: {res.stderr}")
        else:
            try:
                os.symlink(real_shadow, link_shadow)
            except OSError as exc:
                self.skipTest(f"os.symlink unavailable: {exc}")
        try:
            for ensure_flag in (True, False):
                with self.subTest(ensure=ensure_flag):
                    with self.assertRaises(SafetyError) as cm:
                        config.resolve_shadow_workspace(REPO_ROOT, shadow_root=link_shadow, ensure=ensure_flag)
                    self.assertEqual(cm.exception.error_code, "reparse_point_rejected")
        finally:
            if link_shadow.exists() or link_shadow.is_symlink():
                if os.name == "nt":
                    subprocess.run(["cmd.exe", "/c", "rmdir", str(link_shadow)], check=False)
                else:
                    link_shadow.unlink(missing_ok=True)

    def test_edit_bridge_toml_rejects_duplicate_sections_dotted_keys_and_bad_ports(self) -> None:
        dup_bridge = self.tmp_path / "dup_bridge.toml"
        dup_bridge.write_text("[bridge]\n\tenabled = false\n[bridge]\n\tport = 47653\n", encoding="utf-8")
        with self.assertRaises(SafetyError) as cm:
            config.edit_bridge_toml(dup_bridge, bridge_updates={"enabled": True})
        self.assertEqual(cm.exception.error_code, "malformed_toml")

        dup_control = self.tmp_path / "dup_control.toml"
        dup_control.write_text("[control]\n\tallowBackgroundControl = false\n[control]\n", encoding="utf-8")
        with self.assertRaises(SafetyError) as cm:
            config.edit_bridge_toml(dup_control, control_updates={"allowBackgroundControl": True})
        self.assertEqual(cm.exception.error_code, "malformed_toml")

        dotted_bridge = self.tmp_path / "dotted_bridge.toml"
        dotted_bridge.write_text("bridge.enabled = true\n", encoding="utf-8")
        with self.assertRaises(SafetyError) as cm:
            config.edit_bridge_toml(dotted_bridge, bridge_updates={"port": 47653})
        self.assertEqual(cm.exception.error_code, "malformed_toml")

        dotted_control = self.tmp_path / "dotted_control.toml"
        dotted_control.write_text("control.allowBackgroundControl = true\n", encoding="utf-8")
        with self.assertRaises(SafetyError) as cm:
            config.edit_bridge_toml(dotted_control, control_updates={"allowBackgroundControl": False})
        self.assertEqual(cm.exception.error_code, "malformed_toml")

        valid_toml = self.tmp_path / "ports.toml"
        for bad_port in (0, -1, 65536, 99999):
            with self.subTest(bad_port=bad_port):
                with self.assertRaises(UsageError):
                    config.edit_bridge_toml(valid_toml, bridge_updates={"port": bad_port})

        # Boundary ports 1 and 65535 succeed
        res_min = config.edit_bridge_toml(valid_toml, bridge_updates={"port": 1})
        self.assertEqual(res_min["settings"]["port"], 1)
        res_max = config.edit_bridge_toml(valid_toml, bridge_updates={"port": 65535})
        self.assertEqual(res_max["settings"]["port"], 65535)

    def test_resolve_shadow_workspace_refuses_git_dir_writes_identity_and_detects_collision(self) -> None:
        fake_repo = self.tmp_path / "fake_repo"
        fake_repo.mkdir(parents=True, exist_ok=True)

        # 1. Shadow root inside a directory containing .git must be refused
        git_parent = self.tmp_path / "some_git_repo"
        (git_parent / ".git").mkdir(parents=True, exist_ok=True)
        nested_shadow = git_parent / "sub" / "shadows"
        nested_shadow.mkdir(parents=True, exist_ok=True)
        with self.assertRaises(SafetyError) as cm:
            config.resolve_shadow_workspace(fake_repo, shadow_root=nested_shadow, ensure=True)
        self.assertEqual(cm.exception.error_code, "shadow_inside_repo")

        # 2. Shadow root inside fake_repo itself must be refused
        inside_repo_shadow = fake_repo / "shadow_here"
        with self.assertRaises(SafetyError) as cm:
            config.resolve_shadow_workspace(fake_repo, shadow_root=inside_repo_shadow, ensure=True)
        self.assertEqual(cm.exception.error_code, "shadow_inside_repo")

        # 3. Clean external shadow root writes workspace-identity.json and re-verifies cleanly
        ext_shadow = self.tmp_path / "external_shadows"
        with mock.patch.dict(os.environ, {"CMA_SHADOW_ROOT": str(ext_shadow)}, clear=False):
            ws = config.resolve_shadow_workspace(fake_repo, ensure=True)
            marker = ws / "workspace-identity.json"
            self.assertTrue(marker.is_file())
            for sub in ("logs", "artifacts", "scratch", "temp"):
                self.assertTrue((ws / sub).is_dir())
            marker_data = json.loads(marker.read_text(encoding="utf-8"))
            self.assertEqual(marker_data["repositoryName"], "fake_repo")
            self.assertEqual(marker_data["normalizedGitRootSha256"], config.checkout_sha256(fake_repo))

            # Second call with same repo succeeds
            ws2 = config.resolve_shadow_workspace(fake_repo, ensure=False)
            self.assertEqual(ws2, ws)

            # 4. Identity collision from a different repo checkout with same name is rejected
            other_repo = self.tmp_path / "other_parent" / "fake_repo"
            other_repo.mkdir(parents=True, exist_ok=True)
            with self.assertRaises(SafetyError) as cm_col:
                config.resolve_shadow_workspace(other_repo, ensure=False)
            self.assertEqual(cm_col.exception.error_code, "shadow_collision")

            # 5. Tampered remoteIdentity also triggers shadow_collision
            marker.write_text(
                json.dumps(
                    {
                        "repositoryName": "fake_repo",
                        "remoteIdentity": "https://example.invalid/other/fake_repo",
                        "normalizedGitRootSha256": config.checkout_sha256(fake_repo),
                    }
                ),
                encoding="utf-8",
            )
            with self.assertRaises(SafetyError) as cm_tamper:
                config.resolve_shadow_workspace(fake_repo, ensure=False)
            self.assertEqual(cm_tamper.exception.error_code, "shadow_collision")

            # 6. Pre-existing unmarked workspace directory must raise shadow_collision in BOTH ensure=True and ensure=False
            unmarked_root = self.tmp_path / "unmarked_shadows"
            preexisting = unmarked_root / "fake_repo"
            preexisting.mkdir(parents=True, exist_ok=True)
            for ensure_flag in (True, False):
                with self.subTest(ensure=ensure_flag):
                    with self.assertRaises(SafetyError) as cm_unmarked:
                        config.resolve_shadow_workspace(fake_repo, shadow_root=unmarked_root, ensure=ensure_flag)
                    self.assertEqual(cm_unmarked.exception.error_code, "shadow_collision")
                    self.assertFalse((preexisting / "workspace-identity.json").exists())

    def test_assert_path_within_allows_descendants_and_refuses_traversal(self) -> None:
        root = self.tmp_path / "sandbox"
        root.mkdir(parents=True, exist_ok=True)
        child = root / "a" / "b.txt"

        self.assertEqual(config.assert_path_within(root, root), Path(os.path.abspath(str(root))))
        self.assertEqual(config.assert_path_within(root, child), Path(os.path.abspath(str(child))))

        traversal = root / "a" / ".." / ".." / "escape.txt"
        with self.assertRaises(SafetyError) as cm1:
            config.assert_path_within(root, traversal)
        self.assertEqual(cm1.exception.error_code, "path_escape")

        sibling_prefix = self.tmp_path / "sandbox_other" / "file.txt"
        with self.assertRaises(SafetyError) as cm2:
            config.assert_path_within(root, sibling_prefix)
        self.assertEqual(cm2.exception.error_code, "path_escape")

    def test_resolve_shadow_root_honors_workspaces_env_and_caches_git_origin(self) -> None:
        ws_dir = self.tmp_path / "env-workspaces"
        ws_dir.mkdir(parents=True, exist_ok=True)
        saved_dir = self.tmp_path / "saved-shadow-root"
        saved_dir.mkdir(parents=True, exist_ok=True)
        override_dir = self.tmp_path / "cma-shadow-override"
        override_dir.mkdir(parents=True, exist_ok=True)
        empty_cfg_file = self.tmp_path / "empty-cli-cfg.json"
        saved_cfg_file = self.tmp_path / "saved-cli-cfg.json"
        saved_cfg_file.write_text(
            json.dumps({"shadowWorkspaceRoot": str(saved_dir)}),
            encoding="utf-8",
        )

        # 1. WORKSPACES env var is honored when CMA_SHADOW_ROOT / CMA_CODEX_WORKSPACES_ROOT / saved config are unset
        clean_env = {
            "CMA_CLI_CONFIG": str(empty_cfg_file),
            "CMA_SHADOW_ROOT": "",
            "CMA_CODEX_WORKSPACES_ROOT": "",
            "WORKSPACES": str(ws_dir),
        }
        with mock.patch.dict(os.environ, clean_env, clear=False):
            resolved = config.resolve_shadow_root()
            self.assertEqual(resolved, Path(os.path.abspath(str(ws_dir))))

        # 2. Saved shadowWorkspaceRoot in config.json takes precedence over generic WORKSPACES env var
        with mock.patch.dict(os.environ, {**clean_env, "CMA_CLI_CONFIG": str(saved_cfg_file)}, clear=False):
            resolved_saved = config.resolve_shadow_root()
            self.assertEqual(resolved_saved, Path(os.path.abspath(str(saved_dir))))

        # 2b. PowerShell Get-CmaShadowWorkspace agrees with Python when both saved shadowWorkspaceRoot and WORKSPACES are set
        pwsh_exe = shutil.which("pwsh")
        if pwsh_exe:
            ps_script = (
                ". (Join-Path $env:CMA_TEST_REPO 'scripts\\agent\\AgentLog.Common.ps1'); "
                "Get-CmaShadowWorkspace -RepositoryRoot $env:CMA_TEST_REPO"
            )
            ps_env = os.environ.copy()
            ps_env.update(
                {
                    **clean_env,
                    "CMA_CLI_CONFIG": str(saved_cfg_file),
                    "CMA_TEST_REPO": str(REPO_ROOT),
                }
            )
            ps_proc = config.subprocess.run(
                [pwsh_exe, "-NoProfile", "-Command", ps_script],
                env=ps_env,
                stdin=config.subprocess.DEVNULL,
                capture_output=True,
                text=True,
                timeout=20,
                check=False,
            )
            self.assertEqual(ps_proc.returncode, 0, f"pwsh Get-CmaShadowWorkspace failed: {ps_proc.stderr}")
            ps_ws = Path(os.path.abspath(ps_proc.stdout.strip().splitlines()[-1]))
            with mock.patch.dict(os.environ, {**clean_env, "CMA_CLI_CONFIG": str(saved_cfg_file)}, clear=False):
                py_ws = config.resolve_shadow_workspace(REPO_ROOT, ensure=False)
            self.assertEqual(ps_ws, py_ws)

        # 3. CMA_SHADOW_ROOT takes precedence over both saved config and WORKSPACES
        with mock.patch.dict(
            os.environ,
            {**clean_env, "CMA_CLI_CONFIG": str(saved_cfg_file), "CMA_SHADOW_ROOT": str(override_dir)},
            clear=False,
        ):
            resolved_ov = config.resolve_shadow_root()
            self.assertEqual(resolved_ov, Path(os.path.abspath(str(override_dir))))

        # 4. _git_origin_identity passes stdin=subprocess.DEVNULL, does NOT cache failures, and caches successes
        fake_repo = self.tmp_path / "cached-repo"
        fake_repo.mkdir(parents=True, exist_ok=True)
        config._clear_git_origin_cache()
        fake_res = mock.Mock(returncode=0, stdout="https://github.com/HoYin1600p/CodexMinecraftAugment.git\n")
        with mock.patch.object(
            config.subprocess,
            "run",
            side_effect=[config.subprocess.TimeoutExpired("git", 5), fake_res],
        ) as run_mock:
            fallback = config._git_origin_identity(fake_repo)
            self.assertEqual(fallback, ("cached-repo", ""))
            # Second call MUST retry (failure not cached) and succeed, caching the real remote
            recovered = config._git_origin_identity(fake_repo)
            self.assertEqual(recovered[0], "CodexMinecraftAugment")
            self.assertEqual(recovered[1], "https://github.com/HoYin1600p/CodexMinecraftAugment")
            # Third call hits the cache without running git again
            cached_again = config._git_origin_identity(fake_repo)
            self.assertEqual(cached_again, recovered)
            self.assertEqual(run_mock.call_count, 2)
            self.assertEqual(run_mock.call_args.kwargs.get("stdin"), config.subprocess.DEVNULL)
        config._clear_git_origin_cache()

    def test_expand_windows_short_path_preserves_junctions_and_nonexistent_tail(self) -> None:
        if not config.is_windows():
            self.assertEqual(config._expand_windows_short_path("/tmp/foo/bar"), "/tmp/foo/bar")
            return
        import ctypes

        k32 = ctypes.windll.kernel32
        get_short = k32.GetShortPathNameW
        get_short.argtypes = [ctypes.c_wchar_p, ctypes.c_wchar_p, ctypes.c_uint32]
        get_short.restype = ctypes.c_uint32

        # 1. Existing directory + non-existent leaf path expands short ancestor without losing tail
        long_dir = self.tmp_path / "Long Directory Name With Spaces"
        long_dir.mkdir(parents=True, exist_ok=True)
        buf = ctypes.create_unicode_buffer(1024)
        n = get_short(str(long_dir), buf, 1024)
        if n > 0:
            short_with_tail = str(Path(buf.value) / "future-shadow" / "child")
            expanded = Path(config._expand_windows_short_path(short_with_tail))
            self.assertEqual(expanded, long_dir / "future-shadow" / "child")
            self.assertEqual(config.game_root_hash(Path(buf.value)), config.game_root_hash(long_dir))
            self.assertEqual(config.checkout_sha256(Path(buf.value)), config.checkout_sha256(long_dir))

        # 2. NTFS junction is NOT resolved through to its target by _abs_path_no_follow
        target_dir = self.tmp_path / "junction-target"
        target_dir.mkdir(parents=True, exist_ok=True)
        junc_dir = self.tmp_path / "junction-link"
        mk = config.subprocess.run(
            ["cmd", "/c", "mklink", "/J", str(junc_dir), str(target_dir)],
            stdin=config.subprocess.DEVNULL,
            capture_output=True,
            text=True,
            check=False,
        )
        if mk.returncode == 0 and junc_dir.is_dir():
            try:
                no_follow = config._abs_path_no_follow(junc_dir / "nested")
                self.assertEqual(no_follow, junc_dir / "nested")
                self.assertTrue(config.is_reparse_or_symlink(no_follow.parent))
                with self.assertRaises(SafetyError):
                    config.resolve_shadow_root(junc_dir / "nested")
            finally:
                junc_dir.rmdir()

    def test_resolve_prism_root_macos_prefers_application_support_before_xdg(self) -> None:
        fake_home = self.tmp_path / "mac-home"
        mac_prism = fake_home / "Library" / "Application Support" / "PrismLauncher"
        xdg_data = self.tmp_path / "xdg-data"
        xdg_prism = xdg_data / "PrismLauncher"
        empty_cfg = self.tmp_path / "empty-cli-config.json"

        env_clean = {
            "CMA_PRISM_ROOT": "",
            "CMA_CLI_CONFIG": str(empty_cfg),
            "XDG_DATA_HOME": str(xdg_data),
        }

        with (
            mock.patch.dict(os.environ, env_clean, clear=False),
            mock.patch.object(config, "is_windows", return_value=False),
            mock.patch.object(config.sys, "platform", "darwin"),
            mock.patch.object(Path, "home", return_value=fake_home),
        ):
            # Neither exists -> defaults to ~/Library/Application Support/PrismLauncher
            self.assertEqual(config.resolve_prism_root(), mac_prism)

            # Only XDG exists -> falls back to XDG_DATA_HOME/PrismLauncher
            xdg_prism.mkdir(parents=True, exist_ok=True)
            self.assertEqual(config.resolve_prism_root(), xdg_prism)

            # Both exist -> prefers ~/Library/Application Support/PrismLauncher
            mac_prism.mkdir(parents=True, exist_ok=True)
            self.assertEqual(config.resolve_prism_root(), mac_prism)

        # Linux behavior stays intact (Flatpak data fallback when XDG dir is absent)
        flatpak_prism = fake_home / ".var" / "app" / "org.prismlauncher.PrismLauncher" / "data" / "PrismLauncher"
        flatpak_prism.mkdir(parents=True, exist_ok=True)
        missing_xdg = self.tmp_path / "missing-xdg"
        with (
            mock.patch.dict(
                os.environ,
                {"CMA_PRISM_ROOT": "", "CMA_CLI_CONFIG": str(empty_cfg), "XDG_DATA_HOME": str(missing_xdg)},
                clear=False,
            ),
            mock.patch.object(config, "is_windows", return_value=False),
            mock.patch.object(config.sys, "platform", "linux"),
            mock.patch.object(Path, "home", return_value=fake_home),
        ):
            self.assertEqual(config.resolve_prism_root(), flatpak_prism)


if __name__ == "__main__":
    unittest.main()
