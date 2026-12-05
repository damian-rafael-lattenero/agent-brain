-- 0018_answer_evidence: the production answer lane joins the existing usage
-- log without changing retrieval metrics. Query rows keep NULL answer fields.
ALTER TABLE rag_query_log ADD COLUMN IF NOT EXISTS answer_status text;
ALTER TABLE rag_query_log ADD COLUMN IF NOT EXISTS answer_text text;
ALTER TABLE rag_query_log ADD COLUMN IF NOT EXISTS answer_citations text;
ALTER TABLE rag_query_log ADD COLUMN IF NOT EXISTS embed_model text;
ALTER TABLE rag_query_log ADD COLUMN IF NOT EXISTS chat_model text;
ALTER TABLE rag_query_log ADD COLUMN IF NOT EXISTS answer_failure text;

ALTER TABLE rag_query_log
  ADD CONSTRAINT rag_query_log_answer_status
  CHECK (answer_status IS NULL OR answer_status IN ('grounded', 'insufficient_evidence', 'invalid_model_output'));

ALTER TABLE rag_query_log
  ADD CONSTRAINT rag_query_log_answer_evidence
  CHECK (
    (answer_status IS NULL AND answer_text IS NULL AND answer_citations IS NULL
      AND embed_model IS NULL AND chat_model IS NULL AND answer_failure IS NULL)
    OR
    (answer_status IS NOT NULL AND answer_citations IS NOT NULL
      AND embed_model IS NOT NULL AND chat_model IS NOT NULL)
  );

ALTER TABLE rag_query_log
  ADD CONSTRAINT rag_query_log_answer_failure
  CHECK ((answer_status = 'invalid_model_output') = (answer_failure IS NOT NULL));

ALTER TABLE rag_query_log
  ADD CONSTRAINT rag_query_log_answer_text
  CHECK (answer_status IS NULL OR answer_status = 'invalid_model_output' OR answer_text IS NOT NULL);

-- Failed judged usage rows and answer-specific failures use the same terminal
-- yes/no/unsure adjudication contract as curated recall and grounded failures.
ALTER TABLE eval_reviews DROP CONSTRAINT IF EXISTS eval_reviews_kind_check;
ALTER TABLE eval_reviews
  ADD CONSTRAINT eval_reviews_kind_check CHECK (kind IN ('recall', 'grounded', 'usage'));
