//! Speech preprocessing via CLDR-backed `verbalize` and Penn Treebank POS tagging.
//!
//! Converts UTF-8 byte spans from Rust text analysis into exact UTF-16 code-unit
//! indices so Android `TextAlignmentMapper` stays synchronized across non-ASCII
//! prose, scientific notation, Greek symbols, and supplementary emoji characters.

use crate::concept_extraction::tag_sentence_disambiguated;
use std::ops::Range;
use std::sync::OnceLock;
use unicode_segmentation::UnicodeSegmentation;
use verbalize::spell;
use verbalize::token::{Agreement, Numeral, Token};
use verbalize::{Language, Normalizer, Options};

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SpeechNormalizationSpan {
    pub original_start_utf16: u32,
    pub original_end_utf16: u32,
    pub spoken: String,
    pub class_name: String,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SpeechPosToken {
    pub text: String,
    pub pos: String,
    pub start_utf16: u32,
    pub end_utf16: u32,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PreparedSpeechAnalysis {
    pub spoken_spans: Vec<SpeechNormalizationSpan>,
    pub pos_tokens: Vec<SpeechPosToken>,
}

const ID_CONTEXT_WORDS: &[&str] = &[
    "case", "id", "code", "number", "no", "no.", "port", "room", "patient", "item", "lot", "model",
    "version", "build",
];

const ROMAN_PREFIX_WORDS: &[&str] = &[
    "stage",
    "type",
    "class",
    "grade",
    "phase",
    "chapter",
    "ch.",
    "part",
    "section",
    "sec.",
    "book",
    "volume",
    "vol.",
    "figure",
    "fig.",
    "table",
    "factor",
    "complex",
    "nerve",
    "cranial",
    "wave",
    "heart",
    "sound",
    "act",
    "scene",
    "article",
    "amendment",
    "century",
    "division",
    "category",
    "group",
    "tier",
    "level",
    "step",
    "war",
    "king",
    "queen",
    "prince",
    "pope",
    "henry",
    "louis",
    "edward",
    "george",
    "richard",
    "charles",
    "james",
    "elizabeth",
    "john",
    "paul",
    "benedict",
];

fn format_numeral_words(n: &Numeral) -> String {
    let mut out = if n.negative {
        "minus ".to_string()
    } else {
        String::new()
    };
    out.push_str(&spell::cardinal(
        Language::En,
        i128::try_from(n.integer).unwrap_or(i128::MAX),
        Agreement::default(),
    ));
    if !n.fraction.is_empty() {
        out.push_str(" point ");
        out.push_str(&spell::digits(Language::En, &n.fraction));
    }
    out
}

fn extract_adjacent_decimal_range(
    text: &str,
    start_b: usize,
    end_b: usize,
) -> Option<(usize, usize, String)> {
    let before_dot = text[..start_b].ends_with('.');
    let after_dot = text[end_b..].starts_with('.');
    if !before_dot && !after_dot {
        return None;
    }

    let mut full_start = start_b;
    if before_dot {
        let int_end = start_b - 1;
        let int_start = text[..int_end]
            .char_indices()
            .rev()
            .take_while(|(_, c)| c.is_ascii_digit())
            .last()
            .map(|(i, _)| i)?;
        full_start = int_start;
    }

    let mut full_end = end_b;
    if after_dot {
        let frac_start = end_b + 1;
        let frac_len: usize = text[frac_start..]
            .chars()
            .take_while(|c| c.is_ascii_digit())
            .map(char::len_utf8)
            .sum();
        if frac_len == 0 {
            return None;
        }
        full_end = frac_start + frac_len;
    }

    let slice = &text[full_start..full_end];
    let sep_idx = slice.find(['–', '-'])?;
    let sep_len = slice[sep_idx..].chars().next()?.len_utf8();
    let lhs = slice[..sep_idx].trim();
    let rhs = slice[sep_idx + sep_len..].trim();
    let lhs_words = spell_decimal_or_int(lhs)?;
    let rhs_words = spell_decimal_or_int(rhs)?;
    Some((full_start, full_end, format!("{lhs_words} to {rhs_words}")))
}

fn spell_decimal_or_int(raw: &str) -> Option<String> {
    if raw.is_empty() {
        return None;
    }
    let (int_s, frac_s) = match raw.split_once('.') {
        Some((i, f)) => (i, f),
        None => (raw, ""),
    };
    if int_s.is_empty() || !int_s.bytes().all(|b| b.is_ascii_digit()) {
        return None;
    }
    if !frac_s.is_empty() && !frac_s.bytes().all(|b| b.is_ascii_digit()) {
        return None;
    }
    let integer: u128 = int_s.parse().ok()?;
    let n = Numeral {
        negative: false,
        integer,
        fraction: frac_s.to_string(),
    };
    Some(format_numeral_words(&n))
}

fn polish_meridiem_spoken(mut spoken: String, raw_slice: &str, after_raw: &str) -> String {
    if spoken.ends_with(" a m") {
        let new_len = spoken.len() - 4;
        spoken.truncate(new_len);
        spoken.push_str(" A.M");
    } else if spoken.ends_with(" p m") {
        let new_len = spoken.len() - 4;
        spoken.truncate(new_len);
        spoken.push_str(" P.M");
    }
    if raw_slice.ends_with('.') {
        let next_non_hspace = after_raw.trim_start_matches([' ', '\t']);
        let starts_new_sentence = next_non_hspace.is_empty()
            || next_non_hspace.starts_with(['\n', '\r'])
            || next_non_hspace
                .chars()
                .next()
                .is_some_and(char::is_uppercase);
        let has_punct_immediately = next_non_hspace.chars().next().is_some_and(|c| {
            matches!(c, '.' | ',' | ';' | ':' | '!' | '?' | ')' | ']' | '"' | '”')
        });
        if starts_new_sentence && !has_punct_immediately {
            spoken.push('.');
        }
    }
    spoken
}

fn greek_symbol_name(ch: char) -> Option<&'static str> {
    match ch {
        'α' => Some("alpha"),
        'β' => Some("beta"),
        'γ' => Some("gamma"),
        'δ' | 'Δ' => Some("delta"),
        'λ' => Some("lambda"),
        'μ' => Some("mu"),
        'σ' => Some("sigma"),
        'π' => Some("pi"),
        'Ω' => Some("omega"),
        _ => None,
    }
}

fn english_normalizer() -> &'static Normalizer {
    static NORMALIZER: OnceLock<Normalizer> = OnceLock::new();
    NORMALIZER.get_or_init(|| {
        let options = Options {
            lexicon: vec![
                ("Eq.".to_string(), "Equation".to_string()),
                ("Ch.".to_string(), "Chapter".to_string()),
                ("Sec.".to_string(), "Section".to_string()),
                ("Vol.".to_string(), "Volume".to_string()),
            ],
            ..Options::default()
        };
        Normalizer::with_options(Language::En, options)
    })
}

/// Maps every valid UTF-8 byte boundary (and `text.len()`) in `text` to its UTF-16 code-unit offset.
pub fn utf8_byte_to_utf16_map(text: &str) -> Vec<u32> {
    let mut map = vec![0u32; text.len() + 1];
    let mut utf16 = 0u32;
    for (byte_idx, ch) in text.char_indices() {
        map[byte_idx] = utf16;
        utf16 += ch.len_utf16() as u32;
    }
    map[text.len()] = utf16;
    map
}

fn preceding_word_lower(text: &str, byte_start: usize) -> String {
    let prefix = text[..byte_start].trim_end();
    let word = prefix
        .rsplit(|c: char| c.is_whitespace())
        .next()
        .unwrap_or("")
        .trim_end_matches([':', '#']);
    word.to_ascii_lowercase()
}

fn is_covered(range: &Range<usize>, covered_ranges: &[Range<usize>]) -> bool {
    covered_ranges
        .iter()
        .any(|r| range.start < r.end && range.end > r.start)
}

fn floor_char_boundary(s: &str, mut idx: usize) -> usize {
    idx = idx.min(s.len());
    while idx > 0 && !s.is_char_boundary(idx) {
        idx -= 1;
    }
    idx
}

pub fn prepare_speech_analysis(text: &str) -> PreparedSpeechAnalysis {
    if text.is_empty() {
        return PreparedSpeechAnalysis {
            spoken_spans: Vec::new(),
            pos_tokens: Vec::new(),
        };
    }

    let u16_map = utf8_byte_to_utf16_map(text);
    let annotated = english_normalizer().annotate(text);

    let mut covered_byte_ranges: Vec<Range<usize>> = Vec::with_capacity(annotated.len());
    let mut spans_with_bytes: Vec<(usize, SpeechNormalizationSpan)> =
        Vec::with_capacity(annotated.len() + 4);

    for span in annotated {
        let mut start_b = span.range.start;
        let mut end_b = span.range.end;
        if start_b >= end_b || !text.is_char_boundary(start_b) || !text.is_char_boundary(end_b) {
            continue;
        }
        if is_covered(&(start_b..end_b), &covered_byte_ranges) {
            continue;
        }
        let raw_slice = &text[start_b..end_b];
        let spoken = match &span.token {
            Token::Year {
                year,
                decade: false,
            } => {
                let prev = preceding_word_lower(text, start_b);
                if ID_CONTEXT_WORDS.contains(&prev.as_str()) {
                    spell::cardinal(Language::En, i128::from(*year), Agreement::default())
                } else {
                    span.spoken
                }
            }
            Token::Decimal(n) => format_numeral_words(n),
            Token::Range { .. } => {
                if let Some((adj_start, adj_end, adj_spoken)) =
                    extract_adjacent_decimal_range(text, start_b, end_b)
                {
                    // Remove any stray partial Cardinal/Decimal spans already emitted inside `adj_start..adj_end`.
                    spans_with_bytes.retain(|(b, sp)| {
                        let s_end_u16 = sp.original_end_utf16;
                        *b < adj_start && s_end_u16 <= u16_map[adj_start] || *b >= adj_end
                    });
                    covered_byte_ranges.retain(|r| r.end <= adj_start || r.start >= adj_end);
                    start_b = adj_start;
                    end_b = adj_end;
                    adj_spoken
                } else {
                    span.spoken
                }
            }
            Token::Time(_) | Token::TimeRange { .. } => {
                polish_meridiem_spoken(span.spoken, raw_slice, &text[end_b..])
            }
            Token::Roman { to, .. } => {
                let prev = preceding_word_lower(text, start_b);
                if to.is_some() || ROMAN_PREFIX_WORDS.contains(&prev.as_str()) {
                    span.spoken
                } else if raw_slice == "IV" {
                    "I V".to_string()
                } else {
                    continue;
                }
            }
            _ => span.spoken,
        };
        covered_byte_ranges.push(start_b..end_b);
        spans_with_bytes.push((
            start_b,
            SpeechNormalizationSpan {
                original_start_utf16: u16_map[start_b],
                original_end_utf16: u16_map[end_b],
                spoken,
                class_name: span.token.class().to_string(),
            },
        ));
    }

    for (byte_idx, ch) in text.char_indices() {
        if let Some(name) = greek_symbol_name(ch) {
            let end_b = byte_idx + ch.len_utf8();
            if !is_covered(&(byte_idx..end_b), &covered_byte_ranges) {
                let prev_alnum = text[..byte_idx]
                    .chars()
                    .next_back()
                    .is_some_and(char::is_alphanumeric);
                let next_alnum = text[end_b..]
                    .chars()
                    .next()
                    .is_some_and(char::is_alphanumeric);
                let mut spoken = String::with_capacity(name.len() + 2);
                if prev_alnum {
                    spoken.push(' ');
                }
                spoken.push_str(name);
                if next_alnum {
                    spoken.push(' ');
                }
                spans_with_bytes.push((
                    byte_idx,
                    SpeechNormalizationSpan {
                        original_start_utf16: u16_map[byte_idx],
                        original_end_utf16: u16_map[end_b],
                        spoken,
                        class_name: "GreekSymbol".to_string(),
                    },
                ));
            }
        }
    }

    spans_with_bytes.sort_by_key(|(byte_start, _)| *byte_start);
    let spoken_spans: Vec<SpeechNormalizationSpan> =
        spans_with_bytes.into_iter().map(|(_, s)| s).collect();

    let mut pos_tokens = Vec::new();
    for (sent_start, sentence) in text.split_sentence_bound_indices() {
        let tagged = tag_sentence_disambiguated(sentence);
        let mut cursor = 0usize;
        for tok in tagged {
            let Some(pos) = tok.pos else {
                continue;
            };
            while cursor < sentence.len() {
                match sentence[cursor..].chars().next() {
                    Some(c) if c.is_whitespace() => cursor += c.len_utf8(),
                    _ => break,
                }
            }
            if cursor >= sentence.len() {
                break;
            }
            let search_end = floor_char_boundary(sentence, cursor + 32);
            if let Some(rel) = sentence[cursor..search_end].find(&tok.value) {
                let tok_start_b = sent_start + cursor + rel;
                let tok_end_b = tok_start_b + tok.value.len();
                cursor = cursor + rel + tok.value.len();
                if text.is_char_boundary(tok_start_b) && text.is_char_boundary(tok_end_b) {
                    pos_tokens.push(SpeechPosToken {
                        text: tok.value,
                        pos,
                        start_utf16: u16_map[tok_start_b],
                        end_utf16: u16_map[tok_end_b],
                    });
                }
            }
        }
    }

    PreparedSpeechAnalysis {
        spoken_spans,
        pos_tokens,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn apply_spans_utf16(raw: &str, spans: &[SpeechNormalizationSpan]) -> String {
        let units: Vec<u16> = raw.encode_utf16().collect();
        let mut out = String::new();
        let mut cursor = 0usize;
        for sp in spans {
            let s = sp.original_start_utf16 as usize;
            let e = sp.original_end_utf16 as usize;
            if s < cursor || e > units.len() {
                continue;
            }
            if s > cursor {
                out.push_str(&String::from_utf16_lossy(&units[cursor..s]));
            }
            out.push_str(&sp.spoken);
            cursor = e;
        }
        if cursor < units.len() {
            out.push_str(&String::from_utf16_lossy(&units[cursor..]));
        }
        out
    }

    #[test]
    fn utf8_byte_offsets_convert_accurately_to_utf16_across_greek_subscripts_and_surrogates() {
        let raw = "Δp (α + β): H₂O at 10⁻⁶ M; sample 🔬 costs $5.00.";
        let analysis = prepare_speech_analysis(raw);
        let applied = apply_spans_utf16(raw, &analysis.spoken_spans);
        assert_eq!(
            applied,
            "delta p (alpha + beta): H two O at ten to the power of minus six M; sample 🔬 costs five dollars."
        );
        let money = analysis
            .spoken_spans
            .iter()
            .find(|s| s.spoken == "five dollars")
            .expect("money span");
        let utf16: Vec<u16> = raw.encode_utf16().collect();
        let extracted = String::from_utf16_lossy(
            &utf16[money.original_start_utf16 as usize..money.original_end_utf16 as usize],
        );
        assert_eq!(extracted, "$5.00");
    }

    #[test]
    fn handles_confidence_aware_years_no_vs_interjection_ranges_and_pos_tokens() {
        let raw = "In 2026, case 2026 read No. 2 (12–16 hours). No. Faster now; they have read it.";
        let analysis = prepare_speech_analysis(raw);
        let applied = apply_spans_utf16(raw, &analysis.spoken_spans);
        assert!(applied.contains("twenty twenty-six"), "got: {applied}");
        assert!(
            applied.contains("case two thousand twenty-six"),
            "got: {applied}"
        );
        assert!(applied.contains("Number two"), "got: {applied}");
        assert!(
            applied.contains("twelve to sixteen hours"),
            "got: {applied}"
        );
        assert!(applied.contains("No. Faster now"), "got: {applied}");

        let reads: Vec<&SpeechPosToken> = analysis
            .pos_tokens
            .iter()
            .filter(|t| t.text.eq_ignore_ascii_case("read"))
            .collect();
        assert_eq!(reads.len(), 2);
        assert_eq!(reads[1].pos, "VBN");
    }

    #[test]
    fn fixes_medical_roman_iv_decimal_range_and_meridiem_sentence_period() {
        let raw = "In Stage II hypertension, BP exceeds 140/90 mmHg; Dr. Rao gave 5 mg/dL IV at 8:30 a.m. Note the pH (7.35–7.45), CO₂ (45 mmHg), Type I, Fig. 4.2, and 9:00 a.m. on Monday.";
        let analysis = prepare_speech_analysis(raw);
        let applied = apply_spans_utf16(raw, &analysis.spoken_spans);
        assert!(applied.contains("Stage two hypertension"), "got: {applied}");
        assert!(
            applied.contains("five milligrams per deciliter I V at eight thirty A.M. Note"),
            "got: {applied}"
        );
        assert!(
            applied.contains("(seven point three five to seven point four five)"),
            "got: {applied}"
        );
        assert!(
            applied.contains("Type one, Figure four point two"),
            "got: {applied}"
        );
        assert!(applied.contains("nine A.M on Monday."), "got: {applied}");
        assert!(
            !applied.contains("seven."),
            "unexpected decimal dot in: {applied}"
        );
    }
}
