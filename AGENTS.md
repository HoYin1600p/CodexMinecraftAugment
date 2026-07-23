# CMA Agent Entry Point

Before operating, testing, changing, building, or deploying this repository, read
[`CMA_AGENT_HANDBOOK.md`](CMA_AGENT_HANDBOOK.md) in full. It is the authoritative
human and agent operating manual for the current CMA release.

Important repository rules:

1. Treat the source tree and Git history as authoritative. Never preserve a test
   JAR without preserving and committing the source that produced it.
2. Run `./gradlew.bat clean build` before declaring a change usable.
3. Install the complete JAR without the `-slim` suffix. The slim JAR omits the
   embedded Baritone runtime.
4. Keep a current copy of the complete JAR in `libs/` after an approved build.
5. Do not modify a Prism instance unless the user explicitly requests it.
6. Do not weaken the default non-destructive Baritone policy or expose arbitrary
   local filesystem/reflection access through scenarios.
7. Update the handbook whenever commands, scenario actions, configuration,
   artifacts, output schemas, safety behavior, or operating procedures change.

