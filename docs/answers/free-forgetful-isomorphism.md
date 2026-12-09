---
title: "Free monoid adjunction: hom-set isomorphism between Mon and Set"
---
# What the free–forgetful isomorphism says about monoid homomorphisms

**Canonical answer for:** `more-94` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-07.

## Question

What does the isomorphism `Mon(F x, m) ≅ Set(x, U m)` say about homomorphisms `F x → m`?

## Answer

It says every monoid homomorphism from the free monoid `F x` to `m` corresponds to exactly one function from the generators `x` to the underlying set `U m`, and conversely. The free monoid imposes only the generated structure (unit and associativity), so an interpreter is determined entirely by where it sends each generator. This is the hom-set form of “free is left adjoint to forgetful”.

## Evidence

- `docs/book/H10.md`.
