-- 0012_memory_reconcile: make the verdict pass durable and cover the merge band.
-- BEFORE this migration, insert-time dedup merged every pair at or above 0.90
-- before the reconciler saw it; a status flip measuring 0.94 therefore became
-- the stale row. New rows are now inserted provisionally and reconciled against
-- the FULL semantic band in [0.80, 1.0]; a skipped verdict (chat outage) leaves
-- the row pending for a later pass instead of losing the update.
--
-- Existing rows already lived through the old semantics: stamping them as
-- reconciled keeps the first startup after the migration from sending every
-- historical row through the judge. New inserts omit reconciled_at and are
-- therefore pending by construction.
ALTER TABLE memories ADD COLUMN IF NOT EXISTS reconciled_at timestamptz;
ALTER TABLE memories ADD COLUMN IF NOT EXISTS reconcile_attempts int NOT NULL DEFAULT 0;

UPDATE memories SET reconciled_at = now() WHERE reconciled_at IS NULL;

-- The worker's bounded queue: live, unresolved rows, oldest first.
CREATE INDEX IF NOT EXISTS memories_reconcile_pending
  ON memories (created_at, id)
  WHERE reconciled_at IS NULL AND invalid_at IS NULL;
