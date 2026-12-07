# Which KAP resilience operations the JMH benchmark covers

**Canonical answer for:** `kap-resilience-benchmarks` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-07.
**Supersedes for this answer:** the benchmark source file, which remains the executable receipt.

## Question

Which KAP resilience operations does the JMH benchmark compare against raw baselines?

## Answer

`ResilienceBenchmark` covers:

- `Schedule` and `retry(Schedule)`, including fixed and exponential policies;
- `bracket`, `bracketCase`, `guarantee` and `guaranteeCase`;
- `Resource` creation, composition and use;
- `CircuitBreaker`, including closed, open and half-open paths;
- `timeoutRace`, in both primary-wins and fallback-wins shapes;
- `raceQuorum`, including 2-of-5, 3-of-5 and overhead variants.

Every KAP benchmark has a `raw_` baseline, and Arrow-backed variants are included where applicable.

## Evidence

- `benchmarks/src/jmh/kotlin/kap/benchmarks/ResilienceBenchmark.kt`.
