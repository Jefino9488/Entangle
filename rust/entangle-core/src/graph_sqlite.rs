//! Indexed SQLite neighborhood queries and bounded on-demand co-occurrence synthesis
//! from `concept_mentions`, avoiding full-graph `petgraph::DiGraph` loading during interactive navigation.
use crate::graph::{hydrate_evidence, parse_processing_version};
use crate::models::{
    AssertionDetail, Concept, EvidenceDetail, GraphEdge, GraphEdgeSummary, GraphEvidence,
    GraphEvidencePage, GraphSubgraph, RankedConcept, RelationshipType,
};
use crate::{
    co_occurrence_excerpt, passage_row, passage_row_at, CoreError, PASSAGE_COLUMNS, PASSAGE_JOIN,
};
use rusqlite::{params, params_from_iter, Connection, OptionalExtension};
use std::collections::{BTreeSet, HashMap, HashSet, VecDeque};

const CO_OCCUR_PASSAGE_CAP: usize = 128;
const CO_OCCUR_NEIGHBORS_PER_NODE: usize = 48;
const CO_OCCUR_ASSERTION_CAP: usize = 16;

#[derive(Clone)]
struct StoredEdgeRow {
    relationship_id: String,
    source_concept_id: String,
    target_concept_id: String,
    relationship_type: String,
    symmetric: bool,
    assertion_id: String,
    edition_id: String,
    provenance: String,
    verification_status: String,
    claim_summary: String,
    confidence: f64,
    processing_version: u32,
    evidence_count: u32,
    negated: bool,
    modality: String,
    condition_text: String,
}

#[derive(Clone)]
struct EdgeBucket {
    relationship_id: String,
    source_concept_id: String,
    target_concept_id: String,
    relationship_type: String,
    assertions: Vec<StoredEdgeRow>,
    synthetic_co_occur: Option<CoOccurAggregate>,
}

#[derive(Clone)]
struct CoOccurAggregate {
    source_concept_id: String,
    target_concept_id: String,
    source_label: String,
    target_label: String,
    shared_passages: u32,
    passage_ids: Vec<String>,
}

fn normalize_filter(raw: Option<&str>) -> Option<&str> {
    raw.map(str::trim).filter(|s| !s.is_empty())
}

fn parse_type_filter_sqlite<'a>(
    conn: &Connection,
    raw: impl IntoIterator<Item = &'a str>,
) -> Result<HashSet<&'a str>, CoreError> {
    raw.into_iter()
        .map(str::trim)
        .filter(|item| !item.is_empty())
        .map(|item| {
            if let Err(error) = RelationshipType::parse(item) {
                let exists: bool = conn.query_row(
                    "SELECT EXISTS(SELECT 1 FROM relationships WHERE relationship_type = ?1)",
                    [item],
                    |r| r.get(0),
                )?;
                if !exists {
                    return Err(error);
                }
            }
            Ok(item)
        })
        .collect()
}

fn load_concept(conn: &Connection, concept_id: &str) -> Result<Option<Concept>, CoreError> {
    Ok(conn
        .query_row(
            "SELECT id, label, mention_count FROM concepts WHERE id = ?1",
            [concept_id],
            |r| {
                Ok(Concept {
                    id: r.get(0)?,
                    label: r.get(1)?,
                    mention_count: r.get(2)?,
                })
            },
        )
        .optional()?)
}

fn load_concepts_batch(
    conn: &Connection,
    ids: &[String],
) -> Result<HashMap<String, Concept>, CoreError> {
    let mut map = HashMap::with_capacity(ids.len());
    for chunk in ids.chunks(200) {
        let placeholders = (1..=chunk.len())
            .map(|i| format!("?{i}"))
            .collect::<Vec<_>>()
            .join(",");
        let sql =
            format!("SELECT id, label, mention_count FROM concepts WHERE id IN ({placeholders})");
        let mut stmt = conn.prepare(&sql)?;
        let rows = stmt.query_map(params_from_iter(chunk.iter().map(String::as_str)), |r| {
            Ok(Concept {
                id: r.get(0)?,
                label: r.get(1)?,
                mention_count: r.get(2)?,
            })
        })?;
        for row in rows {
            let c = row?;
            map.insert(c.id.clone(), c);
        }
    }
    Ok(map)
}

fn load_opposing_predicates(
    conn: &Connection,
) -> Result<HashMap<String, HashSet<String>>, CoreError> {
    let mut map: HashMap<String, HashSet<String>> = HashMap::new();
    let mut stmt = conn.prepare_cached(
        "SELECT canonical_predicate, opposite_predicate FROM predicate_rules WHERE opposite_predicate IS NOT NULL",
    )?;
    let rows = stmt.query_map([], |r| Ok((r.get::<_, String>(0)?, r.get::<_, String>(1)?)))?;
    for row in rows {
        let (canon, opp) = row?;
        let c = canon.trim().to_uppercase();
        let o = opp.trim().to_uppercase();
        map.entry(c.clone()).or_default().insert(o.clone());
        map.entry(o).or_default().insert(c);
    }
    Ok(map)
}

fn ordered_pair(a: &str, b: &str) -> (String, String) {
    if a <= b {
        (a.to_string(), b.to_string())
    } else {
        (b.to_string(), a.to_string())
    }
}

fn canonical_from_concept_id(id: &str) -> &str {
    id.strip_prefix("c:").unwrap_or(id)
}

fn co_occurrence_relationship_id(a: &str, b: &str) -> (String, String, String) {
    let ca = canonical_from_concept_id(a);
    let cb = canonical_from_concept_id(b);
    let (src_id, dst_id, src_c, dst_c) = if ca <= cb {
        (a.to_string(), b.to_string(), ca, cb)
    } else {
        (b.to_string(), a.to_string(), cb, ca)
    };
    (format!("r:{src_c}|{dst_c}"), src_id, dst_id)
}

/// Bounded on-demand co-occurrence neighbors for `concept_id` using `concept_mentions`.
/// Caps source passages scanned to `CO_OCCUR_PASSAGE_CAP` to avoid unbounded joins on hub concepts.
fn co_occurring_neighbors_for(
    conn: &Connection,
    concept_id: &str,
    limit: usize,
) -> Result<Vec<(String, u32, Vec<String>)>, CoreError> {
    let cap_passages = CO_OCCUR_PASSAGE_CAP as i64;
    let cap_neighbors = limit.max(CO_OCCUR_NEIGHBORS_PER_NODE) as i64;
    let mut stmt = conn.prepare_cached(
        "WITH src_passages AS MATERIALIZED (
             SELECT DISTINCT passage_id
             FROM concept_mentions
             WHERE concept_id = ?1
             ORDER BY passage_id
             LIMIT ?2
         )
         SELECT m2.concept_id, count(DISTINCT sp.passage_id) AS shared_cnt,
                group_concat(DISTINCT sp.passage_id)
         FROM src_passages sp
         JOIN concept_mentions m2 ON m2.passage_id = sp.passage_id
         WHERE m2.concept_id <> ?1
         GROUP BY m2.concept_id
         ORDER BY shared_cnt DESC, m2.concept_id ASC
         LIMIT ?3",
    )?;
    let rows = stmt.query_map(params![concept_id, cap_passages, cap_neighbors], |r| {
        let cid: String = r.get(0)?;
        let cnt: u32 = r.get(1)?;
        let pids_csv: String = r.get(2)?;
        let pids = pids_csv
            .split(',')
            .filter(|s| !s.is_empty())
            .take(CO_OCCUR_ASSERTION_CAP)
            .map(str::to_owned)
            .collect();
        Ok((cid, cnt, pids))
    })?;
    Ok(rows.collect::<Result<Vec<_>, _>>()?)
}

/// Fetch stored assertions touching `concept_id` as source or target.
fn stored_edges_touching(
    conn: &Connection,
    concept_id: &str,
    allowed_types: &HashSet<&str>,
    prov_filter: Option<&str>,
    exclude_co_occurrence: bool,
) -> Result<Vec<StoredEdgeRow>, CoreError> {
    let mut out = Vec::new();
    let sql = if exclude_co_occurrence {
        "SELECT r.id, r.source_concept_id, r.target_concept_id, r.relationship_type,
                a.id, a.edition_id, a.provenance, a.verification_status, a.claim_summary,
                a.confidence, a.processing_version,
                (SELECT count(*) FROM evidence v WHERE v.assertion_id = a.id) AS ev_cnt,
                a.negated, a.modality, a.condition_text
         FROM relationships r
         JOIN assertions a ON a.relationship_id = r.id
         WHERE r.relationship_type <> 'CO_OCCURS_WITH'
           AND (r.source_concept_id = ?1 OR r.target_concept_id = ?1)
           AND a.review_status <> 'rejected'
           AND (?2 IS NULL OR lower(a.provenance) = lower(?2))
         ORDER BY r.id, a.id"
    } else {
        "SELECT r.id, r.source_concept_id, r.target_concept_id, r.relationship_type,
                a.id, a.edition_id, a.provenance, a.verification_status, a.claim_summary,
                a.confidence, a.processing_version,
                (SELECT count(*) FROM evidence v WHERE v.assertion_id = a.id) AS ev_cnt,
                a.negated, a.modality, a.condition_text
         FROM relationships r
         JOIN assertions a ON a.relationship_id = r.id
         WHERE (r.source_concept_id = ?1 OR r.target_concept_id = ?1)
           AND a.review_status <> 'rejected'
           AND (?2 IS NULL OR lower(a.provenance) = lower(?2))
         ORDER BY r.id, a.id"
    };
    let mut stmt = conn.prepare_cached(sql)?;
    let rows = stmt.query_map(params![concept_id, prov_filter], |r| {
        let rel_type: String = r.get(3)?;
        let conf: f64 = r.get(9)?;
        let raw_ver: String = r.get(10)?;
        Ok(StoredEdgeRow {
            relationship_id: r.get(0)?,
            source_concept_id: r.get(1)?,
            target_concept_id: r.get(2)?,
            symmetric: RelationshipType::parse(&rel_type).is_ok_and(RelationshipType::is_symmetric),
            relationship_type: rel_type,
            assertion_id: r.get(4)?,
            edition_id: r.get(5)?,
            provenance: r.get(6)?,
            verification_status: r.get(7)?,
            claim_summary: r.get(8)?,
            confidence: if conf.is_finite() {
                conf.clamp(0.0, 1.0)
            } else {
                0.0
            },
            processing_version: parse_processing_version(&raw_ver),
            evidence_count: r.get(11)?,
            negated: r.get::<_, i32>(12)? != 0,
            modality: r.get(13)?,
            condition_text: r.get(14)?,
        })
    })?;
    for row in rows {
        let r = row?;
        if !allowed_types.is_empty() && !allowed_types.contains(r.relationship_type.as_str()) {
            continue;
        }
        out.push(r);
    }
    Ok(out)
}

#[allow(clippy::too_many_arguments)]
pub(crate) fn graph_neighborhood_sqlite(
    conn: &Connection,
    include_evidence: bool,
    concept_id: &str,
    depth: u32,
    relationship_types: &[String],
    provenance_filter: Option<&str>,
    exclude_co_occurrence: bool,
    limit: u32,
) -> Result<GraphSubgraph, CoreError> {
    let allowed_types =
        parse_type_filter_sqlite(conn, relationship_types.iter().map(String::as_str))?;
    let prov_filter = normalize_filter(provenance_filter);

    let Some(center_concept) = load_concept(conn, concept_id)? else {
        return Ok(GraphSubgraph {
            center_concept_id: concept_id.to_string(),
            nodes: Vec::new(),
            edges: Vec::new(),
            truncated: false,
        });
    };

    let max_depth = depth.min(4);
    let max_nodes = limit.clamp(1, 200) as usize;
    let allow_co_occur = !exclude_co_occurrence
        && (allowed_types.is_empty() || allowed_types.contains("CO_OCCURS_WITH"))
        && prov_filter.is_none_or(|p| p.eq_ignore_ascii_case("deterministic"));

    let mut visited: HashSet<String> = HashSet::new();
    visited.insert(center_concept.id.clone());
    let mut node_order: Vec<String> = vec![center_concept.id.clone()];
    let mut concept_cache: HashMap<String, Concept> = HashMap::new();
    concept_cache.insert(center_concept.id.clone(), center_concept);

    let mut frontier: VecDeque<String> = VecDeque::new();
    frontier.push_back(concept_id.to_string());
    let mut truncated = false;

    // Track bounded on-demand co-occurrences discovered per pair so we don't rescan unnecessarily.
    let mut co_occur_pairs: HashMap<(String, String), (u32, Vec<String>)> = HashMap::new();

    for _ in 0..max_depth {
        if frontier.is_empty() {
            break;
        }
        // candidate_id -> (best_ev, links)
        let mut candidates: HashMap<String, (u32, u32)> = HashMap::new();
        while let Some(u) = frontier.pop_front() {
            let stored = stored_edges_touching(
                conn,
                &u,
                &allowed_types,
                prov_filter,
                exclude_co_occurrence,
            )?;
            let mut stored_co_neighbors = HashSet::new();
            let mut by_edge: HashMap<String, (String, u32)> = HashMap::new();
            for row in &stored {
                let neighbor = if row.source_concept_id == u {
                    &row.target_concept_id
                } else {
                    &row.source_concept_id
                };
                if row.relationship_type == "CO_OCCURS_WITH" {
                    stored_co_neighbors.insert(neighbor.clone());
                }
                let entry = by_edge
                    .entry(row.relationship_id.clone())
                    .or_insert_with(|| (neighbor.clone(), 0));
                entry.1 = entry.1.saturating_add(row.evidence_count);
            }
            for (_, (neighbor, ev_sum)) in by_edge {
                if visited.contains(&neighbor) {
                    continue;
                }
                let slot = candidates.entry(neighbor).or_insert((0, 0));
                slot.0 = slot.0.max(ev_sum);
                slot.1 = slot.1.saturating_add(1);
            }

            if allow_co_occur {
                for (neighbor, shared_cnt, pids) in co_occurring_neighbors_for(conn, &u, max_nodes)?
                {
                    let pair = ordered_pair(&u, &neighbor);
                    co_occur_pairs.entry(pair).or_insert((shared_cnt, pids));
                    if visited.contains(&neighbor) || stored_co_neighbors.contains(&neighbor) {
                        continue;
                    }
                    let slot = candidates.entry(neighbor).or_insert((0, 0));
                    slot.0 = slot.0.max(shared_cnt);
                    slot.1 = slot.1.saturating_add(1);
                }
            }
        }

        if candidates.is_empty() {
            break;
        }

        let missing_ids: Vec<String> = candidates
            .keys()
            .filter(|id| !concept_cache.contains_key(*id))
            .cloned()
            .collect();
        if !missing_ids.is_empty() {
            concept_cache.extend(load_concepts_batch(conn, &missing_ids)?);
        }

        let mut sorted: Vec<(String, u32, u32, u32)> = candidates
            .into_iter()
            .filter_map(|(cid, (best_ev, links))| {
                let mentions = concept_cache.get(&cid)?.mention_count;
                Some((cid, best_ev, links, mentions))
            })
            .collect();
        sorted.sort_by(|a, b| {
            b.1.cmp(&a.1)
                .then_with(|| b.2.cmp(&a.2))
                .then_with(|| b.3.cmp(&a.3))
                .then_with(|| a.0.cmp(&b.0))
        });

        let mut next_frontier = VecDeque::new();
        for (cid, _, _, _) in sorted {
            if node_order.len() >= max_nodes {
                truncated = true;
                break;
            }
            if visited.insert(cid.clone()) {
                node_order.push(cid.clone());
                next_frontier.push_back(cid);
            }
        }
        frontier = next_frontier;
        if truncated {
            break;
        }
    }

    // Collect all stored edges where BOTH endpoints are in `visited`.
    let mut edge_buckets: HashMap<String, EdgeBucket> = HashMap::new();
    let mut stored_co_pairs: HashSet<(String, String)> = HashSet::new();
    let mut needed_assertion_ids: BTreeSet<String> = BTreeSet::new();

    let mut contradiction_pairs = HashSet::new();
    let mut preds_by_pair: HashMap<(String, String), HashSet<(String, bool)>> = HashMap::new();

    if !node_order.is_empty() {
        let placeholders = (1..=node_order.len())
            .map(|i| format!("?{i}"))
            .collect::<Vec<_>>()
            .join(",");
        let prov_param_idx = node_order.len() + 1;
        let co_clause = if exclude_co_occurrence {
            "AND r.relationship_type <> 'CO_OCCURS_WITH'"
        } else {
            ""
        };
        let sql = format!(
            "SELECT r.id, r.source_concept_id, r.target_concept_id, r.relationship_type,
                    a.id, a.edition_id, a.provenance, a.verification_status, a.claim_summary,
                    a.confidence, a.processing_version,
                    (SELECT count(*) FROM evidence v WHERE v.assertion_id = a.id) AS ev_cnt,
                    a.negated, a.modality, a.condition_text
             FROM relationships r
             JOIN assertions a ON a.relationship_id = r.id
             WHERE r.source_concept_id IN ({placeholders})
               AND r.target_concept_id IN ({placeholders})
               {co_clause}
               AND a.review_status <> 'rejected'
               AND (?{prov_param_idx} IS NULL OR lower(a.provenance) = lower(?{prov_param_idx}))
             ORDER BY r.id, a.id"
        );
        let mut params_vec: Vec<&dyn rusqlite::ToSql> = node_order
            .iter()
            .map(|s| s as &dyn rusqlite::ToSql)
            .collect();
        params_vec.push(&prov_filter);
        let mut stmt = conn.prepare(&sql)?;
        let rows = stmt.query_map(params_from_iter(params_vec), |r| {
            let rel_type: String = r.get(3)?;
            let conf: f64 = r.get(9)?;
            let raw_ver: String = r.get(10)?;
            Ok(StoredEdgeRow {
                relationship_id: r.get(0)?,
                source_concept_id: r.get(1)?,
                target_concept_id: r.get(2)?,
                symmetric: RelationshipType::parse(&rel_type)
                    .is_ok_and(RelationshipType::is_symmetric),
                relationship_type: rel_type,
                assertion_id: r.get(4)?,
                edition_id: r.get(5)?,
                provenance: r.get(6)?,
                verification_status: r.get(7)?,
                claim_summary: r.get(8)?,
                confidence: if conf.is_finite() {
                    conf.clamp(0.0, 1.0)
                } else {
                    0.0
                },
                processing_version: parse_processing_version(&raw_ver),
                evidence_count: r.get(11)?,
                negated: r.get::<_, i32>(12)? != 0,
                modality: r.get(13)?,
                condition_text: r.get(14)?,
            })
        })?;

        for row in rows {
            let row = row?;
            let pair = ordered_pair(&row.source_concept_id, &row.target_concept_id);
            if row.relationship_type == "CONTRADICTS" {
                contradiction_pairs.insert(pair.clone());
            }
            preds_by_pair
                .entry(pair)
                .or_default()
                .insert((row.relationship_type.to_uppercase(), row.negated));

            if !allowed_types.is_empty() && !allowed_types.contains(row.relationship_type.as_str())
            {
                continue;
            }
            if row.relationship_type == "CO_OCCURS_WITH" {
                stored_co_pairs
                    .insert(ordered_pair(&row.source_concept_id, &row.target_concept_id));
            }
            if include_evidence {
                needed_assertion_ids.insert(row.assertion_id.clone());
            }
            edge_buckets
                .entry(row.relationship_id.clone())
                .or_insert_with(|| EdgeBucket {
                    relationship_id: row.relationship_id.clone(),
                    source_concept_id: row.source_concept_id.clone(),
                    target_concept_id: row.target_concept_id.clone(),
                    relationship_type: row.relationship_type.clone(),
                    assertions: Vec::new(),
                    synthetic_co_occur: None,
                })
                .assertions
                .push(row);
        }
    }

    if allow_co_occur {
        for ((a, b), (shared_cnt, pids)) in co_occur_pairs {
            if a == b || !visited.contains(&a) || !visited.contains(&b) {
                continue;
            }
            let pair = ordered_pair(&a, &b);
            if stored_co_pairs.contains(&pair) {
                continue;
            }
            let (rel_id, src_id, dst_id) = co_occurrence_relationship_id(&a, &b);
            if edge_buckets.contains_key(&rel_id) {
                continue;
            }
            let src_label = concept_cache
                .get(&src_id)
                .map(|c| c.label.clone())
                .unwrap_or_else(|| src_id.clone());
            let dst_label = concept_cache
                .get(&dst_id)
                .map(|c| c.label.clone())
                .unwrap_or_else(|| dst_id.clone());
            edge_buckets.insert(
                rel_id.clone(),
                EdgeBucket {
                    relationship_id: rel_id,
                    source_concept_id: src_id.clone(),
                    target_concept_id: dst_id.clone(),
                    relationship_type: "CO_OCCURS_WITH".into(),
                    assertions: Vec::new(),
                    synthetic_co_occur: Some(CoOccurAggregate {
                        source_concept_id: src_id,
                        target_concept_id: dst_id,
                        source_label: src_label,
                        target_label: dst_label,
                        shared_passages: shared_cnt,
                        passage_ids: pids,
                    }),
                },
            );
        }
    }

    let evidence_map = if include_evidence {
        Some(hydrate_evidence(conn, &needed_assertion_ids)?)
    } else {
        None
    };

    let opposing_predicates = load_opposing_predicates(conn)?;
    for (pair, preds) in preds_by_pair {
        for (pred, neg) in &preds {
            if preds.contains(&(pred.clone(), !neg)) {
                contradiction_pairs.insert(pair.clone());
            }
            if let Some(opps) = opposing_predicates.get(pred) {
                if preds
                    .iter()
                    .any(|(other_pred, other_neg)| opps.contains(other_pred) && other_neg == neg)
                {
                    contradiction_pairs.insert(pair.clone());
                }
            }
        }
    }

    // Build GraphEdgeSummary list + node-level stats
    let mut node_stats: HashMap<String, (u32, u32, u32)> = HashMap::new(); // (degree, assertion_count, evidence_count)
    let mut edges: Vec<GraphEdgeSummary> = Vec::with_capacity(edge_buckets.len());

    for bucket in edge_buckets.into_values() {
        let summary = if let Some(co) = bucket.synthetic_co_occur {
            let assertions = if include_evidence {
                synthesize_co_occurrence_assertions(conn, &bucket.relationship_id, &co)?
            } else {
                Vec::new()
            };
            let a_cnt = co.shared_passages;
            let e_cnt = co.shared_passages;
            for cid in [&bucket.source_concept_id, &bucket.target_concept_id] {
                let st = node_stats.entry(cid.clone()).or_insert((0, 0, 0));
                st.0 = st.0.saturating_add(1);
                st.1 = st.1.saturating_add(a_cnt);
                st.2 = st.2.saturating_add(e_cnt);
            }
            GraphEdgeSummary {
                relationship_id: bucket.relationship_id,
                source_concept_id: bucket.source_concept_id,
                target_concept_id: bucket.target_concept_id,
                relationship_type: bucket.relationship_type,
                assertion_count: a_cnt,
                evidence_count: e_cnt,
                has_conflict: contradiction_pairs
                    .contains(&ordered_pair(&co.source_concept_id, &co.target_concept_id)),
                provenances: vec!["deterministic".into()],
                assertions,
            }
        } else {
            let mut provenances = BTreeSet::new();
            let mut saw_positive = false;
            let mut saw_negative = false;
            let mut modalities = BTreeSet::new();
            let mut status_conflict = false;
            let mut evidence_count = 0_u32;
            let mut assertion_details = Vec::new();
            for a in &bucket.assertions {
                provenances.insert(a.provenance.clone());
                modalities.insert((a.modality.as_str(), a.condition_text.as_str()));
                if a.negated {
                    saw_negative = true;
                } else {
                    saw_positive = true;
                }
                let lower_status = a.verification_status.to_lowercase();
                if lower_status.contains("contradict") || lower_status.contains("disput") {
                    status_conflict = true;
                }
                evidence_count = evidence_count.saturating_add(a.evidence_count);
                if let Some(ev_map) = evidence_map.as_ref() {
                    assertion_details.push(AssertionDetail {
                        id: a.assertion_id.clone(),
                        relationship_id: bucket.relationship_id.clone(),
                        source_concept_id: bucket.source_concept_id.clone(),
                        target_concept_id: bucket.target_concept_id.clone(),
                        relationship_type: bucket.relationship_type.clone(),
                        edition_id: a.edition_id.clone(),
                        provenance: a.provenance.clone(),
                        verification_status: a.verification_status.clone(),
                        claim_summary: a.claim_summary.clone(),
                        confidence: a.confidence,
                        processing_version: a.processing_version,
                        evidence: ev_map.get(&a.assertion_id).cloned().unwrap_or_default(),
                    });
                }
            }
            assertion_details.sort_by(|a, b| {
                b.confidence
                    .total_cmp(&a.confidence)
                    .then_with(|| a.provenance.cmp(&b.provenance))
                    .then_with(|| a.edition_id.cmp(&b.edition_id))
                    .then_with(|| a.id.cmp(&b.id))
            });
            let a_cnt = bucket.assertions.len() as u32;
            let pair = ordered_pair(&bucket.source_concept_id, &bucket.target_concept_id);
            let has_conflict = bucket.relationship_type == "CONTRADICTS"
                || contradiction_pairs.contains(&pair)
                || status_conflict
                || (saw_positive && saw_negative)
                || (bucket.assertions.len() > 1 && modalities.len() > 1);

            let targets: Vec<&str> = if bucket.source_concept_id == bucket.target_concept_id {
                vec![bucket.source_concept_id.as_str()]
            } else {
                vec![
                    bucket.source_concept_id.as_str(),
                    bucket.target_concept_id.as_str(),
                ]
            };
            for cid in targets {
                let st = node_stats.entry(cid.to_owned()).or_insert((0, 0, 0));
                st.0 = st.0.saturating_add(1);
                st.1 = st.1.saturating_add(a_cnt);
                st.2 = st.2.saturating_add(evidence_count);
            }

            GraphEdgeSummary {
                relationship_id: bucket.relationship_id,
                source_concept_id: bucket.source_concept_id,
                target_concept_id: bucket.target_concept_id,
                relationship_type: bucket.relationship_type,
                assertion_count: a_cnt,
                evidence_count,
                has_conflict,
                provenances: provenances.into_iter().collect(),
                assertions: assertion_details,
            }
        };
        edges.push(summary);
    }

    edges.sort_by(|a, b| {
        b.evidence_count
            .cmp(&a.evidence_count)
            .then_with(|| b.assertion_count.cmp(&a.assertion_count))
            .then_with(|| a.relationship_id.cmp(&b.relationship_id))
    });

    let mut nodes: Vec<RankedConcept> = node_order
        .into_iter()
        .filter_map(|cid| {
            let concept = concept_cache.remove(&cid)?;
            let (degree, assertion_count, evidence_count) =
                node_stats.get(&cid).copied().unwrap_or((0, 0, 0));
            let score = f64::from(concept.mention_count).ln_1p() * 0.2
                + f64::from(degree).ln_1p() * 0.1
                + f64::from(evidence_count).ln_1p() * 0.1;
            Some(RankedConcept {
                concept,
                score,
                degree,
                assertion_count,
                evidence_count,
            })
        })
        .collect();
    if nodes.len() > 1 {
        let mut rest = nodes.split_off(1);
        rest.sort_by(|a, b| {
            b.score
                .total_cmp(&a.score)
                .then_with(|| b.evidence_count.cmp(&a.evidence_count))
                .then_with(|| a.concept.id.cmp(&b.concept.id))
        });
        nodes.extend(rest);
    }

    Ok(GraphSubgraph {
        center_concept_id: concept_id.to_string(),
        nodes,
        edges,
        truncated,
    })
}

fn synthesize_co_occurrence_assertions(
    conn: &Connection,
    relationship_id: &str,
    co: &CoOccurAggregate,
) -> Result<Vec<AssertionDetail>, CoreError> {
    if co.passage_ids.is_empty() {
        return Ok(Vec::new());
    }
    let placeholders = (1..=co.passage_ids.len())
        .map(|i| format!("?{i}"))
        .collect::<Vec<_>>()
        .join(",");
    let sql = format!(
        "SELECT p.rowid, d.id, d.title, p.edition_id, p.id, coalesce(p.page_number, 0),
                coalesce(p.section, ''), p.text, p.processing_version
         FROM passages p
         JOIN document_editions e ON e.id = p.edition_id
         JOIN documents d ON d.id = e.document_id
         WHERE p.id IN ({placeholders})
         ORDER BY d.id, p.ordinal"
    );
    let mut stmt = conn.prepare(&sql)?;
    let rows = stmt
        .query_map(
            params_from_iter(co.passage_ids.iter().map(String::as_str)),
            |r| {
                Ok((
                    r.get::<_, i64>(0)?,
                    r.get::<_, String>(1)?,
                    r.get::<_, String>(2)?,
                    r.get::<_, String>(3)?,
                    r.get::<_, String>(4)?,
                    r.get::<_, u32>(5)?,
                    r.get::<_, String>(6)?,
                    r.get::<_, String>(7)?,
                    r.get::<_, String>(8)?,
                ))
            },
        )?
        .collect::<Result<Vec<_>, _>>()?;

    let mut mention_stmt = conn.prepare_cached(
        "SELECT start_offset, end_offset FROM concept_mentions WHERE concept_id = ?1 AND passage_id = ?2",
    )?;
    let mut out = Vec::with_capacity(rows.len());
    for (p_rowid, doc_id, doc_title, edition_id, pid, page_number, section_title, text, raw_ver) in
        rows
    {
        let src_mentions: Vec<(u32, u32)> = mention_stmt
            .query_map(params![co.source_concept_id, pid], |r| {
                Ok((r.get(0)?, r.get(1)?))
            })?
            .collect::<Result<_, _>>()?;
        let dst_mentions: Vec<(u32, u32)> = mention_stmt
            .query_map(params![co.target_concept_id, pid], |r| {
                Ok((r.get(0)?, r.get(1)?))
            })?
            .collect::<Result<_, _>>()?;
        let (excerpt_quote, start_offset, end_offset) = {
            let (q, s, e) = co_occurrence_excerpt(&text, &src_mentions, &dst_mentions);
            (q.to_owned(), s, e)
        };
        let assertion_id = format!("{pid}:{relationship_id}");
        let claim_summary = format!(
            "Observed co-occurrence of '{}' and '{}' in the same passage.",
            co.source_label, co.target_label
        );
        out.push(AssertionDetail {
            id: assertion_id.clone(),
            relationship_id: relationship_id.to_string(),
            source_concept_id: co.source_concept_id.clone(),
            target_concept_id: co.target_concept_id.clone(),
            relationship_type: "CO_OCCURS_WITH".into(),
            edition_id: edition_id.clone(),
            provenance: "deterministic".into(),
            verification_status: "observed-co-occurrence".into(),
            claim_summary,
            confidence: 1.0,
            processing_version: parse_processing_version(&raw_ver),
            evidence: vec![EvidenceDetail {
                id: p_rowid,
                assertion_id,
                document_id: doc_id,
                document_title: doc_title,
                edition_id,
                passage_id: pid,
                page_number,
                section_title,
                passage_text: text,
                excerpt_quote,
                start_offset: Some(start_offset),
                end_offset: Some(end_offset),
            }],
        });
    }
    Ok(out)
}

pub(crate) fn relationship_assertions_sqlite(
    conn: &Connection,
    source_concept_id: &str,
    target_concept_id: &str,
    relationship_type: Option<&str>,
) -> Result<Vec<AssertionDetail>, CoreError> {
    let allowed_types = parse_type_filter_sqlite(conn, relationship_type)?;
    let mut stmt = conn.prepare_cached(
        "SELECT r.id, r.source_concept_id, r.target_concept_id, r.relationship_type,
                a.id, a.edition_id, a.provenance, a.verification_status, a.claim_summary,
                a.confidence, a.processing_version,
                a.negated, a.modality, a.condition_text
         FROM relationships r
         JOIN assertions a ON a.relationship_id = r.id
         WHERE ((r.source_concept_id = ?1 AND r.target_concept_id = ?2)
             OR (r.source_concept_id = ?2 AND r.target_concept_id = ?1))
           AND a.review_status <> 'rejected'",
    )?;
    let mut matched = Vec::new();
    let mut seen_ids = HashSet::new();
    let mut has_stored_co_occur = false;
    let rows = stmt.query_map(params![source_concept_id, target_concept_id], |r| {
        let rel_type: String = r.get(3)?;
        let conf: f64 = r.get(9)?;
        let raw_ver: String = r.get(10)?;
        Ok(StoredEdgeRow {
            relationship_id: r.get(0)?,
            source_concept_id: r.get(1)?,
            target_concept_id: r.get(2)?,
            symmetric: RelationshipType::parse(&rel_type).is_ok_and(RelationshipType::is_symmetric),
            relationship_type: rel_type,
            assertion_id: r.get(4)?,
            edition_id: r.get(5)?,
            provenance: r.get(6)?,
            verification_status: r.get(7)?,
            claim_summary: r.get(8)?,
            confidence: if conf.is_finite() {
                conf.clamp(0.0, 1.0)
            } else {
                0.0
            },
            processing_version: parse_processing_version(&raw_ver),
            evidence_count: 0,
            negated: r.get::<_, i32>(11)? != 0,
            modality: r.get(12)?,
            condition_text: r.get(13)?,
        })
    })?;
    for row in rows {
        let row = row?;
        if row.source_concept_id != source_concept_id && !row.symmetric {
            continue;
        }
        if !allowed_types.is_empty() && !allowed_types.contains(row.relationship_type.as_str()) {
            continue;
        }
        if row.relationship_type == "CO_OCCURS_WITH" {
            has_stored_co_occur = true;
        }
        if seen_ids.insert(row.assertion_id.clone()) {
            matched.push(row);
        }
    }

    let needed_ids: BTreeSet<String> = matched.iter().map(|r| r.assertion_id.clone()).collect();
    let evidence_map = hydrate_evidence(conn, &needed_ids)?;
    let mut details: Vec<AssertionDetail> = matched
        .into_iter()
        .map(|row| AssertionDetail {
            id: row.assertion_id.clone(),
            relationship_id: row.relationship_id,
            source_concept_id: row.source_concept_id,
            target_concept_id: row.target_concept_id,
            relationship_type: row.relationship_type,
            edition_id: row.edition_id,
            provenance: row.provenance,
            verification_status: row.verification_status,
            claim_summary: row.claim_summary,
            confidence: row.confidence,
            processing_version: row.processing_version,
            evidence: evidence_map
                .get(&row.assertion_id)
                .cloned()
                .unwrap_or_default(),
        })
        .collect();

    let wants_co_occur = source_concept_id != target_concept_id
        && !has_stored_co_occur
        && (allowed_types.is_empty() || allowed_types.contains("CO_OCCURS_WITH"));
    if wants_co_occur {
        if let (Some(sc), Some(tc)) = (
            load_concept(conn, source_concept_id)?,
            load_concept(conn, target_concept_id)?,
        ) {
            let mut shared_stmt = conn.prepare_cached(
                "SELECT DISTINCT m1.passage_id
                 FROM concept_mentions m1
                 JOIN concept_mentions m2 ON m2.passage_id = m1.passage_id AND m2.concept_id = ?2
                 WHERE m1.concept_id = ?1
                 ORDER BY m1.passage_id
                 LIMIT ?3",
            )?;
            let pids: Vec<String> = shared_stmt
                .query_map(
                    params![
                        source_concept_id,
                        target_concept_id,
                        CO_OCCUR_ASSERTION_CAP as i64
                    ],
                    |r| r.get(0),
                )?
                .collect::<Result<_, _>>()?;
            if !pids.is_empty() {
                let (rel_id, src_id, dst_id) =
                    co_occurrence_relationship_id(source_concept_id, target_concept_id);
                let (src_label, dst_label) = if src_id == sc.id {
                    (sc.label, tc.label)
                } else {
                    (tc.label, sc.label)
                };
                let co = CoOccurAggregate {
                    source_concept_id: src_id,
                    target_concept_id: dst_id,
                    source_label: src_label,
                    target_label: dst_label,
                    shared_passages: pids.len() as u32,
                    passage_ids: pids,
                };
                details.extend(synthesize_co_occurrence_assertions(conn, &rel_id, &co)?);
            }
        }
    }

    details.sort_by(|a, b| {
        b.confidence
            .total_cmp(&a.confidence)
            .then_with(|| a.provenance.cmp(&b.provenance))
            .then_with(|| a.edition_id.cmp(&b.edition_id))
            .then_with(|| a.id.cmp(&b.id))
    });
    Ok(details)
}

pub(crate) fn ranked_neighbors_sqlite(
    conn: &Connection,
    concept_id: &str,
    limit: u32,
) -> Result<Vec<RankedConcept>, CoreError> {
    let max_items = limit.clamp(1, 500) as usize;
    let Some(_) = load_concept(conn, concept_id)? else {
        return Ok(Vec::new());
    };
    let empty_types = HashSet::new();
    let stored = stored_edges_touching(conn, concept_id, &empty_types, None, false)?;
    // neighbor_id -> (assertion_count, evidence_count, max_confidence)
    let mut stats: HashMap<String, (u32, u32, f64)> = HashMap::new();
    let mut stored_co_neighbors = HashSet::new();
    for row in stored {
        let neighbor = if row.source_concept_id == concept_id {
            row.target_concept_id
        } else {
            row.source_concept_id
        };
        if neighbor == concept_id {
            continue;
        }
        if row.relationship_type == "CO_OCCURS_WITH" {
            stored_co_neighbors.insert(neighbor.clone());
        }
        let entry = stats.entry(neighbor).or_insert((0, 0, 0.0));
        entry.0 = entry.0.saturating_add(1);
        entry.1 = entry.1.saturating_add(row.evidence_count);
        entry.2 = entry.2.max(row.confidence);
    }

    for (neighbor, shared_cnt, _) in co_occurring_neighbors_for(conn, concept_id, max_items)? {
        if neighbor == concept_id || stored_co_neighbors.contains(&neighbor) {
            continue;
        }
        let entry = stats.entry(neighbor).or_insert((0, 0, 0.0));
        entry.0 = entry.0.saturating_add(shared_cnt);
        entry.1 = entry.1.saturating_add(shared_cnt);
        entry.2 = entry.2.max(1.0);
    }

    let neighbor_ids: Vec<String> = stats.keys().cloned().collect();
    let concepts = load_concepts_batch(conn, &neighbor_ids)?;

    let mut ranked: Vec<RankedConcept> = stats
        .into_iter()
        .filter_map(|(nid, (assertion_count, evidence_count, max_conf))| {
            let concept = concepts.get(&nid)?.clone();
            let degree = (assertion_count).max(1);
            let score = f64::from(concept.mention_count).ln_1p() * 0.5
                + f64::from(evidence_count).ln_1p() * 1.5
                + f64::from(assertion_count).ln_1p()
                + max_conf;
            Some(RankedConcept {
                concept,
                score,
                degree,
                assertion_count,
                evidence_count,
            })
        })
        .collect();
    ranked.sort_by(|a, b| {
        b.score
            .total_cmp(&a.score)
            .then_with(|| b.evidence_count.cmp(&a.evidence_count))
            .then_with(|| b.assertion_count.cmp(&a.assertion_count))
            .then_with(|| a.concept.id.cmp(&b.concept.id))
    });
    ranked.truncate(max_items);
    Ok(ranked)
}

pub(crate) fn graph_edges_sqlite(
    conn: &Connection,
    concept_id: &str,
) -> Result<Vec<GraphEdge>, CoreError> {
    let sql = format!(
        "SELECT r.id, r.source_concept_id, r.target_concept_id, r.relationship_type,
                a.verification_status, {PASSAGE_COLUMNS}
         FROM {PASSAGE_JOIN}
         JOIN evidence v ON p.id = v.passage_id
         JOIN assertions a ON v.assertion_id = a.id
         JOIN relationships r ON a.relationship_id = r.id
         WHERE r.source_concept_id = ?1 OR r.target_concept_id = ?1
         ORDER BY d.title, p.ordinal
         LIMIT 80"
    );
    let mut statement = conn.prepare_cached(&sql)?;
    let raw_rows = statement
        .query_map([concept_id], |r| {
            Ok((
                r.get::<_, String>(0)?,
                r.get::<_, String>(1)?,
                r.get::<_, String>(2)?,
                r.get::<_, String>(3)?,
                r.get::<_, String>(4)?,
                passage_row_at(r, 5)?,
            ))
        })?
        .collect::<Result<Vec<_>, _>>()?;

    let mut needed_ids = BTreeSet::new();
    let mut stored_co_pairs = HashSet::new();
    for (_, s, t, rtype, _, _) in &raw_rows {
        needed_ids.insert(s.clone());
        needed_ids.insert(t.clone());
        if rtype == "CO_OCCURS_WITH" {
            stored_co_pairs.insert(ordered_pair(s, t));
        }
    }

    let mut edges = Vec::with_capacity(80);
    if !raw_rows.is_empty() {
        let concepts = load_concepts_batch(conn, &needed_ids.iter().cloned().collect::<Vec<_>>())?;
        for (id, source_id, target_id, relationship_type, verification_status, evidence) in raw_rows
        {
            if let (Some(source), Some(target)) = (
                concepts.get(&source_id).cloned(),
                concepts.get(&target_id).cloned(),
            ) {
                edges.push(GraphEdge {
                    id,
                    source,
                    target,
                    relationship_type,
                    evidence,
                    verification_status,
                });
            }
        }
    }

    if edges.len() < 80 {
        if let Some(center) = load_concept(conn, concept_id)? {
            let remaining = 80 - edges.len();
            let co_sql = format!(
                "WITH src_passages AS MATERIALIZED (
                     SELECT DISTINCT passage_id FROM concept_mentions
                     WHERE concept_id = ?1
                     ORDER BY passage_id
                     LIMIT ?2
                 )
                 SELECT {PASSAGE_COLUMNS}, c2.id, c2.label, c2.mention_count
                 FROM src_passages sp
                 JOIN concept_mentions m2 ON m2.passage_id = sp.passage_id
                 JOIN concepts c2 ON c2.id = m2.concept_id
                 JOIN passages p ON p.id = sp.passage_id
                 JOIN document_editions e ON e.id = p.edition_id
                 JOIN documents d ON d.id = e.document_id
                 WHERE m2.concept_id <> ?1
                 GROUP BY sp.passage_id, c2.id
                 ORDER BY d.title, p.ordinal, c2.id
                 LIMIT ?3"
            );
            let mut co_stmt = conn.prepare_cached(&co_sql)?;
            let co_rows = co_stmt.query_map(
                params![
                    concept_id,
                    CO_OCCUR_PASSAGE_CAP as i64,
                    remaining as i64 * 2
                ],
                |r| {
                    Ok((
                        passage_row(r)?,
                        Concept {
                            id: r.get(12)?,
                            label: r.get(13)?,
                            mention_count: r.get(14)?,
                        },
                    ))
                },
            )?;
            for row in co_rows {
                if edges.len() >= 80 {
                    break;
                }
                let (passage, other) = row?;
                let pair = ordered_pair(&center.id, &other.id);
                if stored_co_pairs.contains(&pair) {
                    continue;
                }
                let (rel_id, src_id, _) = co_occurrence_relationship_id(&center.id, &other.id);
                let (source, target) = if src_id == center.id {
                    (center.clone(), other)
                } else {
                    (other, center.clone())
                };
                edges.push(GraphEdge {
                    id: rel_id,
                    source,
                    target,
                    relationship_type: "CO_OCCURS_WITH".into(),
                    evidence: passage,
                    verification_status: "observed-co-occurrence".into(),
                });
            }
        }
    }

    Ok(edges)
}

pub(crate) fn graph_evidence_sqlite(
    conn: &Connection,
    relationship_id: &str,
    provenance: Option<&str>,
    cursor: Option<i64>,
    limit: u32,
) -> Result<GraphEvidencePage, CoreError> {
    let cap = limit.clamp(1, 50) as usize;
    let mut stmt = conn.prepare(&format!(
        "SELECT {PASSAGE_COLUMNS}, v.rowid, v.excerpt_quote, a.claim_summary, a.provenance, a.verification_status, a.id
         FROM {PASSAGE_JOIN}
         JOIN evidence v ON v.passage_id=p.id
         JOIN assertions a ON a.id=v.assertion_id
         WHERE a.relationship_id=?1 AND v.rowid>?2 AND a.review_status <> 'rejected'
               AND (?3 IS NULL OR a.provenance=?3 COLLATE NOCASE)
         ORDER BY v.rowid LIMIT ?4"
    ))?;
    let mut items = stmt
        .query_map(
            params![relationship_id, cursor.unwrap_or(0), provenance, cap + 1],
            |r| {
                Ok(GraphEvidence {
                    passage: passage_row(r)?,
                    id: r.get(12)?,
                    quote: r.get(13)?,
                    claim: r.get(14)?,
                    provenance: r.get(15)?,
                    verification_status: r.get(16)?,
                    assertion_id: r.get(17)?,
                })
            },
        )?
        .collect::<Result<Vec<_>, _>>()?;

    if items.is_empty() && provenance.is_none_or(|p| p.eq_ignore_ascii_case("deterministic")) {
        // Check if relationship_id is an on-demand co-occurrence edge (`r:<canon_a>|<canon_b>`).
        if let Some(rest) = relationship_id.strip_prefix("r:") {
            let parts: Vec<&str> = rest.split('|').collect();
            if parts.len() == 2 {
                let c1_id = if parts[0].starts_with("c:") {
                    parts[0].to_owned()
                } else {
                    format!("c:{}", parts[0])
                };
                let c2_id = if parts[1].starts_with("c:") {
                    parts[1].to_owned()
                } else {
                    format!("c:{}", parts[1])
                };
                let c1 = match load_concept(conn, &c1_id)? {
                    Some(c) => Some(c),
                    None if c1_id != parts[0] => load_concept(conn, parts[0])?,
                    None => None,
                };
                let c2 = match load_concept(conn, &c2_id)? {
                    Some(c) => Some(c),
                    None if c2_id != parts[1] => load_concept(conn, parts[1])?,
                    None => None,
                };
                if let (Some(c1), Some(c2)) = (c1, c2) {
                    let sql = format!(
                        "SELECT {PASSAGE_COLUMNS}, p.rowid
                         FROM concept_mentions m1
                         JOIN concept_mentions m2 ON m2.passage_id = m1.passage_id AND m2.concept_id = ?2
                         JOIN passages p ON p.id = m1.passage_id
                         JOIN document_editions e ON e.id = p.edition_id
                         JOIN documents d ON d.id = e.document_id
                         WHERE m1.concept_id = ?1 AND p.rowid > ?3
                         GROUP BY p.id
                         ORDER BY p.rowid
                         LIMIT ?4"
                    );
                    let mut q = conn.prepare(&sql)?;
                    let rows = q
                        .query_map(params![c1.id, c2.id, cursor.unwrap_or(0), cap + 1], |r| {
                            Ok((passage_row(r)?, r.get::<_, i64>(12)?))
                        })?
                        .collect::<Result<Vec<_>, _>>()?;
                    let mut mention_stmt = conn.prepare_cached(
                        "SELECT start_offset, end_offset FROM concept_mentions WHERE concept_id = ?1 AND passage_id = ?2",
                    )?;
                    let claim = format!(
                        "Observed co-occurrence of '{}' and '{}' in the same passage.",
                        c1.label, c2.label
                    );
                    for (passage, p_rowid) in rows {
                        let m1: Vec<(u32, u32)> = mention_stmt
                            .query_map(params![c1.id, passage.id], |r| Ok((r.get(0)?, r.get(1)?)))?
                            .collect::<Result<_, _>>()?;
                        let m2: Vec<(u32, u32)> = mention_stmt
                            .query_map(params![c2.id, passage.id], |r| Ok((r.get(0)?, r.get(1)?)))?
                            .collect::<Result<_, _>>()?;
                        let (quote, _, _) = co_occurrence_excerpt(&passage.text, &m1, &m2);
                        items.push(GraphEvidence {
                            id: p_rowid,
                            assertion_id: format!("{}:{relationship_id}", passage.id),
                            quote: quote.to_owned(),
                            claim: claim.clone(),
                            provenance: "deterministic".into(),
                            verification_status: "observed-co-occurrence".into(),
                            passage,
                        });
                    }
                }
            }
        }
    }

    let has_more = items.len() > cap;
    items.truncate(cap);
    let next_cursor = items.last().filter(|_| has_more).map(|item| item.id);
    Ok(GraphEvidencePage { items, next_cursor })
}
