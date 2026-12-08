# What a receiver is in Kotlin extension functions

**Canonical answer for:** `more-70` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-07.

## Question

What is a receiver in the context of Kotlin extension functions?

## Answer

The receiver is **the object the function is called on**. In `"hello".bold()`, the string `"hello"` is the receiver. Inside an extension function the receiver is available as `this`; an extension function declares its receiver type before the function name, and it is called as if it were a member of that type.

## Evidence

- `kotlin-kb/official/docs/topics/tour/kotlin-tour-intermediate-extension-functions.md`.
