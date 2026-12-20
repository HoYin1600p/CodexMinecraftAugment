"""Unit tests for cma_cli.process and cma_cli.instance (isolated, stdlib-only)."""

from __future__ import annotations

import contextlib
import hashlib
import io
import json
import os
import stat
import subprocess
import sys
import tempfile
import time
import unittest
import zipfile
from datetime import datetime, timedelta, timezone
from pathlib import Path
from unittest import mock

REPO_ROOT = Path(__file__).resolve().parents[2]
if str(REPO_ROOT) not in sys.path:
    sys.path.insert(0, str(REPO_ROOT))

from cma_cli import cli, instance  # noqa: E402
from cma_cli.contract import BridgeError, EXIT_OK, SafetyError, UsageError  # noqa: E402
from cma_cli.instance import (  # noqa: E402
    InstanceRecord,
    install_mod_into_instance,
    launch_instance,
    list_instances,
    quit_instance,
    resolve_instance,
    restore_mod_into_instance,
    validate_private_server_address,
    version_in_range,
)
from cma_cli.process import LivePidInfo, extract_game_dir_values, matches_game_dir, parse_utc_timestamp  # noqa: E402

DOTNET_EPOCH_TICKS = 621355968000000000


def _sha256_file(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest().lower()


def _make_synthetic_forge_jar(
    jar_path: Path,
    *,
    mod_id: str = "cma",
    version: str = "0.18.3-dev",
    mc_range: str = "[1.18.2,1.19)",
    payload: bytes = b"synthetic-cma-jar",
) -> Path:
    jar_path.parent.mkdir(parents=True, exist_ok=True)
    mods_toml = (
        'modLoader="javafml"\n'
        'loaderVersion="[40,)"\n'
        'license="MIT"\n'
        "\n"
        "[[mods]]\n"
        f'modId="{mod_id}"\n'
        f'version="{version}"\n'
        'displayName="Codex Minecraft Augment"\n'
        "\n"
        f"[[dependencies.{mod_id}]]\n"
        'modId="forge"\n'
        "mandatory=true\n"
        'versionRange="[40,)"\n'
        "\n"
        f"[[dependencies.{mod_id}]]\n"
        'modId="minecraft"\n'
        "mandatory=true\n"
        f'versionRange="{mc_range}"\n'
    )
    with zipfile.ZipFile(jar_path, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        zf.writestr("META-INF/mods.toml", mods_toml)
        zf.writestr("com/example/Payload.bin", payload)
    return jar_path


def _create_synthetic_prism_root(base_dir: Path) -> tuple[Path, Path]:
    prism_root = base_dir / "PrismLauncher"
    instances_dir = prism_root / "instances"
    inst_dir = instances_dir / "test-inst"
    mods_dir = inst_dir / ".minecraft" / "mods"
    mods_dir.mkdir(parents=True, exist_ok=True)

    (prism_root / "prismlauncher.cfg").write_text("InstanceDir=instances\n", encoding="utf-8")
    (inst_dir / "instance.cfg").write_text("name=Test Forge Instance\n", encoding="utf-8")
    mmc_pack = {
        "components": [
            {"uid": "net.minecraft", "version": "1.18.2"},
            {"uid": "net.minecraftforge", "version": "40.2.0"},
        ],
        "formatVersion": 1,
    }
    (inst_dir / "mmc-pack.json").write_text(json.dumps(mmc_pack, indent=2) + "\n", encoding="utf-8")
    return prism_root, inst_dir


class ParseUtcTimestampTests(unittest.TestCase):
    def test_iso_offsets_z_colon_and_compact(self) -> None:
        expected = datetime(2026, 12, 5, 18, 14, 21, tzinfo=timezone.utc)
        for raw in (
            "2026-12-05T18:14:21Z",
            "2026-12-05T18:14:21z",
            "2026-12-05T18:14:21+00:00",
            "2026-12-05T18:14:21+0000",
            "2026-12-05T20:14:21+02:00",
            "2026-12-05T20:14:21+0200",
            "2026-12-05T13:14:21-0500",
        ):
            with self.subTest(raw=raw):
                self.assertEqual(parse_utc_timestamp(raw), expected)

    def test_fractional_seconds_one_to_nine_digits(self) -> None:
        cases = [
            ("2026-12-05T18:14:21.5Z", 500000),
            ("2026-12-05T18:14:21.12Z", 120000),
            ("2026-12-05T18:14:21.123Z", 123000),
            ("2026-12-05T18:14:21.1234Z", 123400),
            ("2026-12-05T18:14:21.12345Z", 123450),
            ("2026-12-05T18:14:21.123456Z", 123456),
            ("2026-12-05T18:14:21.1234567Z", 123456),
            ("2026-12-05T18:14:21.123456789Z", 123456),
            ("2026-12-05T18:14:21.123456789+0000", 123456),
            ("2026-12-05T18:14:21.7+00:00", 700000),
        ]
        for raw, micros in cases:
            with self.subTest(raw=raw):
                expected = datetime(2026, 12, 5, 18, 14, 21, micros, tzinfo=timezone.utc)
                self.assertEqual(parse_utc_timestamp(raw), expected)

    def test_dotnet_18_digit_ticks(self) -> None:
        expected = datetime(2026, 12, 5, 18, 14, 21, 123456, tzinfo=timezone.utc)
        epoch_secs = int(datetime(2026, 12, 5, 18, 14, 21, tzinfo=timezone.utc).timestamp())
        ticks = DOTNET_EPOCH_TICKS + (epoch_secs * 10_000_000) + (123456 * 10)
        ticks_str = str(ticks)
        self.assertEqual(len(ticks_str), 18)

        self.assertEqual(parse_utc_timestamp(f"ticks:{ticks_str}"), expected)
        self.assertEqual(parse_utc_timestamp(f"TICKS:{ticks_str}"), expected)
        self.assertEqual(parse_utc_timestamp(ticks_str), expected)
        self.assertEqual(parse_utc_timestamp(ticks), expected)

    def test_edge_and_invalid_values(self) -> None:
        self.assertIsNone(parse_utc_timestamp(None))
        self.assertIsNone(parse_utc_timestamp(True))
        self.assertIsNone(parse_utc_timestamp(""))
        self.assertIsNone(parse_utc_timestamp("not-a-timestamp"))
        ps_dt = parse_utc_timestamp("/Date(1700000000000)/")
        self.assertEqual(ps_dt, datetime.fromtimestamp(1700000000, tz=timezone.utc))


class ValidatePrivateServerAddressTests(unittest.TestCase):
    def test_accepts_private_and_loopback_addresses(self) -> None:
        cases = [
            ("127.0.0.1:25565", ("127.0.0.1", 25565)),
            ("10.0.0.5", ("10.0.0.5", None)),
            ("172.16.1.1", ("172.16.1.1", None)),
            ("192.168.1.50:25565", ("192.168.1.50", 25565)),
            ("[::1]:25565", ("::1", 25565)),
            ("fc00::1", ("fc00::1", None)),
            ("fd12::1", ("fd12::1", None)),
            ("[::ffff:192.168.1.5]:25565", ("::ffff:192.168.1.5", 25565)),
            ("localhost:25565", ("localhost", 25565)),
        ]
        for raw, expected in cases:
            with self.subTest(address=raw):
                self.assertEqual(validate_private_server_address(raw), expected)

    def test_rejects_public_ips_documentation_ranges_and_hostnames(self) -> None:
        rejected = [
            "8.8.8.8",
            "8.8.8.8:25565",
            "1.1.1.1",
            "2002::1",
            "192.0.2.1",
            "169.254.169.254",
            "172.32.0.1",
            "0.0.0.0",
            "100.64.0.1",
            "::",
            "fe80::1",
            "fec0::1",
            "[fc00::1%eth0]",
            "[fe80::1%1]",
            "::ffff:8.8.8.8",
            "::ffff:169.254.1.1",
            "play.example.com",
            "play.example.com:25565",
        ]
        for raw in rejected:
            with self.subTest(address=raw):
                with self.assertRaises(SafetyError) as ctx:
                    validate_private_server_address(raw)
                self.assertNotIn("link-local", str(ctx.exception).lower())
                self.assertEqual(ctx.exception.error_code, "non_private_server_address")

    def test_rejects_malformed_address_with_usage_error(self) -> None:
        for raw in ("", "127.0.0.1:0", "127.0.0.1:70000", "127.0.0.1 25565", "[::1"):
            with self.subTest(address=raw):
                with self.assertRaises(UsageError):
                    validate_private_server_address(raw)


class VersionInRangeTests(unittest.TestCase):
    def test_maven_ranges(self) -> None:
        self.assertIs(version_in_range("1.18.2", "[1.18.2,1.19)", style="maven"), True)
        self.assertIs(version_in_range("1.18.3", "[1.18.2,1.19)", style="maven"), True)
        self.assertIs(version_in_range("1.18.1", "[1.18.2,1.19)", style="maven"), False)
        self.assertIs(version_in_range("1.19", "[1.18.2,1.19)", style="maven"), False)
        self.assertIs(version_in_range("1.19.0", "[1.18.2,1.19)", style="maven"), False)
        # Auto-detected Maven style
        self.assertIs(version_in_range("1.18.2", "[1.18.2,1.19)"), True)
        self.assertIs(version_in_range("1.19", "[1.18.2,1.19)"), False)
        self.assertIs(version_in_range("1.21.1", "[1.21.1]"), True)
        self.assertIs(version_in_range("1.21.2", "[1.21.1]"), False)
        self.assertIs(version_in_range("1.18.2", "(1.18.2,1.19]"), False)
        self.assertIs(version_in_range("1.19", "(1.18.2,1.19]"), True)

    def test_fabric_semver_ranges(self) -> None:
        self.assertIs(version_in_range("1.21.1", ">=1.21.1 <1.21.2", style="semver"), True)
        self.assertIs(version_in_range("1.21.0", ">=1.21.1 <1.21.2", style="semver"), False)
        self.assertIs(version_in_range("1.21.2", ">=1.21.1 <1.21.2", style="semver"), False)
        # Auto-detected SemVer style
        self.assertIs(version_in_range("1.21.1", ">=1.21.1 <1.21.2"), True)
        self.assertIs(version_in_range("1.21.2", ">=1.21.1 <1.21.2"), False)
        self.assertIs(version_in_range("1.21.4", "1.21.1 || 1.21.4"), True)
        self.assertIs(version_in_range("1.21.5", "1.21.x"), True)


class SyntheticPrismInstanceTests(unittest.TestCase):
    def setUp(self) -> None:
        self._tmp = tempfile.TemporaryDirectory()
        self.tmp_path = Path(self._tmp.name)
        self.prism_root, self.inst_dir = _create_synthetic_prism_root(self.tmp_path)
        self.shadow_root = self.tmp_path / "shadow-root"
        from cma_cli import config as config_mod

        self.shadow_ws = config_mod.resolve_shadow_workspace(REPO_ROOT, shadow_root=self.shadow_root, ensure=True)
        self.runtime_root = self.tmp_path / "cma-runtime"
        self.runtime_root.mkdir(parents=True, exist_ok=True)

        self._env_patch = mock.patch.dict(
            os.environ,
            {
                "CMA_PRISM_ROOT": str(self.prism_root),
                "CMA_SHADOW_ROOT": str(self.shadow_root),
                "CMA_RUNTIME_ROOT": str(self.runtime_root),
                "CMA_CLI_CONFIG": str(self.tmp_path / "cli-config.json"),
            },
            clear=False,
        )
        self._env_patch.start()
        self._proc_patch = mock.patch.object(instance, "list_candidate_processes", return_value=[])
        self._proc_patch.start()

    def tearDown(self) -> None:
        self._proc_patch.stop()
        self._env_patch.stop()
        self._tmp.cleanup()

    def test_launch_instance_rejects_public_server_with_safety_error(self) -> None:
        inst = resolve_instance("test-inst", prism_root=self.prism_root, shadow_workspace=self.shadow_ws)
        with (
            mock.patch.object(instance, "spawn_detached") as mock_spawn,
            mock.patch.object(instance, "resolve_prism_executable") as mock_exe,
        ):
            with self.assertRaises(SafetyError) as ctx:
                launch_instance(
                    inst,
                    prism_root=self.prism_root,
                    shadow_workspace=self.shadow_ws,
                    server="8.8.8.8:25565",
                    dry_run=False,
                )
            self.assertEqual(ctx.exception.error_code, "non_private_server_address")
            mock_spawn.assert_not_called()
            mock_exe.assert_not_called()

    def test_list_and_resolve_survive_sibling_with_malformed_bridge_toml(self) -> None:
        broken_dir = self.prism_root / "instances" / "broken-inst"
        broken_cfg_dir = broken_dir / ".minecraft" / "config" / "cma"
        broken_cfg_dir.mkdir(parents=True, exist_ok=True)
        (broken_dir / "instance.cfg").write_text("name=Broken Sibling\n", encoding="utf-8")
        (broken_dir / "mmc-pack.json").write_text(
            json.dumps({"components": [{"uid": "net.minecraft", "version": "1.18.2"}]}),
            encoding="utf-8",
        )
        # Invalid UTF-8 bytes force read_bridge_toml to raise UnicodeDecodeError.
        (broken_cfg_dir / "cma-client.toml").write_bytes(b"\xff\xfe\x80[bridge]\nport = \x81\n")

        instances = list_instances(prism_root=self.prism_root, shadow_workspace=self.shadow_ws)
        by_id = {item["instanceId"]: item for item in instances}
        self.assertIn("test-inst", by_id)
        self.assertIn("broken-inst", by_id)
        self.assertIn("error", by_id["broken-inst"]["bridge"])

        resolved = resolve_instance("test-inst", prism_root=self.prism_root, shadow_workspace=self.shadow_ws)
        self.assertEqual(resolved["instanceId"], "test-inst")
        self.assertEqual(resolved["minecraftVersion"], "1.18.2")
        self.assertEqual(resolved["loader"], "forge")

    def test_install_refuses_slim_jar_even_with_force(self) -> None:
        inst = resolve_instance("test-inst", prism_root=self.prism_root, shadow_workspace=self.shadow_ws)
        slim_jar = _make_synthetic_forge_jar(self.tmp_path / "staging" / "CodexMinecraftAugment-0.18.3-slim.jar")
        with self.assertRaises(SafetyError) as ctx:
            install_mod_into_instance(inst, jar_path=slim_jar, force=True)
        self.assertEqual(ctx.exception.error_code, "slim_jar_rejected")

    def test_install_refuses_when_client_running(self) -> None:
        inst = resolve_instance("test-inst", prism_root=self.prism_root, shadow_workspace=self.shadow_ws)
        running_inst = InstanceRecord({**inst, "running": True, "pid": 42424})
        valid_jar = _make_synthetic_forge_jar(self.tmp_path / "staging" / "CodexMinecraftAugment-0.18.3.jar")
        with self.assertRaises(SafetyError) as ctx:
            install_mod_into_instance(running_inst, jar_path=valid_jar)
        self.assertEqual(ctx.exception.error_code, "client_running")

    def test_install_backup_sha256_and_restore_roundtrip(self) -> None:
        mods_dir = self.inst_dir / ".minecraft" / "mods"
        old_jar = _make_synthetic_forge_jar(
            mods_dir / "CodexMinecraftAugment-0.18.2-old.jar",
            version="0.18.2-old",
            payload=b"old-cma-binary-payload",
        )
        old_sha = _sha256_file(old_jar)

        new_jar = _make_synthetic_forge_jar(
            self.tmp_path / "staging" / "CodexMinecraftAugment-0.18.3-new.jar",
            version="0.18.3-new",
            payload=b"new-cma-binary-payload",
        )
        new_sha = _sha256_file(new_jar)

        inst = resolve_instance("test-inst", prism_root=self.prism_root, shadow_workspace=self.shadow_ws)
        install_res = install_mod_into_instance(inst, jar_path=new_jar)

        installed_path = Path(install_res["installed"])
        backup_dir = Path(install_res["backup"])
        self.assertTrue(installed_path.is_file())
        self.assertEqual(install_res["sha256"], new_sha)
        self.assertEqual(_sha256_file(installed_path), new_sha)
        self.assertFalse(old_jar.exists())
        self.assertEqual(install_res["replaced"], ["CodexMinecraftAugment-0.18.2-old.jar"])
        self.assertTrue((backup_dir / "CodexMinecraftAugment-0.18.2-old.jar").is_file())
        self.assertTrue((backup_dir / "restore.json").is_file())

        restore_res = restore_mod_into_instance(inst, backup_dir)
        self.assertEqual(restore_res["restored"], ["CodexMinecraftAugment-0.18.2-old.jar"])
        self.assertEqual(restore_res["movedAside"], ["CodexMinecraftAugment-0.18.3-new.jar"])
        self.assertTrue(old_jar.is_file())
        self.assertEqual(_sha256_file(old_jar), old_sha)
        self.assertFalse(installed_path.exists())

    def test_restore_rejects_traversal_and_path_separators_in_replaced(self) -> None:
        inst = resolve_instance("test-inst", prism_root=self.prism_root, shadow_workspace=self.shadow_ws)
        bad_names = ["..", "../escape.jar", "sub/evil.jar", "sub\\evil.jar"]
        for idx, bad_name in enumerate(bad_names):
            with self.subTest(bad_name=bad_name):
                bdir = self.tmp_path / f"bad-backup-{idx}"
                bdir.mkdir(parents=True, exist_ok=True)
                manifest = {
                    "schemaVersion": 1,
                    "folder": "test-inst",
                    "display": "Test Forge Instance",
                    "installed": [],
                    "replaced": [{"name": bad_name, "sha256": "a" * 64}],
                }
                (bdir / "restore.json").write_text(json.dumps(manifest), encoding="utf-8")
                with self.assertRaises(SafetyError) as ctx:
                    restore_mod_into_instance(inst, bdir)
                self.assertEqual(ctx.exception.error_code, "restore_manifest_invalid")

    def test_quit_instance_fails_closed_on_image_and_start_time_mismatch(self) -> None:
        base_inst = resolve_instance("test-inst", prism_root=self.prism_root, shadow_workspace=self.shadow_ws)
        t0 = datetime(2026, 12, 5, 18, 0, 0, tzinfo=timezone.utc)
        running_inst = InstanceRecord(
            {
                **base_inst,
                "running": True,
                "pid": 54321,
                "processId": 54321,
                "processMatch": "gameDir",
                "processStartTimeUtc": "2026-12-05T18:00:00Z",
            }
        )

        # 1. Non-game image name mismatch -> fail closed before bridge or WM_CLOSE
        with (
            mock.patch.object(
                instance,
                "get_live_pid_info",
                return_value=LivePidInfo(pid=54321, name="notepad", start_time_utc=t0),
            ),
            mock.patch.object(instance, "close_main_window") as mock_wm_close,
            mock.patch.object(instance, "_open_bridge_client") as mock_bridge,
        ):
            res = quit_instance(running_inst, prism_root=self.prism_root, shadow_workspace=self.shadow_ws, timeout_seconds=5)
            self.assertFalse(res["exited"])
            self.assertEqual(res["reason"], "process_identity_mismatch")
            self.assertEqual(res["actualImageName"], "notepad")
            mock_wm_close.assert_not_called()
            mock_bridge.assert_not_called()

        # 2. Start-time mismatch (PID reused by a newer javaw) -> fail closed before bridge or WM_CLOSE
        with (
            mock.patch.object(
                instance,
                "get_live_pid_info",
                return_value=LivePidInfo(pid=54321, name="javaw", start_time_utc=t0 + timedelta(seconds=120)),
            ),
            mock.patch.object(instance, "close_main_window") as mock_wm_close,
            mock.patch.object(instance, "_open_bridge_client") as mock_bridge,
        ):
            res = quit_instance(running_inst, prism_root=self.prism_root, shadow_workspace=self.shadow_ws, timeout_seconds=5)
            self.assertFalse(res["exited"])
            self.assertEqual(res["reason"], "process_identity_mismatch")
            mock_wm_close.assert_not_called()
            mock_bridge.assert_not_called()

        # 3. Mid-quit PID reuse after unreachable bridge -> NEVER calls WM_CLOSE on non-game PID
        live_seq = [
            LivePidInfo(pid=54321, name="javaw", start_time_utc=t0),
            LivePidInfo(pid=54321, name="explorer", start_time_utc=t0 + timedelta(seconds=10)),
        ]
        with (
            mock.patch.object(instance, "get_live_pid_info", side_effect=live_seq),
            mock.patch.object(instance, "is_same_process_alive", return_value=True),
            mock.patch.object(instance, "wait_for_process_exit", return_value=False),
            mock.patch.object(instance, "_open_bridge_client", side_effect=BridgeError("unreachable")),
            mock.patch.object(instance, "close_main_window") as mock_wm_close,
        ):
            res = quit_instance(running_inst, prism_root=self.prism_root, shadow_workspace=self.shadow_ws, timeout_seconds=5)
            self.assertFalse(res["exited"])
            self.assertEqual(res["reason"], "process_identity_mismatch")
            mock_wm_close.assert_not_called()

    def test_devrun_status_and_launch_dry_run_json(self) -> None:
        proj_dir = self.tmp_path / "fake-gradle-project"
        proj_dir.mkdir(parents=True, exist_ok=True)
        (proj_dir / "gradlew.bat").write_text("@echo off\r\n", encoding="utf-8")
        gradlew_sh = proj_dir / "gradlew"
        gradlew_sh.write_text("#!/usr/bin/env sh\n", encoding="utf-8")
        if os.name != "nt":
            gradlew_sh.chmod(gradlew_sh.stat().st_mode | stat.S_IXUSR)

        with mock.patch.object(instance, "spawn_detached") as mock_spawn:
            # devrun status --json
            out_status = io.StringIO()
            err_status = io.StringIO()
            with contextlib.redirect_stdout(out_status), contextlib.redirect_stderr(err_status):
                rc_status = cli.main(
                    [
                        "instance",
                        "devrun",
                        "status",
                        "--project",
                        str(proj_dir),
                        "--prism",
                        str(self.prism_root),
                        "--shadow",
                        str(self.shadow_root),
                        "--json",
                    ]
                )
            self.assertEqual(rc_status, EXIT_OK, msg=err_status.getvalue())
            status_payload = json.loads(out_status.getvalue())
            self.assertTrue(status_payload["ok"])
            self.assertEqual(status_payload["command"], "instance devrun status")
            self.assertFalse(status_payload["data"]["running"])
            self.assertEqual(status_payload["data"]["task"], "runClient")

            # devrun launch --dry-run --json
            out_launch = io.StringIO()
            err_launch = io.StringIO()
            with contextlib.redirect_stdout(out_launch), contextlib.redirect_stderr(err_launch):
                rc_launch = cli.main(
                    [
                        "instance",
                        "devrun",
                        "launch",
                        "--project",
                        str(proj_dir),
                        "--prism",
                        str(self.prism_root),
                        "--shadow",
                        str(self.shadow_root),
                        "--dry-run",
                        "--json",
                    ]
                )
            self.assertEqual(rc_launch, EXIT_OK, msg=err_launch.getvalue())
            launch_payload = json.loads(out_launch.getvalue())
            self.assertTrue(launch_payload["ok"])
            self.assertEqual(launch_payload["command"], "instance devrun launch")
            self.assertTrue(launch_payload["data"]["dryRun"])
            self.assertIn("--no-daemon", launch_payload["data"]["command"])
            self.assertIn("runClient", launch_payload["data"]["command"])
            mock_spawn.assert_not_called()

    def test_install_and_restore_refuse_reparse_at_instance_directory(self) -> None:
        real_target = self.tmp_path / "external_instance_target"
        (real_target / ".minecraft" / "mods").mkdir(parents=True, exist_ok=True)
        (real_target / "instance.cfg").write_text("[General]\nname=Junctioned Pack\n", encoding="utf-8")
        (real_target / "mmc-pack.json").write_text(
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
        jar_file = self.tmp_path / "CodexMinecraftAugment-forge-1.18.2-0.18.3.jar"
        _make_synthetic_forge_jar(jar_file, mc_range="[1.18.2,1.19)")

        link_inst = self.prism_root / "instances" / "junctioned-pack"
        if os.name == "nt":
            res = subprocess.run(
                ["cmd.exe", "/c", "mklink", "/J", str(link_inst), str(real_target)],
                capture_output=True,
                text=True,
                check=False,
            )
            if res.returncode != 0:
                self.skipTest(f"mklink /J unavailable: {res.stderr}")
        else:
            os.symlink(real_target, link_inst)

        try:
            with mock.patch.object(instance, "list_candidate_processes", return_value=[]):
                inst = resolve_instance("junctioned-pack", self.prism_root, self.shadow_root)

            with self.assertRaises(SafetyError) as cm_inst:
                install_mod_into_instance(inst, jar_path=jar_file, force=True)
            self.assertEqual(cm_inst.exception.error_code, "reparse_point_rejected")

            # Also verify restore refuses a junction at the instance directory itself.
            backup_dir = real_target / ".minecraft" / "mods" / ".cma-backups" / "20260101T000000Z"
            backup_dir.mkdir(parents=True, exist_ok=True)
            (backup_dir / "restore.json").write_text(
                json.dumps({"folder": "junctioned-pack", "installed": [], "replaced": []}),
                encoding="utf-8",
            )
            with self.assertRaises(SafetyError) as cm_rest:
                restore_mod_into_instance(inst, backup_dir=link_inst / ".minecraft" / "mods" / ".cma-backups" / "20260101T000000Z")
            self.assertEqual(cm_rest.exception.error_code, "reparse_point_rejected")
        finally:
            if link_inst.exists() or link_inst.is_symlink():
                if os.name == "nt":
                    subprocess.run(["cmd.exe", "/c", "rmdir", str(link_inst)], check=False)
                else:
                    link_inst.unlink(missing_ok=True)

    def test_strict_windows_process_check_rejects_empty_commandline_for_javaw(self) -> None:
        from cma_cli import process as proc_mod

        fake_stdout = json.dumps([{"ProcessId": 4321, "Name": "javaw.exe", "CommandLine": "", "StartTimeUtc": ""}])
        fake_res = subprocess.CompletedProcess(args=["powershell.exe"], returncode=0, stdout=fake_stdout, stderr="")
        with mock.patch.object(proc_mod.subprocess, "run", return_value=fake_res):
            with self.assertRaises(SafetyError) as cm:
                proc_mod._list_windows_processes(proc_mod.DEFAULT_GAME_IMAGE_PATTERN, strict=True)
            self.assertEqual(cm.exception.error_code, "process_enumeration_failed")
            self.assertEqual(proc_mod._list_windows_processes(proc_mod.DEFAULT_GAME_IMAGE_PATTERN, strict=False), [])

    def test_install_mod_interrupt_during_staging_leaves_existing_jar_untouched(self) -> None:
        inst_dir = self.prism_root / "instances" / "atomic-pack"
        mods_dir = inst_dir / ".minecraft" / "mods"
        mods_dir.mkdir(parents=True, exist_ok=True)
        (inst_dir / "instance.cfg").write_text("[General]\nname=Atomic Pack\n", encoding="utf-8")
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
        old_jar = mods_dir / "CodexMinecraftAugment-forge-1.18.2-0.18.2.jar"
        _make_synthetic_forge_jar(old_jar, mc_range="[1.18.2,1.19)")
        old_bytes = old_jar.read_bytes()

        new_jar = self.tmp_path / "CodexMinecraftAugment-forge-1.18.2-0.18.3.jar"
        _make_synthetic_forge_jar(new_jar, mc_range="[1.18.2,1.19)")

        with mock.patch.object(instance, "list_candidate_processes", return_value=[]):
            inst = resolve_instance("atomic-pack", self.prism_root, self.shadow_root)

        def _interrupt_copy(_src: str, dst: str) -> None:
            Path(dst).write_bytes(b"partial-bytes")
            raise KeyboardInterrupt("simulated Ctrl+C mid-copy")

        with mock.patch.object(instance.shutil, "copy2", side_effect=_interrupt_copy):
            with self.assertRaises(KeyboardInterrupt):
                install_mod_into_instance(inst, jar_path=new_jar, force=True)

        self.assertTrue(old_jar.is_file(), "Existing CMA JAR must remain intact after interrupted staging copy")
        self.assertEqual(old_jar.read_bytes(), old_bytes)
        self.assertEqual(list(mods_dir.glob("*.tmp.*")), [], "Temp staging file must be cleaned up on interrupt")

    def test_matches_game_dir_handles_linux_quoted_equals_with_spaces(self) -> None:
        from cma_cli import process as proc_mod

        game_root = "/home/user/Vault Hunters/.minecraft"
        cmdline = f'/usr/bin/java -Xmx4G "--gameDir={game_root}" --version 1.18.2'
        self.assertEqual(extract_game_dir_values(cmdline), [(True, game_root)])
        with mock.patch.object(proc_mod, "is_windows", return_value=False):
            self.assertTrue(matches_game_dir(cmdline, game_root))
            self.assertFalse(matches_game_dir(cmdline, "/home/user/Vault Hunters 2/.minecraft"))
            self.assertTrue(matches_game_dir(f'/usr/bin/java --gameDir="{game_root}" --version 1.18.2', game_root))
            self.assertTrue(matches_game_dir(f'/usr/bin/java --gameDir "{game_root}" --version 1.18.2', game_root))

    def test_list_posix_processes_hidepid_and_zombie_race(self) -> None:
        from cma_cli import process as proc_mod

        class _FakeEntry:
            def __init__(self, name: str, path: str) -> None:
                self.name = name
                self.path = path

        # 1. hidepid=1: PermissionError on non-owned /proc/1/comm is ignored even in strict=True.
        fake_root_dir = self.tmp_path / "proc_hidepid"
        (fake_root_dir / "1").mkdir(parents=True)
        entry_root = _FakeEntry("1", str(fake_root_dir / "1"))

        orig_read_text = Path.read_text

        def _deny_comm(path_self: Path, *args: object, **kwargs: object) -> str:
            if path_self.name == "comm":
                raise PermissionError(13, "Permission denied", str(path_self))
            return orig_read_text(path_self, *args, **kwargs)

        root_stat = mock.MagicMock(st_uid=0)
        user_stat = mock.MagicMock(st_uid=1000)

        with (
            mock.patch.object(proc_mod.Path, "is_dir", return_value=True),
            mock.patch.object(proc_mod.os, "scandir", return_value=[entry_root]),
            mock.patch.object(proc_mod, "_posix_boot_time", return_value=0.0),
            mock.patch.object(proc_mod, "_posix_clk_tck", return_value=100.0),
            mock.patch.object(proc_mod, "_posix_read_stat", return_value=None),
            mock.patch.object(proc_mod.os, "geteuid", return_value=1000, create=True),
            mock.patch.object(proc_mod.os, "stat", return_value=root_stat),
            mock.patch.object(Path, "read_text", _deny_comm),
        ):
            self.assertEqual(proc_mod._list_posix_processes(proc_mod.DEFAULT_GAME_IMAGE_PATTERN, strict=True), [])

        # Same-user PermissionError on /proc/<pid>/comm must still fail closed under strict=True.
        with (
            mock.patch.object(proc_mod.Path, "is_dir", return_value=True),
            mock.patch.object(proc_mod.os, "scandir", return_value=[entry_root]),
            mock.patch.object(proc_mod, "_posix_boot_time", return_value=0.0),
            mock.patch.object(proc_mod, "_posix_clk_tck", return_value=100.0),
            mock.patch.object(proc_mod, "_posix_read_stat", return_value=None),
            mock.patch.object(proc_mod.os, "geteuid", return_value=1000, create=True),
            mock.patch.object(proc_mod.os, "stat", return_value=user_stat),
            mock.patch.object(Path, "read_text", _deny_comm),
        ):
            with self.assertRaises(SafetyError) as cm_own:
                proc_mod._list_posix_processes(proc_mod.DEFAULT_GAME_IMAGE_PATTERN, strict=True)
            self.assertEqual(cm_own.exception.error_code, "process_enumeration_failed")

        # 2. Zombie race: java turns 'Z' between _posix_read_stat and _posix_read_cmdline -> skipped cleanly.
        (fake_root_dir / "4242").mkdir(parents=True)
        (fake_root_dir / "4242" / "comm").write_text("java\n", encoding="utf-8")
        entry_java = _FakeEntry("4242", str(fake_root_dir / "4242"))

        with (
            mock.patch.object(proc_mod.Path, "is_dir", return_value=True),
            mock.patch.object(proc_mod.os, "scandir", return_value=[entry_java]),
            mock.patch.object(proc_mod, "_posix_boot_time", return_value=0.0),
            mock.patch.object(proc_mod, "_posix_clk_tck", return_value=100.0),
            mock.patch.object(proc_mod, "_posix_read_stat", side_effect=[("S", None), ("Z", None)]),
            mock.patch.object(proc_mod, "_posix_read_cmdline", return_value=""),
            mock.patch.object(proc_mod.os, "geteuid", return_value=1000, create=True),
        ):
            self.assertEqual(proc_mod._list_posix_processes(proc_mod.DEFAULT_GAME_IMAGE_PATTERN, strict=True), [])

        # Still-running java ('S' on recheck) with empty cmdline still fails closed under strict=True.
        with (
            mock.patch.object(proc_mod.Path, "is_dir", return_value=True),
            mock.patch.object(proc_mod.os, "scandir", return_value=[entry_java]),
            mock.patch.object(proc_mod, "_posix_boot_time", return_value=0.0),
            mock.patch.object(proc_mod, "_posix_clk_tck", return_value=100.0),
            mock.patch.object(proc_mod, "_posix_read_stat", side_effect=[("S", None), ("S", None)]),
            mock.patch.object(proc_mod, "_posix_read_cmdline", return_value=""),
            mock.patch.object(proc_mod.os, "geteuid", return_value=1000, create=True),
        ):
            with self.assertRaises(SafetyError) as cm_live:
                proc_mod._list_posix_processes(proc_mod.DEFAULT_GAME_IMAGE_PATTERN, strict=True)
            self.assertEqual(cm_live.exception.error_code, "process_enumeration_failed")

    def test_resolve_instance_without_processes_skips_enumeration_and_ready_fails_fast_on_crash(self) -> None:
        prism = self.tmp_path / "prism-fast"
        inst_dir = prism / "instances" / "FastTest"
        game_dir = inst_dir / ".minecraft"
        (game_dir / "crash-reports").mkdir(parents=True, exist_ok=True)
        (game_dir / "logs").mkdir(parents=True, exist_ok=True)
        (prism / "prismlauncher.cfg").write_text("[General]\nInstanceDir=instances\n", encoding="utf-8")
        (inst_dir / "instance.cfg").write_text("name=FastTest\n", encoding="utf-8")
        (inst_dir / "mmc-pack.json").write_text(
            json.dumps({"components": [{"uid": "net.minecraft", "version": "1.18.2"}, {"uid": "net.minecraftforge", "version": "40.2.0"}]}),
            encoding="utf-8",
        )

        # 1. include_processes=False skips list_candidate_processes completely (Gap #14)
        with mock.patch.object(instance, "list_candidate_processes", side_effect=AssertionError("should not enumerate processes")):
            rec = instance.resolve_instance("FastTest", prism_root=prism, include_processes=False)
            self.assertEqual(rec["instanceId"], "FastTest")
            self.assertEqual(rec["processMatch"], "skipped")
            self.assertEqual(Path(rec["gameRoot"]).resolve(), game_dir.resolve())

        # 2. _tail_latest_log reads bounded tail bytes and caps per-line length
        big_log = game_dir / "logs" / "latest.log"
        long_line = "X" * 900
        big_content = ("early-line-0123456789\n" * 6000) + f"penultimate\n{long_line}\nFATAL config crash\n"
        big_log.write_text(big_content, encoding="utf-8")
        tail = instance._tail_latest_log(game_dir, max_lines=3, max_bytes=65536, max_line_chars=500)
        self.assertEqual(len(tail), 3)
        self.assertEqual(tail[0], "penultimate")
        self.assertEqual(len(tail[1]), 503)  # 500 + "..."
        self.assertTrue(tail[1].endswith("..."))
        self.assertEqual(tail[2], "FATAL config crash")

        # 3. _ready_instance fails fast with client_crashed after 2 consecutive confirmed not-running polls
        crash_file = game_dir / "crash-reports" / "crash-2026-12-06_00.00.01-client.txt"

        def _launch_and_write_crash(*_a: object, **_kw: object) -> dict[str, object]:
            crash_file.write_text("crash!\n", encoding="utf-8")
            future_mtime = time.time() + 1.0
            os.utime(crash_file, (future_mtime, future_mtime))
            return {"requestSubmitted": True, "prismLogOffset": 0}

        fake_inst = instance.resolve_instance("FastTest", prism_root=prism, include_processes=False)
        mono_t = [100.0]

        def _step_mono() -> float:
            mono_t[0] += 4.0
            return mono_t[0]

        with (
            mock.patch.object(instance, "_probe_instance_bridge", return_value=None),
            mock.patch.object(instance, "launch_instance", side_effect=_launch_and_write_crash),
            mock.patch.object(instance, "read_prism_log_since", return_value=""),
            mock.patch.object(instance, "resolve_instance", return_value=fake_inst),
            mock.patch.object(instance, "_sleep_lifecycle", return_value=None),
            mock.patch.object(instance.time, "monotonic", side_effect=_step_mono),
        ):
            with self.assertRaises(BridgeError) as cm_crash:
                instance._ready_instance(
                    fake_inst,
                    prism_root=prism,
                    menu_only=True,
                    timeout_seconds=120,
                )
            self.assertEqual(cm_crash.exception.error_code, "client_crashed")
            self.assertIn("crash-2026-12-06_00.00.01-client.txt", str(cm_crash.exception))

        # 4. Negative crash test: one not-running poll, transient error, then running JVM must NOT false-positive client_crashed
        alive_inst = instance.InstanceRecord({**dict(fake_inst), "running": True, "pid": os.getpid(), "processId": os.getpid()})
        probe_calls = [0]
        fake_client = mock.MagicMock()

        def _probe_becomes_ready(*_a: object, **_kw: object) -> object:
            probe_calls[0] += 1
            if probe_calls[0] <= 4:
                return None
            return (mock.MagicMock(base_url="http://127.0.0.1:47653"), fake_client, {"armed": True})

        resolve_seq = [fake_inst, RuntimeError("transient WMI error"), fake_inst, alive_inst, alive_inst]
        resolve_idx = [0]

        def _flaky_resolve(*_a: object, **_kw: object) -> object:
            idx = min(resolve_idx[0], len(resolve_seq) - 1)
            resolve_idx[0] += 1
            val = resolve_seq[idx]
            if isinstance(val, BaseException):
                raise val
            return val

        mono_t2 = [500.0]

        def _step_mono2() -> float:
            mono_t2[0] += 4.0
            return mono_t2[0]

        with (
            mock.patch.object(instance, "_probe_instance_bridge", side_effect=_probe_becomes_ready),
            mock.patch.object(instance, "launch_instance", side_effect=_launch_and_write_crash),
            mock.patch.object(instance, "read_prism_log_since", return_value=""),
            mock.patch.object(instance, "resolve_instance", side_effect=_flaky_resolve),
            mock.patch.object(instance, "_extract_observation", return_value={"screen": "TitleScreen"}),
            mock.patch.object(instance, "_sleep_lifecycle", return_value=None),
            mock.patch.object(instance.time, "monotonic", side_effect=_step_mono2),
        ):
            res_ok = instance._ready_instance(
                fake_inst,
                prism_root=prism,
                menu_only=True,
                timeout_seconds=120,
            )
            self.assertEqual(res_ok["bridge"], {"armed": True})

    def test_resolve_prism_executable_macos_and_linux_flatpak_launch(self) -> None:
        fake_home = self.tmp_path / "home-macos"
        user_app_bin = (
            fake_home / "Applications" / "Prism Launcher.app" / "Contents" / "MacOS" / "prismlauncher"
        )
        user_app_bin.parent.mkdir(parents=True, exist_ok=True)
        user_app_bin.write_text("#!/bin/sh\n", encoding="utf-8")

        sys_app_bin = Path("/Applications/Prism Launcher.app/Contents/MacOS/prismlauncher")
        orig_is_file = Path.is_file

        # 1. macOS: checks /Applications first, then ~/Applications, then shutil.which("prismlauncher")
        with (
            mock.patch.object(instance, "is_windows", return_value=False),
            mock.patch.object(instance.sys, "platform", "darwin"),
            mock.patch.object(Path, "home", return_value=fake_home),
            mock.patch.object(instance.shutil, "which", return_value=None),
            mock.patch.object(
                Path,
                "is_file",
                side_effect=lambda p: False if p == sys_app_bin else orig_is_file(p),
                autospec=True,
            ),
        ):
            found_user = instance.resolve_prism_executable()
            self.assertEqual(found_user, Path(os.path.abspath(str(user_app_bin))))

        # macOS: /Applications preferred over ~/Applications when present
        with (
            mock.patch.object(instance, "is_windows", return_value=False),
            mock.patch.object(instance.sys, "platform", "darwin"),
            mock.patch.object(Path, "home", return_value=fake_home),
            mock.patch.object(instance.shutil, "which", return_value=None),
            mock.patch.object(
                Path,
                "is_file",
                side_effect=lambda p: True if p == sys_app_bin else orig_is_file(p),
                autospec=True,
            ),
        ):
            found_sys = instance.resolve_prism_executable()
            self.assertEqual(found_sys, Path(os.path.abspath(str(sys_app_bin))))

        # macOS: falls back to shutil.which("prismlauncher") when neither .app bundle exists
        path_bin = self.tmp_path / "homebrew-bin" / "prismlauncher"
        path_bin.parent.mkdir(parents=True, exist_ok=True)
        path_bin.write_text("#!/bin/sh\n", encoding="utf-8")
        with (
            mock.patch.object(instance, "is_windows", return_value=False),
            mock.patch.object(instance.sys, "platform", "darwin"),
            mock.patch.object(Path, "home", return_value=self.tmp_path / "empty-mac-home"),
            mock.patch.object(instance.shutil, "which", return_value=str(path_bin)),
            mock.patch.object(
                Path,
                "is_file",
                side_effect=lambda p: False if p == sys_app_bin else orig_is_file(p),
                autospec=True,
            ),
        ):
            found_path = instance.resolve_prism_executable()
            self.assertEqual(found_path, Path(os.path.abspath(str(path_bin))))

        # 2. Linux Flatpak fallback when native prismlauncher is absent
        inst = resolve_instance("test-inst", prism_root=self.prism_root, shadow_workspace=self.shadow_ws)
        std_linux_bins = {Path("/usr/bin/prismlauncher"), Path("/usr/local/bin/prismlauncher")}

        def _which_flatpak(cmd: str) -> str | None:
            return "/usr/bin/flatpak" if cmd == "flatpak" else None

        fake_info_ok = subprocess.CompletedProcess(
            args=["/usr/bin/flatpak", "info", "org.prismlauncher.PrismLauncher"],
            returncode=0,
            stdout="Prism Launcher\n",
            stderr="",
        )
        with (
            mock.patch.object(instance, "is_windows", return_value=False),
            mock.patch.object(instance.sys, "platform", "linux"),
            mock.patch.object(instance.shutil, "which", side_effect=_which_flatpak),
            mock.patch.object(
                Path,
                "is_file",
                side_effect=lambda p: False if p in std_linux_bins else orig_is_file(p),
                autospec=True,
            ),
            mock.patch.object(instance.subprocess, "run", return_value=fake_info_ok) as m_fp_run,
            mock.patch.object(instance, "spawn_detached", return_value=(43210, None)) as m_spawn,
        ):
            launch_res = launch_instance(
                inst,
                prism_root=self.prism_root,
                shadow_workspace=self.shadow_ws,
                dry_run=False,
            )
            m_fp_run.assert_called_once()
            self.assertEqual(
                m_fp_run.call_args.args[0],
                ["/usr/bin/flatpak", "info", "org.prismlauncher.PrismLauncher"],
            )
            self.assertEqual(m_fp_run.call_args.kwargs.get("stdin"), subprocess.DEVNULL)
            expected_argv = [
                "/usr/bin/flatpak",
                "run",
                "org.prismlauncher.PrismLauncher",
                "--dir",
                str(self.prism_root),
                "--launch",
                "test-inst",
            ]
            m_spawn.assert_called_once()
            self.assertEqual(m_spawn.call_args.args[0], expected_argv)
            self.assertEqual(launch_res["prismLauncher"], "/usr/bin/flatpak")
            self.assertEqual(launch_res["arguments"], expected_argv[1:])

            # Explicit --prism-launcher override pointing to a missing file MUST NOT fall back to Flatpak
            with self.assertRaises(UsageError) as bad_ctx:
                launch_instance(
                    inst,
                    prism_root=self.prism_root,
                    shadow_workspace=self.shadow_ws,
                    prism_launcher=self.tmp_path / "does-not-exist-prism",
                    dry_run=True,
                )
            self.assertEqual(bad_ctx.exception.error_code, "prism_exe_missing")

    def test_list_posix_processes_via_ps_uses_ww_flags(self) -> None:
        from cma_cli import process as process_mod

        long_game_dir = "/Users/tester/Library/Application Support/PrismLauncher/instances/very-long-instance-name/.minecraft"
        long_line = (
            f" 98765 Mon Dec 14 15:00:00 2026 /Library/Java/JavaVirtualMachines/temurin-17.jdk/Contents/Home/bin/java "
            f"-Xmx4096m -Duser.dir=/tmp --gameDir \"{long_game_dir}\" --version 1.18.2\n"
        )
        fail_first = subprocess.CompletedProcess(args=[], returncode=1, stdout="", stderr="invalid option")
        ok_second = subprocess.CompletedProcess(args=[], returncode=0, stdout=long_line, stderr="")

        with mock.patch.object(process_mod.subprocess, "run", side_effect=[fail_first, ok_second]) as m_ps:
            procs = process_mod._list_posix_processes_via_ps(process_mod.DEFAULT_GAME_IMAGE_PATTERN)

        self.assertEqual(m_ps.call_count, 2)
        self.assertEqual(m_ps.call_args_list[0].args[0], ["ps", "-ww", "-eo", "pid=,lstart=,args="])
        self.assertEqual(m_ps.call_args_list[1].args[0], ["ps", "-ww", "-ax", "-o", "pid=,lstart=,args="])
        for call in m_ps.call_args_list:
            self.assertEqual(call.kwargs.get("stdin"), subprocess.DEVNULL)
        self.assertEqual(len(procs), 1)
        self.assertEqual(procs[0].pid, 98765)
        self.assertEqual(procs[0].name, "java")
        self.assertIn(long_game_dir, procs[0].command_line)

    def test_quit_instance_respects_single_wall_clock_deadline(self) -> None:
        base_inst = resolve_instance("test-inst", prism_root=self.prism_root, shadow_workspace=self.shadow_ws)
        t0 = datetime(2026, 12, 5, 18, 0, 0, tzinfo=timezone.utc)
        running_inst = InstanceRecord(
            {
                **base_inst,
                "running": True,
                "pid": 65432,
                "processId": 65432,
                "processMatch": "gameDir",
                "processStartTimeUtc": "2026-12-05T18:00:00Z",
            }
        )
        live = LivePidInfo(pid=65432, name="javaw", start_time_utc=t0)
        clock = [100.0]
        waited: list[float] = []
        socket_timeouts: list[float] = []
        wall_timeouts: list[int] = []

        def _fake_monotonic() -> float:
            return clock[0]

        def _fake_wait(_pid: int, _start: object, *, timeout_seconds: float, **_kw: object) -> bool:
            waited.append(float(timeout_seconds))
            clock[0] += max(0.0, float(timeout_seconds))
            return False

        def _fake_open(_target: str, **kwargs: object) -> tuple[object, object]:
            socket_timeouts.append(float(kwargs.get("socket_timeout") or 0.0))
            return (mock.MagicMock(), mock.MagicMock())

        def _fake_call(_client: object, _action: str, _args: object, **kwargs: object) -> dict[str, object]:
            wall_timeouts.append(int(kwargs.get("wall_timeout") or 0))
            return {"status": "SUCCEEDED"}

        with (
            mock.patch.object(instance.time, "monotonic", side_effect=_fake_monotonic),
            mock.patch.object(instance, "get_live_pid_info", return_value=live),
            mock.patch.object(instance, "is_same_process_alive", return_value=True),
            mock.patch.object(instance, "resolve_instance", return_value=running_inst),
            mock.patch.object(instance, "_open_bridge_client", side_effect=_fake_open),
            mock.patch.object(instance, "_call_bridge_action", side_effect=_fake_call),
            mock.patch.object(instance, "_wait_process_exit_cancellable", side_effect=_fake_wait),
            mock.patch.object(instance, "close_main_window") as mock_wm_close,
        ):
            res = quit_instance(
                running_inst,
                prism_root=self.prism_root,
                shadow_workspace=self.shadow_ws,
                timeout_seconds=10,
            )

        self.assertFalse(res["exited"])
        self.assertTrue(res["retried"])
        self.assertEqual(res["reason"], "still_running_after_retry")
        self.assertAlmostEqual(sum(waited), 10.0, places=3)
        self.assertEqual(len(socket_timeouts), 2)
        self.assertTrue(all(t <= 5.0 for t in socket_timeouts))
        self.assertTrue(all(t <= 8 for t in wall_timeouts))
        mock_wm_close.assert_not_called()

    def test_quit_instance_no_bridge_preserves_post_window_close_wait_on_short_timeout(self) -> None:
        base_inst = resolve_instance("test-inst", prism_root=self.prism_root, shadow_workspace=self.shadow_ws)
        t0 = datetime(2026, 12, 5, 18, 0, 0, tzinfo=timezone.utc)
        running_inst = InstanceRecord(
            {
                **base_inst,
                "running": True,
                "pid": 65433,
                "processId": 65433,
                "processMatch": "gameDir",
                "processStartTimeUtc": "2026-12-05T18:00:00Z",
            }
        )
        live = LivePidInfo(pid=65433, name="javaw", start_time_utc=t0)
        clock = [100.0]
        steps: list[str] = []
        waited: list[float] = []

        def _fake_monotonic() -> float:
            return clock[0]

        def _fake_wait(_pid: int, _start: object, *, timeout_seconds: float, step: str = "", **_kw: object) -> bool:
            steps.append(step)
            budget = max(0.0, float(timeout_seconds))
            waited.append(budget)
            if step == "quit_wait_initial":
                clock[0] += budget
                return False
            clock[0] += min(0.3, budget)
            return budget >= 0.3

        with (
            mock.patch.object(instance.time, "monotonic", side_effect=_fake_monotonic),
            mock.patch.object(instance, "get_live_pid_info", return_value=live),
            mock.patch.object(instance, "is_same_process_alive", return_value=True),
            mock.patch.object(instance, "resolve_instance", return_value=running_inst),
            mock.patch.object(instance, "_open_bridge_client", side_effect=ConnectionError("bridge unavailable")),
            mock.patch.object(instance, "_wait_process_exit_cancellable", side_effect=_fake_wait),
            mock.patch.object(instance, "close_main_window", return_value=True) as mock_wm_close,
        ):
            res = quit_instance(
                running_inst,
                prism_root=self.prism_root,
                shadow_workspace=self.shadow_ws,
                timeout_seconds=2,
            )

        self.assertTrue(res["exited"])
        self.assertEqual(res["reason"], "window_closed_no_bridge")
        self.assertEqual(res["clientDisposition"], "closed")
        self.assertEqual(steps, ["quit_wait_initial", "quit_wait_window_close"])
        self.assertAlmostEqual(waited[0], 1.0, places=3)
        self.assertGreaterEqual(waited[1], 0.9)
        self.assertLessEqual(sum(waited), 2.0)
        mock_wm_close.assert_called_once_with(65433)

    def test_quit_instance_no_bridge_no_window_preserves_short_exit_wait(self) -> None:
        base_inst = resolve_instance("test-inst", prism_root=self.prism_root, shadow_workspace=self.shadow_ws)
        t0 = datetime(2026, 12, 5, 18, 0, 0, tzinfo=timezone.utc)
        running_inst = InstanceRecord(
            {
                **base_inst,
                "running": True,
                "pid": 65434,
                "processId": 65434,
                "processMatch": "gameDir",
                "processStartTimeUtc": "2026-12-05T18:00:00Z",
            }
        )
        live = LivePidInfo(pid=65434, name="javaw", start_time_utc=t0)
        clock = [100.0]
        steps: list[str] = []
        waited: list[float] = []

        def _fake_monotonic() -> float:
            return clock[0]

        def _fake_wait(_pid: int, _start: object, *, timeout_seconds: float, step: str = "", **_kw: object) -> bool:
            steps.append(step)
            budget = max(0.0, float(timeout_seconds))
            waited.append(budget)
            if step == "quit_wait_initial":
                clock[0] += budget
                return False
            clock[0] += min(0.3, budget)
            return budget >= 0.3

        with (
            mock.patch.object(instance.time, "monotonic", side_effect=_fake_monotonic),
            mock.patch.object(instance, "get_live_pid_info", return_value=live),
            mock.patch.object(instance, "is_same_process_alive", return_value=True),
            mock.patch.object(instance, "resolve_instance", return_value=running_inst),
            mock.patch.object(instance, "_open_bridge_client", side_effect=ConnectionError("bridge unavailable")),
            mock.patch.object(instance, "_wait_process_exit_cancellable", side_effect=_fake_wait),
            mock.patch.object(instance, "close_main_window", return_value=False) as mock_wm_close,
        ):
            res = quit_instance(
                running_inst,
                prism_root=self.prism_root,
                shadow_workspace=self.shadow_ws,
                timeout_seconds=2,
            )

        self.assertTrue(res["exited"])
        self.assertEqual(res["reason"], "exited")
        self.assertEqual(res["clientDisposition"], "closed")
        self.assertEqual(steps, ["quit_wait_initial", "quit_wait_no_window"])
        self.assertAlmostEqual(waited[0], 1.0, places=3)
        self.assertGreaterEqual(waited[1], 0.9)
        self.assertLessEqual(sum(waited), 2.0)
        mock_wm_close.assert_called_once_with(65434)

    def test_install_mod_exact_sha_noop_duplicate_collapse_and_disabled_enablement(self) -> None:
        inst = resolve_instance("test-inst", prism_root=self.prism_root, shadow_workspace=self.shadow_ws)
        mods_dir = self.inst_dir / ".minecraft" / "mods"
        backups_root = mods_dir / ".cma-backups"
        jar_v1 = _make_synthetic_forge_jar(
            self.tmp_path / "staging" / "CodexMinecraftAugment-0.18.3-test.jar",
            version="0.18.3-test",
            payload=b"idempotent-payload-bytes",
        )
        jar_hash = _sha256_file(jar_v1)

        # Initial install creates a backup directory and writes the JAR.
        first = install_mod_into_instance(inst, jar_path=jar_v1)
        self.assertEqual(first["sha256"], jar_hash)
        self.assertFalse(first["alreadyInstalled"])
        self.assertTrue(first["backedUp"])
        installed = Path(first["installed"])
        backups_before = sorted(backups_root.iterdir())
        mtime_before = installed.stat().st_mtime_ns

        # 1) Exact SHA match at exact enabled destination -> zero backup, zero copy, unchanged mtime.
        time.sleep(0.02)
        noop = install_mod_into_instance(inst, jar_path=jar_v1)
        self.assertTrue(noop["ok"])
        self.assertTrue(noop["alreadyInstalled"])
        self.assertFalse(noop["backedUp"])
        self.assertEqual(noop["backup"], "")
        self.assertEqual(noop["replaced"], [])
        self.assertEqual(noop["sha256"], jar_hash)
        self.assertNotIn("skipped", noop)
        self.assertEqual(sorted(backups_root.iterdir()), backups_before)
        self.assertEqual(installed.stat().st_mtime_ns, mtime_before)

        # 2) Duplicate JARs (exact match + stale jar with same modId) -> backs up both & collapses to one.
        stale = _make_synthetic_forge_jar(
            mods_dir / "CodexMinecraftAugment-0.18.2-stale.jar",
            version="0.18.2-stale",
            payload=b"stale-payload",
        )
        dup = install_mod_into_instance(inst, jar_path=jar_v1)
        self.assertFalse(dup["alreadyInstalled"])
        self.assertTrue(dup["backedUp"])
        self.assertEqual(len(dup["replaced"]), 2)
        self.assertFalse(stale.exists())
        self.assertTrue(installed.is_file())
        self.assertEqual(
            [p.name for p in mods_dir.iterdir() if p.is_file() and ".jar" in p.name],
            [jar_v1.name],
        )

        # 3) Same SHA bytes under .jar.disabled -> backs up .disabled and installs enabled .jar.
        disabled_path = mods_dir / f"{jar_v1.name}.disabled"
        installed.replace(disabled_path)
        reenable = install_mod_into_instance(inst, jar_path=jar_v1)
        self.assertFalse(reenable["alreadyInstalled"])
        self.assertTrue(reenable["backedUp"])
        self.assertFalse(disabled_path.exists())
        self.assertTrue(installed.is_file())
        self.assertTrue((Path(reenable["backup"]) / disabled_path.name).is_file())

    def test_quit_instance_unresponsive_tcp_socket_returns_within_deadline(self) -> None:
        import socket
        import threading
        from cma_cli import bridge as bridge_mod

        srv = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        srv.bind(("127.0.0.1", 0))
        srv.listen(8)
        port = srv.getsockname()[1]
        accepted: list[socket.socket] = []
        stop_evt = threading.Event()

        def _accept_loop() -> None:
            srv.settimeout(0.2)
            while not stop_evt.is_set():
                try:
                    conn, _ = srv.accept()
                    accepted.append(conn)
                except OSError:
                    continue

        accept_thread = threading.Thread(target=_accept_loop, daemon=True)
        accept_thread.start()

        base_inst = resolve_instance("test-inst", prism_root=self.prism_root, shadow_workspace=self.shadow_ws)
        t0 = datetime(2026, 12, 5, 18, 0, 0, tzinfo=timezone.utc)
        running_inst = InstanceRecord(
            {
                **base_inst,
                "running": True,
                "pid": 54321,
                "processId": 54321,
                "processMatch": "gameDir",
                "processStartTimeUtc": "2026-12-05T18:00:00Z",
            }
        )
        live = LivePidInfo(pid=54321, name="javaw", start_time_utc=t0)
        fake_conn = bridge_mod.BridgeConnection(
            base_url=f"http://127.0.0.1:{port}",
            token="D" * 43,
            token_file=self.tmp_path / "tok.txt",
        )
        try:
            start = time.monotonic()
            with (
                mock.patch.object(instance, "get_live_pid_info", return_value=live),
                mock.patch.object(instance, "is_same_process_alive", return_value=True),
                mock.patch.object(instance, "wait_for_process_exit", return_value=False),
                mock.patch.object(instance, "close_main_window", return_value=True),
                mock.patch.object(bridge_mod, "resolve_bridge", return_value=fake_conn),
            ):
                res = quit_instance(
                    running_inst,
                    prism_root=self.prism_root,
                    shadow_workspace=self.shadow_ws,
                    timeout_seconds=3,
                )
            elapsed = time.monotonic() - start
            self.assertLess(elapsed, 8.0, f"quit_instance hung for {elapsed:.2f}s on wedged TCP socket")
            self.assertFalse(res["exited"])
            self.assertEqual(res["pid"], 54321)
            self.assertEqual(res.get("bridge"), "unreachable")
        finally:
            stop_evt.set()
            try:
                srv.close()
            except OSError:
                pass
            for c in accepted:
                try:
                    c.close()
                except OSError:
                    pass
            accept_thread.join(timeout=2.0)


class ShadowInitAndReadyObserveTests(unittest.TestCase):
    """Regression tests for Issue #4 (shadow_collision self-poisoning) and Issue #5 CLI."""

    def setUp(self) -> None:
        self._tmp = tempfile.TemporaryDirectory()
        self.tmp_path = Path(self._tmp.name)
        self.prism_root = self.tmp_path / "prism"
        self.inst_dir = self.prism_root / "instances" / "TestInst"
        self.game_root = self.inst_dir / ".minecraft"
        (self.game_root / "mods").mkdir(parents=True, exist_ok=True)
        (self.prism_root / "prismlauncher.cfg").write_text("[General]\n", encoding="utf-8")
        (self.inst_dir / "instance.cfg").write_text(
            "InstanceType=OneSix\nname=Test Instance\n",
            encoding="utf-8",
        )
        (self.inst_dir / "mmc-pack.json").write_text(
            json.dumps(
                {
                    "components": [
                        {"uid": "net.minecraft", "version": "26.1.2"},
                        {"uid": "net.fabricmc.fabric-loader", "version": "0.16.0"},
                    ]
                }
            ),
            encoding="utf-8",
        )

    def tearDown(self) -> None:
        self._tmp.cleanup()

    def _run_main(self, argv: list[str]) -> tuple[int, str, str]:
        out = io.StringIO()
        err = io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            rc = cli.main(argv)
        return rc, out.getvalue(), err.getvalue()

    def _fake_spawn(self, argv: list[str], *, log_dir: Path | None = None, log_name: str = "x", cwd: Path | None = None):
        log_path = None
        if log_dir is not None:
            log_dir.mkdir(parents=True, exist_ok=True)
            log_path = log_dir / f"{log_name}.log"
            log_path.write_text("mock launch\n", encoding="utf-8")
        return 4242, log_path

    def _make_fake_repo(self, name: str) -> Path:
        repo = self.tmp_path / name
        (repo / ".git").mkdir(parents=True, exist_ok=True)
        (repo / "updates").mkdir(parents=True, exist_ok=True)
        (repo / "updates" / "manifest.json").write_text("{}", encoding="utf-8")
        (repo / "cma_cli").mkdir(parents=True, exist_ok=True)
        (repo / "cma_cli" / "cli.py").write_text("", encoding="utf-8")
        return repo

    def test_fresh_shadow_launch_and_list_succeed_in_repo_mode(self) -> None:
        fresh_shadow = self.tmp_path / "fresh-shadow-repo"
        fake_repo = self._make_fake_repo("fake-repo")

        with (
            mock.patch.object(instance, "list_candidate_processes", return_value=[]),
            mock.patch.object(instance, "resolve_prism_launch_command", return_value=["prism-mock"]),
            mock.patch.object(instance, "spawn_detached", side_effect=self._fake_spawn),
        ):
            rc, out, err = self._run_main(
                [
                    "instance",
                    "launch",
                    "--id",
                    "TestInst",
                    "--repo",
                    str(fake_repo),
                    "--prism",
                    str(self.prism_root),
                    "--shadow",
                    str(fresh_shadow),
                    "--json",
                ]
            )
        self.assertEqual(rc, EXIT_OK, err or out)
        ws = fresh_shadow / "fake-repo"
        self.assertTrue((ws / "workspace-identity.json").is_file())
        self.assertTrue((ws / "logs" / "prism-runtime").is_dir())

        with mock.patch.object(instance, "list_candidate_processes", return_value=[]):
            rc2, out2, err2 = self._run_main(
                [
                    "instance",
                    "list",
                    "--repo",
                    str(fake_repo),
                    "--prism",
                    str(self.prism_root),
                    "--shadow",
                    str(fresh_shadow),
                    "--json",
                ]
            )
        self.assertEqual(rc2, EXIT_OK, err2 or out2)
        payload = json.loads(out2)
        self.assertEqual(payload["data"]["count"], 1)

    def test_fresh_shadow_launch_standalone_no_repo_creates_no_markerless_dir(self) -> None:
        fresh_shadow = self.tmp_path / "fresh-shadow-standalone"
        no_repo_cwd = self.tmp_path / "no-repo-cwd"
        no_repo_cwd.mkdir(parents=True, exist_ok=True)

        seen_log_dirs: list[Path | None] = []

        def _capture_spawn(argv: list[str], *, log_dir: Path | None = None, log_name: str = "x", cwd: Path | None = None):
            seen_log_dirs.append(log_dir)
            return self._fake_spawn(argv, log_dir=log_dir, log_name=log_name, cwd=cwd)

        prev_cwd = os.getcwd()
        try:
            os.chdir(no_repo_cwd)
            with (
                mock.patch.dict(os.environ, {"CMA_REPO_ROOT": ""}, clear=False),
                mock.patch.object(instance, "list_candidate_processes", return_value=[]),
                mock.patch.object(instance, "resolve_prism_launch_command", return_value=["prism-mock"]),
                mock.patch.object(instance, "spawn_detached", side_effect=_capture_spawn),
                mock.patch("cma_cli.config.resolve_repo_root", side_effect=UsageError("no repo", code="repo_not_found")),
            ):
                rc, out, err = self._run_main(
                    [
                        "instance",
                        "launch",
                        "--id",
                        "TestInst",
                        "--prism",
                        str(self.prism_root),
                        "--shadow",
                        str(fresh_shadow),
                        "--json",
                    ]
                )
            self.assertEqual(rc, EXIT_OK, err or out)
            self.assertEqual(seen_log_dirs, [None])
            self.assertFalse((fresh_shadow / "CodexMinecraftAugment").exists())

            with (
                mock.patch.dict(os.environ, {"CMA_REPO_ROOT": ""}, clear=False),
                mock.patch.object(instance, "list_candidate_processes", return_value=[]),
                mock.patch("cma_cli.config.resolve_repo_root", side_effect=UsageError("no repo", code="repo_not_found")),
            ):
                rc2, out2, err2 = self._run_main(
                    [
                        "instance",
                        "list",
                        "--prism",
                        str(self.prism_root),
                        "--shadow",
                        str(fresh_shadow),
                        "--json",
                    ]
                )
            self.assertEqual(rc2, EXIT_OK, err2 or out2)
        finally:
            os.chdir(prev_cwd)

    def test_fresh_shadow_ready_writes_marker_and_list_succeeds(self) -> None:
        fresh_shadow = self.tmp_path / "fresh-shadow-ready"
        fake_repo = self._make_fake_repo("fake-repo-ready")

        fake_client = mock.MagicMock()
        fake_client.status.return_value = {"armed": True}
        fake_client.call_action.return_value = {"result": {"status": "SUCCEEDED", "message": "ok", "data": {}}}
        fake_client.latest_observation.return_value = {
            "observation": {
                "player": {"present": True, "dimension": "minecraft:overworld"},
                "screen": {"className": ""},
            }
        }

        with (
            mock.patch.object(instance, "list_candidate_processes", return_value=[]),
            mock.patch.object(instance, "resolve_prism_launch_command", return_value=["prism-mock"]),
            mock.patch.object(instance, "spawn_detached", side_effect=self._fake_spawn),
            mock.patch.object(
                instance,
                "_probe_instance_bridge",
                side_effect=[None, (object(), fake_client, {"armed": True})],
            ),
            mock.patch.object(instance, "_sleep_lifecycle", return_value=None),
        ):
            rc, out, err = self._run_main(
                [
                    "instance",
                    "ready",
                    "--id",
                    "TestInst",
                    "--menu-only",
                    "--repo",
                    str(fake_repo),
                    "--prism",
                    str(self.prism_root),
                    "--shadow",
                    str(fresh_shadow),
                    "--json",
                ]
            )
        self.assertEqual(rc, EXIT_OK, err or out)
        ws = fresh_shadow / "fake-repo-ready"
        self.assertTrue((ws / "workspace-identity.json").is_file())
        self.assertTrue((ws / "logs" / "prism-runtime").is_dir())

        with mock.patch.object(instance, "list_candidate_processes", return_value=[]):
            rc2, out2, err2 = self._run_main(
                [
                    "instance",
                    "list",
                    "--repo",
                    str(fake_repo),
                    "--prism",
                    str(self.prism_root),
                    "--shadow",
                    str(fresh_shadow),
                    "--json",
                ]
            )
        self.assertEqual(rc2, EXIT_OK, err2 or out2)

    def test_existing_markerless_shadow_still_fails_closed_with_shadow_collision(self) -> None:
        from cma_cli.config import ensure_shadow_workspace_for_write

        poisoned_root = self.tmp_path / "poisoned"
        poisoned_ws = poisoned_root / "CodexMinecraftAugment"
        (poisoned_ws / "logs" / "prism-runtime").mkdir(parents=True, exist_ok=True)

        with self.assertRaises(SafetyError) as ctx:
            ensure_shadow_workspace_for_write(poisoned_ws, repo_root=None)
        self.assertEqual(ctx.exception.error_code, "shadow_collision")

        fake_inst = InstanceRecord(
            {
                "instanceId": "TestInst",
                "name": "Test Instance",
                "running": False,
                "pid": 0,
                "gameRoot": str(self.game_root),
                "instancePath": str(self.inst_dir),
            }
        )
        with (
            mock.patch.object(instance, "resolve_prism_launch_command", return_value=["prism-mock"]),
            mock.patch.object(instance, "spawn_detached", side_effect=self._fake_spawn),
        ):
            with self.assertRaises(SafetyError) as ctx2:
                launch_instance(fake_inst, prism_root=self.prism_root, shadow_workspace=poisoned_ws)
        self.assertEqual(ctx2.exception.error_code, "shadow_collision")

    def test_ensure_shadow_workspace_for_write_rejects_inside_git_repo(self) -> None:
        from cma_cli.config import ensure_shadow_workspace_for_write

        repo_dir = self.tmp_path / "git-repo"
        (repo_dir / ".git").mkdir(parents=True, exist_ok=True)
        with self.assertRaises(SafetyError) as ctx:
            ensure_shadow_workspace_for_write(repo_dir / "nested-shadow", repo_root=None)
        self.assertEqual(ctx.exception.error_code, "shadow_inside_repo")

    def test_devrun_launch_initializes_shadow_marker_before_logs(self) -> None:
        fresh_shadow = self.tmp_path / "fresh-shadow-devrun"
        fake_repo = self._make_fake_repo("fake-devrun-repo")
        wrapper = fake_repo / ("gradlew.bat" if os.name == "nt" else "gradlew")
        wrapper.write_text("#!/usr/bin/env sh\n", encoding="utf-8")
        if os.name != "nt":
            wrapper.chmod(wrapper.stat().st_mode | stat.S_IXUSR)
        (fake_repo / "run").mkdir(parents=True, exist_ok=True)

        with (
            mock.patch.object(instance, "_find_devrun_processes", return_value=[]),
            mock.patch.object(instance, "spawn_detached", side_effect=self._fake_spawn),
            mock.patch.object(instance, "get_live_pid_info", return_value=None),
        ):
            rc, out, err = self._run_main(
                [
                    "instance",
                    "devrun",
                    "launch",
                    "--project",
                    str(fake_repo),
                    "--repo",
                    str(fake_repo),
                    "--shadow",
                    str(fresh_shadow),
                    "--json",
                ]
            )
        self.assertEqual(rc, EXIT_OK, err or out)
        ws = fresh_shadow / "fake-devrun-repo"
        self.assertTrue((ws / "workspace-identity.json").is_file())
        self.assertTrue((ws / "logs" / "devrun").is_dir())

    def test_extract_observation_passes_timeout_retries_and_falls_back_for_old_bridge(self) -> None:
        calls: list[tuple[str, dict[str, object], int, int]] = []

        class _RetryClient:
            def __init__(self) -> None:
                self.n = 0

            def call_action(self, action: str, args: dict[str, object], *, timeout_ticks: int = 0, wall_timeout: int = 0):
                calls.append((action, dict(args), timeout_ticks, wall_timeout))
                self.n += 1
                if self.n == 1:
                    return {
                        "result": {
                            "status": "FAILED",
                            "message": "Observation readback did not complete within 10 seconds",
                            "data": {},
                        }
                    }
                return {"result": {"status": "SUCCEEDED", "message": "ok", "data": {}}}

            def latest_observation(self) -> dict[str, object]:
                return {"observation": {"player": {"present": True}, "screen": {"className": ""}}}

        with mock.patch.object(instance, "_sleep_lifecycle", return_value=None):
            obs = instance._extract_observation(_RetryClient(), "test-reason")
        self.assertEqual(obs["player"]["present"], True)
        self.assertEqual(len(calls), 2)
        self.assertEqual(calls[0][1]["timeoutTicks"], 600)
        self.assertGreaterEqual(calls[0][3], 45)

        old_calls: list[dict[str, object]] = []

        class _OldBridgeClient:
            def call_action(self, action: str, args: dict[str, object], **_kw: object):
                old_calls.append(dict(args))
                if "timeoutTicks" in args:
                    raise BridgeError("HTTP 400: Unknown argument timeoutTicks", status_code=400, code="http_400")
                return {"result": {"status": "SUCCEEDED", "message": "ok", "data": {}}}

            def latest_observation(self) -> dict[str, object]:
                return {"observation": {"player": {"present": False}, "screen": {"className": "TitleScreen"}}}

        obs_old = instance._extract_observation(_OldBridgeClient(), "compat-reason")
        self.assertEqual(obs_old["screen"]["className"], "TitleScreen")
        self.assertEqual(old_calls, [{"reason": "compat-reason", "timeoutTicks": 600}, {"reason": "compat-reason"}])

    def test_ready_instance_no_observe_and_timeout_fallback(self) -> None:
        fake_inst = InstanceRecord(
            {
                "instanceId": "TestInst",
                "name": "Test Instance",
                "running": True,
                "pid": 123,
                "gameRoot": str(self.game_root),
                "instancePath": str(self.inst_dir),
                "processStartTimeUtc": "",
            }
        )

        # 1. skip_observe=True skips observe.capture and uses semantic screen.inspect + state.full
        seen_actions: list[str] = []

        class _SemanticClient:
            def status(self) -> dict[str, object]:
                return {"armed": True}

            def call_action(self, action: str, args: dict[str, object], **_kw: object):
                seen_actions.append(action)
                if action == "observe.capture":
                    raise AssertionError("observe.capture must not be called when skip_observe=True")
                if action == "screen.inspect":
                    return {
                        "result": {
                            "status": "SUCCEEDED",
                            "data": {"screen": {"open": True, "className": "net.minecraft.client.gui.screens.TitleScreen"}},
                        }
                    }
                if action == "state.player":
                    raise AssertionError("state.player does not exist and must not be called")
                if action == "state.full":
                    return {
                        "result": {
                            "status": "SUCCEEDED",
                            "data": {"player": {"present": True, "dimension": "minecraft:overworld"}},
                        }
                    }
                return {"result": {"status": "SUCCEEDED", "data": {}}}

        with mock.patch.object(
            instance, "_probe_instance_bridge", return_value=(object(), _SemanticClient(), {"armed": True})
        ):
            res_skip = instance._ready_instance(
                fake_inst, prism_root=self.prism_root, menu_only=True, skip_observe=True
            )
        self.assertFalse(res_skip["observationCaptured"])
        self.assertNotIn("observationWarning", res_skip)
        self.assertTrue(res_skip["ready"]["playerPresent"])
        self.assertEqual(res_skip["ready"]["dimension"], "minecraft:overworld")
        self.assertIn("TitleScreen", res_skip["ready"]["screen"])
        self.assertNotIn("observe.capture", seen_actions)
        self.assertNotIn("state.player", seen_actions)

        # 2. observe.capture readback timeout + healthy bridge falls back instead of raising observe_failed
        class _TimeoutHealthyClient(_SemanticClient):
            def call_action(self, action: str, args: dict[str, object], **_kw: object):
                if action == "observe.capture":
                    return {
                        "result": {
                            "status": "FAILED",
                            "message": "Observation readback did not complete within 30 seconds",
                            "data": {},
                        }
                    }
                return super().call_action(action, args, **_kw)

        with (
            mock.patch.object(
                instance, "_probe_instance_bridge", return_value=(object(), _TimeoutHealthyClient(), {"armed": True})
            ),
            mock.patch.object(instance, "_sleep_lifecycle", return_value=None),
        ):
            res_fb = instance._ready_instance(fake_inst, prism_root=self.prism_root, menu_only=True)
        self.assertFalse(res_fb["observationCaptured"])
        self.assertIn("observationWarning", res_fb)
        self.assertIn("readback", res_fb["observationWarning"].lower())
        self.assertTrue(res_fb["ready"]["playerPresent"])

        # 3. observe.capture readback timeout + empty/invalid status still raises observe_failed
        class _TimeoutEmptyStatusClient(_TimeoutHealthyClient):
            def status(self) -> dict[str, object]:
                return {}

        with (
            mock.patch.object(
                instance, "_probe_instance_bridge", return_value=(object(), _TimeoutEmptyStatusClient(), {"armed": True})
            ),
            mock.patch.object(instance, "_sleep_lifecycle", return_value=None),
        ):
            with self.assertRaises(BridgeError) as ctx_empty:
                instance._ready_instance(fake_inst, prism_root=self.prism_root, menu_only=True)
        self.assertEqual(ctx_empty.exception.error_code, "observe_failed")

        # 4. observe.capture readback timeout + unhealthy bridge still raises observe_failed
        class _TimeoutUnhealthyClient(_TimeoutHealthyClient):
            def status(self) -> dict[str, object]:
                raise BridgeError("connection refused", code="bridge_unreachable")

        with (
            mock.patch.object(
                instance, "_probe_instance_bridge", return_value=(object(), _TimeoutUnhealthyClient(), {"armed": True})
            ),
            mock.patch.object(instance, "_sleep_lifecycle", return_value=None),
        ):
            with self.assertRaises(BridgeError) as ctx:
                instance._ready_instance(fake_inst, prism_root=self.prism_root, menu_only=True)
        self.assertEqual(ctx.exception.error_code, "observe_failed")

    def test_inspect_ready_state_handles_root_1182_state_full_shape(self) -> None:
        seen_actions: list[str] = []

        class _Root1182Client:
            def call_action(self, action: str, args: dict[str, object], **_kw: object):
                seen_actions.append(action)
                if action == "screen.inspect":
                    return {"result": {"status": "FAILED", "message": "not needed"}}
                if action == "state.full":
                    return {
                        "result": {
                            "status": "SUCCEEDED",
                            "data": {
                                "screen": "net.minecraft.client.gui.screens.PauseScreen",
                                "worldReady": True,
                                "player": {"dimension": "minecraft:overworld"},
                            },
                        }
                    }
                raise AssertionError(f"Unexpected action: {action}")

        obs = instance._inspect_ready_state(_Root1182Client())
        self.assertEqual(seen_actions, ["screen.inspect", "state.full"])
        self.assertTrue(obs["player"]["present"])
        self.assertEqual(obs["player"]["dimension"], "minecraft:overworld")
        self.assertEqual(obs["screen"]["className"], "net.minecraft.client.gui.screens.PauseScreen")

    def test_observe_and_arg_heuristics_are_narrow(self) -> None:
        self.assertTrue(
            instance._is_observe_readback_timeout("Observation readback did not complete within 600 ticks")
        )
        self.assertTrue(
            instance._is_observe_readback_timeout("Observation readback exceeded its 10 second deadline")
        )
        self.assertFalse(instance._is_observe_readback_timeout("timeout waiting for player"))
        self.assertFalse(instance._is_observe_readback_timeout("command failed within 5 ticks"))
        self.assertFalse(instance._is_observe_readback_timeout("deadline exceeded"))

        self.assertTrue(instance._is_unsupported_arg_text("Unknown argument timeoutTicks", "timeoutTicks"))
        self.assertTrue(
            instance._is_unsupported_arg_text("Action does not accept arguments: overlayWaitTicks", "overlayWaitTicks")
        )
        self.assertTrue(instance._is_unsupported_arg_text("Unexpected field 'timeoutTicks'", "timeoutTicks"))
        self.assertFalse(instance._is_unsupported_arg_text("Unexpected error in render thread", "timeoutTicks"))
        self.assertFalse(instance._is_unsupported_arg_text("Unknown argument otherArg", "timeoutTicks"))

    def test_ensure_shadow_workspace_for_write_verifies_resolved_match_and_recovery_hint(self) -> None:
        from cma_cli.config import ensure_shadow_workspace_for_write

        fake_repo = self._make_fake_repo("mismatch-repo")
        sroot = self.tmp_path / "mismatch-shadow"
        wrong_ws = sroot / "WrongWorkspaceName"
        with self.assertRaises(SafetyError) as ctx:
            ensure_shadow_workspace_for_write(wrong_ws, repo_root=fake_repo, shadow_root=sroot)
        self.assertEqual(ctx.exception.error_code, "shadow_collision")
        self.assertIn("does not match", str(ctx.exception))

        poisoned_ws = sroot / "CodexMinecraftAugment"
        (poisoned_ws / "logs" / "prism-runtime").mkdir(parents=True, exist_ok=True)
        with self.assertRaises(SafetyError) as ctx2:
            ensure_shadow_workspace_for_write(poisoned_ws, repo_root=None)
        self.assertEqual(ctx2.exception.error_code, "shadow_collision")
        self.assertIn("v0.3.33", str(ctx2.exception))

    def test_handle_join_reads_wait_world_from_dotted_and_underscored_keys(self) -> None:
        fake_repo = self._make_fake_repo("join-repo")
        fresh_shadow = self.tmp_path / "join-shadow"
        fake_inst = InstanceRecord(
            {
                "instanceId": "TestInst",
                "name": "Test Instance",
                "running": True,
                "pid": 123,
                "gameRoot": str(self.game_root),
                "instancePath": str(self.inst_dir),
                "processStartTimeUtc": "",
            }
        )
        for key in ("wait.world", "wait_world"):
            with self.subTest(key=key):
                fake_client = mock.MagicMock()
                fake_client.call_action.return_value = {
                    "result": {
                        "status": "FAILED",
                        "message": "disconnected",
                        "data": {key: {"disconnect": f"Server closed ({key})"}},
                    }
                }
                with (
                    mock.patch.object(instance, "resolve_instance", return_value=fake_inst),
                    mock.patch.object(
                        instance,
                        "_probe_instance_bridge",
                        return_value=(object(), fake_client, {"armed": True}),
                    ),
                ):
                    rc, out, err = self._run_main(
                        [
                            "instance",
                            "join",
                            "--ids",
                            "TestInst",
                            "--address",
                            "127.0.0.1:25565",
                            "--repo",
                            str(fake_repo),
                            "--prism",
                            str(self.prism_root),
                            "--shadow",
                            str(fresh_shadow),
                            "--json",
                        ]
                    )
                self.assertEqual(rc, 1, err or out)
                payload = json.loads(out if out.strip() else err)
                self.assertEqual(payload["error"]["code"], "join_failed")
                self.assertEqual(
                    payload["error"]["details"]["results"][0]["disconnect"],
                    f"Server closed ({key})",
                )

    def test_ready_instance_enter_world_passes_overlay_wait_and_falls_back(self) -> None:
        fake_inst = InstanceRecord(
            {
                "instanceId": "TestInst",
                "name": "Test Instance",
                "running": True,
                "pid": 123,
                "gameRoot": str(self.game_root),
                "instancePath": str(self.inst_dir),
                "processStartTimeUtc": "",
            }
        )
        enter_calls: list[tuple[dict[str, object], int, int]] = []

        class _EnterWorldClient:
            def call_action(
                self, action: str, args: dict[str, object], *, timeout_ticks: int = 0, wall_timeout: int = 0
            ):
                if action == "screen.enter_world":
                    enter_calls.append((dict(args), timeout_ticks, wall_timeout))
                    if "overlayWaitTicks" in args:
                        raise BridgeError("HTTP 400: Unknown argument overlayWaitTicks", status_code=400, code="http_400")
                return {"result": {"status": "SUCCEEDED", "message": "ok", "data": {}}}

            def latest_observation(self) -> dict[str, object]:
                return {
                    "observation": {
                        "player": {"present": len(enter_calls) >= 2, "dimension": "minecraft:overworld"},
                        "screen": {"className": ""},
                    }
                }

        with (
            mock.patch.object(
                instance, "_probe_instance_bridge", return_value=(object(), _EnterWorldClient(), {"armed": True})
            ),
            mock.patch.object(instance, "_sleep_lifecycle", return_value=None),
        ):
            res = instance._ready_instance(
                fake_inst, prism_root=self.prism_root, world_name="TestWorld", timeout_seconds=120
            )
        self.assertTrue(res["ready"]["playerPresent"])
        self.assertEqual(len(enter_calls), 2)
        self.assertEqual(enter_calls[0][0]["overlayWaitTicks"], 1200)
        self.assertEqual(enter_calls[0][1], 2400)
        self.assertEqual(enter_calls[0][2], 120)
        self.assertEqual(enter_calls[1][0], {"name": "TestWorld"})

    def test_ready_instance_both_semantic_reads_failing_raises_observe_failed(self) -> None:
        fake_inst = InstanceRecord(
            {
                "instanceId": "TestInst",
                "name": "Test Instance",
                "running": True,
                "pid": 123,
                "gameRoot": str(self.game_root),
                "instancePath": str(self.inst_dir),
                "processStartTimeUtc": "",
            }
        )

        class _TimeoutAndBrokenSemanticClient:
            def status(self) -> dict[str, object]:
                return {"armed": True, "enabled": True}

            def call_action(self, action: str, args: dict[str, object], **_kw: object):
                if action == "observe.capture":
                    return {
                        "result": {
                            "status": "FAILED",
                            "message": "Observation readback did not complete within 30 seconds",
                            "data": {},
                        }
                    }
                if action in ("screen.inspect", "state.full"):
                    raise BridgeError(f"{action} failed on bridge", code="action_failed")
                raise AssertionError(f"Unexpected action: {action}")

        # 1. Direct _inspect_ready_state raises observe_failed instead of returning empty dict
        with self.assertRaises(BridgeError) as ctx_direct:
            instance._inspect_ready_state(_TimeoutAndBrokenSemanticClient())
        self.assertEqual(ctx_direct.exception.error_code, "observe_failed")

        # 2. Healthy /v1/status + observe timeout + both semantic reads failing -> observe_failed (re-raised original timeout)
        with (
            mock.patch.object(
                instance,
                "_probe_instance_bridge",
                return_value=(object(), _TimeoutAndBrokenSemanticClient(), {"armed": True, "enabled": True}),
            ),
            mock.patch.object(instance, "_sleep_lifecycle", return_value=None),
        ):
            with self.assertRaises(BridgeError) as ctx_timeout:
                instance._ready_instance(fake_inst, prism_root=self.prism_root, menu_only=True)
        self.assertEqual(ctx_timeout.exception.error_code, "observe_failed")
        self.assertIn("readback", str(ctx_timeout.exception).lower())

        # 3. skip_observe=True + both semantic reads failing -> observe_failed
        with mock.patch.object(
            instance,
            "_probe_instance_bridge",
            return_value=(object(), _TimeoutAndBrokenSemanticClient(), {"armed": True, "enabled": True}),
        ):
            with self.assertRaises(BridgeError) as ctx_skip:
                instance._ready_instance(
                    fake_inst, prism_root=self.prism_root, menu_only=True, skip_observe=True
                )
        self.assertEqual(ctx_skip.exception.error_code, "observe_failed")

        # 4. Non-exception FAILED statuses on both semantic reads also raise observe_failed
        class _StatusFailedSemanticClient:
            def call_action(self, action: str, args: dict[str, object], **_kw: object):
                return {"result": {"status": "FAILED", "message": f"{action} unavailable", "data": {}}}

        with self.assertRaises(BridgeError) as ctx_status:
            instance._inspect_ready_state(_StatusFailedSemanticClient())
        self.assertEqual(ctx_status.exception.error_code, "observe_failed")

    def test_ready_instance_clamps_timeout_ticks_to_bridge_max(self) -> None:
        fake_inst = InstanceRecord(
            {
                "instanceId": "TestInst",
                "name": "Test Instance",
                "running": True,
                "pid": 123,
                "gameRoot": str(self.game_root),
                "instancePath": str(self.inst_dir),
                "processStartTimeUtc": "",
            }
        )
        recorded: list[tuple[str, dict[str, object], int]] = []
        entered = False

        class _ClampedBridgeClient:
            def call_action(
                self, action: str, args: dict[str, object], *, timeout_ticks: int = 0, wall_timeout: int = 0
            ):
                nonlocal entered
                recorded.append((action, dict(args), timeout_ticks))
                if action in ("screen.enter_world", "screen.create_world"):
                    entered = True
                return {"result": {"status": "SUCCEEDED", "message": "ok", "data": {}}}

            def latest_observation(self) -> dict[str, object]:
                return {
                    "observation": {
                        "player": {"present": entered, "dimension": "minecraft:overworld"},
                        "screen": {"className": ""},
                    }
                }

        bridge_status = {"armed": True, "maxTimeoutTicks": 1200}

        # Enter world with default timeout_seconds=300 (would be 6000 ticks unclamped)
        with (
            mock.patch.object(
                instance, "_probe_instance_bridge", return_value=(object(), _ClampedBridgeClient(), bridge_status)
            ),
            mock.patch.object(instance, "_sleep_lifecycle", return_value=None),
        ):
            res_enter = instance._ready_instance(
                fake_inst, prism_root=self.prism_root, world_name="ClampedWorld", timeout_seconds=300
            )
        self.assertTrue(res_enter["ready"]["playerPresent"])
        enter_ticks = [t for act, _, t in recorded if act == "screen.enter_world"]
        wait_ticks = [t for act, _, t in recorded if act == "wait.world"]
        self.assertEqual(enter_ticks, [1200])
        self.assertEqual(wait_ticks, [1200])
        for act, args, _ in recorded:
            if act == "wait.world":
                self.assertLessEqual(int(args["timeoutTicks"]), 1200)

        # Create world with default timeout_seconds=300
        recorded.clear()
        entered = False
        with (
            mock.patch.object(
                instance, "_probe_instance_bridge", return_value=(object(), _ClampedBridgeClient(), bridge_status)
            ),
            mock.patch.object(instance, "_sleep_lifecycle", return_value=None),
        ):
            res_create = instance._ready_instance(
                fake_inst, prism_root=self.prism_root, create_world_name="NewClampedWorld", timeout_seconds=300
            )
        self.assertTrue(res_create["ready"]["playerPresent"])
        create_ticks = [t for act, _, t in recorded if act == "screen.create_world"]
        create_wait_ticks = [t for act, _, t in recorded if act == "wait.world"]
        self.assertEqual(create_ticks, [1200])
        self.assertEqual(create_wait_ticks, [1200])
        self.assertEqual(res_enter.get("timeoutClampedTo"), 1200)
        self.assertEqual(res_create.get("timeoutClampedTo"), 1200)

        # Verify observe.capture, screen.inspect, state.full, and overlayWaitTicks are all clamped when maxTimeoutTicks=150
        tight_recorded: list[tuple[str, dict[str, object], int]] = []
        tight_entered = False

        class _TightClampedClient:
            def status(self) -> dict[str, object]:
                return {"armed": True, "enabled": True}

            def call_action(
                self, action: str, args: dict[str, object], *, timeout_ticks: int = 0, wall_timeout: int = 0
            ):
                nonlocal tight_entered
                tight_recorded.append((action, dict(args), timeout_ticks))
                if action == "observe.capture":
                    return {
                        "result": {
                            "status": "FAILED",
                            "message": "Observation readback did not complete within 150 ticks",
                            "data": {},
                        }
                    }
                if action == "screen.inspect":
                    return {
                        "result": {
                            "status": "SUCCEEDED",
                            "data": {"screen": {"className": "net.minecraft.client.gui.screens.TitleScreen"}},
                        }
                    }
                if action == "state.full":
                    return {
                        "result": {
                            "status": "SUCCEEDED",
                            "data": {"player": {"present": tight_entered, "dimension": "minecraft:overworld"}},
                        }
                    }
                if action == "screen.enter_world":
                    tight_entered = True
                return {"result": {"status": "SUCCEEDED", "message": "ok", "data": {}}}

        tight_status = {"armed": True, "maxTimeoutTicks": 150}
        with (
            mock.patch.object(
                instance, "_probe_instance_bridge", return_value=(object(), _TightClampedClient(), tight_status)
            ),
            mock.patch.object(instance, "_sleep_lifecycle", return_value=None),
        ):
            res_tight = instance._ready_instance(
                fake_inst, prism_root=self.prism_root, world_name="TightWorld", timeout_seconds=300
            )
        self.assertEqual(res_tight.get("timeoutClampedTo"), 150)
        for act, args, t_ticks in tight_recorded:
            self.assertLessEqual(t_ticks, 150, f"{act} timeout_ticks={t_ticks} exceeded maxTimeoutTicks=150")
            if "overlayWaitTicks" in args:
                self.assertLessEqual(int(args["overlayWaitTicks"]), 150)
            if act == "wait.world":
                self.assertLessEqual(int(args["timeoutTicks"]), 150)

    def test_inspect_ready_state_require_player_state_and_wrapping_details(self) -> None:
        fake_inst = InstanceRecord(
            {
                "instanceId": "TestInst",
                "name": "Test Instance",
                "running": True,
                "pid": 123,
                "gameRoot": str(self.game_root),
                "instancePath": str(self.inst_dir),
                "processStartTimeUtc": "",
            }
        )

        class _ScreenOkStateFailClient:
            def status(self) -> dict[str, object]:
                return {"armed": True, "enabled": True}

            def call_action(self, action: str, args: dict[str, object], **_kw: object):
                if action == "screen.inspect":
                    return {
                        "result": {
                            "status": "SUCCEEDED",
                            "data": {"screen": {"className": "net.minecraft.client.gui.screens.TitleScreen"}},
                        }
                    }
                if action == "state.full":
                    raise BridgeError("state.full unavailable", code="action_failed")
                raise AssertionError(f"Unexpected action: {action}")

        # (a) screen.inspect OK + state.full failing in non-menu_only raises observe_failed
        with mock.patch.object(
            instance,
            "_probe_instance_bridge",
            return_value=(object(), _ScreenOkStateFailClient(), {"armed": True}),
        ):
            with self.assertRaises(BridgeError) as ctx_non_menu:
                instance._ready_instance(
                    fake_inst, prism_root=self.prism_root, menu_only=False, skip_observe=True
                )
        self.assertEqual(ctx_non_menu.exception.error_code, "observe_failed")
        self.assertIn("state.full", ctx_non_menu.exception.details.get("errors", {}))

        # (b) screen.inspect OK + state.full failing in menu_only succeeds
        with mock.patch.object(
            instance,
            "_probe_instance_bridge",
            return_value=(object(), _ScreenOkStateFailClient(), {"armed": True}),
        ):
            res_menu = instance._ready_instance(
                fake_inst, prism_root=self.prism_root, menu_only=True, skip_observe=True
            )
        self.assertFalse(res_menu["observationCaptured"])
        self.assertIn("TitleScreen", res_menu["ready"]["screen"])

        # (c) wrapping branch in _try_observe_ready preserves inspectError in details
        class _NonObserveFailedTimeoutClient:
            def status(self) -> dict[str, object]:
                return {"armed": True, "enabled": True}

            def call_action(self, action: str, args: dict[str, object], **_kw: object):
                if action == "observe.capture":
                    raise BridgeError(
                        "Observation readback did not complete within 30 seconds",
                        status_code=504,
                        code="http_504",
                    )
                if action in ("screen.inspect", "state.full"):
                    raise BridgeError(f"{action} boom", code="action_failed")
                raise AssertionError(f"Unexpected action: {action}")

        with mock.patch.object(instance, "_sleep_lifecycle", return_value=None):
            with self.assertRaises(BridgeError) as ctx_wrap:
                instance._try_observe_ready(
                    _NonObserveFailedTimeoutClient(), "cma-cli-ready-check", require_player_state=True
                )
        self.assertEqual(ctx_wrap.exception.error_code, "observe_failed")
        self.assertIn("inspectError", ctx_wrap.exception.details)
        self.assertIn("observeError", ctx_wrap.exception.details)
        self.assertIn("readback", ctx_wrap.exception.details["observeError"].lower())


if __name__ == "__main__":
    unittest.main()
