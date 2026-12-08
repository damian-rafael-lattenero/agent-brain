# What fold-stderr returns for a missing or null stderr

**Canonical answer for:** `more-115` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-07.

## Question

What does `fold-stderr` return when the `stderr` field is missing or null?

## Answer

It returns the **empty string**. A missing or null stderr is the honest empty value, never a crash. A string stderr passes through; a list of lines is joined into one string.

## Evidence

- `Scripts/nushell-fp/mods/proc.nu` (`fold-stderr`, `ProcessRun`).
