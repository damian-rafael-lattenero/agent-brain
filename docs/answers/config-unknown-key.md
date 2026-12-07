# What happens when config.json contains an unknown key

**Canonical answer for:** `config-unknown-key` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-07.

## Question

What happens when the config file contains an unknown key?

## Answer

It **fails loudly**. `Config.load()` rejects an unknown key with `ConfigException`; a typo must not silently degrade into a default and leave the running configuration different from what the file says. The only accepted keys are the declared configuration names.

## Evidence

- `core/src/main/kotlin/dev/lattenero/brain/config/Config.kt`.
- `docs/adr/ADR-002-configuration.md`.
