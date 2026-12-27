-- 0020_corrections_attempts: bound degraded-extraction retries on corrections.
-- Blank-input rows (stop/cancel bus events carry no words by design) are parked
-- at status 'no-rule' on their first pass instead of retried forever. Judge-degraded
-- rows bump attempts on each failed extraction and park at 'no-rule' once attempts
-- reaches the worker's maxAttempts. Provider outages (deferred) leave the row
-- untouched, so attempts stays 0 for them.
ALTER TABLE corrections ADD COLUMN IF NOT EXISTS attempts integer NOT NULL DEFAULT 0;
