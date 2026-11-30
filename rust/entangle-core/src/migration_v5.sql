-- Read-only FTS vocabulary supplies document frequencies for paragraph-level ranking.
CREATE VIRTUAL TABLE passage_terms USING fts5vocab(passages_fts, 'row');
CREATE INDEX passages_edition_page_ordinal ON passages(edition_id, page_number, ordinal);
PRAGMA user_version = 5;
