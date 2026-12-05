"""Unit tests for cma_cli.targets and cma_cli.package_ops (isolated, stdlib-only)."""

from __future__ import annotations

import contextlib
import hashlib
import io
import json
import os
import shlex
import subprocess
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path
from unittest import mock

REPO_ROOT = Path(__file__).resolve().parents[2]
if str(REPO_ROOT) not in sys.path:
    sys.path.insert(0, str(REPO_ROOT))

from cma_cli import cli, package_ops, targets  # noqa: E402
from cma_cli.contract import CmaError, EXIT_FAIL, EXIT_OK, EXIT_USAGE, SafetyError  # noqa: E402
from cma_cli.package_ops import compute_tree_fingerprint, run_self_install, verify_package  # noqa: E402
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
        repo_res = verify_package(REPO_ROOT)
        self.assertTrue(repo_res["valid"])
        self.assertTrue(repo_res["privatePathsSafe"])
        self.assertTrue(repo_res["officialRemote"])

        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            # Valid temp package passes
            valid_repo = _create_temp_package_repo(tmp_path / "good")
            good_res = verify_package(valid_repo)
            self.assertTrue(good_res["valid"])
            self.assertTrue(good_res["privatePathsSafe"])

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


if __name__ == "__main__":
    unittest.main()
