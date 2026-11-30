-- The honest usage log (the brain-instrument unit): WHERE a query came from.
-- 'agent' is every real caller (the default, so the backfill needs nothing);
-- 'probe' is the healthcheck's literal and 'eval' the fleet battery's corpus
-- leg — both insert PRE-GRADED with a marker verdict, so the usage sampler's
-- DISTINCT-question queue and the corpus doctor's denominator only ever see
-- real calls. Measured 29–30/11: without the source, one probe literal was
-- 10–11 of the 20 nightly-graded cases, two nights running.
ALTER TABLE rag_query_log ADD COLUMN IF NOT EXISTS source text NOT NULL DEFAULT 'agent';
