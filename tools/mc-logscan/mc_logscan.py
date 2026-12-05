#!/usr/bin/env python3
"""General Minecraft/Forge log scanner.

Reports mixin apply failures, ClassNotFound/NoClassDefFound (and other linkage errors), crash reports,
exceptions with stack frames (optionally of one mod), and ERROR/WARN lines.

  mc_logscan.py LOG [LOG ...] [--since-offset N] [--mod ID] [--baseline LOG] [--json]
                [--noise REGEX]... [--noise-file FILE] [--warn-match REGEX | --all-warn]
                [--crash-dir DIR] [--out scan.json] [--txt scan.txt] [--fail]

--since-offset N   read each log from byte N (a log shorter than N, e.g. rotated, is read from the start)
--mod ID           keep a finding only if its log entry (the line plus its stack trace) names the mod; an
                   exception also needs a stack frame or message naming it
--baseline LOG     report only findings beyond what the baseline log has (multiset on the normalised text)
--json             print the full result as JSON on stdout (the text summary otherwise)
--noise REGEX      drop ERROR/WARN/exception findings matching REGEX (repeatable; never drops hard findings)
--warn-match REGEX without --mod, keep WARN lines matching REGEX (default: mixin); --all-warn keeps every WARN
--crash-dir DIR    also list crash reports in DIR (newer than --crash-max-age-hours, default 24)
--out / --txt      legacy outputs used by the tidy-gates scripts: {"hard","errors","warns"} JSON and a text dump
--log FILE         legacy spelling of a positional log
--quiet            no stdout summary (the --out/--txt files are still written)
--fail             exit 1 when there is any hard finding (default exit 0)

Normalised text: timestamps removed, digit runs -> N, so two runs can be diffed as multisets.
"""
import argparse
import json
import os
import re
import sys
import time
from collections import Counter

# kind -> regex; the first matching kind labels a hard finding
HARD_KINDS = [
    ('mixin', re.compile(
        r'Mixin apply (?:for mod|failed)|InvalidMixinException|MixinApplyError|MixinTransformerError|'
        r'Critical injection failure|InjectionError|Mixin transformation of .* failed|@Mixin target .* was not found|'
        r'Mixin .* from mod .* failed|has no refMap|Unable to (?:locate|find) obfuscation mapping')),
    ('class', re.compile(
        r'Error loading class|ClassNotFoundException|NoClassDefFoundError|NoSuchMethodError|NoSuchFieldError|'
        r'IncompatibleClassChangeError|AbstractMethodError')),
    ('crash', re.compile(r'---- Minecraft Crash Report ----|Crash report saved to')),
    ('thread', re.compile(r'for invalid dist|Exception in (?:server|thread)')),
]
HARD = re.compile('|'.join(r.pattern for _, r in HARD_KINDS))
LEVEL = re.compile(r'^\[[^\]]*\]\s*\[([^\]/]*)/(INFO|WARN|ERROR|FATAL|DEBUG|TRACE)\]\s*(?:\[([^\]]*)\])?:?\s*(.*)$')
EXC = re.compile(r'^(?:Caused by: )?[\w.$]+(?:Exception|Error)\b')
FRAME = re.compile(r'^\s+at ')


def norm(s):
    return re.sub(r'\d+(?:\.\d+)?', 'N', s).strip()[:400]


def hard_kind(text):
    for kind, rx in HARD_KINDS:
        if rx.search(text):
            return kind
    return 'hard'


def read_text(path, since=0):
    size = os.path.getsize(path)
    start = since if 0 < since <= size else 0
    with open(path, 'rb') as fh:
        fh.seek(start)
        data = fh.read()
    return data.decode('utf-8', errors='replace'), start


def split_entries(text):
    """Yield (header_match_or_None, header_line, [continuation lines])."""
    cur = None
    for ln in text.splitlines():
        m = LEVEL.match(ln)
        if m:
            if cur:
                yield cur
            cur = [m, ln, []]
        else:
            if cur is None:
                cur = [None, ln, []]
            else:
                cur[2].append(ln)
    if cur:
        yield cur


class Options:
    def __init__(self, mod=None, noise=None, warn_match=None, all_warn=False):
        self.mod = re.compile(re.escape(mod), re.I) if mod else None
        self.noise = [re.compile(n) for n in (noise or [])]
        self.warn_match = re.compile(warn_match, re.I) if warn_match else re.compile('mixin', re.I)
        self.all_warn = all_warn

    def is_noise(self, text):
        return any(n.search(text) for n in self.noise)


def scan_text(text, opts, log_name=''):
    findings = []

    def add(kind, level, line, nrm, raw, mod_frames=()):
        findings.append({'kind': kind, 'level': level, 'log': log_name, 'line': line, 'norm': nrm,
                         'raw': raw, 'modFrames': list(mod_frames)})

    for m, header, cont in split_entries(text):
        entry_text = '\n'.join([header] + cont)
        names_mod = bool(opts.mod and opts.mod.search(entry_text))
        if opts.mod and not names_mod:
            continue
        mod_frames = [c.strip() for c in cont if opts.mod and FRAME.match(c) and opts.mod.search(c)][:3]
        if m:
            thread, level, logger, msg = m.groups()
            full = '[%s/%s] [%s]: %s' % (thread, level, logger or '', msg)
            nfull = norm(full)
            if HARD.search(msg):
                add(hard_kind(msg), level, header, nfull, header)
            elif level in ('ERROR', 'FATAL'):
                if not opts.is_noise(entry_text):
                    add('error', level, header, nfull, header)
            elif level == 'WARN':
                relevant = names_mod if opts.mod else (opts.all_warn or opts.warn_match.search(full))
                if relevant and not opts.is_noise(entry_text):
                    add('warn', level, header, nfull, header)
            cur_level = level
        else:
            cur_level = ''
            if HARD.search(header) and not FRAME.match(header):
                add(hard_kind(header), '', header, norm('[trace] ' + header), header)
        for ln in cont:
            if HARD.search(ln) and not ln.startswith('\tat '):
                add(hard_kind(ln), cur_level, ln, norm('[trace] ' + ln), ln)
            elif EXC.match(ln) and cur_level in ('ERROR', 'FATAL', 'WARN'):
                if opts.mod and not (mod_frames or opts.mod.search(ln)):
                    continue
                if opts.is_noise(entry_text):
                    continue
                add('exception', cur_level, ln, norm('[exception] ' + ln), ln, mod_frames)
    return findings


def scan_crash_dir(d, max_age_hours, opts):
    out = []
    if not d or not os.path.isdir(d):
        return out
    cutoff = time.time() - max_age_hours * 3600
    for name in sorted(os.listdir(d)):
        p = os.path.join(d, name)
        if name.startswith('crash-') and name.endswith('.txt') and os.path.getmtime(p) >= cutoff:
            text, _ = read_text(p)
            if opts.mod and not opts.mod.search(text):
                continue
            desc = next((l.strip() for l in text.splitlines() if l.startswith('Description:')), '')
            out.append({'kind': 'crash', 'level': 'FATAL', 'log': p, 'line': name, 'norm': norm('[crash-report] ' + desc),
                        'raw': desc, 'modFrames': []})
    return out


def subtract_baseline(findings, base):
    have = Counter((f['kind'], f['norm']) for f in base)
    kept, dropped = [], 0
    for f in findings:
        key = (f['kind'], f['norm'])
        if have[key] > 0:
            have[key] -= 1
            dropped += 1
        else:
            kept.append(f)
    return kept, dropped


def legacy_lists(findings):
    hard = [f['norm'] for f in findings if f['kind'] in ('mixin', 'class', 'crash', 'thread', 'hard')]
    errors = [f['norm'] for f in findings if f['kind'] in ('error', 'exception')]
    warns = [f['norm'] for f in findings if f['kind'] == 'warn']
    return hard, errors, warns


LEGACY_TAG = {'error': 'ERROR', 'warn': 'WARN', 'exception': 'EXC'}


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('logs', nargs='*')
    ap.add_argument('--log', action='append', default=[])
    ap.add_argument('--since-offset', type=int, default=0)
    ap.add_argument('--mod')
    ap.add_argument('--baseline')
    ap.add_argument('--json', action='store_true')
    ap.add_argument('--noise', action='append', default=[])
    ap.add_argument('--noise-file')
    ap.add_argument('--warn-match')
    ap.add_argument('--all-warn', action='store_true')
    ap.add_argument('--crash-dir')
    ap.add_argument('--crash-max-age-hours', type=float, default=24)
    ap.add_argument('--out')
    ap.add_argument('--txt')
    ap.add_argument('--fail', action='store_true')
    ap.add_argument('--quiet', action='store_true')
    a = ap.parse_args(argv)

    logs = list(a.logs) + list(a.log)
    if not logs and not a.crash_dir:
        ap.error('give at least one log path')
    noise = list(a.noise)
    if a.noise_file:
        with open(a.noise_file, encoding='utf-8') as fh:
            noise += [l.strip() for l in fh if l.strip() and not l.startswith('#')]
    opts = Options(mod=a.mod, noise=noise, warn_match=a.warn_match, all_warn=a.all_warn)

    findings, offsets = [], {}
    for p in logs:
        if not os.path.isfile(p):
            print('log not found: %s' % p, file=sys.stderr)
            return 2
        text, start = read_text(p, a.since_offset)
        offsets[p] = {'from': start, 'to': start + len(text.encode('utf-8', errors='replace'))}
        findings += scan_text(text, opts, p)
    findings += scan_crash_dir(a.crash_dir, a.crash_max_age_hours, opts)

    baseline_dropped = 0
    if a.baseline:
        if not os.path.isfile(a.baseline):
            print('baseline not found: %s' % a.baseline, file=sys.stderr)
            return 2
        btext, _ = read_text(a.baseline)
        findings, baseline_dropped = subtract_baseline(findings, scan_text(btext, opts, a.baseline))

    hard, errors, warns = legacy_lists(findings)
    kinds = Counter(f['kind'] for f in findings)
    result = {'logs': logs, 'offsets': offsets, 'mod': a.mod, 'baseline': a.baseline,
              'baselineSuppressed': baseline_dropped, 'counts': dict(kinds),
              'hard': hard, 'errors': errors, 'warns': warns,
              'findings': [{k: v for k, v in f.items() if k != 'norm' or True} for f in findings]}
    if a.out:
        with open(a.out, 'w', encoding='utf-8') as fh:
            json.dump({'hard': hard, 'errors': errors, 'warns': warns}, fh, indent=1)
    if a.txt:
        with open(a.txt, 'w', encoding='utf-8') as fh:
            fh.write('hard=%d errors=%d warns=%d\n' % (len(hard), len(errors), len(warns)))
            for f in findings:
                tag = LEGACY_TAG.get(f['kind'], 'HARD')
                fh.write('%s\t%s\n' % (tag, f['raw']))
    if a.json:
        print(json.dumps(result, indent=1))
    elif not a.quiet:
        print('hard=%d errors=%d warns=%d%s' % (len(hard), len(errors), len(warns),
              ' (baseline suppressed %d)' % baseline_dropped if a.baseline else ''))
        for f in findings:
            print('%s\t%s\t%s' % (f['kind'].upper(), os.path.basename(f['log']), f['raw'][:300]))
            for fr in f['modFrames']:
                print('\t\t%s' % fr)
    return 1 if (a.fail and hard) else 0


if __name__ == '__main__':
    sys.exit(main())
