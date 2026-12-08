# What all and any return for empty input

**Canonical answer for:** `more-34` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-07.

## Question

What does `all` return for empty input, and what does `any` return for empty input?

## Answer

- `all` returns **`true`** for empty input: every item vacuously matches.
- `any` returns **`false`** for empty input: no item can match.

Both short-circuit at the first item that settles the answer.

## Evidence

- `nushell-kb/official/lang-guide/chapters/filters/summarizing_lists.md`.
