# CMA Agent Evidence Archives

Completed agent sessions are retained in the verified external shadow workspace:

```text
<shadow-workspace>/artifacts/agent-archives/YYYY-MM-DD/YYYY-MM-DDTHH-mm-ss.fffZ-agent-purpose.zip
```

The ZIP files and local `index.jsonl` are outside the source repository because they
can contain large diagnostics, machine-specific paths, mod inventories, log text,
and other private operational evidence. They remain local to the machine unless a
human explicitly moves, deletes, or backs them up.

Every archive should contain:

- `metadata.json`: agent, purpose, timestamps, repository, branch, and starting
  commit.
- `events.jsonl`: timestamped findings, sources, decisions, changes, tests, notes,
  and lifecycle events.
- `commands/`: one complete transcript per command, including command text, working
  directory, output, exit code, and duration.
- `artifacts/`: explicitly retained dumps, logs, screenshots, reports, or other
  evidence.
- `git-start.txt` and `git-end.txt`: repository state at session boundaries.
- `summary.md`: human-readable outcome and archive inventory.
- `timeline.md`: human-readable chronological event and command-transcript index.
- `manifest.json`: size and SHA-256 for every retained file written before the
  manifest itself.

Use the CMA skill's startup before work and finish script after the final command.
Historical repository archives were verified and migrated to the shadow workspace's
`artifacts/agent-archives/legacy-repository-archives/`. Never manually
delete an archive as routine cleanup. If retention policy changes, document the
reason and affected archive hashes in `docs/agent/CHANGE_FINGERPRINTS.md` before deleting anything.
