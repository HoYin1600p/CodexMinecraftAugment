# Privacy Policy

Codex Minecraft Augment (CMA) runs locally on your machine and does not collect
telemetry, analytics, or personal data for the publisher.

## Data Processed Locally

- **Bridge credentials:** Per-instance bearer tokens are generated and stored
  locally in `config/cma/bridge-token.txt` inside the Minecraft instance.
  Background-control lease handles are stored locally outside tracked Git
  files.
- **Runtime and diagnostic records:** Instance registries, logs, evidence
  sessions, workflow-gap reports, and captured screenshots are stored inside
  your external shadow workspace rather than the Git repository.
- **Bounded exports:** Files written by `cma_export` default to
  `<shadow>/mcp-exports` unless you explicitly configure `--export-root`.
- **Token redaction:** MCP responses and error payloads redact discovered
  bridge and lease tokens before returning output to the calling client.

## Network Access

- **Local loopback bridge:** The in-game HTTP bridge binds strictly to
  `127.0.0.1`.
- **Outbound connections:** CMA contacts GitHub (`github.com`,
  `api.github.com`) only when you run explicit update, release, or source-build
  commands, and connects to game servers only when explicitly targeted by the
  user or an authorized session (`allowMultiplayerControl = false` by default).

## Your Choices and Data Retention

- All local data remains under your control. Delete the external shadow
  workspace directory, `config/cma/bridge-token.txt`, or any CMA-created export
  files under a configured `--export-root` directory (without deleting unrelated
  files in a shared folder) at any time to remove stored state.
- Do not include credentials, tokens, or private local paths in public GitHub
  issues.

## Contact

- General privacy questions:
  [GitHub Issues](https://github.com/HoYin1600p/CodexMinecraftAugment/issues)
- Sensitive security or privacy reports:
  [GitHub Security Advisories](https://github.com/HoYin1600p/CodexMinecraftAugment/security/advisories)
