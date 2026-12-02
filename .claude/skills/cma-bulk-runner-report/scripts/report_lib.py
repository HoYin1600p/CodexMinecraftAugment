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


def extract_shot_path(detail: str, work_dir: Path) -> Optional[Path]:
    """Find a screenshot path mentioned in mc-check detail or shots/ directory."""
    if detail:
        m = re.search(r"([A-Za-z]:[\\/][^\s|;\"'<>]+?\.(?:jpg|jpeg|png))", detail, re.IGNORECASE)
        if m:
            p = Path(m.group(1))
            if p.is_file():
                return p
        m2 = re.search(r"(/[^\s|;\"'<>]+?\.(?:jpg|jpeg|png))", detail, re.IGNORECASE)
        if m2:
            p = Path(m2.group(1))
            if p.is_file():
                return p
    return None


def collect_target_results(target_run_dir: Path) -> Dict[str, Any]:
    """Parse all batch last-run.json files for a single target."""
    summary_file = target_run_dir / "target_summary.json"
    meta: Dict[str, Any] = {}
    if summary_file.is_file():
        meta = json.loads(summary_file.read_text(encoding="utf-8-sig"))

    checks: List[Dict[str, Any]] = []
    batch_dirs = sorted(p for p in target_run_dir.iterdir() if p.is_dir())
    for bdir in batch_dirs:
        last_run = bdir / "last-run.json"
        if not last_run.is_file():
            continue
        data = json.loads(last_run.read_text(encoding="utf-8-sig"))
        raw_checks = data.get("checks") or data.get("results") or []
        for item in raw_checks:
            if not isinstance(item, dict):
                continue
            status = str(item.get("status") or item.get("Status") or "UNKNOWN").upper()
            name = str(item.get("name") or item.get("Name") or "unnamed")
            detail = str(item.get("detail") or item.get("Detail") or "")
            shot = extract_shot_path(detail, bdir)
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
            "name": c["name"],
            "status": c["status"],
            "detail": sanitize_text(c["detail"], extra_redactions),
            "screenshot": rel_shot,
        }
        sanitized_checks.append(sc)
        if c["status"] == "FAIL":
            failed_rows.append((sc, rel_shot))

    lines = [
        f"# Bulk Test Report: `{res['target']}`",
        "",
        f"- **Minecraft / Loader:** `{res['mc']}` / `{res['loader']}`",
        f"- **JAR:** `{res['jar']}`",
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
        det = sc["detail"].replace("|", "\\|").replace("\n", " ")[:180]
        lines.append(f"| `{sc['batch']}` | **{sc['status']}** | {sc['name']} | {det} |")

    (t_dir / "report.md").write_text("\n".join(lines) + "\n", encoding="utf-8")
    out_obj = dict(res)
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
        base = json.loads(baseline_path.read_text(encoding="utf-8-sig"))
        base_map = {
            (t["target"], c["name"]): c["status"]
            for t in base.get("targets", [])
            for c in t.get("checks", [])
        }
        regressions, fixes = [], []
        for t in targets_out:
            for c in t["checks"]:
                prev = base_map.get((t["target"], c["name"]))
                if prev == "PASS" and c["status"] == "FAIL":
                    regressions.append(f"`{t['target']}` :: {c['name']}")
                elif prev == "FAIL" and c["status"] == "PASS":
                    fixes.append(f"`{t['target']}` :: {c['name']}")
        lines.extend([
            "",
            "## Baseline Comparison",
            "",
            f"- **Regressions (PASS -> FAIL):** {len(regressions)}",
            f"- **Fixes (FAIL -> PASS):** {len(fixes)}",
        ])
        for r in regressions:
            lines.append(f"  - REGRESSION: {r}")
        for f in fixes:
            lines.append(f"  - FIXED: {f}")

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
    args = ap.parse_args()

    runs_dir = Path(args.runs_dir).resolve()
    out_dir = Path(args.out_dir).resolve()
    out_dir.mkdir(parents=True, exist_ok=True)

    target_order: List[str] = []
    if args.targets_json and Path(args.targets_json).is_file():
        cfg = json.loads(Path(args.targets_json).read_text(encoding="utf-8-sig"))
        target_order = list((cfg.get("targets") or {}).keys())

    found = sorted(p.name for p in runs_dir.iterdir() if p.is_dir())
    ordered = [t for t in target_order if t in found] + [t for t in found if t not in target_order]

    targets_out: List[Dict[str, Any]] = []
    for tname in ordered:
        res = collect_target_results(runs_dir / tname)
        targets_out.append(write_target_report(res, out_dir, copy_all_shots=args.all_shots))

    baseline_path = Path(args.baseline) if args.baseline else None
    write_summary(targets_out, out_dir, baseline_path=baseline_path)
    print(f"report_lib: wrote {len(targets_out)} target report(s) and SUMMARY.md to {out_dir}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
