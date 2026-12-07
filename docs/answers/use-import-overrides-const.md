# Why a module import can override a const declared before it

**Canonical answer for:** `use-import-overrides-const` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-07.

## Question

Why can importing a Nushell module with `use` override a `const` declared earlier in the script?

## Answer

Because the `use` statement's imported bindings are established when the parser processes the import, and an imported name **outranks** an earlier local `const` in the same scope. The order in the file decides it:

- `const CENSUS = ...` then `use module.nu *` → the module's `CENSUS` wins.
- `use module.nu *` then `const CENSUS = ...` → the local `const` wins.

There is no warning and no parse error; every later reference, including inside `def`s, resolves to the winning binding. The measured drill used a module exporting `[1 2 3]` and a local `[a b]`: the first order saw length 3, the second saw length 2.

## Evidence

- `nushell-kb/notes/nu-traps-2026-11-27.md`, trap 1, measured on Nushell 0.117.0.
