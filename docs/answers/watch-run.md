# How watch-run waits for a GitHub Actions run

**Canonical answer for:** `more-87` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-07.

## Question

How does `watch-run` use `job spawn` and `job recv --timeout` to wait for a `gh run`?

## Answer

`watch-run` starts `gh run watch <id> --exit-status` inside a `job spawn`. The job blocks on the child process and sends the `ProcessResult` to the main thread. The main thread waits with `job recv --timeout $GH_BUDGET`: the job message is the completion event, and the timeout is the failure signal. There is no `sleep` and no polling loop. On timeout it reports the failure and returns false; otherwise it reads the run's conclusion/status JSON.

## Evidence

- `scripts/bump-consumers-on-release.nu` (`watch-run`).
