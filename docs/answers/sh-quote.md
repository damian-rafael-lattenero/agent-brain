# What sh-quote does to a single quote

**Canonical answer for:** `more-25` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-07.

## Question

What does `sh-quote` do to a single quote in a string?

## Answer

It wraps the whole string in POSIX single quotes and rewrites every embedded single quote as `'\''`: close the quote, emit an escaped literal quote, reopen the quote. The result is one shell word that can never split or interpolate, even when the original contains quotes.

## Evidence

- `lib/deploy-all.nu` (`sh-quote`).
