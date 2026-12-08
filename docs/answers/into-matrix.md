# Creating a matrix from a list of lists

**Canonical answer for:** `more-44` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-07.

## Question

How do you create a matrix from a list of lists using `into matrix`?

## Answer

```nu
[[1 2] [3 4] [5 6]] | into matrix
```

`into matrix` accepts a rectangular list of lists of numbers (or a numeric table) and converts every value to a float. Every inner list must have the same length, or it fails with `Inconsistent row lengths`. A table uses its first row's column names and order; later rows are looked up by those names.

## Evidence

- `nushell-kb/official/lang-guide/chapters/matrices.md`.
