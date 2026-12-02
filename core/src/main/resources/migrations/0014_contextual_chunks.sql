-- 0014_contextual_chunks: additive contextual retrieval.
-- A document context is generated once, stored with the document, and copied
-- to each chunk that embeds and indexes it. The served content stays untouched;
-- indexed_tsv is the full-text surface that includes the context. Existing rows
-- have NULL context, so indexed_tsv equals content_tsv until reindexed.
ALTER TABLE documents ADD COLUMN IF NOT EXISTS context_text text;
ALTER TABLE documents ADD COLUMN IF NOT EXISTS context_model text;
ALTER TABLE documents ADD COLUMN IF NOT EXISTS context_origin text;

ALTER TABLE chunks ADD COLUMN IF NOT EXISTS context_text text;
ALTER TABLE chunks ADD COLUMN IF NOT EXISTS indexed_tsv tsvector
  GENERATED ALWAYS AS (to_tsvector('simple', coalesce(context_text, '') || ' ' || content)) STORED;

CREATE INDEX IF NOT EXISTS chunks_indexed_tsv ON chunks USING gin (indexed_tsv);
