# The emit-to signature and its two destinations

**Canonical answer for:** `more-65` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-07.

## Question

What is the signature of `emit-to` as given on the paper sheet?

## Answer

`emit-to :: Path -> String -> nothing`.

One call prints the line to stdout and appends it to the log at the given path. The line reaches both destinations, so what the user saw survives the terminal that ran it.

## Evidence

- `docs/book/N11.md` (paper sheet).
- `~/Scripts/nushell-fp/mods/log.nu`.
