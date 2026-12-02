//! Deterministic, library-backed keyphrase and POS-filtered concept extraction.
use english_pos_tagger::Tagger;
use std::collections::{BTreeMap, BTreeSet};
use std::sync::OnceLock;
use unicode_segmentation::UnicodeSegmentation;
use wordnet_lemmatizer::{Lemmatizer, Pos};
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

pub(crate) struct SentencePosTokens {
    pub sent_start: usize,
    pub sent_end: usize,
    pub tokens: Vec<english_pos_tagger::Token>,
}

#[cfg(test)]
pub(crate) fn keyphrases(text: &str) -> Vec<Keyphrase> {
    keyphrases_with_pos(text).0
}

pub(crate) fn keyphrases_with_pos(text: &str) -> (Vec<Keyphrase>, Vec<SentencePosTokens>) {
    let (items, sentences) = extract_keyphrases_upgraded_n_with_pos(text, DEFAULT_KEYPHRASE_LIMIT);
    let phrases = items
        .into_iter()
        .map(|item| Keyphrase {
            canonical: item.canonical,
            label: item.label,
            aliases: item.aliases,
            mentions: item.mentions,
        })
        .collect();
    (phrases, sentences)
}

pub fn extract_keyphrases_upgraded(text: &str) -> Vec<BenchmarkKeyphrase> {
    extract_keyphrases_upgraded_n(text, DEFAULT_KEYPHRASE_LIMIT)
}

pub fn extract_keyphrases_upgraded_n(text: &str, limit: usize) -> Vec<BenchmarkKeyphrase> {
    extract_keyphrases_upgraded_n_with_pos(text, limit).0
}

fn extract_keyphrases_upgraded_n_with_pos(
    text: &str,
    limit: usize,
) -> (Vec<BenchmarkKeyphrase>, Vec<SentencePosTokens>) {
    if limit == 0 || text.trim().is_empty() || text.split_whitespace().count() < 4 {
        return (Vec::new(), Vec::new());
    }

    let passage_tokens = tokenize_passage(text);
    let stop = stopwords();
    let (pos_by_word, tagged_sentences) = pos_tags_for_passage_with_sentences(text);
    let mut passage_sw = yake_stopwords().clone();
    for (word, tags) in &pos_by_word {
        // Any word that acts solely as a finite/non-gerund verb, modal, preposition,
        // conjunction, determiner, pronoun, or adverb in this passage acts as a phrase boundary.
        let is_non_nominal = tags.iter().all(|tag| is_boundary_pos(tag));
        if is_non_nominal {
            passage_sw.insert(word.clone());
        }
    }

    let has_valid_content = passage_tokens.iter().any(|(_, _, word, lower)| {
        word.chars().any(char::is_alphabetic)
            && lower.chars().count() >= 3
            && !stop.contains(lower.as_str())
    });
    if !has_valid_content {
        return (Vec::new(), tagged_sentences);
    }

    let candidate_budget = limit.max(DEFAULT_KEYPHRASE_LIMIT).saturating_mul(4).max(48);
    let mut finite_items: Vec<_> =
        yake_rust::get_n_best(candidate_budget, text, &passage_sw, yake_config())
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

        // Reject candidates containing non-nominal boundary tokens or lacking any nominal head.
        if !has_nominal_pos(&cand_tokens, &pos_by_word) {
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
        if results.len() >= limit.saturating_mul(3) {
            break;
        }
    }

    // Structural acronym/abbreviation pairing (domain-agnostic)
    let acronym_pairs = extract_acronym_pairs(text, &passage_tokens);
    let mut paired_acronyms = BTreeSet::new();
    for (full_canonical, full_label, acronym_lower, acronym_mentions) in acronym_pairs {
        paired_acronyms.insert(acronym_lower.clone());
        if let Some(existing) = results
            .iter_mut()
            .find(|item| item.canonical == full_canonical)
        {
            if !existing
                .aliases
                .iter()
                .any(|a| a.eq_ignore_ascii_case(&acronym_lower))
            {
                existing.aliases.push(acronym_lower);
            }
            for span in acronym_mentions {
                if !existing.mentions.contains(&span) {
                    existing.mentions.push(span);
                }
            }
            existing.mentions.sort_unstable();
        } else if !seen_canonicals.contains(&full_canonical) {
            let full_tokens: Vec<String> = full_canonical
                .split_whitespace()
                .map(str::to_string)
                .collect();
            let (mut mentions, mut aliases) =
                resolve_phrase_spans(text, &passage_tokens, &full_tokens);
            for span in acronym_mentions {
                if !mentions.contains(&span) {
                    mentions.push(span);
                }
            }
            mentions.sort_unstable();
            if !aliases
                .iter()
                .any(|a| a.eq_ignore_ascii_case(&acronym_lower))
            {
                aliases.push(acronym_lower);
            }
            if !mentions.is_empty() {
                seen_canonicals.insert(full_canonical.clone());
                results.push(BenchmarkKeyphrase {
                    canonical: full_canonical,
                    label: full_label,
                    aliases,
                    mentions,
                    score: 0.05,
                });
            }
        }
    }

    // Remove standalone acronym concepts that were paired with their expanded full phrase
    results.retain(|item| !paired_acronyms.contains(&item.canonical));

    // Sub-phrase subsumption: drop shorter fragments whose mentions are all contained in a longer phrase
    let snapshot: Vec<(String, Vec<(u32, u32)>)> = results
        .iter()
        .map(|item| (item.canonical.clone(), item.mentions.clone()))
        .collect();
    results.retain(|item| {
        let word_len = item.canonical.split_whitespace().count();
        let all_contained = item.mentions.iter().all(|(s, e)| {
            snapshot.iter().any(|(other_canon, other_mentions)| {
                other_canon != &item.canonical
                    && other_canon.split_whitespace().count() > word_len
                    && other_mentions.iter().any(|(os, oe)| *os <= *s && *e <= *oe)
            })
        });
        !all_contained
    });

    results.truncate(limit);
    (results, tagged_sentences)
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

pub(crate) fn is_searchable_token(lower_word: &str) -> bool {
    lower_word.chars().count() > 1 && !stopwords().contains(lower_word)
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

pub(crate) fn pos_tagger() -> &'static Tagger {
    static TAGGER: OnceLock<Tagger> = OnceLock::new();
    TAGGER.get_or_init(Tagger::new)
}

pub(crate) fn wordnet_lemmatizer() -> &'static Lemmatizer {
    static LEMMATIZER: OnceLock<Lemmatizer> = OnceLock::new();
    LEMMATIZER.get_or_init(Lemmatizer::embedded)
}

pub(crate) fn tag_sentence_disambiguated(sentence: &str) -> Vec<english_pos_tagger::Token> {
    let mut tokens = pos_tagger().tag_sentence(sentence);
    let wn = wordnet_lemmatizer();

    // 0. Correct unknown-word Brill VBP/VB guesses when WordNet classifies the token
    //    strictly as a noun (never a verb), e.g. "causes gait(VBP->NN) ataxia".
    for tok in &mut tokens {
        let is_bare_verb_guess = matches!(tok.pos.as_deref(), Some("VBP" | "VB"));
        let is_primary_aux = matches!(tok.lemma.as_deref(), Some("be" | "do" | "have"));
        if is_bare_verb_guess && !is_primary_aux {
            let lower = tok.value.to_lowercase();
            if wn.morphy(&lower, Pos::Verb).is_none() && wn.morphy(&lower, Pos::Noun).is_some() {
                tok.pos = Some("NN".to_string());
                tok.lemma = wn.morphy(&lower, Pos::Noun);
            }
        }
    }

    // 1. Auxiliary + optional adverbs (`RB`) + ambiguous base-form noun (`NN`) -> bare infinitive `VB`
    //    (e.g. "does not directly control ...", "may cause ...", "can inhibit ...").
    for idx in 0..tokens.len() {
        let is_aux = tokens[idx].pos.as_deref() == Some("MD")
            || matches!(tokens[idx].lemma.as_deref(), Some("do" | "does" | "did"))
            || matches!(
                tokens[idx].value.to_lowercase().as_str(),
                "do" | "does" | "did"
            );
        if !is_aux {
            continue;
        }
        let mut cursor = idx + 1;
        while cursor < tokens.len()
            && tokens[cursor]
                .pos
                .as_deref()
                .is_some_and(|p| p == "RB" || p == "RBR" || p == "RBS")
        {
            cursor += 1;
        }
        let followed_by_obj = tokens.get(cursor + 1).is_some_and(|next| {
            next.pos.as_deref().is_some_and(|p| {
                p.starts_with("NN") || p.starts_with("JJ") || matches!(p, "DT" | "PRP" | "IN")
            })
        });
        if let Some(target) = tokens.get_mut(cursor) {
            let cur_pos = target.pos.as_deref().unwrap_or("");
            let lower = target.value.to_lowercase();
            if matches!(cur_pos, "NN" | "NNS" | "JJ") && followed_by_obj {
                if let Some(v_lemma) = wn.morphy(&lower, Pos::Verb) {
                    target.pos = Some("VB".to_string());
                    target.lemma = Some(v_lemma);
                }
            }
        }
    }

    let has_finite_verb = tokens
        .iter()
        .any(|t| matches!(t.pos.as_deref(), Some("VB" | "VBD" | "VBP" | "VBZ" | "MD")));
    if !has_finite_verb {
        // 2. If a clause/sentence still has no tagged finite verb, disambiguate a candidate
        //    plural-looking or -ed/-s token (NNS/JJ/NN) that is a valid WordNet verb and follows a nominal token.
        for idx in 1..tokens.len() {
            let prev_is_noun = tokens[idx - 1]
                .pos
                .as_deref()
                .is_some_and(|p| p.starts_with("NN") || matches!(p, "PRP" | "DT"));
            let cur_pos = tokens[idx].pos.as_deref().unwrap_or("");
            let lower = tokens[idx].value.to_lowercase();
            let looks_inflected_verb = (cur_pos == "NNS" && lower.ends_with('s'))
                || (matches!(cur_pos, "NN" | "JJ")
                    && (lower.ends_with("ed") || lower.ends_with("es")));
            let followed_by_nominal = tokens.get(idx + 1).is_some_and(|next| {
                next.pos.as_deref().is_some_and(|p| {
                    p.starts_with("NN")
                        || p.starts_with("JJ")
                        || matches!(p, "DT" | "PRP" | "PRP$" | "IN" | "VBG" | "RB")
                })
            });
            if prev_is_noun && looks_inflected_verb && followed_by_nominal {
                if let Some(v_lemma) = wn.morphy(&lower, Pos::Verb) {
                    tokens[idx].pos = Some(if lower.ends_with("ed") {
                        "VBD".to_string()
                    } else {
                        "VBZ".to_string()
                    });
                    tokens[idx].lemma = Some(v_lemma);
                    break;
                }
            }
        }
    }
    tokens
}

fn pos_tags_for_passage_with_sentences(
    text: &str,
) -> (BTreeMap<String, Vec<String>>, Vec<SentencePosTokens>) {
    let mut map: BTreeMap<String, Vec<String>> = BTreeMap::new();
    let mut sentences = Vec::new();
    for (sent_start, sentence) in text.split_sentence_bound_indices() {
        let trimmed = sentence.trim();
        if trimmed.is_empty() {
            continue;
        }
        let tokens = tag_sentence_disambiguated(trimmed);
        for tok in &tokens {
            if let Some(pos) = &tok.pos {
                map.entry(tok.value.to_lowercase())
                    .or_default()
                    .push(pos.clone());
            }
        }
        sentences.push(SentencePosTokens {
            sent_start,
            sent_end: sent_start + sentence.len(),
            tokens,
        });
    }
    (map, sentences)
}

fn is_boundary_pos(tag: &str) -> bool {
    matches!(
        tag,
        "VB" | "VBD"
            | "VBP"
            | "VBZ"
            | "MD"
            | "IN"
            | "CC"
            | "DT"
            | "PDT"
            | "PRP"
            | "PRP$"
            | "WDT"
            | "WP"
            | "WP$"
            | "WRB"
            | "RB"
            | "RBR"
            | "RBS"
            | "TO"
            | "RP"
            | "EX"
    )
}

fn has_nominal_pos(cand_tokens: &[String], pos_by_word: &BTreeMap<String, Vec<String>>) -> bool {
    let no_boundary = cand_tokens.iter().all(|tok| {
        pos_by_word
            .get(tok)
            .is_none_or(|tags| !tags.iter().all(|t| is_boundary_pos(t)))
    });
    let has_head = cand_tokens.iter().any(|tok| match pos_by_word.get(tok) {
        Some(tags) => tags.iter().any(|tag| {
            tag.starts_with("NN") || tag.starts_with("JJ") || tag == "VBG" || tag == "CD"
        }),
        None => true,
    });
    no_boundary && has_head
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
            remove_duplicates: false,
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
    WORDS.get_or_init(|| {
        stop_words::get(stop_words::Language::English)
            .iter()
            .copied()
            .collect()
    })
}

#[derive(Debug, Clone, PartialEq)]
pub(crate) struct SemanticCandidate {
    pub subject_canonical: String,
    pub predicate: String,
    pub object_canonical: String,
    pub negated: bool,
    pub modality: String,
    pub condition_text: String,
    pub sentence_quote: String,
    pub quote_start: u32,
    pub quote_end: u32,
    pub clause_start: u32,
    pub passive_normalized: bool,
}

type AcronymPair = (String, String, String, Vec<(u32, u32)>);

/// Detects structural `<Full Phrase> (<ACRONYM>)` pairs in text without hardcoded domain dictionaries.
fn extract_acronym_pairs(
    text: &str,
    passage_tokens: &[(usize, usize, &str, String)],
) -> Vec<AcronymPair> {
    let mut pairs = Vec::new();
    let mut idx = 0;
    let bytes = text.as_bytes();
    while idx < bytes.len() {
        if bytes[idx] == b'(' {
            if let Some(close_rel) = text[idx + 1..].find(')') {
                if (2..=8).contains(&close_rel) {
                    let inner = text[idx + 1..idx + 1 + close_rel].trim();
                    if inner.len() >= 2
                        && inner.len() <= 6
                        && inner
                            .chars()
                            .all(|c| c.is_ascii_uppercase() || c.is_ascii_digit())
                        && inner.chars().any(|c| c.is_ascii_uppercase())
                    {
                        let acronym_chars: Vec<char> =
                            inner.chars().filter(|c| c.is_ascii_uppercase()).collect();
                        let preceding: Vec<_> = passage_tokens
                            .iter()
                            .filter(|(_, end, _, _)| *end <= idx)
                            .collect();
                        if preceding.len() >= acronym_chars.len() {
                            let window_len = acronym_chars.len().min(6);
                            // Check exact tail match or skipping minor connector words
                            let mut matched_words = Vec::new();
                            let mut char_idx = acronym_chars.len();
                            for tok in preceding.iter().rev().take(window_len + 2) {
                                if char_idx == 0 {
                                    break;
                                }
                                let lower = tok.3.as_str();
                                if matches!(lower, "of" | "and" | "the" | "in" | "for" | "to") {
                                    matched_words.push(*tok);
                                    continue;
                                }
                                let first_ch = tok.2.chars().next().map(|c| c.to_ascii_uppercase());
                                if first_ch == Some(acronym_chars[char_idx - 1]) {
                                    matched_words.push(*tok);
                                    char_idx -= 1;
                                } else {
                                    break;
                                }
                            }
                            if char_idx == 0 && matched_words.len() >= 2 {
                                matched_words.reverse();
                                // Trim leading connector words
                                while let Some(first) = matched_words.first() {
                                    if matches!(
                                        first.3.as_str(),
                                        "of" | "and" | "the" | "in" | "for" | "to"
                                    ) {
                                        matched_words.remove(0);
                                    } else {
                                        break;
                                    }
                                }
                                if matched_words.len() >= 2 {
                                    let start = matched_words.first().unwrap().0;
                                    let end = matched_words.last().unwrap().1;
                                    let full_label = text[start..end]
                                        .split_whitespace()
                                        .collect::<Vec<_>>()
                                        .join(" ");
                                    let full_canonical = full_label.to_lowercase();
                                    let acronym_lower = inner.to_lowercase();
                                    let acronym_mentions: Vec<(u32, u32)> = passage_tokens
                                        .iter()
                                        .filter(|(_, _, word, _)| *word == inner)
                                        .map(|(s, e, _, _)| (*s as u32, *e as u32))
                                        .collect();
                                    pairs.push((
                                        full_canonical,
                                        full_label,
                                        acronym_lower,
                                        acronym_mentions,
                                    ));
                                }
                            }
                        }
                    }
                }
            }
        }
        idx += 1;
    }
    pairs
}

pub(crate) fn extract_semantic_candidates_cached(
    text: &str,
    concepts: &[Keyphrase],
    predicates: &[crate::clause_extraction::CanonicalPredicate],
    sentences: &[SentencePosTokens],
) -> Vec<SemanticCandidate> {
    crate::clause_extraction::extract_clause_candidates_cached(
        text, concepts, predicates, sentences,
    )
}

/// Computes a WordNet-morphy lemmatized key for equivalence linking
/// without mutating the concept's observed canonical name or label.
pub(crate) fn morphological_key(phrase: &str) -> String {
    let lemmatizer = wordnet_lemmatizer();
    phrase
        .split(|c: char| !c.is_alphanumeric())
        .filter(|tok| !tok.is_empty())
        .map(|tok| {
            let lower = tok.to_lowercase();
            lemmatizer.lemmatize(&lower, Pos::Noun)
        })
        .collect::<Vec<_>>()
        .join(" ")
}

pub(crate) fn lemmatize_verb(word: &str) -> String {
    let lower = word.to_lowercase();
    let wn = wordnet_lemmatizer().lemmatize(&lower, Pos::Verb);
    if wn != lower {
        return wn;
    }
    let tagged = pos_tagger().tag_sentence(&lower);
    tagged
        .first()
        .and_then(|t| t.lemma.as_deref())
        .map(str::to_lowercase)
        .unwrap_or(lower)
}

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
