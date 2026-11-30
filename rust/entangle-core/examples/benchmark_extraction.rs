//! Reproducible keyphrase extraction benchmark comparing Entangle's legacy heuristic,
//! YAKE (`yake-rust` raw & upgraded), RAKE (`rake`), pure-Rust TF-IDF, and pure-Rust TextRank
//! (`petgraph::algo::page_rank`) across a general-domain corpus and runtime-extracted PDFs.

use entangle_core::{
    domain_agnostic_stopwords, extract_keyphrases_legacy_n, extract_keyphrases_upgraded_n,
    extract_passages_for_benchmark, resolve_spans_for_candidate, BenchmarkKeyphrase,
};
use petgraph::algo::page_rank;
use petgraph::graph::DiGraph;
use rake::{Rake, StopWords as RakeStopWords};
use std::collections::{BTreeMap, BTreeSet, HashMap, HashSet};
use std::env;
use std::path::Path;
use std::time::Instant;
use unicode_segmentation::UnicodeSegmentation;
use yake_rust::{Config as YakeConfig, StopWords as YakeStopWords};

#[derive(Clone, Debug)]
struct CandidateResult {
    canonical: String,
    mentions: Vec<(u32, u32)>,
    score: f64,
}

struct SuiteAPassage {
    domain: &'static str,
    text: &'static str,
    references: &'static [&'static str],
}

fn general_domain_suite() -> Vec<SuiteAPassage> {
    vec![
        SuiteAPassage {
            domain: "Distributed Systems",
            text: "Raft consensus protocols coordinate replicated state machines across asynchronous networks. \
                   Leader election ensures quorum agreement whenever minority nodes experience network partitions. \
                   Snapshot compaction bounds write-ahead log growth during prolonged cluster recovery.",
            references: &[
                "replicated state machines",
                "leader election",
                "quorum agreement",
                "network partitions",
                "snapshot compaction",
                "write-ahead log",
            ],
        },
        SuiteAPassage {
            domain: "Thermodynamics",
            text: "Reversible Carnot cycles establish the upper efficiency bound for heat engines operating between thermal reservoirs. \
                   Entropy generation quantifies irreversible energy dissipation during non-equilibrium heat transfer. \
                   Isothermal expansion converts absorbed thermal energy directly into mechanical boundary work.",
            references: &[
                "carnot cycles",
                "heat engines",
                "thermal reservoirs",
                "entropy generation",
                "heat transfer",
                "isothermal expansion",
            ],
        },
        SuiteAPassage {
            domain: "Macroeconomics",
            text: "Central bank liquidity facilities stabilize overnight interbank lending rates during sovereign bond volatility. \
                   Inverted yield curves frequently precede tighter commercial credit conditions and slower capital investment. \
                   Inflation expectations anchor long-term nominal interest rates across monetary policy cycles.",
            references: &[
                "liquidity facilities",
                "interbank lending rates",
                "sovereign bond volatility",
                "yield curves",
                "inflation expectations",
                "monetary policy",
            ],
        },
        SuiteAPassage {
            domain: "Contract Law",
            text: "Enforceable commercial contracts require mutual assent, bargained consideration, and definite performance terms. \
                   Fiduciary duty prohibits corporate directors from appropriating business opportunities for personal gain. \
                   Liquidated damages clauses remain valid only when actual breach losses resist precise estimation.",
            references: &[
                "commercial contracts",
                "mutual assent",
                "bargained consideration",
                "fiduciary duty",
                "liquidated damages",
            ],
        },
        SuiteAPassage {
            domain: "Forest Ecology",
            text: "Mycorrhizal fungi form symbiotic nutrient exchange networks beneath temperate forest canopies. \
                   Nitrogen fixation enriches depleted mineral soils after severe wildfire disturbances. \
                   Old-growth stands sustain long-term carbon sequestration across woody biomass and humic horizons.",
            references: &[
                "mycorrhizal fungi",
                "nutrient exchange networks",
                "nitrogen fixation",
                "wildfire disturbances",
                "carbon sequestration",
            ],
        },
        SuiteAPassage {
            domain: "Signal Processing",
            text: "Nyquist sampling theorems require twice the highest signal bandwidth to prevent spectral aliasing. \
                   Fast Fourier transforms decompose discrete time-domain waveforms into orthogonal frequency bins. \
                   Windowing functions attenuate spectral leakage when analyzing finite non-periodic signals.",
            references: &[
                "nyquist sampling",
                "spectral aliasing",
                "fast fourier transforms",
                "frequency bins",
                "spectral leakage",
            ],
        },
        SuiteAPassage {
            domain: "Linguistics & Unicode",
            text: "Unicode normalization forms reconcile canonically equivalent diacritic sequences across multilingual text pipelines. \
                   Grapheme cluster boundaries preserve user-perceived characters when slicing combining marks or emoji modifiers. \
                   Historical vowel shifts systematically altered English pronunciation without updating conservative orthography.",
            references: &[
                "unicode normalization",
                "diacritic sequences",
                "grapheme cluster boundaries",
                "combining marks",
                "vowel shifts",
            ],
        },
        SuiteAPassage {
            domain: "Crystallography",
            text: "Bragg diffraction measures constructive X-ray interference across parallel atomic lattice planes. \
                   Point defects and grain boundaries govern electrical conductivity inside polycrystalline semiconductors. \
                   Controlled thermal annealing relieves residual mechanical stress after rapid alloy solidification.",
            references: &[
                "bragg diffraction",
                "lattice planes",
                "point defects",
                "grain boundaries",
                "thermal annealing",
            ],
        },
        SuiteAPassage {
            domain: "Orbital Mechanics",
            text: "Hohmann transfer orbits minimize propellant expenditure between coplanar circular planetary trajectories. \
                   Oberth effect burns at periapsis maximize specific orbital energy gain per unit propellant mass. \
                   Solar radiation pressure perturbs geostationary spacecraft attitude over multi-year mission lifetimes.",
            references: &[
                "hohmann transfer orbits",
                "propellant expenditure",
                "oberth effect",
                "orbital energy",
                "solar radiation pressure",
            ],
        },
        SuiteAPassage {
            domain: "Database Internals",
            text: "Multi-version concurrency control isolates snapshot readers from concurrent transactional write locks. \
                   Write-ahead logging guarantees crash durability before dirty buffer pool pages flush to disk. \
                   Prefix compression increases B-tree fanout and reduces random storage read amplification.",
            references: &[
                "concurrency control",
                "write-ahead logging",
                "buffer pool",
                "prefix compression",
                "read amplification",
            ],
        },
        SuiteAPassage {
            domain: "Oceanography",
            text: "Thermohaline circulation transports heat poleward through density-driven salinity and temperature gradients. \
                   Coastal upwelling brings nutrient-rich abyssal waters into sunlit euphotic zones along eastern boundaries. \
                   Internal gravity waves dissipate tidal energy over steep mid-ocean ridge topography.",
            references: &[
                "thermohaline circulation",
                "salinity",
                "coastal upwelling",
                "euphotic zones",
                "internal gravity waves",
            ],
        },
        SuiteAPassage {
            domain: "Cryptography",
            text: "Elliptic curve digital signatures verify message authenticity using compact public key coordinates. \
                   Merkle trees enable logarithmic inclusion proofs over large authenticated key-value dictionaries. \
                   Zero-knowledge commitment schemes conceal witness inputs while proving arithmetic circuit satisfaction.",
            references: &[
                "digital signatures",
                "public key",
                "merkle trees",
                "inclusion proofs",
                "commitment schemes",
            ],
        },
    ]
}

fn main() -> Result<(), Box<dyn std::error::Error>> {
    let args: Vec<String> = env::args().skip(1).collect();
    let mut pdf_paths: Vec<String> = Vec::new();
    let mut top_k: usize = 12;
    let mut max_passages: Option<usize> = None;
    let mut json_output = false;

    let mut i = 0;
    while i < args.len() {
        match args[i].as_str() {
            "--pdf" => {
                i += 1;
                let path = args.get(i).ok_or("--pdf requires a path argument")?;
                pdf_paths.push(path.clone());
            }
            "--top-k" => {
                i += 1;
                top_k = args
                    .get(i)
                    .ok_or("--top-k requires an integer")?
                    .parse::<usize>()?
                    .max(1);
            }
            "--max-passages" => {
                i += 1;
                max_passages = Some(
                    args.get(i)
                        .ok_or("--max-passages requires an integer")?
                        .parse::<usize>()?
                        .max(1),
                );
            }
            "--json" => json_output = true,
            other => {
                if other.starts_with('-') {
                    return Err(format!("Unknown flag: {other}").into());
                }
                pdf_paths.push(other.to_string());
            }
        }
        i += 1;
    }
    let stopwords = build_merged_stopwords();
    let yake_en_only = YakeStopWords::predefined("en").unwrap_or_default();
    let yake_default_cfg = YakeConfig::default();
    let rake_extractor = build_rake_extractor(&stopwords);

    println!("=== Entangle Statistical Keyphrase Extraction Benchmark ===");
    println!("top_k = {top_k}");
    println!();

    // Suite A: General-Domain Corpus
    let suite_a = general_domain_suite();
    let suite_a_texts: Vec<&str> = suite_a.iter().map(|p| p.text).collect();
    let domain_count = suite_a
        .iter()
        .map(|passage| passage.domain)
        .collect::<HashSet<_>>()
        .len();
    let suite_a_iters = 25usize;
    println!(
        "--- Suite A: General-Domain Corpus ({domain_count} domains, {} passages x {} rounds = {} runs/extractor) ---",
        suite_a.len(),
        suite_a_iters,
        suite_a.len() * suite_a_iters
    );

    let suite_a_extractors = [
        "legacy",
        "yake_raw",
        "yake_upgraded",
        "rake_0_3_6",
        "tfidf_pure_rust",
        "textrank_pure_rust",
    ];

    let mut suite_a_reports = Vec::new();
    for name in suite_a_extractors {
        let mut per_passage_ns = Vec::with_capacity(suite_a.len() * suite_a_iters);
        let mut latest_predictions: Vec<Vec<CandidateResult>> = Vec::with_capacity(suite_a.len());
        let tfidf_df = if name == "tfidf_pure_rust" {
            Some(compute_corpus_df(&suite_a_texts, &stopwords))
        } else {
            None
        };

        let suite_start = Instant::now();
        for iter in 0..suite_a_iters {
            if iter == suite_a_iters - 1 {
                latest_predictions.clear();
            }
            for text in &suite_a_texts {
                let t0 = Instant::now();
                let preds = run_named_extractor(
                    name,
                    text,
                    top_k,
                    &stopwords,
                    &yake_en_only,
                    &yake_default_cfg,
                    &rake_extractor,
                    tfidf_df.as_ref(),
                    suite_a_texts.len(),
                );
                per_passage_ns.push(t0.elapsed().as_nanos() as f64);
                if iter == suite_a_iters - 1 {
                    latest_predictions.push(preds);
                }
            }
        }
        let total_elapsed = suite_start.elapsed();
        let metrics = evaluate_suite_a(
            name,
            &suite_a,
            &latest_predictions,
            &per_passage_ns,
            total_elapsed.as_secs_f64(),
            top_k,
        );
        suite_a_reports.push(metrics);
    }

    print_suite_a_table(&suite_a_reports, top_k);

    // Suite B: Runtime-Extracted Cerebellum PDFs
    println!();
    println!("--- Suite B: Runtime-Extracted PDF Corpus ---");
    let mut suite_b_reports = Vec::new();
    for pdf_path in &pdf_paths {
        if !Path::new(pdf_path).is_file() {
            println!("[SKIPPED] PDF not found: {pdf_path}");
            continue;
        }
        let parse_start = Instant::now();
        let all_passages = extract_passages_for_benchmark(pdf_path, "application/pdf")?;
        let pdf_parse_ms = parse_start.elapsed().as_secs_f64() * 1000.0;

        let short_passages: Vec<&str> = all_passages
            .iter()
            .map(String::as_str)
            .filter(|t| t.split_whitespace().count() < 4)
            .collect();
        let mut substantive: Vec<&str> = all_passages
            .iter()
            .map(String::as_str)
            .filter(|t| t.split_whitespace().count() >= 4)
            .collect();
        if let Some(limit) = max_passages {
            substantive.truncate(limit);
        }

        let short_pct = if all_passages.is_empty() {
            0.0
        } else {
            (short_passages.len() as f64 / all_passages.len() as f64) * 100.0
        };
        println!(
            "\nPDF: {pdf_path}\n  Parsed {} passages in {:.1} ms | <4-word: {} ({:.1}%) | >=4-word evaluated: {}",
            all_passages.len(),
            pdf_parse_ms,
            short_passages.len(),
            short_pct,
            substantive.len()
        );

        // Safety stress sweep on <4-word and degenerate inputs
        run_safety_stress_sweep(
            &short_passages,
            &stopwords,
            &yake_en_only,
            &yake_default_cfg,
            &rake_extractor,
        );

        let mut doc_reports = Vec::new();
        for name in suite_a_extractors {
            let ext_start = Instant::now();
            let tfidf_df = if name == "tfidf_pure_rust" {
                Some(compute_corpus_df(&substantive, &stopwords))
            } else {
                None
            };
            let mut per_passage_ns = Vec::with_capacity(substantive.len());
            let mut all_outputs = Vec::with_capacity(substantive.len());

            for text in &substantive {
                let t0 = Instant::now();
                let preds = run_named_extractor(
                    name,
                    text,
                    top_k,
                    &stopwords,
                    &yake_en_only,
                    &yake_default_cfg,
                    &rake_extractor,
                    tfidf_df.as_ref(),
                    substantive.len(),
                );
                per_passage_ns.push(t0.elapsed().as_nanos() as f64);
                all_outputs.push(preds);
            }
            let extractor_ms = ext_start.elapsed().as_secs_f64() * 1000.0;
            let report = evaluate_suite_b(
                name,
                pdf_path,
                &substantive,
                &all_outputs,
                &per_passage_ns,
                pdf_parse_ms,
                extractor_ms,
                &stopwords,
            );
            doc_reports.push(report);
        }
        print_suite_b_table(&doc_reports);
        suite_b_reports.extend(doc_reports);
    }

    if json_output {
        print_json_summary(&suite_a_reports, &suite_b_reports);
    }

    Ok(())
}

fn build_merged_stopwords() -> HashSet<String> {
    let mut set = HashSet::new();
    if let Some(en) = YakeStopWords::predefined("en") {
        for word in en.iter() {
            set.insert(word.to_lowercase());
        }
    }
    for word in domain_agnostic_stopwords() {
        set.insert(word.to_lowercase());
    }
    set
}

fn build_rake_extractor(stopwords: &HashSet<String>) -> Rake {
    let mut sw = RakeStopWords::new();
    for word in stopwords {
        sw.insert(word.clone());
    }
    Rake::new(sw)
}

#[allow(clippy::too_many_arguments)]
fn run_named_extractor(
    name: &str,
    text: &str,
    top_k: usize,
    stopwords: &HashSet<String>,
    yake_en_only: &YakeStopWords,
    yake_default_cfg: &YakeConfig,
    rake_extractor: &Rake,
    tfidf_df: Option<&HashMap<String, usize>>,
    corpus_size: usize,
) -> Vec<CandidateResult> {
    match name {
        "legacy" => map_benchmark_keyphrases(extract_keyphrases_legacy_n(text, top_k)),
        "yake_upgraded" => map_benchmark_keyphrases(extract_keyphrases_upgraded_n(text, top_k)),
        "yake_raw" => run_yake_raw(text, top_k, yake_en_only, yake_default_cfg),
        "rake_0_3_6" => run_rake(text, top_k, rake_extractor),
        "tfidf_pure_rust" => run_tfidf(
            text,
            top_k,
            stopwords,
            tfidf_df.expect("df computed"),
            corpus_size,
        ),
        "textrank_pure_rust" => run_textrank(text, top_k, stopwords),
        _ => unreachable!("unknown extractor {name}"),
    }
}

fn map_benchmark_keyphrases(items: Vec<BenchmarkKeyphrase>) -> Vec<CandidateResult> {
    items
        .into_iter()
        .map(|k| CandidateResult {
            canonical: k.canonical,
            mentions: k.mentions,
            score: k.score,
        })
        .collect()
}

fn run_yake_raw(
    text: &str,
    top_k: usize,
    yake_en_only: &YakeStopWords,
    yake_default_cfg: &YakeConfig,
) -> Vec<CandidateResult> {
    if text.trim().is_empty() {
        return Vec::new();
    }
    let mut items: Vec<_> = yake_rust::get_n_best(top_k, text, yake_en_only, yake_default_cfg)
        .into_iter()
        .filter(|item| item.score.is_finite())
        .collect();
    items.sort_by(|a, b| {
        a.score
            .total_cmp(&b.score)
            .then_with(|| a.keyword.cmp(&b.keyword))
    });
    items
        .into_iter()
        .take(top_k)
        .map(|item| {
            let (mentions, _) = resolve_spans_for_candidate(text, &item.keyword);
            let canonical = item
                .keyword
                .unicode_words()
                .map(str::to_lowercase)
                .collect::<Vec<_>>()
                .join(" ");
            let canonical = if canonical.is_empty() {
                item.keyword.to_lowercase()
            } else {
                canonical
            };
            CandidateResult {
                canonical,
                mentions,
                score: item.score,
            }
        })
        .collect()
}

fn run_rake(text: &str, top_k: usize, rake: &Rake) -> Vec<CandidateResult> {
    if text.trim().is_empty() {
        return Vec::new();
    }
    let mut items: Vec<_> = rake
        .run(text)
        .into_iter()
        .filter(|kw| kw.score.is_finite())
        .collect();
    items.sort_by(|a, b| {
        b.score
            .total_cmp(&a.score)
            .then_with(|| a.keyword.cmp(&b.keyword))
    });
    let mut seen = HashSet::new();
    let mut results = Vec::new();
    for item in items {
        let canonical = item
            .keyword
            .unicode_words()
            .map(str::to_lowercase)
            .collect::<Vec<_>>()
            .join(" ");
        let canonical = if canonical.is_empty() {
            item.keyword.trim().to_lowercase()
        } else {
            canonical
        };
        if canonical.is_empty() || !seen.insert(canonical.clone()) {
            continue;
        }
        let (mentions, _) = resolve_spans_for_candidate(text, &item.keyword);
        results.push(CandidateResult {
            canonical,
            mentions,
            score: item.score,
        });
        if results.len() >= top_k {
            break;
        }
    }
    results
}

fn compute_corpus_df(passages: &[&str], stopwords: &HashSet<String>) -> HashMap<String, usize> {
    let mut df: HashMap<String, usize> = HashMap::new();
    for text in passages {
        let mut seen = HashSet::new();
        for (_, word) in text.unicode_word_indices() {
            let lower = word.to_lowercase();
            if lower.chars().count() >= 3
                && word.chars().any(char::is_alphabetic)
                && !stopwords.contains(&lower)
                && seen.insert(lower.clone())
            {
                *df.entry(lower).or_insert(0) += 1;
            }
        }
    }
    df
}

type NgramWindow = (String, Vec<(u32, u32)>, usize);

fn extract_ngram_windows(text: &str, stopwords: &HashSet<String>) -> Vec<NgramWindow> {
    let words: Vec<_> = text
        .unicode_word_indices()
        .map(|(start, word)| (start, word, word.to_lowercase()))
        .collect();
    let mut grouped: BTreeMap<String, (Vec<(u32, u32)>, usize)> = BTreeMap::new();
    for length in 1..=3 {
        for window in words.windows(length) {
            if window.iter().any(|(_, word, canonical)| {
                canonical.chars().count() < 3
                    || stopwords.contains(canonical.as_str())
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
            let start = window[0].0 as u32;
            let last = &window[length - 1];
            let end = (last.0 + last.1.len()) as u32;
            let entry = grouped
                .entry(canonical)
                .or_insert_with(|| (Vec::new(), length));
            if entry
                .0
                .last()
                .is_none_or(|&(_, prev_end)| start >= prev_end)
            {
                entry.0.push((start, end));
            }
        }
    }
    grouped
        .into_iter()
        .map(|(canonical, (mentions, len))| (canonical, mentions, len))
        .collect()
}

fn run_tfidf(
    text: &str,
    top_k: usize,
    stopwords: &HashSet<String>,
    corpus_df: &HashMap<String, usize>,
    corpus_size: usize,
) -> Vec<CandidateResult> {
    if text.trim().is_empty() || text.split_whitespace().count() < 4 {
        return Vec::new();
    }
    let candidates = extract_ngram_windows(text, stopwords);
    if candidates.is_empty() {
        return Vec::new();
    }
    let n_docs = corpus_size.max(1) as f64;
    let mut scored: Vec<CandidateResult> = candidates
        .into_iter()
        .map(|(canonical, mentions, len)| {
            let tf = mentions.len() as f64;
            let mean_idf = canonical
                .split(' ')
                .map(|tok| {
                    let df = corpus_df.get(tok).copied().unwrap_or(1) as f64;
                    ((n_docs + 1.0) / (df + 1.0)).ln() + 1.0
                })
                .sum::<f64>()
                / (len.max(1) as f64);
            let score = tf * mean_idf * (1.0 + 0.25 * (len.saturating_sub(1)) as f64);
            CandidateResult {
                canonical,
                mentions,
                score,
            }
        })
        .filter(|c| c.score.is_finite())
        .collect();
    scored.sort_by(|a, b| {
        b.score
            .total_cmp(&a.score)
            .then_with(|| a.canonical.cmp(&b.canonical))
    });
    scored.truncate(top_k);
    scored
}

fn run_textrank(text: &str, top_k: usize, stopwords: &HashSet<String>) -> Vec<CandidateResult> {
    if text.trim().is_empty() || text.split_whitespace().count() < 4 {
        return Vec::new();
    }
    let content_tokens: Vec<String> = text
        .unicode_words()
        .map(str::to_lowercase)
        .filter(|tok| {
            tok.chars().count() >= 3
                && tok.chars().any(char::is_alphabetic)
                && !stopwords.contains(tok.as_str())
        })
        .collect();
    if content_tokens.is_empty() {
        return Vec::new();
    }

    let mut graph = DiGraph::<(), ()>::new();
    let mut node_map = HashMap::new();
    for tok in &content_tokens {
        node_map
            .entry(tok.clone())
            .or_insert_with(|| graph.add_node(()));
    }

    let mut edge_set = HashSet::new();
    let window_radius = 3usize;
    for (idx, src_tok) in content_tokens.iter().enumerate() {
        let end = (idx + 1 + window_radius).min(content_tokens.len());
        for dst_tok in &content_tokens[idx + 1..end] {
            if src_tok == dst_tok {
                continue;
            }
            let u = node_map[src_tok];
            let v = node_map[dst_tok];
            if edge_set.insert((u.index(), v.index())) {
                graph.add_edge(u, v, ());
            }
            if edge_set.insert((v.index(), u.index())) {
                graph.add_edge(v, u, ());
            }
        }
    }

    let ranks = page_rank(&graph, 0.85, 25);
    let candidates = extract_ngram_windows(text, stopwords);
    let mut scored: Vec<CandidateResult> = candidates
        .into_iter()
        .map(|(canonical, mentions, _len)| {
            let score: f64 = canonical
                .split(' ')
                .map(|tok| node_map.get(tok).map_or(0.0, |idx| ranks[idx.index()]))
                .sum();
            CandidateResult {
                canonical,
                mentions,
                score,
            }
        })
        .filter(|c| c.score.is_finite())
        .collect();

    scored.sort_by(|a, b| {
        b.score
            .total_cmp(&a.score)
            .then_with(|| a.canonical.cmp(&b.canonical))
    });
    scored.truncate(top_k);
    scored
}

struct SuiteAReport {
    extractor: &'static str,
    micro_p_at_5: f64,
    micro_r_at_5: f64,
    micro_f1_at_5: f64,
    macro_f1_at_5: f64,
    soft_f1_at_5: f64,
    micro_p_at_k: f64,
    micro_r_at_k: f64,
    micro_f1_at_k: f64,
    macro_f1_at_k: f64,
    soft_f1_at_k: f64,
    mrr: f64,
    ndcg_at_5: f64,
    ndcg_at_k: f64,
    mean_ms: f64,
    p95_ms: f64,
    passages_per_sec: f64,
}

fn evaluate_suite_a(
    extractor: &'static str,
    suite: &[SuiteAPassage],
    predictions: &[Vec<CandidateResult>],
    per_passage_ns: &[f64],
    total_secs: f64,
    top_k: usize,
) -> SuiteAReport {
    let (micro_p_at_5, micro_r_at_5, micro_f1_at_5, macro_f1_at_5, soft_f1_at_5, ndcg_at_5) =
        score_at_cutoff(suite, predictions, 5);
    let (micro_p_at_k, micro_r_at_k, micro_f1_at_k, macro_f1_at_k, soft_f1_at_k, ndcg_at_k) =
        score_at_cutoff(suite, predictions, top_k);

    let mut mrr_sum = 0.0;
    for (passage, preds) in suite.iter().zip(predictions.iter()) {
        let refs: HashSet<String> = passage
            .references
            .iter()
            .map(|r| normalize_phrase(r))
            .collect();
        if let Some(pos) = preds
            .iter()
            .position(|p| refs.contains(&normalize_phrase(&p.canonical)))
        {
            mrr_sum += 1.0 / ((pos + 1) as f64);
        }
    }
    let mrr = mrr_sum / suite.len().max(1) as f64;

    let mean_ms =
        (per_passage_ns.iter().sum::<f64>() / per_passage_ns.len().max(1) as f64) / 1_000_000.0;
    let p95_ms = percentile(per_passage_ns, 0.95) / 1_000_000.0;
    let passages_per_sec = per_passage_ns.len() as f64 / total_secs.max(1e-9);

    SuiteAReport {
        extractor,
        micro_p_at_5,
        micro_r_at_5,
        micro_f1_at_5,
        macro_f1_at_5,
        soft_f1_at_5,
        micro_p_at_k,
        micro_r_at_k,
        micro_f1_at_k,
        macro_f1_at_k,
        soft_f1_at_k,
        mrr,
        ndcg_at_5,
        ndcg_at_k,
        mean_ms,
        p95_ms,
        passages_per_sec,
    }
}

fn score_at_cutoff(
    suite: &[SuiteAPassage],
    predictions: &[Vec<CandidateResult>],
    cutoff: usize,
) -> (f64, f64, f64, f64, f64, f64) {
    let mut tp_total = 0usize;
    let mut pred_total = 0usize;
    let mut ref_total = 0usize;
    let mut macro_f1_sum = 0.0;
    let mut soft_f1_sum = 0.0;
    let mut ndcg_sum = 0.0;

    for (passage, preds) in suite.iter().zip(predictions.iter()) {
        let refs: Vec<String> = passage
            .references
            .iter()
            .map(|r| normalize_phrase(r))
            .collect();
        let ref_set: HashSet<&str> = refs.iter().map(String::as_str).collect();
        let top_preds: Vec<String> = preds
            .iter()
            .take(cutoff)
            .map(|p| normalize_phrase(&p.canonical))
            .collect();

        let mut unique_matched = HashSet::new();
        let mut dcg = 0.0;
        for (rank, pred) in top_preds.iter().enumerate() {
            if ref_set.contains(pred.as_str()) && unique_matched.insert(pred.as_str()) {
                dcg += 1.0 / ((rank + 2) as f64).log2();
            }
        }
        let ideal_hits = refs.len().min(cutoff);
        let idcg: f64 = (0..ideal_hits)
            .map(|rank| 1.0 / ((rank + 2) as f64).log2())
            .sum();
        ndcg_sum += if idcg > 0.0 { dcg / idcg } else { 0.0 };

        let tp = unique_matched.len();
        tp_total += tp;
        pred_total += top_preds.len();
        ref_total += refs.len();

        let p = if top_preds.is_empty() {
            0.0
        } else {
            tp as f64 / top_preds.len() as f64
        };
        let r = if refs.is_empty() {
            0.0
        } else {
            tp as f64 / refs.len() as f64
        };
        macro_f1_sum += if p + r > 0.0 {
            2.0 * p * r / (p + r)
        } else {
            0.0
        };

        // Soft-token F1 (greedy 1-to-1 matching with plural-trimmed token Jaccard >= 0.5)
        let mut matched_refs = vec![false; refs.len()];
        let mut soft_tp = 0usize;
        for pred in &top_preds {
            let p_tokens = stem_tokens(pred);
            if let Some((best_idx, _)) = refs
                .iter()
                .enumerate()
                .filter(|(idx, _)| !matched_refs[*idx])
                .map(|(idx, ref_str)| (idx, token_jaccard(&p_tokens, &stem_tokens(ref_str))))
                .filter(|(_, j)| *j >= 0.5)
                .max_by(|a, b| a.1.total_cmp(&b.1))
            {
                matched_refs[best_idx] = true;
                soft_tp += 1;
            }
        }
        let sp = if top_preds.is_empty() {
            0.0
        } else {
            soft_tp as f64 / top_preds.len() as f64
        };
        let sr = if refs.is_empty() {
            0.0
        } else {
            soft_tp as f64 / refs.len() as f64
        };
        soft_f1_sum += if sp + sr > 0.0 {
            2.0 * sp * sr / (sp + sr)
        } else {
            0.0
        };
    }

    let micro_p = if pred_total == 0 {
        0.0
    } else {
        tp_total as f64 / pred_total as f64
    };
    let micro_r = if ref_total == 0 {
        0.0
    } else {
        tp_total as f64 / ref_total as f64
    };
    let micro_f1 = if micro_p + micro_r > 0.0 {
        2.0 * micro_p * micro_r / (micro_p + micro_r)
    } else {
        0.0
    };
    let count = suite.len().max(1) as f64;
    (
        micro_p,
        micro_r,
        micro_f1,
        macro_f1_sum / count,
        soft_f1_sum / count,
        ndcg_sum / count,
    )
}

fn normalize_phrase(s: &str) -> String {
    s.unicode_words()
        .map(str::to_lowercase)
        .collect::<Vec<_>>()
        .join(" ")
}

fn stem_tokens(s: &str) -> HashSet<String> {
    s.unicode_words()
        .map(|w| {
            let lower = w.to_lowercase();
            if lower.len() > 4 && lower.ends_with('s') && !lower.ends_with("ss") {
                lower[..lower.len() - 1].to_string()
            } else {
                lower
            }
        })
        .collect()
}

fn token_jaccard(a: &HashSet<String>, b: &HashSet<String>) -> f64 {
    if a.is_empty() || b.is_empty() {
        return 0.0;
    }
    let inter = a.intersection(b).count() as f64;
    let union = a.union(b).count() as f64;
    inter / union
}

fn run_safety_stress_sweep(
    short_passages: &[&str],
    stopwords: &HashSet<String>,
    yake_en_only: &YakeStopWords,
    yake_default_cfg: &YakeConfig,
    rake_extractor: &Rake,
) {
    let synthetic_degenerate = [
        "",
        "   \n\t  ",
        "--- ... !!! ??? ;;;",
        "123 456 789 000",
        "a b c d",
        "the and for with",
        "Café",
    ];
    let mut empty_df = HashMap::new();
    empty_df.insert("test".to_string(), 1);

    let mut non_finite = 0usize;
    let mut upgraded_leaks = 0usize;

    for &text in short_passages.iter().chain(synthetic_degenerate.iter()) {
        for name in [
            "legacy",
            "yake_raw",
            "yake_upgraded",
            "rake_0_3_6",
            "tfidf_pure_rust",
            "textrank_pure_rust",
        ] {
            let res = run_named_extractor(
                name,
                text,
                12,
                stopwords,
                yake_en_only,
                yake_default_cfg,
                rake_extractor,
                Some(&empty_df),
                1,
            );
            if res.iter().any(|c| !c.score.is_finite()) {
                non_finite += 1;
            }
            if name == "yake_upgraded" && !res.is_empty() {
                upgraded_leaks += 1;
            }
        }
    }
    println!(
        "  Safety Sweep ({} <4-word + {} synthetic degenerate inputs): non-finite scores = {}, yake_upgraded leaks = {}",
        short_passages.len(),
        synthetic_degenerate.len(),
        non_finite,
        upgraded_leaks
    );
    assert_eq!(non_finite, 0, "detected non-finite scores in safety sweep");
    assert_eq!(
        upgraded_leaks, 0,
        "yake_upgraded must emit 0 concepts on <4-word / degenerate inputs"
    );
}

struct SuiteBReport {
    extractor: &'static str,
    pdf_name: String,
    passages: usize,
    coverage_pct: f64,
    mean_concepts: f64,
    unique_canonicals: usize,
    distinct_rate: f64,
    avg_word_len: f64,
    noise_pct: f64,
    span_resolution_pct: f64,
    pdf_parse_ms: f64,
    extractor_ms: f64,
    mean_ms: f64,
    p95_ms: f64,
    passages_per_sec: f64,
    total_doc_ms: f64,
}

#[allow(clippy::too_many_arguments)]
fn evaluate_suite_b(
    extractor: &'static str,
    pdf_path: &str,
    passages: &[&str],
    outputs: &[Vec<CandidateResult>],
    per_passage_ns: &[f64],
    pdf_parse_ms: f64,
    extractor_ms: f64,
    stopwords: &HashSet<String>,
) -> SuiteBReport {
    let covered = outputs.iter().filter(|o| !o.is_empty()).count();
    let total_concepts: usize = outputs.iter().map(Vec::len).sum();
    let mut unique = BTreeSet::new();
    let mut total_words = 0usize;
    let mut noisy = 0usize;
    let mut span_resolved = 0usize;

    for (passage, preds) in passages.iter().zip(outputs.iter()) {
        for cand in preds {
            unique.insert(cand.canonical.as_str());
            let words: Vec<&str> = cand.canonical.split_whitespace().collect();
            total_words += words.len();
            if is_noisy_phrase(&cand.canonical, stopwords) {
                noisy += 1;
            }
            let valid_span = !cand.mentions.is_empty()
                && cand.mentions.iter().all(|&(s, e)| {
                    let s = s as usize;
                    let e = e as usize;
                    s < e
                        && e <= passage.len()
                        && passage.is_char_boundary(s)
                        && passage.is_char_boundary(e)
                });
            if valid_span {
                span_resolved += 1;
            }
        }
    }

    let n_passages = passages.len().max(1) as f64;
    let n_concepts = total_concepts.max(1) as f64;
    let mean_ms = (per_passage_ns.iter().sum::<f64>() / n_passages) / 1_000_000.0;
    let p95_ms = percentile(per_passage_ns, 0.95) / 1_000_000.0;
    let passages_per_sec = if extractor_ms > 0.0 {
        passages.len() as f64 / (extractor_ms / 1000.0)
    } else {
        0.0
    };

    let pdf_name = Path::new(pdf_path)
        .file_name()
        .and_then(|n| n.to_str())
        .unwrap_or(pdf_path)
        .to_string();

    SuiteBReport {
        extractor,
        pdf_name,
        passages: passages.len(),
        coverage_pct: (covered as f64 / n_passages) * 100.0,
        mean_concepts: total_concepts as f64 / n_passages,
        unique_canonicals: unique.len(),
        distinct_rate: unique.len() as f64 / n_concepts,
        avg_word_len: total_words as f64 / n_concepts,
        noise_pct: (noisy as f64 / n_concepts) * 100.0,
        span_resolution_pct: (span_resolved as f64 / n_concepts) * 100.0,
        pdf_parse_ms,
        extractor_ms,
        mean_ms,
        p95_ms,
        passages_per_sec,
        total_doc_ms: pdf_parse_ms + extractor_ms,
    }
}

fn is_noisy_phrase(canonical: &str, stopwords: &HashSet<String>) -> bool {
    let trimmed = canonical.trim();
    if trimmed.is_empty() {
        return true;
    }
    let tokens: Vec<&str> = trimmed.split_whitespace().collect();
    if tokens.is_empty() {
        return true;
    }
    tokens.iter().any(|tok| {
        tok.chars().count() < 2
            || !tok.chars().any(char::is_alphabetic)
            || stopwords.contains(*tok)
            || tok.chars().next().is_some_and(|c| !c.is_alphanumeric())
            || tok.chars().last().is_some_and(|c| !c.is_alphanumeric())
    })
}

fn percentile(values: &[f64], p: f64) -> f64 {
    if values.is_empty() {
        return 0.0;
    }
    let mut sorted = values.to_vec();
    sorted.sort_by(f64::total_cmp);
    let idx = ((sorted.len() - 1) as f64 * p).round() as usize;
    sorted[idx.min(sorted.len() - 1)]
}

fn print_suite_a_table(reports: &[SuiteAReport], top_k: usize) {
    println!(
        "{:<19} | {:>5} {:>5} {:>5} {:>5} {:>6} {:>6} | {:>5} {:>5} {:>5} {:>5} {:>6} {:>6} | {:>5} | {:>7} {:>7} {:>8}",
        "Extractor",
        "P@5", "R@5", "F1@5", "MaF1", "Soft5", "NDCG5",
        format!("P@{top_k}"), format!("R@{top_k}"), format!("F1@{top_k}"), "MaF1", format!("Soft{top_k}"), format!("NDCG{top_k}"),
        "MRR", "ms/pas", "p95ms", "pas/s"
    );
    println!("{}", "-".repeat(134));
    for r in reports {
        println!(
            "{:<19} | {:>5.3} {:>5.3} {:>5.3} {:>5.3} {:>6.3} {:>6.3} | {:>5.3} {:>5.3} {:>5.3} {:>5.3} {:>6.3} {:>6.3} | {:>5.3} | {:>7.3} {:>7.3} {:>8.1}",
            r.extractor,
            r.micro_p_at_5,
            r.micro_r_at_5,
            r.micro_f1_at_5,
            r.macro_f1_at_5,
            r.soft_f1_at_5,
            r.ndcg_at_5,
            r.micro_p_at_k,
            r.micro_r_at_k,
            r.micro_f1_at_k,
            r.macro_f1_at_k,
            r.soft_f1_at_k,
            r.ndcg_at_k,
            r.mrr,
            r.mean_ms,
            r.p95_ms,
            r.passages_per_sec
        );
    }
}

fn print_suite_b_table(reports: &[SuiteBReport]) {
    println!(
        "{:<19} | {:>6} {:>6} {:>7} {:>6} {:>5} {:>6} {:>6} | {:>7} {:>8} {:>7} {:>7} {:>8} {:>8}",
        "Extractor",
        "Cov%",
        "MeanC",
        "Unique",
        "Dist%",
        "AvgW",
        "Noise%",
        "Span%",
        "ParseMs",
        "ExtMs",
        "ms/pas",
        "p95ms",
        "pas/s",
        "TotMs"
    );
    println!("{}", "-".repeat(132));
    for r in reports {
        println!(
            "{:<19} | {:>5.1}% {:>6.2} {:>7} {:>5.1}% {:>5.2} {:>5.1}% {:>5.1}% | {:>7.1} {:>8.1} {:>7.3} {:>7.3} {:>8.1} {:>8.1}",
            r.extractor,
            r.coverage_pct,
            r.mean_concepts,
            r.unique_canonicals,
            r.distinct_rate * 100.0,
            r.avg_word_len,
            r.noise_pct,
            r.span_resolution_pct,
            r.pdf_parse_ms,
            r.extractor_ms,
            r.mean_ms,
            r.p95_ms,
            r.passages_per_sec,
            r.total_doc_ms
        );
    }
}

fn print_json_summary(suite_a: &[SuiteAReport], suite_b: &[SuiteBReport]) {
    println!("\n=== JSON_SUMMARY_START ===");
    println!("{{");
    println!("  \"suite_a\": [");
    for (i, r) in suite_a.iter().enumerate() {
        let comma = if i + 1 < suite_a.len() { "," } else { "" };
        println!(
            "    {{\"extractor\":\"{}\",\"micro_f1_at_5\":{:.4},\"micro_f1_at_k\":{:.4},\"soft_f1_at_k\":{:.4},\"mrr\":{:.4},\"ndcg_at_k\":{:.4},\"mean_ms\":{:.4},\"passages_per_sec\":{:.2}}}{}",
            r.extractor, r.micro_f1_at_5, r.micro_f1_at_k, r.soft_f1_at_k, r.mrr, r.ndcg_at_k, r.mean_ms, r.passages_per_sec, comma
        );
    }
    println!("  ],");
    println!("  \"suite_b\": [");
    for (i, r) in suite_b.iter().enumerate() {
        let comma = if i + 1 < suite_b.len() { "," } else { "" };
        println!(
            "    {{\"pdf\":\"{}\",\"extractor\":\"{}\",\"passages\":{},\"coverage_pct\":{:.2},\"mean_concepts\":{:.2},\"unique\":{},\"noise_pct\":{:.2},\"span_pct\":{:.2},\"extractor_ms\":{:.2},\"passages_per_sec\":{:.1}}}{}",
            r.pdf_name, r.extractor, r.passages, r.coverage_pct, r.mean_concepts, r.unique_canonicals, r.noise_pct, r.span_resolution_pct, r.extractor_ms, r.passages_per_sec, comma
        );
    }
    println!("  ]");
    println!("}}");
    println!("=== JSON_SUMMARY_END ===");
}
