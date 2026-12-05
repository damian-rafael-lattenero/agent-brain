# Which endpoint shows quarantined memory turns

**Canonical answer for:** `quarantine-http-endpoint` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-05 against the HTTP routes.
**Supersedes for this answer:** the endpoint list in `docs/adr/ADR-008-memory.md`. The ADR stays on disk.

## Question

Which endpoint shows quarantined memory turns?

## Answer

**`GET /memory/quarantine`** on the brain, `http://127.0.0.1:8765/memory/quarantine`. It returns the quarantined entries, newest evidence of what the model produced and why it was rejected. An optional `?limit=N` bounds how many come back.

## Details

- The route is a read surface over `memory_quarantine`: each entry carries the raw model text and the recorded reason, which is what makes a rejection debuggable instead of silent.
- The same data is available from the CLI with `memory quarantine`.
- Companion endpoints: `/memory/status` for counts and worker state, and `/memory/recent` for accepted memories. Neither replaces `/memory/quarantine`, which is the only one that shows the rejected raw payloads.
- Quarantine is where invalid extraction output, template-echo and truncated JSON land; a provider outage alone does not create a quarantine row.

## Evidence

- `core/src/main/kotlin/dev/lattenero/brain/http/Server.kt`: `get("/memory/quarantine")` with the `limit` parameter, responding from `memory.quarantined(limit)`.
- `docs/adr/ADR-008-memory.md`: the observable memory surface, including `GET /memory/quarantine` and the `memory quarantine` CLI.
- `docs/answers/quarantine-reasons.md`: why rows land in quarantine.
