# Defining an extern for ssh with a signature in Nushell

**Canonical answer for:** `more-104` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-07.

## Question

How do you define an extern for the `ssh` command with a signature in Nushell?

## Answer

Declare it with `extern` and a typed signature, usually inside a module, then import it:

```nu
module "ssh extern" {
  export extern ssh [
    destination?: string
    -p: int
    -i: string
  ]
}
use "ssh extern" ssh
```

The signature gives positional parameters, flags and types; Nushell uses it for completions, parse-time type checking and syntax highlighting.

## Evidence

- `nushell-kb/official/book/externs.md`.
- `nushell-kb/official/commands/docs/extern.md`.
