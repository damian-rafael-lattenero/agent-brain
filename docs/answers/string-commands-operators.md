# Nushell commands and operators for strings

**Canonical answer for:** `string-commands-operators` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-07.
**Supersedes for this answer:** the string type page and the operators chapter, which remain the upstream references.

## Question

Which common Nushell commands and operators operate on string values?

## Commands

- `str (subcommand)` — the string command family; `help str` lists every subcommand.
- `into string` — cast another value to text.
- `ansi strip` — remove ANSI escape sequences.
- `is-empty` and `is-not-empty` — test whether a string has no content.
- Most other `into <type>` commands accept strings as input.

## Operators

- `+` and `++` concatenate two strings; `+=` and `++=` concatenate into a variable.
- `==` and `!=` compare strings; `>`, `>=`, `<` and `<=` compare their order.
- `=~` / `like` and `!~` / `not-like` test a regular-expression match.
- `starts-with`, `ends-with`, `not-starts-with` and `not-ends-with` test the ends of a string.
- `in`, `has`, `not-in` and `not-has` test substring membership.

## Length units

`str length`, `str substring` and `str index-of` count UTF-8 bytes by default. Use `--chars` for Unicode scalar values or `--grapheme-clusters` for user-perceived characters.

## Evidence

- `nushell-kb/official/lang-guide/chapters/types/basic_types/string.md`.
- `nushell-kb/official/book/operators.md`.
