# Where the judge's secrets live after a deploy rewrites the plist

**Canonical answer for:** `judge-secrets-durable` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-05.
**Supersedes for this answer:** the configuration summary in `docs/adr/ADR-002-configuration.md` and the plist construction in `DeploySpawn.kt`. Both stay on disk; the ADR remains the configuration contract.

## Question

Where do the judge's secrets live after a deploy that rewrites the plist?

## Answer

Outside the plist, in the **environment** and in a **file** the deploy does not rewrite. The durable local copy is `~/.zcode/agent-brain/judge-api-key`; deploy and eval tooling read that file into the child process environment, so rewriting the LaunchAgent plist cannot erase the secret.

## Details

- Configuration resolves each knob as `AB_<NAME>` environment variable, then `~/.zcode/agent-brain/config.json`, then defaults. Secrets are special: they are environment-only and never land in the config file.
- The judge keys (`OPENCODE_API_KEY`, `JUDGE_API_KEY`, plus the deprecated `GLM_API_KEY` and `ZAI_API_KEY`) are supplied to the process as environment variables. The plist carries only what the build needs (HOME, JAVA_HOME, PATH), not the secrets.
- `~/.zcode/agent-brain/judge-api-key` lives under the agent-brain state directory, outside the repository. A deploy regenerates the plist and re-reads the file, so the secret survives every deploy.
- Secrets never appear in `/health` or CLI output; `snapshot()` redacts them.

## Evidence

- `docs/adr/ADR-002-configuration.md` (env over file over defaults; secrets environment-only and redacted).
- `zcode-bot-kotlin/modules/daemon/.../DeploySpawn.kt` (the plist carries HOME, JAVA_HOME and PATH, not secrets).
- The live eval and deploy scripts read `~/.zcode/agent-brain/judge-api-key` into the child environment.
