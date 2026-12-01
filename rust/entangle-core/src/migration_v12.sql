CREATE TABLE semantic_model (
    selected INTEGER PRIMARY KEY CHECK(selected = 1),
    fingerprint TEXT NOT NULL CHECK(length(fingerprint) = 64),
    model_id TEXT NOT NULL,
    model_version TEXT NOT NULL,
    dimensions INTEGER NOT NULL CHECK(dimensions BETWEEN 1 AND 4096),
    embedding_version INTEGER NOT NULL,
    auto_index INTEGER NOT NULL DEFAULT 0 CHECK(auto_index IN (0,1)),
    last_error TEXT,
    UNIQUE(fingerprint, dimensions, embedding_version)
);

CREATE TABLE semantic_vectors (
    passage_id TEXT PRIMARY KEY REFERENCES passages(id) ON DELETE CASCADE,
    fingerprint TEXT NOT NULL,
    dimensions INTEGER NOT NULL,
    embedding_version INTEGER NOT NULL,
    vector_blob BLOB NOT NULL CHECK(typeof(vector_blob) = 'blob' AND length(vector_blob) = dimensions * 4),
    checksum INTEGER NOT NULL,
    FOREIGN KEY(fingerprint, dimensions, embedding_version)
        REFERENCES semantic_model(fingerprint, dimensions, embedding_version) ON DELETE CASCADE
);

CREATE TRIGGER semantic_vector_text_update AFTER UPDATE OF text ON passages
WHEN old.text IS NOT new.text BEGIN
    DELETE FROM semantic_vectors WHERE passage_id = new.id;
END;

PRAGMA user_version = 12;
