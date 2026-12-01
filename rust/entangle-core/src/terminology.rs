//! Concept identity resolution, contextual disambiguation, and pluggable terminology adapter.
//!
//! Zero hardcoding: all terminology codes, synonyms, and equivalence mappings are stored
//! in SQLite as separate evidence layers and never overwrite observed book wording.
use crate::concept_extraction::morphological_key;
use crate::models::{
    ConceptEquivalence, ConceptIdentity, PredicateRule, TerminologyMapping, TerminologyMappingInput,
};
use crate::{canonical_concept_name, fnv1a_64, CoreError, Store};
use rusqlite::{params, Connection, OptionalExtension, Transaction};
use std::collections::{BTreeMap, BTreeSet};

/// Resolve newly indexed concepts against SQLite `terminology_entries`, morphological variants,
/// and unambiguous acronym expansions without mutating `concepts.label` or `concepts.canonical_name`.
#[allow(clippy::too_many_arguments)]
pub(crate) fn resolve_concept_in_tx_fast(
    tx: &Transaction<'_>,
    concept_id: &str,
    canonical: &str,
    aliases: &[String],
    document_id: &str,
    passage_text: &str,
    has_terminology_entries: bool,
    is_new_concept: bool,
) -> Result<(), CoreError> {
    let mut morph_cache: Option<String> = None;

    // 1. Match against imported external terminology dictionary entries in SQLite.
    if has_terminology_entries {
        let morph = morphological_key(canonical);
        morph_cache = Some(morph.clone());
        let mut candidate_terms = BTreeSet::new();
        candidate_terms.insert(canonical.to_string());
        if !morph.is_empty() {
            candidate_terms.insert(morph);
        }
        for alias in aliases {
            let norm = canonical_concept_name(alias);
            if !norm.is_empty() {
                candidate_terms.insert(norm.clone());
                let am = morphological_key(&norm);
                if !am.is_empty() {
                    candidate_terms.insert(am);
                }
            }
        }
        let mut stmt = tx.prepare_cached(
            "SELECT system, code, preferred_term, confidence, source_detail
             FROM terminology_entries
             WHERE term_normalized = ?1",
        )?;
        for term in &candidate_terms {
            let rows = stmt
                .query_map([term], |r| {
                    Ok((
                        r.get::<_, String>(0)?,
                        r.get::<_, String>(1)?,
                        r.get::<_, String>(2)?,
                        r.get::<_, f64>(3)?,
                        r.get::<_, String>(4)?,
                    ))
                })?
                .collect::<Result<Vec<_>, _>>()?;
            for (system, code, preferred_term, confidence, source_detail) in rows {
                link_concept_to_terminology_tx(
                    tx,
                    concept_id,
                    &system,
                    &code,
                    &preferred_term,
                    confidence,
                    "terminology-adapter",
                    &source_detail,
                )?;
            }
        }
    }

    // 2. Link morphological/orthographic concept variants already present in the library.
    //    Symmetric edges are created on first insertion, so already-existing concepts only need linking when new peers arrive.
    if is_new_concept {
        let morph = morph_cache.unwrap_or_else(|| morphological_key(canonical));
        if !morph.is_empty() {
            let first_word = morph.split_whitespace().next().unwrap_or(&morph);
            let prefix_end = format!("{first_word}\u{10FFFF}");
            let mut other_stmt = tx.prepare_cached(
                "SELECT id, canonical_name FROM concepts
                 WHERE id <> ?1 AND (canonical_name = ?2 OR (canonical_name >= ?3 AND canonical_name < ?4))
                 LIMIT 8",
            )?;
            let others = other_stmt
                .query_map(params![concept_id, morph, first_word, prefix_end], |r| {
                    Ok((r.get::<_, String>(0)?, r.get::<_, String>(1)?))
                })?
                .collect::<Result<Vec<_>, _>>()?;
            for (other_id, other_canon) in others {
                if morphological_key(&other_canon) == morph {
                    upsert_equivalence_tx(
                        tx,
                        concept_id,
                        &other_id,
                        "MORPHOLOGICAL",
                        0.92,
                        "deterministic-morphology",
                        &format!("Normalized form '{morph}' matches '{other_canon}'"),
                    )?;
                }
            }
        }
    }

    // 3. Disambiguate standalone acronym concepts against full phrases that declared the acronym.
    let is_short_acronym = canonical.len() >= 2
        && canonical.len() <= 6
        && !canonical.contains(' ')
        && canonical.chars().all(|c| c.is_ascii_alphanumeric());
    if is_short_acronym {
        disambiguate_acronym_tx(tx, concept_id, canonical, document_id, passage_text)?;
    }

    // 4. If this concept itself declared an acronym alias (e.g. "Central Nervous System (CNS)"),
    //    link any existing standalone acronym concepts in the same document.
    for alias in aliases {
        let alias_norm = canonical_concept_name(alias);
        if alias_norm != canonical
            && alias_norm.len() >= 2
            && alias_norm.len() <= 6
            && !alias_norm.contains(' ')
        {
            let standalone_id = format!("c:{alias_norm}");
            let mut exists_stmt =
                tx.prepare_cached("SELECT EXISTS(SELECT 1 FROM concepts WHERE id=?1)")?;
            let exists: bool = exists_stmt.query_row([&standalone_id], |r| r.get(0))?;
            if exists && standalone_id != concept_id {
                disambiguate_acronym_tx(
                    tx,
                    &standalone_id,
                    &alias_norm,
                    document_id,
                    passage_text,
                )?;
            }
        }
    }

    Ok(())
}

fn disambiguate_acronym_tx(
    tx: &Transaction<'_>,
    acronym_concept_id: &str,
    acronym_lower: &str,
    document_id: &str,
    passage_text: &str,
) -> Result<(), CoreError> {
    let mut stmt = tx.prepare_cached(
        "SELECT DISTINCT c.id, c.label, d.id
         FROM concept_aliases a
         JOIN concepts c ON c.id = a.concept_id
         LEFT JOIN concept_mentions m ON m.concept_id = c.id
         LEFT JOIN passages p ON p.id = m.passage_id
         LEFT JOIN document_editions e ON e.id = p.edition_id
         LEFT JOIN documents d ON d.id = e.document_id
         WHERE lower(a.alias) = ?1 AND c.id <> ?2",
    )?;
    let candidates = stmt
        .query_map(params![acronym_lower, acronym_concept_id], |r| {
            Ok((
                r.get::<_, String>(0)?,
                r.get::<_, String>(1)?,
                r.get::<_, Option<String>>(2)?,
            ))
        })?
        .collect::<Result<Vec<_>, _>>()?;

    if candidates.is_empty() {
        return Ok(());
    }

    // Prefer same-document expansions first; if unique across library or contextually dominant, link.
    let same_doc: Vec<&(String, String, Option<String>)> = candidates
        .iter()
        .filter(|(_, _, doc)| doc.as_deref() == Some(document_id))
        .collect();
    let unique_targets: BTreeSet<&str> = if !same_doc.is_empty() {
        same_doc.iter().map(|(id, _, _)| id.as_str()).collect()
    } else {
        candidates.iter().map(|(id, _, _)| id.as_str()).collect()
    };

    if unique_targets.len() == 1 {
        let target_id = unique_targets.into_iter().next().unwrap();
        let target_label = candidates
            .iter()
            .find(|(id, _, _)| id == target_id)
            .map(|(_, l, _)| l.as_str())
            .unwrap_or(target_id);
        upsert_equivalence_tx(
            tx,
            acronym_concept_id,
            target_id,
            "ABBREVIATION",
            if !same_doc.is_empty() { 0.94 } else { 0.78 },
            "contextual-disambiguation",
            &format!("Abbreviation '{acronym_lower}' resolved to '{target_label}'"),
        )?;
        return Ok(());
    }

    // Multiple candidate expansions exist: score using shared passage context terms (word-sense disambiguation).
    let context_terms: BTreeSet<String> = crate::relevance::terms(passage_text);
    let mut scored: Vec<(String, String, f64)> = Vec::new();
    let mut ctx_stmt = tx.prepare_cached(
        "SELECT p.text FROM passages p
         JOIN concept_mentions m ON m.passage_id = p.id
         WHERE m.concept_id = ?1 LIMIT 6",
    )?;
    for target_id in unique_targets {
        let mut cand_terms = BTreeSet::new();
        let texts = ctx_stmt
            .query_map([target_id], |r| r.get::<_, String>(0))?
            .collect::<Result<Vec<_>, _>>()?;
        for t in texts {
            cand_terms.extend(crate::relevance::terms(&t));
        }
        let overlap = context_terms.intersection(&cand_terms).count() as f64;
        let union = context_terms.union(&cand_terms).count().max(1) as f64;
        let jaccard = overlap / union;
        let label = candidates
            .iter()
            .find(|(id, _, _)| id == target_id)
            .map(|(_, l, _)| l.clone())
            .unwrap_or_else(|| target_id.to_string());
        scored.push((target_id.to_string(), label, jaccard));
    }
    scored.sort_by(|a, b| b.2.total_cmp(&a.2).then_with(|| a.0.cmp(&b.0)));
    if let Some((best_id, best_label, best_score)) = scored.first() {
        let second_score = scored.get(1).map(|x| x.2).unwrap_or(0.0);
        if *best_score >= 0.08 && *best_score >= second_score * 1.35 + 0.02 {
            upsert_equivalence_tx(
                tx,
                acronym_concept_id,
                best_id,
                "ABBREVIATION",
                (0.65 + best_score).clamp(0.65, 0.92),
                "contextual-disambiguation",
                &format!("Contextually disambiguated '{acronym_lower}' as '{best_label}'"),
            )?;
        }
    }
    Ok(())
}

#[allow(clippy::too_many_arguments)]
pub(crate) fn link_concept_to_terminology_tx(
    tx: &Transaction<'_>,
    concept_id: &str,
    system: &str,
    code: &str,
    preferred_term: &str,
    confidence: f64,
    provenance: &str,
    source_detail: &str,
) -> Result<(), CoreError> {
    let id = format!("tm:{:016x}", fnv1a_64(&[concept_id, system, code]));
    tx.execute(
        "INSERT INTO terminology_mappings(id, concept_id, system, code, preferred_term, confidence, provenance, source_detail)
         VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)
         ON CONFLICT(concept_id, system, code) DO UPDATE SET
         preferred_term = excluded.preferred_term,
         confidence = max(terminology_mappings.confidence, excluded.confidence),
         source_detail = excluded.source_detail",
        params![
            id,
            concept_id,
            system,
            code,
            preferred_term,
            confidence.clamp(0.0, 1.0),
            provenance,
            source_detail
        ],
    )?;

    // Connect any other concepts mapped to the exact same (system, code) via TERMINOLOGY_MATCH!
    let mut others = tx.prepare_cached(
        "SELECT concept_id FROM terminology_mappings WHERE system = ?1 AND code = ?2 AND concept_id <> ?3",
    )?;
    let peer_ids = others
        .query_map(params![system, code, concept_id], |r| r.get::<_, String>(0))?
        .collect::<Result<Vec<_>, _>>()?;
    for peer_id in peer_ids {
        upsert_equivalence_tx(
            tx,
            concept_id,
            &peer_id,
            "TERMINOLOGY_MATCH",
            confidence.clamp(0.0, 1.0),
            provenance,
            &format!("Shared {system}:{code} ({preferred_term})"),
        )?;
    }
    Ok(())
}

pub(crate) fn upsert_equivalence_tx(
    tx: &Transaction<'_>,
    a: &str,
    b: &str,
    relation_kind: &str,
    confidence: f64,
    provenance: &str,
    evidence_note: &str,
) -> Result<(), CoreError> {
    if a == b || a.is_empty() || b.is_empty() {
        return Ok(());
    }
    let symmetric = matches!(
        relation_kind,
        "SYNONYM" | "ABBREVIATION" | "TERMINOLOGY_MATCH" | "MORPHOLOGICAL"
    );
    let pairs: Vec<(&str, &str, &str)> = if symmetric {
        vec![(a, b, relation_kind), (b, a, relation_kind)]
    } else if relation_kind == "BROADER" {
        vec![(a, b, "BROADER"), (b, a, "NARROWER")]
    } else if relation_kind == "NARROWER" {
        vec![(a, b, "NARROWER"), (b, a, "BROADER")]
    } else {
        vec![(a, b, relation_kind)]
    };

    let mut eq_stmt = tx.prepare_cached(
        "INSERT INTO concept_equivalences(id, source_concept_id, target_concept_id, relation_kind, confidence, provenance, evidence_note)
         VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)
         ON CONFLICT(source_concept_id, target_concept_id, relation_kind) DO UPDATE SET
         confidence = max(concept_equivalences.confidence, excluded.confidence),
         evidence_note = excluded.evidence_note",
    )?;
    for (src, dst, kind) in pairs {
        let id = format!("eq:{:016x}", fnv1a_64(&[src, dst, kind]));
        eq_stmt.execute(params![
            id,
            src,
            dst,
            kind,
            confidence.clamp(0.0, 1.0),
            provenance,
            evidence_note
        ])?;
    }
    Ok(())
}

/// Load SQLite predicate rules (optionally filtered to active domain + global rules).
pub(crate) fn load_predicate_rules(conn: &Connection) -> Result<Vec<PredicateRule>, CoreError> {
    let mut stmt = conn.prepare(
        "SELECT id, surface_form, canonical_predicate, inverse_predicate, opposite_predicate, domain_id
         FROM predicate_rules
         WHERE domain_id IS NULL
            OR domain_id = (SELECT id FROM domain_profiles WHERE is_active = 1 LIMIT 1)
         ORDER BY length(surface_form) DESC, id",
    )?;
    let rows = stmt.query_map([], |r| {
        Ok(PredicateRule {
            id: r.get(0)?,
            surface_form: r.get(1)?,
            canonical_predicate: r.get(2)?,
            inverse_predicate: r.get(3)?,
            opposite_predicate: r.get(4)?,
            domain_id: r.get(5)?,
        })
    })?;
    Ok(rows.collect::<Result<Vec<_>, _>>()?)
}

/// Collect a concept's identity closure (itself + equivalent concepts from `concept_equivalences`,
/// `SAME_AS` assertions, and shared terminology codes).
pub(crate) fn equivalent_concepts(
    conn: &Connection,
    concept_id: &str,
) -> Result<BTreeMap<String, (String, f64)>, CoreError> {
    let mut map = BTreeMap::new();
    map.insert(concept_id.to_string(), ("exact".to_string(), 1.0));

    let mut eq_stmt = conn.prepare_cached(
        "SELECT target_concept_id, relation_kind, confidence, evidence_note
         FROM concept_equivalences
         WHERE source_concept_id = ?1 AND relation_kind IN ('SYNONYM','ABBREVIATION','TERMINOLOGY_MATCH','MORPHOLOGICAL')",
    )?;
    for row in eq_stmt.query_map([concept_id], |r| {
        Ok((
            r.get::<_, String>(0)?,
            r.get::<_, String>(1)?,
            r.get::<_, f64>(2)?,
            r.get::<_, String>(3)?,
        ))
    })? {
        let (target_id, kind, conf, note) = row?;
        let reason = if note.is_empty() { kind } else { note };
        map.entry(target_id)
            .and_modify(|existing: &mut (String, f64)| {
                if conf > existing.1 {
                    *existing = (reason.clone(), conf);
                }
            })
            .or_insert((reason, conf));
    }

    let mut same_stmt = conn.prepare_cached(
        "SELECT CASE WHEN r.source_concept_id = ?1 THEN r.target_concept_id ELSE r.source_concept_id END
         FROM relationships r
         JOIN assertions a ON a.relationship_id = r.id
         WHERE r.relationship_type = 'SAME_AS'
           AND (r.source_concept_id = ?1 OR r.target_concept_id = ?1)
           AND a.review_status <> 'rejected'",
    )?;
    for row in same_stmt.query_map([concept_id], |r| r.get::<_, String>(0))? {
        let target_id = row?;
        map.entry(target_id)
            .or_insert_with(|| ("Linked via SAME_AS relationship".to_string(), 0.95));
    }

    Ok(map)
}

impl Store {
    /// Import data-driven terminology entries (system, code, preferred_term, synonyms) into SQLite
    /// and retroactively resolve all matching existing concepts without overwriting original text.
    pub fn import_terminology_mappings(
        &mut self,
        entries: &[TerminologyMappingInput],
    ) -> Result<u32, CoreError> {
        let tx = self.connection.transaction()?;
        let mut affected = 0_u32;

        for entry in entries {
            let system = entry.system.trim();
            let code = entry.code.trim();
            let preferred = entry.preferred_term.trim();
            if system.is_empty() || code.is_empty() || preferred.is_empty() {
                continue;
            }
            let conf = if entry.confidence.is_finite() {
                entry.confidence.clamp(0.0, 1.0)
            } else {
                1.0
            };
            let synonyms_json =
                serde_json::to_string(&entry.synonyms).unwrap_or_else(|_| "[]".to_string());

            let mut terms = BTreeSet::new();
            for raw in std::iter::once(entry.term.as_str())
                .chain(std::iter::once(preferred))
                .chain(entry.synonyms.iter().map(String::as_str))
            {
                let norm = canonical_concept_name(raw);
                if !norm.is_empty() {
                    terms.insert(norm.clone());
                    let morph = morphological_key(&norm);
                    if !morph.is_empty() {
                        terms.insert(morph);
                    }
                }
            }

            for term_norm in &terms {
                let entry_id = format!("te:{:016x}", fnv1a_64(&[term_norm, system, code]));
                tx.execute(
                    "INSERT INTO terminology_entries(id, term_normalized, system, code, preferred_term, synonyms_json, confidence, source_detail)
                     VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)
                     ON CONFLICT(term_normalized, system, code) DO UPDATE SET
                     preferred_term = excluded.preferred_term,
                     synonyms_json = excluded.synonyms_json,
                     confidence = max(terminology_entries.confidence, excluded.confidence),
                     source_detail = excluded.source_detail",
                    params![
                        entry_id,
                        term_norm,
                        system,
                        code,
                        preferred,
                        synonyms_json,
                        conf,
                        entry.source_detail.trim()
                    ],
                )?;

                // Match existing concepts by canonical_name or observed alias
                let matched_ids: Vec<String> = {
                    let mut c_stmt = tx.prepare_cached(
                        "SELECT DISTINCT c.id FROM concepts c
                         LEFT JOIN concept_aliases a ON a.concept_id = c.id
                         WHERE c.canonical_name = ?1 OR lower(a.alias) = ?1",
                    )?;
                    let rows = c_stmt.query_map([term_norm], |r| r.get::<_, String>(0))?;
                    rows.collect::<Result<Vec<_>, _>>()?
                };
                for cid in matched_ids {
                    link_concept_to_terminology_tx(
                        &tx,
                        &cid,
                        system,
                        code,
                        preferred,
                        conf,
                        "terminology-adapter",
                        entry.source_detail.trim(),
                    )?;
                    affected += 1;
                }
            }
        }

        tx.commit()?;
        if affected > 0 {
            self.invalidate_caches();
        }
        Ok(affected)
    }

    /// Import terminology entries from JSON array:
    /// `[{"term":"...", "system":"...", "code":"...", "preferred_term":"...", "synonyms":["..."], "confidence":1.0, "source_detail":"..."}]`
    pub fn import_terminology_json(&mut self, json: &str) -> Result<u32, CoreError> {
        #[derive(serde::Deserialize)]
        struct JsonEntry {
            term: String,
            system: String,
            code: String,
            #[serde(default)]
            preferred_term: Option<String>,
            #[serde(default)]
            synonyms: Vec<String>,
            #[serde(default = "default_conf")]
            confidence: f64,
            #[serde(default)]
            source_detail: String,
        }
        fn default_conf() -> f64 {
            1.0
        }
        let parsed: Vec<JsonEntry> = serde_json::from_str(json)
            .map_err(|e| CoreError::Validation(format!("Invalid terminology JSON: {e}")))?;
        let inputs: Vec<TerminologyMappingInput> = parsed
            .into_iter()
            .map(|e| {
                let preferred = e.preferred_term.unwrap_or_else(|| e.term.clone());
                TerminologyMappingInput {
                    term: e.term,
                    system: e.system,
                    code: e.code,
                    preferred_term: preferred,
                    synonyms: e.synonyms,
                    confidence: e.confidence,
                    source_detail: e.source_detail,
                }
            })
            .collect();
        self.import_terminology_mappings(&inputs)
    }

    /// Import terminology entries from TSV (`term \t system \t code \t preferred_term \t synonym1;synonym2`).
    pub fn import_terminology_tsv(&mut self, tsv: &str) -> Result<u32, CoreError> {
        let mut inputs = Vec::new();
        for line in tsv.lines() {
            let trimmed = line.trim();
            if trimmed.is_empty() || trimmed.starts_with('#') {
                continue;
            }
            let cols: Vec<&str> = trimmed.split('\t').collect();
            if cols.len() < 3 {
                continue;
            }
            let term = cols[0].trim();
            let system = cols[1].trim();
            let code = cols[2].trim();
            if term.eq_ignore_ascii_case("term") && system.eq_ignore_ascii_case("system") {
                continue;
            }
            let preferred = cols
                .get(3)
                .map(|s| s.trim())
                .filter(|s| !s.is_empty())
                .unwrap_or(term);
            let synonyms = cols
                .get(4)
                .map(|s| {
                    s.split([';', '|', ','])
                        .map(str::trim)
                        .filter(|x| !x.is_empty())
                        .map(str::to_string)
                        .collect()
                })
                .unwrap_or_default();
            inputs.push(TerminologyMappingInput {
                term: term.to_string(),
                system: system.to_string(),
                code: code.to_string(),
                preferred_term: preferred.to_string(),
                synonyms,
                confidence: 1.0,
                source_detail: "TSV import".to_string(),
            });
        }
        self.import_terminology_mappings(&inputs)
    }

    pub fn link_concept_equivalence(
        &mut self,
        source_concept_id: &str,
        target_concept_id: &str,
        relation_kind: &str,
        provenance: &str,
        evidence_note: &str,
    ) -> Result<(), CoreError> {
        if source_concept_id == target_concept_id {
            return Err(CoreError::Validation(
                "Source and target concepts must be distinct".into(),
            ));
        }
        if !matches!(
            relation_kind,
            "SYNONYM"
                | "ABBREVIATION"
                | "TERMINOLOGY_MATCH"
                | "MORPHOLOGICAL"
                | "BROADER"
                | "NARROWER"
        ) {
            return Err(CoreError::Validation(format!(
                "Invalid equivalence relation_kind '{relation_kind}'"
            )));
        }
        let tx = self.connection.transaction()?;
        for cid in [source_concept_id, target_concept_id] {
            let exists: bool = tx.query_row(
                "SELECT EXISTS(SELECT 1 FROM concepts WHERE id=?1)",
                [cid],
                |r| r.get(0),
            )?;
            if !exists {
                return Err(CoreError::Validation(format!(
                    "Concept '{cid}' does not exist"
                )));
            }
        }
        upsert_equivalence_tx(
            &tx,
            source_concept_id,
            target_concept_id,
            relation_kind,
            1.0,
            if provenance.trim().is_empty() {
                "reader"
            } else {
                provenance.trim()
            },
            evidence_note.trim(),
        )?;
        tx.commit()?;
        self.invalidate_caches();
        Ok(())
    }

    pub fn concept_identity(&self, concept_id: &str) -> Result<ConceptIdentity, CoreError> {
        let concept = self.concept(concept_id)?;
        let mut alias_stmt = self.connection.prepare(
            "SELECT alias FROM concept_aliases WHERE concept_id = ?1 ORDER BY alias COLLATE NOCASE",
        )?;
        let aliases = alias_stmt
            .query_map([concept_id], |r| r.get::<_, String>(0))?
            .collect::<Result<Vec<_>, _>>()?;

        let mut tm_stmt = self.connection.prepare(
            "SELECT id, concept_id, system, code, preferred_term, confidence, provenance, source_detail
             FROM terminology_mappings WHERE concept_id = ?1 ORDER BY confidence DESC, system, code",
        )?;
        let terminology_mappings = tm_stmt
            .query_map([concept_id], |r| {
                Ok(TerminologyMapping {
                    id: r.get(0)?,
                    concept_id: r.get(1)?,
                    system: r.get(2)?,
                    code: r.get(3)?,
                    preferred_term: r.get(4)?,
                    confidence: r.get(5)?,
                    provenance: r.get(6)?,
                    source_detail: r.get(7)?,
                })
            })?
            .collect::<Result<Vec<_>, _>>()?;

        let mut eq_stmt = self.connection.prepare(
            "SELECT e.id, e.source_concept_id, e.target_concept_id, c.label, e.relation_kind, e.confidence, e.provenance, e.evidence_note
             FROM concept_equivalences e
             JOIN concepts c ON c.id = e.target_concept_id
             WHERE e.source_concept_id = ?1
             ORDER BY e.confidence DESC, c.label",
        )?;
        let equivalences = eq_stmt
            .query_map([concept_id], |r| {
                Ok(ConceptEquivalence {
                    id: r.get(0)?,
                    source_concept_id: r.get(1)?,
                    target_concept_id: r.get(2)?,
                    target_label: r.get(3)?,
                    relation_kind: r.get(4)?,
                    confidence: r.get(5)?,
                    provenance: r.get(6)?,
                    evidence_note: r.get(7)?,
                })
            })?
            .collect::<Result<Vec<_>, _>>()?;

        Ok(ConceptIdentity {
            concept,
            aliases,
            terminology_mappings,
            equivalences,
        })
    }

    pub fn register_predicate_rule(
        &mut self,
        surface_form: &str,
        canonical_predicate: &str,
        inverse_predicate: Option<&str>,
        opposite_predicate: Option<&str>,
        domain_id: Option<&str>,
    ) -> Result<(), CoreError> {
        let surface = surface_form.trim().to_lowercase();
        let canonical = canonical_predicate.trim().replace(' ', "_").to_uppercase();
        if surface.is_empty() || canonical.is_empty() {
            return Err(CoreError::Validation(
                "Predicate rule surface_form and canonical_predicate must be non-empty".into(),
            ));
        }
        let inv = inverse_predicate
            .map(|s| s.trim().replace(' ', "_").to_uppercase())
            .filter(|s| !s.is_empty());
        let opp = opposite_predicate
            .map(|s| s.trim().replace(' ', "_").to_uppercase())
            .filter(|s| !s.is_empty());
        let id = format!("pr:{:016x}", fnv1a_64(&[&surface, &canonical]));
        self.connection.execute(
            "INSERT INTO predicate_rules(id, surface_form, canonical_predicate, inverse_predicate, opposite_predicate, domain_id)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6)
             ON CONFLICT(surface_form, canonical_predicate) DO UPDATE SET
             inverse_predicate = COALESCE(excluded.inverse_predicate, predicate_rules.inverse_predicate),
             opposite_predicate = COALESCE(excluded.opposite_predicate, predicate_rules.opposite_predicate),
             domain_id = COALESCE(excluded.domain_id, predicate_rules.domain_id)",
            params![id, surface, canonical, inv, opp, domain_id],
        )?;
        Ok(())
    }

    pub fn terminology_entry_count(&self) -> Result<u32, CoreError> {
        let count: u32 = self
            .connection
            .query_row(
                "SELECT count(DISTINCT system || ':' || code) FROM terminology_entries",
                [],
                |r| r.get(0),
            )
            .optional()?
            .unwrap_or(0);
        Ok(count)
    }
}
