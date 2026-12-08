# Kotlin compiler execution strategies

**Canonical answer for:** `more-1` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-07.

## Question

What are the two Kotlin compiler execution strategies, and where does the Kotlin compiler run in each?

## Answer

- **Kotlin daemon**: the compiler runs inside its own daemon process. It is the default and fastest strategy in Gradle and Maven; the daemon can be shared between build processes and parallel compilations.
- **In process**: the compiler runs inside the Gradle daemon process, sharing its heap.

If communication with the Kotlin daemon fails, the compiler falls back to the in-process strategy unless the fallback is disabled.

## Evidence

- `kotlin-kb/official/docs/topics/compiler/compiler-execution-strategy.md`.
