# What the audit says about the while(true) in Questions.nextShortId

**Canonical answer for:** `more-37` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-07.

## Question

What does the audit say about the `while(true)` in `Questions.nextShortId`?

## Answer

It is **not** an unbounded spin: it is a **bounded collision probe**. The loop tries an id, detects a collision, and stops after at most `cap + 1` attempts. The audit classifies it as a permitted bounded loop, not as an open-ended busy wait; `runBlocking` hits are entry-point bridges and the raw `Thread` is the JDK HttpServer's executor shape.

## Evidence

- `docs/audit/concurrency-findings.md`.
- `modules/channel/src/main/kotlin/dev/lattenero/bot/channel/Questions.kt`.
