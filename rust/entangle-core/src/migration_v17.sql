-- Remove generated boilerplate CO_OCCURS_WITH rows (now computed on-demand from concept_mentions),
-- preserving any user-reviewed, scoped, trail-referenced, or non-deterministic CO_OCCURS_WITH assertions.
-- Also remove redundant non-neural passage_embeddings rows for passages already covered by semantic_vectors.
DELETE FROM assertions
WHERE provenance = 'deterministic'
  AND verification_status = 'observed-co-occurrence'
  AND review_status = 'observed'
  AND predicate = 'CO_OCCURS_WITH'
  AND claim_summary LIKE 'Observed co-occurrence of %'
  AND NOT EXISTS (SELECT 1 FROM assertion_reviews ar WHERE ar.assertion_id = assertions.id)
  AND NOT EXISTS (SELECT 1 FROM scope_memberships sm WHERE sm.entity_type = 'assertion' AND sm.entity_id = assertions.id)
  AND NOT EXISTS (SELECT 1 FROM research_trail_steps rt WHERE rt.step_kind = 'assertion' AND rt.entity_id = assertions.id);

DELETE FROM relationships
WHERE relationship_type = 'CO_OCCURS_WITH'
  AND NOT EXISTS (SELECT 1 FROM assertions a WHERE a.relationship_id = relationships.id);

DELETE FROM passage_embeddings
WHERE is_neural = 0
  AND EXISTS (SELECT 1 FROM semantic_vectors sv WHERE sv.passage_id = passage_embeddings.passage_id);

PRAGMA user_version = 17;
