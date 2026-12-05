#!/usr/bin/env python3
"""Verify that every scripts/... reference from kept repo trees resolves to a kept file.

Scans tools/, tests/, .githooks/, .github/, .agents/skills/, .claude/skills/,
and kept files under scripts/ for direct `scripts/...` path references,
PowerShell `$PSScriptRoot` relative joins inside `scripts/`, multi-argument
`Join-Path ... 'scripts' '<file>'`, and `Get-McCmaScript ... '<file>'` calls.

Use `--retired` or `--retired-file` to simulate retiring a set of scripts before
deleting them (e.g. during Phase 2/3 migration).
"""

from __future__ import annotations

import argparse
import json
import os
import posixpath
import re
import sys
from dataclasses import dataclass
from pathlib import Path

DEFAULT_SCAN_ROOTS = (
    "tools",
    "tests",
    ".githooks",
    ".github",
    ".agents/skills",
    ".claude/skills",
    "scripts",
)

TEXT_EXTENSIONS = frozenset(
    {
        "",
        ".bat",
        ".cmd",
        ".json",
        ".md",
        ".ps1",
        ".psd1",
        ".psm1",
        ".py",
        ".sh",
        ".txt",
        ".yaml",
        ".yml",
    }
)

FILE_EXTENSIONS = frozenset(
    {
        ".bat",
        ".cmd",
        ".json",
        ".ps1",
        ".psd1",
        ".psm1",
        ".py",
        ".sh",
        ".yaml",
        ".yml",
    }
)

KNOWN_EXTENSIONLESS_SCRIPTS = frozenset({"scripts/agent/cma"})

SKIP_DIR_NAMES = frozenset({".git", ".gradle", "__pycache__", "build", "node_modules", ".venv"})

# Direct `scripts/<path>` references (forward or backslash).
DIRECT_SCRIPTS_RE = re.compile(
    r"(?<![A-Za-z0-9_./\\-])scripts[/\\](?:[A-Za-z0-9_.-]+[/\\])*[A-Za-z0-9_.-]+"
)

# PowerShell `Join-Path $PSScriptRoot '<rel>'` or `Join-Path $PSScriptRoot '..' '<rel>'`
PSSCRIPTROOT_JOIN_RE = re.compile(
    r"Join-Path\s+\$PSScriptRoot\s+['\"]([^'\"]+)['\"](?:\s+['\"]([^'\"]+)['\"])?",
    re.IGNORECASE,
)

# PowerShell `Join-Path (Join-Path $PSScriptRoot '..') '<rel>'`
PSSCRIPTROOT_NESTED_JOIN_RE = re.compile(
    r"Join-Path\s+\(\s*Join-Path\s+\$PSScriptRoot\s+['\"]([^'\"]+)['\"]\s*\)\s+['\"]([^'\"]+)['\"]",
    re.IGNORECASE,
)

# PowerShell `Join-Path <base> 'scripts' '<subpath>'` (or Join-Path (Join-Path <base> 'scripts') '<subpath>')
JOIN_SCRIPTS_TWO_ARG_RE = re.compile(
    r"Join-Path\s+(?:\([^)]+\)|\$[A-Za-z0-9_.:]+)\s+['\"]scripts['\"]\s+['\"]([^'\"]+)['\"]",
    re.IGNORECASE,
)

# tools/mc-check helper: `Get-McCmaScript $Ctx '<name>'`
GET_MC_CMA_SCRIPT_RE = re.compile(
    r"Get-McCmaScript\s+\S+\s+['\"]([^'\"]+)['\"]",
    re.IGNORECASE,
)


@dataclass(frozen=True)
class Reference:
    source: str
    line: int
    target: str
    kind: str
    raw: str


def normalize_rel(path_str: str) -> str:
    cleaned = path_str.strip().replace("\\", "/")
    while cleaned.startswith("./"):
        cleaned = cleaned[2:]
    cleaned = posixpath.normpath(cleaned)
    return "" if cleaned == "." else cleaned


def normalize_retired_entry(entry: str) -> str:
    norm = normalize_rel(entry)
    if not norm:
        return ""
    if not norm.startswith("scripts/") and not norm.startswith(".") and "/" not in norm:
        return f"scripts/{norm}"
    return norm


def skill_root_for(rel_source: str) -> str | None:
    parts = rel_source.split("/")
    if len(parts) >= 4 and parts[0] in (".agents", ".claude") and parts[1] == "skills":
        return "/".join(parts[:3])
    return None


def resolve_sibling_skill_targets(
    repo: Path,
    host_dir: str,
    candidate: str,
    retired: set[str],
) -> list[str]:
    """Find matching `<host_dir>/skills/<skill>/<candidate>` files (including retired ones)."""
    skills_dir = repo / host_dir / "skills"
    matches: list[str] = []
    if skills_dir.is_dir():
        for skill in sorted(skills_dir.iterdir()):
            if not skill.is_dir():
                continue
            rel = normalize_rel(f"{host_dir}/skills/{skill.name}/{candidate}")
            if (repo / rel).is_file() or rel in retired:
                matches.append(rel)
    for item in sorted(retired):
        if item.startswith(f"{host_dir}/skills/") and item.endswith(f"/{candidate}") and item not in matches:
            matches.append(item)
    return matches


def looks_like_script_file(rel_target: str, retired: set[str]) -> bool:
    if rel_target in retired or rel_target in KNOWN_EXTENSIONLESS_SCRIPTS:
        return True
    suffix = Path(rel_target).suffix.lower()
    return suffix in FILE_EXTENSIONS


def iter_scan_files(repo: Path, scan_roots: tuple[str, ...], retired: set[str]) -> list[Path]:
    files: list[Path] = []
    seen: set[Path] = set()
    for root_rel in scan_roots:
        root_path = repo / root_rel
        if not root_path.exists():
            continue
        if root_path.is_file():
            rel = root_path.relative_to(repo).as_posix()
            if rel not in retired and root_path not in seen:
                seen.add(root_path)
                files.append(root_path)
            continue
        for dirpath, dirnames, filenames in os.walk(root_path):
            dirnames[:] = sorted(d for d in dirnames if d not in SKIP_DIR_NAMES)
            for fname in sorted(filenames):
                fpath = Path(dirpath) / fname
                if fpath.suffix.lower() not in TEXT_EXTENSIONS:
                    continue
                rel = fpath.relative_to(repo).as_posix()
                if rel in retired:
                    continue
                if fpath not in seen:
                    seen.add(fpath)
                    files.append(fpath)
    return files


def extract_references(repo: Path, file_path: Path, retired: set[str]) -> list[Reference]:
    rel_source = file_path.relative_to(repo).as_posix()
    if rel_source == "scripts/tests/check_shim_reachability.py":
        return []
    try:
        text = file_path.read_text(encoding="utf-8", errors="replace")
    except OSError:
        return []

    found: list[Reference] = []
    seen_line_targets: set[tuple[int, str]] = set()
    src_skill_root = skill_root_for(rel_source)
    is_under_scripts = rel_source.startswith("scripts/")
    src_dir_rel = posixpath.dirname(rel_source)

    def record(line_no: int, target: str, kind: str, raw: str) -> None:
        norm = normalize_rel(target)
        if not norm or norm.startswith(".."):
            return
        key = (line_no, norm)
        if key in seen_line_targets:
            return
        seen_line_targets.add(key)
        found.append(Reference(source=rel_source, line=line_no, target=norm, kind=kind, raw=raw))

    for line_no, line in enumerate(text.splitlines(), start=1):
        # 1. Explicit scripts/... references
        for match in DIRECT_SCRIPTS_RE.finditer(line):
            raw = match.group(0)
            candidate = normalize_rel(raw)
            if not candidate:
                continue
            # If inside a skill directory, check skill-local scripts/ first, then sibling skills in the same host tree.
            if src_skill_root is not None:
                skill_candidate = normalize_rel(f"{src_skill_root}/{candidate}")
                if (repo / skill_candidate).is_file() or skill_candidate in retired:
                    record(line_no, skill_candidate, "skill-relative", raw)
                    continue
                host_dir = src_skill_root.split("/", 1)[0]
                sibling_matches = resolve_sibling_skill_targets(repo, host_dir, candidate, retired)
                if sibling_matches:
                    for sibling_target in sibling_matches:
                        record(line_no, sibling_target, "skill-sibling", raw)
                    continue
            # Installed-skill tests (e.g. `Join-Path $firstInstall.destination 'scripts\Start-CmaWork.ps1'`
            # or `Join-Path $claudeDest 'scripts\Start-CmaWork.ps1'`) refer to skill-embedded scripts.
            if not (repo / candidate).is_file() and candidate not in retired and re.search(
                r"destination|dest\b|skill|claude|codex", line, re.IGNORECASE
            ):
                preferred_host = ".claude" if re.search(r"claude", line, re.IGNORECASE) else ".agents"
                fallback_host = ".agents" if preferred_host == ".claude" else ".claude"
                skill_targets = resolve_sibling_skill_targets(repo, preferred_host, candidate, retired)
                if not skill_targets:
                    skill_targets = resolve_sibling_skill_targets(repo, fallback_host, candidate, retired)
                if skill_targets:
                    for skill_target in skill_targets:
                        record(line_no, skill_target, "installed-skill", raw)
                    continue
            # Skip directory-only mentions (e.g. `scripts/agent`, `scripts/tests`) unless explicitly retired.
            if (repo / candidate).is_dir() and candidate not in retired:
                continue
            if not looks_like_script_file(candidate, retired):
                continue
            record(line_no, candidate, "direct", raw)

        # 2. Relative $PSScriptRoot joins inside scripts/
        if is_under_scripts:
            for match in PSSCRIPTROOT_NESTED_JOIN_RE.finditer(line):
                part1 = match.group(1).replace("\\", "/")
                part2 = match.group(2).replace("\\", "/")
                joined = normalize_rel(posixpath.join(src_dir_rel, part1, part2))
                if joined.startswith("scripts/") and looks_like_script_file(joined, retired):
                    record(line_no, joined, "psscriptroot-nested", match.group(0))

            for match in PSSCRIPTROOT_JOIN_RE.finditer(line):
                part1 = match.group(1).replace("\\", "/")
                part2 = match.group(2).replace("\\", "/") if match.group(2) else None
                joined = normalize_rel(
                    posixpath.join(src_dir_rel, part1, part2) if part2 else posixpath.join(src_dir_rel, part1)
                )
                if joined.startswith("scripts/") and looks_like_script_file(joined, retired):
                    record(line_no, joined, "psscriptroot", match.group(0))

        # 3. Join-Path <base> 'scripts' '<subpath>'
        for match in JOIN_SCRIPTS_TWO_ARG_RE.finditer(line):
            sub = match.group(1).replace("\\", "/")
            joined = normalize_rel(posixpath.join("scripts", sub))
            if looks_like_script_file(joined, retired):
                record(line_no, joined, "join-path-scripts", match.group(0))

        # 4. Get-McCmaScript $Ctx '<name>'
        for match in GET_MC_CMA_SCRIPT_RE.finditer(line):
            sub = match.group(1).replace("\\", "/")
            joined = normalize_rel(posixpath.join("scripts", sub))
            if looks_like_script_file(joined, retired):
                record(line_no, joined, "mc-check-helper", match.group(0))

    return found


def load_retired(retired_args: list[str], retired_files: list[str]) -> set[str]:
    retired: set[str] = set()
    for raw in retired_args:
        for item in raw.split(","):
            norm = normalize_retired_entry(item)
            if norm:
                retired.add(norm)
    for file_arg in retired_files:
        path = Path(file_arg)
        for line in path.read_text(encoding="utf-8").splitlines():
            stripped = line.split("#", 1)[0].strip()
            norm = normalize_retired_entry(stripped)
            if norm:
                retired.add(norm)
    return retired


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description="Verify zero dangling or retired scripts/... references across kept CMA files."
    )
    parser.add_argument(
        "--repo",
        type=Path,
        default=Path(__file__).resolve().parents[2],
        help="Repository root directory (defaults to repo containing this script).",
    )
    parser.add_argument(
        "--retired",
        action="append",
        default=[],
        help="Comma-separated or repeatable repo-relative paths planned for retirement.",
    )
    parser.add_argument(
        "--retired-file",
        action="append",
        default=[],
        help="Path to a newline-delimited file listing repo-relative paths planned for retirement.",
    )
    parser.add_argument(
        "--extra-root",
        action="append",
        default=[],
        help="Additional repo-relative file or directory root to scan.",
    )
    parser.add_argument(
        "--list-refs",
        action="store_true",
        help="Print every resolved reference in text mode.",
    )
    parser.add_argument(
        "--json",
        action="store_true",
        help="Emit machine-readable JSON summary.",
    )
    args = parser.parse_args(argv)

    repo = args.repo.resolve()
    retired = load_retired(args.retired, args.retired_file)
    scan_roots = DEFAULT_SCAN_ROOTS + tuple(normalize_rel(r) for r in args.extra_root if normalize_rel(r))
    files = iter_scan_files(repo, scan_roots, retired)

    all_refs: list[Reference] = []
    for fpath in files:
        all_refs.extend(extract_references(repo, fpath, retired))

    dangling: list[dict[str, object]] = []
    for ref in all_refs:
        target_path = repo / ref.target
        if ref.target in retired:
            reason = "retired"
        elif not target_path.is_file():
            reason = "missing"
        else:
            continue
        dangling.append(
            {
                "source": ref.source,
                "line": ref.line,
                "target": ref.target,
                "kind": ref.kind,
                "reason": reason,
                "raw": ref.raw,
            }
        )

    ok = len(dangling) == 0
    if args.json:
        payload = {
            "ok": ok,
            "repo": str(repo),
            "scannedFiles": len(files),
            "referencesChecked": len(all_refs),
            "retired": sorted(retired),
            "danglingCount": len(dangling),
            "dangling": dangling,
        }
        print(json.dumps(payload, indent=2))
        return 0 if ok else 1

    if args.list_refs:
        for ref in all_refs:
            print(f"REF  {ref.source}:{ref.line} -> {ref.target} ({ref.kind})")

    if ok:
        print(
            f"OK: scanned {len(files)} files, checked {len(all_refs)} script references "
            f"(retired={len(retired)}), 0 dangling."
        )
        return 0

    print(
        f"FAIL: found {len(dangling)} dangling/retired script reference(s) "
        f"across {len(files)} scanned files:",
        file=sys.stderr,
    )
    for item in dangling:
        print(
            f"  [{item['reason']}] {item['source']}:{item['line']} -> {item['target']} "
            f"({item['kind']}: {item['raw']})",
            file=sys.stderr,
        )
    return 1


if __name__ == "__main__":
    raise SystemExit(main())
