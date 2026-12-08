# The Law runs field in the canonical note template

**Canonical answer for:** `more-66` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-07.

## Question

What is the purpose of the “Law runs” field, and what path format does it use?

## Answer

The **Law runs** field points at the executable law test for the concept, so every prose note carries the file that proves its laws. The path format is:

`../laws/test/Canon/<Id>.hs`

It sits in the template header beside Tier and Book ficha.

## Evidence

- `haskell-kb/notes/concepts/_TEMPLATE.md`.
