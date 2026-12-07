# Launchd settings in the deploy one-shot plist

**Canonical answer for:** `deploy-plist-runatload` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-07.
**Supersedes for this answer:** `modules/daemon/src/main/kotlin/dev/lattenero/bot/daemon/DeploySpawn.kt`, which remains the implementation.

## Question

Which launchd settings does the deploy one-shot plist pin?

## Answer

The deploy job's plist pins:

- `RunAtLoad` = **true**: the job runs once when launchd loads it.
- **No `KeepAlive`**: a deploy runs once, never in a loop. The source comment states “RunAtLoad, NO KeepAlive (a deploy runs once, never in a loop)”.
- The job's label and its own log path, so the deploy's words land in `deploy-daemon.log` (or `deploy-fork.log` / `deploy-whatsapp.log` for their sibling jobs).

The daemon itself is the long-lived job with `KeepAlive`; the deploy job is deliberately the opposite.

## Evidence

- `modules/daemon/src/main/kotlin/dev/lattenero/bot/daemon/DeploySpawn.kt` (`plist()` and the one-shot comment).
