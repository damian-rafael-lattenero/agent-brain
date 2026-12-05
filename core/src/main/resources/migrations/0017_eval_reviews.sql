-- 0017_eval_reviews: additive human adjudication for failed retrieval cases.
-- One row per (run_id, case_id), with the complete CaseResult preserved as
-- evidence. A null label is pending; yes/no/unsure are terminal for that run.
CREATE TABLE IF NOT EXISTS eval_reviews (
  run_id      uuid NOT NULL,
  case_id     text NOT NULL,
  suite       text NOT NULL,
  kind        text NOT NULL,
  model       text NOT NULL,
  case_result jsonb NOT NULL,
  label       text,
  created_at  timestamptz NOT NULL DEFAULT now(),
  decided_at  timestamptz,
  PRIMARY KEY (run_id, case_id),
  CHECK (kind IN ('recall', 'grounded')),
  CHECK (label IS NULL OR label IN ('yes', 'no', 'unsure')),
  CHECK ((label IS NULL) = (decided_at IS NULL))
);

CREATE INDEX IF NOT EXISTS eval_reviews_pending ON eval_reviews (created_at, case_id)
  WHERE label IS NULL;
