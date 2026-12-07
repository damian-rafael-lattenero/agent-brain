# How the spectator reduces session records into narrator updates

**Canonical answer for:** `spectator-record-fold` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-07.
**Supersedes for this answer:** `modules/daemon/src/main/kotlin/dev/lattenero/bot/daemon/spectator/SpectatorCore.kt`.

## Question

How does the spectator reduce session records into narrator updates for the active turn?

## Answer

`SpectatorCore.processRecord` is the pure reducer. It takes one session record, the current `SpectatorState` and the spectator config, and returns the next state plus the narrator messages to emit. It pins **the turn born after startup**, ignores records from other turns, and narrates intermediate tool-call steps. The final stop is handled by the renderer path, so it is not duplicated. The state carries the pinned turn id, its start time, step count, the noticed flag and the title; effects (DB reads, channel writes) live outside this pure core.

## Evidence

- `modules/daemon/src/main/kotlin/dev/lattenero/bot/daemon/spectator/SpectatorCore.kt` (`processRecord`, `SpectatorState`).
- `modules/daemon/src/main/kotlin/dev/lattenero/bot/daemon/spectator/SpectatorWatch.kt` (the effect edge).
