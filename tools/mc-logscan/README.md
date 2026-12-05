# mc-logscan

General Minecraft/Forge/Fabric/NeoForge log scanner (standard-library Python 3). Supports both positional log paths and the legacy `--log/--out/--txt` flags.

```text
python -I tools/mc-logscan/mc_logscan.py LOG [LOG ...] [options]
```

| Option | Meaning |
|---|---|
| `--since-offset N` | Read each log from byte N (take N from `Get-CmaLogOffset` / the file size before a test). A log shorter than N (rotated) is read from the start. |
| `--mod ID` | Keep a finding only if its log entry (the line plus its stack trace) names the mod. Exceptions also need a stack frame or message naming it; the frames are listed. |
| `--baseline LOG` | Report only findings beyond the baseline's (multiset on the normalised text). `baselineSuppressed` says how many were dropped. |
| `--json` | Full result on stdout: `counts`, `offsets`, `findings[{kind,level,log,line,norm,raw,modFrames}]`, and the legacy `hard`/`errors`/`warns` lists. |
| `--noise REGEX`, `--noise-file F` | Drop ERROR/WARN/exception findings that match (never hard findings). File: one regex per line, `#` comments. |
| `--warn-match REGEX`, `--all-warn` | Without `--mod`, WARN lines are kept only when they match (default `mixin`). |
| `--crash-dir D` | Also list `crash-*.txt` reports in D newer than `--crash-max-age-hours` (default 24). |
| `--out F`, `--txt F` | Optional JSON (`{"hard","errors","warns"}`) and plain-text report outputs. |
| `--quiet` | No stdout summary (files still written). |
| `--fail` | Exit 1 if there is any hard finding (otherwise exit 0; 2 = bad input). |

Finding kinds: `mixin` (apply failures, InvalidMixinException, injection errors), `class`
(ClassNotFound, NoClassDefFound, NoSuchMethod/Field, linkage errors), `crash`, `thread`
(Exception in server/thread), `exception` (exception line under an ERROR/FATAL/WARN entry), `error`, `warn`.
Mixin, class, crash and thread findings are the "hard" ones.

Example matching a specific mod and mixins: `--warn-match 'examplemod|mixin'`.

Tests: `python -B -m unittest tools/tests/test_mc_logscan.py`.
