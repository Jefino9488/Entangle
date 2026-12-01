ALTER TABLE documents ADD COLUMN category_manual INTEGER NOT NULL DEFAULT 0 CHECK(category_manual IN (0,1));
-- Older versions did not distinguish manual assignments from automatic ones.
UPDATE documents SET category_manual=1 WHERE category_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS passages_edition_page_ordinal ON passages(edition_id,page_number,ordinal);
ALTER TABLE documents ADD COLUMN pdf_next_page INTEGER NOT NULL DEFAULT 0;
ALTER TABLE documents ADD COLUMN pdf_page_count INTEGER NOT NULL DEFAULT 0;
ALTER TABLE documents ADD COLUMN pdf_skipped_pages INTEGER NOT NULL DEFAULT 0;
PRAGMA user_version = 9;
