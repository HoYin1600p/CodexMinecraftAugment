#!/usr/bin/env python3
"""Growth report for an Invoke-CmaVaultCakeSoak.ps1 run.

Reads the class histograms (jcmd GC.class_histogram, live objects after a
full GC) and events.jsonl from one soak directory, fits a least-squares line
of retained bytes against elapsed time and against rooms eaten for every
class, and writes report.md plus growth.csv next to them. A class that grows
steadily through the whole run (high slope, high R^2, still growing in the
last third) is a leak candidate; the heap dumps then show which GC roots hold
it (use the HPROF owner/root-path tools on the first and last dumps).
"""
import csv
import json
import re
import sys
from pathlib import Path

ROW = re.compile(r"\s*\d+:\s+(\d+)\s+(\d+)\s+(\S+)(?:\s+\((.*)\))?")
STAMP = re.compile(r"histo-(\d+)s-")


def load_histogram(path):
    classes = {}
    for line in path.read_text(encoding="utf-8", errors="ignore").splitlines():
        m = ROW.match(line)
        if m:
            classes[m.group(3)] = (int(m.group(1)), int(m.group(2)), m.group(4) or "")
    return classes


def fit(xs, ys):
    n = len(xs)
    if n < 2:
        return 0.0, 0.0
    mx, my = sum(xs) / n, sum(ys) / n
    sxx = sum((x - mx) ** 2 for x in xs)
    if sxx == 0:
        return 0.0, 0.0
    sxy = sum((x - mx) * (y - my) for x, y in zip(xs, ys))
    slope = sxy / sxx
    syy = sum((y - my) ** 2 for y in ys)
    r2 = (sxy * sxy) / (sxx * syy) if syy else 0.0
    return slope, r2


def main():
    directory = Path(sys.argv[1] if len(sys.argv) > 1 else ".")
    histograms = sorted(directory.glob("histo-*s-*.txt"), key=lambda p: int(STAMP.search(p.name).group(1)))
    if len(histograms) < 3:
        sys.exit(f"need at least 3 histograms in {directory}, found {len(histograms)}")
    rooms_at = []
    events = directory / "events.jsonl"
    if events.exists():
        for line in events.read_text(encoding="utf-8").splitlines():
            try:
                e = json.loads(line)
            except ValueError:
                continue
            rooms_at.append((e.get("elapsedSeconds", 0), e.get("rooms", 0)))

    def rooms_for(seconds):
        best = 0
        for s, r in rooms_at:
            if s <= seconds:
                best = r
        return best

    series = []
    for path in histograms:
        seconds = int(STAMP.search(path.name).group(1))
        series.append((seconds, rooms_for(seconds), load_histogram(path)))

    hours = [s / 3600 for s, _, _ in series]
    rooms = [r for _, r, _ in series]
    names = set()
    for _, _, h in series:
        names.update(h)
    totals = [sum(v[1] for v in h.values()) for _, _, h in series]

    rows = []
    third = max(1, len(series) // 3)
    for name in names:
        ys = [h.get(name, (0, 0, ""))[1] for _, _, h in series]
        counts = [h.get(name, (0, 0, ""))[0] for _, _, h in series]
        module = next((h[name][2] for _, _, h in series if name in h), "")
        per_hour, r2 = fit(hours, ys)
        per_room, _ = fit(rooms, ys) if rooms[-1] > rooms[0] else (0.0, 0.0)
        late, _ = fit(hours[-third - 1:], ys[-third - 1:])
        rows.append({
            "class": name, "module": module,
            "first_mb": ys[0] / 2**20, "last_mb": ys[-1] / 2**20,
            "growth_mb": (ys[-1] - ys[0]) / 2**20,
            "mb_per_hour": per_hour / 2**20, "r2": r2,
            "late_mb_per_hour": late / 2**20,
            "kb_per_room": per_room / 1024,
            "first_count": counts[0], "last_count": counts[-1],
        })
    rows.sort(key=lambda r: r["growth_mb"], reverse=True)

    with (directory / "growth.csv").open("w", newline="", encoding="utf-8") as f:
        writer = csv.DictWriter(f, fieldnames=list(rows[0]))
        writer.writeheader()
        writer.writerows(rows)

    by_module = {}
    for r in rows:
        key = r["module"].split("@")[0] or "(unknown)"
        by_module[key] = by_module.get(key, 0.0) + r["growth_mb"]

    lines = [
        f"# Cake soak growth report: {directory.name}",
        "",
        f"- Histograms: {len(series)}, span {hours[-1] - hours[0]:.2f} h, rooms {rooms[0]} -> {rooms[-1]}",
        f"- Live heap: {totals[0] / 2**30:.2f} GB -> {totals[-1] / 2**30:.2f} GB "
        f"({(totals[-1] - totals[0]) / 2**20:+.0f} MB; fit {fit(hours, totals)[0] / 2**20:+.0f} MB/h, "
        f"R^2 {fit(hours, totals)[1]:.2f})",
        "",
        "## Growth by module (sum of class growth)",
        "",
        "| Module | Growth MB |",
        "|---|---|",
    ]
    for module, mb in sorted(by_module.items(), key=lambda kv: kv[1], reverse=True)[:15]:
        lines.append(f"| {module} | {mb:+.1f} |")
    lines += [
        "",
        "## Top growing classes",
        "",
        "| Class | Module | First MB | Last MB | MB/h | R^2 | Late MB/h | KB/room | Instances |",
        "|---|---|---|---|---|---|---|---|---|",
    ]
    for r in rows[:40]:
        lines.append(
            f"| `{r['class']}` | {r['module']} | {r['first_mb']:.1f} | {r['last_mb']:.1f} | "
            f"{r['mb_per_hour']:+.1f} | {r['r2']:.2f} | {r['late_mb_per_hour']:+.1f} | "
            f"{r['kb_per_room']:+.1f} | {r['first_count']} -> {r['last_count']} |")
    lines += [
        "",
        "Steady leak candidates: high MB/h with R^2 near 1 and late MB/h still positive.",
        "Arrays ([B, [I, [J, [Ljava.lang.Object;) need the heap dumps to attribute.",
    ]
    (directory / "report.md").write_text("\n".join(lines) + "\n", encoding="utf-8")
    print("\n".join(lines[:40]))


if __name__ == "__main__":
    main()
