-- Semantic hybrid index revision tracking for atomic sidecar invalidation.
CREATE TABLE IF NOT EXISTS semantic_index_state (
    singleton INTEGER PRIMARY KEY CHECK(singleton = 1),
    vectors_revision INTEGER NOT NULL DEFAULT 0
);
INSERT OR IGNORE INTO semantic_index_state(singleton, vectors_revision) VALUES (1, 0);

CREATE TRIGGER IF NOT EXISTS semantic_vectors_rev_ai AFTER INSERT ON semantic_vectors BEGIN
    UPDATE semantic_index_state SET vectors_revision = vectors_revision + 1 WHERE singleton = 1;
END;
CREATE TRIGGER IF NOT EXISTS semantic_vectors_rev_ad AFTER DELETE ON semantic_vectors BEGIN
    UPDATE semantic_index_state SET vectors_revision = vectors_revision + 1 WHERE singleton = 1;
END;
CREATE TRIGGER IF NOT EXISTS semantic_vectors_rev_au AFTER UPDATE ON semantic_vectors BEGIN
    UPDATE semantic_index_state SET vectors_revision = vectors_revision + 1 WHERE singleton = 1;
END;

PRAGMA user_version = 15;
