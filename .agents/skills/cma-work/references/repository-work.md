# Repository work

Use this reference for source, script, build, documentation, commit, or release work.

## Inspect narrowly

After `Start-CmaWork.ps1`, inspect `git status`, the current commit, and only the files and focused design documents relevant to the request. Preserve unrelated changes. The source tree and reachable Git history are authoritative; the complete JAR in `libs/` must correspond to committed source.

## Change requirements

- Add focused tests for behavior, schema, validation, lifecycle, or safety changes.
- Update `CMA_AGENT_HANDBOOK.md` and focused docs only where their contracts changed.
- Add a newest-first entry to `docs/agent/CHANGE_FINGERPRINTS.md` for mod, bridge, script, build, configuration, skill, package, or operating-procedure changes.
- Record every direct edit as a CMA evidence `change` event.
- Do not infer permission to install, launch, commit, push, publish, or alter repository visibility.

## Verification tiers

- Java, Gradle, resources, mixins, packaging, action behavior, or runtime scripts: run `gradlew.bat clean build` plus focused tests.
- PowerShell-only operational changes: run their focused PowerShell tests and package validation; run the full Gradle build when Java repository-policy tests or packaged resources are affected.
- Skill, documentation, manifest, feed, or limitation-record-only changes: run skill validation, package validation, JSON parsing, and focused script tests. A Minecraft build is unnecessary unless a runtime or packaging input changed.

For a release, preserve the complete non-slim artifact, verify SHA-256, run the current public-identity procedure, and use the repository release workflow. Never push or publish without user authorization.

## Useful source documents

- Architecture: `docs/ARCHITECTURE.md`
- Bridge/API: `docs/BRIDGE.md`
- Plans: `docs/ORCHESTRATION.md`
- Runtime control: `docs/AGENT_LIGHTWEIGHT_CONTROL.md`
- Prism: `docs/PRISM_CONTROL.md`
- Full operator reference: `CMA_AGENT_HANDBOOK.md`

## Multi-edition validation and local load

Source changes under `src/main/java` or `editions` also require
`scripts/cma-edition-validate.ps1` and a review of `cma-edition-parity.ps1 -CommitRange '<base>..<head>'`.
Use the owner’s local worker/load policy; do not run a second heavy build concurrently. With a game
running use the shared throttled Gradle helper or a small worker count. Fixture tests must run with
`pwsh -NoProfile -NonInteractive -File`; the live companion fixture requires an authorized instance.

For the Codex skill, install only `Install-CmaSkill.ps1 -Agent codex`. A source adapter change needs a
new `skill.version`, fingerprint, package sequence and feed entry; retain the untouched counterpart's
binding and packaged mod artifacts. A skill-only package does not certify that older distributed JARs
include all current source commits. Builds verify the source; publishing rebuilt JARs is separate work.
