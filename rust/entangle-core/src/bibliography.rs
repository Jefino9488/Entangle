//! Bibliographic identifier extraction, structured citation parsing (`im-identifiers` + `biblib`),
//! and cross-library scholarly citation linking.
use crate::models::{
    BibliographicReference, DocumentIdentifier, Passage, Reference, ReferenceEvidence,
    ScoreBreakdown,
};
use crate::{fnv1a_64, passage_row, CoreError, Store, PASSAGE_COLUMNS, PASSAGE_JOIN};
use im_identifiers::extract_all;
use regex::Regex;
use rusqlite::{params, Connection, Transaction};
use std::collections::{BTreeMap, BTreeSet};
use std::sync::OnceLock;

fn pmid_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?i)\bPMID[:\s]*(\d{5,9})\b").expect("valid pmid regex"))
}

fn pmcid_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"\b(PMC\d{5,9})\b").expect("valid pmcid regex"))
}

fn year_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"\b((?:18|19|20)\d{2})\b").expect("valid year regex"))
}

fn ref_entry_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?m)^(?:\s*(?:\[\d+\]|\d{1,3}\.)\s+.+)").expect("valid ref line regex")
    })
}

pub(crate) fn normalize_identifier(id_type: &str, raw: &str) -> String {
    match id_type {
        "DOI" => raw
            .trim()
            .trim_start_matches("https://doi.org/")
            .trim_start_matches("http://doi.org/")
            .trim_start_matches("https://dx.doi.org/")
            .trim_end_matches(['.', ',', ';', ')', ']'])
            .to_lowercase(),
        "ISBN" => raw
            .chars()
            .filter(|c| c.is_ascii_digit() || *c == 'X' || *c == 'x')
            .collect::<String>()
            .to_uppercase(),
        "PMID" => raw
            .trim()
            .trim_start_matches("PMID:")
            .trim_start_matches("pmid:")
            .trim()
            .to_string(),
        "PMCID" => raw.trim().to_uppercase(),
        "ARXIV" => raw
            .trim()
            .trim_start_matches("arXiv:")
            .trim_start_matches("arxiv:")
            .to_lowercase(),
        "TITLE_NORM" => normalize_title(raw),
        _ => raw.trim().to_lowercase(),
    }
}

pub(crate) fn normalize_title(raw: &str) -> String {
    raw.split(|c: char| !c.is_alphanumeric())
        .filter(|w| !w.is_empty())
        .map(str::to_lowercase)
        .filter(|w| w.len() >= 2)
        .collect::<Vec<_>>()
        .join(" ")
}

/// Register the document's normalized title once per batch rather than on every passage.
pub(crate) fn register_document_title_tx(
    tx: &Transaction<'_>,
    document_id: &str,
    document_title: &str,
) -> Result<bool, CoreError> {
    let title_norm = normalize_title(document_title);
    if title_norm.split_whitespace().count() >= 2 {
        upsert_document_identifier_tx(tx, document_id, "TITLE_NORM", document_title, "metadata")
    } else {
        Ok(false)
    }
}

/// Scan a passage for self-identifying DOIs/ISBNs/arXiv/PMIDs (on early passages) and citations.
/// Returns true if any identifier or reference row was inserted.
pub(crate) fn index_passage_bibliography_tx(
    tx: &Transaction<'_>,
    document_id: &str,
    _document_title: &str,
    passage_id: &str,
    ordinal: u32,
    section: Option<&str>,
    text: &str,
) -> Result<bool, CoreError> {
    let in_reference_section = is_reference_section(section, text);
    let has_digits = text.bytes().any(|b| b.is_ascii_digit());
    let has_bib_entry = text.contains("@article{")
        || text.contains("@book{")
        || text.contains("@inproceedings{")
        || text.contains("TY  - ");

    if !has_digits && !in_reference_section && !has_bib_entry {
        return Ok(false);
    }

    let extracted = if has_digits {
        extract_all(text.to_string())
    } else {
        Vec::new()
    };
    let has_pmid_marker = has_digits
        && text
            .as_bytes()
            .windows(4)
            .any(|w| w.eq_ignore_ascii_case(b"pmid"));
    let pmids: Vec<(String, usize, usize)> = if has_pmid_marker {
        pmid_regex()
            .captures_iter(text)
            .filter_map(|cap| {
                let full = cap.get(0)?;
                let val = cap.get(1)?;
                Some((val.as_str().to_string(), full.start(), full.end()))
            })
            .collect()
    } else {
        Vec::new()
    };
    let pmcids: Vec<(String, usize, usize)> = if has_digits && text.contains("PMC") {
        pmcid_regex()
            .captures_iter(text)
            .filter_map(|cap| {
                let m = cap.get(1)?;
                Some((m.as_str().to_string(), m.start(), m.end()))
            })
            .collect()
    } else {
        Vec::new()
    };

    let mut changed = false;

    // Early passages (`ordinal <= 2`) that do not look like a Bibliography section register the
    // document's own scholarly identifiers (unless the passage is an explicit reference list).
    if ordinal <= 2 && !in_reference_section {
        for id in &extracted {
            let kind = match id.identifier_type.as_str() {
                "doi" => "DOI",
                "isbn" => "ISBN",
                "arxiv" => "ARXIV",
                _ => continue,
            };
            changed |=
                upsert_document_identifier_tx(tx, document_id, kind, &id.value, "extracted")?;
        }
        for (pmid, _, _) in &pmids {
            changed |= upsert_document_identifier_tx(tx, document_id, "PMID", pmid, "extracted")?;
        }
        for (pmcid, _, _) in &pmcids {
            changed |= upsert_document_identifier_tx(tx, document_id, "PMCID", pmcid, "extracted")?;
        }
        return Ok(changed);
    }

    // Check if the passage contains structured BibTeX/RIS entries parseable by `biblib`.
    if has_bib_entry {
        if let Ok((citations, _)) = biblib::detect_and_parse(text) {
            for cit in citations {
                let raw = if cit.title.is_empty() {
                    text.chars().take(240).collect()
                } else {
                    cit.title.clone()
                };
                let authors = if cit.authors.is_empty() {
                    None
                } else {
                    Some(
                        cit.authors
                            .iter()
                            .map(|a| {
                                format!("{} {}", a.given_name.as_deref().unwrap_or(""), a.name)
                                    .trim()
                                    .to_string()
                            })
                            .collect::<Vec<_>>()
                            .join(", "),
                    )
                };
                let isbn_val = cit
                    .extra_fields
                    .get("isbn")
                    .and_then(|v| v.first())
                    .map(|s| s.as_str())
                    .or_else(|| {
                        cit.extra_fields
                            .get("ISBN")
                            .and_then(|v| v.first())
                            .map(|s| s.as_str())
                    });
                changed |= insert_bib_reference_tx(
                    tx,
                    document_id,
                    Some(passage_id),
                    &raw,
                    (!cit.title.is_empty()).then_some(cit.title.as_str()),
                    authors.as_deref(),
                    cit.date.as_ref().map(|d| d.year.to_string()).as_deref(),
                    cit.doi.as_deref(),
                    cit.pmid.as_deref(),
                    isbn_val,
                    None,
                    None,
                    None,
                )?;
            }
            return Ok(changed);
        }
    }

    // Parse reference entries inside reference sections or numbered citation lists,
    // plus any explicit inline identifier citations in body passages.
    if in_reference_section {
        let lines: Vec<_> = ref_entry_regex().find_iter(text).collect();
        if !lines.is_empty() {
            for m in lines {
                let entry_text = m.as_str().trim();
                if entry_text.split_whitespace().count() < 3 {
                    continue;
                }
                changed |= record_freeform_citation_tx(
                    tx,
                    document_id,
                    passage_id,
                    entry_text,
                    Some(m.start() as u32),
                    Some(m.end() as u32),
                )?;
            }
            return Ok(changed);
        }
    }

    // Inline citations with explicit DOI / ISBN / arXiv / PMID in body text
    if !extracted.is_empty() || !pmids.is_empty() {
        for id in &extracted {
            let (doi, isbn, arxiv) = match id.identifier_type.as_str() {
                "doi" => (Some(id.value.as_str()), None, None),
                "isbn" => (None, Some(id.value.as_str()), None),
                "arxiv" => (None, None, Some(id.value.as_str())),
                _ => (None, None, None),
            };
            let snippet =
                surrounding_sentence(text, id.start_index as usize, id.end_index as usize);
            changed |= insert_bib_reference_tx(
                tx,
                document_id,
                Some(passage_id),
                &snippet,
                extract_title_candidate(&snippet).as_deref(),
                None,
                year_regex()
                    .captures(&snippet)
                    .and_then(|c| c.get(1))
                    .map(|m| m.as_str()),
                doi,
                None,
                isbn,
                arxiv,
                Some(id.start_index),
                Some(id.end_index),
            )?;
        }
        for (pmid, start, end) in &pmids {
            let snippet = surrounding_sentence(text, *start, *end);
            changed |= insert_bib_reference_tx(
                tx,
                document_id,
                Some(passage_id),
                &snippet,
                extract_title_candidate(&snippet).as_deref(),
                None,
                year_regex()
                    .captures(&snippet)
                    .and_then(|c| c.get(1))
                    .map(|m| m.as_str()),
                None,
                Some(pmid.as_str()),
                None,
                None,
                Some(*start as u32),
                Some(*end as u32),
            )?;
        }
    }

    Ok(changed)
}

fn is_reference_section(section: Option<&str>, text: &str) -> bool {
    if let Some(sec) = section {
        let lower = sec.trim().to_lowercase();
        if matches!(
            lower.as_str(),
            "references" | "bibliography" | "works cited" | "literature cited"
        ) || lower.contains("references")
            || lower.contains("bibliography")
        {
            return true;
        }
    }
    let first_line = text.lines().next().unwrap_or("").trim().to_lowercase();
    matches!(
        first_line.as_str(),
        "references" | "bibliography" | "works cited" | "literature cited"
    )
}

fn record_freeform_citation_tx(
    tx: &Transaction<'_>,
    document_id: &str,
    passage_id: &str,
    entry_text: &str,
    start_offset: Option<u32>,
    end_offset: Option<u32>,
) -> Result<bool, CoreError> {
    let ids = extract_all(entry_text.to_string());
    let doi = ids
        .iter()
        .find(|i| i.identifier_type == "doi")
        .map(|i| i.value.as_str());
    let isbn = ids
        .iter()
        .find(|i| i.identifier_type == "isbn")
        .map(|i| i.value.as_str());
    let arxiv = ids
        .iter()
        .find(|i| i.identifier_type == "arxiv")
        .map(|i| i.value.as_str());
    let pmid_val = pmid_regex()
        .captures(entry_text)
        .and_then(|c| c.get(1))
        .map(|m| m.as_str());
    let year_val = year_regex()
        .captures(entry_text)
        .and_then(|c| c.get(1))
        .map(|m| m.as_str());
    let title_cand = extract_title_candidate(entry_text);

    insert_bib_reference_tx(
        tx,
        document_id,
        Some(passage_id),
        entry_text,
        title_cand.as_deref(),
        None,
        year_val,
        doi,
        pmid_val,
        isbn,
        arxiv,
        start_offset,
        end_offset,
    )
}

fn surrounding_sentence(text: &str, start: usize, end: usize) -> String {
    let before = &text[..start.min(text.len())];
    let s_start = before
        .rfind(['.', '!', '?', '\n'])
        .map(|i| i + 1)
        .unwrap_or(0);
    let after = &text[end.min(text.len())..];
    let s_end = after
        .find(['.', '\n'])
        .map(|i| end + i + 1)
        .unwrap_or(text.len());
    text[s_start.min(text.len())..s_end.min(text.len())]
        .trim()
        .chars()
        .take(320)
        .collect()
}

fn extract_title_candidate(citation: &str) -> Option<String> {
    // Quoted title (`"..."` or `“...”`)
    for (open, close) in [('"', '"'), ('“', '”')] {
        if let Some(s) = citation.find(open) {
            if let Some(e_rel) = citation[s + open.len_utf8()..].find(close) {
                let inner = citation[s + open.len_utf8()..s + open.len_utf8() + e_rel].trim();
                if inner.split_whitespace().count() >= 3 {
                    return Some(inner.to_string());
                }
            }
        }
    }
    // Period-delimited segments after stripping leading `[N]` / `N.` and year
    let cleaned = citation
        .trim()
        .trim_start_matches(|c: char| c.is_ascii_digit() || matches!(c, '[' | ']' | '.' | ' '));
    let parts: Vec<&str> = cleaned
        .split('.')
        .map(str::trim)
        .filter(|p| p.split_whitespace().count() >= 3)
        .collect();
    // Often segment 1 (after authors/year) or segment 0 (if authors omitted) is the title
    let cand = parts.get(1).copied().or_else(|| parts.first().copied())?;
    let trimmed = cand
        .trim_start_matches(|c: char| c.is_ascii_digit() || matches!(c, '(' | ')' | ',' | ' '))
        .trim();
    (trimmed.split_whitespace().count() >= 3).then(|| trimmed.to_string())
}

pub(crate) fn upsert_document_identifier_tx(
    tx: &Transaction<'_>,
    document_id: &str,
    id_type: &str,
    id_value: &str,
    source: &str,
) -> Result<bool, CoreError> {
    let norm = normalize_identifier(id_type, id_value);
    if norm.is_empty() {
        return Ok(false);
    }
    let id = format!("di:{:016x}", fnv1a_64(&[document_id, id_type, &norm]));
    let mut stmt = tx.prepare_cached(
        "INSERT OR IGNORE INTO document_identifiers(id, document_id, id_type, id_value, normalized_value, source)
         VALUES (?1, ?2, ?3, ?4, ?5, ?6)",
    )?;
    let changed = stmt.execute(params![
        id,
        document_id,
        id_type,
        id_value.trim(),
        norm,
        source
    ])?;
    Ok(changed > 0)
}

#[allow(clippy::too_many_arguments)]
fn insert_bib_reference_tx(
    tx: &Transaction<'_>,
    source_document_id: &str,
    source_passage_id: Option<&str>,
    raw_citation: &str,
    cited_title: Option<&str>,
    cited_authors: Option<&str>,
    cited_year: Option<&str>,
    cited_doi: Option<&str>,
    cited_pmid: Option<&str>,
    cited_isbn: Option<&str>,
    cited_arxiv: Option<&str>,
    start_offset: Option<u32>,
    end_offset: Option<u32>,
) -> Result<bool, CoreError> {
    let norm_doi = cited_doi.map(|d| normalize_identifier("DOI", d));
    let norm_pmid = cited_pmid.map(|p| normalize_identifier("PMID", p));
    let norm_isbn = cited_isbn.map(|i| normalize_identifier("ISBN", i));
    let norm_arxiv = cited_arxiv.map(|a| normalize_identifier("ARXIV", a));
    let id = format!(
        "bib:{:016x}",
        fnv1a_64(&[
            source_document_id,
            source_passage_id.unwrap_or(""),
            raw_citation,
            norm_doi.as_deref().unwrap_or(""),
            norm_pmid.as_deref().unwrap_or(""),
            norm_isbn.as_deref().unwrap_or(""),
        ])
    );
    let mut stmt = tx.prepare_cached(
        "INSERT OR IGNORE INTO bibliographic_references(
            id, source_document_id, source_passage_id, raw_citation,
            cited_title, cited_authors, cited_year, cited_doi, cited_pmid, cited_isbn, cited_arxiv,
            start_offset, end_offset
         ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13)",
    )?;
    let changed = stmt.execute(params![
        id,
        source_document_id,
        source_passage_id,
        raw_citation.trim(),
        cited_title.map(str::trim),
        cited_authors.map(str::trim),
        cited_year.map(str::trim),
        norm_doi,
        norm_pmid,
        norm_isbn,
        norm_arxiv,
        start_offset,
        end_offset
    ])?;
    Ok(changed > 0)
}

/// Resolve unresolved bibliographic references against `document_identifiers` in SQLite.
pub(crate) fn resolve_bibliographic_links_tx(tx: &Transaction<'_>) -> Result<u32, CoreError> {
    let has_unresolved: bool = tx.query_row(
        "SELECT EXISTS(SELECT 1 FROM bibliographic_references WHERE target_document_id IS NULL LIMIT 1)",
        [],
        |r| r.get(0),
    )?;
    if !has_unresolved {
        return Ok(0);
    }
    let mut id_lookup: BTreeMap<(String, String), Vec<String>> = BTreeMap::new();
    let mut title_lookup: Vec<(String, BTreeSet<String>)> = Vec::new();
    {
        let mut stmt =
            tx.prepare("SELECT document_id, id_type, normalized_value FROM document_identifiers")?;
        let rows = stmt
            .query_map([], |r| {
                Ok((
                    r.get::<_, String>(0)?,
                    r.get::<_, String>(1)?,
                    r.get::<_, String>(2)?,
                ))
            })?
            .collect::<Result<Vec<_>, _>>()?;
        for (doc_id, id_type, norm_val) in rows {
            if id_type == "TITLE_NORM" {
                let words: BTreeSet<String> = norm_val
                    .split_whitespace()
                    .filter(|w| w.len() >= 3)
                    .map(str::to_string)
                    .collect();
                if words.len() >= 2 {
                    title_lookup.push((doc_id, words));
                }
            } else {
                id_lookup
                    .entry((id_type, norm_val))
                    .or_default()
                    .push(doc_id);
            }
        }
    }

    let refs = {
        let mut stmt = tx.prepare_cached(
            "SELECT id, source_document_id, cited_doi, cited_pmid, cited_isbn, cited_arxiv, cited_title, raw_citation
             FROM bibliographic_references
             WHERE target_document_id IS NULL",
        )?;
        let rows = stmt.query_map([], |r| {
            Ok((
                r.get::<_, String>(0)?,
                r.get::<_, String>(1)?,
                r.get::<_, Option<String>>(2)?,
                r.get::<_, Option<String>>(3)?,
                r.get::<_, Option<String>>(4)?,
                r.get::<_, Option<String>>(5)?,
                r.get::<_, Option<String>>(6)?,
                r.get::<_, String>(7)?,
            ))
        })?;
        rows.collect::<Result<Vec<_>, _>>()?
    };

    let mut resolved_count = 0_u32;
    let mut update = tx.prepare_cached(
        "UPDATE bibliographic_references
         SET target_document_id = ?2, match_method = ?3, match_confidence = ?4
         WHERE id = ?1",
    )?;

    for (ref_id, source_doc, doi, pmid, isbn, arxiv, cited_title, raw_cit) in refs {
        let mut matched: Option<(String, String, f64)> = None;
        for (id_type, opt_val) in [
            ("DOI", doi.as_deref()),
            ("PMID", pmid.as_deref()),
            ("ISBN", isbn.as_deref()),
            ("ARXIV", arxiv.as_deref()),
        ] {
            if let Some(val) = opt_val {
                if let Some(docs) = id_lookup.get(&(id_type.to_string(), val.to_string())) {
                    if let Some(target_doc) = docs.iter().find(|d| *d != &source_doc) {
                        matched = Some((target_doc.clone(), format!("identifier:{id_type}"), 0.98));
                        break;
                    }
                }
            }
        }

        if matched.is_none() {
            let cand_text = cited_title.as_deref().unwrap_or(&raw_cit);
            let cand_words: BTreeSet<String> = normalize_title(cand_text)
                .split_whitespace()
                .filter(|w| w.len() >= 3)
                .map(str::to_string)
                .collect();
            if cand_words.len() >= 3 {
                let mut best_overlap = 0.0_f64;
                let mut best_doc: Option<String> = None;
                for (doc_id, title_words) in &title_lookup {
                    if doc_id == &source_doc || title_words.len() < 3 {
                        continue;
                    }
                    let shared = cand_words.intersection(title_words).count() as f64;
                    let containment = shared / title_words.len() as f64;
                    if containment >= 0.80 && containment > best_overlap {
                        best_overlap = containment;
                        best_doc = Some(doc_id.clone());
                    }
                }
                if let Some(doc_id) = best_doc {
                    matched = Some((
                        doc_id,
                        "title-match".to_string(),
                        (0.75 + 0.20 * best_overlap).min(0.95),
                    ));
                }
            }
        }

        if let Some((target_doc, method, conf)) = matched {
            update.execute(params![ref_id, target_doc, method, conf])?;
            resolved_count += 1;
        }
    }

    Ok(resolved_count)
}

pub(crate) fn bibliographic_connections(
    conn: &Connection,
    source: &Passage,
    _other_books_only: bool,
) -> Result<Vec<Reference>, CoreError> {
    let mut results = Vec::new();
    let mut seen_passages = BTreeSet::new();

    // 1. Outgoing citations from this passage (or its document) to other indexed documents.
    let mut out_stmt = conn.prepare(
        "SELECT b.target_document_id, b.raw_citation, COALESCE(b.match_method, 'citation'), b.match_confidence, b.source_passage_id
         FROM bibliographic_references b
         WHERE b.source_document_id = ?1
           AND b.target_document_id IS NOT NULL
           AND b.target_document_id <> ?1
         ORDER BY (b.source_passage_id = ?2) DESC, b.match_confidence DESC
         LIMIT 6",
    )?;
    let outgoing = out_stmt
        .query_map(params![source.document_id, source.id], |r| {
            Ok((
                r.get::<_, String>(0)?,
                r.get::<_, String>(1)?,
                r.get::<_, String>(2)?,
                r.get::<_, f64>(3)?,
                r.get::<_, Option<String>>(4)?,
            ))
        })?
        .collect::<Result<Vec<_>, _>>()?;

    let target_passage_sql = format!(
        "SELECT {PASSAGE_COLUMNS} FROM {PASSAGE_JOIN}
         WHERE d.id = ?1
         ORDER BY length(p.text) DESC, p.ordinal ASC
         LIMIT 2"
    );
    let mut target_stmt = conn.prepare(&target_passage_sql)?;

    for (target_doc_id, raw_cit, method, conf, bib_passage_id) in outgoing {
        // Only surface document-level outgoing citation on passages that either contain the citation
        // or when the passage is early/introductory (`source_passage_id == source.id` prioritized).
        if bib_passage_id.as_deref() != Some(&source.id) && source.ordinal > 2 {
            continue;
        }
        let target_passages = target_stmt
            .query_map([&target_doc_id], passage_row)?
            .collect::<Result<Vec<_>, _>>()?;
        for target_p in target_passages.into_iter().take(1) {
            if !seen_passages.insert(target_p.id.clone()) {
                continue;
            }
            let explanation = format!(
                "This source cites ‘{}’ ({method}).",
                target_p.document_title
            );
            let mut evidence = Vec::new();
            if let Some(pos) = source.text.find(&raw_cit) {
                evidence.push(ReferenceEvidence {
                    passage: source.clone(),
                    quote: raw_cit.clone(),
                    start_offset: pos as u32,
                    end_offset: (pos + raw_cit.len()) as u32,
                    from_reading_passage: true,
                });
            }
            results.push(Reference {
                passage: target_p,
                concept_id: String::new(),
                relationship_type: "BIBLIOGRAPHIC_REFERENCE".into(),
                explanation,
                verification_status: "bibliographic-citation-linked".into(),
                context: Vec::new(),
                score: (0.62 + conf * 0.25).min(0.95),
                evidence,
                feedback: None,
                discovery_channel: "BIBLIOGRAPHIC".into(),
                epistemic_status: "bibliographic-citation".into(),
                conflict_kind: None,
                modality_note: Some(format!("Matched via {method}")),
                score_breakdown: Some(ScoreBreakdown {
                    lexical: 0.0,
                    concept: 0.0,
                    relation: 0.0,
                    vector: 0.0,
                    bibliographic: conf,
                }),
            });
        }
    }

    // 2. Incoming citations: other documents in the library that cite `source.document_id`.
    let incoming_sql = format!(
        "SELECT {PASSAGE_COLUMNS}, b.raw_citation, COALESCE(b.match_method, 'citation'), b.match_confidence
         FROM {PASSAGE_JOIN}
         JOIN bibliographic_references b ON b.source_passage_id = p.id
         WHERE b.target_document_id = ?1 AND d.id <> ?1
         ORDER BY b.match_confidence DESC, p.ordinal ASC
         LIMIT 6"
    );
    let mut in_stmt = conn.prepare(&incoming_sql)?;
    let incoming = in_stmt
        .query_map([&source.document_id], |r| {
            Ok((
                passage_row(r)?,
                r.get::<_, String>(12)?,
                r.get::<_, String>(13)?,
                r.get::<_, f64>(14)?,
            ))
        })?
        .collect::<Result<Vec<_>, _>>()?;
    for (citing_passage, raw_cit, method, conf) in incoming {
        if !seen_passages.insert(citing_passage.id.clone()) {
            continue;
        }
        let mut evidence = Vec::new();
        if let Some(pos) = citing_passage.text.find(&raw_cit) {
            evidence.push(ReferenceEvidence {
                passage: citing_passage.clone(),
                quote: raw_cit.clone(),
                start_offset: pos as u32,
                end_offset: (pos + raw_cit.len()) as u32,
                from_reading_passage: false,
            });
        }
        let explanation = format!(
            "‘{}’ cites this work ({method}).",
            citing_passage.document_title
        );
        results.push(Reference {
            passage: citing_passage,
            concept_id: String::new(),
            relationship_type: "BIBLIOGRAPHIC_REFERENCE".into(),
            explanation,
            verification_status: "bibliographic-citation-linked".into(),
            context: Vec::new(),
            score: (0.60 + conf * 0.25).min(0.95),
            evidence,
            feedback: None,
            discovery_channel: "BIBLIOGRAPHIC".into(),
            epistemic_status: "bibliographic-citation".into(),
            conflict_kind: None,
            modality_note: Some(format!("Cited via {method}")),
            score_breakdown: Some(ScoreBreakdown {
                lexical: 0.0,
                concept: 0.0,
                relation: 0.0,
                vector: 0.0,
                bibliographic: conf,
            }),
        });
    }

    Ok(results)
}

impl Store {
    pub fn add_document_identifier(
        &mut self,
        document_id: &str,
        id_type: &str,
        id_value: &str,
    ) -> Result<u32, CoreError> {
        self.document(document_id)?;
        let kind = id_type.trim().to_uppercase();
        if !matches!(
            kind.as_str(),
            "DOI" | "PMID" | "PMCID" | "ISBN" | "ARXIV" | "URL" | "TITLE_NORM"
        ) {
            return Err(CoreError::Validation(format!(
                "Unsupported identifier type '{id_type}'"
            )));
        }
        if id_value.trim().is_empty() {
            return Err(CoreError::Validation(
                "Identifier value must not be empty".into(),
            ));
        }
        let tx = self.connection.transaction()?;
        upsert_document_identifier_tx(&tx, document_id, &kind, id_value, "user")?;
        let resolved = resolve_bibliographic_links_tx(&tx)?;
        tx.commit()?;
        self.invalidate_caches();
        Ok(resolved)
    }

    /// Parse structured citations (BibTeX, RIS, PubMed/NBIB, EndNote Tagged) via `biblib`
    /// and link matching documents across the local library.
    pub fn import_bibliography(
        &mut self,
        document_id: &str,
        raw_bibliography: &str,
    ) -> Result<u32, CoreError> {
        self.document(document_id)?;
        let (citations, _format) = biblib::detect_and_parse(raw_bibliography).map_err(|e| {
            CoreError::Validation(format!("Could not parse bibliography format: {e}"))
        })?;
        let tx = self.connection.transaction()?;
        let count = citations.len() as u32;
        for cit in citations {
            let raw = if cit.title.is_empty() {
                cit.doi.clone().unwrap_or_else(|| "Citation".into())
            } else {
                cit.title.clone()
            };
            let authors = if cit.authors.is_empty() {
                None
            } else {
                Some(
                    cit.authors
                        .iter()
                        .map(|a| {
                            format!("{} {}", a.given_name.as_deref().unwrap_or(""), a.name)
                                .trim()
                                .to_string()
                        })
                        .collect::<Vec<_>>()
                        .join(", "),
                )
            };
            let isbn_val = cit
                .extra_fields
                .get("isbn")
                .and_then(|v| v.first())
                .map(|s| s.as_str())
                .or_else(|| {
                    cit.extra_fields
                        .get("ISBN")
                        .and_then(|v| v.first())
                        .map(|s| s.as_str())
                });
            insert_bib_reference_tx(
                &tx,
                document_id,
                None,
                &raw,
                (!cit.title.is_empty()).then_some(cit.title.as_str()),
                authors.as_deref(),
                cit.date.as_ref().map(|d| d.year.to_string()).as_deref(),
                cit.doi.as_deref(),
                cit.pmid.as_deref(),
                isbn_val,
                None,
                None,
                None,
            )?;
        }
        resolve_bibliographic_links_tx(&tx)?;
        tx.commit()?;
        self.invalidate_caches();
        Ok(count)
    }

    pub fn document_identifiers(
        &self,
        document_id: &str,
    ) -> Result<Vec<DocumentIdentifier>, CoreError> {
        let mut stmt = self.connection.prepare(
            "SELECT id, document_id, id_type, id_value, normalized_value, source
             FROM document_identifiers WHERE document_id = ?1 ORDER BY id_type, id_value",
        )?;
        let rows = stmt.query_map([document_id], |r| {
            Ok(DocumentIdentifier {
                id: r.get(0)?,
                document_id: r.get(1)?,
                id_type: r.get(2)?,
                id_value: r.get(3)?,
                normalized_value: r.get(4)?,
                source: r.get(5)?,
            })
        })?;
        Ok(rows.collect::<Result<Vec<_>, _>>()?)
    }

    pub fn document_bibliographic_references(
        &self,
        document_id: &str,
    ) -> Result<Vec<BibliographicReference>, CoreError> {
        let mut stmt = self.connection.prepare(
            "SELECT b.id, b.source_document_id, ds.title, b.source_passage_id, b.raw_citation,
                    b.cited_title, b.cited_authors, b.cited_year, b.cited_doi, b.cited_pmid,
                    b.cited_isbn, b.cited_arxiv, b.target_document_id, dt.title,
                    b.match_method, b.match_confidence, b.start_offset, b.end_offset
             FROM bibliographic_references b
             JOIN documents ds ON ds.id = b.source_document_id
             LEFT JOIN documents dt ON dt.id = b.target_document_id
             WHERE b.source_document_id = ?1 OR b.target_document_id = ?1
             ORDER BY (b.target_document_id IS NOT NULL) DESC, b.match_confidence DESC, b.id",
        )?;
        let rows = stmt.query_map([document_id], |r| {
            Ok(BibliographicReference {
                id: r.get(0)?,
                source_document_id: r.get(1)?,
                source_document_title: r.get(2)?,
                source_passage_id: r.get(3)?,
                raw_citation: r.get(4)?,
                cited_title: r.get(5)?,
                cited_authors: r.get(6)?,
                cited_year: r.get(7)?,
                cited_doi: r.get(8)?,
                cited_pmid: r.get(9)?,
                cited_isbn: r.get(10)?,
                cited_arxiv: r.get(11)?,
                target_document_id: r.get(12)?,
                target_document_title: r.get(13)?,
                match_method: r.get(14)?,
                match_confidence: r.get(15)?,
                start_offset: r.get(16)?,
                end_offset: r.get(17)?,
            })
        })?;
        Ok(rows.collect::<Result<Vec<_>, _>>()?)
    }

    pub fn resolve_all_bibliographic_links(&mut self) -> Result<u32, CoreError> {
        let tx = self.connection.transaction()?;
        let count = resolve_bibliographic_links_tx(&tx)?;
        tx.commit()?;
        if count > 0 {
            self.invalidate_caches();
        }
        Ok(count)
    }
}
