# Reader and library redesign

Validated on 2026-11-24. The Android UI is an original Compose implementation informed by the pinned Ferrous reader reference; no Ferrous implementation was copied.

Home has title search, original first-page covers, recent reads, and persistent user-created categories. A book may be imported without a category or moved later. Removing a category preserves its books. Navigation contains Home, Reader and Settings.

The reader fits the entire original PDF page with its aspect ratio intact. Pinch zoom and bounded pan expose details without permanently trimming the document. Single taps toggle controls; horizontal swipes at normal zoom turn pages with an optional paper fold effect. Double-tapping a connected passage opens a bottom sheet. Other double taps toggle zoom. Book switching searches imported titles and restores the selected book's reading position.

Connections are shown only on request. Paragraph-level source extraction retains exact text and page-relative UTF-8 offsets. The mention index supplies visible-page links; retrieval ranks shared phrases and discounts common concepts. Short headings and editorial labels such as MCQ do not drive matches. Schema v4 adds indexed graph cleanup and foreign-key lookups so removals do not repeatedly scan the full graph. The evidence graph remains available internally; no graph or assistant destination appears in navigation. Local candidates are unreviewed. Optional OpenRouter review supplies a short explanation with checked quotes from both passages; these results remain explicitly AI-reviewed.

The sheet shows the original excerpt, related excerpts, book/page citations and shared concepts. **Read book** and **Open citation** open the cited passage inside the sheet. The arrows move between indexed passages in the same edition, including across PDF page breaks. **Original page** displays the printed PDF page. **Connections** follows the current passage into another set of results. Back retraces the sheet’s reading and connection views. The full-screen icon opens the current location in the main reader. Closing the sheet returns to the original book at its saved page and scroll position.

Settings persist appearance, screen-awake behavior, paper folds, original PDF defaults, underlines, and text size/spacing/typeface. Text preferences affect the text view; PDF typography stays as printed.

## Supplied PDF validation

| Source | Original pages | Indexed paragraphs |
| --- | ---: | ---: |
| Cerebellum Patho .pdf | 356 | 8,693 |
| cerebellum physio.pdf | 187 | 2,762 |

Both complete files were indexed without OCR, using the actual source text. Emulator checks verified full page aspect ratios, original-coordinate anchors, double-tap opening/dismissal, and cross-book retrieval. For example, the pathology paragraph describing ATP loss, sodium accumulation and hydropic change connects to the physiology passages describing hypoxia/ischemia and the sodium/potassium pump.

The PDFs are user-supplied local development inputs. They are not committed or bundled into the APK. `SamplePdfTest` runs only with the explicit `medicalSamples=true` instrumentation argument and requires files copied into the emulator's private documents directory.

## Verification

Rust workspace tests, formatting and Clippy pass. Kotlin formatting/checks, both-ABI debug APK builds and Android lint pass. Instrumentation covers source imports, annotations, native migrations/indexing, book switching, double-tap relations and reader-position preservation at compact/expanded widths. The opt-in medical PDF test exercises both actual documents. Model inference is unchanged; its weight-dependent smoke test remains skipped without a provisioned model.

Original-page text-coordinate APIs require Android 15/API 35+. On earlier supported Android versions, complete PDF rendering and zoom remain available, and passage connections work in Text view. *(Historical 2026-11-24 note — superseded in schema v12)*: native ranking originally used contextual lexical retrieval only; schema v12 has since implemented FastEmbed/ONNX local dense embeddings alongside typed relationships, concept mentions, wording, BM25, and bibliographic channels ([Knowledge engine benchmark](knowledge-engine-benchmark.md)). Optional OpenRouter review evaluates candidate meaning; OCR and EPUB CFI navigation remain future work.
