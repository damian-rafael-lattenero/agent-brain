# How validatePassword accumulates weak-password errors

**Canonical answer for:** `more-75` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-07.

## Question

How does `validatePassword` collect multiple `RegError.WeakPassword` errors into a `NonEmptyList`?

## Answer

It checks each condition independently — length under 8, missing digit, missing uppercase — and appends a separate `RegError.WeakPassword` to a list for each failure. If the list is empty it returns the valid password; otherwise it returns:

```kotlin
Either.Left(NonEmptyList(errors.first(), errors.drop(1)))
```

So `"abc"` yields all three failures in one `NonEmptyList` instead of stopping at the first.

## Evidence

- `kap/examples/validated-registration/src/main/kotlin/Main.kt` (`validatePassword`).
