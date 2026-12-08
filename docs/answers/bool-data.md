# How Bool is defined with the data keyword

**Canonical answer for:** `more-14` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-07.

## Question

How is the `Bool` type defined using the `data` keyword in the standard library?

## Answer

```haskell
data Bool = False | True
```

`Bool` has two nullary value constructors, `False` and `True`. Because `False` is declared first, the derived ordering makes `True > False`; pattern matching on the constructors is ordinary case analysis.

## Evidence

- `haskell-kb/official/lyah/source_md/making-our-own-types-and-typeclasses.md`.
