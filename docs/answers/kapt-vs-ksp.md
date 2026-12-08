# When to use kapt instead of KSP

**Canonical answer for:** `more-97` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-07.

## Question

When should I use kapt instead of KSP according to the TL;DR?

## Answer

Use **kapt** when the required Java annotation processor **does not support KSP yet** (and you have a Gradle project). Use **KSP** when the processor supports it. kapt exists for existing Java annotation processors and works with Maven and Gradle.

## Evidence

- `kotlin-kb/official/docs/topics/compiler-plugins/kapt.md`.
