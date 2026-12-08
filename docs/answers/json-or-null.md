# How json-or-null decides between parsed value and null

**Canonical answer for:** `more-45` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-07.

## Question

How does `json-or-null` decide whether to return the parsed value or null?

## Answer

It parses with `from json` inside `try`, then checks the **runtime shape** with `describe`. The caller names the wanted shape; a `list` request accepts both `list...` and `table...` (a uniform record array describes as a table). If the described shape starts with the wanted shape, it returns the parsed value; otherwise it returns `null`.

This exists because `from json` is lenient: a non-JSON body answers the original string instead of failing. The shape check prevents a garbage or wrong-shaped body from reaching a typed caller.

## Evidence

- `lib/json-lines.nu` (`json-or-null`).
