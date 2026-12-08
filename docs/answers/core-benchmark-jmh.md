# JMH configuration on CoreBenchmark

**Canonical answer for:** `more-80` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-07.

## Question

What JMH annotations and benchmark mode are configured on the `CoreBenchmark` class?

## Answer

`CoreBenchmark` carries:

- `@BenchmarkMode(Mode.AverageTime)`
- `@OutputTimeUnit(TimeUnit.MILLISECONDS)`
- `@State(Scope.Benchmark)`
- `@Warmup(iterations = 3, time = 2, timeUnit = TimeUnit.SECONDS)`
- `@Measurement(iterations = 5, time = 2, timeUnit = TimeUnit.SECONDS)`
- `@Fork(1)`

Its `@Benchmark` methods compare raw, KAP and Arrow implementations across arities, latency and composition shapes.

## Evidence

- `benchmarks/src/jmh/kotlin/kap/benchmarks/CoreBenchmark.kt`.
