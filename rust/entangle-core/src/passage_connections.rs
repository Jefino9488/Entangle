use crate::{
    concept_extraction, index_typed_assertions, passage_row, ConnectionFeedback, CoreError,
    Passage, Reference, ReferenceEvidence, Store, PASSAGE_COLUMNS, PASSAGE_JOIN,
};
use rusqlite::{params, Row, TransactionBehavior};
use std::collections::BTreeMap;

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
    quote: String,
    start: u32,
    end: u32,
}

const ASSERTION_COLUMNS: &str = "r.id, r.source_concept_id, cs.label, r.relationship_type,
    r.target_concept_id, co.label, a.negated, a.modality, ev.excerpt_quote, ev.start_offset, ev.end_offset";
const ASSERTION_JOIN: &str = "JOIN evidence ev ON p.id=ev.passage_id
    JOIN assertions a ON ev.assertion_id=a.id
    JOIN relationships r ON a.relationship_id=r.id
    JOIN concepts cs ON cs.id=r.source_concept_id JOIN concepts co ON co.id=r.target_concept_id";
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
            quote: row.get(20)?,
            start: row.get(21)?,
            end: row.get(22)?,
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

    fn description(&self) -> String {
        let predicate = self.predicate.to_lowercase().replace('_', " ");
        let qualifier = match (self.negated, self.modality.as_str()) {
            (true, "possible") => "possibly not ",
            (true, "probable") => "probably not ",
            (true, _) => "not ",
            (false, "possible") => "possibly ",
            (false, "probable") => "probably ",
            _ => "",
        };
        format!(
            "{} → {qualifier}{predicate} → {}",
            self.subject, self.object
        )
    }
}

impl Store {
    /// Fill the assertion index for pre-v8 passages without replacing their IDs or annotations.
    pub fn backfill_passage_assertions(&mut self, limit: u32) -> Result<u32, CoreError> {
        let relation_vocab = self.active_relation_vocab();
        let tx = self
            .connection
            .transaction_with_behavior(TransactionBehavior::Immediate)?;
        let passages = {
            let mut query = tx.prepare(
                "SELECT id, edition_id, text FROM passages WHERE assertions_indexed=0 ORDER BY id LIMIT ?1",
            )?;
            let rows = query.query_map([limit.clamp(1, 32)], |row| {
                Ok((
                    row.get::<_, String>(0)?,
                    row.get::<_, String>(1)?,
                    row.get::<_, String>(2)?,
                ))
            })?;
            rows.collect::<Result<Vec<_>, _>>()?
        };
        for (id, edition, text) in &passages {
            let phrases = concept_extraction::keyphrases(text);
            index_typed_assertions(&tx, id, edition, text, &phrases, &relation_vocab)?;
            tx.execute("UPDATE passages SET assertions_indexed=1 WHERE id=?1", [id])?;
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
        let fields = format!(
            "SELECT {PASSAGE_COLUMNS}, {ASSERTION_COLUMNS}
            FROM {PASSAGE_JOIN} {ASSERTION_JOIN}"
        );
        let mut focus = self.connection.prepare(&format!(
            "{fields} WHERE p.id=?1 AND {GROUNDED}
             ORDER BY a.confidence DESC, a.id LIMIT 6"
        ))?;
        let mut related = self.connection.prepare(&format!(
            "{fields} WHERE (r.source_concept_id=?1 OR r.target_concept_id=?1)
             AND p.id<>?2 AND (?3 IS NULL OR d.id<>?3) AND {GROUNDED}
             ORDER BY (r.id=?4) DESC, (d.id<>?5) DESC, a.confidence DESC, a.id, p.id LIMIT 12"
        ))?;
        let mut matches = BTreeMap::<String, Reference>::new();
        for row in focus.query_map([&source.id], PassageAssertion::from_row)? {
            let assertion = row?;
            let Some(source_quote) = assertion.evidence(true) else {
                continue;
            };
            for (concept_id, label) in [
                (&assertion.subject_id, &assertion.subject),
                (&assertion.object_id, &assertion.object),
            ] {
                let candidates = related.query_map(
                    params![
                        concept_id,
                        source.id,
                        other_books_only.then_some(&source.document_id),
                        assertion.relationship_id,
                        source.document_id
                    ],
                    PassageAssertion::from_row,
                )?;
                for candidate in candidates {
                    let candidate = candidate?;
                    let same_relationship = assertion.relationship_id == candidate.relationship_id;
                    let other_book = source.document_id != candidate.passage.document_id;
                    let score = 0.78
                        + if same_relationship { 0.30 } else { 0.0 }
                        + if other_book { 0.04 } else { 0.0 };
                    if matches
                        .get(&candidate.passage.id)
                        .is_some_and(|previous| previous.score >= score)
                    {
                        continue;
                    }
                    let Some(candidate_quote) = candidate.evidence(false) else {
                        continue;
                    };
                    let summary = match (same_relationship, assertion.negated == candidate.negated)
                    {
                        (true, false) => format!(
                            "Different wording on whether this relationship holds for {label}"
                        ),
                        (true, true) => {
                            format!("Both sources describe the same relationship involving {label}")
                        }
                        (false, _) => format!(
                            "The sources describe different relationships involving {label}"
                        ),
                    };
                    let explanation = format!(
                        "{summary}.\nReading passage · {}\nRelated passage · {}",
                        assertion.description(),
                        candidate.description()
                    );
                    matches.insert(
                        candidate.passage.id.clone(),
                        Reference {
                            passage: candidate.passage,
                            concept_id: concept_id.clone(),
                            relationship_type: "TYPED_ASSERTION_CONNECTION".into(),
                            explanation,
                            verification_status: "source-assertions-quotes-checked".into(),
                            context: Vec::new(),
                            score,
                            evidence: vec![source_quote.clone(), candidate_quote],
                            feedback: None,
                        },
                    );
                }
            }
        }
        Ok(matches)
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
        // Two net votes between books can break close calls for new pairs.
        // Derive this from current votes so clearing a vote or deleting a book also unlearns it.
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
