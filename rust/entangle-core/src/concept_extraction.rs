//! Deterministic, domain-independent observed keyphrases. No semantic claim is fabricated.
use std::collections::{BTreeMap, BTreeSet};
use std::sync::OnceLock;
use unicode_segmentation::UnicodeSegmentation;
use yake_rust::{Config, StopWords};

type Candidate = (String, Vec<String>, Vec<(u32, u32)>, f64);

const DEFAULT_KEYPHRASE_LIMIT: usize = 12;

#[derive(Debug, Clone, PartialEq)]
pub struct BenchmarkKeyphrase {
    pub canonical: String,
    pub label: String,
    pub aliases: Vec<String>,
    pub mentions: Vec<(u32, u32)>,
    pub score: f64,
}

pub(crate) struct Keyphrase {
    pub canonical: String,
    pub label: String,
    pub aliases: Vec<String>,
    pub mentions: Vec<(u32, u32)>,
}

pub(crate) fn keyphrases(text: &str) -> Vec<Keyphrase> {
    extract_keyphrases_upgraded(text)
        .into_iter()
        .map(|item| Keyphrase {
            canonical: item.canonical,
            label: item.label,
            aliases: item.aliases,
            mentions: item.mentions,
        })
        .collect()
}

pub fn extract_keyphrases_upgraded(text: &str) -> Vec<BenchmarkKeyphrase> {
    extract_keyphrases_upgraded_n(text, DEFAULT_KEYPHRASE_LIMIT)
}

pub fn extract_keyphrases_upgraded_n(text: &str, limit: usize) -> Vec<BenchmarkKeyphrase> {
    if limit == 0 || text.trim().is_empty() || text.split_whitespace().count() < 4 {
        return Vec::new();
    }

    let passage_tokens = tokenize_passage(text);
    let stop = stopwords();
    let has_valid_content = passage_tokens.iter().any(|(_, _, word, lower)| {
        word.chars().any(char::is_alphabetic)
            && lower.chars().count() >= 3
            && !stop.contains(lower.as_str())
    });
    if !has_valid_content {
        return Vec::new();
    }

    let candidate_budget = limit.max(DEFAULT_KEYPHRASE_LIMIT).saturating_mul(4).max(48);
    let mut finite_items: Vec<_> =
        yake_rust::get_n_best(candidate_budget, text, yake_stopwords(), yake_config())
            .into_iter()
            .filter(|item| item.score.is_finite())
            .collect();
    finite_items.sort_by(|a, b| {
        a.score
            .total_cmp(&b.score)
            .then_with(|| a.keyword.cmp(&b.keyword))
    });

    let mut results = Vec::new();
    let mut seen_canonicals = BTreeSet::new();

    for item in finite_items {
        let cand_tokens: Vec<String> = item
            .keyword
            .unicode_words()
            .map(str::to_lowercase)
            .collect();
        if cand_tokens.is_empty()
            || cand_tokens.iter().any(|tok| {
                tok.chars().count() < 3
                    || !tok.chars().any(char::is_alphabetic)
                    || stop.contains(tok.as_str())
            })
        {
            continue;
        }

        let canonical = cand_tokens.join(" ");
        if seen_canonicals.contains(&canonical) {
            continue;
        }

        let (mentions, aliases) = resolve_phrase_spans(text, &passage_tokens, &cand_tokens);
        if mentions.is_empty() || aliases.is_empty() {
            continue;
        }

        seen_canonicals.insert(canonical.clone());
        results.push(BenchmarkKeyphrase {
            canonical,
            label: aliases[0].clone(),
            aliases,
            mentions,
            score: item.score,
        });
        if results.len() >= limit {
            break;
        }
    }

    results
}

pub fn extract_keyphrases_legacy(text: &str) -> Vec<BenchmarkKeyphrase> {
    extract_keyphrases_legacy_n(text, DEFAULT_KEYPHRASE_LIMIT)
}

pub fn extract_keyphrases_legacy_n(text: &str, limit: usize) -> Vec<BenchmarkKeyphrase> {
    if limit == 0 {
        return Vec::new();
    }
    let stop = stopwords();
    let words: Vec<_> = text
        .unicode_word_indices()
        .map(|(start, word)| (start, word, word.to_lowercase()))
        .collect();
    let mut candidates: BTreeMap<String, Candidate> = BTreeMap::new();
    for length in 1..=3 {
        for window in words.windows(length) {
            if window.iter().any(|(_, word, canonical)| {
                canonical.chars().count() < 3
                    || stop.contains(canonical.as_str())
                    || !word.chars().any(char::is_alphabetic)
            }) {
                continue;
            }
            if window.windows(2).any(|pair| {
                text[pair[0].0 + pair[0].1.len()..pair[1].0]
                    .chars()
                    .any(|c| !c.is_whitespace() && c != '-')
            }) {
                continue;
            }
            let canonical = window
                .iter()
                .map(|(_, _, canonical)| canonical.as_str())
                .collect::<Vec<_>>()
                .join(" ");
            let start = window[0].0;
            let last = &window[length - 1];
            let end = last.0 + last.1.len();
            let surface = text[start..end]
                .split_whitespace()
                .collect::<Vec<_>>()
                .join(" ");
            let entry = candidates
                .entry(canonical)
                .or_insert_with(|| (surface.clone(), Vec::new(), Vec::new(), 0.0));
            if !surface.is_empty() && !entry.1.contains(&surface) {
                entry.1.push(surface);
            }
            entry.2.push((start as u32, end as u32));
            entry.3 = length as f64 + entry.2.len() as f64 * 2.0;
        }
    }
    let mut ranked: Vec<_> = candidates.into_iter().collect();
    ranked.sort_by(|a, b| b.1 .3.total_cmp(&a.1 .3).then_with(|| a.0.cmp(&b.0)));
    // Retain top keyphrases for search/mention UI; graph edge fan-out is independently bounded.
    ranked
        .into_iter()
        .take(limit)
        .map(
            |(canonical, (label, aliases, mentions, score))| BenchmarkKeyphrase {
                canonical,
                label,
                aliases,
                mentions,
                score,
            },
        )
        .collect()
}

pub fn resolve_spans_for_candidate(text: &str, candidate: &str) -> (Vec<(u32, u32)>, Vec<String>) {
    let cand_tokens: Vec<String> = candidate.unicode_words().map(str::to_lowercase).collect();
    if cand_tokens.is_empty() {
        return (Vec::new(), Vec::new());
    }
    let passage_tokens = tokenize_passage(text);
    resolve_phrase_spans(text, &passage_tokens, &cand_tokens)
}

pub fn domain_agnostic_stopwords() -> Vec<&'static str> {
    stopwords().iter().copied().collect()
}

fn tokenize_passage(text: &str) -> Vec<(usize, usize, &str, String)> {
    text.unicode_word_indices()
        .map(|(start, word)| (start, start + word.len(), word, word.to_lowercase()))
        .collect()
}

fn resolve_phrase_spans(
    text: &str,
    passage_tokens: &[(usize, usize, &str, String)],
    cand_tokens: &[String],
) -> (Vec<(u32, u32)>, Vec<String>) {
    let mut mentions = Vec::new();
    let mut aliases = Vec::new();
    let mut seen_aliases = BTreeSet::new();
    let n = cand_tokens.len();
    if n == 0 || passage_tokens.len() < n {
        return (mentions, aliases);
    }

    let mut idx = 0usize;
    while idx + n <= passage_tokens.len() {
        let window = &passage_tokens[idx..idx + n];
        let tokens_match = window
            .iter()
            .zip(cand_tokens.iter())
            .all(|((_, _, _, p_lower), c_lower)| p_lower == c_lower);
        let gaps_valid = tokens_match
            && window.windows(2).all(|pair| {
                let gap_start = pair[0].1;
                let gap_end = pair[1].0;
                gap_start <= gap_end
                    && text.is_char_boundary(gap_start)
                    && text.is_char_boundary(gap_end)
                    && text[gap_start..gap_end]
                        .chars()
                        .all(|c| c.is_whitespace() || c == '-')
            });
        if gaps_valid {
            let start = window[0].0;
            let end = window[n - 1].1;
            if start < end
                && end <= text.len()
                && text.is_char_boundary(start)
                && text.is_char_boundary(end)
            {
                let surface = text[start..end]
                    .split_whitespace()
                    .collect::<Vec<_>>()
                    .join(" ");
                if !surface.is_empty() && seen_aliases.insert(surface.clone()) {
                    aliases.push(surface);
                }
                mentions.push((start as u32, end as u32));
                idx += n;
                continue;
            }
        }
        idx += 1;
    }

    (mentions, aliases)
}

pub(crate) fn searchable_terms(query: &str) -> Vec<String> {
    let stop = stopwords();
    let mut seen = BTreeSet::new();
    query
        .unicode_words()
        .map(str::to_lowercase)
        .filter(|word| {
            word.chars().count() > 1 && !stop.contains(word.as_str()) && seen.insert(word.clone())
        })
        .take(16)
        .collect()
}

fn yake_stopwords() -> &'static StopWords {
    static YAKE_STOPWORDS: OnceLock<StopWords> = OnceLock::new();
    YAKE_STOPWORDS.get_or_init(|| {
        let mut sw = StopWords::predefined("en").unwrap_or_default();
        for &word in stopwords() {
            sw.insert(word.to_owned());
        }
        sw
    })
}

fn yake_config() -> &'static Config {
    static YAKE_CONFIG: OnceLock<Config> = OnceLock::new();
    YAKE_CONFIG.get_or_init(|| {
        let mut cfg = Config {
            ngrams: 3,
            window_size: 1,
            minimum_chars: 3,
            ..Config::default()
        };
        for ch in [';', '‘', '’', '“', '”', '—', '–', '…', '•', '·', '°', '§'] {
            cfg.punctuation.insert(ch);
        }
        cfg
    })
}

fn stopwords() -> &'static BTreeSet<&'static str> {
    static WORDS: OnceLock<BTreeSet<&'static str>> = OnceLock::new();
    WORDS.get_or_init(|| STOPWORDS.split_whitespace().collect())
}

const STOPWORDS: &str = "note notes term terms example examples figure figures table tables page chapter due occur occurs common a about above across after again against all also am an and any are around as at be because been before being below between both but by can cannot could did do does doing down during each either else enough especially even ever every few first for from further generally get give given had has have having here how however i if in into is it its itself just keep last least less like made make many may might more most much must my near need neither never next no nor not now of off often on once one only or other our out over own part per perhaps provide provides rather really said same second see several should since so some such than that the their them themselves then there these they thing this those through thus to too under until up upon use used using usually very was we well were what when where whether which while who whom whose why will with within without would yet you your yours arises supplies describes explained explains describe located contains include includes including refers called known causes associated";

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn keyphrase_mentions_point_to_exact_original_text() {
        let text =
            "The Radial Nerve arises from the posterior cord. Radial Nerve supplies the triceps.";
        let phrases = keyphrases(text);
        let radial = phrases
            .iter()
            .find(|p| p.canonical == "radial nerve")
            .unwrap();
        assert_eq!(radial.mentions.len(), 2);
        for (start, end) in &radial.mentions {
            assert_eq!(&text[*start as usize..*end as usize], "Radial Nerve");
        }
        assert!(!phrases.iter().any(|p| p.canonical.contains("from")));
    }

    #[test]
    fn retrieval_terms_do_not_treat_questions_as_fts_operators() {
        assert_eq!(
            searchable_terms("What is the radial nerve OR \"drop\"?"),
            vec!["radial", "nerve", "drop"]
        );
    }
}
