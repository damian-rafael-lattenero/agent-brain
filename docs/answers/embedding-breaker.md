---
title: "Embedding circuit breaker: opens after five failures and fails fast"
---
# When the embedding circuit breaker opens and fails fast

**Canonical answer for:** `circuit-breaker-literal` and `circuit-breaker-open-paraphrase` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-07.
**Supersedes for these answers:** `core/src/main/kotlin/dev/lattenero/brain/embeddings/ProviderResilience.kt`, which remains the implementation.

## Question

After how many consecutive failures does the embedding circuit breaker open, and when does it fail fast?

## Answer

The embedding breaker opens after **5 consecutive failures**: `DEFAULT_BREAKER_FAILURES = 5`. While open, every call **fails fast without contacting the provider**. After `DEFAULT_BREAKER_RESET = 30 seconds` it moves to HalfOpen and admits a probe; the circuit closes only after **2 consecutive successful HalfOpen probes** (`DEFAULT_BREAKER_SUCCESS_THRESHOLD = 2`), because one success from a provider that breaks again would flap the breaker.

## Failure accounting

An open breaker is a provider failure: the memory worker defers the turn without spending its extraction attempt budget, because the failure is the provider's self-healing state, not progress on the turn.

## Evidence

- `core/src/main/kotlin/dev/lattenero/brain/embeddings/ProviderResilience.kt`.
- `core/src/main/kotlin/dev/lattenero/brain/memory/MemoryWorker.kt` (`fromOpenBreaker`).
