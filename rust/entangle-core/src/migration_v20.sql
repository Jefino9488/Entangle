-- Distinguish user-edited author metadata from values populated by Auto-sort.
-- Catalog refreshes may replace only non-manual author values.

ALTER TABLE document_metadata
    ADD COLUMN author_manual INTEGER NOT NULL DEFAULT 0
        CHECK(author_manual IN (0, 1));
