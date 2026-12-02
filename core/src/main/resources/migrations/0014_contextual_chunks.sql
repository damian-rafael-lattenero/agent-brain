-- 0014_contextual_chunks: additive contextual retrieval.
-- A document context is generated once, stored with the document, and copied
-- to each chunk that embeds and indexes it. The served content stays untouched;
-- indexed_tsv is the full-text surface that includes the context. Existing rows
-- have NULL context, so indexed_tsv equals content_tsv until reindexed.
--
-- Docker's default 64 MB /dev/shm cannot hold the parallel worker segment the
-- generated-column index build requests on the production table; the migration
-- runs its rewrite and index serially inside this transaction.
SET LOCAL max_parallel_workers_per_gather = 0;
SET LOCAL max_parallel_maintenance_workers = 0;

ALTER TABLE documents ADD COLUMN IF NOT EXISTS context_text text;
ALTER TABLE documents ADD COLUMN IF NOT EXISTS context_model text;
ALTER TABLE documents ADD COLUMN IF NOT EXISTS context_origin text;

ALTER TABLE chunks ADD COLUMN IF NOT EXISTS context_text text;
ALTER TABLE chunks ADD COLUMN IF NOT EXISTS indexed_tsv tsvector
  GENERATED ALWAYS AS (to_tsvector('simple', coalesce(context_text, '') || ' ' || content)) STORED;

CREATE INDEX IF NOT EXISTS chunks_indexed_tsv ON chunks USING gin (indexed_tsv);
