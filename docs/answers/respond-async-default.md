# Default status of RoutingCall.respondAsync

**Canonical answer for:** `more-101` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-07.

## Question

What is the default value of the `status` parameter in `RoutingCall.respondAsync`?

## Answer

`HttpStatusCode.OK`:

```kotlin
suspend inline fun <reified T : Any> RoutingCall.respondAsync(
    status: HttpStatusCode = HttpStatusCode.OK,
    ...
)
```

A caller that does not pass `status` responds with HTTP 200.

## Evidence

- `kap/kap-ktor/src/main/kotlin/kap/ktor/RespondAsync.kt`.
