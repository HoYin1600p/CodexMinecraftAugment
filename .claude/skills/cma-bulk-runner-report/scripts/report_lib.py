#!/usr/bin/env python3
"""Reusable, privacy-sanitized multi-version report generator for CMA bulk test runs.

Reads Invoke-BulkTarget / mc-check outputs (`runs/<target>/<batch>/last-run.json`),
sanitizes local user paths to `<USER_HOME>`, copies failure screenshots (preserving
actual `.jpg`/`.png` extensions), writes per-target `report.md` and cross-version
`SUMMARY.md`, and optionally diffs against a baseline `results_summary.json`.

Usage:
    python -B report_lib.py --runs-dir <runs> --out-dir <results> [--targets-json targets.json] [--baseline prev.json]
"""
from __future__ import annotations

import argparse
import json
import re
import shutil
import sys
from pathlib import Path
from typing import Any, Dict, List, Optional, Tuple


def sanitize_text(text: str, extra_redactions: Optional[List[str]] = None) -> str:
    """Redact local user-home paths (Windows & POSIX) from report strings."""
    if not text:
        return ""
    home = Path.home()
    candidates = [str(home), str(home).replace("\\", "/"), str(home).replace("/", "\\")]
    if extra_redactions:
        candidates.extend(extra_redactions)
    out = text
    for c in sorted({x for x in candidates if x}, key=len, reverse=True):
        out = re.sub(re.escape(c), "<USER_HOME>", out, flags=re.IGNORECASE)
    return out


def slugify(name: str) -> str:
    return re.sub(r"[^A-Za-z0-9_.-]+", "_", name).strip("_")[:80] or "check"


def md_cell(text: str, max_len: int = 180) -> str:
    """Normalize line endings, truncate safely, and escape Markdown table pipes."""
    cleaned = text.replace("\r\n", " ").replace("\r", " ").replace("\n", " ")
    if len(cleaned) > max_len:
        cleaned = cleaned[:max_len]
    return cleaned.replace("|", "\\|")


def safe_load_json(path: Path) -> Optional[Any]:
    """Read and parse a JSON file safely, returning None on I/O or decode errors."""
    try:
        return json.loads(path.read_text(encoding="utf-8-sig"))
    except (OSError, UnicodeDecodeError, json.JSONDecodeError) as exc:
        print(f"report_lib: WARN: failed to parse JSON {path}: {exc}", file=sys.stderr)
        return None


def extract_shot_path(detail: str, work_dir: Path, check_name: str = "") -> Optional[Path]:
    """Find a screenshot path mentioned in mc-check detail or work_dir/shots/ directory."""
    if detail:
        # Windows absolute paths (allowing spaces and apostrophes like E:\Git Repo's\..., excluding ':' so two drive paths don't span)
        for m in re.finditer(r"([A-Za-z]:[\\/][^|\r\n;\"<>:]+?\.(?:jpg|jpeg|png))", detail, re.IGNORECASE):
            raw = m.group(1).strip().strip("'\"")
            p = Path(raw)
            if p.is_file():
                return p
        # POSIX absolute paths (allowing spaces)
        for m2 in re.finditer(r"(?:^|[\s=(\"'])(/[^|\r\n;\"<>:]+?\.(?:jpg|jpeg|png))", detail, re.IGNORECASE):
            raw = m2.group(1).strip().strip("'\"")
            p = Path(raw)
            if p.is_file():
                return p
        # Relative shots/... path inside work_dir
        for m3 in re.finditer(r"(?:^|[\s=(\"'])(shots[\\/][^|\r\n;\"<>:]+?\.(?:jpg|jpeg|png))", detail, re.IGNORECASE):
            raw = m3.group(1).strip().strip("'\"")
            p = work_dir / raw
            if p.is_file():
                return p

    shots_dir = work_dir / "shots"
    if check_name and shots_dir.is_dir():
        slug = slugify(check_name).lower()
        candidates = sorted(
            p for p in shots_dir.iterdir()
            if p.is_file() and p.suffix.lower() in (".jpg", ".jpeg", ".png")
        )
        for p in candidates:
            stem_l = p.stem.lower()
            if (
                stem_l == slug
                or stem_l.endswith(f"-{slug}")
                or stem_l.endswith(f"_{slug}")
                or stem_l.startswith(f"{slug}-")
                or stem_l.startswith(f"{slug}_")
            ):
                return p
        if len(slug) >= 4:
            for p in candidates:
                if slug in p.stem.lower():
                    return p
    return None


def collect_target_results(target_run_dir: Path) -> Dict[str, Any]:
    """Parse all batch last-run.json files for a single target."""
    summary_file = target_run_dir / "target_summary.json"
    meta: Dict[str, Any] = {}
    if summary_file.is_file():
        loaded_meta = safe_load_json(summary_file)
        if isinstance(loaded_meta, dict):
            meta = loaded_meta

    checks: List[Dict[str, Any]] = []
    batch_dirs = sorted(p for p in target_run_dir.iterdir() if p.is_dir())
    for bdir in batch_dirs:
        last_run = bdir / "last-run.json"
        if not last_run.is_file():
            continue
        data = safe_load_json(last_run)
        if not isinstance(data, dict):
            continue
        raw_checks = data.get("checks") or data.get("results") or []
        for item in raw_checks:
            if not isinstance(item, dict):
                continue
            status = str(item.get("status") or item.get("Status") or "UNKNOWN").upper()
            name = str(item.get("name") or item.get("Name") or "unnamed")
            detail = str(item.get("detail") or item.get("Detail") or "")
            shot = extract_shot_path(detail, bdir, check_name=name)
            checks.append({
                "batch": bdir.name,
                "name": name,
                "status": status,
                "detail": detail,
                "shotPath": str(shot) if shot else "",
            })

    passed = sum(1 for c in checks if c["status"] == "PASS")
    failed = sum(1 for c in checks if c["status"] == "FAIL")
    warned = sum(1 for c in checks if c["status"] == "WARN")
    return {
        "target": meta.get("target") or target_run_dir.name,
        "mc": meta.get("mc") or "",
        "loader": meta.get("loader") or "",
        "jar": meta.get("jar") or "",
        "crashReports": meta.get("crashReports") or [],
        "total": len(checks),
        "passed": passed,
        "failed": failed,
        "warned": warned,
        "checks": checks,
    }


def write_target_report(
    res: Dict[str, Any],
    out_dir: Path,
    copy_all_shots: bool = False,
    extra_redactions: Optional[List[str]] = None,
) -> Dict[str, Any]:
    """Write sanitized per-target report.md and copy failure screenshots."""
    t_dir = out_dir / res["target"]
    shots_dir = t_dir / "screenshots"
    t_dir.mkdir(parents=True, exist_ok=True)

    failed_rows: List[Tuple[Dict[str, Any], str]] = []
    sanitized_checks: List[Dict[str, Any]] = []

    for c in res["checks"]:
        rel_shot = ""
        src_shot = Path(c["shotPath"]) if c["shotPath"] else None
        if src_shot and src_shot.is_file() and (copy_all_shots or c["status"] == "FAIL"):
            shots_dir.mkdir(parents=True, exist_ok=True)
            ext = src_shot.suffix or ".jpg"
            dst_name = f"{slugify(c['batch'])}-{slugify(c['name'])}{ext}"
            shutil.copy2(src_shot, shots_dir / dst_name)
            rel_shot = f"screenshots/{dst_name}"

        sc = {
            "batch": c["batch"],
            "name": sanitize_text(c["name"], extra_redactions),
            "status": c["status"],
            "detail": sanitize_text(c["detail"], extra_redactions),
            "screenshot": rel_shot,
        }
        sanitized_checks.append(sc)
        if c["status"] == "FAIL":
            failed_rows.append((sc, rel_shot))

    sanitized_jar = sanitize_text(str(res.get("jar") or ""), extra_redactions)
    lines = [
        f"# Bulk Test Report: `{res['target']}`",
        "",
        f"- **Minecraft / Loader:** `{res['mc']}` / `{res['loader']}`",
        f"- **JAR:** `{sanitized_jar}`",
        f"- **Checks:** {res['passed']} PASS, {res['failed']} FAIL, {res['warned']} WARN (total {res['total']})",
        f"- **Crash Reports:** {len(res['crashReports'])}",
        "",
    ]

    if failed_rows:
        lines.extend(["## Failures", ""])
        for sc, rel_shot in failed_rows:
            lines.append(f"### `{sc['name']}` ({sc['batch']})")
            if sc["detail"]:
                lines.append(f"- **Detail:** `{sc['detail']}`")
            if rel_shot:
                lines.append(f"- **Screenshot:** [{rel_shot}]({rel_shot})")
                lines.append("")
                lines.append(f"![{sc['name']}]({rel_shot})")
            lines.append("")
    else:
        lines.extend(["## Failures", "", "None — all checks passed.", ""])

    lines.extend([
        "## All Checks",
        "",
        "| Batch | Status | Check | Detail |",
        "| --- | --- | --- | --- |",
    ])
    for sc in sanitized_checks:
        name_cell = md_cell(sc["name"], max_len=120)
        det = md_cell(sc["detail"], max_len=180)
        lines.append(f"| `{sc['batch']}` | **{sc['status']}** | {name_cell} | {det} |")

    (t_dir / "report.md").write_text("\n".join(lines) + "\n", encoding="utf-8")
    out_obj = dict(res)
    out_obj["jar"] = sanitized_jar
    out_obj["checks"] = sanitized_checks
    (t_dir / "results_data.json").write_text(json.dumps(out_obj, indent=2), encoding="utf-8")
    return out_obj


def write_summary(
    targets_out: List[Dict[str, Any]],
    out_dir: Path,
    baseline_path: Optional[Path] = None,
) -> None:
    lines = [
        "# Multi-Version Bulk Test Summary",
        "",
        "| Target | MC | Loader | PASS | FAIL | WARN | Total | Crashes | Report |",
        "| --- | --- | --- | ---: | ---: | ---: | ---: | ---: | --- |",
    ]
    for t in targets_out:
        lines.append(
            f"| `{t['target']}` | {t['mc']} | {t['loader']} | {t['passed']} | {t['failed']} | {t['warned']} | {t['total']} | {len(t['crashReports'])} | [{t['target']}/report.md]({t['target']}/report.md) |"
        )

    if baseline_path and baseline_path.is_file():
        base = safe_load_json(baseline_path)
        if isinstance(base, dict):
            base_map = {
                (t.get("target", ""), c.get("batch", ""), c.get("name", "")): c.get("status", "")
                for t in base.get("targets", [])
                if isinstance(t, dict)
                for c in t.get("checks", [])
                if isinstance(c, dict)
            }
            regressions, fixes, new_failures = [], [], []
            for t in targets_out:
                for c in t["checks"]:
                    key = (t["target"], c["batch"], c["name"])
                    prev = base_map.get(key)
                    label = f"`{t['target']}` / `{c['batch']}` :: {c['name']}"
                    if prev == "PASS" and c["status"] == "FAIL":
                        regressions.append(label)
                    elif prev == "FAIL" and c["status"] == "PASS":
                        fixes.append(label)
                    elif prev is None and c["status"] == "FAIL":
                        new_failures.append(label)
            lines.extend([
                "",
                "## Baseline Comparison",
                "",
                f"- **Regressions (PASS -> FAIL):** {len(regressions)}",
                f"- **Fixes (FAIL -> PASS):** {len(fixes)}",
                f"- **New Failures (new check -> FAIL):** {len(new_failures)}",
            ])
            for r in regressions:
                lines.append(f"  - REGRESSION: {r}")
            for f in fixes:
                lines.append(f"  - FIXED: {f}")
            for nf in new_failures:
                lines.append(f"  - NEW FAILURE: {nf}")

    (out_dir / "SUMMARY.md").write_text("\n".join(lines) + "\n", encoding="utf-8")
    (out_dir / "results_summary.json").write_text(
        json.dumps({"targets": targets_out}, indent=2), encoding="utf-8"
    )


def main() -> int:
    ap = argparse.ArgumentParser(description="Generate privacy-sanitized reports from CMA bulk test runs.")
    ap.add_argument("--runs-dir", required=True, help="Directory containing per-target run folders.")
    ap.add_argument("--out-dir", required=True, help="Output directory for Markdown reports & screenshots.")
    ap.add_argument("--targets-json", default="", help="Optional targets.json to control target ordering.")
    ap.add_argument("--baseline", default="", help="Optional prior results_summary.json for A/B diff.")
    ap.add_argument("--all-shots", action="store_true", help="Copy all screenshots, not just failed checks.")
    ap.add_argument(
        "--redact",
        action="append",
        default=[],
        help="Additional literal text to redact to <USER_HOME> (repeatable).",
    )
    args = ap.parse_args()

    runs_dir = Path(args.runs_dir).resolve()
    out_dir = Path(args.out_dir).resolve()
    out_dir.mkdir(parents=True, exist_ok=True)

    target_order: List[str] = []
    if args.targets_json and Path(args.targets_json).is_file():
        cfg = safe_load_json(Path(args.targets_json))
        if isinstance(cfg, dict):
            target_order = list((cfg.get("targets") or {}).keys())

    found = sorted(p.name for p in runs_dir.iterdir() if p.is_dir())
    ordered = [t for t in target_order if t in found] + [t for t in found if t not in target_order]

    targets_out: List[Dict[str, Any]] = []
    for tname in ordered:
        res = collect_target_results(runs_dir / tname)
        targets_out.append(
            write_target_report(
                res,
                out_dir,
                copy_all_shots=args.all_shots,
                extra_redactions=args.redact,
            )
        )

    baseline_path = Path(args.baseline) if args.baseline else None
    write_summary(targets_out, out_dir, baseline_path=baseline_path)
    print(f"report_lib: wrote {len(targets_out)} target report(s) and SUMMARY.md to {out_dir}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
