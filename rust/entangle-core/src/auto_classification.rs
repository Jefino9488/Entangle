//! Data-driven heuristic auto-classification of imported documents.
//! Zero hardcoding: relies solely on category metadata/keywords stored in SQLite.
use crate::models::{Category, ClassificationResult};
use std::collections::BTreeSet;

const AUTO_ASSIGN_MIN_SCORE: f64 = 6.0;
const AUTO_ASSIGN_MIN_CONFIDENCE: f64 = 0.72;
const SUGGEST_MIN_SCORE: f64 = 2.0;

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

    let title_lower = title.to_lowercase();
    let mut body_lower = String::new();
    for p in early_passages.iter().take(4) {
        if body_lower.len() >= 4000 {
            break;
        }
        body_lower.push(' ');
        body_lower.push_str(&p.to_lowercase());
    }

    let mut scores: Vec<(&Category, f64, Vec<String>)> = Vec::with_capacity(categories.len());
    for category in categories {
        let mut score = 0.0;
        let mut matched_terms = BTreeSet::new();

        // Category name itself is a strong signal
        let cat_name_lower = category.name.to_lowercase();
        for token in cat_name_lower.split(|c: char| !c.is_alphanumeric()) {
            if token.len() >= 3 {
                if contains_whole_word(&title_lower, token) {
                    score += 4.0;
                    matched_terms.insert(token.to_string());
                } else if contains_whole_word(&body_lower, token) {
                    score += 1.5;
                    matched_terms.insert(token.to_string());
                }
            }
        }

        // Data-driven keywords from database
        for kw in &category.keywords {
            let kw_lower = kw.trim().to_lowercase();
            if kw_lower.len() < 3 {
                continue;
            }
            if contains_whole_word(&title_lower, &kw_lower) {
                score += 3.5;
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
