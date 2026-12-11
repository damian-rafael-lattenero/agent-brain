-- 0019_index_runs: the health check asks "when did the index last RUN?",
-- not "when did content last change?" — a quiet corpus is not a stale index.
CREATE TABLE IF NOT EXISTS index_runs (
  id BIGSERIAL PRIMARY KEY,
  ran_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  documents INTEGER NOT NULL,
  indexed INTEGER NOT NULL,
  unchanged INTEGER NOT NULL,
  failed INTEGER NOT NULL,
  duration_ms BIGINT NOT NULL
);
