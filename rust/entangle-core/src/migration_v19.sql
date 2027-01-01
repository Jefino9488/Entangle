-- User-controlled book metadata and reading lifecycle.
-- Keep mutable user state separate from immutable document identity so backup and migration
-- changes stay local to this table.

CREATE TABLE IF NOT EXISTS document_metadata (
    document_id TEXT PRIMARY KEY NOT NULL REFERENCES documents(id) ON DELETE CASCADE,
    reading_status TEXT NOT NULL DEFAULT 'unread'
        CHECK(reading_status IN ('unread', 'want_to_read', 'reading', 'finished', 'paused')),
    progress_fraction REAL
        CHECK(progress_fraction IS NULL OR (progress_fraction >= 0.0 AND progress_fraction <= 1.0)),
    rating INTEGER
        CHECK(rating IS NULL OR rating BETWEEN 1 AND 5),
    author TEXT,
    series_name TEXT,
    series_index REAL CHECK(series_index IS NULL OR series_index >= 0.0),
    description TEXT,
    finished_at TEXT
);

CREATE INDEX IF NOT EXISTS idx_document_metadata_reading_status
    ON document_metadata(reading_status);
CREATE INDEX IF NOT EXISTS idx_annotations_created_at
    ON annotations(created_at DESC, id);

WITH backfill AS (
    SELECT
        d.id AS document_id,
        CASE
            WHEN d.last_read_at IS NOT NULL THEN 'reading'
            ELSE 'unread'
        END AS reading_status,
        CASE
            WHEN d.pdf_page_count > 0
                AND (r.page_index > 0 OR d.last_read_at IS NOT NULL)
                THEN min(1.0, (r.page_index + 1.0) / d.pdf_page_count)
            WHEN passage_count > 0
                AND (r.page_index > 0 OR d.last_read_at IS NOT NULL)
                THEN min(1.0, (r.page_index + 1.0) / passage_count)
            ELSE NULL
        END AS progress_fraction
    FROM documents d
    JOIN reading_positions r ON r.document_id = d.id
    LEFT JOIN (
        SELECT e.document_id, COUNT(DISTINCT p.ordinal) AS passage_count
        FROM passages p
        JOIN document_editions e ON e.id = p.edition_id
        GROUP BY e.document_id
    ) passage_totals ON passage_totals.document_id = d.id
)
INSERT OR IGNORE INTO document_metadata(document_id, reading_status, progress_fraction)
SELECT document_id, reading_status, progress_fraction
FROM backfill;
