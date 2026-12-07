# How the black-box driver reads the Telegram chat back

**Canonical answer for:** `telegram-readback-paraphrase` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-07.
**Supersedes for this answer:** the tier-five paragraphs in `README.md`, which remain the full test overview.

## Question

How does the black-box driver read the chat back?

## Answer

The tier-five driver is a Python process, `tools/e2e-real/driver.py`, using **Telethon** over MTProto. It signs in with the owner's account session, sends real messages, **waits for the bot's replies**, and reads the conversation back exactly as the owner would. It then asserts the flow: `/brain status` before and after a turn, and a stated preference recalled by `/memory` on a later turn.

## Details

- `RealTelegramBB` runs the driver; the nightly `.github/workflows/e2e-real.yml` runs the same driver from the cloud.
- The driver receives `AB_TG_API_ID`, `AB_TG_API_HASH`, `AB_TG_SESSION` and `AB_TG_BOT`; the session grants full account access and rotates like a password.
- MTProto is used only by the black-box test account, never by the bot's production path.
- The workflow is informational by design; the hard gate is tier 4.

## Evidence

- `README.md` (tier 5).
- `.github/workflows/e2e-real.yml`.
- `tools/e2e-real/driver.py`.
