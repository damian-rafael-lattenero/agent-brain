# How KAP zipV accumulates validation errors

**Canonical answer for:** `kap-zipv-error-accumulation` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-07.
**Supersedes for this answer:** the generated `ValidatedOverloads.kt`, which remains the executable source.

## Question

How does KAP `zipV` accumulate errors from two `Either` computations instead of stopping at the first?

## Answer

`zipV` starts both computations concurrently with `async`, awaits both, and inspects the two `Either` values together. If both are `Right`, it applies the combining function. Otherwise it collects every `Either.Left` payload into a list and concatenates the `NonEmptyList` errors with `reduce { acc, nel -> acc + nel }`, then returns one `Either.Left` carrying all failures. A failure in the first computation therefore does not hide a failure in the second.

## Shape

```kotlin
fun <E, A, B, R> zipV(
    fa: suspend () -> Either<NonEmptyList<E>, A>,
    fb: suspend () -> Either<NonEmptyList<E>, B>,
    combine: (A, B) -> R,
): Kap<Either<NonEmptyList<E>, R>>
```

## Evidence

- `kap-arrow/src/main/kotlin/kap/ValidatedOverloads.kt`.
- `kap-arrow` tests for the accumulated validation laws.
