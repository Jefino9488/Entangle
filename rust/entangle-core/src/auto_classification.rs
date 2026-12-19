//! Data-driven heuristic auto-classification of imported documents.
//! Zero hardcoding: relies solely on category metadata/keywords stored in SQLite.
use crate::models::{Category, ClassificationResult};
use std::collections::BTreeSet;

const AUTO_ASSIGN_MIN_SCORE: f64 = 6.0;
const AUTO_ASSIGN_MIN_CONFIDENCE: f64 = 0.72;
const SUGGEST_MIN_SCORE: f64 = 2.0;

/// Consider the user's shelves and the built-in subject templates. Create a new shelf only
/// when the evidence is strong enough to put the book on it.
pub(crate) fn apply(
    tx: &rusqlite::Transaction<'_>,
    id: &str,
    title: &str,
    count: u32,
) -> Result<ClassificationResult, crate::CoreError> {
    let (manual, existing_cat, existing_conf): (bool, Option<String>, f64) = tx.query_row(
        "SELECT category_manual, category_id, classification_confidence FROM documents WHERE id=?1",
        [id],
        |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)),
    )?;
    if manual || (existing_cat.is_some() && existing_conf >= 0.999) {
        return Ok(ClassificationResult {
            document_id: id.to_string(),
            assigned_category_id: existing_cat.clone(),
            suggested_category_id: existing_cat,
            suggested_category_name: None,
            confidence: existing_conf,
            reason: if manual {
                "Manual category assignment preserved".to_string()
            } else {
                "Catalog category assignment preserved".to_string()
            },
        });
    }
    let mut candidates = Vec::new();
    let mut existing = BTreeSet::new();
    let mut names = BTreeSet::new();
    let mut stmt = tx.prepare("SELECT id,name,keywords_json FROM categories ORDER BY name")?;
    let rows = stmt.query_map([], |r| {
        Ok((
            r.get::<_, String>(0)?,
            r.get::<_, String>(1)?,
            r.get::<_, String>(2)?,
        ))
    })?;
    for row in rows {
        let (id, name, json) = row?;
        existing.insert(id.clone());
        names.insert(name.to_lowercase());
        candidates.push(Category {
            id,
            name,
            keywords: serde_json::from_str(&json).unwrap_or_default(),
        });
    }
    let mut stmt = tx.prepare("SELECT id,default_categories_json FROM domain_profiles WHERE is_active=1 OR is_builtin=1 ORDER BY is_active DESC, id")?;
    let templates = stmt.query_map([], |r| Ok((r.get::<_, String>(0)?, r.get::<_, String>(1)?)))?;
    for row in templates {
        let (profile, json) = row?;
        for template in
            serde_json::from_str::<Vec<crate::DomainCategoryTemplate>>(&json).unwrap_or_default()
        {
            let name = template.name.to_lowercase();
            if names.insert(name.clone()) {
                candidates.push(Category {
                    id: format!("cat:{}:{}", profile, name.replace(' ', "-")),
                    name: template.name,
                    keywords: template.keywords,
                });
            }
        }
    }
    // Indexed lookups at representative positions keep copyright pages and front matter
    // from deciding the subject of a textbook with an uninformative filename.
    let mut sample = Vec::new();
    let mut stmt = tx.prepare("SELECT substr(p.text,1,1200) FROM passages p JOIN document_editions e ON e.id=p.edition_id WHERE e.document_id=?1 AND p.ordinal=?2")?;
    let ordinals: BTreeSet<u32> = (0..count.min(12))
        .chain((1..=8).map(|n| (u64::from(count) * n / 9) as u32))
        .filter(|&i| i < count)
        .collect();
    for ordinal in ordinals {
        sample.extend(
            stmt.query_map(rusqlite::params![id, ordinal], |r| r.get::<_, String>(0))?
                .collect::<Result<Vec<_>, _>>()?,
        );
    }
    let mut result = classify_document(id, title, &sample, &candidates);
    if let Some(assigned) = &result.assigned_category_id {
        if let Some(new) = candidates
            .iter()
            .find(|c| c.id == *assigned && !existing.contains(assigned))
        {
            tx.execute(
                "INSERT INTO categories(id,name,keywords_json) VALUES (?1,?2,?3)",
                rusqlite::params![
                    new.id,
                    new.name,
                    serde_json::to_string(&new.keywords).expect("strings are serializable")
                ],
            )?;
        }
        tx.execute("UPDATE documents SET category_id=?2,suggested_category_id=?2,classification_confidence=?3 WHERE id=?1",rusqlite::params![id,assigned,result.confidence])?;
    } else {
        if result
            .suggested_category_id
            .as_ref()
            .is_some_and(|cat| !existing.contains(cat))
        {
            result.suggested_category_id = None;
            result.suggested_category_name = None;
        }
        tx.execute("UPDATE documents SET suggested_category_id=?2,classification_confidence=?3 WHERE id=?1 AND category_id IS NULL",rusqlite::params![id,result.suggested_category_id,result.confidence])?;
    }
    Ok(result)
}

fn normalize(text: &str) -> String {
    text.to_lowercase()
        .split(|c: char| !c.is_alphanumeric())
        .filter(|w| !w.is_empty())
        .map(|word| {
            if let Some(root) = word
                .strip_suffix("ological")
                .or_else(|| word.strip_suffix("ologic"))
            {
                format!("{root}ology")
            } else if word.len() > 4
                && !word.ends_with("ss")
                && !word.ends_with("is")
                && !word.ends_with("ics")
            {
                word.strip_suffix('s').unwrap_or(word).to_owned()
            } else {
                word.to_owned()
            }
        })
        .collect::<Vec<_>>()
        .join(" ")
}

pub(crate) fn classify_document(
    document_id: &str,
    title: &str,
    early_passages: &[String],
    categories: &[Category],
) -> ClassificationResult {
    if categories.is_empty() {
        return ClassificationResult {
            document_id: document_id.to_string(),
            assigned_category_id: None,
            suggested_category_id: None,
            suggested_category_name: None,
            confidence: 0.0,
            reason: "No categories configured".to_string(),
        };
    }

    let title_lower = normalize(title);
    let body_lower = early_passages
        .iter()
        .map(|p| normalize(p))
        .collect::<Vec<_>>()
        .join(" ");

    let mut scores: Vec<(&Category, f64, Vec<String>)> = Vec::with_capacity(categories.len());
    for category in categories {
        let mut score = 0.0;
        let mut matched_terms = BTreeSet::new();

        // Category name itself is a strong signal
        let cat_name_lower = normalize(&category.name);
        for token in cat_name_lower.split(|c: char| !c.is_alphanumeric()) {
            if token.len() >= 3 {
                if contains_whole_word(&title_lower, token)
                    || title_lower
                        .split_whitespace()
                        .any(|w| w.len() >= 5 && token.starts_with(w))
                {
                    score += 18.0;
                    matched_terms.insert(token.to_string());
                } else if contains_whole_word(&body_lower, token) {
                    score += 2.0 * count_occurrences(&body_lower, token).min(5) as f64;
                    matched_terms.insert(token.to_string());
                }
            }
        }

        // Data-driven keywords from database
        for kw in &category.keywords {
            let kw_lower = normalize(kw);
            if kw_lower.len() < 3 {
                continue;
            }
            if contains_whole_word(&title_lower, &kw_lower) {
                score += 7.0;
                matched_terms.insert(kw_lower);
            } else {
                let count = count_occurrences(&body_lower, &kw_lower);
                if count > 0 {
                    score += (count.min(4) as f64) * 1.25;
                    matched_terms.insert(kw_lower);
                }
            }
        }

        scores.push((category, score, matched_terms.into_iter().collect()));
    }

    scores.sort_by(|a, b| b.1.total_cmp(&a.1));

    let (best_cat, best_score, best_terms) = &scores[0];
    let second_score = scores.get(1).map(|item| item.1).unwrap_or(0.0);

    if *best_score <= 0.0 {
        return ClassificationResult {
            document_id: document_id.to_string(),
            assigned_category_id: None,
            suggested_category_id: None,
            suggested_category_name: None,
            confidence: 0.0,
            reason: "No category keywords matched".to_string(),
        };
    }

    let margin = (*best_score - second_score) / best_score.max(1.0);
    let strength = *best_score / (*best_score + 4.0);
    let confidence = (0.55 * strength + 0.45 * margin).clamp(0.0, 1.0);

    if *best_score >= AUTO_ASSIGN_MIN_SCORE && confidence >= AUTO_ASSIGN_MIN_CONFIDENCE {
        ClassificationResult {
            document_id: document_id.to_string(),
            assigned_category_id: Some(best_cat.id.clone()),
            suggested_category_id: Some(best_cat.id.clone()),
            suggested_category_name: Some(best_cat.name.clone()),
            confidence,
            reason: format!("Matched: {}", best_terms.join(", ")),
        }
    } else if *best_score >= SUGGEST_MIN_SCORE {
        ClassificationResult {
            document_id: document_id.to_string(),
            assigned_category_id: None,
            suggested_category_id: Some(best_cat.id.clone()),
            suggested_category_name: Some(best_cat.name.clone()),
            confidence,
            reason: format!("Possible match: {}", best_terms.join(", ")),
        }
    } else {
        ClassificationResult {
            document_id: document_id.to_string(),
            assigned_category_id: None,
            suggested_category_id: None,
            suggested_category_name: None,
            confidence,
            reason: "Insufficient confidence".to_string(),
        }
    }
}

fn contains_whole_word(haystack: &str, needle: &str) -> bool {
    count_occurrences(haystack, needle) > 0
}

fn count_occurrences(haystack: &str, needle: &str) -> usize {
    if needle.is_empty() || haystack.len() < needle.len() {
        return 0;
    }
    let mut count = 0;
    let mut start = 0;
    while let Some(pos) = haystack[start..].find(needle) {
        let abs_start = start + pos;
        let abs_end = abs_start + needle.len();
        let left_ok = abs_start == 0
            || !haystack[..abs_start]
                .chars()
                .next_back()
                .is_some_and(char::is_alphanumeric);
        let right_ok = abs_end == haystack.len()
            || !haystack[abs_end..]
                .chars()
                .next()
                .is_some_and(char::is_alphanumeric);
        if left_ok && right_ok {
            count += 1;
        }
        start = abs_end;
    }
    count
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sample_categories() -> Vec<Category> {
        vec![
            Category {
                id: "cat-anat".into(),
                name: "Anatomy".into(),
                keywords: vec![
                    "anatomy".into(),
                    "nerve".into(),
                    "muscle".into(),
                    "plexus".into(),
                    "artery".into(),
                ],
            },
            Category {
                id: "cat-cs".into(),
                name: "Software & CS".into(),
                keywords: vec![
                    "algorithm".into(),
                    "database".into(),
                    "concurrency".into(),
                    "compiler".into(),
                    "architecture".into(),
                ],
            },
        ]
    }

    #[test]
    fn high_confidence_title_and_body_auto_assigns() {
        let res = classify_document(
            "d1",
            "Clinical Anatomy of the Brachial Plexus",
            &["The radial nerve and ulnar artery traverse the muscle compartments.".into()],
            &sample_categories(),
        );
        assert_eq!(res.assigned_category_id.as_deref(), Some("cat-anat"));
        assert!(res.confidence >= 0.72);
    }

    #[test]
    fn ambiguous_or_weak_match_stays_uncategorized_with_suggestion() {
        let res = classify_document(
            "d2",
            "Notes on Systems",
            &["This short note mentions a database once.".into()],
            &sample_categories(),
        );
        assert_eq!(res.assigned_category_id, None);
    }
}
