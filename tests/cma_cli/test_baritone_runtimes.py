"""Unit tests for cma_cli.baritone_runtimes and repository Baritone provenance consistency."""

from __future__ import annotations

import hashlib
import io
import json
import os
import re
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path
from unittest import mock

REPO_ROOT = Path(__file__).resolve().parents[2]
if str(REPO_ROOT) not in sys.path:
    sys.path.insert(0, str(REPO_ROOT))

from cma_cli import baritone_runtimes as br  # noqa: E402
from cma_cli.contract import CmaError  # noqa: E402
from cma_cli.targets import parse_properties_file  # noqa: E402


def _make_inner_baritone_bytes(
    loader: str = "fabric",
    *,
    extra_entries: dict[str, bytes | str] | None = None,
    marker: str = "clean",
) -> bytes:
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        zf.writestr("baritone/api/BaritoneAPI.class", f"stub-{loader}-{marker}")
        zf.writestr("mixins.baritone.json", '{"package":"baritone.launch.mixins"}')
        if loader == "fabric":
            zf.writestr("fabric.mod.json", json.dumps({"schemaVersion": 1, "id": "baritone", "version": "1.8.6"}))
        else:
            toml_name = "META-INF/neoforge.mods.toml" if loader == "neoforge" else "META-INF/mods.toml"
            zf.writestr(toml_name, '[[mods]]\nmodId="baritoe"\nversion="1.8.6"\n')
        for name, content in (extra_entries or {}).items():
            zf.writestr(name, content)
    return buf.getvalue()


def _make_cma_jar(
    jar_path: Path,
    *,
    loader: str,
    mc_range: str,
    nested_entries: list[tuple[str, bytes]] | None = None,
    declared_paths: list[str] | None = None,
    omit_jarjar_metadata: bool = False,
    include_cma_license: bool = True,
    include_baritone_license: bool = True,
) -> Path:
    jar_path.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(jar_path, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        if include_cma_license:
            zf.writestr("META-INF/licenses/cma-GPL-3.0.txt", "GNU GENERAL PUBLIC LICENSE Version 3\n")
        if include_baritone_license:
            zf.writestr("META-INF/licenses/baritone-LGPL-3.0-or-later.txt", "GNU LESSER GENERAL PUBLIC LICENSE Version 3\n")
        if loader == "fabric":
            fmod: dict[str, object] = {
                "schemaVersion": 1,
                "id": "cma",
                "version": "0.3.0+1.21.1",
                "depends": {"fabricloader": ">=0.16", "minecraft": mc_range},
            }
            if declared_paths is not None:
                fmod["jars"] = [{"file": p} for p in declared_paths]
            zf.writestr("fabric.mod.json", json.dumps(fmod))
        else:
            toml_name = "META-INF/neoforge.mods.toml" if loader == "neoforge" else "META-INF/mods.toml"
            zf.writestr(
                toml_name,
                'modLoader="javafml"\nloaderVersion="[1,)"\n'
                '[[mods]]\nmodId="cma"\nversion="0.3.0"\n'
                f'[[dependencies.cma]]\nmodId="{loader}"\nmandatory=true\nversionRange="[1,)"\n'
                f'[[dependencies.cma]]\nmodId="minecraft"\nmandatory=true\nversionRange="{mc_range}"\n',
            )
            if not omit_jarjar_metadata and declared_paths is not None:
                zf.writestr(
                    "META-INF/jarjar/metadata.json",
                    json.dumps({"jars": [{"path": p} for p in declared_paths]}),
                )
        for entry_path, payload in (nested_entries or []):
            zf.writestr(entry_path, payload)
    return jar_path


class _FakeHttpResponse:
    def __init__(self, payload: bytes) -> None:
        self._buf = io.BytesIO(payload)

    def read(self, n: int = -1) -> bytes:
        return self._buf.read(n)

    def __enter__(self) -> "_FakeHttpResponse":
        return self

    def __exit__(self, *args: object) -> None:
        self._buf.close()


def _check_repo_manifest_and_pins(repo_root: Path) -> list[str]:
    """Validate runtimes.json consistency against buildInitScript, build.gradle, patches/, and versions/*.properties."""
    issues: list[str] = []
    runtimes_file = repo_root / "third_party" / "baritone" / "runtimes.json"
    data = br.load_runtimes(repo_root=repo_root, runtimes_path=runtimes_file)
    targets = data["targets"]

    patches_dir = repo_root / "third_party" / "baritone" / "patches"

    for key, entry in sorted(targets.items()):
        kind = entry["kind"]
        if kind == "source-build":
            for patch_name in entry.get("patches") or []:
                pf = patches_dir / (patch_name if patch_name.endswith(".patch") else f"{patch_name}.patch")
                if not pf.is_file():
                    issues.append(f"{key}: missing patch file {pf.name}")
        if kind != "not-embedded":
            if "nether-pathfinder" in entry.get("artifactId", "").lower() or "nether-pathfinder" in entry.get("file", "").lower():
                issues.append(f"{key}: prohibited nether-pathfinder artifact reference")

    # Root build.gradle pin constants match root-1.18.2/forge
    root_entry = targets.get("root-1.18.2/forge")
    root_build = repo_root / "build.gradle"
    if root_entry and root_build.is_file():
        gradle_text = root_build.read_text(encoding="utf-8", errors="replace")
        if root_entry["sha256"].lower() not in gradle_text.lower():
            issues.append(f"root build.gradle does not match root-1.18.2/forge sha256 {root_entry['sha256']}")
        if root_entry["version"] not in gradle_text:
            issues.append(f"root build.gradle does not match root-1.18.2/forge version {root_entry['version']}")

    # Edition versions/*.properties baritone_version consistency
    editions_dir = repo_root / "editions"
    if editions_dir.is_dir():
        for prop_file in sorted(editions_dir.glob("*/versions/*.properties")):
            props = parse_properties_file(prop_file)
            bar_ver = props.get("baritone_version", "").strip()
            if not bar_ver:
                continue
            mc_ver = prop_file.stem
            loaders = [x.strip() for x in props.get("loaders", "fabric,neoforge").split(",") if x.strip()]
            for ldr in loaders:
                tkey = f"{mc_ver}/{ldr}"
                if tkey in targets and targets[tkey].get("kind") != "not-embedded":
                    if targets[tkey].get("version") != bar_ver:
                        issues.append(
                            f"{prop_file.name} baritone_version={bar_ver} != runtimes.json[{tkey}].version={targets[tkey].get('version')}"
                        )

    return issues


def _check_notice_drift(repo_root: Path) -> list[str]:
    """Validate every embedded target in runtimes.json appears in third_party/baritone/NOTICE.md."""
    issues: list[str] = []
    runtimes_file = repo_root / "third_party" / "baritone" / "runtimes.json"
    data = br.load_runtimes(repo_root=repo_root, runtimes_path=runtimes_file)
    notice_path = repo_root / "third_party" / "baritone" / "NOTICE.md"
    notice_text = notice_path.read_text(encoding="utf-8") if notice_path.is_file() else ""
    notice_lower = notice_text.lower()

    for key, entry in sorted(data["targets"].items()):
        if entry["kind"] == "not-embedded":
            continue
        sha = entry["sha256"].lower()
        commit = entry["commit"].lower()
        if sha not in notice_lower:
            issues.append(f"{key}: SHA-256 {sha} not recorded in third_party/baritone/NOTICE.md")
        if commit[:7] not in notice_lower:
            issues.append(f"{key}: commit {commit[:7]} not recorded in third_party/baritone/NOTICE.md")
    return issues


def _check_repo_drift(repo_root: Path) -> list[str]:
    """Validate full runtimes.json consistency including NOTICE.md."""
    return _check_repo_manifest_and_pins(repo_root) + _check_notice_drift(repo_root)


class BaritoneRuntimesTests(unittest.TestCase):
    def test_resolve_cache_dir_d2_precedence_order(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            explicit = tmp_path / "explicit-cache"
            env_cache = tmp_path / "env-cache"
            shadow_ws = tmp_path / "shadow-ws"
            ws_root = tmp_path / "ws-root"
            fake_home = tmp_path / "home"

            clean_env = {
                "CMA_BARITONE_CACHE": "",
                "CMA_SHADOW_ROOT": "",
                "CMA_CODEX_WORKSPACES_ROOT": "",
                "WORKSPACES": "",
                "CMA_CLI_CONFIG": str(tmp_path / "no-cli-config.json"),
                "LOCALAPPDATA": str(tmp_path / "no-localappdata"),
                "XDG_DATA_HOME": str(tmp_path / "no-xdg"),
            }
            with mock.patch.dict(os.environ, {**clean_env, "CMA_BARITONE_CACHE": str(env_cache), "CMA_CODEX_WORKSPACES_ROOT": str(ws_root)}, clear=False):
                # 1. Explicit cache_dir beats everything
                self.assertEqual(br.resolve_cache_dir(explicit, shadow_workspace=shadow_ws), explicit.resolve())
                # 2. CMA_BARITONE_CACHE beats shadow_workspace and CMA_CODEX_WORKSPACES_ROOT
                self.assertEqual(br.resolve_cache_dir(None, shadow_workspace=shadow_ws), env_cache.resolve())

            with mock.patch.dict(os.environ, {**clean_env, "CMA_CODEX_WORKSPACES_ROOT": str(ws_root)}, clear=False):
                # 3a. Explicit shadow_workspace -> <shadow_workspace>/artifacts/baritone-cache
                self.assertEqual(
                    br.resolve_cache_dir(None, shadow_workspace=shadow_ws),
                    (shadow_ws / "artifacts" / "baritone-cache").resolve(),
                )
                # 3b. Env CMA_CODEX_WORKSPACES_ROOT -> <root>/CodexMinecraftAugment/artifacts/baritone-cache
                self.assertEqual(
                    br.resolve_cache_dir(),
                    (ws_root / "CodexMinecraftAugment" / "artifacts" / "baritone-cache").resolve(),
                )

            with (
                mock.patch.dict(os.environ, clean_env, clear=False),
                mock.patch.object(Path, "home", return_value=fake_home),
            ):
                # 4. Fallback -> ~/.cache/cma/baritone
                self.assertEqual(br.resolve_cache_dir(), (fake_home / ".cache" / "cma" / "baritone").resolve())

    def test_validate_runtimes_schema_accepts_valid_and_rejects_malformed(self) -> None:
        good_sha = "a" * 64
        good_commit = "b" * 40
        valid = {
            "schemaVersion": 1,
            "license": "LGPL-3.0-or-later",
            "mavenGroup": "baritone",
            "releaseUrlTemplate": "https://github.com/cabaletta/baritone/releases/download/{tag}/{file}",
            "targets": {
                "root-1.18.2/forge": {
                    "kind": "vendored",
                    "repo": "cabaletta/baritone",
                    "commit": good_commit,
                    "artifactId": "baritone-unoptimized-forge",
                    "version": "1.8.6",
                    "file": "baritone-unoptimized-forge-1.8.6.jar",
                    "sha256": good_sha,
                    "path": "vendor/baritone",
                },
                "1.18.2/fabric": {
                    "kind": "release",
                    "repo": "cabaletta/baritone",
                    "commit": good_commit,
                    "tag": "v1.8.6",
                    "artifactId": "baritone-unoptimized-fabric",
                    "version": "1.8.6",
                    "file": "baritone-unoptimized-fabric-1.8.6.jar",
                    "sha256": good_sha,
                },
                "1.20.1/fabric": {
                    "kind": "source-build",
                    "repo": "cabaletta/baritone",
                    "branch": "1.20.1",
                    "commit": good_commit,
                    "buildRecipe": "./gradlew build",
                    "buildJdk": 17,
                    "patches": ["exclude-nether-pathfinder"],
                    "artifactId": "baritone-unoptimized-fabric",
                    "version": "1.10.5+cma.src.bbbbbbb",
                    "file": "baritone-unoptimized-fabric-1.10.5+cma.src.bbbbbbb.jar",
                    "sha256": good_sha,
                },
                "26.4/forge": {
                    "kind": "not-embedded",
                    "reason": "Temporary opt-out",
                },
            },
        }
        self.assertEqual(br.validate_runtimes_schema(valid), [])

        bad = {
            "schemaVersion": 2,
            "license": "",
            "targets": {
                "1.20.1/fabric": {
                    "kind": "source-build",
                    "repo": "cabaletta/baritone",
                    "commit": "shortsha",
                    "artifactId": "baritone-unoptimized-fabric",
                    "version": "1.0",
                    "file": "x.jar",
                    "sha256": "not-hex",
                    "buildJdk": 8,
                    "patches": "not-a-list",
                },
                "26.4/forge": {"kind": "not-embedded"},
            },
        }
        errs = br.validate_runtimes_schema(bad)
        self.assertTrue(any("schemaVersion" in e for e in errs))
        self.assertTrue(any("40-hex" in e for e in errs))
        self.assertTrue(any("64-hex" in e for e in errs))
        self.assertTrue(any("buildJdk" in e for e in errs))
        self.assertTrue(any("reason" in e for e in errs))

    def test_write_maven_layout_generates_pom_and_merges_maven_metadata(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            cache_dir = Path(tmp) / "cache"
            jar1_bytes = _make_inner_baritone_bytes("fabric", marker="v1")
            jar2_bytes = _make_inner_baritone_bytes("fabric", marker="v2")
            entry1 = {
                "artifactId": "baritone-unoptimized-fabric",
                "version": "1.8.6",
                "sha256": br.sha256_bytes(jar1_bytes),
            }
            entry2 = {
                "artifactId": "baritone-unoptimized-fabric",
                "version": "1.10.5+cma.src.abcdef1",
                "sha256": br.sha256_bytes(jar2_bytes),
            }

            res1 = br.write_maven_layout(cache_dir, entry1, jar_source=jar1_bytes)
            self.assertFalse(res1["skippedCopy"])
            self.assertTrue(Path(res1["jarPath"]).is_file())
            self.assertTrue(Path(res1["pomPath"]).is_file())
            self.assertTrue(Path(res1["metadataPath"]).is_file())

            # Second write with verified file already present skips copy
            res1_again = br.write_maven_layout(cache_dir, entry1, jar_source=jar1_bytes)
            self.assertTrue(res1_again["skippedCopy"])

            # Writing a second version preserves both versions in maven-metadata.xml
            res2 = br.write_maven_layout(cache_dir, entry2, jar_source=jar2_bytes)
            pom_root = ET.parse(res2["pomPath"]).getroot()
            self.assertTrue(pom_root.tag.endswith("project"))
            meta_root = ET.parse(res2["metadataPath"]).getroot()
            versions = [el.text for el in meta_root.findall("./versioning/versions/version")]
            self.assertEqual(versions, ["1.8.6", "1.10.5+cma.src.abcdef1"])
            self.assertEqual(meta_root.findtext("./versioning/latest"), "1.10.5+cma.src.abcdef1")
            # Zero stray .part files left behind
            self.assertEqual(list(cache_dir.rglob("*.part")), [])

    def test_ensure_runtime_release_download_offline_and_hash_mismatch(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            cache_dir = tmp_path / "cache"
            jar_bytes = _make_inner_baritone_bytes("fabric", marker="rel-186")
            jar_sha = br.sha256_bytes(jar_bytes)
            rt_path = tmp_path / "runtimes.json"
            rt_path.write_text(
                json.dumps(
                    {
                        "schemaVersion": 1,
                        "license": "LGPL-3.0-or-later",
                        "mavenGroup": "baritone",
                        "releaseUrlTemplate": "https://example.invalid/releases/{tag}/{file}",
                        "targets": {
                            "1.18.2/fabric": {
                                "kind": "release",
                                "repo": "cabaletta/baritone",
                                "commit": "1" * 40,
                                "tag": "v1.8.6",
                                "artifactId": "baritone-unoptimized-fabric",
                                "version": "1.8.6",
                                "file": "baritone-unoptimized-fabric-1.8.6.jar",
                                "sha256": jar_sha,
                            }
                        },
                    }
                ),
                encoding="utf-8",
            )

            # offline=True fails closed when uncached
            with self.assertRaises(CmaError) as off_ctx:
                br.ensure_runtime("1.18.2/fabric", runtimes_path=rt_path, cache_dir=cache_dir, offline=True)
            self.assertEqual(off_ctx.exception.error_code, "baritone_runtime_offline")

            # Hash mismatch fails closed and cleans up .part temp file
            with self.assertRaises(CmaError) as bad_ctx:
                br.ensure_runtime(
                    "1.18.2/fabric",
                    runtimes_path=rt_path,
                    cache_dir=cache_dir,
                    urlopen_fn=lambda req, timeout=60: _FakeHttpResponse(b"corrupted"),
                )
            self.assertEqual(bad_ctx.exception.error_code, "baritone_runtime_mismatch")
            self.assertEqual(list(cache_dir.rglob("*.part")), [])

            # Successful verified download writes jar + pom + maven-metadata.xml
            dl_res = br.ensure_runtime(
                "1.18.2/fabric",
                runtimes_path=rt_path,
                cache_dir=cache_dir,
                urlopen_fn=lambda req, timeout=60: _FakeHttpResponse(jar_bytes),
            )
            self.assertEqual(dl_res["status"], "downloaded")
            self.assertEqual(dl_res["sha256"], jar_sha)
            self.assertTrue(Path(dl_res["pomPath"]).is_file())
            self.assertTrue(Path(dl_res["metadataPath"]).is_file())

            # Subsequent offline=True call succeeds from cache without network
            cached_res = br.ensure_runtime("1.18.2/fabric", runtimes_path=rt_path, cache_dir=cache_dir, offline=True)
            self.assertEqual(cached_res["status"], "cached")

    def test_inspect_runtime_jar_rejects_natives_babbaj_and_recursive_jij(self) -> None:
        clean = _make_inner_baritone_bytes("fabric")
        insp = br.inspect_runtime_jar(clean)
        self.assertTrue(insp["clean"])
        self.assertIn("baritone", insp["modIds"])

        prohibited_cases = [
            ("native_dll", {"natives/nether_pathfinder.dll": b"MZ"}),
            ("native_so", {"linux/libnether_pathfinder.so": b"\x7fELF"}),
            ("native_so_ver", {"linux/libfoo.so.1": b"\x7fELF"}),
            ("native_dylib", {"macos/libnether_pathfinder.dylib": b"\xcf\xfa"}),
            ("babbaj_class", {"dev/babbaj/pathfinder/NetherPathfinder.class": b"\xca\xfe\xba\xbe"}),
            ("recursive_jij_fabric", {"META-INF/jars/nested-dep.jar": b"PK\x05\x06" + b"\x00" * 18}),
            ("recursive_jij_forge", {"META-INF/jarjar/nested-dep.jar": b"PK\x05\x06" + b"\x00" * 18}),
        ]
        for label, extra in prohibited_cases:
            with self.subTest(case=label):
                bad_bytes = _make_inner_baritone_bytes("fabric", extra_entries=extra)
                with self.assertRaises(CmaError) as ctx:
                    br.inspect_runtime_jar(bad_bytes, label=label)
                self.assertEqual(ctx.exception.error_code, "prohibited_native_or_pathfinder")

    def test_verify_nested_baritone_rejects_renamed_recursive_jij_and_honors_not_embedded(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            fab_bytes = _make_inner_baritone_bytes("fabric", marker="ok")
            fab_sha = br.sha256_bytes(fab_bytes)
            rt_path = tmp_path / "runtimes.json"
            rt_path.write_text(
                json.dumps(
                    {
                        "schemaVersion": 1,
                        "license": "LGPL-3.0-or-later",
                        "mavenGroup": "baritone",
                        "targets": {
                            "1.21.1/fabric": {
                                "kind": "source-build",
                                "repo": "cabaletta/baritone",
                                "branch": "1.21.1",
                                "commit": "a" * 40,
                                "buildRecipe": "./gradlew build",
                                "buildJdk": 21,
                                "patches": [],
                                "artifactId": "baritone-unoptimized-fabric",
                                "version": "1.11.0+cma.src.aaaaaaa",
                                "file": "baritone-unoptimized-fabric-1.11.0+cma.src.aaaaaaa.jar",
                                "sha256": fab_sha,
                            },
                            "26.4/forge": {
                                "kind": "not-embedded",
                                "reason": "Opt-out test",
                            },
                        },
                    }
                ),
                encoding="utf-8",
            )

            # Valid nested Baritone passes
            good_path = "META-INF/jars/baritone-unoptimized-fabric-1.11.0+cma.src.aaaaaaa.jar"
            good_jar = _make_cma_jar(
                tmp_path / "good.jar",
                loader="fabric",
                mc_range="1.21.1",
                nested_entries=[(good_path, fab_bytes)],
                declared_paths=[good_path],
            )
            res = br.verify_nested_baritone(good_jar, "1.21.1", "fabric", runtimes_path=rt_path)
            self.assertTrue(res["verified"])
            self.assertTrue(res["pinVerified"])
            self.assertEqual(res["nestedSha256"], fab_sha)

            # Missing CMA GPL-3.0 or Baritone LGPL-3.0 license file fails closed
            for missing_label, inc_cma, inc_bar in (
                ("missing_cma_gpl", False, True),
                ("missing_baritone_lgpl", True, False),
            ):
                with self.subTest(case=missing_label):
                    no_lic_jar = _make_cma_jar(
                        tmp_path / f"{missing_label}.jar",
                        loader="fabric",
                        mc_range="1.21.1",
                        nested_entries=[(good_path, fab_bytes)],
                        declared_paths=[good_path],
                        include_cma_license=inc_cma,
                        include_baritone_license=inc_bar,
                    )
                    with self.assertRaises(CmaError) as lic_ctx:
                        br.verify_nested_baritone(no_lic_jar, "1.21.1", "fabric", runtimes_path=rt_path)
                    self.assertEqual(lic_ctx.exception.error_code, "missing_license_notice")

            # Renamed nested Baritone JAR is rejected (both with and without runtimes.json)
            renamed_path = "META-INF/jars/totally-innocent.jar"
            renamed_jar = _make_cma_jar(
                tmp_path / "renamed.jar",
                loader="fabric",
                mc_range="1.21.1",
                nested_entries=[(renamed_path, fab_bytes)],
                declared_paths=[renamed_path],
            )
            for rt, allow in ((rt_path, False), (None, True)):
                with self.assertRaises(CmaError) as ctx:
                    br.verify_nested_baritone(renamed_jar, "1.21.1", "fabric", runtimes_path=rt, allow_unpinned=allow)
                self.assertEqual(ctx.exception.error_code, "baritone_runtime_mismatch")

            # Recursive JiJ inside nested Baritone JAR is rejected
            rec_bytes = _make_inner_baritone_bytes("fabric", extra_entries={"META-INF/jars/inner.jar": b"PK\x05\x06" + b"\x00" * 18})
            rec_jar = _make_cma_jar(
                tmp_path / "recursive.jar",
                loader="fabric",
                mc_range="1.21.1",
                nested_entries=[(good_path, rec_bytes)],
                declared_paths=[good_path],
            )
            with self.assertRaises(CmaError) as ctx:
                br.verify_nested_baritone(rec_jar, "1.21.1", "fabric", runtimes_path=rt_path)
            self.assertEqual(ctx.exception.error_code, "prohibited_native_or_pathfinder")

            # not-embedded opt-out passes with zero nested Baritone and fails if embedded
            opt_out_ok = _make_cma_jar(
                tmp_path / "opt-out-ok.jar",
                loader="forge",
                mc_range="[26.4]",
                nested_entries=[],
                declared_paths=[],
            )
            res_opt = br.verify_nested_baritone(opt_out_ok, "26.4", "forge", runtimes_path=rt_path)
            self.assertTrue(res_opt["verified"])
            self.assertFalse(res_opt["embedded"])
            self.assertEqual(res_opt["kind"], "not-embedded")

            forge_bar = _make_inner_baritone_bytes("forge")
            opt_out_bad = _make_cma_jar(
                tmp_path / "opt-out-bad.jar",
                loader="forge",
                mc_range="[26.4]",
                nested_entries=[("META-INF/jarjar/baritone-unoptimized-forge-1.0.jar", forge_bar)],
                declared_paths=["META-INF/jarjar/baritone-unoptimized-forge-1.0.jar"],
            )
            with self.assertRaises(CmaError) as ctx:
                br.verify_nested_baritone(opt_out_bad, "26.4", "forge", runtimes_path=rt_path)
            self.assertEqual(ctx.exception.error_code, "baritone_runtime_mismatch")

    def test_drift_checker_detects_notice_properties_patch_and_root_pin_drift(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            repo = Path(tmp) / "repo"
            (repo / "third_party" / "baritone" / "patches").mkdir(parents=True, exist_ok=True)
            (repo / "editions" / "minecraft-1.20.1" / "versions").mkdir(parents=True, exist_ok=True)

            root_sha = "1" * 64
            ed_sha = "2" * 64
            root_commit = "a" * 40
            ed_commit = "b" * 40

            (repo / "third_party" / "baritone" / "patches" / "exclude-nether-pathfinder.patch").write_text("--- a\n+++ b\n", encoding="utf-8")
            (repo / "build.gradle").write_text(f'def baritoneVersion = "1.8.6"\ndef baritoneSha256 = "{root_sha}"\n', encoding="utf-8")
            (repo / "editions" / "minecraft-1.20.1" / "versions" / "1.20.1.properties").write_text(
                "minecraft_version=1.20.1\nloaders=fabric\nbaritone_version=1.10.5+cma.src.bbbbbbb\n",
                encoding="utf-8",
            )
            (repo / "third_party" / "baritone" / "NOTICE.md").write_text(
                f"| root-1.18.2/forge | vendored | {root_commit} | {root_sha} |\n"
                f"| 1.20.1/fabric | source-build | {ed_commit} | {ed_sha} |\n",
                encoding="utf-8",
            )
            (repo / "third_party" / "baritone" / "runtimes.json").write_text(
                json.dumps(
                    {
                        "schemaVersion": 1,
                        "license": "LGPL-3.0-or-later",
                        "mavenGroup": "baritone",
                        "targets": {
                            "root-1.18.2/forge": {
                                "kind": "vendored",
                                "repo": "cabaletta/baritone",
                                "commit": root_commit,
                                "artifactId": "baritone-unoptimized-forge",
                                "version": "1.8.6",
                                "file": "baritone-unoptimized-forge-1.8.6.jar",
                                "sha256": root_sha,
                                "path": "vendor/baritone",
                            },
                            "1.20.1/fabric": {
                                "kind": "source-build",
                                "repo": "cabaletta/baritone",
                                "branch": "1.20.1",
                                "commit": ed_commit,
                                "buildRecipe": "./gradlew build",
                                "buildJdk": 17,
                                "patches": ["exclude-nether-pathfinder"],
                                "artifactId": "baritone-unoptimized-fabric",
                                "version": "1.10.5+cma.src.bbbbbbb",
                                "file": "baritone-unoptimized-fabric-1.10.5+cma.src.bbbbbbb.jar",
                                "sha256": ed_sha,
                            },
                        },
                    }
                ),
                encoding="utf-8",
            )

            self.assertEqual(_check_repo_drift(repo), [])

            # Introduce drift in versions/1.20.1.properties and NOTICE.md
            (repo / "editions" / "minecraft-1.20.1" / "versions" / "1.20.1.properties").write_text(
                "minecraft_version=1.20.1\nloaders=fabric\nbaritone_version=9.9.9\n",
                encoding="utf-8",
            )
            (repo / "third_party" / "baritone" / "NOTICE.md").write_text("empty\n", encoding="utf-8")
            issues = _check_repo_drift(repo)
            self.assertTrue(any("baritone_version=9.9.9" in i for i in issues))
            self.assertTrue(any("NOTICE.md" in i for i in issues))

    def test_build_init_script_sha256_validation_and_recipe_resolution(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            repo = tmp_path / "repo"
            shadow = tmp_path / "shadow"
            init_rel = "third_party/baritone/cma-determinize.init.gradle"
            init_file = repo / init_rel
            init_file.parent.mkdir(parents=True, exist_ok=True)
            init_content = b"// determinize\n"
            init_file.write_bytes(init_content)
            good_init_sha = br.sha256_bytes(init_content)

            rt_file = repo / "third_party" / "baritone" / "runtimes.json"
            base_doc = {
                "schemaVersion": 1,
                "license": "LGPL-3.0-or-later",
                "mavenGroup": "baritone",
                "buildInitScript": init_rel,
                "buildInitScriptSha256": good_init_sha,
                "targets": {
                    "1.20.1/fabric": {
                        "kind": "source-build",
                        "repo": "cabaletta/baritone",
                        "branch": "1.20.1",
                        "commit": "a" * 40,
                        "buildRecipe": f"./gradlew build --init-script {init_rel}",
                        "buildJdk": 17,
                        "patches": [],
                        "artifactId": "baritone-unoptimized-fabric",
                        "version": "1.10.5+cma.src.aaaaaaa",
                        "file": "baritone-unoptimized-fabric-1.10.5+cma.src.aaaaaaa.jar",
                        "sha256": "b" * 64,
                    }
                },
            }
            rt_file.write_text(json.dumps(base_doc), encoding="utf-8")

            # Valid schema + matching file passes
            self.assertEqual(br.validate_runtimes_schema(base_doc), [])
            loaded = br.load_runtimes(repo_root=repo)
            self.assertEqual(loaded["buildInitScriptSha256"], good_init_sha)

            # Schema rejects partial or malformed buildInitScript / buildInitScriptSha256
            bad_schema = dict(base_doc, buildInitScript="../escape.gradle", buildInitScriptSha256="not-hex")
            errs = br.validate_runtimes_schema(bad_schema)
            self.assertTrue(any("buildInitScript" in e for e in errs))
            self.assertTrue(any("buildInitScriptSha256" in e for e in errs))

            # Tampered init script fails closed with baritone_init_script_mismatch
            init_file.write_bytes(b"// tampered\n")
            with self.assertRaises(CmaError) as ctx:
                br.load_runtimes(repo_root=repo)
            self.assertEqual(ctx.exception.error_code, "baritone_init_script_mismatch")

            # Restore valid file and verify repo-relative & <CMA_REPO> --init-script resolution
            init_file.write_bytes(init_content)
            expected_abs = str(init_file.resolve())
            for recipe in (
                f"./gradlew build --init-script {init_rel}",
                f"./gradlew build --init-script={init_rel}",
                f"./gradlew build -I {init_rel}",
                f"./gradlew build --init-script <CMA_REPO>/{init_rel}",
            ):
                with self.subTest(recipe=recipe):
                    cmd = br._resolve_recipe_command(recipe, repo.resolve())
                    joined = " ".join(cmd)
                    self.assertIn(expected_abs, joined)

            # build_runtime_from_source dry-run resolves repo-relative --init-script
            plan = br.build_runtime_from_source(
                "1.20.1/fabric",
                repo_root=repo,
                shadow_workspace=shadow,
                dry_run=True,
            )
            self.assertTrue(plan["dryRun"])
            self.assertIn(expected_abs, plan["resolvedCommand"])

            # _find_built_baritone_jars scans both dist/ and build/
            fake_src = tmp_path / "baritone-src"
            dist_jar = fake_src / "dist" / "baritone-unoptimized-fabric-1.10.5.jar"
            dist_jar.parent.mkdir(parents=True, exist_ok=True)
            dist_jar.write_bytes(b"zip")
            found = br._find_built_baritone_jars(fake_src, "baritone-unoptimized-fabric")
            self.assertEqual(found, [dist_jar])

    def test_verify_nested_baritone_allow_unpinned_and_artifact_version_mismatch(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            forge_bytes = _make_inner_baritone_bytes("forge", marker="ver-check")
            forge_sha = br.sha256_bytes(forge_bytes)
            rt_path = tmp_path / "runtimes.json"
            rt_path.write_text(
                json.dumps(
                    {
                        "schemaVersion": 1,
                        "license": "LGPL-3.0-or-later",
                        "mavenGroup": "baritone",
                        "targets": {
                            "1.20.1/forge": {
                                "kind": "source-build",
                                "repo": "cabaletta/baritone",
                                "branch": "1.20.1",
                                "commit": "a" * 40,
                                "buildRecipe": "./gradlew build",
                                "buildJdk": 17,
                                "patches": [],
                                "artifactId": "baritone-unoptimized-forge",
                                "version": "1.10.5+cma.src.aaaaaaa",
                                "file": "baritone-unoptimized-forge-1.10.5+cma.src.aaaaaaa.jar",
                                "sha256": forge_sha,
                            }
                        },
                    }
                ),
                encoding="utf-8",
            )

            nested_path = "META-INF/jarjar/baritone-unoptimized-forge-1.10.5+cma.src.aaaaaaa.jar"
            jar_path = tmp_path / "mismatch-ver.jar"
            with zipfile.ZipFile(jar_path, "w", compression=zipfile.ZIP_DEFLATED) as zf:
                zf.writestr("META-INF/licenses/cma-GPL-3.0.txt", "GPL-3.0\n")
                zf.writestr("META-INF/licenses/baritone-LGPL-3.0-or-later.txt", "LGPL-3.0\n")
                zf.writestr(
                    "META-INF/mods.toml",
                    'modLoader="javafml"\nloaderVersion="[1,)"\n'
                    '[[mods]]\nmodId="cma"\nversion="0.3.0"\n'
                    '[[dependencies.cma]]\nmodId="forge"\nmandatory=true\nversionRange="[1,)"\n'
                    '[[dependencies.cma]]\nmodId="minecraft"\nmandatory=true\nversionRange="[1.20.1]"\n',
                )
                zf.writestr(
                    "META-INF/jarjar/metadata.json",
                    json.dumps(
                        {
                            "jars": [
                                {
                                    "path": nested_path,
                                    "version": {"range": "[1.10.5,1.10.6)", "artifactVersion": "9.9.9-wrong"},
                                }
                            ]
                        }
                    ),
                )
                zf.writestr(nested_path, forge_bytes)

            # Fail closed on artifactVersion mismatch against pinned version
            with self.assertRaises(CmaError) as ctx:
                br.verify_nested_baritone(jar_path, "1.20.1", "forge", runtimes_path=rt_path)
            self.assertEqual(ctx.exception.error_code, "baritone_metadata_mismatch")

            # Fail closed on missing artifactVersion in Forge/NeoForge metadata.json
            missing_ver_jar = tmp_path / "missing-ver.jar"
            with zipfile.ZipFile(missing_ver_jar, "w", compression=zipfile.ZIP_DEFLATED) as zf:
                zf.writestr("META-INF/licenses/cma-GPL-3.0.txt", "GPL-3.0\n")
                zf.writestr("META-INF/licenses/baritone-LGPL-3.0-or-later.txt", "LGPL-3.0\n")
                zf.writestr(
                    "META-INF/mods.toml",
                    'modLoader="javafml"\nloaderVersion="[1,)"\n'
                    '[[mods]]\nmodId="cma"\nversion="0.3.0"\n'
                    '[[dependencies.cma]]\nmodId="forge"\nmandatory=true\nversionRange="[1,)"\n'
                    '[[dependencies.cma]]\nmodId="minecraft"\nmandatory=true\nversionRange="[1.20.1]"\n',
                )
                zf.writestr("META-INF/jarjar/metadata.json", json.dumps({"jars": [{"path": nested_path}]}))
                zf.writestr(nested_path, forge_bytes)
            with self.assertRaises(CmaError) as ctx:
                br.verify_nested_baritone(missing_ver_jar, "1.20.1", "forge", runtimes_path=rt_path)
            self.assertEqual(ctx.exception.error_code, "baritone_metadata_mismatch")

            # Default allow_unpinned=False fails closed when no runtimes.json provided
            with self.assertRaises(CmaError) as ctx:
                br.verify_nested_baritone(jar_path, "1.20.1", "forge")
            self.assertEqual(ctx.exception.error_code, "baritone_runtimes_missing")

            # Succeeds when allow_unpinned=True without runtimes.json
            res = br.verify_nested_baritone(jar_path, "1.20.1", "forge", allow_unpinned=True)
            self.assertTrue(res["verified"])
            self.assertFalse(res["pinVerified"])

    def test_build_runtime_from_source_uses_verified_bundle_windows_wrapper_and_exact_sha_jar(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            repo = tmp_path / "repo"
            shadow = tmp_path / "shadow"
            cache_dir = tmp_path / "cache"
            init_rel = "third_party/baritone/cma-determinize.init.gradle"
            init_file = repo / init_rel
            init_file.parent.mkdir(parents=True, exist_ok=True)
            init_bytes = b"// init\n"
            init_file.write_bytes(init_bytes)

            good_bar_bytes = _make_inner_baritone_bytes("fabric", marker="exact-sha")
            other_bar_bytes = _make_inner_baritone_bytes("fabric", marker="wrong-sha")
            good_bar_sha = br.sha256_bytes(good_bar_bytes)

            bundle_dir = shadow / "artifacts" / "baritone-sources"
            bundle_dir.mkdir(parents=True, exist_ok=True)
            bundle_name = "baritone-1.20.1-aaaaaaa.bundle"
            bundle_path = bundle_dir / bundle_name
            bundle_bytes = b"fake-git-bundle-bytes"
            bundle_path.write_bytes(bundle_bytes)
            bundle_sha = br.sha256_bytes(bundle_bytes)

            rt_file = repo / "third_party" / "baritone" / "runtimes.json"
            rt_file.write_text(
                json.dumps(
                    {
                        "schemaVersion": 1,
                        "license": "LGPL-3.0-or-later",
                        "mavenGroup": "baritone",
                        "buildInitScript": init_rel,
                        "buildInitScriptSha256": br.sha256_bytes(init_bytes),
                        "targets": {
                            "1.20.1/fabric": {
                                "kind": "source-build",
                                "repo": "cabaletta/baritone",
                                "branch": "1.20.1",
                                "commit": "a" * 40,
                                "sourceBundleFile": bundle_name,
                                "sourceBundleSha256": bundle_sha,
                                "buildRecipe": f"./gradlew build --init-script {init_rel}",
                                "buildJdk": 17,
                                "patches": [],
                                "artifactId": "baritone-unoptimized-fabric",
                                "version": "1.10.5+cma.src.aaaaaaa",
                                "file": "baritone-unoptimized-fabric-1.10.5+cma.src.aaaaaaa.jar",
                                "sha256": good_bar_sha,
                            }
                        },
                    }
                ),
                encoding="utf-8",
            )

            recorded_cmds: list[list[str]] = []

            def fake_run(cmd, **kwargs):
                recorded_cmds.append(list(cmd))
                if cmd and cmd[0] == "git" and "clone" in cmd:
                    dest = Path(cmd[-1])
                    dest.mkdir(parents=True, exist_ok=True)
                    (dest / "gradlew.bat").write_text("@echo off\n", encoding="utf-8")
                    (dest / "gradlew").write_text("#!/bin/sh\n", encoding="utf-8")
                elif cmd and cmd[0] == "git" and "rev-parse" in cmd:
                    return mock.Mock(returncode=0, stdout=("a" * 40) + "\n", stderr="")
                elif cmd and "gradlew" in Path(cmd[0]).name.lower():
                    cwd = Path(kwargs["cwd"])
                    dist = cwd / "dist"
                    dist.mkdir(parents=True, exist_ok=True)
                    # Write two matching JARs so exact-SHA selection is exercised (alphabetically last is WRONG).
                    (dist / "baritone-unoptimized-fabric-1.10.5-a-good.jar").write_bytes(good_bar_bytes)
                    (dist / "baritone-unoptimized-fabric-1.10.5-z-wrong.jar").write_bytes(other_bar_bytes)
                return mock.Mock(returncode=0, stdout="", stderr="")

            fake_jdks = [{"major": 17, "home": str(tmp_path / "jdk17")}]
            with (
                mock.patch("subprocess.run", side_effect=fake_run),
                mock.patch("cma_cli.targets.find_jdks", return_value=fake_jdks),
            ):
                res = br.build_runtime_from_source(
                    "1.20.1/fabric",
                    repo_root=repo,
                    cache_dir=cache_dir,
                    shadow_workspace=shadow,
                    dry_run=False,
                )

            self.assertFalse(res["dryRun"])
            self.assertEqual(res["sha256"], good_bar_sha)
            # Cloned from the verified local bundle rather than GitHub URL
            clone_cmds = [c for c in recorded_cmds if c[:2] == ["git", "clone"]]
            self.assertEqual(len(clone_cmds), 1)
            self.assertIn(str(bundle_path.resolve()), clone_cmds[0])
            # Rewrote leading ./gradlew to platform wrapper path
            gradle_cmds = [c for c in recorded_cmds if "gradlew" in Path(c[0]).name.lower()]
            self.assertEqual(len(gradle_cmds), 1)
            expected_wrapper = "gradlew.bat" if os.name == "nt" else "gradlew"
            self.assertEqual(Path(gradle_cmds[0][0]).name, expected_wrapper)
            self.assertTrue(Path(gradle_cmds[0][0]).is_absolute())

            # Tampered durable source bundle must fail closed with baritone_source_bundle_mismatch
            bundle_path.write_bytes(b"corrupted-bundle")
            with (
                mock.patch("subprocess.run", side_effect=fake_run),
                mock.patch("cma_cli.targets.find_jdks", return_value=fake_jdks),
                self.assertRaises(CmaError) as ctx,
            ):
                br.build_runtime_from_source(
                    "1.20.1/fabric",
                    repo_root=repo,
                    cache_dir=cache_dir,
                    shadow_workspace=shadow,
                    dry_run=False,
                )
            self.assertEqual(ctx.exception.error_code, "baritone_bundle_mismatch")

    def test_real_repo_runtimes_manifest_and_pins(self) -> None:
        runtimes_file = REPO_ROOT / "third_party" / "baritone" / "runtimes.json"
        if not runtimes_file.is_file():
            self.skipTest("third_party/baritone/runtimes.json not yet present in this worktree")
        issues = _check_repo_manifest_and_pins(REPO_ROOT)
        self.assertEqual(issues, [], msg="\n".join(issues))

    def test_real_repo_notice_drift_once_m7_updated(self) -> None:
        runtimes_file = REPO_ROOT / "third_party" / "baritone" / "runtimes.json"
        if not runtimes_file.is_file():
            self.skipTest("third_party/baritone/runtimes.json not yet present in this worktree")
        notice_path = REPO_ROOT / "third_party" / "baritone" / "NOTICE.md"
        notice_text = notice_path.read_text(encoding="utf-8") if notice_path.is_file() else ""
        if "runtimes.json" not in notice_text and "26.3" not in notice_text:
            self.skipTest("third_party/baritone/NOTICE.md multi-edition table not yet updated (M7)")
        issues = _check_notice_drift(REPO_ROOT)
        self.assertEqual(issues, [], msg="\n".join(issues))


if __name__ == "__main__":
    unittest.main()
