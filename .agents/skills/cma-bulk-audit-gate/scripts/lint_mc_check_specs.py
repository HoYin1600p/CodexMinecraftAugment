#!/usr/bin/env python3
"""Mod-agnostic static pre-flight linter for CMA mc-check bulk spec suites.

Checks specs BEFORE launching any Minecraft client:
  1. Valid JSON & required steps structure
  2. Minecraft chat/command length cap (<= 240 chars)
  3. CMA Root (1.18.2 Forge) vs Edition response-path traps
  4. Cross-version MC command/NBT pitfalls (26.x gamerules, 1.21.5+ offhand)
  5. scriptExpect file existence & Python syntax (ast.parse, no __pycache__)
  6. Optional mod JAR registry ID check (--jar + --namespace)
  7. Duplicate check name detection
  8. Optional Invoke-McCheck.ps1 -WhatIf schema & variable expansion check

Exit code 0 if no errors (warnings allowed unless --strict); 1 if errors found.
"""
from __future__ import annotations

import argparse
import ast
import json
import re
import subprocess
import sys
import zipfile
from pathlib import Path
from typing import Any, Dict, List, Optional, Set, Tuple

MAX_CMD_LEN = 240

LEGACY_GAMERULES = (
    "doDaylightCycle",
    "doWeatherCycle",
    "doMobSpawning",
    "mobGriefing",
    "randomTickSpeed",
)

NS_ID_RE = re.compile(r"\b([a-z0-9_.-]+):([a-z0-9_./-]+)\b")


def load_jar_ids(jar_path: Path, namespace: str) -> Set[str]:
    """Extract known block/item/model IDs for namespace from a mod JAR."""
    ids: Set[str] = set()
    prefixes = (
        f"assets/{namespace}/blockstates/",
        f"assets/{namespace}/models/item/",
        f"assets/{namespace}/models/block/",
        f"assets/{namespace}/items/",
    )
    with zipfile.ZipFile(jar_path, "r") as zf:
        for name in zf.namelist():
            if not name.endswith(".json"):
                continue
            for pref in prefixes:
                if name.startswith(pref):
                    stem = name[len(pref) : -len(".json")]
                    if "/" not in stem:
                        ids.add(f"{namespace}:{stem}")
    return ids


def detect_mc_version_hint(spec_path: Path, spec: Dict[str, Any]) -> str:
    """Best-effort Minecraft version detection from spec vars/instance/path."""
    vars_map = spec.get("vars") or {}
    for k in ("mc", "mcVersion", "minecraft"):
        if vars_map.get(k):
            return str(vars_map[k])
    text = f"{spec_path.as_posix()} {spec.get('instance', '')}"
    m = re.search(r"(?<![0-9.])(1\.\d+(?:\.\d+)?|26\.\d+(?:\.\d+)?)(?![0-9.])", text)
    return m.group(1) if m else ""


def is_26x(mc_ver: str) -> bool:
    return mc_ver.startswith("26.")


def is_1215_plus(mc_ver: str) -> bool:
    if is_26x(mc_ver):
        return True
    m = re.match(r"^1\.(\d+)(?:\.(\d+))?", mc_ver)
    if not m:
        return False
    minor = int(m.group(1))
    patch = int(m.group(2) or 0)
    return minor > 21 or (minor == 21 and patch >= 5)


def iter_steps(steps: List[Any], prefix: str = "steps"):
    for idx, step in enumerate(steps):
        loc = f"{prefix}[{idx}]"
        yield loc, step
        if not isinstance(step, dict):
            continue
        for nest_key in ("repeat", "forEach"):
            block = step.get(nest_key)
            if isinstance(block, dict) and isinstance(block.get("steps"), list):
                yield from iter_steps(block["steps"], f"{loc}.{nest_key}.steps")
        for holder in ("check", "checkData", "action"):
            sub = step.get(holder)
            if isinstance(sub, dict) and isinstance(sub.get("onFail"), list):
                yield from iter_steps(sub["onFail"], f"{loc}.{holder}.onFail")


def lint_spec(
    spec_path: Path,
    namespace: Optional[str] = None,
    known_ids: Optional[Set[str]] = None,
    compiled_scripts: Optional[Set[Path]] = None,
) -> Tuple[List[str], List[str]]:
    errors: List[str] = []
    warnings: List[str] = []

    try:
        spec = json.loads(spec_path.read_text(encoding="utf-8"))
    except Exception as exc:
        return [f"{spec_path.name}: invalid JSON ({exc})"], []

    if not isinstance(spec, dict):
        return [f"{spec_path.name}: top-level JSON must be an object"], []

    mc_ver = detect_mc_version_hint(spec_path, spec)
    check_names: Set[str] = set()

    def check_command(cmd_text: str, loc: str) -> None:
        if not isinstance(cmd_text, str):
            errors.append(f"{spec_path.name}:{loc}: command is not a string")
            return
        stripped = cmd_text.strip()
        if len(stripped) > MAX_CMD_LEN:
            errors.append(
                f"{spec_path.name}:{loc}: command length {len(stripped)} > {MAX_CMD_LEN} chars: {stripped[:70]}..."
            )
        if is_26x(mc_ver):
            for rule in LEGACY_GAMERULES:
                if re.search(rf"\bgamerule\s+{rule}\b", stripped):
                    errors.append(
                        f"{spec_path.name}:{loc}: legacy gamerule '{rule}' used on MC {mc_ver} (renamed in 26.x)"
                    )
        if is_1215_plus(mc_ver) and re.search(r"Inventory\[\{Slot:-106b\}\]", stripped):
            errors.append(
                f"{spec_path.name}:{loc}: offhand moved to equipment.offhand on MC {mc_ver}; Inventory[{{Slot:-106b}}] fails"
            )
        if namespace and known_ids:
            for ns, path_id in NS_ID_RE.findall(stripped):
                if ns != namespace:
                    continue
                full = f"{ns}:{path_id}"
                # Skip tag/recipe/advancement/sound-style slash/dot paths
                if "/" in path_id or "." in path_id:
                    continue
                if full not in known_ids:
                    warnings.append(
                        f"{spec_path.name}:{loc}: id '{full}' not found in JAR blockstates/item models"
                    )

    # Setup commands
    setup = spec.get("setup") or []
    if isinstance(setup, list):
        for i, cmd in enumerate(setup):
            check_command(cmd, f"setup[{i}]")

    steps = spec.get("steps")
    if not isinstance(steps, list):
        errors.append(f"{spec_path.name}: missing or non-list 'steps'")
        return errors, warnings

    for loc, step in iter_steps(steps):
        if not isinstance(step, dict):
            errors.append(f"{spec_path.name}:{loc}: step must be an object")
            continue

        if "cmd" in step:
            check_command(step["cmd"], f"{loc}.cmd")
        if "tp" in step:
            check_command(f"tp @s {step['tp']}", f"{loc}.tp")

        if "check" in step and isinstance(step["check"], dict):
            chk = step["check"]
            cname = chk.get("name")
            if cname:
                if cname in check_names:
                    warnings.append(f"{spec_path.name}:{loc}: duplicate check name '{cname}'")
                check_names.add(cname)
            if "execute" in chk:
                check_command(f"execute {chk['execute']}", f"{loc}.check.execute")

        if "checkData" in step and isinstance(step["checkData"], dict):
            cd = step["checkData"]
            cname = cd.get("name")
            if cname:
                if cname in check_names:
                    warnings.append(f"{spec_path.name}:{loc}: duplicate check name '{cname}'")
                check_names.add(cname)
            if "command" in cd:
                check_command(cd["command"], f"{loc}.checkData.command")

        if "capture" in step and isinstance(step["capture"], dict):
            cap = step["capture"]
            cap_name = str(cap.get("name") or "")
            if cap_name.lower().endswith(".png"):
                warnings.append(
                    f"{spec_path.name}:{loc}: capture.name '{cap_name}' ends with .png; CMA writes .jpg files"
                )

        if "action" in step and isinstance(step["action"], dict):
            act = step["action"]
            aid = str(act.get("id") or "")
            cname = act.get("name")
            if cname:
                if cname in check_names:
                    warnings.append(f"{spec_path.name}:{loc}: duplicate check name '{cname}'")
                check_names.add(cname)

            if "onFail" in act:
                errors.append(
                    f"{spec_path.name}:{loc}: 'onFail' is invalid on 'action' steps (allowed only on 'check' and 'checkData' per mc-check.schema.json)"
                )

            act_args = act.get("args") if isinstance(act.get("args"), dict) else {}
            if aid == "world.use.block" and "settleTicks" in act_args:
                errors.append(
                    f"{spec_path.name}:{loc}: 'settleTicks' is forbidden on 'world.use.block'"
                )
            if aid == "world.pick_block" and "includeData" in act_args:
                errors.append(
                    f"{spec_path.name}:{loc}: use 'control', not 'includeData', on 'world.pick_block'"
                )
            loader_hint = str((spec.get("vars") or {}).get("loader") or "").lower()
            is_edition_target = (mc_ver and mc_ver != "1.18.2") or loader_hint == "fabric"
            if aid == "inventory.inspect" and "compact" in act_args and is_edition_target:
                errors.append(
                    f"{spec_path.name}:{loc}: 'inventory.inspect' rejects 'compact' with HTTP 400 on CMA editions (pass {{}})"
                )

            # CMA Root vs Edition response-path trap checks
            for exp in act.get("expect") or []:
                if not isinstance(exp, dict):
                    continue
                if "eq" in exp:
                    errors.append(
                        f"{spec_path.name}:{loc}: invalid expect operator 'eq' — use 'equals'"
                    )
                p = str(exp.get("path") or "")
                if "blockEntitySnbt" in p:
                    errors.append(
                        f"{spec_path.name}:{loc}: invalid CMA path '{p}' — use 'data.blockEntity' (SNBT string)"
                    )
                if p in ("data.matchesFound", "data.matched"):
                    errors.append(
                        f"{spec_path.name}:{loc}: non-portable path '{p}' (root=matchesFound, editions=matched) — assert on 'data.blocks' with count"
                    )
                if aid == "screen.inspect" and p in ("data.screen.className", "data.class", "data.screen.title", "data.title"):
                    warnings.append(
                        f"{spec_path.name}:{loc}: '{p}' differs between CMA root 1.18.2 and editions; prefer scriptExpect with cma_check_common.py for multi-version specs"
                    )
                if aid == "inventory.inspect" and (p.startswith("data.inventory.slots") or p.startswith("data.slots")):
                    warnings.append(
                        f"{spec_path.name}:{loc}: '{p}' differs between CMA root 1.18.2 and editions; prefer scriptExpect with cma_check_common.py for multi-version specs"
                    )

            # scriptExpect existence & syntax (in-memory ast.parse; never writes __pycache__)
            se = act.get("scriptExpect")
            if isinstance(se, str) and se.strip():
                se_path = Path(se)
                if not se_path.is_absolute():
                    se_path = (spec_path.parent / se_path).resolve()
                if not se_path.is_file():
                    errors.append(f"{spec_path.name}:{loc}: scriptExpect file not found: {se}")
                elif compiled_scripts is not None and se_path not in compiled_scripts:
                    try:
                        ast.parse(se_path.read_text(encoding="utf-8-sig"), filename=str(se_path))
                        compiled_scripts.add(se_path)
                    except (SyntaxError, UnicodeDecodeError, OSError) as exc:
                        errors.append(f"{spec_path.name}:{loc}: scriptExpect syntax error in {se}: {exc}")

            # Capture filename assumption check
            if aid == "observe.capture":
                args = act.get("args") or {}
                cap_name = str(args.get("name") or "")
                if cap_name.lower().endswith(".png"):
                    warnings.append(
                        f"{spec_path.name}:{loc}: observe.capture name '{cap_name}' ends with .png; CMA writes .jpg files"
                    )
                cap_reason = str(args.get("reason") or "")
                if cap_reason.lower().endswith(".png"):
                    warnings.append(
                        f"{spec_path.name}:{loc}: observe.capture reason '{cap_reason}' ends with .png; CMA writes .jpg files"
                    )

    return errors, warnings


def resolve_cma_repo(explicit: str = "") -> Optional[Path]:
    """Resolve and validate a CMA checkout root containing scripts/cma-instance.ps1."""
    if explicit:
        candidate = Path(explicit).resolve()
        if (candidate / "scripts" / "cma-instance.ps1").is_file():
            return candidate
        return None
    resolved_file = Path(__file__).resolve()
    if len(resolved_file.parents) > 4:
        bundled = resolved_file.parents[4]
        if (bundled / "scripts" / "cma-instance.ps1").is_file():
            return bundled
    cwd = Path.cwd().resolve()
    if (cwd / "scripts" / "cma-instance.ps1").is_file():
        return cwd
    return None


def run_whatif(
    spec_path: Path,
    mc_check_script: Path,
    instance: Optional[str],
    cma_repo: Optional[Path] = None,
) -> Optional[str]:
    cmd = ["pwsh", "-NoProfile", "-File", str(mc_check_script), "-Spec", str(spec_path), "-WhatIf"]
    if cma_repo:
        cmd.extend(["-CmaRepo", str(cma_repo)])
    if instance:
        cmd.extend(["-Instance", instance])
    proc = subprocess.run(cmd, capture_output=True, text=True, check=False)
    if proc.returncode != 0:
        snippet = (proc.stdout + "\n" + proc.stderr).strip()[-400:]
        return f"{spec_path.name}: Invoke-McCheck -WhatIf failed (exit {proc.returncode}): {snippet}"
    return None


def main() -> int:
    ap = argparse.ArgumentParser(description="Static pre-flight linter for CMA mc-check specs.")
    ap.add_argument("--specs-dir", required=True, help="Directory containing spec JSON files (searched recursively).")
    ap.add_argument("--pattern", default="*.json", help="Glob pattern for spec files (default: *.json).")
    ap.add_argument("--namespace", default="", help="Optional mod namespace for registry ID checks.")
    ap.add_argument("--jar", default="", help="Optional mod JAR path for registry ID verification.")
    ap.add_argument("--whatif", action="store_true", help="Also run Invoke-McCheck.ps1 -WhatIf on each spec.")
    ap.add_argument("--mc-check", default="", help="Path to Invoke-McCheck.ps1 (used with --whatif).")
    ap.add_argument(
        "--cma-repo",
        default="",
        help="Optional CMA repository root passed as -CmaRepo to Invoke-McCheck.ps1 -WhatIf (auto-resolved when omitted).",
    )
    ap.add_argument("--instance", default="", help="Optional -Instance override for -WhatIf.")
    ap.add_argument("--strict", action="store_true", help="Treat warnings as errors.")
    ap.add_argument("--json", action="store_true", help="Emit machine-readable JSON summary.")
    args = ap.parse_args()

    cma_repo = resolve_cma_repo(args.cma_repo)
    if args.cma_repo and not cma_repo:
        print(
            f"ERROR: invalid --cma-repo '{args.cma_repo}' (scripts/cma-instance.ps1 not found).",
            file=sys.stderr,
        )
        return 2

    specs_dir = Path(args.specs_dir).resolve()
    if not specs_dir.exists():
        print(f"ERROR: specs directory not found: {specs_dir}", file=sys.stderr)
        return 2

    spec_files = sorted(
        p for p in specs_dir.rglob(args.pattern)
        if p.is_file() and p.name not in ("targets.json", "queue.json", "manifest.json", "target_summary.json", "last-run.json")
    )
    if not spec_files:
        print(f"ERROR: no spec files matching '{args.pattern}' under {specs_dir}", file=sys.stderr)
        return 2

    all_errors: List[str] = []
    all_warnings: List[str] = []
    compiled_scripts: Set[Path] = set()

    known_ids: Optional[Set[str]] = None
    if args.jar and not args.namespace:
        all_warnings.append("--jar was passed without --namespace; skipping JAR registry ID checks")
    elif args.jar and args.namespace:
        jar_path = Path(args.jar)
        if not jar_path.is_file():
            print(f"ERROR: JAR not found: {jar_path}", file=sys.stderr)
            return 2
        known_ids = load_jar_ids(jar_path, args.namespace)

    mc_check_script: Optional[Path] = None
    if args.whatif:
        if not cma_repo:
            print(
                "ERROR: --whatif requires a resolvable CMA repository root so Invoke-McCheck.ps1 cannot fall back to another checkout. Pass --cma-repo <path>.",
                file=sys.stderr,
            )
            return 2
        if args.mc_check:
            mc_check_script = Path(args.mc_check)
        else:
            import os
            repos = os.environ.get("REPOS", "")
            if repos:
                mc_check_script = Path(repos) / "claude-skills" / "tools" / "mc-check" / "Invoke-McCheck.ps1"
            elif cma_repo:
                mc_check_script = cma_repo.parent / "claude-skills" / "tools" / "mc-check" / "Invoke-McCheck.ps1"
        if not mc_check_script or not mc_check_script.is_file():
            print("ERROR: --whatif requested but Invoke-McCheck.ps1 not found (pass --mc-check).", file=sys.stderr)
            return 2

    for sp in spec_files:
        errs, warns = lint_spec(sp, args.namespace or None, known_ids, compiled_scripts)
        all_errors.extend(errs)
        all_warnings.extend(warns)
        if args.whatif and not errs and mc_check_script:
            wi_err = run_whatif(sp, mc_check_script, args.instance or None, cma_repo=cma_repo)
            if wi_err:
                all_errors.append(wi_err)

    passed = (len(all_errors) == 0) and (not args.strict or len(all_warnings) == 0)
    if args.json:
        print(json.dumps({
            "ok": passed,
            "specsChecked": len(spec_files),
            "errorCount": len(all_errors),
            "warningCount": len(all_warnings),
            "errors": all_errors,
            "warnings": all_warnings,
        }, indent=2))
    else:
        print(f"lint_mc_check_specs: checked {len(spec_files)} spec(s) -> {len(all_errors)} error(s), {len(all_warnings)} warning(s)")
        for e in all_errors:
            print(f"  ERROR: {e}")
        for w in all_warnings:
            print(f"  WARN:  {w}")

    return 0 if passed else 1


if __name__ == "__main__":
    sys.exit(main())
