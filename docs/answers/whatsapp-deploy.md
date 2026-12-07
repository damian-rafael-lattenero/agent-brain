# What the WhatsApp deploy verifies and what it never touches

**Canonical answer for:** `whatsapp-deploy-verification` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-07.
**Supersedes for this answer:** `scripts/deploy-whatsapp.nu`, which remains the executable source.

## Question

What does the WhatsApp deploy verify after restart, and which components does it deliberately never touch?

## Answer

`scripts/deploy-whatsapp.nu` deploys **only the WhatsApp bot (whatsdigest)**. After restart it **verifies the heartbeat**, then reports success with the groups bot greeting on boot and the log at `~/.zcode/bot-kotlin/logs/deploy-whatsapp.log`.

It deliberately **never touches the ZCode fork or the ZCode mirror bot**. The golden rule is one deploy per change; if the fork or mirror bot also changed, a different deploy carries those components.

## Evidence

- `scripts/deploy-whatsapp.nu`.
