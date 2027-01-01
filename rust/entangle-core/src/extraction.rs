//! Specialized parsers feed bounded passages; source pages are never invented.
use crate::{CoreError, Document};
use docx_rs::{
    DocumentChild, ParagraphChild, RunChild, TableCellContent, TableChild, TableRowChild,
};
use pulldown_cmark::{Event, Parser};
use scraper::{Html, Selector};
use std::fs::File;
use std::io::{BufRead, BufReader, Read};

const CHUNK_CHARACTERS: usize = 1600;

#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct PdfDocumentMetadata {
    pub title: Option<String>,
    pub author: Option<String>,
    pub subject: Option<String>,
    pub keywords: Option<String>,
}

/// Reads only the PDF Info dictionary, without copying the whole file into heap memory.
pub fn pdf_document_metadata(path: &str) -> Result<PdfDocumentMetadata, CoreError> {
    let file = File::open(path)?;
    // SAFETY: imported library documents are immutable while Auto-sort reads them.
    let mapped = unsafe { memmap2::Mmap::map(&file)? };
    let metadata = lopdf::Document::load_metadata_mem(&mapped).map_err(processing)?;
    Ok(PdfDocumentMetadata {
        title: metadata.title,
        author: metadata.author,
        subject: metadata.subject,
        keywords: metadata.keywords,
    })
}

#[derive(Debug)]
pub(crate) struct ExtractedPassage {
    pub text: String,
    pub section: Option<String>,
    pub page_number: Option<u32>,
    pub start_offset: Option<u32>,
    pub end_offset: Option<u32>,
    pub extraction_method: String,
}

type PassageBuffer = Vec<ExtractedPassage>;

/// File-backed mapping avoids a source-sized heap allocation. Entangle's private
/// import is immutable for its entire lifetime; host callers must likewise leave
/// their input file unchanged until extraction finishes.
pub(crate) fn visit_pdf_pages(
    document: &Document,
    first: u32,
    mut visit: impl FnMut(u32, u32, String) -> Result<bool, CoreError>,
) -> Result<(), CoreError> {
    let file = File::open(&document.local_path)?;
    // SAFETY: the imported file is not modified in place (see above).
    let mapped = unsafe { memmap2::Mmap::map(&file)? };
    let options = lopdf::LoadOptions::with_filter(|id, object| {
        if let Ok(stream) = object.as_stream_mut() {
            let subtype = stream
                .dict
                .get(b"Subtype")
                .and_then(lopdf::Object::as_name)
                .ok();
            let obj_type = stream
                .dict
                .get(b"Type")
                .and_then(lopdf::Object::as_name)
                .ok();
            let is_heavy_nontext = subtype.is_some_and(|v| {
                matches!(
                    v,
                    b"Image" | b"Type1C" | b"CIDFontType0C" | b"OpenType" | b"XML"
                )
            }) || obj_type
                .is_some_and(|v| matches!(v, b"Metadata" | b"EmbeddedFile" | b"Thumb"))
                || stream.dict.has(b"Length1");
            if is_heavy_nontext {
                // Keep dictionary metadata; strip heavy image/font/metadata payloads so
                // 100-300 MB textbooks do not exhaust memory during object graph loading.
                stream.dict.remove(b"Filter");
                stream.dict.remove(b"DecodeParms");
                stream.set_content(vec![b' ']);
            }
        }
        Some((id, object.clone()))
    });
    let mut doc = lopdf::Document::load_mem_with_options(&mapped, options).map_err(processing)?;
    drop(mapped);
    if doc.is_encrypted() {
        return Err(CoreError::Processing(
            "Unlock this PDF before importing it for indexing.".into(),
        ));
    }
    normalize_font_cmap_names(&mut doc);
    let pages = doc.get_pages();
    let total = u32::try_from(pages.len()).map_err(processing)?;
    if total == 0 {
        return Err(CoreError::Processing("This PDF has no pages.".into()));
    }
    let mut use_simple_decoder = false;
    for &page in pages.keys().skip(first as usize) {
        let mut text = String::new();
        if !use_simple_decoder {
            let mut output = pdf_extract::PlainTextOutput::new(&mut text);
            // Some CJK font encodings are rejected by pdf-extract. lopdf has its
            // own text decoder and can still expose the page's encoded text layer.
            use_simple_decoder = !matches!(
                std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
                    pdf_extract::output_doc_page(&doc, &mut output, page)
                })),
                Ok(Ok(()))
            );
        }
        if use_simple_decoder {
            text.clear();
            let mut decode_error = None;
            for fragment in doc.extract_text_chunks(&[page]) {
                match fragment {
                    Ok(fragment) => text.push_str(&fragment),
                    Err(error) => decode_error = Some(error),
                }
            }
            // A full-page scan can contain an unmapped overlay font. Keep whatever
            // text is decodable; a purely textual page with a decoder error is reported.
            if text.is_empty()
                && doc
                    .get_page_images(pages[&page])
                    .is_ok_and(|images| images.is_empty())
            {
                if let Some(error) = decode_error {
                    return Err(processing(error));
                }
            }
        }
        if !visit(page, total, text)? {
            break;
        }
    }
    Ok(())
}

/// Some ebook producers emit a PostScript identifier where the ToUnicode CMap
/// header requires a literal name. Both Rust decoders then lose the mapping.
/// Normalize only that declaration in the in-memory parser copy.
fn normalize_font_cmap_names(doc: &mut lopdf::Document) {
    let maps: std::collections::BTreeSet<_> = doc
        .objects
        .values()
        .filter_map(|object| {
            object
                .as_dict()
                .ok()?
                .get(b"ToUnicode")
                .ok()?
                .as_reference()
                .ok()
        })
        .collect();
    for id in maps {
        let Ok(stream) = doc
            .get_object_mut(id)
            .and_then(lopdf::Object::as_stream_mut)
        else {
            continue;
        };
        let Ok(mut bytes) = stream.get_plain_content() else {
            continue;
        };
        let mut offset = 0;
        let mut insertion = None;
        for line in bytes.split_inclusive(|byte| *byte == b'\n') {
            let Ok(line_str) = std::str::from_utf8(line) else {
                break;
            };
            let mut tokens = line_str.split_ascii_whitespace();
            if let (Some("/CMapName"), Some(name), Some("def"), None) =
                (tokens.next(), tokens.next(), tokens.next(), tokens.next())
            {
                if name
                    .bytes()
                    .all(|b| b.is_ascii_alphanumeric() || b"-_.".contains(&b))
                {
                    let after_key = line_str.find("/CMapName").unwrap_or(0) + "/CMapName".len();
                    insertion = line_str[after_key..]
                        .find(name)
                        .map(|pos| offset + after_key + pos);
                }
                break;
            }
            offset += line.len();
        }
        if let Some(position) = insertion {
            bytes.insert(position, b'/');
            stream.dict.remove(b"Filter");
            stream.dict.remove(b"DecodeParms");
            stream.set_content(bytes);
        }
    }
}

pub(crate) fn pdf_passages(
    text: &str,
    page: u32,
    method: &str,
) -> Result<Vec<ExtractedPassage>, CoreError> {
    let mut passages = Vec::new();
    if !text.chars().any(char::is_alphabetic)
        || text.split_whitespace().all(|word| {
            word.eq_ignore_ascii_case("page") || word.chars().all(|c| !c.is_alphabetic())
        })
    {
        return Ok(passages);
    }
    append_pdf_passages(
        &mut passages,
        text,
        Some(format!("Page {page}")),
        Some(page),
        method,
    )?;
    Ok(passages)
}

pub(crate) fn extract(document: &Document) -> Result<Vec<ExtractedPassage>, CoreError> {
    let mut passages = PassageBuffer::default();
    match document.media_type.as_str() {
        "application/pdf" => {
            visit_pdf_pages(document, 0, |page, _, text| {
                passages.extend(pdf_passages(&text, page, "pdf-extract-0.12.1")?);
                Ok(true)
            })?;
        }
        "application/epub+zip" => {
            check_archive(&document.local_path)?;
            check_epub_drm(&document.local_path)?;
            match extract_epub_rbook(&document.local_path, &mut passages) {
                Ok(()) => {}
                Err(err) if err.to_string().contains("InvalidUtf8") => {
                    passages.clear();
                    extract_epub_lossy_fallback(&document.local_path, &mut passages)?;
                }
                Err(err) => return Err(err),
            }
        }
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document" => {
            check_archive(&document.local_path)?;
            let bytes = std::fs::read(&document.local_path)?;
            let parsed = std::panic::catch_unwind(|| docx_rs::read_docx(&bytes))
                .map_err(|_| {
                    CoreError::Processing(
                        "The DOCX parser rejected malformed document contents.".into(),
                    )
                })?
                .map_err(processing)?;
            let mut section = None;
            for child in &parsed.document.children {
                match child {
                    DocumentChild::Paragraph(paragraph) => {
                        let text = paragraph_text(&paragraph.children);
                        // Heading styles are source metadata, not an inferred page number.
                        if paragraph
                            .property
                            .style
                            .as_ref()
                            .is_some_and(|s| s.val.to_lowercase().starts_with("heading"))
                        {
                            section = Some(text.clone());
                        }
                        append_chunks(
                            &mut passages,
                            &text,
                            section.clone(),
                            None,
                            "docx-rs-0.4.18",
                        )?;
                    }
                    DocumentChild::Table(table) => {
                        let mut text = String::new();
                        table_text(table, &mut text);
                        append_chunks(
                            &mut passages,
                            &text,
                            section.clone(),
                            None,
                            "docx-rs-0.4.18/table",
                        )?;
                    }
                    _ => {}
                }
            }
        }
        "text/html" | "application/xhtml+xml" => {
            let text = std::fs::read_to_string(&document.local_path)?;
            let (title, body) = html_text(&text);
            append_chunks(
                &mut passages,
                &body,
                title,
                None,
                "html5ever/scraper-0.22.0",
            )?;
        }
        "text/markdown" => {
            let input = std::fs::read_to_string(&document.local_path)?;
            let mut text = String::new();
            for event in Parser::new(&input) {
                match event {
                    Event::Text(value) | Event::Code(value) => text.push_str(&value),
                    Event::SoftBreak | Event::HardBreak | Event::End(_) => text.push('\n'),
                    _ => {}
                }
            }
            append_chunks(&mut passages, &text, None, None, "pulldown-cmark-0.13.0")?;
        }
        "text/plain" => {
            let mut buffered = String::new();
            let mut source_offset = 0u32;
            let mut reader = BufReader::new(File::open(&document.local_path)?);
            let mut line = String::new();
            loop {
                line.clear();
                if reader.read_line(&mut line)? == 0 {
                    break;
                }
                buffered.push_str(&line);
                if buffered.chars().count() >= CHUNK_CHARACTERS || line.trim().is_empty() {
                    let first = passages.len();
                    append_chunks(&mut passages, &buffered, None, None, "utf8-text-v1")?;
                    for passage in &mut passages[first..] {
                        passage.start_offset =
                            passage.start_offset.map(|offset| offset + source_offset);
                        passage.end_offset =
                            passage.end_offset.map(|offset| offset + source_offset);
                    }
                    source_offset += buffered.len() as u32;
                    buffered.clear();
                }
            }
            let first = passages.len();
            append_chunks(&mut passages, &buffered, None, None, "utf8-text-v1")?;
            for passage in &mut passages[first..] {
                passage.start_offset = passage.start_offset.map(|offset| offset + source_offset);
                passage.end_offset = passage.end_offset.map(|offset| offset + source_offset);
            }
        }
        "application/x-fictionbook+xml" => {
            let xml = std::fs::read_to_string(&document.local_path)?;
            let (title, body) = html_text(&xml);
            append_chunks(&mut passages, &body, title, None, "fb2/html5ever")?;
        }
        "application/vnd.comicbook+zip" | "application/x-cbz" => {
            check_archive(&document.local_path)?;
            return Ok(Vec::new());
        }
        _ => {
            return Err(CoreError::Processing(format!(
                "Unsupported indexing media type: {}",
                document.media_type
            )))
        }
    }
    if passages.is_empty() {
        return Err(CoreError::Processing("No readable text was found. Image-only/scanned documents need OCR before knowledge indexing.".into()));
    }
    Ok(passages)
}

fn processing(error: impl std::fmt::Display) -> CoreError {
    CoreError::Processing(error.to_string())
}

fn check_archive(path: &str) -> Result<(), CoreError> {
    let mut archive = zip::ZipArchive::new(File::open(path)?).map_err(processing)?;
    let mut total = 0u64;
    if archive.len() > 30_000 {
        return Err(CoreError::Processing(
            "This archive has too many entries to index safely.".into(),
        ));
    }
    for index in 0..archive.len() {
        let entry = archive.by_index(index).map_err(processing)?;
        total = total.saturating_add(entry.size());
        if entry.size() > 32 * 1024 * 1024 || total > 128 * 1024 * 1024 {
            return Err(CoreError::Processing(
                "The expanded archive exceeds this device's 128 MiB indexing budget.".into(),
            ));
        }
    }
    Ok(())
}

fn is_non_visible_html_tag(name: &str) -> bool {
    name.eq_ignore_ascii_case("script")
        || name.eq_ignore_ascii_case("style")
        || name.eq_ignore_ascii_case("noscript")
        || name.eq_ignore_ascii_case("template")
        || name.eq_ignore_ascii_case("binary")
}

fn visible_text(element: scraper::ElementRef<'_>) -> String {
    let mut out = String::new();
    for node in element.descendants() {
        match node.value() {
            scraper::Node::Element(el) => {
                let tag = el.name();
                if (tag.eq_ignore_ascii_case("br")
                    || tag.eq_ignore_ascii_case("li")
                    || tag.eq_ignore_ascii_case("tr"))
                    && !out.ends_with(char::is_whitespace)
                    && !out.is_empty()
                {
                    out.push(' ');
                }
            }
            scraper::Node::Text(text) => {
                let hidden = node
                    .ancestors()
                    .skip(1)
                    .filter_map(scraper::ElementRef::wrap)
                    .any(|parent| is_non_visible_html_tag(parent.value().name()));
                if !hidden {
                    out.push_str(text.as_ref());
                }
            }
            _ => {}
        }
    }
    out.split_whitespace().collect::<Vec<_>>().join(" ")
}

fn html_text(input: &str) -> (Option<String>, String) {
    let document = Html::parse_document(input);
    let title_selector = Selector::parse("h1, h2, title").expect("static selector");
    let title = document.select(&title_selector).next().map(visible_text);
    let selector =
        Selector::parse("p, h1, h2, h3, h4, li, td, pre, blockquote").expect("static selector");
    let paragraphs: Vec<String> = document
        .select(&selector)
        .filter_map(|element| {
            // Skip nested selected blocks so table/list descendants are not duplicated.
            let nested = element
                .ancestors()
                .skip(1)
                .filter_map(scraper::ElementRef::wrap)
                .any(|parent| {
                    matches!(
                        parent.value().name(),
                        "p" | "li" | "td" | "pre" | "blockquote"
                    )
                });
            if nested {
                None
            } else {
                let text = visible_text(element);
                (!text.trim().is_empty()).then_some(text)
            }
        })
        .collect();
    let text = if paragraphs.is_empty() {
        let body = Selector::parse("body").expect("static selector");
        document
            .select(&body)
            .next()
            .map(visible_text)
            .unwrap_or_default()
    } else {
        paragraphs.join("\n\n")
    };
    (title.filter(|t| !t.trim().is_empty()), text)
}

fn paragraph_text(children: &[ParagraphChild]) -> String {
    let mut result = String::new();
    for child in children {
        match child {
            ParagraphChild::Run(run) => {
                for value in &run.children {
                    match value {
                        RunChild::Text(text) => result.push_str(&text.text),
                        RunChild::Tab(_) => result.push('\t'),
                        RunChild::Break(_) => result.push('\n'),
                        _ => {}
                    }
                }
            }
            ParagraphChild::Hyperlink(link) => result.push_str(&paragraph_text(&link.children)),
            _ => {}
        }
    }
    result
}

fn table_text(table: &docx_rs::Table, result: &mut String) {
    for TableChild::TableRow(row) in &table.rows {
        for TableRowChild::TableCell(cell) in &row.cells {
            for child in &cell.children {
                match child {
                    TableCellContent::Paragraph(paragraph) => {
                        result.push_str(&paragraph_text(&paragraph.children))
                    }
                    TableCellContent::Table(table) => table_text(table, result),
                    _ => {}
                }
                result.push('\t');
            }
        }
        result.push('\n');
    }
}

/// Keep paragraph-level PDF evidence and original page-relative UTF-8 offsets.
fn append_pdf_passages(
    output: &mut PassageBuffer,
    text: &str,
    section: Option<String>,
    page: Option<u32>,
    method: &str,
) -> Result<(), CoreError> {
    let mut offset = 0;
    for paragraph in text.split_inclusive("\n\n") {
        let before = output.len();
        append_chunks(output, paragraph, section.clone(), page, method)?;
        for passage in &mut output[before..] {
            passage.start_offset = passage.start_offset.map(|start| start + offset as u32);
            passage.end_offset = passage.end_offset.map(|end| end + offset as u32);
        }
        offset += paragraph.len();
    }
    Ok(())
}

fn append_chunks(
    output: &mut PassageBuffer,
    text: &str,
    section: Option<String>,
    page: Option<u32>,
    method: &str,
) -> Result<(), CoreError> {
    u32::try_from(text.len()).map_err(|_| {
        CoreError::Processing("Section exceeds the supported UTF-8 offset range.".into())
    })?;
    let mut start = 0;
    while start < text.len() {
        let remainder = &text[start..];
        let mut end = remainder
            .char_indices()
            .nth(CHUNK_CHARACTERS)
            .map(|(i, _)| start + i)
            .unwrap_or(text.len());
        if end < text.len() {
            if let Some(boundary) = text[start..end].rfind(char::is_whitespace) {
                if boundary > CHUNK_CHARACTERS / 2 {
                    end = start + boundary;
                }
            }
        }
        let segment = &text[start..end];
        let cleaned = segment.trim();
        if !cleaned.is_empty() {
            let leading = segment.len() - segment.trim_start().len();
            output.push(ExtractedPassage {
                text: cleaned.to_owned(),
                section: section.clone(),
                page_number: page,
                // Byte offsets address this extracted page/section, not PDF bytes or UTF-16.
                start_offset: Some((start + leading) as u32),
                end_offset: Some((start + leading + cleaned.len()) as u32),
                extraction_method: method.into(),
            });
        }
        start = end;
    }
    Ok(())
}

fn extract_epub_rbook(path: &str, passages: &mut PassageBuffer) -> Result<(), CoreError> {
    let epub = rbook::Epub::open(path).map_err(processing)?;
    for (index, result) in epub.reader().enumerate() {
        let data = result.map_err(processing)?;
        let (title, text) = html_text(data.content());
        let section = Some(title.unwrap_or_else(|| format!("Section {}", index + 1)));
        append_chunks(passages, &text, section, None, "rbook-0.7.13/html5ever")?;
    }
    Ok(())
}

fn check_epub_drm(path: &str) -> Result<(), CoreError> {
    let mut archive = zip::ZipArchive::new(File::open(path)?).map_err(processing)?;
    for name in ["META-INF/license.lcpl", "META-INF/rights.xml"] {
        if archive.by_name(name).is_ok() {
            return Err(CoreError::Processing(
                "This EPUB is DRM-protected (Readium LCP / Adobe ADEPT) and cannot be unlocked or indexed.".into(),
            ));
        }
    }
    if let Ok(mut entry) = archive.by_name("META-INF/encryption.xml") {
        let mut xml = String::new();
        let _ = entry.by_ref().take(512 * 1024).read_to_string(&mut xml);
        let lower = xml.to_ascii_lowercase();
        let has_non_font_cipher = lower.split("uri=").skip(1).any(|rest| {
            let quoted = rest.trim_start().trim_start_matches(['"', '\'']);
            let target = quoted.split(['"', '\'']).next().unwrap_or("");
            !target.ends_with(".ttf")
                && !target.ends_with(".otf")
                && !target.ends_with(".woff")
                && !target.ends_with(".woff2")
        });
        if has_non_font_cipher || (lower.contains("xmlenc#") && !lower.contains("font")) {
            return Err(CoreError::Processing(
                "This EPUB is DRM-protected (Readium LCP / Adobe ADEPT) and cannot be unlocked or indexed.".into(),
            ));
        }
    }
    Ok(())
}

fn extract_epub_lossy_fallback(path: &str, passages: &mut PassageBuffer) -> Result<(), CoreError> {
    let mut archive = zip::ZipArchive::new(File::open(path)?).map_err(processing)?;
    let mut names = (0..archive.len())
        .filter_map(|i| {
            let name = archive.by_index(i).ok()?.name().to_owned();
            let lower = name.to_ascii_lowercase();
            (lower.ends_with(".xhtml") || lower.ends_with(".html") || lower.ends_with(".htm"))
                .then_some(name)
        })
        .collect::<Vec<_>>();
    names.sort();
    for (idx, name) in names.into_iter().enumerate() {
        let Ok(entry) = archive.by_name(&name) else {
            continue;
        };
        let mut raw = Vec::new();
        if entry.take(16 * 1024 * 1024).read_to_end(&mut raw).is_err() {
            continue;
        }
        let decoded = match String::from_utf8(raw) {
            Ok(utf8) => utf8,
            Err(err) => err
                .into_bytes()
                .into_iter()
                .map(char::from)
                .collect::<String>(),
        };
        let (title, text) = html_text(&decoded);
        let section = Some(title.unwrap_or_else(|| format!("Section {}", idx + 1)));
        append_chunks(passages, &text, section, None, "zip-lossy/html5ever")?;
    }
    Ok(())
}
