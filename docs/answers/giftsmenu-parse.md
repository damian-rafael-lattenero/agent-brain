# What GiftsMenu.parse returns when the JSON plane is missing or broken

**Canonical answer for:** `more-3` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-07.

## Question

What does `GiftsMenu.parse` return when the JSON plane is missing or broken?

## Answer

It returns **`EMPTY`** — the silence branch, never an exception. If the JSON is null, unparsable or not a JSON object, `parse` returns `EMPTY`. When the plane parses, reset gifts are filtered to `expireAt > now` and sorted ascending; offers are deduplicated by `planId` with the preview row winning over the marketing action.

## Evidence

- `modules/channel/src/main/kotlin/dev/lattenero/bot/channel/GiftsMenu.kt`.
