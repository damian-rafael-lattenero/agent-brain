# Which spellings parseSpelling accepts

**Canonical answer for:** `more-84` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-07.

## Question

Which string spellings does `parseSpelling` accept as true and as false?

## Answer

After `trim().lowercase()`:

- **true:** `true`, `on`, `yes`, `1`
- **false:** `false`, `off`, `no`, `0`

Any other spelling is not recognized and leaves the knob in its honest OFF/default branch with a warning.

## Evidence

- `modules/daemon/src/main/kotlin/dev/lattenero/bot/daemon/PollKnob.kt` (`parseSpelling`).
