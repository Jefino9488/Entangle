CREATE TABLE categories (
    id TEXT PRIMARY KEY NOT NULL,
    name TEXT NOT NULL COLLATE NOCASE UNIQUE CHECK(length(trim(name)) > 0)
);
ALTER TABLE documents ADD COLUMN category_id TEXT REFERENCES categories(id) ON DELETE SET NULL;
ALTER TABLE documents ADD COLUMN last_read_at TEXT;
CREATE INDEX documents_category ON documents(category_id);
CREATE INDEX mentions_concept_passage ON concept_mentions(concept_id, passage_id);
PRAGMA user_version = 3;
