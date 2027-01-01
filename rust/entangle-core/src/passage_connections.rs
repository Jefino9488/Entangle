use crate::{
    bibliography, clause_extraction, concept_extraction, index_typed_assertions_cached,
    passage_row, relevance, semantic, terminology, Concept, ConnectionFeedback, CoreError,
    GroupedReferences, GroupedRetrievalProfile, Passage, Reference, ReferenceEvidence,
    RelationshipType, ScoreBreakdown, Store, ASSERTION_INDEX_VERSION, PASSAGE_COLUMNS,
    PASSAGE_JOIN,
};
use rusqlite::{params, OptionalExtension, Row, TransactionBehavior};
use std::collections::{BTreeMap, BTreeSet, HashMap};
use std::time::Instant;

#[inline]
fn profile_start(enabled: bool) -> Option<Instant> {
    enabled.then(Instant::now)
}

#[inline]
fn elapsed_ms(started: Option<Instant>) -> f64 {
    started.map_or(0.0, |t| t.elapsed().as_secs_f64() * 1_000.0)
}

struct PassageAssertion {
    passage: Passage,
    relationship_id: String,
    subject_id: String,
    subject: String,
    predicate: String,
    object_id: String,
    object: String,
    negated: bool,
    modality: String,
    condition_text: String,
    review_status: String,
    provenance: String,
    quote: String,
    start: u32,
    end: u32,
}

/// Retrieval tuning knobs. They live together so quality/latency experiments change a named
/// value instead of scattered literals, and so tests can assert the caps stay coherent.
#[derive(Debug, Clone, Copy)]
struct LexicalTuning {
    /// Hard cap for callers asking for lexical neighbours.
    neighbor_result_cap: usize,
    /// Terms kept from the source passage when building a BM25 expression.
    bm25_expression_terms: usize,
    /// Oversampling factor when FTS is restricted to other books.
    other_books_fts_multiplier: usize,
    /// Minimum FTS oversample when FTS is restricted to other books.
    other_books_fts_floor: usize,
    /// Extra rows fetched when matches from the same book are allowed.
    same_book_fts_slack: usize,
    /// Highest-IDF terms kept in the word candidate expression.
    word_expression_terms: usize,
    /// Phrases kept in the phrase candidate expression.
    phrase_expression_terms: usize,
    /// Rarity threshold for retaining a phrase, relative to the corpus size.
    phrase_rarity_floor_scale: f64,
    /// Candidate rows kept for the word channel.
    word_candidate_limit: usize,
    /// Candidate rows kept for the phrase channel.
    phrase_candidate_limit: usize,
    /// Rows scanned for the word channel before falling back to an unbounded query.
    word_fts_cap: usize,
    /// Rows scanned for the phrase channel before falling back to an unbounded query.
    phrase_fts_cap: usize,
    /// Word candidates are only generated when the source has at least this many focus terms.
    min_focus_terms_for_words: usize,
    /// Shared terms shown in the explanation of a contextual match.
    shared_term_labels: usize,
    /// Hard cap for grouped references requested per channel.
    grouped_limit_cap: u32,
}

const LEXICAL_TUNING: LexicalTuning = LexicalTuning {
    neighbor_result_cap: 100,
    bm25_expression_terms: 20,
    other_books_fts_multiplier: 12,
    other_books_fts_floor: 192,
    same_book_fts_slack: 16,
    word_expression_terms: 18,
    phrase_expression_terms: 8,
    phrase_rarity_floor_scale: 2.5,
    word_candidate_limit: 64,
    phrase_candidate_limit: 36,
    word_fts_cap: 384,
    phrase_fts_cap: 192,
    min_focus_terms_for_words: 4,
    shared_term_labels: 6,
    grouped_limit_cap: 20,
};

/// Blend applied when lexical candidates are re-ranked with concept-overlap and vector evidence.
/// The lexical score is always kept as the floor.
const LEXICAL_BLEND_BASE: f64 = 0.6;
const CONCEPT_BLEND_SCALE: f64 = 0.35;
const VECTOR_BLEND_SCALE: f64 = 0.25;

/// Shared-phrase score: base + a bonus per word beyond two + a capped rarity bonus.
const PHRASE_SCORE_BASE: f64 = 0.11;
const PHRASE_SCORE_PER_WORD: f64 = 0.045;
const PHRASE_RARITY_CAP: f64 = 10.0;
const PHRASE_RARITY_SCALE: f64 = 0.012;

fn shared_phrase_score(word_count: usize, rarity: f64) -> f64 {
    PHRASE_SCORE_BASE
        + word_count.saturating_sub(2) as f64 * PHRASE_SCORE_PER_WORD
        + rarity.min(PHRASE_RARITY_CAP) * PHRASE_RARITY_SCALE
}

const ASSERTION_COLUMNS: &str = "r.id, r.source_concept_id, cs.label, r.relationship_type,
    r.target_concept_id, co.label, a.negated, a.modality, a.condition_text, a.review_status, a.provenance,
    ev.excerpt_quote, ev.start_offset, ev.end_offset";
const ASSERTION_LABELS: &str =
    "JOIN concepts cs ON cs.id=r.source_concept_id JOIN concepts co ON co.id=r.target_concept_id";
const GROUNDED: &str = "r.relationship_type <> 'CO_OCCURS_WITH'
    AND a.review_status <> 'rejected'
    AND (a.provenance IN ('deterministic-linguistic', 'reader') OR a.review_status='user-confirmed')
    AND ev.start_offset IS NOT NULL AND ev.end_offset IS NOT NULL AND ev.excerpt_quote <> ''";

impl PassageAssertion {
    fn from_row(row: &Row<'_>) -> rusqlite::Result<Self> {
        Ok(Self {
            passage: passage_row(row)?,
            relationship_id: row.get(12)?,
            subject_id: row.get(13)?,
            subject: row.get(14)?,
            predicate: row.get(15)?,
            object_id: row.get(16)?,
            object: row.get(17)?,
            negated: row.get(18)?,
            modality: row.get(19)?,
            condition_text: row.get(20)?,
            review_status: row.get(21)?,
            provenance: row.get(22)?,
            quote: row.get(23)?,
            start: row.get(24)?,
            end: row.get(25)?,
        })
    }

    fn evidence(&self, from_reading_passage: bool) -> Option<ReferenceEvidence> {
        let actual = self
            .passage
            .text
            .get(self.start as usize..self.end as usize)?;
        (actual == self.quote).then(|| ReferenceEvidence {
            passage: self.passage.clone(),
            quote: self.quote.clone(),
            start_offset: self.start,
            end_offset: self.end,
            from_reading_passage,
        })
    }

    fn is_verified(&self) -> bool {
        self.provenance == "reader" || self.review_status == "user-confirmed"
    }

    fn description(&self) -> String {
        let predicate = self.predicate.to_lowercase().replace('_', " ");
        let qualifier = match (self.negated, self.modality.as_str()) {
            (true, "possible") => "possibly not ",
            (true, "probable") => "probably not ",
            (true, "conditional") => "conditionally not ",
            (true, _) => "not ",
            (false, "possible") => "possibly ",
            (false, "probable") => "probably ",
            (false, "conditional") => "conditionally ",
            _ => "",
        };
        let cond = if self.condition_text.trim().is_empty() {
            String::new()
        } else {
            format!(" [{}]", self.condition_text.trim())
        };
        format!(
            "{} → {qualifier}{predicate} → {}{cond}",
            self.subject, self.object
        )
    }
}

impl Store {
    /// Refresh stale generated assertions in atomic batches, preserving passage and reader data.
    pub fn backfill_passage_assertions(&mut self, limit: u32) -> Result<u32, CoreError> {
        let has_pending: bool = self.connection.query_row(
            "SELECT EXISTS(SELECT 1 FROM passages WHERE assertion_index_version < ?1)",
            [ASSERTION_INDEX_VERSION],
            |r| r.get(0),
        )?;
        if !has_pending {
            return Ok(0);
        }
        let relation_vocab = self.active_relation_vocab();
        let predicate_rules = terminology::load_predicate_rules(&self.connection)?;
        let predicates =
            clause_extraction::precompute_predicates(&relation_vocab, &predicate_rules);
        let tx = self
            .connection
            .transaction_with_behavior(TransactionBehavior::Immediate)?;
        let passages = {
            let mut query = tx.prepare_cached(
                "SELECT id, edition_id, text FROM passages WHERE assertion_index_version < ?1
                 ORDER BY assertion_index_version, id LIMIT ?2",
            )?;
            let rows = query.query_map(
                params![ASSERTION_INDEX_VERSION, limit.clamp(1, 32)],
                |row| {
                    Ok((
                        row.get::<_, String>(0)?,
                        row.get::<_, String>(1)?,
                        row.get::<_, String>(2)?,
                    ))
                },
            )?;
            rows.collect::<Result<Vec<_>, _>>()?
        };
        for (id, edition, text) in &passages {
            let replaced_relationships = {
                let mut delete = tx.prepare_cached(
                    "DELETE FROM assertions WHERE id IN (
                        SELECT a.id FROM evidence ev CROSS JOIN assertions a ON a.id=ev.assertion_id
                        WHERE ev.passage_id=?1 AND a.provenance='deterministic-linguistic'
                          AND a.verification_status='observed-semantic' AND a.processing_version<>'1'
                          AND a.review_status='observed'
                          AND NOT EXISTS (SELECT 1 FROM assertion_reviews ar WHERE ar.assertion_id=a.id)
                          AND NOT EXISTS (SELECT 1 FROM scope_memberships sm WHERE sm.entity_type='assertion' AND sm.entity_id=a.id)
                          AND NOT EXISTS (SELECT 1 FROM research_trail_steps rt WHERE rt.step_kind='assertion' AND rt.entity_id=a.id)
                    ) RETURNING relationship_id",
                )?;
                let rows = delete.query_map([id], |row| row.get::<_, String>(0))?;
                rows.collect::<Result<BTreeSet<_>, _>>()?
            };
            let (phrases, tagged_sentences) = concept_extraction::keyphrases_with_pos(text);
            index_typed_assertions_cached(
                &tx,
                id,
                edition,
                text,
                &phrases,
                &predicates,
                &tagged_sentences,
                true,
            )?;
            for relation in replaced_relationships {
                crate::execute_cached(
                    &tx,
                    "DELETE FROM relationships WHERE id=?1
                     AND NOT EXISTS (SELECT 1 FROM assertions WHERE relationship_id=?1)",
                    [relation],
                )?;
            }
            let has_embedding: bool = tx
                .prepare_cached(
                    "SELECT EXISTS(SELECT 1 FROM passage_embeddings WHERE passage_id=?1)",
                )?
                .query_row([id], |row| row.get(0))?;
            if !has_embedding {
                semantic::index_distributional_embedding_tx(&tx, id, text)?;
            }
            crate::execute_cached(
                &tx,
                "UPDATE passages SET assertion_index_version=?2 WHERE id=?1",
                params![id, ASSERTION_INDEX_VERSION],
            )?;
        }
        tx.commit()?;
        if !passages.is_empty() {
            self.invalidate_caches();
        }
        Ok(passages.len() as u32)
    }

    pub(crate) fn assertion_connections(
        &self,
        source: &Passage,
        other_books_only: bool,
    ) -> Result<BTreeMap<String, Reference>, CoreError> {
        let meta = self.retrieval_metadata()?;
        self.assertion_connections_with_rules(
            source,
            other_books_only,
            &meta.predicate_inverses,
            &meta.predicate_opposites,
        )
    }

    pub(crate) fn assertion_connections_with_rules(
        &self,
        source: &Passage,
        other_books_only: bool,
        inverses: &HashMap<String, String>,
        opposites: &HashMap<String, BTreeSet<String>>,
    ) -> Result<BTreeMap<String, Reference>, CoreError> {
        let fields = format!("SELECT {PASSAGE_COLUMNS}, {ASSERTION_COLUMNS}");
        let mut focus = self.connection.prepare_cached(&format!(
            "{fields} FROM {PASSAGE_JOIN}
             CROSS JOIN evidence ev ON ev.passage_id=p.id
             CROSS JOIN assertions a ON a.id=ev.assertion_id
             JOIN relationships r ON r.id=a.relationship_id {ASSERTION_LABELS}
             WHERE p.id=?1 AND {GROUNDED}
             ORDER BY a.confidence DESC, a.id LIMIT 8"
        ))?;
        // Start from the endpoint indexes instead of scanning all assertions of a provenance.
        let mut related = self.connection.prepare_cached(&format!(
            "{fields} FROM relationships r
             CROSS JOIN assertions a ON a.relationship_id=r.id
             CROSS JOIN evidence ev ON ev.assertion_id=a.id
             JOIN passages p ON p.id=ev.passage_id
             JOIN document_editions e ON e.id=p.edition_id
             JOIN documents d ON d.id=e.document_id {ASSERTION_LABELS}
             WHERE (r.source_concept_id=?1 OR r.target_concept_id=?1)
             AND p.id<>?2 AND (?3 IS NULL OR d.id<>?3) AND {GROUNDED}
             ORDER BY (r.id=?4) DESC, (d.id<>?5) DESC, a.confidence DESC, a.id, p.id LIMIT 12"
        ))?;

        let mut matches = BTreeMap::<String, Reference>::new();
        for row in focus.query_map([&source.id], PassageAssertion::from_row)? {
            let assertion = row?;
            let Some(source_quote) = assertion.evidence(true) else {
                continue;
            };
            let subj_equivs =
                terminology::equivalent_concepts(&self.connection, &assertion.subject_id)?;
            let obj_equivs =
                terminology::equivalent_concepts(&self.connection, &assertion.object_id)?;

            for (orig_cid, orig_label, equiv_map) in [
                (&assertion.subject_id, &assertion.subject, &subj_equivs),
                (&assertion.object_id, &assertion.object, &obj_equivs),
            ] {
                for (query_cid, (eq_reason, eq_conf)) in equiv_map {
                    let candidates = related.query_map(
                        params![
                            query_cid,
                            source.id,
                            other_books_only.then_some(&source.document_id),
                            assertion.relationship_id,
                            source.document_id
                        ],
                        PassageAssertion::from_row,
                    )?;
                    for candidate in candidates {
                        let candidate = candidate?;
                        let other_book = source.document_id != candidate.passage.document_id;
                        let s_match_direct = subj_equivs.contains_key(&candidate.subject_id);
                        let o_match_direct = obj_equivs.contains_key(&candidate.object_id);
                        let s_match_swap = subj_equivs.contains_key(&candidate.object_id);
                        let o_match_swap = obj_equivs.contains_key(&candidate.subject_id);

                        let p1 = assertion.predicate.to_uppercase();
                        let p2 = candidate.predicate.to_uppercase();
                        let same_pred = p1 == p2;
                        let is_sym =
                            RelationshipType::parse(&p1).is_ok_and(RelationshipType::is_symmetric);
                        let is_inverse = inverses.get(&p1).is_some_and(|inv| inv == &p2);
                        let is_opposite = opposites.get(&p1).is_some_and(|set| set.contains(&p2));

                        let same_aligned_endpoints =
                            (s_match_direct && o_match_direct && (same_pred || is_opposite))
                                || (s_match_swap
                                    && o_match_swap
                                    && ((same_pred && is_sym) || is_inverse));
                        let same_relationship = assertion.relationship_id
                            == candidate.relationship_id
                            || (same_aligned_endpoints && !is_opposite);

                        let opposing_claims = (same_relationship
                            && assertion.negated != candidate.negated)
                            || (same_aligned_endpoints
                                && is_opposite
                                && assertion.negated == candidate.negated);
                        let modality_differs = (same_relationship || opposing_claims)
                            && (assertion.modality != candidate.modality
                                || assertion.condition_text != candidate.condition_text);
                        let polarity_conflict = opposing_claims && !modality_differs;
                        let used_equivalence = query_cid != orig_cid;

                        let relation_signal = 0.78
                            + if same_relationship { 0.30 } else { 0.0 }
                            + if polarity_conflict { 0.14 } else { 0.0 }
                            + if other_book { 0.04 } else { 0.0 }
                            - if used_equivalence {
                                (1.0 - eq_conf) * 0.1
                            } else {
                                0.0
                            };

                        if matches
                            .get(&candidate.passage.id)
                            .is_some_and(|previous| previous.score >= relation_signal)
                        {
                            continue;
                        }
                        let Some(candidate_quote) = candidate.evidence(false) else {
                            continue;
                        };

                        let (summary, conflict_kind, modality_note, epistemic_status) =
                            if polarity_conflict {
                                (
                                    format!(
                                        "Different wording or opposing claim on whether this relationship holds for {orig_label}"
                                    ),
                                    Some("polarity-conflict".to_string()),
                                    None,
                                    "contradiction-candidate".to_string(),
                                )
                            } else if modality_differs {
                                let note = format!(
                                    "Certainty/conditions differ: reading passage states '{}', related passage states '{}'",
                                    assertion.modality, candidate.modality
                                );
                                (
                                    format!(
                                        "Both sources connect {orig_label}, but with different modality or conditions"
                                    ),
                                    Some("modality-difference".to_string()),
                                    Some(note),
                                    "modality-difference".to_string(),
                                )
                            } else if same_relationship {
                                let status = if assertion.is_verified() && candidate.is_verified() {
                                    "verified-assertion"
                                } else {
                                    "observed-assertion"
                                };
                                (
                                    format!(
                                        "Both sources describe the same relationship involving {orig_label}"
                                    ),
                                    None,
                                    None,
                                    status.to_string(),
                                )
                            } else {
                                (
                                    format!(
                                        "The sources describe different relationships involving {orig_label}"
                                    ),
                                    None,
                                    None,
                                    "observed-assertion".to_string(),
                                )
                            };

                        let eq_banner = if used_equivalence {
                            format!("\nEquivalent concept link · {eq_reason}")
                        } else {
                            String::new()
                        };
                        let explanation = format!(
                            "{summary}.{eq_banner}\nReading passage · {}\nRelated passage · {}",
                            assertion.description(),
                            candidate.description()
                        );
                        let verification_status =
                            if assertion.is_verified() && candidate.is_verified() {
                                "verified-assertions-quotes-checked"
                            } else {
                                "source-assertions-quotes-checked"
                            };

                        matches.insert(
                            candidate.passage.id.clone(),
                            Reference {
                                passage: candidate.passage,
                                concept_id: orig_cid.clone(),
                                relationship_type: "TYPED_ASSERTION_CONNECTION".into(),
                                explanation,
                                verification_status: verification_status.into(),
                                context: Vec::new(),
                                score: relation_signal,
                                evidence: vec![source_quote.clone(), candidate_quote],
                                feedback: None,
                                discovery_channel: if polarity_conflict {
                                    "CONTRADICTION".into()
                                } else {
                                    "TYPED_ASSERTION".into()
                                },
                                epistemic_status,
                                conflict_kind,
                                modality_note,
                                score_breakdown: Some(ScoreBreakdown {
                                    lexical: 0.0,
                                    concept: if used_equivalence { *eq_conf } else { 1.0 },
                                    relation: relation_signal,
                                    vector: 0.0,
                                    bibliographic: 0.0,
                                }),
                            },
                        );
                    }
                }
            }
        }
        Ok(matches)
    }

    /// Multi-channel grouped connections preserving the epistemic distinction between
    /// observed/verified relationships, concept mentions, semantic similarity candidates,
    /// lexical phrase matches, and scholarly bibliographic citations.
    pub fn grouped_passage_relations(
        &self,
        passage_id: &str,
        other_books_only: bool,
        limit_per_group: u32,
    ) -> Result<GroupedReferences, CoreError> {
        let cap = limit_per_group.clamp(1, LEXICAL_TUNING.grouped_limit_cap);
        let cache_key = (passage_id.to_owned(), other_books_only, cap);
        let epoch = self.cache_epoch()?;
        {
            let mut cache = self.grouped_cache.borrow_mut();
            if cache.0 != epoch {
                cache.0 = epoch;
                cache.1.clear();
            }
            if let Some(cached) = cache.1.get(&cache_key) {
                return Ok(cached.clone());
            }
        }
        let result = self.grouped_passage_relations_inner(
            passage_id,
            other_books_only,
            limit_per_group,
            None,
        )?;
        let mut cache = self.grouped_cache.borrow_mut();
        if cache.1.len() >= 24 {
            cache.1.clear();
        }
        cache.1.insert(cache_key, result.clone());
        Ok(result)
    }

    /// Execute grouped retrieval using the store cache while always returning stage timings and
    /// semantic vector search telemetry for instrumentation.
    pub fn grouped_passage_relations_cached_profiled(
        &self,
        passage_id: &str,
        other_books_only: bool,
        limit_per_group: u32,
    ) -> Result<(GroupedReferences, GroupedRetrievalProfile), CoreError> {
        let total_t = Instant::now();
        let cap = limit_per_group.clamp(1, LEXICAL_TUNING.grouped_limit_cap);
        let cache_key = (passage_id.to_owned(), other_books_only, cap);
        let epoch = self.cache_epoch()?;
        {
            let mut cache = self.grouped_cache.borrow_mut();
            if cache.0 != epoch {
                cache.0 = epoch;
                cache.1.clear();
            }
            if let Some(cached) = cache.1.get(&cache_key) {
                let config = self.semantic_retrieval_config();
                let total_refs = cached.related_relationships.len()
                    + cached.same_concept.len()
                    + cached.similar_meaning.len()
                    + cached.same_phrase.len()
                    + cached.lexical_matches.len()
                    + cached.bibliographic.len();
                let profile = GroupedRetrievalProfile {
                    total_ms: total_t.elapsed().as_secs_f64() * 1_000.0,
                    total_references: total_refs,
                    candidate_pool_size: config.candidate_pool_size,
                    semantic_candidate_count: cached.similar_meaning.len(),
                    semantic_mode: config.mode.as_str().to_owned(),
                    used_hybrid_index: config.mode != crate::SemanticRetrievalMode::Fp32Exact
                        && self.load_hybrid_index()?.is_some(),
                    cache_hit: true,
                    ..GroupedRetrievalProfile::default()
                };
                return Ok((cached.clone(), profile));
            }
        }
        let mut profile = GroupedRetrievalProfile::default();
        let result = self.grouped_passage_relations_inner(
            passage_id,
            other_books_only,
            limit_per_group,
            Some(&mut profile),
        )?;
        let mut cache = self.grouped_cache.borrow_mut();
        if cache.1.len() >= 24 {
            cache.1.clear();
        }
        cache.1.insert(cache_key, result.clone());
        Ok((result, profile))
    }

    /// Execute grouped retrieval directly against SQLite without consulting the result cache.
    pub fn grouped_passage_relations_uncached(
        &self,
        passage_id: &str,
        other_books_only: bool,
        limit_per_group: u32,
    ) -> Result<GroupedReferences, CoreError> {
        self.grouped_passage_relations_inner(passage_id, other_books_only, limit_per_group, None)
    }

    /// Profiled variant of [`Store::grouped_passage_relations_uncached`] capturing per-stage timings
    /// without imposing instrumentation overhead on normal production queries.
    pub fn grouped_passage_relations_profiled(
        &self,
        passage_id: &str,
        other_books_only: bool,
        limit_per_group: u32,
    ) -> Result<(GroupedReferences, GroupedRetrievalProfile), CoreError> {
        let mut profile = GroupedRetrievalProfile::default();
        let refs = self.grouped_passage_relations_inner(
            passage_id,
            other_books_only,
            limit_per_group,
            Some(&mut profile),
        )?;
        Ok((refs, profile))
    }

    fn grouped_passage_relations_inner(
        &self,
        passage_id: &str,
        other_books_only: bool,
        limit_per_group: u32,
        mut profile: Option<&mut GroupedRetrievalProfile>,
    ) -> Result<GroupedReferences, CoreError> {
        let total_t = profile_start(profile.is_some());
        let cap = limit_per_group.clamp(1, LEXICAL_TUNING.grouped_limit_cap) as usize;
        let stage_t = profile_start(profile.is_some());
        let sql = format!("SELECT {PASSAGE_COLUMNS} FROM {PASSAGE_JOIN} WHERE p.id=?1");
        let source = self
            .connection
            .query_row(&sql, [passage_id], passage_row)
            .optional()?
            .ok_or_else(|| {
                CoreError::Validation(format!("passage '{passage_id}' does not exist"))
            })?;
        if let Some(p) = profile.as_deref_mut() {
            p.source_load_ms = elapsed_ms(stage_t);
        }

        let stage_t = profile_start(profile.is_some());
        let source_concepts: Vec<Concept> = self.concepts_for_passage(passage_id)?;
        let metadata = self.retrieval_metadata()?;
        let weights = &metadata.default_weights;
        let feedback_ctx = if metadata.has_feedback {
            Some(FeedbackAdjustments::load(&self.connection, &source)?)
        } else {
            None
        };
        if let Some(p) = profile.as_deref_mut() {
            p.concept_lookup_ms = elapsed_ms(stage_t);
        }

        // Lazy query-local overlap and vector contexts eliminate repeated SQL round trips
        // and duplicate `equivalent_concepts` / source-vector work across stages.
        let mut overlap_ctx: Option<semantic::SourceOverlapContext> = None;
        let mut vector_ctx: Option<semantic::SourceVectorContext> = None;

        // 1. Typed relationships & contradictions
        let stage_t = profile_start(profile.is_some());
        let assertion_map = self.assertion_connections_with_rules(
            &source,
            other_books_only,
            &metadata.predicate_inverses,
            &metadata.predicate_opposites,
        )?;
        let mut related_relationships: Vec<Reference> = assertion_map.into_values().collect();
        let fb_t = profile_start(profile.is_some());
        if let Some(fb) = &feedback_ctx {
            fb.apply(&mut related_relationships);
        }
        let fb_ms = elapsed_ms(fb_t);
        if !related_relationships.is_empty() {
            let overlap = match overlap_ctx.as_mut() {
                Some(ctx) => ctx,
                None => overlap_ctx.insert(semantic::SourceOverlapContext::load_with_total(
                    &self.connection,
                    &source.id,
                    metadata.total_passages,
                )?),
            };
            let rel_ids: Vec<&str> = related_relationships
                .iter()
                .map(|r| r.passage.id.as_str())
                .collect();
            overlap.preload(&self.connection, &rel_ids)?;
            let vectors = match vector_ctx.as_mut() {
                Some(ctx) => ctx,
                None => vector_ctx.insert(semantic::SourceVectorContext::load(
                    &self.connection,
                    &source,
                )?),
            };
            let rel_passages: Vec<&Passage> =
                related_relationships.iter().map(|r| &r.passage).collect();
            vectors.preload(&self.connection, &rel_passages)?;
            for r in &mut related_relationships {
                self.enrich_hybrid_breakdown_with_ctx(
                    &source,
                    r,
                    weights,
                    Some((overlap, vectors)),
                )?;
            }
        }
        sort_references(&mut related_relationships);
        related_relationships.truncate(cap);
        if let Some(p) = profile.as_deref_mut() {
            p.feedback_ms += fb_ms;
            p.typed_relationships_ms = (elapsed_ms(stage_t) - fb_ms).max(0.0);
        }

        let seen_rel_ids: BTreeSet<String> = related_relationships
            .iter()
            .map(|r| r.passage.id.clone())
            .collect();

        // 2. Ranked Same-concept mentions across passage's concepts
        let stage_t = profile_start(profile.is_some());
        struct ConceptCandidate {
            reference: Reference,
            best_single_score: f64,
            bonus_score: f64,
        }
        let mut prioritized_concepts: Vec<(&Concept, u32, f64)> =
            Vec::with_capacity(source_concepts.len());
        for concept in &source_concepts {
            let (df_capped, specificity) = semantic::concept_specificity(
                &self.connection,
                &concept.id,
                metadata.total_passages,
            )?;
            prioritized_concepts.push((concept, df_capped, specificity));
        }
        // Prefer concepts that actually link to at least one passage (`df >= 2`) and are
        // domain-specific (lower DF) rather than truncating purely by string length.
        prioritized_concepts.sort_by(|a, b| {
            (a.1 <= 1)
                .cmp(&(b.1 <= 1))
                .then_with(|| a.1.cmp(&b.1))
                .then_with(|| b.0.label.len().cmp(&a.0.label.len()))
                .then_with(|| a.0.id.cmp(&b.0.id))
        });

        let mut same_concept_map: BTreeMap<String, ConceptCandidate> = BTreeMap::new();
        for (concept, _, specificity) in prioritized_concepts.into_iter().take(8) {
            let excl_doc = other_books_only.then_some(source.document_id.as_str());
            for mut r in self.references_for(&concept.id, excl_doc, cap as u32)? {
                if r.passage.id == source.id {
                    continue;
                }
                let weighted = r.score * (0.35 + 0.65 * specificity);
                match same_concept_map.entry(r.passage.id.clone()) {
                    std::collections::btree_map::Entry::Vacant(slot) => {
                        r.score = weighted;
                        r.score_breakdown = Some(ScoreBreakdown {
                            lexical: 0.0,
                            concept: weighted,
                            relation: 0.0,
                            vector: 0.0,
                            bibliographic: 0.0,
                        });
                        slot.insert(ConceptCandidate {
                            reference: r,
                            best_single_score: weighted,
                            bonus_score: 0.0,
                        });
                    }
                    std::collections::btree_map::Entry::Occupied(mut slot) => {
                        let entry = slot.get_mut();
                        if entry.reference.concept_id != concept.id {
                            if weighted > entry.best_single_score {
                                let prev = entry.best_single_score;
                                entry.bonus_score = (entry.bonus_score + 0.35 * prev).min(1.25);
                                entry.best_single_score = weighted;
                                entry.reference.concept_id = r.concept_id;
                                entry.reference.relationship_type = r.relationship_type;
                                entry.reference.explanation = r.explanation;
                                entry.reference.verification_status = r.verification_status;
                                entry.reference.epistemic_status = r.epistemic_status;
                            } else {
                                entry.bonus_score = (entry.bonus_score + 0.35 * weighted).min(1.25);
                            }
                            let combined = entry.best_single_score + entry.bonus_score;
                            entry.reference.score = combined;
                            if let Some(sb) = &mut entry.reference.score_breakdown {
                                sb.concept = combined;
                            }
                        }
                    }
                }
            }
        }
        let mut same_concept: Vec<Reference> = same_concept_map
            .into_values()
            .map(|c| c.reference)
            .collect();
        let fb_t = profile_start(profile.is_some());
        if let Some(fb) = &feedback_ctx {
            fb.apply(&mut same_concept);
        }
        let fb_ms = elapsed_ms(fb_t);
        sort_references(&mut same_concept);
        same_concept.truncate(cap);
        if let Some(p) = profile.as_deref_mut() {
            p.feedback_ms += fb_ms;
            p.same_concept_ms = (elapsed_ms(stage_t) - fb_ms).max(0.0);
        }

        // 3. Dense semantic candidates, with the existing wording-based fallback for unembedded sources
        let stage_t = profile_start(profile.is_some());
        let scan_t = profile_start(profile.is_some());
        let semantic_fetch = cap + seen_rel_ids.len();
        let mut vec_profile = profile.is_some().then(crate::VectorSearchProfile::default);
        let semantic_hits = semantic::semantic_similar_passages_for_store_profiled(
            self,
            &source,
            other_books_only,
            semantic_fetch,
            vec_profile.as_mut(),
        )?;
        let semantic_hit_count = semantic_hits.len();
        let scan_ms = elapsed_ms(scan_t);
        let mut similar_meaning = Vec::new();
        let ov_t = profile_start(profile.is_some());
        let filtered_hits: Vec<_> = semantic_hits
            .into_iter()
            .filter(|hit| !seen_rel_ids.contains(&hit.passage.id))
            .take(cap)
            .collect();
        if !filtered_hits.is_empty() {
            let overlap = match overlap_ctx.as_mut() {
                Some(ctx) => ctx,
                None => overlap_ctx.insert(semantic::SourceOverlapContext::load_with_total(
                    &self.connection,
                    &source.id,
                    metadata.total_passages,
                )?),
            };
            let hit_ids: Vec<&str> = filtered_hits
                .iter()
                .map(|h| h.passage.id.as_str())
                .collect();
            overlap.preload(&self.connection, &hit_ids)?;
            for hit in filtered_hits {
                let explanation = if hit.is_neural {
                    format!(
                        "Similar meaning detected ({}, cosine {:.2}) — not a verified relationship.",
                        hit.model_id, hit.similarity
                    )
                } else {
                    format!(
                        "Similar context detected ({}, cosine {:.2}) — not a verified relationship.",
                        hit.model_id, hit.similarity
                    )
                };
                let verification_status = if hit.is_neural {
                    "semantic-embedding-candidate"
                } else {
                    "semantic-distributional-candidate"
                };
                let concept_score = overlap.score(&self.connection, &hit.passage.id)?;
                let hybrid =
                    weights.vector_weight * hit.similarity + weights.concept_weight * concept_score;
                similar_meaning.push(Reference {
                    passage: hit.passage,
                    concept_id: String::new(),
                    relationship_type: "SEMANTIC_SIMILARITY".into(),
                    explanation,
                    verification_status: verification_status.into(),
                    context: Vec::new(),
                    score: hybrid,
                    evidence: Vec::new(),
                    feedback: None,
                    discovery_channel: if hit.is_neural {
                        "SEMANTIC_SIMILARITY"
                    } else {
                        "LEXICAL_PROJECTION"
                    }
                    .into(),
                    epistemic_status: "semantic-similarity-candidate".into(),
                    conflict_kind: None,
                    modality_note: Some("Similarity candidate, not an asserted claim".into()),
                    score_breakdown: Some(ScoreBreakdown {
                        lexical: 0.0,
                        concept: concept_score,
                        relation: 0.0,
                        vector: hit.similarity,
                        bibliographic: 0.0,
                    }),
                });
            }
        }
        let dense_overlap_ms = elapsed_ms(ov_t);
        let fb_t = profile_start(profile.is_some());
        if let Some(fb) = &feedback_ctx {
            fb.apply(&mut similar_meaning);
        }
        let fb_ms = elapsed_ms(fb_t);
        sort_references(&mut similar_meaning);
        if let Some(p) = profile.as_deref_mut() {
            let config = self.semantic_retrieval_config();
            p.feedback_ms += fb_ms;
            p.dense_scan_ms = scan_ms;
            p.dense_overlap_ms = dense_overlap_ms;
            p.dense_semantic_ms = (elapsed_ms(stage_t) - fb_ms).max(0.0);
            p.semantic_candidate_count = semantic_hit_count;
            p.candidate_pool_size = config.candidate_pool_size;
            p.semantic_mode = config.mode.as_str().to_owned();
            if let Some(vp) = vec_profile {
                p.binary_scan_ms = vp.binary_scan_ms;
                p.int8_rerank_ms = vp.int8_rerank_ms;
                p.binary_candidate_count = vp.binary_candidates_selected;
                if vp.candidate_pool_size > 0 {
                    p.candidate_pool_size = vp.candidate_pool_size;
                }
                if let Some(mode) = vp.mode {
                    p.semantic_mode = mode.as_str().to_owned();
                }
                p.used_hybrid_index = vp.used_hybrid_index;
            }
        }

        // 4. Lexical wording & shared phrase matches
        let stage_t = profile_start(profile.is_some());
        let mut same_phrase = self.lexical_candidates_with_ctx(
            &source,
            other_books_only,
            &seen_rel_ids,
            weights,
            metadata.total_passages as f64,
            &mut overlap_ctx,
            &mut vector_ctx,
            profile.as_deref_mut(),
        )?;
        let fb_t = profile_start(profile.is_some());
        if let Some(fb) = &feedback_ctx {
            fb.apply(&mut same_phrase);
        }
        let fb_ms = elapsed_ms(fb_t);
        sort_references(&mut same_phrase);
        same_phrase.truncate(cap);
        if let Some(p) = profile.as_deref_mut() {
            p.feedback_ms += fb_ms;
            p.wording_phrase_ms = (elapsed_ms(stage_t) - fb_ms).max(0.0);
        }

        let stage_t = profile_start(profile.is_some());
        let mut lexical_matches = self
            .bm25_neighbors(&source, other_books_only, cap)?
            .into_iter()
            .enumerate()
            .map(|(rank, passage)| Reference {
                passage,
                concept_id: String::new(),
                relationship_type: "LEXICAL_BM25".into(),
                explanation: "Matched source terms in the full-text index.".into(),
                verification_status: "observed-text-match".into(),
                context: Vec::new(),
                score: 1.0 / (rank as f64 + 1.0),
                evidence: Vec::new(),
                feedback: None,
                discovery_channel: "LEXICAL_BM25".into(),
                epistemic_status: "observed-lexical".into(),
                conflict_kind: None,
                modality_note: None,
                score_breakdown: None,
            })
            .collect::<Vec<_>>();
        let fb_t = profile_start(profile.is_some());
        if let Some(fb) = &feedback_ctx {
            fb.apply(&mut lexical_matches);
        }
        let fb_ms = elapsed_ms(fb_t);
        sort_references(&mut lexical_matches);
        if let Some(p) = profile.as_deref_mut() {
            p.feedback_ms += fb_ms;
            p.bm25_ms = (elapsed_ms(stage_t) - fb_ms).max(0.0);
        }

        // 5. Bibliographic references
        let stage_t = profile_start(profile.is_some());
        let mut bibliographic =
            bibliography::bibliographic_connections(&self.connection, &source, other_books_only)?;
        let fb_t = profile_start(profile.is_some());
        if let Some(fb) = &feedback_ctx {
            fb.apply(&mut bibliographic);
        }
        let fb_ms = elapsed_ms(fb_t);
        sort_references(&mut bibliographic);
        bibliographic.truncate(cap);
        if let Some(p) = profile.as_deref_mut() {
            p.feedback_ms += fb_ms;
            p.bibliographic_ms = (elapsed_ms(stage_t) - fb_ms).max(0.0);
        }

        let stage_t = profile_start(profile.is_some());
        let total_references = related_relationships.len()
            + same_concept.len()
            + similar_meaning.len()
            + same_phrase.len()
            + lexical_matches.len()
            + bibliographic.len();
        let (contexts, unique_context_passages, context_queries) = {
            let ids = related_relationships
                .iter()
                .chain(same_concept.iter())
                .chain(similar_meaning.iter())
                .chain(same_phrase.iter())
                .chain(lexical_matches.iter())
                .chain(bibliographic.iter())
                .map(|r| r.passage.id.as_str());
            self.passage_contexts_batch(ids)?
        };
        for group in [
            &mut related_relationships,
            &mut same_concept,
            &mut similar_meaning,
            &mut same_phrase,
            &mut lexical_matches,
            &mut bibliographic,
        ] {
            for r in group.iter_mut() {
                r.context = contexts.get(&r.passage.id).cloned().unwrap_or_default();
            }
        }
        if let Some(p) = profile {
            p.context_hydration_ms = elapsed_ms(stage_t);
            p.total_references = total_references;
            p.unique_context_passages = unique_context_passages;
            p.context_queries = context_queries;
            p.total_ms = elapsed_ms(total_t);
        }

        Ok(GroupedReferences {
            source_passage: source,
            source_concepts,
            related_relationships,
            same_concept,
            similar_meaning,
            same_phrase,
            lexical_matches,
            bibliographic,
        })
    }

    pub fn lexical_neighbors(
        &self,
        passage_id: &str,
        other_books_only: bool,
        limit: usize,
    ) -> Result<Vec<Passage>, CoreError> {
        let Some(source) = crate::semantic_index::read_passage(&self.connection, passage_id)?
        else {
            return Err(CoreError::Validation("Unknown source passage".into()));
        };
        self.bm25_neighbors(
            &source,
            other_books_only,
            limit.clamp(1, LEXICAL_TUNING.neighbor_result_cap),
        )
    }

    fn bm25_neighbors(
        &self,
        source: &Passage,
        other_books_only: bool,
        limit: usize,
    ) -> Result<Vec<Passage>, CoreError> {
        let expression = semantic::bm25_expression(
            &self.connection,
            &source.text,
            LEXICAL_TUNING.bm25_expression_terms,
        )?;
        if expression.is_empty() {
            return Ok(Vec::new());
        }
        let excluded_document = other_books_only.then_some(&source.document_id);
        let fts_cap = if other_books_only {
            limit
                .saturating_mul(LEXICAL_TUNING.other_books_fts_multiplier)
                .max(LEXICAL_TUNING.other_books_fts_floor)
        } else {
            limit.saturating_add(LEXICAL_TUNING.same_book_fts_slack)
        };
        let bounded_sql = format!(
            "WITH top_fts AS MATERIALIZED (
                 SELECT rowid, bm25(passages_fts) AS bscore
                 FROM passages_fts WHERE passages_fts MATCH ?1
                 ORDER BY rank LIMIT ?2
             )
             SELECT {PASSAGE_COLUMNS}
             FROM top_fts f
             JOIN {PASSAGE_JOIN}
             WHERE p.rowid=f.rowid
             ORDER BY f.bscore, p.id"
        );
        let mut bounded = self.connection.prepare_cached(&bounded_sql)?;
        let mut fetched = 0usize;
        let mut out = Vec::with_capacity(limit);
        for row in bounded.query_map(params![expression, fts_cap], passage_row)? {
            fetched += 1;
            let passage = row?;
            if passage.id == source.id {
                continue;
            }
            if excluded_document.is_some_and(|doc| passage.document_id == *doc) {
                continue;
            }
            out.push(passage);
            if out.len() >= limit {
                return Ok(out);
            }
        }
        if fetched < fts_cap {
            return Ok(out);
        }
        let sql = format!(
            "SELECT {PASSAGE_COLUMNS} FROM {PASSAGE_JOIN} JOIN passages_fts f ON p.rowid=f.rowid
             WHERE passages_fts MATCH ?1 AND p.id<>?2 AND (?3 IS NULL OR d.id<>?3)
             ORDER BY bm25(passages_fts),p.id LIMIT ?4"
        );
        let mut query = self.connection.prepare_cached(&sql)?;
        let rows = query.query_map(
            params![expression, source.id, excluded_document, limit],
            passage_row,
        )?;
        Ok(rows.collect::<Result<_, _>>()?)
    }

    pub(crate) fn lexical_candidates(
        &self,
        source: &Passage,
        other_books_only: bool,
        already_ranked: &BTreeSet<String>,
        weights: &crate::RetrievalWeights,
    ) -> Result<Vec<Reference>, CoreError> {
        let total = self.retrieval_metadata()?.total_passages as f64;
        let mut overlap_ctx = None;
        let mut vector_ctx = None;
        self.lexical_candidates_with_ctx(
            source,
            other_books_only,
            already_ranked,
            weights,
            total,
            &mut overlap_ctx,
            &mut vector_ctx,
            None,
        )
    }

    #[allow(clippy::too_many_arguments)]
    fn lexical_candidates_with_ctx(
        &self,
        source: &Passage,
        other_books_only: bool,
        already_ranked: &BTreeSet<String>,
        weights: &crate::RetrievalWeights,
        total: f64,
        overlap_ctx: &mut Option<semantic::SourceOverlapContext>,
        vector_ctx: &mut Option<semantic::SourceVectorContext>,
        mut profile: Option<&mut GroupedRetrievalProfile>,
    ) -> Result<Vec<Reference>, CoreError> {
        let idf_t = profile_start(profile.is_some());
        let source_wording = relevance::surface_terms(&source.text);
        if source_wording.len() < 2 {
            return Ok(Vec::new());
        }
        let focus_terms: BTreeSet<String> = source_wording.keys().cloned().collect();
        let mut lookup_terms: Vec<&str> = Vec::with_capacity(source_wording.len() * 2);
        for (stem, word) in &source_wording {
            lookup_terms.push(stem.as_str());
            if stem != word {
                lookup_terms.push(word.as_str());
            }
        }
        let df_map = semantic::batch_passage_terms_df(&self.connection, &lookup_terms)?;
        let mut idf_weights = BTreeMap::new();
        for (stem, word) in &source_wording {
            // `passage_terms` indexes observed surface tokens rather than stems, so check both
            // forms and take the observed document frequency instead of letting inflected words
            // default to 0 DF and dominate top FTS terms.
            let stem_df = df_map.get(stem.as_str()).copied().unwrap_or(0);
            let word_df = df_map.get(word.as_str()).copied().unwrap_or(0);
            let frequency = stem_df.max(word_df) as f64;
            idf_weights.insert(
                stem.clone(),
                (1.0 + (total - frequency + 0.5) / (frequency + 0.5)).ln(),
            );
        }
        if let Some(p) = profile.as_deref_mut() {
            p.wording_idf_ms = elapsed_ms(idf_t);
        }
        let fts_t = profile_start(profile.is_some());
        let mut ranked_terms: Vec<_> = idf_weights.iter().collect();
        ranked_terms.sort_by(|a, b| b.1.total_cmp(a.1).then_with(|| a.0.cmp(b.0)));
        let word_expression = ranked_terms
            .into_iter()
            .take(LEXICAL_TUNING.word_expression_terms)
            .map(|(stem, _)| {
                let stem_clean = stem.replace('"', "");
                let word_clean = source_wording
                    .get(stem)
                    .map(|w| w.replace('"', ""))
                    .unwrap_or_else(|| stem_clean.clone());
                if stem_clean == word_clean {
                    format!("\"{word_clean}\"*")
                } else {
                    format!("(\"{word_clean}\" OR \"{stem_clean}\"*)")
                }
            })
            .collect::<Vec<_>>()
            .join(" OR ");
        let mut phrases: Vec<_> = relevance::phrases(&source.text)
            .into_iter()
            .filter_map(|phrase| {
                let strongest = phrase
                    .iter()
                    .filter_map(|word| idf_weights.get(&relevance::normalized(word)).copied())
                    .fold(0.0, f64::max);
                (strongest
                    >= (total / LEXICAL_TUNING.phrase_rarity_floor_scale)
                        .ln()
                        .clamp(0.0, 4.4))
                .then_some((phrase, strongest))
            })
            .collect();
        phrases.sort_by(|(a, aw), (b, bw)| {
            bw.total_cmp(aw)
                .then_with(|| b.len().cmp(&a.len()))
                .then_with(|| a.cmp(b))
        });
        phrases.truncate(LEXICAL_TUNING.phrase_expression_terms);
        let phrase_expression = phrases
            .iter()
            .map(|(phrase, _)| relevance::phrase_search(phrase))
            .collect::<Vec<_>>()
            .join(" OR ");
        let bounded_sql = format!(
            "WITH top_fts AS MATERIALIZED (
                 SELECT rowid, bm25(passages_fts) AS bscore
                 FROM passages_fts WHERE passages_fts MATCH ?1
                 ORDER BY rank LIMIT ?2
             )
             SELECT {PASSAGE_COLUMNS}
             FROM top_fts f
             JOIN {PASSAGE_JOIN}
             WHERE p.rowid=f.rowid
             ORDER BY f.bscore, d.title, p.ordinal"
        );
        let full_sql = format!(
            "SELECT {PASSAGE_COLUMNS} FROM {PASSAGE_JOIN} JOIN passages_fts f ON p.rowid=f.rowid
            WHERE passages_fts MATCH ?1 AND p.id<>?2 AND (?3 IS NULL OR d.id<>?3)
            ORDER BY bm25(passages_fts),d.title,p.ordinal LIMIT ?4"
        );
        let mut bounded_query = self.connection.prepare_cached(&bounded_sql)?;
        let mut full_query = self.connection.prepare_cached(&full_sql)?;
        let excluded_document = other_books_only.then_some(&source.document_id);
        let mut candidates = BTreeMap::new();
        for (expression, limit, fts_cap) in [
            (
                word_expression.as_str(),
                if focus_terms.len() >= LEXICAL_TUNING.min_focus_terms_for_words {
                    LEXICAL_TUNING.word_candidate_limit
                } else {
                    0
                },
                LEXICAL_TUNING.word_fts_cap,
            ),
            (
                phrase_expression.as_str(),
                LEXICAL_TUNING.phrase_candidate_limit,
                LEXICAL_TUNING.phrase_fts_cap,
            ),
        ] {
            if expression.is_empty() || limit == 0 {
                continue;
            }
            let mut fetched = 0usize;
            let mut kept = Vec::with_capacity(limit);
            for row in bounded_query.query_map(params![expression, fts_cap], passage_row)? {
                fetched += 1;
                let passage = row?;
                if passage.id == source.id {
                    continue;
                }
                if excluded_document.is_some_and(|doc| passage.document_id == *doc) {
                    continue;
                }
                kept.push(passage);
                if kept.len() >= limit {
                    break;
                }
            }
            if kept.len() < limit && fetched >= fts_cap {
                kept.clear();
                for row in full_query.query_map(
                    params![expression, source.id, excluded_document, limit],
                    passage_row,
                )? {
                    kept.push(row?);
                }
            }
            for passage in kept {
                candidates.entry(passage.id.clone()).or_insert(passage);
            }
        }
        if let Some(p) = profile.as_deref_mut() {
            p.wording_fts_ms = elapsed_ms(fts_t);
        }
        let scoring_t = profile_start(profile.is_some());

        let mut matched_candidates = Vec::new();
        for candidate in candidates.into_values() {
            if already_ranked.contains(&candidate.id) {
                continue;
            }
            let candidate_terms = relevance::terms(&candidate.text);
            let contextual = relevance::score_terms(&focus_terms, &candidate_terms, &idf_weights);
            let matched = if let Some(lex_score) = contextual {
                let mut shared = focus_terms
                    .intersection(&candidate_terms)
                    .collect::<Vec<_>>();
                shared.sort_by(|a, b| {
                    idf_weights[*b]
                        .total_cmp(&idf_weights[*a])
                        .then_with(|| a.cmp(b))
                });
                let shared_str = shared
                    .into_iter()
                    .take(LEXICAL_TUNING.shared_term_labels)
                    .map(|key| source_wording[key].as_str())
                    .collect::<Vec<_>>()
                    .join(", ");
                Some((
                    lex_score,
                    shared_str,
                    "CONTEXTUAL_TEXT_MATCH",
                    "LEXICAL_WORDING",
                ))
            } else if !phrases.is_empty() {
                let candidate_phrases = relevance::phrases(&candidate.text);
                phrases
                    .iter()
                    .filter(|(phrase, _)| candidate_phrases.contains(phrase))
                    .max_by(|(a, aw), (b, bw)| a.len().cmp(&b.len()).then_with(|| aw.total_cmp(bw)))
                    .map(|(phrase, rarity)| {
                        let lex_score = shared_phrase_score(phrase.len(), *rarity);
                        (
                            lex_score,
                            phrase.join(" "),
                            "SHARED_PHRASE",
                            "LEXICAL_PHRASE",
                        )
                    })
            } else {
                None
            };

            if let Some((lex_score, explanation, rel_type, channel)) = matched {
                matched_candidates.push((candidate, lex_score, explanation, rel_type, channel));
            }
        }

        let mut out = Vec::with_capacity(matched_candidates.len());
        if !matched_candidates.is_empty() {
            let overlap = match overlap_ctx.as_mut() {
                Some(ctx) => ctx,
                None => overlap_ctx.insert(semantic::SourceOverlapContext::load_with_total(
                    &self.connection,
                    &source.id,
                    total.max(0.0).round() as u64,
                )?),
            };
            let cand_ids: Vec<&str> = matched_candidates
                .iter()
                .map(|(c, _, _, _, _)| c.id.as_str())
                .collect();
            overlap.preload(&self.connection, &cand_ids)?;

            let vectors = match vector_ctx.as_mut() {
                Some(ctx) => ctx,
                None => vector_ctx.insert(semantic::SourceVectorContext::load(
                    &self.connection,
                    source,
                )?),
            };
            let cand_refs: Vec<&Passage> =
                matched_candidates.iter().map(|(c, _, _, _, _)| c).collect();
            vectors.preload(&self.connection, &cand_refs)?;

            for (candidate, lex_score, explanation, rel_type, channel) in matched_candidates {
                let c_score = overlap.score(&self.connection, &candidate.id)?;
                let v_score = vectors.similarity(&self.connection, &candidate)?;
                let combined = (lex_score * (LEXICAL_BLEND_BASE + weights.lexical_weight)
                    + weights.concept_weight * c_score * CONCEPT_BLEND_SCALE
                    + weights.vector_weight * v_score * VECTOR_BLEND_SCALE)
                    .max(lex_score);
                out.push(Reference {
                    context: Vec::new(),
                    passage: candidate,
                    score: combined,
                    concept_id: String::new(),
                    relationship_type: rel_type.into(),
                    explanation,
                    verification_status: "contextual-match-unreviewed".into(),
                    evidence: Vec::new(),
                    feedback: None,
                    discovery_channel: channel.into(),
                    epistemic_status: "lexical-match".into(),
                    conflict_kind: None,
                    modality_note: None,
                    score_breakdown: Some(ScoreBreakdown {
                        lexical: lex_score,
                        concept: c_score,
                        relation: 0.0,
                        vector: v_score,
                        bibliographic: 0.0,
                    }),
                });
            }
        }
        if let Some(p) = profile {
            p.wording_scoring_ms = elapsed_ms(scoring_t);
        }
        Ok(out)
    }

    pub(crate) fn enrich_hybrid_breakdown(
        &self,
        source: &Passage,
        reference: &mut Reference,
        weights: &crate::RetrievalWeights,
    ) -> Result<(), CoreError> {
        self.enrich_hybrid_breakdown_with_ctx(source, reference, weights, None)
    }

    fn enrich_hybrid_breakdown_with_ctx(
        &self,
        source: &Passage,
        reference: &mut Reference,
        weights: &crate::RetrievalWeights,
        ctx: Option<(
            &mut semantic::SourceOverlapContext,
            &mut semantic::SourceVectorContext,
        )>,
    ) -> Result<(), CoreError> {
        let s_terms = relevance::terms(&source.text);
        let c_terms = relevance::terms(&reference.passage.text);
        let overlap = if s_terms.is_empty() || c_terms.is_empty() {
            0.0
        } else {
            s_terms.intersection(&c_terms).count() as f64
                / ((s_terms.len() * c_terms.len()) as f64).sqrt()
        };
        let (c_score, v_score) = if let Some((overlap_ctx, vector_ctx)) = ctx {
            (
                overlap_ctx.score(&self.connection, &reference.passage.id)?,
                vector_ctx.similarity(&self.connection, &reference.passage)?,
            )
        } else {
            (
                semantic::concept_overlap_score(
                    &self.connection,
                    &source.id,
                    &reference.passage.id,
                )?,
                semantic::pairwise_vector_similarity(&self.connection, source, &reference.passage),
            )
        };
        let r_score = reference
            .score_breakdown
            .as_ref()
            .map(|b| b.relation)
            .unwrap_or(reference.score);
        reference.score_breakdown = Some(ScoreBreakdown {
            lexical: overlap,
            concept: c_score,
            relation: r_score,
            vector: v_score,
            bibliographic: 0.0,
        });
        // Preserve assertion ranking precedence + add small multi-channel tie-breakers
        reference.score = reference.score
            + weights.lexical_weight * overlap * 0.15
            + weights.concept_weight * c_score * 0.12
            + weights.vector_weight * v_score * 0.10;
        Ok(())
    }

    pub fn set_connection_feedback(
        &mut self,
        source: &str,
        target: &str,
        feedback: Option<ConnectionFeedback>,
    ) -> Result<(), CoreError> {
        if source == target || source.is_empty() || target.is_empty() {
            return Err(CoreError::Validation(
                "Feedback requires two distinct passages".into(),
            ));
        }
        let (first, second) = if source < target {
            (source, target)
        } else {
            (target, source)
        };
        if let Some(vote) = feedback {
            let value = match vote {
                ConnectionFeedback::Helpful => 1,
                ConnectionFeedback::Unhelpful => -1,
            };
            self.connection.execute(
                "INSERT INTO connection_feedback(first_passage_id, second_passage_id, vote) VALUES (?1, ?2, ?3)
                 ON CONFLICT(first_passage_id, second_passage_id) DO UPDATE SET
                 vote=excluded.vote, updated_at=CURRENT_TIMESTAMP WHERE vote<>excluded.vote",
                params![first, second, value],
            )?;
        } else {
            self.connection.execute(
                "DELETE FROM connection_feedback WHERE first_passage_id=?1 AND second_passage_id=?2",
                params![first, second],
            )?;
        }
        self.invalidate_caches();
        Ok(())
    }

    pub(crate) fn apply_connection_feedback(
        &self,
        source: &Passage,
        ranked: &mut [Reference],
    ) -> Result<(), CoreError> {
        if ranked.is_empty() || !self.retrieval_metadata()?.has_feedback {
            return Ok(());
        }
        FeedbackAdjustments::load(&self.connection, source)?.apply(ranked);
        Ok(())
    }
}

struct FeedbackAdjustments {
    votes: BTreeMap<String, i32>,
    book_adjustments: BTreeMap<String, f64>,
}

impl FeedbackAdjustments {
    fn load(conn: &rusqlite::Connection, source: &Passage) -> Result<Self, CoreError> {
        let mut query = conn.prepare_cached(
            "SELECT second_passage_id, vote FROM connection_feedback WHERE first_passage_id=?1
             UNION ALL
             SELECT first_passage_id, vote FROM connection_feedback WHERE second_passage_id=?1",
        )?;
        let votes = query
            .query_map([&source.id], |row| {
                Ok((row.get::<_, String>(0)?, row.get::<_, i32>(1)?))
            })?
            .collect::<Result<BTreeMap<_, _>, _>>()?;
        let mut by_book = conn.prepare_cached(
            "WITH rated AS (
                 SELECT f.second_passage_id AS other, f.vote FROM connection_feedback f
                 JOIN passages p ON p.id=f.first_passage_id JOIN document_editions e ON e.id=p.edition_id
                 WHERE e.document_id=?1
                 UNION ALL
                 SELECT f.first_passage_id, f.vote FROM connection_feedback f
                 JOIN passages p ON p.id=f.second_passage_id JOIN document_editions e ON e.id=p.edition_id
                 WHERE e.document_id=?1
             )
             SELECT e.document_id, 0.10 * sum(rated.vote) / (count(*) + 2)
             FROM rated JOIN passages p ON p.id=rated.other JOIN document_editions e ON e.id=p.edition_id
             WHERE e.document_id<>?1 GROUP BY e.document_id HAVING abs(sum(rated.vote)) >= 2",
        )?;
        let book_adjustments = by_book
            .query_map([&source.document_id], |row| {
                Ok((row.get::<_, String>(0)?, row.get::<_, f64>(1)?))
            })?
            .collect::<Result<BTreeMap<_, _>, _>>()?;
        Ok(Self {
            votes,
            book_adjustments,
        })
    }

    fn apply(&self, ranked: &mut [Reference]) {
        for reference in ranked {
            let base = reference.score.abs();
            match self.votes.get(&reference.passage.id) {
                Some(1) => {
                    reference.feedback = Some(ConnectionFeedback::Helpful);
                    // Scale boost by the candidate's own evidence so feedback acts as a strong
                    // tie-breaker within a channel without letting weak matches leapfrog strong ones.
                    reference.score += (base * 0.25).clamp(0.02, 0.35);
                }
                Some(-1) => {
                    reference.feedback = Some(ConnectionFeedback::Unhelpful);
                    reference.score -= (base * 0.35).clamp(0.03, 0.45);
                }
                _ => {
                    if let Some(adjustment) =
                        self.book_adjustments.get(&reference.passage.document_id)
                    {
                        reference.score += adjustment * base.clamp(0.20, 1.0);
                    }
                }
            }
        }
    }
}

pub(crate) fn sort_references(ranked: &mut [Reference]) {
    ranked.sort_by(|a, b| {
        b.score
            .total_cmp(&a.score)
            .then_with(|| a.passage.document_title.cmp(&b.passage.document_title))
            .then_with(|| a.passage.ordinal.cmp(&b.passage.ordinal))
            .then_with(|| a.passage.id.cmp(&b.passage.id))
    });
}

#[cfg(test)]
mod tuning_tests {
    use super::{shared_phrase_score, LEXICAL_TUNING, PHRASE_RARITY_CAP};

    #[test]
    fn lexical_tuning_caps_stay_coherent() {
        let t = LEXICAL_TUNING;
        assert!(t.neighbor_result_cap > 0);
        assert!(t.bm25_expression_terms > 0 && t.word_expression_terms > 0);
        assert!(t.word_expression_terms >= t.phrase_expression_terms);
        assert!(t.word_fts_cap >= t.word_candidate_limit);
        assert!(t.phrase_fts_cap >= t.phrase_candidate_limit);
        assert!(t.other_books_fts_floor >= t.other_books_fts_multiplier);
        assert!(t.grouped_limit_cap > 0);
        assert!(t.phrase_rarity_floor_scale > 1.0);
    }

    #[test]
    fn shared_phrase_score_is_monotonic_and_bounded() {
        assert!(shared_phrase_score(2, 0.0) < shared_phrase_score(3, 0.0));
        assert!(shared_phrase_score(2, 1.0) < shared_phrase_score(2, 2.0));
        // A one-word phrase must not underflow the "words beyond two" bonus.
        assert_eq!(shared_phrase_score(1, 0.0), shared_phrase_score(2, 0.0));
        assert_eq!(
            shared_phrase_score(2, PHRASE_RARITY_CAP + 50.0),
            shared_phrase_score(2, PHRASE_RARITY_CAP)
        );
    }
}
