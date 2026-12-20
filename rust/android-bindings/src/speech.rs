//! UniFFI bindings for CLDR speech normalization and Penn Treebank POS tagging.

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct SpeechNormalizationSpanRecord {
    pub original_start_utf16: u32,
    pub original_end_utf16: u32,
    pub spoken: String,
    pub class_name: String,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct SpeechPosTokenRecord {
    pub text: String,
    pub pos: String,
    pub start_utf16: u32,
    pub end_utf16: u32,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct PreparedSpeechAnalysisRecord {
    pub spoken_spans: Vec<SpeechNormalizationSpanRecord>,
    pub pos_tokens: Vec<SpeechPosTokenRecord>,
}

#[uniffi::export]
pub fn prepare_speech_analysis(text: String) -> PreparedSpeechAnalysisRecord {
    let analysis = entangle_core::prepare_speech_analysis(&text);
    PreparedSpeechAnalysisRecord {
        spoken_spans: analysis
            .spoken_spans
            .into_iter()
            .map(|span| SpeechNormalizationSpanRecord {
                original_start_utf16: span.original_start_utf16,
                original_end_utf16: span.original_end_utf16,
                spoken: span.spoken,
                class_name: span.class_name,
            })
            .collect(),
        pos_tokens: analysis
            .pos_tokens
            .into_iter()
            .map(|tok| SpeechPosTokenRecord {
                text: tok.text,
                pos: tok.pos,
                start_utf16: tok.start_utf16,
                end_utf16: tok.end_utf16,
            })
            .collect(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn binding_exports_utf16_spans_and_pos_tokens() {
        let out = prepare_speech_analysis(
            "Pure H₂O costs $5.00 🔬 while they have read the report.".to_string(),
        );
        assert!(out.spoken_spans.iter().any(|s| s.spoken == "H two O"));
        assert!(out.spoken_spans.iter().any(|s| s.spoken == "five dollars"));
        assert!(out
            .pos_tokens
            .iter()
            .any(|t| t.text == "read" && t.pos == "VBN"));
    }
}
