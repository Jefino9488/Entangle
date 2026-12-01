use crate::models::{
    AssertionDetail, Concept, ConnectedComponent, EvidenceDetail, GraphEdgeSummary, GraphPath,
    GraphSubgraph, RankedConcept, RelationshipType,
};
use crate::CoreError;
use petgraph::algo::astar;
use petgraph::graph::{DiGraph, EdgeIndex, NodeIndex};
use petgraph::unionfind::UnionFind;
use petgraph::visit::{EdgeFiltered, EdgeRef};
use petgraph::Direction;
use rusqlite::{params_from_iter, Connection};
use std::collections::{BTreeSet, HashMap, HashSet, VecDeque};

#[derive(Clone, Debug)]
struct ConceptNode {
    concept: Concept,
}

#[derive(Clone, Debug)]
struct AssertionMeta {
    id: String,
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

#[derive(Clone, Debug)]
struct EdgeMeta {
    relationship_id: String,
    source_concept_id: String,
    target_concept_id: String,
    relationship_type: String,
    symmetric: bool,
    assertions: Vec<AssertionMeta>,
    total_evidence_count: u32,
    traversal_cost: f64,
}

pub(crate) struct GraphProjection {
    graph: DiGraph<ConceptNode, EdgeMeta>,
    traversal_graph: DiGraph<(), EdgeIndex>,
    node_index: HashMap<String, NodeIndex>,
    pagerank: Vec<f64>,
    opposing_predicates: HashMap<String, HashSet<String>>,
}

impl GraphProjection {
    pub(crate) fn load(connection: &Connection) -> Result<Self, CoreError> {
        let mut graph = DiGraph::<ConceptNode, EdgeMeta>::new();
        let mut node_index = HashMap::new();

        {
            let mut stmt = connection.prepare(
                "SELECT c.id, c.label, count(m.id) \
                 FROM concepts c \
                 LEFT JOIN concept_mentions m ON m.concept_id = c.id \
                 GROUP BY c.id \
                 ORDER BY c.id",
            )?;
            let rows = stmt.query_map([], |r| {
                Ok(Concept {
                    id: r.get(0)?,
                    label: r.get(1)?,
                    mention_count: r.get(2)?,
                })
            })?;
            for row in rows {
                let concept = row?;
                let id = concept.id.clone();
                let idx = graph.add_node(ConceptNode { concept });
                node_index.insert(id, idx);
            }
        }

        let mut rel_meta: Vec<(String, String, String, String)> = Vec::new();
        {
            let mut stmt = connection.prepare(
                "SELECT id, source_concept_id, target_concept_id, relationship_type \
                 FROM relationships \
                 ORDER BY id",
            )?;
            let rows = stmt.query_map([], |r| {
                Ok((
                    r.get::<_, String>(0)?,
                    r.get::<_, String>(1)?,
                    r.get::<_, String>(2)?,
                    r.get::<_, String>(3)?,
                ))
            })?;
            for row in rows {
                let (id, source_id, target_id, raw_type) = row?;
                rel_meta.push((id, source_id, target_id, raw_type));
            }
        }

        let mut assertions_by_rel: HashMap<String, Vec<AssertionMeta>> = HashMap::new();
        {
            let mut stmt = connection.prepare(
                "SELECT a.id, a.relationship_id, a.edition_id, a.provenance, \
                        a.verification_status, a.claim_summary, a.confidence, \
                        a.processing_version, count(v.rowid), \
                        a.negated, a.modality, a.condition_text \
                 FROM assertions a \
                 LEFT JOIN evidence v ON v.assertion_id = a.id \
                 WHERE a.review_status <> 'rejected' \
                 GROUP BY a.id \
                 ORDER BY a.id",
            )?;
            let rows = stmt.query_map([], |r| {
                Ok((
                    r.get::<_, String>(0)?,
                    r.get::<_, String>(1)?,
                    r.get::<_, String>(2)?,
                    r.get::<_, String>(3)?,
                    r.get::<_, String>(4)?,
                    r.get::<_, String>(5)?,
                    r.get::<_, f64>(6)?,
                    r.get::<_, String>(7)?,
                    r.get::<_, u32>(8)?,
                    r.get::<_, i32>(9)? != 0,
                    r.get::<_, String>(10)?,
                    r.get::<_, String>(11)?,
                ))
            })?;
            for row in rows {
                let (
                    id,
                    relationship_id,
                    edition_id,
                    provenance,
                    verification_status,
                    claim_summary,
                    confidence,
                    raw_version,
                    evidence_count,
                    negated,
                    modality,
                    condition_text,
                ) = row?;
                assertions_by_rel
                    .entry(relationship_id)
                    .or_default()
                    .push(AssertionMeta {
                        id,
                        edition_id,
                        provenance,
                        verification_status,
                        claim_summary,
                        confidence: if confidence.is_finite() {
                            confidence.clamp(0.0, 1.0)
                        } else {
                            0.0
                        },
                        processing_version: parse_processing_version(&raw_version),
                        evidence_count,
                        negated,
                        modality,
                        condition_text,
                    });
            }
        }

        let mut opposing_predicates: HashMap<String, HashSet<String>> = HashMap::new();
        {
            let mut stmt = connection.prepare(
                "SELECT canonical_predicate, opposite_predicate FROM predicate_rules WHERE opposite_predicate IS NOT NULL",
            )?;
            let rows =
                stmt.query_map([], |r| Ok((r.get::<_, String>(0)?, r.get::<_, String>(1)?)))?;
            for row in rows {
                let (canon, opp) = row?;
                let c = canon.trim().to_uppercase();
                let o = opp.trim().to_uppercase();
                opposing_predicates
                    .entry(c.clone())
                    .or_default()
                    .insert(o.clone());
                opposing_predicates.entry(o).or_default().insert(c);
            }
        }

        let mut traversal_graph =
            DiGraph::<(), EdgeIndex>::with_capacity(graph.node_count(), rel_meta.len() * 2);
        for _ in 0..graph.node_count() {
            traversal_graph.add_node(());
        }

        for (relationship_id, source_concept_id, target_concept_id, relationship_type) in rel_meta {
            let (Some(&src_idx), Some(&tgt_idx)) = (
                node_index.get(&source_concept_id),
                node_index.get(&target_concept_id),
            ) else {
                continue;
            };
            let assertions = assertions_by_rel
                .remove(&relationship_id)
                .unwrap_or_default();
            if assertions.is_empty() {
                continue;
            }
            let total_evidence_count: u32 = assertions.iter().map(|a| a.evidence_count).sum();
            let max_conf = assertions
                .iter()
                .map(|a| a.confidence)
                .fold(0.0_f64, f64::max);
            let traversal_cost =
                1.0 / (0.1 + max_conf + 0.25 * f64::from(total_evidence_count).ln_1p());

            let symmetric = RelationshipType::parse(&relationship_type)
                .is_ok_and(RelationshipType::is_symmetric);
            let edge_idx = graph.add_edge(
                src_idx,
                tgt_idx,
                EdgeMeta {
                    relationship_id,
                    source_concept_id,
                    target_concept_id,
                    relationship_type,
                    symmetric,
                    assertions,
                    total_evidence_count,
                    traversal_cost,
                },
            );
            traversal_graph.add_edge(src_idx, tgt_idx, edge_idx);
            if symmetric && src_idx != tgt_idx {
                traversal_graph.add_edge(tgt_idx, src_idx, edge_idx);
            }
        }

        let pagerank = sparse_page_rank(&traversal_graph);

        Ok(Self {
            graph,
            traversal_graph,
            node_index,
            pagerank,
            opposing_predicates,
        })
    }

    pub(crate) fn graph_neighborhood(
        &self,
        evidence_connection: Option<&Connection>,
        concept_id: &str,
        depth: u32,
        relationship_types: &[String],
        provenance_filter: Option<&str>,
        limit: u32,
    ) -> Result<GraphSubgraph, CoreError> {
        self.graph_neighborhood_filtered(
            evidence_connection,
            concept_id,
            depth,
            relationship_types,
            provenance_filter,
            false,
            limit,
        )
    }

    #[allow(clippy::too_many_arguments)]
    pub(crate) fn graph_neighborhood_filtered(
        &self,
        evidence_connection: Option<&Connection>,
        concept_id: &str,
        depth: u32,
        relationship_types: &[String],
        provenance_filter: Option<&str>,
        exclude_co_occurrence: bool,
        limit: u32,
    ) -> Result<GraphSubgraph, CoreError> {
        let allowed_types =
            self.parse_type_filter(relationship_types.iter().map(String::as_str))?;
        let prov_filter = normalize_filter(provenance_filter);

        let Some(&center_idx) = self.node_index.get(concept_id) else {
            return Ok(GraphSubgraph {
                center_concept_id: concept_id.to_string(),
                nodes: Vec::new(),
                edges: Vec::new(),
                truncated: false,
            });
        };

        let max_depth = depth.min(4);
        let max_nodes = limit.clamp(1, 200) as usize;

        let mut visited: HashSet<NodeIndex> = HashSet::new();
        visited.insert(center_idx);
        let mut node_order: Vec<NodeIndex> = vec![center_idx];
        let mut frontier: VecDeque<NodeIndex> = VecDeque::new();
        frontier.push_back(center_idx);
        let mut truncated = false;

        for _ in 0..max_depth {
            if frontier.is_empty() {
                break;
            }
            let mut candidates: HashMap<NodeIndex, (u32, u32)> = HashMap::new();
            while let Some(u) = frontier.pop_front() {
                for dir in [Direction::Outgoing, Direction::Incoming] {
                    for edge in self.graph.edges_directed(u, dir) {
                        let meta = edge.weight();
                        if exclude_co_occurrence
                            && meta.relationship_type == RelationshipType::CoOccursWith.as_str()
                        {
                            continue;
                        }
                        if !edge_matches_filters(meta, &allowed_types, prov_filter) {
                            continue;
                        }
                        let neighbor = match dir {
                            Direction::Outgoing => edge.target(),
                            Direction::Incoming => edge.source(),
                        };
                        if visited.contains(&neighbor) {
                            continue;
                        }
                        let ev_count: u32 = meta
                            .assertions
                            .iter()
                            .filter(|a| provenance_matches(a, prov_filter))
                            .map(|a| a.evidence_count)
                            .sum();
                        let entry = candidates.entry(neighbor).or_insert((0, 0));
                        entry.0 = entry.0.max(ev_count);
                        entry.1 = entry.1.saturating_add(1);
                    }
                }
            }
            if candidates.is_empty() {
                break;
            }
            let mut sorted_candidates: Vec<(NodeIndex, u32, u32)> = candidates
                .into_iter()
                .map(|(idx, (best_ev, links))| (idx, best_ev, links))
                .collect();
            sorted_candidates.sort_by(|a, b| {
                b.1.cmp(&a.1)
                    .then_with(|| b.2.cmp(&a.2))
                    .then_with(|| {
                        self.graph[b.0]
                            .concept
                            .mention_count
                            .cmp(&self.graph[a.0].concept.mention_count)
                    })
                    .then_with(|| self.node_rank(b.0).total_cmp(&self.node_rank(a.0)))
                    .then_with(|| self.graph[a.0].concept.id.cmp(&self.graph[b.0].concept.id))
            });

            let mut next_frontier = VecDeque::new();
            for (idx, _, _) in sorted_candidates {
                if node_order.len() >= max_nodes {
                    truncated = true;
                    break;
                }
                if visited.insert(idx) {
                    node_order.push(idx);
                    next_frontier.push_back(idx);
                }
            }
            frontier = next_frontier;
            if truncated {
                break;
            }
        }

        let mut selected_edges: Vec<(EdgeIndex, Vec<&AssertionMeta>)> = Vec::new();
        let mut needed_assertion_ids: BTreeSet<String> = BTreeSet::new();

        for edge in self.graph.edge_references() {
            if !visited.contains(&edge.source()) || !visited.contains(&edge.target()) {
                continue;
            }
            let meta = edge.weight();
            if exclude_co_occurrence
                && meta.relationship_type == RelationshipType::CoOccursWith.as_str()
            {
                continue;
            }
            if !allowed_types.is_empty() && !allowed_types.contains(meta.relationship_type.as_str())
            {
                continue;
            }
            let filtered_assertions: Vec<&AssertionMeta> = meta
                .assertions
                .iter()
                .filter(|a| provenance_matches(a, prov_filter))
                .collect();
            if filtered_assertions.is_empty() {
                continue;
            }
            if evidence_connection.is_some() {
                needed_assertion_ids.extend(filtered_assertions.iter().map(|a| a.id.clone()));
            }
            selected_edges.push((edge.id(), filtered_assertions));
        }

        let evidence_map = evidence_connection
            .map(|connection| hydrate_evidence(connection, &needed_assertion_ids))
            .transpose()?;
        let contradiction_pairs = self.filtered_contradiction_pairs(prov_filter);

        let mut edges: Vec<GraphEdgeSummary> = selected_edges
            .into_iter()
            .map(|(edge_idx, assertions)| {
                build_edge_summary(
                    &self.graph[edge_idx],
                    &assertions,
                    evidence_map.as_ref(),
                    &contradiction_pairs,
                )
            })
            .collect();
        edges.sort_by(|a, b| {
            b.evidence_count
                .cmp(&a.evidence_count)
                .then_with(|| b.assertion_count.cmp(&a.assertion_count))
                .then_with(|| a.relationship_id.cmp(&b.relationship_id))
        });

        let mut nodes: Vec<RankedConcept> = node_order
            .into_iter()
            .map(|idx| {
                self.build_filtered_ranked_concept(
                    idx,
                    &allowed_types,
                    prov_filter,
                    exclude_co_occurrence,
                )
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

    pub(crate) fn shortest_path(
        &self,
        evidence_connection: Option<&Connection>,
        source_concept_id: &str,
        target_concept_id: &str,
        relationship_types: &[String],
    ) -> Result<GraphPath, CoreError> {
        self.shortest_path_filtered(
            evidence_connection,
            source_concept_id,
            target_concept_id,
            relationship_types,
            false,
        )
    }

    pub(crate) fn shortest_path_filtered(
        &self,
        evidence_connection: Option<&Connection>,
        source_concept_id: &str,
        target_concept_id: &str,
        relationship_types: &[String],
        exclude_co_occurrence: bool,
    ) -> Result<GraphPath, CoreError> {
        let allowed_types =
            self.parse_type_filter(relationship_types.iter().map(String::as_str))?;
        let (Some(&start), Some(&goal)) = (
            self.node_index.get(source_concept_id),
            self.node_index.get(target_concept_id),
        ) else {
            return Ok(GraphPath {
                found: false,
                concepts: Vec::new(),
                edges: Vec::new(),
                total_weight: 0.0,
            });
        };

        if start == goal {
            return Ok(GraphPath {
                found: true,
                concepts: vec![self.graph[start].concept.clone()],
                edges: Vec::new(),
                total_weight: 0.0,
            });
        }

        let filtered = EdgeFiltered::from_fn(&self.traversal_graph, |edge| {
            let meta = &self.graph[*edge.weight()];
            (!exclude_co_occurrence
                || meta.relationship_type != RelationshipType::CoOccursWith.as_str())
                && (allowed_types.is_empty()
                    || allowed_types.contains(meta.relationship_type.as_str()))
        });

        let Some((total_weight, node_path)) = astar(
            &filtered,
            start,
            |node| node == goal,
            |edge| {
                let meta = &self.graph[*edge.weight()];
                // Slightly penalize bare CO_OCCURS_WITH hubs when semantic assertions exist.
                if meta.relationship_type == RelationshipType::CoOccursWith.as_str() {
                    meta.traversal_cost * 2.5
                } else {
                    meta.traversal_cost
                }
            },
            |_| 0.0,
        ) else {
            return Ok(GraphPath {
                found: false,
                concepts: Vec::new(),
                edges: Vec::new(),
                total_weight: 0.0,
            });
        };

        let concepts: Vec<Concept> = node_path
            .iter()
            .map(|&idx| self.graph[idx].concept.clone())
            .collect();

        let mut chosen_edge_indices = Vec::with_capacity(node_path.len().saturating_sub(1));
        let mut needed_assertion_ids = BTreeSet::new();

        for pair in node_path.windows(2) {
            let u = pair[0];
            let v = pair[1];
            let best_edge = self
                .graph
                .edges_connecting(u, v)
                .chain(
                    self.graph
                        .edges_connecting(v, u)
                        .filter(|e| e.weight().symmetric),
                )
                .filter(|e| {
                    (!exclude_co_occurrence
                        || e.weight().relationship_type != RelationshipType::CoOccursWith.as_str())
                        && (allowed_types.is_empty()
                            || allowed_types.contains(e.weight().relationship_type.as_str()))
                })
                .min_by(|a, b| {
                    let cost_a = if a.weight().relationship_type
                        == RelationshipType::CoOccursWith.as_str()
                    {
                        a.weight().traversal_cost * 2.5
                    } else {
                        a.weight().traversal_cost
                    };
                    let cost_b = if b.weight().relationship_type
                        == RelationshipType::CoOccursWith.as_str()
                    {
                        b.weight().traversal_cost * 2.5
                    } else {
                        b.weight().traversal_cost
                    };
                    cost_a
                        .total_cmp(&cost_b)
                        .then_with(|| a.weight().relationship_id.cmp(&b.weight().relationship_id))
                });
            if let Some(edge) = best_edge {
                if evidence_connection.is_some() {
                    needed_assertion_ids
                        .extend(edge.weight().assertions.iter().map(|a| a.id.clone()));
                }
                chosen_edge_indices.push(edge.id());
            }
        }

        let evidence_map = evidence_connection
            .map(|connection| hydrate_evidence(connection, &needed_assertion_ids))
            .transpose()?;
        let contradiction_pairs = self.filtered_contradiction_pairs(None);
        let edges: Vec<GraphEdgeSummary> = chosen_edge_indices
            .into_iter()
            .map(|edge_idx| {
                let meta = &self.graph[edge_idx];
                let refs: Vec<&AssertionMeta> = meta.assertions.iter().collect();
                build_edge_summary(meta, &refs, evidence_map.as_ref(), &contradiction_pairs)
            })
            .collect();

        Ok(GraphPath {
            found: true,
            concepts,
            edges,
            total_weight,
        })
    }

    pub(crate) fn connected_components(&self, limit: u32) -> Vec<ConnectedComponent> {
        let node_count = self.graph.node_count();
        if node_count == 0 {
            return Vec::new();
        }
        let mut uf = UnionFind::new(node_count);
        for edge in self.graph.edge_references() {
            uf.union(edge.source().index(), edge.target().index());
        }

        let mut groups: HashMap<usize, Vec<NodeIndex>> = HashMap::new();
        for idx in self.graph.node_indices() {
            let root = uf.find(idx.index());
            groups.entry(root).or_default().push(idx);
        }

        let mut components: Vec<(u32, Vec<Concept>)> = groups
            .into_values()
            .map(|mut members| {
                let size = members.len() as u32;
                members.sort_by(|&a, &b| {
                    self.node_rank(b)
                        .total_cmp(&self.node_rank(a))
                        .then_with(|| self.node_degree(b).cmp(&self.node_degree(a)))
                        .then_with(|| {
                            self.graph[b]
                                .concept
                                .mention_count
                                .cmp(&self.graph[a].concept.mention_count)
                        })
                        .then_with(|| self.graph[a].concept.id.cmp(&self.graph[b].concept.id))
                });
                let top_concepts = members
                    .into_iter()
                    .take(5)
                    .map(|idx| self.graph[idx].concept.clone())
                    .collect();
                (size, top_concepts)
            })
            .collect();

        components.sort_by(|a, b| b.0.cmp(&a.0).then_with(|| a.1[0].id.cmp(&b.1[0].id)));

        components
            .into_iter()
            .take(limit.clamp(1, 500) as usize)
            .enumerate()
            .map(|(i, (size, top_concepts))| ConnectedComponent {
                component_id: i as u32,
                size,
                top_concepts,
            })
            .collect()
    }

    pub(crate) fn ranked_connections(
        &self,
        concept_id: Option<&str>,
        limit: u32,
    ) -> Vec<RankedConcept> {
        let max_items = limit.clamp(1, 500) as usize;
        match concept_id.map(str::trim).filter(|s| !s.is_empty()) {
            None => {
                let empty_filter = HashSet::new();
                let mut ranked: Vec<RankedConcept> = self
                    .graph
                    .node_indices()
                    .map(|idx| self.build_filtered_ranked_concept(idx, &empty_filter, None, false))
                    .collect();
                ranked.sort_by(|a, b| {
                    b.score
                        .total_cmp(&a.score)
                        .then_with(|| b.evidence_count.cmp(&a.evidence_count))
                        .then_with(|| b.concept.mention_count.cmp(&a.concept.mention_count))
                        .then_with(|| a.concept.id.cmp(&b.concept.id))
                });
                ranked.truncate(max_items);
                ranked
            }
            Some(cid) => {
                let Some(&center_idx) = self.node_index.get(cid) else {
                    return Vec::new();
                };
                // (assertion_count, evidence_count, max_confidence)
                let mut neighbor_stats: HashMap<NodeIndex, (u32, u32, f64)> = HashMap::new();
                for dir in [Direction::Outgoing, Direction::Incoming] {
                    for edge in self.graph.edges_directed(center_idx, dir) {
                        let neighbor = match dir {
                            Direction::Outgoing => edge.target(),
                            Direction::Incoming => edge.source(),
                        };
                        if neighbor == center_idx {
                            continue;
                        }
                        let meta = edge.weight();
                        let max_conf = meta
                            .assertions
                            .iter()
                            .map(|a| a.confidence)
                            .fold(0.0_f64, f64::max);
                        let entry = neighbor_stats.entry(neighbor).or_insert((0, 0, 0.0));
                        entry.0 = entry.0.saturating_add(meta.assertions.len() as u32);
                        entry.1 = entry.1.saturating_add(meta.total_evidence_count);
                        entry.2 = entry.2.max(max_conf);
                    }
                }
                let mut ranked: Vec<RankedConcept> = neighbor_stats
                    .into_iter()
                    .map(|(idx, (assertion_count, evidence_count, max_conf))| {
                        let degree = self.node_degree(idx);
                        let score = self.node_rank(idx) * 50.0
                            + f64::from(evidence_count).ln_1p() * 1.5
                            + f64::from(assertion_count).ln_1p()
                            + max_conf;
                        RankedConcept {
                            concept: self.graph[idx].concept.clone(),
                            score,
                            degree,
                            assertion_count,
                            evidence_count,
                        }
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
                ranked
            }
        }
    }

    pub(crate) fn relationship_assertions(
        &self,
        connection: &Connection,
        source_concept_id: &str,
        target_concept_id: &str,
        relationship_type: Option<&str>,
    ) -> Result<Vec<AssertionDetail>, CoreError> {
        let allowed_types = self.parse_type_filter(relationship_type)?;
        let (Some(&src_idx), Some(&tgt_idx)) = (
            self.node_index.get(source_concept_id),
            self.node_index.get(target_concept_id),
        ) else {
            return Ok(Vec::new());
        };

        let mut seen_ids = HashSet::new();
        let mut matched = Vec::new();

        for edge in self.graph.edges_connecting(src_idx, tgt_idx) {
            let meta = edge.weight();
            if !allowed_types.is_empty() && !allowed_types.contains(meta.relationship_type.as_str())
            {
                continue;
            }
            for a in &meta.assertions {
                if seen_ids.insert(a.id.as_str()) {
                    matched.push((meta, a));
                }
            }
        }

        if src_idx != tgt_idx {
            for edge in self.graph.edges_connecting(tgt_idx, src_idx) {
                let meta = edge.weight();
                if !meta.symmetric {
                    continue;
                }
                if !allowed_types.is_empty()
                    && !allowed_types.contains(meta.relationship_type.as_str())
                {
                    continue;
                }
                for a in &meta.assertions {
                    if seen_ids.insert(a.id.as_str()) {
                        matched.push((meta, a));
                    }
                }
            }
        }

        let needed_ids: BTreeSet<String> = matched.iter().map(|(_, a)| a.id.clone()).collect();
        let evidence_map = hydrate_evidence(connection, &needed_ids)?;

        let mut details: Vec<AssertionDetail> = matched
            .into_iter()
            .map(|(edge, assertion)| assertion_detail(edge, assertion, &evidence_map))
            .collect();

        details.sort_by(|a, b| {
            b.confidence
                .total_cmp(&a.confidence)
                .then_with(|| a.provenance.cmp(&b.provenance))
                .then_with(|| a.edition_id.cmp(&b.edition_id))
                .then_with(|| a.id.cmp(&b.id))
        });

        Ok(details)
    }

    fn node_rank(&self, idx: NodeIndex) -> f64 {
        self.pagerank.get(idx.index()).copied().unwrap_or(0.0)
    }

    fn node_degree(&self, idx: NodeIndex) -> u32 {
        let mut seen = HashSet::new();
        for dir in [Direction::Outgoing, Direction::Incoming] {
            for edge in self.graph.edges_directed(idx, dir) {
                seen.insert(edge.id());
            }
        }
        seen.len() as u32
    }

    fn build_filtered_ranked_concept(
        &self,
        idx: NodeIndex,
        allowed_types: &HashSet<&str>,
        prov_filter: Option<&str>,
        exclude_co_occurrence: bool,
    ) -> RankedConcept {
        let mut seen_edges = HashSet::new();
        let mut degree = 0_u32;
        let mut assertion_count = 0_u32;
        let mut evidence_count = 0_u32;

        for dir in [Direction::Outgoing, Direction::Incoming] {
            for edge in self.graph.edges_directed(idx, dir) {
                if !seen_edges.insert(edge.id()) {
                    continue;
                }
                let meta = edge.weight();
                if exclude_co_occurrence
                    && meta.relationship_type == RelationshipType::CoOccursWith.as_str()
                {
                    continue;
                }
                if !allowed_types.is_empty()
                    && !allowed_types.contains(meta.relationship_type.as_str())
                {
                    continue;
                }
                let matching: Vec<&AssertionMeta> = meta
                    .assertions
                    .iter()
                    .filter(|a| provenance_matches(a, prov_filter))
                    .collect();
                if matching.is_empty() {
                    continue;
                }
                degree = degree.saturating_add(1);
                assertion_count = assertion_count.saturating_add(matching.len() as u32);
                evidence_count = evidence_count
                    .saturating_add(matching.iter().map(|a| a.evidence_count).sum::<u32>());
            }
        }

        let score = self.node_rank(idx) * 100.0
            + f64::from(degree).ln_1p() * 0.1
            + f64::from(evidence_count).ln_1p() * 0.1;

        RankedConcept {
            concept: self.graph[idx].concept.clone(),
            score,
            degree,
            assertion_count,
            evidence_count,
        }
    }

    fn parse_type_filter<'a>(
        &self,
        raw: impl IntoIterator<Item = &'a str>,
    ) -> Result<HashSet<&'a str>, CoreError> {
        raw.into_iter()
            .map(str::trim)
            .filter(|item| !item.is_empty())
            .map(|item| {
                if let Err(error) = RelationshipType::parse(item) {
                    if !self
                        .graph
                        .edge_weights()
                        .any(|edge| edge.relationship_type == item)
                    {
                        return Err(error);
                    }
                }
                Ok(item)
            })
            .collect()
    }

    fn filtered_contradiction_pairs(&self, prov_filter: Option<&str>) -> HashSet<(String, String)> {
        let mut pairs = HashSet::new();
        let mut preds_by_pair: HashMap<(String, String), HashSet<(String, bool)>> = HashMap::new();
        for edge in self.graph.edge_references() {
            let meta = edge.weight();
            let matching: Vec<&AssertionMeta> = meta
                .assertions
                .iter()
                .filter(|a| provenance_matches(a, prov_filter))
                .collect();
            if matching.is_empty() {
                continue;
            }
            let pair = ordered_pair(&meta.source_concept_id, &meta.target_concept_id);
            if meta.relationship_type == RelationshipType::Contradicts.as_str() {
                pairs.insert(pair.clone());
            }
            let entry = preds_by_pair.entry(pair.clone()).or_default();
            for a in &matching {
                entry.insert((meta.relationship_type.to_uppercase(), a.negated));
            }
        }
        for (pair, preds) in preds_by_pair {
            for (pred, neg) in &preds {
                // Opposite polarity on the same predicate
                if preds.contains(&(pred.clone(), !neg)) {
                    pairs.insert(pair.clone());
                }
                // Opposing predicate pair from SQLite predicate_rules (e.g. SUPPORTS vs CONTRADICTS, INHIBITS vs ACTIVATES)
                if let Some(opps) = self.opposing_predicates.get(pred) {
                    if preds.iter().any(|(other_pred, other_neg)| {
                        opps.contains(other_pred) && other_neg == neg
                    }) {
                        pairs.insert(pair.clone());
                    }
                }
            }
        }
        pairs
    }
}

pub(crate) fn parse_processing_version(raw: &str) -> u32 {
    let trimmed = raw.trim();
    if let Ok(v) = trimmed.parse::<u32>() {
        return v;
    }
    if let Some(pos) = trimmed.rfind('v') {
        if let Ok(v) = trimmed[pos + 1..].parse::<u32>() {
            return v;
        }
    }
    1
}

pub(crate) fn hydrate_evidence(
    connection: &Connection,
    assertion_ids: &BTreeSet<String>,
) -> Result<HashMap<String, Vec<EvidenceDetail>>, CoreError> {
    let mut map: HashMap<String, Vec<EvidenceDetail>> = HashMap::new();
    if assertion_ids.is_empty() {
        return Ok(map);
    }
    let ids: Vec<&str> = assertion_ids.iter().map(String::as_str).collect();
    for chunk in ids.chunks(200) {
        let placeholders = (1..=chunk.len())
            .map(|i| format!("?{i}"))
            .collect::<Vec<_>>()
            .join(",");
        let sql = format!(
            "SELECT v.rowid, v.assertion_id, d.id, d.title, p.edition_id, p.id, \
                    coalesce(p.page_number, 0), coalesce(p.section, ''), \
                    p.text, v.excerpt_quote, v.start_offset, v.end_offset \
             FROM evidence v \
             JOIN passages p ON p.id = v.passage_id \
             JOIN document_editions e ON e.id = p.edition_id \
             JOIN documents d ON d.id = e.document_id \
             WHERE v.assertion_id IN ({placeholders}) \
             ORDER BY d.id, p.ordinal, v.rowid"
        );
        let mut stmt = connection.prepare(&sql)?;
        let rows = stmt.query_map(params_from_iter(chunk.iter().copied()), |r| {
            Ok(EvidenceDetail {
                id: r.get(0)?,
                assertion_id: r.get(1)?,
                document_id: r.get(2)?,
                document_title: r.get(3)?,
                edition_id: r.get(4)?,
                passage_id: r.get(5)?,
                page_number: r.get(6)?,
                section_title: r.get(7)?,
                passage_text: r.get(8)?,
                excerpt_quote: r.get(9)?,
                start_offset: r.get(10)?,
                end_offset: r.get(11)?,
            })
        })?;
        for row in rows {
            let item = row?;
            map.entry(item.assertion_id.clone()).or_default().push(item);
        }
    }
    Ok(map)
}

fn normalize_filter(raw: Option<&str>) -> Option<&str> {
    raw.map(str::trim).filter(|s| !s.is_empty())
}

fn provenance_matches(meta: &AssertionMeta, filter: Option<&str>) -> bool {
    match filter {
        None => true,
        Some(expected) => meta.provenance.eq_ignore_ascii_case(expected),
    }
}

fn edge_matches_filters(
    meta: &EdgeMeta,
    allowed_types: &HashSet<&str>,
    prov_filter: Option<&str>,
) -> bool {
    (allowed_types.is_empty() || allowed_types.contains(meta.relationship_type.as_str()))
        && meta
            .assertions
            .iter()
            .any(|a| provenance_matches(a, prov_filter))
}

fn ordered_pair(a: &str, b: &str) -> (String, String) {
    if a <= b {
        (a.to_string(), b.to_string())
    } else {
        (b.to_string(), a.to_string())
    }
}

/// Distribute each node's rank over its outgoing links in one pass per iteration.
fn sparse_page_rank(graph: &DiGraph<(), EdgeIndex>) -> Vec<f64> {
    let count = graph.node_count();
    if count == 0 {
        return Vec::new();
    }
    let damping = 0.85;
    let mut ranks = vec![1.0 / count as f64; count];
    let mut next = vec![0.0; count];
    let outgoing: Vec<_> = graph
        .node_indices()
        .map(|node| graph.edges(node).count())
        .collect();
    for _ in 0..25 {
        let dangling: f64 = ranks
            .iter()
            .zip(&outgoing)
            .filter(|(_, degree)| **degree == 0)
            .map(|(&rank, _)| rank)
            .sum();
        next.fill((1.0 - damping + damping * dangling) / count as f64);
        for edge in graph.edge_references() {
            let source = edge.source().index();
            next[edge.target().index()] += damping * ranks[source] / outgoing[source] as f64;
        }
        std::mem::swap(&mut ranks, &mut next);
    }
    ranks
}

fn assertion_detail(
    edge: &EdgeMeta,
    assertion: &AssertionMeta,
    evidence: &HashMap<String, Vec<EvidenceDetail>>,
) -> AssertionDetail {
    AssertionDetail {
        id: assertion.id.clone(),
        relationship_id: edge.relationship_id.clone(),
        source_concept_id: edge.source_concept_id.clone(),
        target_concept_id: edge.target_concept_id.clone(),
        relationship_type: edge.relationship_type.clone(),
        edition_id: assertion.edition_id.clone(),
        provenance: assertion.provenance.clone(),
        verification_status: assertion.verification_status.clone(),
        claim_summary: assertion.claim_summary.clone(),
        confidence: assertion.confidence,
        processing_version: assertion.processing_version,
        evidence: evidence.get(&assertion.id).cloned().unwrap_or_default(),
    }
}

fn build_edge_summary(
    meta: &EdgeMeta,
    assertions: &[&AssertionMeta],
    evidence_map: Option<&HashMap<String, Vec<EvidenceDetail>>>,
    contradiction_pairs: &HashSet<(String, String)>,
) -> GraphEdgeSummary {
    let mut provenances = BTreeSet::new();
    let mut saw_positive = false;
    let mut saw_negative = false;
    let mut modalities = BTreeSet::new();
    let mut status_conflict = false;
    let mut evidence_count = 0_u32;

    let mut assertion_details = Vec::new();
    for a in assertions {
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
        if let Some(evidence_map) = evidence_map {
            assertion_details.push(assertion_detail(meta, a, evidence_map));
        }
    }

    assertion_details.sort_by(|a, b| {
        b.confidence
            .total_cmp(&a.confidence)
            .then_with(|| a.provenance.cmp(&b.provenance))
            .then_with(|| a.edition_id.cmp(&b.edition_id))
            .then_with(|| a.id.cmp(&b.id))
    });

    let has_conflict = meta.relationship_type == RelationshipType::Contradicts.as_str()
        || contradiction_pairs.contains(&ordered_pair(
            &meta.source_concept_id,
            &meta.target_concept_id,
        ))
        || status_conflict
        || (saw_positive && saw_negative)
        || (assertions.len() > 1 && modalities.len() > 1);

    GraphEdgeSummary {
        relationship_id: meta.relationship_id.clone(),
        source_concept_id: meta.source_concept_id.clone(),
        target_concept_id: meta.target_concept_id.clone(),
        relationship_type: meta.relationship_type.clone(),
        assertion_count: assertions.len() as u32,
        evidence_count,
        has_conflict,
        provenances: provenances.into_iter().collect(),
        assertions: assertion_details,
    }
}
