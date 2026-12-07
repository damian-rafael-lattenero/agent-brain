# Why chat_timeout_s was dead and who cut first

**Canonical answer for:** `why-chat-timeout-dead` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-07.
**Supersedes for this answer:** the dead-knob paragraph in `docs/ai-engineering-map-and-dictionary.md`, which remains the full narrative.

## Question

Why did `chat_timeout_s` not work, and who was cutting first?

## Answer

`chat_timeout_s` was configured at 240 seconds, but the chat call did not own its HTTP client. It rode the **shared HTTP client**, whose request timeout was 60 seconds. That client cut the call first, so the longer chat timeout never governed the wire: the configuration said 240 and the transport stopped at 60.

The cure is ownership: chat and judge calls have a dedicated client built from `chat_timeout_s`, while the shared client keeps the fast embedding and outbound HTTP legs. The knob is now verified by measuring who actually cuts first.

## Evidence

- `docs/ai-engineering-map-and-dictionary.md` (the dead-knob lesson).
- `core/src/main/kotlin/dev/lattenero/brain/Brain.kt` (the dedicated chat HTTP client).
- `core/src/main/kotlin/dev/lattenero/brain/config/Config.kt` (`chat_timeout_s`, `http_timeout_s`).
