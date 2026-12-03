CREATE INDEX IF NOT EXISTS idx_documents_provider_locator ON documents(source_provider, source_locator);
CREATE INDEX IF NOT EXISTS idx_documents_content_hash ON documents(content_hash);
CREATE INDEX IF NOT EXISTS idx_documents_cache_lru ON documents(cached_locally, last_accessed_at);

PRAGMA user_version = 13;
