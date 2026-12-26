# Security Policy

## Reporting a Vulnerability

If you discover a security vulnerability in this repository, please report it
privately through GitHub Security Advisories for
[HoYin1600p/CodexMinecraftAugment](https://github.com/HoYin1600p/CodexMinecraftAugment/security/advisories).

Do not open a public issue containing credentials, bearer tokens, lease tokens,
or private local file paths.

## Security Model and Defaults

- **Loopback-only HTTP bridge:** The in-game bridge binds strictly to
  `127.0.0.1` and requires a per-instance bearer token stored outside tracked
  repository files.
- **Default-off multiplayer control:** Bridge actions are blocked on
  multiplayer servers unless local configuration explicitly enables
  `allowMultiplayerControl = true`.
- **Opt-in Prism lifecycle tools:** The Python MCP server (`cma mcp`) hides and
  blocks instance launch, ready, and quit tools unless `--allow-lifecycle` is
  explicitly passed.
- **Fail-closed safety guards:** Mutating MCP operations support optional
  `expected_pid`, `expected_start_time`, and `expected_screen_epoch` guards,
  while `cma_reset` and lifecycle tools require explicit `confirm: true`.
- **Private shadow-workspace storage:** Runtime registries, tokens, evidence
  sessions, and gap reports stay inside the external shadow workspace rather
  than the Git repository. Bounded exports default to `<shadow>/mcp-exports`
  unless an explicit `--export-root` directory is configured.
- **Token redaction:** MCP responses and error payloads redact discovered
  bridge and lease tokens before returning output.
- **No blind retries:** Neither the Python MCP server nor the optional Windows
  companion automatically replays uncertain mutating actions.

## Supported Versions

Security fixes target the latest published release series on `main`. See
[`JAR_PROVENANCE.md`](JAR_PROVENANCE.md) and [`README.md`](README.md) for the
current release matrix and SHA-256 verification details.
