# CMA Agent Evidence Archives

Completed agent sessions are retained here as date-organized ZIP files:

```text
agent-archives/YYYY-MM-DD/YYYY-MM-DDTHH-mm-ss.fffZ-agent-purpose.zip
```

The ZIP files and local `index.jsonl` are intentionally ignored by Git because they
can contain large diagnostics, machine-specific paths, mod inventories, log text,
and other private operational evidence. They remain on this workstation unless a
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

Use `scripts/agent/Start-CmaAgentSession.ps1` before work and
`scripts/agent/Close-CmaAgentSession.ps1` after the final command. Never manually
delete an archive as routine cleanup. If retention policy changes, document the
reason and affected archive hashes in `AGENTS.md` before deleting anything.
