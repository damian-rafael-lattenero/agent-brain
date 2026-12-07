# Configuration resolution and unknown keys

**Canonical answer for:** `config-unknown-key` and `config-precedence` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-07.
**Supersedes for these answers:** `docs/adr/ADR-002-configuration.md` and `core/src/main/kotlin/dev/lattenero/brain/config/Config.kt`.

## Unknown key

An **unknown key** in `config.json` **fails loudly** with `ConfigException`. A typo must not silently fall back to a default, because that would make the configuration lie about what is running.

## Precedence

Each knob resolves in this order:

1. environment variable `AB_<NAME>`;
2. the JSON value in `config.json`;
3. the declared `DEFAULTS` value.

Environment wins over file, and file wins over defaults. Closed-domain values are validated at startup; an invalid value fails loudly instead of degrading.

## Evidence

- `core/src/main/kotlin/dev/lattenero/brain/config/Config.kt` (`ConfigReader`, `DEFAULTS`).
- `docs/adr/ADR-002-configuration.md`.
