-- 0015_document_questions: Doc2Query as a stored derived field.
-- The questions are generated once from the document, cached with the model
-- that produced them, and folded into the document card before its embedding.
-- The original document remains the cited evidence; nothing is replaced.
ALTER TABLE documents ADD COLUMN IF NOT EXISTS questions_text text;
ALTER TABLE documents ADD COLUMN IF NOT EXISTS questions_model text;
