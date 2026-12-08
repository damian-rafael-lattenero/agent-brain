# What run-all returns when a test script exits non-zero

**Canonical answer for:** `more-15` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-07.

## Question

What does the `run-all` function return for a test script that exits non-zero?

## Answer

`run-all` runs every script and returns the list of **failing script paths**. A zero exit prints the script's stdout and contributes `null`; a non-zero exit prints the script's stderr and contributes that script path. The trailing `where {|s| $s != null}` removes the successes, so the caller receives only the failures.

## Evidence

- `test.nu` (`run-all`).
