# The ram-clean LOG_FILE and where its runs append

**Canonical answer for:** `more-60` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-07.

## Question

What is the value of `LOG_FILE`, and where does every run append its log?

## Answer

`LOG_FILE = "/Users/lattenero/Library/Logs/ram-clean.log"`. Every run appends there through `emit-to $LOG_FILE $line`, which also prints the same line to stdout. The receipt therefore survives the terminal that ran the cleanup.

## Evidence

- `scripts/ram-clean.nu` (`LOG_FILE`, `emit-to`).
