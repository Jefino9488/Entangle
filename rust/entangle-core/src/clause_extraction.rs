//! POS-tagged, WordNet-lemmatized, clause-level relation extraction.
//!
//! Uses `english_pos_tagger` (Penn Treebank POS + Brill contextual rules) and
//! `wordnet_lemmatizer` (Princeton WordNet morphy) to segment sentences into clauses,
//! isolate negation and modality per clause, normalize passive voice, and match
//! predicates against data-driven `domain_profiles` and `predicate_rules` in SQLite.
use crate::concept_extraction::{
    lemmatize_verb, tag_sentence_disambiguated, wordnet_lemmatizer, Keyphrase, SemanticCandidate,
    SentencePosTokens,
};
use crate::models::PredicateRule;
use rust_stemmers::{Algorithm, Stemmer};
use std::sync::OnceLock;
use unicode_segmentation::UnicodeSegmentation;
use wordnet_lemmatizer::Pos;

fn english_stemmer() -> &'static Stemmer {
    static STEMMER: OnceLock<Stemmer> = OnceLock::new();
    STEMMER.get_or_init(|| Stemmer::create(Algorithm::English))
}

#[derive(Debug, Clone)]
struct TaggedSpan {
    start: usize,
    end: usize,
    lower: String,
    pos: String,
    lemma: String,
}

#[derive(Debug, Clone)]
struct ClauseSpan {
    start: usize,
    end: usize,
}

#[derive(Debug, Clone)]
pub(crate) struct CanonicalPredicate {
    lemma_tokens: Vec<String>,
    stem_tokens: Vec<String>,
    canonical: String,
}

pub(crate) fn precompute_predicates(
    relation_vocab: &[String],
    predicate_rules: &[PredicateRule],
) -> Vec<CanonicalPredicate> {
    build_canonical_predicates(relation_vocab, predicate_rules)
}

pub(crate) fn extract_clause_candidates_cached(
    text: &str,
    concepts: &[Keyphrase],
    predicates: &[CanonicalPredicate],
    cached_sentences: &[SentencePosTokens],
) -> Vec<SemanticCandidate> {
    if concepts.len() < 2 || predicates.is_empty() {
        return Vec::new();
    }

    let mut out = Vec::new();

    if !cached_sentences.is_empty() {
        for cached in cached_sentences {
            let sentence = &text[cached.sent_start..cached.sent_end];
            if sentence.split_whitespace().count() < 4 {
                continue;
            }
            let tagged = tag_with_offsets_from_tokens(
                text,
                cached.sent_start,
                cached.sent_end,
                &cached.tokens,
            );
            process_sentence_clauses(
                text,
                cached.sent_start,
                cached.sent_end,
                concepts,
                predicates,
                &tagged,
                &mut out,
            );
        }
        return out;
    }

    for (sentence_start, sentence) in text.split_sentence_bound_indices() {
        let trimmed_sent = sentence.trim();
        if trimmed_sent.split_whitespace().count() < 4 {
            continue;
        }
        let sent_end = sentence_start + sentence.len();
        let tokens = tag_sentence_disambiguated(&text[sentence_start..sent_end]);
        let tagged = tag_with_offsets_from_tokens(text, sentence_start, sent_end, &tokens);
        process_sentence_clauses(
            text,
            sentence_start,
            sent_end,
            concepts,
            predicates,
            &tagged,
            &mut out,
        );
    }

    out
}

fn process_sentence_clauses(
    text: &str,
    sentence_start: usize,
    sent_end: usize,
    concepts: &[Keyphrase],
    predicates: &[CanonicalPredicate],
    tagged: &[TaggedSpan],
    out: &mut Vec<SemanticCandidate>,
) {
    let condition = sentence_condition(text, sentence_start, sent_end, tagged);
    let (start, end) = condition
        .as_ref()
        .map_or((sentence_start, sent_end), |(main, _)| {
            (main.start, main.end)
        });
    let first_token = tagged.partition_point(|token| token.start < start);
    let past_last_token = tagged.partition_point(|token| token.end <= end);
    let tagged = &tagged[first_token..past_last_token.max(first_token)];
    let clauses = split_sentence_into_clauses(text, start, end, tagged);
    let mut prev_clause_subject: Option<(&Keyphrase, usize)> = None;

    for clause in clauses {
        let raw_clause = &text[clause.start..clause.end];
        if raw_clause.split_whitespace().count() < 3 {
            continue;
        }
        let leading_ws = raw_clause.len() - raw_clause.trim_start().len();
        let trailing_ws = raw_clause.len() - raw_clause.trim_end().len();
        let quote_start = clause.start + leading_ws;
        let quote_end = clause.end - trailing_ws;
        if quote_start >= quote_end {
            continue;
        }
        let clause_quote = &text[quote_start..quote_end];
        let clause_tokens: Vec<&TaggedSpan> = tagged
            .iter()
            .filter(|t| t.start >= clause.start && t.end <= clause.end)
            .collect();

        let mut present: Vec<(usize, usize, &Keyphrase)> = concepts
            .iter()
            .flat_map(|concept| {
                concept
                    .mentions
                    .iter()
                    .map(move |&(s, e)| (s as usize, e as usize, concept))
            })
            .filter(|(s, e, _)| *s >= clause.start && *e <= clause.end)
            .collect();
        present.sort_by_key(|(s, e, _)| (*s, std::cmp::Reverse(*e)));

        let mut deduped: Vec<(usize, usize, &Keyphrase)> = Vec::with_capacity(present.len());
        for item in present {
            if let Some(last) = deduped.last() {
                if item.0 < last.1 {
                    continue;
                }
            }
            deduped.push(item);
        }

        // Carry over a subject only for an explicit personal pronoun before the predicate
        // (e.g. "... , but it coordinates voluntary movement"), bind it to previous clause subject.
        let mut evidence_start = quote_start;
        if let Some((prev_subj, antecedent_start)) = prev_clause_subject.take() {
            if let Some((pron_start, pron_end)) = leading_anaphora_token(&clause_tokens) {
                let has_mention_before_pron =
                    deduped.first().is_some_and(|(s, _, _)| *s <= pron_end);
                if !has_mention_before_pron && !deduped.is_empty() {
                    deduped.insert(0, (pron_start, pron_end, prev_subj));
                    evidence_start = antecedent_start;
                }
            }
        }
        if deduped.len() < 2 {
            continue;
        }

        let (clause_modality, condition_text) = if let Some((_, condition_text)) = &condition {
            ("conditional".to_owned(), (*condition_text).to_owned())
        } else {
            detect_clause_modality(clause_quote, &clause_tokens)
        };
        let (evidence_start, evidence_end) = if condition.is_some() {
            let sentence = &text[sentence_start..sent_end];
            (
                sent_end - sentence.trim_start().len(),
                sentence_start + sentence.trim_end().len(),
            )
        } else {
            (evidence_start, quote_end)
        };
        let mut seen_pairs: Vec<(String, String, String)> = Vec::new();

        for i in 0..deduped.len() - 1 {
            let (s_start, s_end, subj_cand) = deduped[i];
            for j in (i + 1)..deduped.len() {
                let (o_start, _, obj_cand) = deduped[j];
                if subj_cand.canonical == obj_cand.canonical || s_end >= o_start {
                    continue;
                }
                let between_tokens: Vec<&TaggedSpan> = tagged
                    .iter()
                    .filter(|t| t.start >= s_end && t.end <= o_start && !is_punct_tag(&t.pos))
                    .collect();
                if between_tokens.len() > 16 {
                    break;
                }

                // Support coordinated objects ("X causes Y and Z") OR bridging through a nominalized
                // predicate phrase (e.g. "X contributes to [the coordination of] Y").
                let span_tokens: Vec<&TaggedSpan> = if j > i + 1 {
                    let (_, prev_obj_end, prev_obj) = deduped[j - 1];
                    let coord_tokens: Vec<&TaggedSpan> = tagged
                        .iter()
                        .filter(|t| {
                            t.start >= prev_obj_end && t.end <= o_start && !is_punct_tag(&t.pos)
                        })
                        .collect();
                    let gap = text[prev_obj_end..o_start].trim();
                    let is_coord =
                        gap == "," || (coord_tokens.len() == 1 && coord_tokens[0].pos == "CC");
                    let prev_is_nominal_pred =
                        is_nominal_predicate_concept(&prev_obj.canonical, predicates)
                            && coord_tokens.first().is_some_and(|t| t.pos == "IN");
                    if prev_is_nominal_pred {
                        between_tokens
                    } else if is_coord {
                        let first_obj_start = deduped[i + 1].0;
                        tagged
                            .iter()
                            .filter(|t| {
                                t.start >= s_end
                                    && t.end <= first_obj_start
                                    && !is_punct_tag(&t.pos)
                            })
                            .collect()
                    } else {
                        break;
                    }
                } else {
                    between_tokens
                };

                if let Some((pred, passive, negated)) =
                    match_predicate_pos(&clause_tokens, s_start, &span_tokens, predicates)
                {
                    if i == 0 {
                        prev_clause_subject = Some((subj_cand, evidence_start));
                    }
                    let (final_subj, final_obj) = if passive {
                        (&obj_cand.canonical, &subj_cand.canonical)
                    } else {
                        (&subj_cand.canonical, &obj_cand.canonical)
                    };
                    let key = (final_subj.clone(), pred.clone(), final_obj.clone());
                    if !seen_pairs.contains(&key) {
                        seen_pairs.push(key);
                        out.push(SemanticCandidate {
                            subject_canonical: final_subj.clone(),
                            predicate: pred,
                            object_canonical: final_obj.clone(),
                            negated,
                            modality: clause_modality.clone(),
                            condition_text: condition_text.clone(),
                            sentence_quote: text[evidence_start..evidence_end].to_string(),
                            quote_start: evidence_start as u32,
                            quote_end: evidence_end as u32,
                            clause_start: quote_start as u32,
                            passive_normalized: passive,
                        });
                    }
                }
            }
        }
    }
}

fn sentence_condition<'a>(
    text: &'a str,
    start: usize,
    end: usize,
    tagged: &[TaggedSpan],
) -> Option<(ClauseSpan, &'a str)> {
    let is_conditional =
        |token: &TaggedSpan| matches!(token.lower.as_str(), "if" | "unless" | "provided" | "when");
    let first = tagged.iter().find(|token| !is_punct_tag(&token.pos))?;
    if is_conditional(first) {
        let comma = tagged.iter().find(|token| token.lower == ",")?;
        let main = ClauseSpan {
            start: comma.end,
            end,
        };
        return Some((main, text.get(first.start..comma.start)?.trim()));
    }
    let mut seen_verb = false;
    let marker = tagged.iter().enumerate().find_map(|(i, token)| {
        let preceded_by_verb = seen_verb;
        seen_verb |= token.pos.starts_with("VB");
        let scoped_under = token.lower == "under"
            && tagged[i + 1..].iter().take(6).any(|t| {
                matches!(
                    t.lower.as_str(),
                    "condition" | "conditions" | "circumstances"
                )
            });
        (preceded_by_verb && (is_conditional(token) || scoped_under)).then_some(token)
    })?;
    let main = ClauseSpan {
        start,
        end: marker.start,
    };
    Some((
        main,
        text.get(marker.start..end)?.trim().trim_end_matches('.'),
    ))
}

fn tag_with_offsets_from_tokens(
    text: &str,
    sent_start: usize,
    sent_end: usize,
    tokens: &[english_pos_tagger::Token],
) -> Vec<TaggedSpan> {
    let sentence = &text[sent_start..sent_end];
    let wn = wordnet_lemmatizer();
    let mut out = Vec::with_capacity(tokens.len());
    let mut cursor = 0usize;

    for tok in tokens {
        let val = tok.value.as_str();
        if val.is_empty() {
            continue;
        }
        let Some(rel) = sentence[cursor..].find(val) else {
            continue;
        };
        let abs_start = sent_start + cursor + rel;
        let abs_end = (abs_start + val.len()).min(sent_end);
        cursor = (cursor + rel + val.len()).min(sentence.len());

        let lower = val.to_lowercase();
        let pos = tok.pos.clone().unwrap_or_default();
        let raw_lemma = tok
            .lemma
            .as_deref()
            .map(str::to_lowercase)
            .unwrap_or_else(|| lower.clone());
        let lemma = if pos.starts_with("VB") {
            let w = wn.lemmatize(&lower, Pos::Verb);
            if w != lower {
                w
            } else {
                raw_lemma
            }
        } else if pos.starts_with("NN") {
            let w = wn.lemmatize(&lower, Pos::Noun);
            if w != lower {
                w
            } else {
                raw_lemma
            }
        } else {
            raw_lemma
        };

        out.push(TaggedSpan {
            start: abs_start,
            end: abs_end,
            lower,
            pos,
            lemma,
        });
    }
    out
}

fn is_punct_tag(pos: &str) -> bool {
    matches!(
        pos,
        "." | "," | ":" | "(" | ")" | "``" | "''" | "-LRB-" | "-RRB-"
    )
}

fn split_sentence_into_clauses(
    text: &str,
    start: usize,
    end: usize,
    tagged: &[TaggedSpan],
) -> Vec<ClauseSpan> {
    let mut split_points: Vec<usize> = Vec::new();

    // 1. Structural punctuation delimiters (`;`, `—`, `–`)
    for (idx, ch) in text[start..end].char_indices() {
        if ch == ';'
            || (matches!(ch, '—' | '–')
                && (text[start..start + idx].ends_with(char::is_whitespace)
                    || text[start + idx + ch.len_utf8()..end].starts_with(char::is_whitespace)))
        {
            split_points.push(start + idx + ch.len_utf8());
        }
    }

    // 2. POS-driven comma + conjunction/subordinator/relative splits, and unpunctuated finite-clause splits
    for i in 0..tagged.len() {
        let tok = &tagged[i];
        if tok.lower == "," {
            if let Some(next) = tagged.get(i + 1) {
                let begins_pronoun_clause = matches!(next.pos.as_str(), "PRP" | "RB")
                    && leading_anaphora_token(&tagged[i + 1..].iter().take(5).collect::<Vec<_>>())
                        .is_some();
                let is_clause_intro = begins_pronoun_clause
                    || matches!(next.pos.as_str(), "CC" | "IN" | "WDT" | "WP" | "WRB")
                    || (next.pos == "RB" && next.lemma == "not");
                if is_clause_intro {
                    // For `, and ...`, only split if RHS contains a verb/modal/negation
                    if next.pos == "CC" && matches!(next.lower.as_str(), "and" | "or") {
                        let rhs_has_verb = tagged[i + 1..]
                            .iter()
                            .take(6)
                            .any(|t| t.pos.starts_with("VB") || t.pos == "MD" || t.lemma == "not");
                        if rhs_has_verb {
                            split_points.push(tok.end);
                        }
                    } else {
                        split_points.push(tok.end);
                    }
                }
            }
        } else if matches!(tok.pos.as_str(), "CC" | "IN") && i > 1 {
            // Split unpunctuated coordinating/subordinating boundary when BOTH sides have finite/modal predicates
            let lhs_has_verb = tagged[..i]
                .iter()
                .any(|t| t.pos.starts_with("VB") || t.pos == "MD");
            let rhs_has_verb_or_neg = tagged[i + 1..]
                .iter()
                .take(5)
                .any(|t| t.pos.starts_with("VB") || t.pos == "MD" || t.lemma == "not");
            let is_prep_in_phrase = tok.pos == "IN"
                && tagged.get(i + 1).is_some_and(|n| {
                    matches!(n.pos.as_str(), "DT" | "NN" | "NNS" | "NNP" | "JJ" | "VBG")
                })
                && !tagged[i + 1..]
                    .iter()
                    .take(5)
                    .any(|t| t.pos == "MD" || matches!(t.pos.as_str(), "VBZ" | "VBP" | "VBD"));
            if lhs_has_verb && rhs_has_verb_or_neg && !is_prep_in_phrase {
                split_points.push(tok.start);
            }
        }
    }

    split_points.sort_unstable();
    split_points.dedup();

    let mut clauses = Vec::new();
    let mut cursor = start;
    for pt in split_points {
        if pt > cursor
            && pt < end
            && text.is_char_boundary(pt)
            && text[cursor..pt].split_whitespace().count() >= 2
        {
            clauses.push(ClauseSpan {
                start: cursor,
                end: pt,
            });
            cursor = pt;
        }
    }
    if cursor < end {
        clauses.push(ClauseSpan { start: cursor, end });
    }
    if clauses.is_empty() {
        clauses.push(ClauseSpan { start, end });
    }
    clauses
}

fn leading_anaphora_token(clause_tokens: &[&TaggedSpan]) -> Option<(usize, usize)> {
    let mut iter = clause_tokens.iter().filter(|t| !is_punct_tag(&t.pos));
    let first = iter.next()?;
    let candidate = if matches!(first.pos.as_str(), "CC" | "IN" | "RB") {
        iter.next()?
    } else {
        first
    };
    let next = iter.find(|token| token.pos != "RB");
    if candidate.pos == "PRP"
        && matches!(candidate.lower.as_str(), "it" | "they")
        && next.is_some_and(|token| token.pos.starts_with("VB") || token.pos == "MD")
    {
        Some((candidate.start, candidate.end))
    } else {
        None
    }
}

fn detect_clause_modality(clause_quote: &str, clause_tokens: &[&TaggedSpan]) -> (String, String) {
    // Check subordinating conditional clause (`IN` at start or before a comma, like `if`/`unless`)
    if let Some(first_word) = clause_tokens.iter().find(|t| !is_punct_tag(&t.pos)) {
        if first_word.pos == "IN"
            && matches!(first_word.lower.as_str(), "if" | "unless" | "provided")
        {
            let cond: String = clause_quote.trim().chars().take(120).collect();
            return ("conditional".to_string(), cond);
        }
    }

    // Penn Treebank tag `MD` identifies modal auxiliaries (`may`, `might`, `could`, `can`, `would`, `should`, `must`)
    let has_modal = clause_tokens.iter().any(|t| t.pos == "MD");
    if has_modal {
        let strong_modal = clause_tokens
            .iter()
            .any(|t| t.pos == "MD" && matches!(t.lower.as_str(), "will" | "must" | "shall"));
        if !strong_modal {
            return ("possible".to_string(), String::new());
        }
    }

    // Epistemic adverbs (`RB`) modifying the predicate (excluding negation adverbs)
    let has_epistemic_rb = clause_tokens.iter().any(|t| {
        t.pos == "RB"
            && t.lemma != "not"
            && t.lemma != "never"
            && matches!(
                t.lower.as_str(),
                "likely" | "often" | "usually" | "typically" | "frequently" | "probably"
            )
    });
    if has_epistemic_rb {
        return ("probable".to_string(), String::new());
    }
    if clause_tokens.iter().any(|t| {
        t.pos == "RB" && matches!(t.lower.as_str(), "possibly" | "potentially" | "sometimes")
    }) {
        return ("possible".to_string(), String::new());
    }

    ("asserted".to_string(), String::new())
}

fn match_predicate_pos(
    clause_tokens: &[&TaggedSpan],
    subj_start: usize,
    between_tokens: &[&TaggedSpan],
    predicates: &[CanonicalPredicate],
) -> Option<(String, bool, bool)> {
    if !between_tokens
        .iter()
        .any(|t| t.pos.starts_with("VB") || t.pos == "MD")
    {
        return None;
    }
    // Check negation in immediate pre-subject determiner (`no`, `neither`, `without`) or between-span
    let pre_neg = clause_tokens
        .iter()
        .rfind(|t| t.end <= subj_start && !is_punct_tag(&t.pos))
        .is_some_and(|t| is_negation_token(t, None));
    let between_neg = between_tokens
        .iter()
        .enumerate()
        .any(|(idx, t)| is_negation_token(t, between_tokens.get(idx + 1).copied()));
    let negated = pre_neg || between_neg;

    // 1. Structural passive detection using POS tags:
    //    `be` (lemma) + ... + participle + IN("by")  OR  VBN + IN("by")
    if let Some(in_idx) = between_tokens
        .iter()
        .position(|t| t.pos == "IN" && t.lower == "by")
    {
        let before_in = &between_tokens[..in_idx];
        let has_be_aux = before_in.iter().any(|t| t.lemma == "be");
        let has_vbn = before_in.iter().any(|t| t.pos == "VBN" || t.pos == "VBD");
        if (has_be_aux && has_vbn) || before_in.last().is_some_and(|t| t.pos == "VBN") {
            if let Some(canon) = match_tokens_to_predicates(before_in, predicates) {
                return Some((canon, true, negated));
            }
        }
    }

    // 2. Active / nominalized match via lemmas and surface words
    if let Some(canon) = match_tokens_to_predicates(between_tokens, predicates) {
        return Some((canon, false, negated));
    }

    None
}

fn is_negation_token(tok: &TaggedSpan, next: Option<&TaggedSpan>) -> bool {
    if tok.lemma == "not" && next.is_some_and(|n| n.lower == "only") {
        return false;
    }
    matches!(
        tok.lemma.as_str(),
        "not" | "no" | "never" | "without" | "neither" | "nor"
    ) || matches!(
        tok.lower.as_str(),
        "cannot" | "lacks" | "lack" | "fails" | "failed" | "unable"
    )
}

fn is_nominal_predicate_concept(canonical: &str, predicates: &[CanonicalPredicate]) -> bool {
    let words: Vec<&str> = canonical.split_whitespace().collect();
    if words.len() != 1 {
        return false;
    }
    let stem = english_stemmer().stem(words[0]).into_owned();
    predicates
        .iter()
        .any(|p| p.stem_tokens.len() == 1 && p.stem_tokens[0] == stem)
}

fn match_tokens_to_predicates(
    tokens: &[&TaggedSpan],
    predicates: &[CanonicalPredicate],
) -> Option<String> {
    let stemmer = english_stemmer();
    let stems: Vec<String> = tokens
        .iter()
        .map(|t| stemmer.stem(&t.lower).into_owned())
        .collect();

    for pred in predicates {
        let n = pred.lemma_tokens.len();
        if n == 0 || tokens.len() < n {
            continue;
        }
        let matched = tokens.windows(n).any(|window| {
            let verbal = window[0].pos.starts_with("VB");
            let copular = n > 1 && tokens.iter().any(|t| t.lemma == "be");
            (verbal || copular)
                && window
                    .iter()
                    .zip(&pred.lemma_tokens)
                    .all(|(token, lemma)| &token.lemma == lemma || &token.lower == lemma)
        });
        if matched {
            return Some(pred.canonical.clone());
        }
        // Nominalization / derived-form match via Snowball stemmer:
        // matches `<VB*> ... <NN(stem == pred.stem)> <IN>` (e.g. "contributes to coordination of").
        if n == 1 {
            let has_verb = tokens.iter().any(|t| t.pos.starts_with("VB"));
            if has_verb {
                for idx in 0..tokens.len() {
                    if stems[idx] == pred.stem_tokens[0]
                        && tokens[idx].pos.starts_with("NN")
                        && tokens.get(idx + 1).is_some_and(|next| next.pos == "IN")
                    {
                        return Some(pred.canonical.clone());
                    }
                }
            }
        }
    }
    None
}

fn build_canonical_predicates(
    relation_vocab: &[String],
    predicate_rules: &[PredicateRule],
) -> Vec<CanonicalPredicate> {
    let mut list = Vec::new();
    let mut seen = std::collections::BTreeSet::new();
    let stemmer = english_stemmer();

    let mut push_entry = |surface: &str, canonical: &str| {
        let lemma_tokens: Vec<String> = surface.unicode_words().map(lemmatize_verb).collect();
        if lemma_tokens.is_empty() {
            return;
        }
        let stem_tokens: Vec<String> = lemma_tokens
            .iter()
            .map(|l| stemmer.stem(l).into_owned())
            .collect();
        let canon = canonical.trim().replace(' ', "_").to_uppercase();
        let key = (lemma_tokens.join(" "), canon.clone());
        if seen.insert(key) {
            list.push(CanonicalPredicate {
                lemma_tokens,
                stem_tokens,
                canonical: canon,
            });
        }
    };

    for rule in predicate_rules {
        push_entry(&rule.surface_form, &rule.canonical_predicate);
    }

    for raw in relation_vocab {
        let surface = raw.replace('_', " ");
        push_entry(&surface, raw);
    }

    list.sort_by(|a, b| {
        b.lemma_tokens
            .len()
            .cmp(&a.lemma_tokens.len())
            .then_with(|| a.canonical.cmp(&b.canonical))
    });
    list
}
