//! Bounded full-passage retrieval using Snowball stemming. Lexical relevance is never labelled semantic verification.
use crate::concept_extraction::is_searchable_token;
use rust_stemmers::{Algorithm, Stemmer};
use std::collections::{BTreeMap, BTreeSet, HashSet};
use std::sync::OnceLock;
use unicode_segmentation::UnicodeSegmentation;

fn stemmer() -> &'static Stemmer {
    static STEMMER: OnceLock<Stemmer> = OnceLock::new();
    STEMMER.get_or_init(|| Stemmer::create(Algorithm::English))
}

fn for_each_searchable_word(text: &str, mut f: impl FnMut(&str)) {
    let mut stack_buf = [0_u8; 64];
    for chunk in text.split_whitespace() {
        for raw in chunk.unicode_words().take(16) {
            if raw.is_ascii() && raw.len() <= stack_buf.len() {
                if raw.len() <= 1 {
                    continue;
                }
                for (dst, &src) in stack_buf[..raw.len()].iter_mut().zip(raw.as_bytes()) {
                    *dst = src.to_ascii_lowercase();
                }
                // Safe because every byte is ASCII.
                let lower = std::str::from_utf8(&stack_buf[..raw.len()]).unwrap_or("");
                if is_searchable_token(lower) {
                    f(lower);
                }
            } else {
                let lower = raw.to_lowercase();
                if is_searchable_token(&lower) {
                    f(&lower);
                }
            }
        }
    }
}

pub(crate) fn terms(text: &str) -> BTreeSet<String> {
    // The search-query helper is intentionally bounded; tokenize individual words here so
    // the whole paragraph participates instead of just its first sixteen terms.
    let mut out = BTreeSet::new();
    let mut seen_words = HashSet::new();
    for_each_searchable_word(text, |word| {
        if !seen_words.contains(word) {
            seen_words.insert(word.to_owned());
            out.insert(normalized(word));
        }
    });
    out
}

pub(crate) fn surface_terms(text: &str) -> BTreeMap<String, String> {
    let mut terms = BTreeMap::new();
    let mut seen_words = HashSet::new();
    for_each_searchable_word(text, |word| {
        if !seen_words.contains(word) {
            seen_words.insert(word.to_owned());
            terms
                .entry(normalized(word))
                .or_insert_with(|| word.to_owned());
        }
    });
    terms
}

fn without_possessive(word: &str) -> Option<&str> {
    word.strip_suffix("’s").or_else(|| word.strip_suffix("'s"))
}

pub(crate) fn normalized(word: &str) -> String {
    let base = without_possessive(word).unwrap_or(word);
    stemmer().stem(base).into_owned()
}

/// Contiguous wording can connect short headings and bullets on its own.
pub(crate) fn phrases(text: &str) -> BTreeSet<Vec<String>> {
    let mut phrases = BTreeSet::new();
    for segment in text.split(['.', ',', ':', ';', '•', '–', '—', '/', '(', ')', '!', '?']) {
        let words: Vec<_> = segment
            .unicode_words()
            .map(|word| {
                let word = word.to_lowercase();
                let key = without_possessive(&word).unwrap_or(&word);
                (key.chars().any(char::is_alphabetic) && is_searchable_token(key))
                    .then(|| key.to_owned())
            })
            .collect();
        for length in [2, 3] {
            phrases.extend(
                words
                    .windows(length)
                    .filter_map(|window| window.iter().cloned().collect::<Option<Vec<_>>>()),
            );
        }
    }
    phrases
}

pub(crate) fn phrase_search(phrase: &[String]) -> String {
    let mut alternatives = vec![format!("\"{}\"", phrase.join(" "))];
    // SQLite splits the possessive into a separate s token, unlike the normalized comparison.
    for boundary in 1..phrase.len() {
        alternatives.push(format!(
            "\"{} s {}\"",
            phrase[..boundary].join(" "),
            phrase[boundary..].join(" ")
        ));
    }
    alternatives.join(" OR ")
}

#[cfg(test)]
pub(crate) fn score(source: &str, candidate: &str, weights: &BTreeMap<String, f64>) -> Option<f64> {
    score_terms(&terms(source), &terms(candidate), weights)
}

pub(crate) fn score_terms(
    source_terms: &BTreeSet<String>,
    candidate_terms: &BTreeSet<String>,
    weights: &BTreeMap<String, f64>,
) -> Option<f64> {
    let shared: Vec<_> = source_terms.intersection(candidate_terms).collect();
    // A word, or a phrase and its nested single-word aliases, cannot establish a passage link.
    if shared.len() < 3 || source_terms.len() < 4 || candidate_terms.len() < 4 {
        return None;
    }
    let threshold = (weights.values().copied().fold(0.0, f64::max) * 0.25).clamp(0.25, 1.5);
    let distinctive = shared
        .iter()
        .filter(|term| weights.get(term.as_str()).copied().unwrap_or(0.0) >= threshold)
        .count();
    if distinctive < 2 && shared.len() < 5 {
        return None;
    }
    let overlap: f64 = shared
        .iter()
        .map(|term| weights.get(term.as_str()).copied().unwrap_or(0.5))
        .sum();
    let total: f64 = source_terms
        .iter()
        .map(|term| weights.get(term).copied().unwrap_or(0.5))
        .sum();
    let coverage = overlap / total.max(1.0);
    let density =
        shared.len() as f64 / ((source_terms.len() * candidate_terms.len()) as f64).sqrt();
    let score = 0.65 * coverage + 0.35 * density;
    (score >= 0.14).then_some(score)
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn isolated_word_and_nested_phrase_do_not_pass_context_gate() {
        let weights = BTreeMap::new();
        assert!(score(
            "Sodium pump activity controls transport across cell membranes.",
            "A pump delivers medicine into the bloodstream.",
            &weights
        )
        .is_none());
        assert!(score(
            "Cell membrane permeability controls sodium transport.",
            "Cell membrane changes are visible during staining.",
            &weights
        )
        .is_none());
    }
    #[test]
    fn mechanisms_with_multiple_shared_terms_pass() {
        let source =
            "ATP loss inhibits sodium pump activity causing water accumulation and cell swelling.";
        let target = "Reduced ATP decreases sodium pump activity so water accumulation produces cell swelling.";
        let weights = terms(source).into_iter().map(|term| (term, 3.0)).collect();
        assert!(score(source, target, &weights).unwrap() > 0.5);
    }
}
