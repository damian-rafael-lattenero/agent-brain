# What is the value of the gate, answerGate, evidenceGate, and candidateGate in the production-recall suite

**Canonical answer for:** `more-18` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-07.

## Question

What are the values of `gate`, `answerGate`, `evidenceGate` and `candidateGate` in the production-recall suite?

## Answer

- `gate`: **0.6**
- `answerGate`: **0.7**
- `evidenceGate`: **0.8**
- `candidateGate`: **0.85**

The canonical target@5 gate is 0.6; the product gates are answer@5 0.70, evidence@5 0.80 and candidate-evidence@50 0.85.

## Evidence

- `evals/suites/production-recall.json`.
- `scripts/gen-production-suite.nu` (the historical generator).
