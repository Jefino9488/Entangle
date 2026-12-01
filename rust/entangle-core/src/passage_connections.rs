use crate::{
    bibliography, clause_extraction, concept_extraction, index_typed_assertions_cached,
    passage_row, relevance, semantic, terminology, Concept, ConnectionFeedback, CoreError,
    GroupedReferences, Passage, Reference, ReferenceEvidence, RelationshipType, ScoreBreakdown,
    Store, ASSERTION_INDEX_VERSION, PASSAGE_COLUMNS, PASSAGE_JOIN,
};
use rusqlite::{params, OptionalExtension, Row, TransactionBehavior};
use std::collections::{BTreeMap, BTreeSet, HashMap};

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
        let rules = terminology::load_predicate_rules(&self.connection)?;
        let mut inverses: HashMap<String, String> = HashMap::new();
        let mut opposites: HashMap<String, BTreeSet<String>> = HashMap::new();
        for rule in &rules {
            let canon = rule.canonical_predicate.to_uppercase();
            if let Some(inv) = &rule.inverse_predicate {
                let inv_u = inv.to_uppercase();
                inverses.insert(canon.clone(), inv_u.clone());
                inverses.insert(inv_u, canon.clone());
            }
            if let Some(opp) = &rule.opposite_predicate {
                let opp_u = opp.to_uppercase();
                opposites
                    .entry(canon.clone())
                    .or_default()
                    .insert(opp_u.clone());
                opposites.entry(opp_u).or_default().insert(canon);
            }
        }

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
        let cap = limit_per_group.clamp(1, 20) as usize;
        let sql = format!("SELECT {PASSAGE_COLUMNS} FROM {PASSAGE_JOIN} WHERE p.id=?1");
        let source = self
            .connection
            .query_row(&sql, [passage_id], passage_row)
            .optional()?
            .ok_or_else(|| {
                CoreError::Validation(format!("passage '{passage_id}' does not exist"))
            })?;

        let source_concepts: Vec<Concept> = self.concepts_for_passage(passage_id)?;
        let weights = semantic::load_retrieval_weights(&self.connection, "default");

        // 1. Typed relationships & contradictions
        let assertion_map = self.assertion_connections(&source, other_books_only)?;
        let mut related_relationships: Vec<Reference> = assertion_map.into_values().collect();
        self.apply_connection_feedback(&source, &mut related_relationships)?;
        for r in &mut related_relationships {
            self.enrich_hybrid_breakdown(&source, r, &weights)?;
        }
        sort_references(&mut related_relationships);
        related_relationships.truncate(cap);

        let mut seen_rel_ids: BTreeSet<String> = related_relationships
            .iter()
            .map(|r| r.passage.id.clone())
            .collect();

        // 2. Ranked Same-concept mentions across passage's concepts
        let mut same_concept_map: BTreeMap<String, Reference> = BTreeMap::new();
        for concept in source_concepts.iter().take(6) {
            let excl_doc = other_books_only.then_some(source.document_id.as_str());
            for mut r in self.references_for(&concept.id, excl_doc, cap as u32)? {
                if r.passage.id == source.id {
                    continue;
                }
                let entry = same_concept_map
                    .entry(r.passage.id.clone())
                    .or_insert_with(|| {
                        r.score_breakdown = Some(ScoreBreakdown {
                            lexical: 0.0,
                            concept: r.score,
                            relation: 0.0,
                            vector: 0.0,
                            bibliographic: 0.0,
                        });
                        r
                    });
                if entry.concept_id != concept.id && entry.score < 1.5 {
                    entry.score += 0.25;
                }
            }
        }
        let mut same_concept: Vec<Reference> = same_concept_map.into_values().collect();
        self.apply_connection_feedback(&source, &mut same_concept)?;
        sort_references(&mut same_concept);
        same_concept.truncate(cap);

        // 3. Dense semantic candidates, with the existing wording-based fallback for unembedded sources
        let mut similar_meaning = Vec::new();
        for hit in semantic::semantic_similar_passages(
            &self.connection,
            &source,
            other_books_only,
            cap * 2,
        )? {
            if seen_rel_ids.contains(&hit.passage.id) {
                continue;
            }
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
            let concept_score =
                semantic::concept_overlap_score(&self.connection, &source.id, &hit.passage.id)?;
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
            if similar_meaning.len() >= cap {
                break;
            }
        }
        self.apply_connection_feedback(&source, &mut similar_meaning)?;
        sort_references(&mut similar_meaning);

        // 4. Lexical wording & shared phrase matches
        let mut same_phrase =
            self.lexical_candidates(&source, other_books_only, &seen_rel_ids, &weights)?;
        self.apply_connection_feedback(&source, &mut same_phrase)?;
        sort_references(&mut same_phrase);
        same_phrase.truncate(cap);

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
        self.apply_connection_feedback(&source, &mut lexical_matches)?;
        sort_references(&mut lexical_matches);

        // 5. Bibliographic references
        let mut bibliographic =
            bibliography::bibliographic_connections(&self.connection, &source, other_books_only)?;
        self.apply_connection_feedback(&source, &mut bibliographic)?;
        sort_references(&mut bibliographic);
        bibliographic.truncate(cap);

        for group in [
            &mut related_relationships,
            &mut same_concept,
            &mut similar_meaning,
            &mut same_phrase,
            &mut lexical_matches,
            &mut bibliographic,
        ] {
            for r in group.iter_mut() {
                seen_rel_ids.insert(r.passage.id.clone());
                r.context = self.passage_context(&r.passage.id)?;
            }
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
        self.bm25_neighbors(&source, other_books_only, limit.clamp(1, 100))
    }

    fn bm25_neighbors(
        &self,
        source: &Passage,
        other_books_only: bool,
        limit: usize,
    ) -> Result<Vec<Passage>, CoreError> {
        let expression = semantic::bm25_expression(&self.connection, &source.text, 20)?;
        if expression.is_empty() {
            return Ok(Vec::new());
        }
        let sql = format!(
            "SELECT {PASSAGE_COLUMNS} FROM {PASSAGE_JOIN} JOIN passages_fts f ON p.rowid=f.rowid
             WHERE passages_fts MATCH ?1 AND p.id<>?2 AND (?3 IS NULL OR d.id<>?3)
             ORDER BY bm25(passages_fts),p.id LIMIT ?4"
        );
        let mut query = self.connection.prepare_cached(&sql)?;
        let rows = query.query_map(
            params![
                expression,
                source.id,
                other_books_only.then_some(&source.document_id),
                limit
            ],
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
        let source_wording = relevance::surface_terms(&source.text);
        let focus_terms: BTreeSet<String> = source_wording.keys().cloned().collect();
        if focus_terms.len() < 2 {
            return Ok(Vec::new());
        }
        let total: f64 = self
            .connection
            .query_row("SELECT count(*) FROM passages", [], |r| r.get::<_, u32>(0))?
            as f64;
        let mut idf_weights = BTreeMap::new();
        let mut vocabulary = self
            .connection
            .prepare("SELECT doc FROM passage_terms WHERE term=?1")?;
        for term in &focus_terms {
            let frequency = vocabulary
                .query_row([term], |r| r.get::<_, u32>(0))
                .optional()?
                .unwrap_or(0) as f64;
            idf_weights.insert(
                term.clone(),
                (1.0 + (total - frequency + 0.5) / (frequency + 0.5)).ln(),
            );
        }
        let mut ranked_terms: Vec<_> = idf_weights.iter().collect();
        ranked_terms.sort_by(|a, b| b.1.total_cmp(a.1).then_with(|| a.0.cmp(b.0)));
        let word_expression = ranked_terms
            .into_iter()
            .take(18)
            .map(|(term, _)| format!("\"{}\"*", term.replace('"', "")))
            .collect::<Vec<_>>()
            .join(" OR ");
        let mut phrases: Vec<_> = relevance::phrases(&source.text)
            .into_iter()
            .filter_map(|phrase| {
                let strongest = phrase
                    .iter()
                    .filter_map(|word| idf_weights.get(&relevance::normalized(word)).copied())
                    .fold(0.0, f64::max);
                (strongest >= (total / 2.5).ln().clamp(0.0, 4.4)).then_some((phrase, strongest))
            })
            .collect();
        phrases.sort_by(|(a, aw), (b, bw)| {
            bw.total_cmp(aw)
                .then_with(|| b.len().cmp(&a.len()))
                .then_with(|| a.cmp(b))
        });
        phrases.truncate(8);
        let phrase_expression = phrases
            .iter()
            .map(|(phrase, _)| relevance::phrase_search(phrase))
            .collect::<Vec<_>>()
            .join(" OR ");
        let sql = format!(
            "SELECT {PASSAGE_COLUMNS} FROM {PASSAGE_JOIN} JOIN passages_fts f ON p.rowid=f.rowid
            WHERE passages_fts MATCH ?1 AND p.id<>?2 AND (?3 IS NULL OR d.id<>?3)
            ORDER BY bm25(passages_fts),d.title,p.ordinal LIMIT ?4"
        );
        let mut query = self.connection.prepare(&sql)?;
        let excluded_document = other_books_only.then_some(&source.document_id);
        let mut candidates = BTreeMap::new();
        for (expression, limit) in [
            (
                word_expression.as_str(),
                if focus_terms.len() >= 4 { 64 } else { 0 },
            ),
            (phrase_expression.as_str(), 36),
        ] {
            if expression.is_empty() || limit == 0 {
                continue;
            }
            for row in query.query_map(
                params![expression, source.id, excluded_document, limit],
                passage_row,
            )? {
                let passage = row?;
                candidates.entry(passage.id.clone()).or_insert(passage);
            }
        }

        let mut out = Vec::new();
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
                    .take(6)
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
                        let lex_score =
                            0.11 + (phrase.len() - 2) as f64 * 0.045 + rarity.min(10.0) * 0.012;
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
                let c_score =
                    semantic::concept_overlap_score(&self.connection, &source.id, &candidate.id)?;
                let v_score =
                    semantic::pairwise_vector_similarity(&self.connection, source, &candidate);
                let combined = (lex_score * (0.6 + weights.lexical_weight)
                    + weights.concept_weight * c_score * 0.35
                    + weights.vector_weight * v_score * 0.25)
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
        Ok(out)
    }

    pub(crate) fn enrich_hybrid_breakdown(
        &self,
        source: &Passage,
        reference: &mut Reference,
        weights: &crate::RetrievalWeights,
    ) -> Result<(), CoreError> {
        let s_terms = relevance::terms(&source.text);
        let c_terms = relevance::terms(&reference.passage.text);
        let overlap = if s_terms.is_empty() || c_terms.is_empty() {
            0.0
        } else {
            s_terms.intersection(&c_terms).count() as f64
                / ((s_terms.len() * c_terms.len()) as f64).sqrt()
        };
        let c_score =
            semantic::concept_overlap_score(&self.connection, &source.id, &reference.passage.id)?;
        let v_score =
            semantic::pairwise_vector_similarity(&self.connection, source, &reference.passage);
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
        self.relation_cache.borrow_mut().1.clear();
        Ok(())
    }

    pub(crate) fn apply_connection_feedback(
        &self,
        source: &Passage,
        ranked: &mut [Reference],
    ) -> Result<(), CoreError> {
        if ranked.is_empty()
            || !self.connection.query_row(
                "SELECT EXISTS(SELECT 1 FROM connection_feedback)",
                [],
                |row| row.get::<_, bool>(0),
            )?
        {
            return Ok(());
        }
        let mut query = self.connection.prepare_cached(
            "SELECT second_passage_id, vote FROM connection_feedback WHERE first_passage_id=?1
             UNION ALL
             SELECT first_passage_id, vote FROM connection_feedback WHERE second_passage_id=?1",
        )?;
        let votes = query
            .query_map([&source.id], |row| {
                Ok((row.get::<_, String>(0)?, row.get::<_, i32>(1)?))
            })?
            .collect::<Result<BTreeMap<_, _>, _>>()?;
        let mut by_book = self.connection.prepare_cached(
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
        for reference in ranked {
            match votes.get(&reference.passage.id) {
                Some(1) => {
                    reference.feedback = Some(ConnectionFeedback::Helpful);
                    reference.score += 2.0;
                }
                Some(-1) => {
                    reference.feedback = Some(ConnectionFeedback::Unhelpful);
                    reference.score -= 2.0;
                }
                _ => {
                    if let Some(adjustment) = book_adjustments.get(&reference.passage.document_id) {
                        reference.score += adjustment;
                    }
                }
            }
        }
        Ok(())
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
