# Which StreamEffect carries taskId and config options

**Canonical answer for:** `more-55` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-07.

## Question

Which `StreamEffect` data class carries a `taskId` and a `List<ConfigOptionsUpdate.Option>`?

## Answer

`StreamEffect.RefreshMenu`:

```kotlin
data class RefreshMenu(
    val taskId: String,
    val options: List<ConfigOptionsUpdate.Option>,
) : StreamEffect
```

It refreshes the open menu for that task with the new config-option values.

## Evidence

- `modules/daemon/src/main/kotlin/dev/lattenero/bot/daemon/effects/StreamEffect.kt`.
