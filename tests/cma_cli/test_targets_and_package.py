"""Unit tests for cma_cli.targets and cma_cli.package_ops (isolated, stdlib-only)."""

from __future__ import annotations

import contextlib
import errno
import gc
import hashlib
import io
import json
import os
import shlex
import shutil
import stat
import subprocess
import sys
import tempfile
import unittest
import urllib.error
import warnings
import zipfile
from pathlib import Path
from unittest import mock

REPO_ROOT = Path(__file__).resolve().parents[2]
if str(REPO_ROOT) not in sys.path:
    sys.path.insert(0, str(REPO_ROOT))

from cma_cli import cli, package_ops, targets  # noqa: E402
from cma_cli.contract import CmaError, EXIT_FAIL, EXIT_OK, EXIT_USAGE, SafetyError  # noqa: E402
from cma_cli.package_ops import (  # noqa: E402
    compute_tree_fingerprint,
    get_package_status,
    install_skill,
    run_doctor,
    run_self_install,
    verify_package,
)
from cma_cli.targets import discover_targets, select_jdk_for_target, verify_jar  # noqa: E402
from cma_cli.redact import REDACTED  # noqa: E402


def _sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest().lower()


def _make_root_forge_jar(
    jar_path: Path,
    *,
    mc_range: str = "[1.18.2,1.19)",
    include_jarjar: bool = True,
    include_mixin_config: bool = True,
    include_mixin_refmap: bool = True,
) -> Path:
    jar_path.parent.mkdir(parents=True, exist_ok=True)
    mods_toml = (
        'modLoader="javafml"\n'
        'loaderVersion="[40,)"\n'
        'license="MIT"\n'
        "\n"
        "[[mods]]\n"
        'modId="cma"\n'
        'version="0.18.3-dev"\n'
        'displayName="Codex Minecraft Augment"\n'
        "\n"
        "[[dependencies.cma]]\n"
        'modId="forge"\n'
        "mandatory=true\n"
        'versionRange="[40,)"\n'
        "\n"
        "[[dependencies.cma]]\n"
        'modId="minecraft"\n'
        "mandatory=true\n"
        f'versionRange="{mc_range}"\n'
    )
    with zipfile.ZipFile(jar_path, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        zf.writestr("META-INF/mods.toml", mods_toml)
        if include_jarjar:
            zf.writestr("META-INF/jarjar/metadata.json", '{"jars":[]}\n')
            zf.writestr("META-INF/jarjar/baritone-api-forge-1.8.3.jar", b"PK\x05\x06" + b"\x00" * 18)
        if include_mixin_config:
            zf.writestr("cma.mixins.json", '{"required":true,"refmap":"cma.refmap.json"}\n')
        if include_mixin_refmap:
            zf.writestr("cma.refmap.json", '{"mappings":{}}\n')
    return jar_path


def _create_temp_package_repo(
    base_dir: Path,
    *,
    remote_url: str = "https://github.com/HoYin1600p/CodexMinecraftAugment.git",
    feed_entries: list[dict[str, object]] | None = None,
) -> Path:
    repo = base_dir / "temp-cma-repo"
    (repo / "cma_cli").mkdir(parents=True, exist_ok=True)
    (repo / "cma_cli" / "cli.py").write_text("# marker\n", encoding="utf-8")

    # Synthetic JAR
    jar_rel = "libs/CodexMinecraftAugment-0.18.3-dev.jar"
    jar_path = _make_root_forge_jar(repo / jar_rel)
    jar_sha = _sha256_bytes(jar_path.read_bytes())

    # Codex skill + Claude skill
    codex_dir = repo / ".agents" / "skills" / "cma-work"
    codex_dir.mkdir(parents=True, exist_ok=True)
    (codex_dir / "SKILL.md").write_text("---\nname: cma-work\nskill-version: 1.0.0\n---\n# Codex\n", encoding="utf-8")
    codex_sha = compute_tree_fingerprint(codex_dir)

    claude_dir = repo / ".claude" / "skills" / "cma-work"
    claude_dir.mkdir(parents=True, exist_ok=True)
    (claude_dir / "SKILL.md").write_text("---\nname: cma-work\nskill-version: 1.0.0-claude\n---\n# Claude\n", encoding="utf-8")
    claude_sha = compute_tree_fingerprint(claude_dir)

    entries = feed_entries if feed_entries is not None else [
        {"sequence": 1, "packageVersion": "0.18.3-dev+skill.1", "summary": "Initial entry", "actions": []},
        {"sequence": 2, "packageVersion": "0.18.3-dev+skill.2", "summary": "Second entry", "actions": []},
    ]
    updates_dir = repo / "updates"
    updates_dir.mkdir(parents=True, exist_ok=True)
    feed_text = "\n".join(json.dumps(e) for e in entries) + "\n"
    (updates_dir / "feed.jsonl").write_text(feed_text, encoding="utf-8")

    manifest_seq = max((int(e["sequence"]) for e in entries if isinstance(e.get("sequence"), int)), default=1)
    manifest = {
        "schemaVersion": 1,
        "sequence": manifest_seq,
        "packageVersion": f"0.18.3-dev+skill.{manifest_seq}",
        "officialRemotes": [
            "https://github.com/HoYin1600p/CodexMinecraftAugment.git",
            "git@github.com:HoYin1600p/CodexMinecraftAugment.git",
        ],
        "defaultBranch": "main",
        "feedPath": "updates/feed.jsonl",
        "mod": {
            "version": "0.18.3-dev",
            "jarPath": jar_rel,
            "sha256": jar_sha,
            "editions": [
                {
                    "minecraftVersion": "1.18.2",
                    "loader": "forge",
                    "modVersion": "0.18.3-dev",
                    "jarPath": jar_rel,
                    "sha256": jar_sha,
                    "requires": [],
                }
            ],
        },
        "skill": {
            "name": "cma-work",
            "version": "1.0.0",
            "path": ".agents/skills/cma-work",
            "sha256": codex_sha,
        },
        "claudeSkill": {
            "name": "cma-work",
            "version": "1.0.0-claude",
            "path": ".claude/skills/cma-work",
            "sha256": claude_sha,
        },
    }
    (updates_dir / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")

    subprocess.run(["git", "init", "-q", str(repo)], check=True, timeout=10)
    subprocess.run(["git", "-C", str(repo), "remote", "add", "origin", remote_url], check=True, timeout=10)
    return repo


SYNTHETIC_JDKS = [
    {"major": 17, "version": "17.0.12", "home": "/jdks/jdk-17", "javaExe": "/jdks/jdk-17/bin/java", "source": "test"},
    {"major": 21, "version": "21.0.5", "home": "/jdks/jdk-21", "javaExe": "/jdks/jdk-21/bin/java", "source": "test"},
    {"major": 25, "version": "25.0.1", "home": "/jdks/jdk-25", "javaExe": "/jdks/jdk-25/bin/java", "source": "test"},
]


class TargetsAndJdkSelectionTests(unittest.TestCase):
    def test_discover_targets_returns_all_20_targets_across_root_and_6_editions(self) -> None:
        with mock.patch.object(targets, "find_jdks", return_value=SYNTHETIC_JDKS):
            rows = discover_targets(REPO_ROOT)

        self.assertEqual(len(rows), 20)
        editions = {row["edition"] for row in rows}
        self.assertEqual(
            editions,
            {
                "root",
                "minecraft-1.18.2",
                "minecraft-1.20.1",
                "minecraft-1.21.1",
                "minecraft-1.21.8",
                "minecraft-1.21.9",
                "minecraft-26.1",
            },
        )
        root_rows = [r for r in rows if r["isRoot"]]
        self.assertEqual(len(root_rows), 1)
        self.assertEqual(root_rows[0]["minecraftVersion"], "1.18.2")
        self.assertEqual(root_rows[0]["loader"], "forge")

    def test_select_jdk_for_target_enforces_exact_gradle_jvm_rules(self) -> None:
        jdks_all = list(SYNTHETIC_JDKS)
        jdks_no_21 = [j for j in SYNTHETIC_JDKS if j["major"] != 21]

        # Root Forge -> exact JDK 17
        root_sel = select_jdk_for_target({"isRoot": True, "javaVersion": 17, "minecraftVersion": "1.18.2"}, jdks_all)
        self.assertTrue(root_sel["ready"])
        self.assertEqual(root_sel["gradleJvmMajor"], 17)
        self.assertEqual(root_sel["toolchainJdk"], "/jdks/jdk-17")

        # Gradle 8.x editions -> exact JDK 21, NEVER JDK 25
        gradle8_cases = [
            ("1.20.1", 17),
            ("1.21.1", 21),
            ("1.21.8", 21),
            ("1.21.9", 21),
        ]
        for mc_ver, java_ver in gradle8_cases:
            with self.subTest(mc_version=mc_ver, with_jdk21=True):
                sel = select_jdk_for_target(
                    {"isRoot": False, "javaVersion": java_ver, "minecraftVersion": mc_ver},
                    jdks_all,
                )
                self.assertTrue(sel["ready"])
                self.assertEqual(sel["requiredGradleJvmMajor"], 21)
                self.assertEqual(sel["gradleJvmMajor"], 21)
                self.assertEqual(sel["gradleJvm"], "/jdks/jdk-21")

            with self.subTest(mc_version=mc_ver, with_jdk21=False):
                sel_missing = select_jdk_for_target(
                    {"isRoot": False, "javaVersion": java_ver, "minecraftVersion": mc_ver},
                    jdks_no_21,
                )
                self.assertFalse(sel_missing["ready"])
                self.assertIsNone(sel_missing["gradleJvm"])
                self.assertNotEqual(sel_missing["gradleJvmMajor"], 25)

        # 26.1 edition -> exact JDK 25
        for mc_ver in ("26.1.2", "26.2", "26.3"):
            with self.subTest(mc_version=mc_ver):
                sel_26 = select_jdk_for_target(
                    {"isRoot": False, "javaVersion": 25, "minecraftVersion": mc_ver},
                    jdks_all,
                )
                self.assertTrue(sel_26["ready"])
                self.assertEqual(sel_26["gradleJvmMajor"], 25)
                self.assertEqual(sel_26["toolchainJdk"], "/jdks/jdk-25")

    def test_targets_build_dry_run_json_for_nested_forge_editions(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            shadow_root = Path(tmp) / "shadow"
            with (
                mock.patch.object(targets, "find_jdks", return_value=SYNTHETIC_JDKS),
                mock.patch.object(targets, "_run_gradle_plan") as mock_run_gradle,
            ):
                for mc_ver in ("1.20.1", "1.21.1"):
                    with self.subTest(mc=mc_ver):
                        out_buf = io.StringIO()
                        err_buf = io.StringIO()
                        with contextlib.redirect_stdout(out_buf), contextlib.redirect_stderr(err_buf):
                            rc = cli.main(
                                [
                                    "targets",
                                    "build",
                                    "--mc",
                                    mc_ver,
                                    "--loader",
                                    "forge",
                                    "--dry-run",
                                    "--json",
                                    "--repo",
                                    str(REPO_ROOT),
                                    "--shadow",
                                    str(shadow_root),
                                ]
                            )
                        self.assertEqual(rc, EXIT_OK, msg=err_buf.getvalue())
                        self.assertEqual(err_buf.getvalue(), "")
                        payload = json.loads(out_buf.getvalue())
                        self.assertTrue(payload["ok"])
                        self.assertEqual(payload["command"], "targets build")
                        self.assertTrue(payload["data"]["dryRun"])
                        plans = payload["data"]["plans"]
                        self.assertEqual(len(plans), 1)
                        args_list = plans[0]["arguments"]
                        self.assertEqual(args_list[:2], ["clean", "buildForge"])
                        self.assertIn("--max-workers=8", args_list)
                mock_run_gradle.assert_not_called()

    def test_verify_jar_rejects_slim_enforces_mixins_and_checks_maven_range(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)

            # Rejects *-slim.jar
            slim_jar = _make_root_forge_jar(tmp_path / "CodexMinecraftAugment-0.18.3-slim.jar")
            with self.assertRaises(SafetyError) as ctx:
                verify_jar(slim_jar)
            self.assertEqual(ctx.exception.error_code, "slim_jar_rejected")

            # Missing cma.mixins.json on root Forge JAR
            no_mixin_cfg = _make_root_forge_jar(
                tmp_path / "CodexMinecraftAugment-forge-1.18.2-0.18.3.jar",
                include_mixin_config=False,
            )
            with self.assertRaises(CmaError) as ctx:
                verify_jar(no_mixin_cfg, expected_mc="1.18.2", expected_loader="forge")
            self.assertEqual(ctx.exception.error_code, "missing_mixin_packaging")

            # Missing cma.refmap.json on root Forge JAR
            no_refmap = _make_root_forge_jar(
                tmp_path / "CodexMinecraftAugment-forge-1.18.2-0.18.3-noref.jar",
                include_mixin_refmap=False,
            )
            with self.assertRaises(CmaError) as ctx:
                verify_jar(no_refmap, expected_mc="1.18.2", expected_loader="forge")
            self.assertEqual(ctx.exception.error_code, "missing_mixin_packaging")

            # Valid root Forge JAR accepts 1.18.2 and rejects 1.19 for [1.18.2,1.19)
            good_jar = _make_root_forge_jar(
                tmp_path / "CodexMinecraftAugment-forge-1.18.2-0.18.3-good.jar",
                mc_range="[1.18.2,1.19)",
            )
            res = verify_jar(good_jar, expected_mc="1.18.2", expected_loader="forge")
            self.assertTrue(res["valid"])
            self.assertTrue(res["isRootForge"])
            self.assertTrue(res["hasMixinConfig"])
            self.assertTrue(res["hasMixinRefmap"])

            with self.assertRaises(CmaError) as ctx:
                verify_jar(good_jar, expected_mc="1.19", expected_loader="forge")
            self.assertEqual(ctx.exception.error_code, "minecraft_version_mismatch")


class PackageVerificationAndOpsTests(unittest.TestCase):
    def test_compute_tree_fingerprint_matches_manifest_exactly(self) -> None:
        manifest = json.loads((REPO_ROOT / "updates" / "manifest.json").read_text(encoding="utf-8"))
        codex_dir = REPO_ROOT / manifest["skill"]["path"]
        claude_dir = REPO_ROOT / manifest["claudeSkill"]["path"]

        self.assertEqual(compute_tree_fingerprint(codex_dir), manifest["skill"]["sha256"].lower())
        self.assertEqual(compute_tree_fingerprint(claude_dir), manifest["claudeSkill"]["sha256"].lower())

    def test_verify_package_passes_on_repo_and_rejects_out_of_order_feed(self) -> None:
        repo_res = verify_package(REPO_ROOT, allow_non_official_remote=True)
        self.assertTrue(repo_res["valid"])
        self.assertTrue(repo_res["privatePathsSafe"])
        self.assertIsInstance(repo_res["officialRemote"], bool)

        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            # Valid temp package passes strictly without override
            valid_repo = _create_temp_package_repo(tmp_path / "good")
            good_res = verify_package(valid_repo)
            self.assertTrue(good_res["valid"])
            self.assertTrue(good_res["privatePathsSafe"])
            self.assertTrue(good_res["officialRemote"])

            # Synthetic contributor fork refuses by default, passes with explicit override
            fork_repo = _create_temp_package_repo(
                tmp_path / "fork",
                remote_url="https://example.com/fork/CodexMinecraftAugment.git",
            )
            with self.assertRaises(CmaError) as fork_ctx:
                verify_package(fork_repo)
            self.assertEqual(fork_ctx.exception.error_code, "untrusted_remote")
            fork_res = verify_package(fork_repo, allow_non_official_remote=True)
            self.assertTrue(fork_res["valid"])
            self.assertFalse(fork_res["officialRemote"])

            # Out-of-order feed.jsonl (sequence 2 before sequence 1) is rejected
            bad_repo = _create_temp_package_repo(
                tmp_path / "bad-order",
                feed_entries=[
                    {"sequence": 2, "packageVersion": "0.18.3-dev+skill.2", "summary": "Out of order", "actions": []},
                    {"sequence": 1, "packageVersion": "0.18.3-dev+skill.1", "summary": "Earlier", "actions": []},
                ],
            )
            with self.assertRaises(CmaError) as ctx:
                verify_package(bad_repo)
            self.assertEqual(ctx.exception.error_code, "feed_invalid")

    def test_run_self_install_writes_escaped_cmd_and_lf_posix_shims_isolated(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            fake_home = tmp_path / "home"
            fake_site = tmp_path / "user-site"
            fake_venv_site = tmp_path / "venv-site"
            fake_cfg = tmp_path / "cma-config" / "config.json"
            fake_prism = tmp_path / "PrismLauncher"
            fake_shadow = tmp_path / "shadow"
            fake_home.mkdir(parents=True, exist_ok=True)
            fake_prism.mkdir(parents=True, exist_ok=True)
            fake_shadow.mkdir(parents=True, exist_ok=True)

            # Synthetic python.exe path with both '%' and spaces to verify escaping and quoting.
            fake_py = str(tmp_path / "py%100 dir" / "python.exe")

            with (
                mock.patch.dict(os.environ, {"CMA_CLI_CONFIG": str(fake_cfg)}, clear=False),
                mock.patch.object(package_ops, "is_windows", return_value=True),
                mock.patch.object(package_ops, "_ensure_windows_user_path", return_value={"updated": False, "skipped": True}) as mock_win_path,
                mock.patch.object(package_ops.site, "getusersitepackages", return_value=str(fake_site)),
                mock.patch.object(package_ops.sysconfig, "get_path", return_value=str(fake_venv_site)),
                mock.patch.object(package_ops.sys, "executable", fake_py),
                mock.patch.object(Path, "home", return_value=fake_home),
            ):
                res = run_self_install(
                    repo=REPO_ROOT,
                    prism=fake_prism,
                    shadow=fake_shadow,
                    skip_pip=True,
                )

            bin_dir = fake_home / ".local" / "bin"
            cmd_shim = bin_dir / "cma.cmd"
            posix_shim = bin_dir / "cma"
            pth_file = fake_site / "cma_cli.pth"

            self.assertEqual(Path(res["binDir"]), bin_dir)
            self.assertTrue(fake_cfg.is_file())
            self.assertTrue(pth_file.is_file())
            self.assertEqual(pth_file.read_text(encoding="utf-8").strip(), str(REPO_ROOT))
            self.assertTrue(cmd_shim.is_file())
            self.assertTrue(posix_shim.is_file())
            mock_win_path.assert_called_once_with(bin_dir)

            # cma.cmd pins python.exe + isolated _shim_entry.py and escapes '%' -> '%%'
            cmd_text = cmd_shim.read_text(encoding="utf-8")
            expected_cmd_py = os.path.abspath(fake_py).replace("%", "%%")
            expected_cmd_entry = os.path.abspath(str(REPO_ROOT / "cma_cli" / "_shim_entry.py")).replace("%", "%%")
            self.assertIn(f'"{expected_cmd_py}" -B "{expected_cmd_entry}" %*', cmd_text)
            self.assertIn("py%%100 dir", cmd_text)
            self.assertNotIn("-m cma_cli", cmd_text)

            # POSIX cma shim uses strict LF line endings, shlex.quote, and isolated _shim_entry.py
            posix_bytes = posix_shim.read_bytes()
            self.assertNotIn(b"\r\n", posix_bytes)
            posix_text = posix_bytes.decode("utf-8")
            expected_posix_py = os.path.abspath(fake_py).replace("\\", "/")
            expected_posix_entry = os.path.abspath(str(REPO_ROOT / "cma_cli" / "_shim_entry.py")).replace("\\", "/")
            self.assertTrue(posix_text.startswith("#!/usr/bin/env sh\n"))
            self.assertIn(
                f'exec {shlex.quote(expected_posix_py)} -B {shlex.quote(expected_posix_entry)} "$@"\n',
                posix_text,
            )

            # Running _shim_entry.py from a directory containing a poisoned json.py must NOT import CWD's json.py
            poison_dir = tmp_path / "poison_cwd"
            poison_dir.mkdir(parents=True, exist_ok=True)
            (poison_dir / "json.py").write_text('raise RuntimeError("CWD shadowed stdlib json!")\n', encoding="utf-8")
            proc = subprocess.run(
                [sys.executable, "-B", str(REPO_ROOT / "cma_cli" / "_shim_entry.py"), "guide", "list", "--json"],
                cwd=str(poison_dir),
                capture_output=True,
                text=True,
                timeout=10,
                check=False,
            )
            self.assertEqual(proc.returncode, 0, msg=proc.stderr)
            self.assertTrue(json.loads(proc.stdout)["ok"])

    def test_doctor_json_returns_exit_1_when_unhealthy(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            broken_repo = tmp_path / "not-a-repo"
            broken_repo.mkdir(parents=True, exist_ok=True)
            fake_prism = tmp_path / "prism"
            fake_shadow = tmp_path / "shadow"
            fake_cfg = tmp_path / "config.json"

            out_buf = io.StringIO()
            err_buf = io.StringIO()
            with (
                mock.patch.dict(os.environ, {"CMA_CLI_CONFIG": str(fake_cfg)}, clear=False),
                mock.patch.object(package_ops, "find_jdks", return_value=[]),
                mock.patch.object(package_ops, "_discover_running_bridges", return_value=[]),
                contextlib.redirect_stdout(out_buf),
                contextlib.redirect_stderr(err_buf),
            ):
                rc = cli.main(
                    [
                        "doctor",
                        "--repo",
                        str(broken_repo),
                        "--prism",
                        str(fake_prism),
                        "--shadow",
                        str(fake_shadow),
                        "--json",
                    ]
                )

            self.assertEqual(rc, EXIT_FAIL)
            payload = json.loads(out_buf.getvalue())
            self.assertTrue(payload["ok"])
            self.assertEqual(payload["command"], "doctor")
            self.assertFalse(payload["data"]["healthy"])
            self.assertTrue(len(payload["data"]["errors"]) >= 1)

    def test_update_apply_refuses_non_official_remote_without_override(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            fork_repo = _create_temp_package_repo(
                tmp_path,
                remote_url="https://example.com/unofficial/CodexMinecraftAugment.git",
            )
            fake_shadow = tmp_path / "shadow"
            fake_prism = tmp_path / "prism"
            fake_skills = tmp_path / "skills-codex"
            fake_claude_skills = tmp_path / "skills-claude"
            fake_local = tmp_path / "localappdata"
            fake_cfg = tmp_path / "cli-config.json"

            env_updates = {
                "CMA_CLI_CONFIG": str(fake_cfg),
                "CMA_USER_SKILLS_ROOT": str(fake_skills),
                "CMA_CLAUDE_SKILLS_ROOT": str(fake_claude_skills),
                "LOCALAPPDATA": str(fake_local),
                "XDG_STATE_HOME": str(fake_local),
            }

            with (
                mock.patch.dict(os.environ, env_updates, clear=False),
                mock.patch.object(package_ops, "_discover_running_bridges", return_value=[]),
            ):
                # Without --allow-non-official-remote -> refused
                out_refused = io.StringIO()
                err_refused = io.StringIO()
                with contextlib.redirect_stdout(out_refused), contextlib.redirect_stderr(err_refused):
                    rc_refused = cli.main(
                        [
                            "update",
                            "apply",
                            "--no-fetch",
                            "--dry-run",
                            "--repo",
                            str(fork_repo),
                            "--prism",
                            str(fake_prism),
                            "--shadow",
                            str(fake_shadow),
                            "--json",
                        ]
                    )
                self.assertEqual(rc_refused, EXIT_FAIL)
                refused_payload = json.loads(out_refused.getvalue())
                self.assertFalse(refused_payload["ok"])
                self.assertEqual(refused_payload["error"]["code"], "untrusted_remote")

                # With --allow-non-official-remote -> succeeds in dry-run
                out_ok = io.StringIO()
                err_ok = io.StringIO()
                with contextlib.redirect_stdout(out_ok), contextlib.redirect_stderr(err_ok):
                    rc_ok = cli.main(
                        [
                            "update",
                            "apply",
                            "--no-fetch",
                            "--dry-run",
                            "--allow-non-official-remote",
                            "--repo",
                            str(fork_repo),
                            "--prism",
                            str(fake_prism),
                            "--shadow",
                            str(fake_shadow),
                            "--json",
                        ]
                    )
                self.assertEqual(rc_ok, EXIT_OK, msg=err_ok.getvalue())
                ok_payload = json.loads(out_ok.getvalue())
                self.assertTrue(ok_payload["ok"])
                self.assertTrue(ok_payload["data"]["dryRun"])

    def test_redact_recursive_config_file_skips_locked_and_respects_max_bytes(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            secret = "super-secret-api-token-987654321"
            cfg_file = tmp_path / "secrets.json"
            cfg_file.write_text(json.dumps({"service": {"apiKey": secret}}) + "\n", encoding="utf-8")

            logs_dir = tmp_path / "logs"
            nested_dir = logs_dir / "nested"
            nested_dir.mkdir(parents=True, exist_ok=True)

            log_a = logs_dir / "a.log"
            log_b = nested_dir / "b.log"
            locked_log = logs_dir / "locked.log"
            huge_log = logs_dir / "huge.log"

            log_a.write_text(f"top-level key={secret}\n", encoding="utf-8")
            log_b.write_text(f"nested key={secret}\n", encoding="utf-8")
            locked_log.write_text(f"locked key={secret}\n", encoding="utf-8")
            huge_original = f"oversized key={secret} " + ("x" * 300) + "\n"
            huge_log.write_text(huge_original, encoding="utf-8")

            orig_read_text = Path.read_text

            def _selective_read_text(self_path: Path, *args: object, **kwargs: object) -> str:
                if self_path.name == "locked.log":
                    raise PermissionError("simulated locked file")
                return orig_read_text(self_path, *args, **kwargs)  # type: ignore[arg-type]

            out_buf = io.StringIO()
            err_buf = io.StringIO()
            with (
                mock.patch.object(Path, "read_text", _selective_read_text),
                contextlib.redirect_stdout(out_buf),
                contextlib.redirect_stderr(err_buf),
            ):
                rc = cli.main(
                    [
                        "redact",
                        str(logs_dir),
                        "--in-place",
                        "--config-file",
                        str(cfg_file),
                        "--max-bytes",
                        "128",
                        "--json",
                    ]
                )

            self.assertEqual(rc, EXIT_OK, msg=err_buf.getvalue())
            payload = json.loads(out_buf.getvalue())
            self.assertTrue(payload["ok"])
            self.assertEqual(payload["command"], "redact")
            data = payload["data"]
            self.assertEqual(data["scannedCount"], 2)
            self.assertEqual(data["changedCount"], 2)
            self.assertEqual(data["skippedLockedCount"], 1)
            self.assertEqual(data["skippedSizeCount"], 1)
            self.assertTrue(any(p.endswith("locked.log") for p in data["skippedLocked"]))

            # Redacted files updated cleanly; oversized file left untouched
            a_after = log_a.read_text(encoding="utf-8")
            b_after = log_b.read_text(encoding="utf-8")
            self.assertNotIn(secret, a_after)
            self.assertIn(REDACTED, a_after)
            self.assertNotIn(secret, b_after)
            self.assertIn(REDACTED, b_after)
            self.assertEqual(huge_log.read_text(encoding="utf-8"), huge_original)

    def test_strict_process_enumeration_failure_blocks_package_install_update_and_auth_config(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            prism_root = tmp_path / "prism"
            inst_dir = prism_root / "instances" / "strict-pack"
            mods_dir = inst_dir / ".minecraft" / "mods"
            mods_dir.mkdir(parents=True, exist_ok=True)
            (prism_root / "prismlauncher.cfg").write_text("[General]\nInstanceDir=instances\n", encoding="utf-8")
            (inst_dir / "instance.cfg").write_text("[General]\nname=Strict Pack\n", encoding="utf-8")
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
            toml_path = inst_dir / ".minecraft" / "config" / "cma" / "cma-client.toml"
            fake_shadow = tmp_path / "shadow"
            fake_cfg = tmp_path / "cli-config.json"
            fake_local = tmp_path / "localappdata"
            fake_skills = tmp_path / "skills-codex"
            fake_claude = tmp_path / "skills-claude"
            env_updates = {
                "CMA_CLI_CONFIG": str(fake_cfg),
                "CMA_USER_SKILLS_ROOT": str(fake_skills),
                "CMA_CLAUDE_SKILLS_ROOT": str(fake_claude),
                "LOCALAPPDATA": str(fake_local),
                "XDG_STATE_HOME": str(fake_local),
            }

            def _fail_on_strict(*, strict: bool = False):
                if strict:
                    raise SafetyError("Simulated process enumeration failure", code="process_enumeration_failed")
                return []

            from cma_cli import instance as instance_mod

            with (
                mock.patch.dict(os.environ, env_updates, clear=False),
                mock.patch.object(instance_mod, "list_candidate_processes", side_effect=_fail_on_strict),
            ):
                # 1. `cma package install-jar` must fail closed and leave mods/ untouched.
                out1, err1 = io.StringIO(), io.StringIO()
                with contextlib.redirect_stdout(out1), contextlib.redirect_stderr(err1):
                    rc1 = cli.main(
                        [
                            "package",
                            "install-jar",
                            "--id",
                            "strict-pack",
                            "--repo",
                            str(REPO_ROOT),
                            "--prism",
                            str(prism_root),
                            "--shadow",
                            str(fake_shadow),
                            "--json",
                        ]
                    )
                self.assertEqual(rc1, EXIT_USAGE, msg=out1.getvalue() + err1.getvalue())
                self.assertEqual(json.loads(out1.getvalue())["error"]["code"], "process_enumeration_failed")
                self.assertEqual(list(mods_dir.glob("*.jar")), [])

                # 2. `cma update apply --approve-jar-install` must refuse jar installation on enumeration failure.
                out2, err2 = io.StringIO(), io.StringIO()
                with (
                    mock.patch.object(package_ops, "_discover_running_bridges", return_value=[]),
                    contextlib.redirect_stdout(out2),
                    contextlib.redirect_stderr(err2),
                ):
                    rc2 = cli.main(
                        [
                            "update",
                            "apply",
                            "--no-fetch",
                            "--allow-non-official-remote",
                            "--approve-jar-install",
                            "--instance",
                            "strict-pack",
                            "--repo",
                            str(REPO_ROOT),
                            "--prism",
                            str(prism_root),
                            "--shadow",
                            str(fake_shadow),
                            "--json",
                        ]
                    )
                self.assertEqual(rc2, EXIT_OK, msg=out2.getvalue() + err2.getvalue())
                payload2 = json.loads(out2.getvalue())
                self.assertTrue(payload2["data"]["jarResults"])
                self.assertEqual(payload2["data"]["jarResults"][0]["errorCode"], "process_enumeration_failed")
                self.assertFalse(payload2["data"]["jarResults"][0]["installed"])
                self.assertEqual(list(mods_dir.glob("*.jar")), [])

                # 3. `cma auth config` must fail closed and leave cma-client.toml untouched.
                out3, err3 = io.StringIO(), io.StringIO()
                with contextlib.redirect_stdout(out3), contextlib.redirect_stderr(err3):
                    rc3 = cli.main(
                        [
                            "auth",
                            "config",
                            "--instance",
                            "strict-pack",
                            "--enable",
                            "--port",
                            "47653",
                            "--prism",
                            str(prism_root),
                            "--shadow",
                            str(fake_shadow),
                            "--json",
                        ]
                    )
                self.assertEqual(rc3, EXIT_USAGE, msg=out3.getvalue() + err3.getvalue())
                self.assertEqual(json.loads(out3.getvalue())["error"]["code"], "process_enumeration_failed")
                self.assertFalse(toml_path.exists())

    @staticmethod
    def _make_dir_link(target: Path, link: Path) -> None:
        link.parent.mkdir(parents=True, exist_ok=True)
        if os.name == "nt":
            try:
                os.symlink(target, link, target_is_directory=True)
                return
            except OSError:
                res = subprocess.run(
                    ["cmd.exe", "/c", "mklink", "/J", str(link), str(target)],
                    capture_output=True,
                    text=True,
                    check=False,
                )
                if res.returncode != 0:
                    raise OSError(f"mklink /J failed: {res.stderr}")
                return
        os.symlink(target, link, target_is_directory=True)

    @staticmethod
    def _remove_dir_link(link: Path) -> None:
        is_link = link.is_symlink() or package_ops.is_reparse_or_symlink(link)
        if not (is_link or link.exists()):
            return
        if is_link:
            if os.name == "nt":
                subprocess.run(["cmd.exe", "/c", "rmdir", str(link)], capture_output=True, check=False)
            else:
                link.unlink(missing_ok=True)
        elif link.is_dir():
            shutil.rmtree(link)
        else:
            link.unlink(missing_ok=True)

    def test_run_self_install_posix_sets_0755_mode_and_skips_cmd_shim(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            fake_home = tmp_path / "home"
            fake_site = tmp_path / "user-site"
            fake_venv_site = tmp_path / "venv-site"
            fake_cfg = tmp_path / "cma-config" / "config.json"
            fake_prism = tmp_path / "PrismLauncher"
            fake_shadow = tmp_path / "shadow"
            fake_home.mkdir(parents=True, exist_ok=True)
            fake_prism.mkdir(parents=True, exist_ok=True)
            fake_shadow.mkdir(parents=True, exist_ok=True)

            fake_py = "/usr/bin/python3"
            chmod_calls: list[int] = []
            orig_chmod = Path.chmod

            def _record_chmod(path_self: Path, mode: int, *args: object, **kwargs: object) -> None:
                if path_self.name == "cma":
                    chmod_calls.append(mode)
                return orig_chmod(path_self, mode, *args, **kwargs)

            with (
                mock.patch.dict(os.environ, {"CMA_CLI_CONFIG": str(fake_cfg)}, clear=False),
                mock.patch.object(package_ops, "is_windows", return_value=False),
                mock.patch.object(package_ops.site, "getusersitepackages", return_value=str(fake_site)),
                mock.patch.object(package_ops.sysconfig, "get_path", return_value=str(fake_venv_site)),
                mock.patch.object(package_ops.sys, "executable", fake_py),
                mock.patch.object(Path, "home", return_value=fake_home),
                mock.patch.object(Path, "chmod", _record_chmod),
            ):
                run_self_install(
                    repo=REPO_ROOT,
                    prism=fake_prism,
                    shadow=fake_shadow,
                    skip_pip=True,
                )

            bin_dir = fake_home / ".local" / "bin"
            posix_shim = bin_dir / "cma"
            self.assertFalse((bin_dir / "cma.cmd").exists())
            self.assertTrue(posix_shim.is_file())
            self.assertNotIn(b"\r\n", posix_shim.read_bytes())
            self.assertEqual(chmod_calls, [0o755])
            if os.name != "nt":
                self.assertEqual(stat.S_IMODE(posix_shim.stat().st_mode), 0o755)

    def test_symlinked_skill_dir_and_root_status_ok_but_install_rejected(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            repo = _create_temp_package_repo(tmp_path / "repo")
            shadow = tmp_path / "shadow"
            shadow.mkdir()
            state_dir = tmp_path / "state"

            # 1. Symlinked skill directory inside normal root
            codex_root = tmp_path / "codex-skills"
            codex_root.mkdir()
            codex_link = codex_root / "cma-work"
            claude_root_target = tmp_path / "claude-skills-target"
            shutil.copytree(repo / ".claude" / "skills" / "cma-work", claude_root_target / "cma-work")
            # 2. Symlinked skill root itself (CMA_CLAUDE_SKILLS_ROOT -> target)
            claude_root_link = tmp_path / "claude-skills-link"

            self._make_dir_link(repo / ".agents" / "skills" / "cma-work", codex_link)
            self._make_dir_link(claude_root_target, claude_root_link)
            try:
                env_patch = {
                    "CMA_USER_SKILLS_ROOT": str(codex_root),
                    "CMA_CLAUDE_SKILLS_ROOT": str(claude_root_link),
                    "LOCALAPPDATA": str(state_dir),
                    "XDG_STATE_HOME": str(state_dir),
                }
                with mock.patch.dict(os.environ, env_patch, clear=False):
                    status = get_package_status(repo, fetch_remote=False)
                    self.assertTrue(status["installedSkillCurrent"])
                    self.assertTrue(status["installedClaudeSkillCurrent"])

                    with self.assertRaises(SafetyError) as cm_codex:
                        install_skill(repo, shadow, agent="codex", force=True)
                    self.assertEqual(cm_codex.exception.error_code, "reparse_point_rejected")

                    with self.assertRaises(SafetyError) as cm_claude:
                        install_skill(repo, shadow, agent="claude", force=True)
                    self.assertEqual(cm_claude.exception.error_code, "reparse_point_rejected")
            finally:
                self._remove_dir_link(codex_link)
                self._remove_dir_link(claude_root_link)

    def test_internal_skill_symlinks_and_non_regular_files_rejected(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp).resolve()
            repo = _create_temp_package_repo(tmp_path / "repo")
            state_dir = tmp_path / "state"
            codex_root = tmp_path / "codex-skills"
            installed_dir = codex_root / "cma-work"
            shutil.copytree(repo / ".agents" / "skills" / "cma-work", installed_dir)

            # External target directory and file
            ext_dir = tmp_path / "external-dir"
            ext_dir.mkdir()
            (ext_dir / "secret.txt").write_text("external\n", encoding="utf-8")
            ext_file = tmp_path / "external.md"
            ext_file.write_text("outside\n", encoding="utf-8")

            # 1. Symlinked subdirectory / NTFS junction inside skill dir must raise reparse_point_rejected
            evil_subdir = installed_dir / "evil_sub"
            self._make_dir_link(ext_dir, evil_subdir)
            try:
                with self.assertRaises(SafetyError) as cm_sub1:
                    compute_tree_fingerprint(installed_dir)
                self.assertEqual(cm_sub1.exception.error_code, "reparse_point_rejected")

                with self.assertRaises(SafetyError) as cm_sub2:
                    compute_tree_fingerprint(installed_dir, allow_root_reparse=True)
                self.assertEqual(cm_sub2.exception.error_code, "reparse_point_rejected")

                env_patch = {
                    "CMA_USER_SKILLS_ROOT": str(codex_root),
                    "CMA_CLAUDE_SKILLS_ROOT": str(tmp_path / "claude-empty"),
                    "LOCALAPPDATA": str(state_dir),
                    "XDG_STATE_HOME": str(state_dir),
                }
                with mock.patch.dict(os.environ, env_patch, clear=False):
                    with self.assertRaises(SafetyError) as cm_status:
                        get_package_status(repo, fetch_remote=False)
                    self.assertEqual(cm_status.exception.error_code, "reparse_point_rejected")
            finally:
                self._remove_dir_link(evil_subdir)

            # 2. Symlinked file inside skill dir must raise reparse_point_rejected
            evil_file = installed_dir / "evil.md"
            created_real_file_link = False
            try:
                os.symlink(ext_file, evil_file)
                created_real_file_link = True
            except OSError:
                evil_file.write_text("placeholder\n", encoding="utf-8")

            try:
                if created_real_file_link:
                    with self.assertRaises(SafetyError) as cm_file:
                        compute_tree_fingerprint(installed_dir, allow_root_reparse=True)
                    self.assertEqual(cm_file.exception.error_code, "reparse_point_rejected")
                else:
                    orig_is_reparse = package_ops.is_reparse_or_symlink

                    def _mark_evil(p: Path) -> bool:
                        if os.path.abspath(str(p)) == os.path.abspath(str(evil_file)):
                            return True
                        return orig_is_reparse(p)

                    with mock.patch.object(package_ops, "is_reparse_or_symlink", side_effect=_mark_evil):
                        with self.assertRaises(SafetyError) as cm_file:
                            compute_tree_fingerprint(installed_dir, allow_root_reparse=True)
                        self.assertEqual(cm_file.exception.error_code, "reparse_point_rejected")
            finally:
                evil_file.unlink(missing_ok=True)

            # 3. Non-regular file (FIFO / device) inside skill dir must raise non_regular_file_rejected
            special_file = installed_dir / "pipe.dat"
            try:
                if hasattr(os, "mkfifo"):
                    os.mkfifo(special_file)
                    with self.assertRaises(SafetyError) as cm_fifo:
                        compute_tree_fingerprint(installed_dir, allow_root_reparse=True)
                    self.assertEqual(cm_fifo.exception.error_code, "non_regular_file_rejected")
                else:
                    special_file.write_text("x", encoding="utf-8")
                    orig_lstat = package_ops.os.lstat

                    def _fake_fifo_lstat(p: object, *args: object, **kwargs: object) -> object:
                        res = orig_lstat(p, *args, **kwargs)
                        if os.path.abspath(str(p)) == os.path.abspath(str(special_file)):
                            return mock.MagicMock(st_mode=stat.S_IFIFO | 0o600, st_file_attributes=0)
                        return res

                    with mock.patch.object(package_ops.os, "lstat", side_effect=_fake_fifo_lstat):
                        with self.assertRaises(SafetyError) as cm_fifo:
                            compute_tree_fingerprint(installed_dir, allow_root_reparse=True)
                        self.assertEqual(cm_fifo.exception.error_code, "non_regular_file_rejected")
            finally:
                special_file.unlink(missing_ok=True)

            # 4. NUL byte in skill name is rejected by both _safe_skill_dest and _inspect_installed_skill_fingerprint
            with self.assertRaises(SafetyError) as cm_nul1:
                package_ops._safe_skill_dest(codex_root, "cma-work\x00bad", "codex")
            self.assertEqual(cm_nul1.exception.error_code, "skill_invalid")
            with self.assertRaises(SafetyError) as cm_nul2:
                package_ops._inspect_installed_skill_fingerprint(codex_root, "cma-work\x00bad", "codex")
            self.assertEqual(cm_nul2.exception.error_code, "skill_invalid")

    def test_broken_cyclic_and_unreadable_skill_symlinks_handled_in_status_and_doctor(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            repo = _create_temp_package_repo(tmp_path / "repo")
            state_dir = tmp_path / "state"
            prism_root = tmp_path / "prism"
            shadow_root = tmp_path / "shadow"
            prism_root.mkdir()
            shadow_root.mkdir()
            codex_root = tmp_path / "codex-skills"
            codex_root.mkdir()
            claude_root = tmp_path / "claude-skills"
            shutil.copytree(repo / ".claude" / "skills" / "cma-work", claude_root / "cma-work")

            # 1. Broken symlink (target deleted after link creation)
            ephemeral_target = tmp_path / "ephemeral-target"
            ephemeral_target.mkdir()
            broken_link = codex_root / "cma-work"
            self._make_dir_link(ephemeral_target, broken_link)
            shutil.rmtree(ephemeral_target)

            env_patch = {
                "CMA_USER_SKILLS_ROOT": str(codex_root),
                "CMA_CLAUDE_SKILLS_ROOT": str(claude_root),
                "LOCALAPPDATA": str(state_dir),
                "XDG_STATE_HOME": str(state_dir),
                "CMA_CLI_CONFIG": str(tmp_path / "cli-cfg.json"),
            }
            try:
                with mock.patch.dict(os.environ, env_patch, clear=False):
                    status = get_package_status(repo, fetch_remote=False)
                    self.assertFalse(status["installedSkillCurrent"])
                    self.assertTrue(status["installedClaudeSkillCurrent"])

                    doc = run_doctor(repo=repo, prism=prism_root, shadow=shadow_root)
                    self.assertEqual(doc["skills"]["codex"]["state"], "broken_symlink")
                    self.assertTrue(doc["skills"]["codex"]["symlinked"])
                    self.assertFalse(doc["skills"]["codex"]["current"])
                    self.assertTrue(doc["skills"]["claude"]["current"])
                    self.assertTrue(any("broken or cyclic" in w for w in doc["warnings"]), doc["warnings"])
                    self.assertTrue(any("symlink" in r.lower() for r in doc["remediations"]), doc["remediations"])

                # 2. Cyclic symlink (real on POSIX/Dev-Mode, simulated ELOOP on restricted Windows)
                self._remove_dir_link(broken_link)
                created_real_cycle = False
                cycle_b = codex_root / "cycle-b"
                try:
                    os.symlink(cycle_b, broken_link)
                    os.symlink(broken_link, cycle_b)
                    created_real_cycle = True
                except OSError:
                    real_dir = tmp_path / "real-for-cycle"
                    real_dir.mkdir()
                    self._make_dir_link(real_dir, broken_link)

                with mock.patch.dict(os.environ, env_patch, clear=False):
                    if created_real_cycle:
                        cyc_status = get_package_status(repo, fetch_remote=False)
                        cyc_doc = run_doctor(repo=repo, prism=prism_root, shadow=shadow_root)
                    else:
                        orig_resolve = Path.resolve

                        def _eloop_resolve(path_self: Path, strict: bool = False) -> Path:
                            if os.path.abspath(str(path_self)) == os.path.abspath(str(broken_link)):
                                raise OSError(errno.ELOOP, "Too many levels of symbolic links")
                            return orig_resolve(path_self, strict=strict)

                        with mock.patch.object(Path, "resolve", _eloop_resolve):
                            cyc_status = get_package_status(repo, fetch_remote=False)
                            cyc_doc = run_doctor(repo=repo, prism=prism_root, shadow=shadow_root)

                    self.assertFalse(cyc_status["installedSkillCurrent"])
                    self.assertEqual(cyc_doc["skills"]["codex"]["state"], "broken_symlink")
                    self.assertTrue(any("broken or cyclic" in w for w in cyc_doc["warnings"]), cyc_doc["warnings"])
                    self.assertTrue(any("symlink" in r.lower() for r in cyc_doc["remediations"]), cyc_doc["remediations"])

                # 3. Unreadable target (PermissionError) handled cleanly without crash
                orig_compute = package_ops.compute_tree_fingerprint
                with (
                    mock.patch.dict(os.environ, env_patch, clear=False),
                    mock.patch.object(
                        package_ops,
                        "compute_tree_fingerprint",
                        side_effect=[PermissionError(13, "Permission denied"), orig_compute(claude_root / "cma-work")],
                    ),
                ):
                    if created_real_cycle:
                        broken_link.unlink(missing_ok=True)
                        cycle_b.unlink(missing_ok=True)
                        shutil.copytree(repo / ".agents" / "skills" / "cma-work", broken_link)
                    unr_doc = run_doctor(repo=repo, prism=prism_root, shadow=shadow_root)
                    self.assertEqual(unr_doc["skills"]["codex"]["state"], "unreadable")
                    self.assertTrue(any("unreadable" in w for w in unr_doc["warnings"]), unr_doc["warnings"])
                    self.assertTrue(unr_doc["skills"]["claude"]["current"])
            finally:
                if broken_link.is_symlink() or package_ops.is_reparse_or_symlink(broken_link):
                    self._remove_dir_link(broken_link)
                elif broken_link.is_dir():
                    shutil.rmtree(broken_link)
                else:
                    broken_link.unlink(missing_ok=True)
                if (codex_root / "cycle-b").is_symlink():
                    (codex_root / "cycle-b").unlink(missing_ok=True)

    def test_run_doctor_reports_codex_safety_error_without_skipping_claude(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            repo = _create_temp_package_repo(tmp_path / "repo")
            state_dir = tmp_path / "state"
            prism_root = tmp_path / "prism"
            shadow_root = tmp_path / "shadow"
            prism_root.mkdir()
            shadow_root.mkdir()

            codex_root = tmp_path / "codex-skills"
            codex_dir = codex_root / "cma-work"
            shutil.copytree(repo / ".agents" / "skills" / "cma-work", codex_dir)
            ext_dir = tmp_path / "ext"
            ext_dir.mkdir()
            evil_sub = codex_dir / "evil_escape"
            self._make_dir_link(ext_dir, evil_sub)

            claude_root = tmp_path / "claude-skills"
            shutil.copytree(repo / ".claude" / "skills" / "cma-work", claude_root / "cma-work")

            env_patch = {
                "CMA_USER_SKILLS_ROOT": str(codex_root),
                "CMA_CLAUDE_SKILLS_ROOT": str(claude_root),
                "LOCALAPPDATA": str(state_dir),
                "XDG_STATE_HOME": str(state_dir),
                "CMA_CLI_CONFIG": str(tmp_path / "cli-cfg.json"),
            }
            try:
                with mock.patch.dict(os.environ, env_patch, clear=False):
                    doc = run_doctor(repo=repo, prism=prism_root, shadow=shadow_root)
                self.assertFalse(doc["healthy"])
                self.assertEqual(doc["skills"]["codex"]["errorCode"], "reparse_point_rejected")
                self.assertFalse(doc["skills"]["codex"]["current"])
                self.assertTrue(any("reparse_point_rejected" in e for e in doc["errors"]), doc["errors"])
                self.assertIn("claude", doc["skills"])
                self.assertTrue(doc["skills"]["claude"]["current"])
            finally:
                self._remove_dir_link(evil_sub)

    def test_fetch_remote_manifest_closes_http_error_on_latest_and_asset_endpoints(self) -> None:
        class _SpyHTTPError(urllib.error.HTTPError):
            def __init__(self, url: str, code: int) -> None:
                from email.message import Message

                super().__init__(url, code, f"HTTP {code}", Message(), io.BytesIO(b"error"))
                self.close_calls = 0

            def close(self) -> None:
                self.close_calls += 1
                super().close()

        class _JsonResp:
            def __init__(self, payload: dict[str, object]) -> None:
                self._data = json.dumps(payload).encode("utf-8")

            def read(self) -> bytes:
                return self._data

            def __enter__(self) -> "_JsonResp":
                return self

            def __exit__(self, *_args: object) -> None:
                return None

        manifest = {
            "sequence": 10,
            "releaseManifestAsset": "cma-package-manifest.json",
            "officialRemotes": ["https://github.com/HoYin1600p/CodexMinecraftAugment.git"],
        }

        with (
            warnings.catch_warnings(),
            mock.patch.object(package_ops, "_is_official_remote", return_value=True),
        ):
            warnings.simplefilter("error", ResourceWarning)

            # 1. /releases/latest returns HTTP 404
            err_404 = _SpyHTTPError("https://api.github.com/repos/x/y/releases/latest", 404)
            with mock.patch.object(package_ops.urllib.request, "urlopen", side_effect=err_404):
                res_404 = package_ops._fetch_remote_manifest(REPO_ROOT, manifest, "stable")
            self.assertEqual(res_404["remoteStatus"], "no_stable_release")
            self.assertGreaterEqual(err_404.close_calls, 1)

            # 2. /releases/latest returns HTTP 500
            err_500_latest = _SpyHTTPError("https://api.github.com/repos/x/y/releases/latest", 500)
            with mock.patch.object(package_ops.urllib.request, "urlopen", side_effect=err_500_latest):
                res_500 = package_ops._fetch_remote_manifest(REPO_ROOT, manifest, "stable")
            self.assertEqual(res_500["remoteStatus"], "unavailable")
            self.assertEqual(res_500["remoteError"], "HTTP 500")
            self.assertGreaterEqual(err_500_latest.close_calls, 1)

            # 3. /releases/latest succeeds, /releases/assets/{id} returns HTTP 500
            err_500_asset = _SpyHTTPError("https://api.github.com/repos/x/y/releases/assets/123", 500)
            latest_ok = _JsonResp(
                {
                    "tag_name": "v0.18.4",
                    "assets": [{"name": "cma-package-manifest.json", "id": 123}],
                }
            )
            with mock.patch.object(
                package_ops.urllib.request, "urlopen", side_effect=[latest_ok, err_500_asset]
            ):
                res_asset = package_ops._fetch_remote_manifest(REPO_ROOT, manifest, "stable")
            self.assertEqual(res_asset["remoteStatus"], "unavailable")
            self.assertEqual(res_asset["remoteError"], "HTTP 500")
            self.assertGreaterEqual(err_500_asset.close_calls, 1)

            # 4. TLS verification failure returns actionable remoteError without weakening verification
            import ssl as ssl_mod

            tls_err = urllib.error.URLError(ssl_mod.SSLCertVerificationError(1, "unable to get local issuer certificate"))
            with mock.patch.object(package_ops.urllib.request, "urlopen", side_effect=tls_err):
                res_tls = package_ops._fetch_remote_manifest(REPO_ROOT, manifest, "stable")
            self.assertEqual(res_tls["remoteStatus"], "unavailable")
            self.assertIn("SSL_CERT_FILE", res_tls["remoteError"])
            self.assertIn("user explicitly approves", res_tls["remoteError"])

            gc.collect()

    def test_doctor_honors_custom_prism_instance_dir_and_falls_back_when_cfg_absent(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            prism_root = tmp_path / "PrismLauncher"
            custom_instances = tmp_path / "ExternalInstances"
            for name in ("alpha-pack", "beta-pack"):
                inst_dir = custom_instances / name
                inst_dir.mkdir(parents=True, exist_ok=True)
                (inst_dir / "instance.cfg").write_text(f"name={name}\n", encoding="utf-8")
            prism_root.mkdir(parents=True, exist_ok=True)
            (prism_root / "prismlauncher.cfg").write_text(
                f"[General]\nInstanceDir={custom_instances}\n",
                encoding="utf-8",
            )
            fake_shadow = tmp_path / "shadow"
            fake_cfg = tmp_path / "cli-config.json"

            with (
                mock.patch.dict(os.environ, {"CMA_CLI_CONFIG": str(fake_cfg)}, clear=False),
                mock.patch.object(package_ops, "find_jdks", return_value=[]),
                mock.patch.object(package_ops, "_discover_running_bridges", return_value=[]),
            ):
                doc = run_doctor(repo=REPO_ROOT, prism=prism_root, shadow=fake_shadow)

            self.assertEqual(doc["prismInstanceCount"], 2)
            self.assertEqual(doc["prismInstances"], ["alpha-pack", "beta-pack"])

            # Missing custom InstanceDir in prismlauncher.cfg -> returns (0, []) without crashing
            (prism_root / "prismlauncher.cfg").write_text(
                f"[General]\nInstanceDir={tmp_path / 'nonexistent-dir'}\n",
                encoding="utf-8",
            )
            self.assertEqual(package_ops._count_prism_instances(prism_root), (0, []))

            # When prismlauncher.cfg is absent -> falls back to prism_root/instances
            (prism_root / "prismlauncher.cfg").unlink()
            fallback_inst = prism_root / "instances" / "fallback-pack"
            fallback_inst.mkdir(parents=True, exist_ok=True)
            (fallback_inst / "instance.cfg").write_text("name=Fallback Pack\n", encoding="utf-8")
            self.assertEqual(package_ops._count_prism_instances(prism_root), (1, ["fallback-pack"]))

    def test_update_apply_classifies_no_matching_edition_as_skipped(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            pkg_repo = _create_temp_package_repo(tmp_path)
            prism_root = tmp_path / "prism"
            inst_dir = prism_root / "instances" / "unsupported-pack"
            (inst_dir / ".minecraft" / "mods").mkdir(parents=True, exist_ok=True)
            (prism_root / "prismlauncher.cfg").write_text("[General]\nInstanceDir=instances\n", encoding="utf-8")
            (inst_dir / "instance.cfg").write_text("[General]\nname=Unsupported Pack\n", encoding="utf-8")
            (inst_dir / "mmc-pack.json").write_text(
                json.dumps(
                    {
                        "components": [
                            {"uid": "net.minecraft", "version": "1.12.2"},
                            {"uid": "net.minecraftforge", "version": "14.23.5.2860"},
                        ]
                    }
                ),
                encoding="utf-8",
            )
            fake_shadow = tmp_path / "shadow"
            fake_cfg = tmp_path / "cli-config.json"
            fake_local = tmp_path / "localappdata"
            fake_skills = tmp_path / "skills-codex"
            fake_claude = tmp_path / "skills-claude"
            env_updates = {
                "CMA_CLI_CONFIG": str(fake_cfg),
                "CMA_USER_SKILLS_ROOT": str(fake_skills),
                "CMA_CLAUDE_SKILLS_ROOT": str(fake_claude),
                "LOCALAPPDATA": str(fake_local),
                "XDG_STATE_HOME": str(fake_local),
            }

            from cma_cli import instance as instance_mod

            out_buf = io.StringIO()
            err_buf = io.StringIO()
            with (
                mock.patch.dict(os.environ, env_updates, clear=False),
                mock.patch.object(instance_mod, "list_candidate_processes", return_value=[]),
                mock.patch.object(package_ops, "_discover_running_bridges", return_value=[]),
                contextlib.redirect_stdout(out_buf),
                contextlib.redirect_stderr(err_buf),
            ):
                rc = cli.main(
                    [
                        "update",
                        "apply",
                        "--no-fetch",
                        "--dry-run",
                        "--approve-jar-install",
                        "--instance",
                        "unsupported-pack",
                        "--repo",
                        str(pkg_repo),
                        "--prism",
                        str(prism_root),
                        "--shadow",
                        str(fake_shadow),
                        "--json",
                    ]
                )

            self.assertEqual(rc, EXIT_OK, msg=out_buf.getvalue() + err_buf.getvalue())
            payload = json.loads(out_buf.getvalue())
            self.assertTrue(payload["ok"])
            jar_results = payload["data"]["jarResults"]
            self.assertEqual(len(jar_results), 1)
            self.assertEqual(jar_results[0]["result"], "skipped")
            self.assertTrue(jar_results[0]["skipped"])
            self.assertFalse(jar_results[0]["pending"])
            self.assertEqual(jar_results[0]["errorCode"], "no_matching_edition")


if __name__ == "__main__":
    unittest.main()
