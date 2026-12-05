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
from datetime import datetime, timedelta, timezone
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
        # Windows absolute paths (allowing spaces and apostrophes like C:\Work\My Mod's Folder\..., excluding ':' so two drive paths don't span)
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


def parse_iso_utc(raw: Any) -> Optional[datetime]:
    """Parse an ISO-8601 timestamp (including 7-digit PowerShell fractional seconds) into UTC."""
    if not isinstance(raw, str) or not raw.strip():
        return None
    text = raw.strip()
    if text.endswith(("Z", "z")):
        text = text[:-1] + "+00:00"
    text = re.sub(r"(\.\d{6})\d+", r"\1", text)
    try:
        dt = datetime.fromisoformat(text)
    except ValueError:
        return None
    if dt.tzinfo is None:
        return dt.replace(tzinfo=timezone.utc)
    return dt.astimezone(timezone.utc)


def make_infra_failure(batch: str, name: str, detail: str) -> Dict[str, Any]:
    """Build an explicit FAIL/INFRA entry so incomplete or errored batches never look clean."""
    return {
        "batch": batch,
        "name": name,
        "status": "FAIL",
        "detail": detail,
        "shotPath": "",
        "infra": True,
    }


def collect_target_results(target_run_dir: Path) -> Dict[str, Any]:
    """Parse all batch last-run.json files for a single target and reconcile with target_summary.json."""
    summary_file = target_run_dir / "target_summary.json"
    meta: Dict[str, Any] = {}
    checks: List[Dict[str, Any]] = []

    if summary_file.is_file():
        loaded_meta = safe_load_json(summary_file)
        if isinstance(loaded_meta, dict):
            meta = loaded_meta
        else:
            checks.append(
                make_infra_failure(
                    "_runner",
                    "target_summary.json [INFRA]",
                    "INFRA: target_summary.json is malformed or unreadable",
                )
            )

    if meta.get("teardownFailed"):
        checks.append(
            make_infra_failure(
                "_runner",
                "client teardown [INFRA]",
                "INFRA: client teardown failed during run",
            )
        )
    if meta.get("error"):
        checks.append(
            make_infra_failure(
                "_runner",
                "runner abort [INFRA]",
                f"INFRA: runner aborted: {meta['error']}",
            )
        )

    batch_meta: Dict[str, Dict[str, Any]] = {}
    ordered_batches: List[str] = []
    seen_batches: set[str] = set()

    def register_batch(name: str) -> None:
        if name and name not in seen_batches:
            seen_batches.add(name)
            ordered_batches.append(name)

    for list_key in ("expectedBatches", "selectedBatches"):
        raw_expected = meta.get(list_key)
        if isinstance(raw_expected, list):
            for entry in raw_expected:
                if isinstance(entry, str) and entry.strip():
                    register_batch(entry.strip())

    raw_batches = meta.get("batches")
    if isinstance(raw_batches, list):
        for bentry in raw_batches:
            if not isinstance(bentry, dict):
                continue
            bname = str(bentry.get("batch") or "").strip()
            if bname:
                batch_meta[bname] = bentry
                register_batch(bname)

    for bdir in sorted(p for p in target_run_dir.iterdir() if p.is_dir()):
        register_batch(bdir.name)

    run_started_utc = parse_iso_utc(meta.get("startedAtUtc") or meta.get("startedAt"))

    for bname in ordered_batches:
        bmeta = batch_meta.get(bname)
        bdir = target_run_dir / bname
        last_run = bdir / "last-run.json"

        exit_code = bmeta.get("exitCode") if isinstance(bmeta, dict) else None
        missing_flag = bool(bmeta.get("missingResult")) if isinstance(bmeta, dict) else False
        stale_flag = bool(bmeta.get("staleResult")) if isinstance(bmeta, dict) else False
        unreadable_flag = bool(bmeta.get("unreadableResult")) if isinstance(bmeta, dict) else False
        batch_started_utc = (
            parse_iso_utc(bmeta.get("startedAtUtc") or bmeta.get("startedAt"))
            if isinstance(bmeta, dict)
            else None
        )
        if batch_started_utc is None and isinstance(bmeta, dict):
            batch_started_utc = run_started_utc

        if not last_run.is_file() or missing_flag:
            ec_note = f" (exitCode={exit_code})" if exit_code is not None else ""
            checks.append(
                make_infra_failure(
                    bname,
                    f"{bname} result [INFRA]",
                    f"INFRA: missing last-run.json{ec_note}",
                )
            )
            continue

        data = safe_load_json(last_run)
        if not isinstance(data, dict) or unreadable_flag:
            ec_note = f" (exitCode={exit_code})" if exit_code is not None else ""
            checks.append(
                make_infra_failure(
                    bname,
                    f"{bname} result [INFRA]",
                    f"INFRA: malformed or unreadable last-run.json{ec_note}",
                )
            )
            continue

        is_stale = stale_flag
        stale_reason = ""
        if is_stale:
            stale_reason = "flagged staleResult in target_summary.json"
        elif batch_started_utc is not None:
            data_started_utc = parse_iso_utc(data.get("startedAt") or data.get("startedAtUtc"))
            try:
                file_mtime_utc = datetime.fromtimestamp(last_run.stat().st_mtime, tz=timezone.utc)
            except OSError:
                file_mtime_utc = None
            if data_started_utc is not None and data_started_utc < (batch_started_utc - timedelta(seconds=2)):
                is_stale = True
                stale_reason = f"last-run.json startedAt ({data.get('startedAt')}) predates batch start"
            elif file_mtime_utc is not None and file_mtime_utc < (batch_started_utc - timedelta(seconds=1)):
                is_stale = True
                stale_reason = f"last-run.json mtime ({file_mtime_utc.isoformat()}) predates batch start"

        if is_stale:
            ec_note = f" (exitCode={exit_code})" if exit_code is not None else ""
            checks.append(
                make_infra_failure(
                    bname,
                    f"{bname} freshness [INFRA]",
                    f"INFRA: stale last-run.json — {stale_reason}{ec_note}",
                )
            )

        raw_checks = data.get("checks") or data.get("results") or []
        batch_checks: List[Dict[str, Any]] = []
        if isinstance(raw_checks, list):
            for item in raw_checks:
                if not isinstance(item, dict):
                    continue
                status = str(item.get("status") or item.get("Status") or "UNKNOWN").upper()
                name = str(item.get("name") or item.get("Name") or "unnamed")
                detail = str(item.get("detail") or item.get("Detail") or "")
                shot = extract_shot_path(detail, bdir, check_name=name)
                row = {
                    "batch": bname,
                    "name": name,
                    "status": status,
                    "detail": detail,
                    "shotPath": str(shot) if shot else "",
                }
                batch_checks.append(row)
                checks.append(row)

        batch_fail_count = sum(1 for c in batch_checks if c["status"] == "FAIL")
        if exit_code is not None and exit_code != 0:
            if batch_fail_count == 0 and not is_stale:
                checks.append(
                    make_infra_failure(
                        bname,
                        f"{bname} exit status [INFRA]",
                        f"INFRA: batch exited with code {exit_code} ({len(batch_checks)} check(s) recorded, 0 FAIL)",
                    )
                )
        elif len(batch_checks) == 0 and not is_stale:
            ec_note = f" (exitCode={exit_code})" if exit_code is not None else ""
            checks.append(
                make_infra_failure(
                    bname,
                    f"{bname} checks [INFRA]",
                    f"INFRA: batch produced 0 checks in last-run.json{ec_note}",
                )
            )
        elif data.get("ok") is False and batch_fail_count == 0 and not is_stale:
            checks.append(
                make_infra_failure(
                    bname,
                    f"{bname} ok flag [INFRA]",
                    "INFRA: last-run.json reported ok=false without a FAIL check entry",
                )
            )

    if not checks:
        checks.append(
            make_infra_failure(
                "_runner",
                "run completeness [INFRA]",
                "INFRA: incomplete run — no batches or checks were recorded",
            )
        )

    passed = sum(1 for c in checks if c["status"] == "PASS")
    failed = sum(1 for c in checks if c["status"] == "FAIL")
    warned = sum(1 for c in checks if c["status"] == "WARN")
    if meta.get("hadFailure") and failed == 0:
        checks.append(
            make_infra_failure(
                "_runner",
                "runner status [INFRA]",
                "INFRA: target_summary.json reported hadFailure=true without a recorded failure entry",
            )
        )
        failed = sum(1 for c in checks if c["status"] == "FAIL")

    infra_failures = sum(1 for c in checks if c.get("infra"))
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
        "infraFailures": infra_failures,
        "incomplete": bool(infra_failures > 0 or len(checks) == 0),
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
    elif res["total"] == 0 or res.get("incomplete"):
        lines.extend(["## Failures", "", "Incomplete run — no checks were verified.", ""])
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

    incomplete_targets = [t for t in targets_out if t.get("incomplete") or t.get("infraFailures", 0) > 0]
    if incomplete_targets:
        lines.extend(["", "## Infrastructure / Incomplete Runs", ""])
        for t in incomplete_targets:
            lines.append(
                f"- `{t['target']}`: {t.get('infraFailures', 0)} infra/incomplete failure(s) recorded (see [{t['target']}/report.md]({t['target']}/report.md))"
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
