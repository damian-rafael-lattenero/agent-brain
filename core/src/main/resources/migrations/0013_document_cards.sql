-- 0013_document_cards: an additive document-level representation for candidate recall.
-- Existing documents keep NULL cards until the next forced reindex, so deployment
-- never makes the established chunk legs unavailable. The card embedding uses the
-- configured dimension and is scanned exactly, like the chunk vector leg.
ALTER TABLE documents ADD COLUMN IF NOT EXISTS card_text text;
ALTER TABLE documents ADD COLUMN IF NOT EXISTS card_embed_model text;
ALTER TABLE documents ADD COLUMN IF NOT EXISTS card_embedding vector(__EMBED_DIM__);
