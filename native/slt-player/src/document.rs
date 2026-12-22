use roxmltree::{Document, Node, ParsingOptions};
use std::{
    io::{Cursor, Read},
    iter::successors,
    str,
};
use zip::ZipArchive;

pub const MAX_INPUT_BYTES: usize = 16 * 1024 * 1024;
const MAX_PART_BYTES: usize = 2 * 1024 * 1024;
const MAX_READ_BYTES: usize = 8 * 1024 * 1024;
const MAX_TEXT_BYTES: usize = 512 * 1024;
const MAX_ENTRIES: u16 = 2048;
const MAX_SECTIONS: usize = 512;
const MAX_XML_DEPTH: u32 = 128;
const ODF: &str = "urn:oasis:names:tc:opendocument:xmlns:";
const OOXML: [&str; 2] = [
    "http://schemas.openxmlformats.org/",
    "http://purl.oclc.org/ooxml/",
];

#[derive(Clone, Copy)]
enum NodeEdge<'a, 'input: 'a> {
    Open(Node<'a, 'input>),
    Close(Node<'a, 'input>),
}

fn traverse<'a, 'input: 'a>(root: Node<'a, 'input>) -> impl Iterator<Item = NodeEdge<'a, 'input>> {
    successors(Some(NodeEdge::Open(root)), move |event| match *event {
        NodeEdge::Open(node) => Some(
            node.first_child()
                .map_or(NodeEdge::Close(node), NodeEdge::Open),
        ),
        NodeEdge::Close(node) if node == root => None,
        NodeEdge::Close(node) => node
            .next_sibling()
            .map(NodeEdge::Open)
            .or_else(|| node.parent().map(NodeEdge::Close)),
    })
}

/// Enforce the directory bound before asking the ZIP reader to index anything.
fn bounded_directory(bytes: &[u8]) -> Option<u16> {
    if bytes.len() > MAX_INPUT_BYTES || !bytes.starts_with(b"PK\x03\x04") {
        return None;
    }
    let last = bytes.len().checked_sub(22)?;
    for position in (last.saturating_sub(u16::MAX as usize)..=last).rev() {
        let record = &bytes[position..position + 22];
        if !record.starts_with(b"PK\x05\x06") {
            continue;
        }
        let short = |offset| u16::from_le_bytes([record[offset], record[offset + 1]]);
        if usize::from(short(20)) != last - position {
            continue;
        }
        let count = short(10);
        let directory = u64::from(u32::from_le_bytes(record[16..20].try_into().ok()?));
        let size = u64::from(u32::from_le_bytes(record[12..16].try_into().ok()?));
        return (short(4) == 0
            && short(6) == 0
            && short(8) == count
            && (1..=MAX_ENTRIES).contains(&count)
            && directory + size == position as u64)
            .then_some(count);
    }
    None
}

struct Package<'a> {
    zip: ZipArchive<Cursor<&'a [u8]>>,
    remaining: usize,
}

impl<'a> Package<'a> {
    fn new(bytes: &'a [u8]) -> Option<Self> {
        let entries = bounded_directory(bytes)?;
        let mut zip = ZipArchive::new(Cursor::new(bytes)).ok()?;
        if usize::from(entries) != zip.len() {
            return None;
        }
        zip.validate_header_consistency().ok()?;
        Some(Self {
            zip,
            remaining: MAX_READ_BYTES,
        })
    }

    fn has(&self, name: &str) -> bool {
        self.zip.index_for_name(name).is_some()
    }

    fn read(&mut self, name: &str) -> Option<String> {
        let entry = self.zip.by_name(name).ok()?;
        if !entry.is_file() || entry.is_symlink() || entry.enclosed_name().is_none() {
            return None;
        }
        let expected = usize::try_from(entry.size()).ok()?;
        if expected > MAX_PART_BYTES || expected > self.remaining {
            return None;
        }
        let mut bytes = Vec::with_capacity(expected);
        entry
            .take(expected as u64 + 1)
            .read_to_end(&mut bytes)
            .ok()?;
        if bytes.len() != expected {
            return None;
        }
        self.remaining -= expected;
        xml_string(bytes)
    }
}

fn xml_string(bytes: Vec<u8>) -> Option<String> {
    if let [first, second, data @ ..] = bytes.as_slice() {
        let order = (*first, *second);
        if matches!(order, (0xff, 0xfe) | (0xfe, 0xff)) {
            let (pairs, remaining) = data.as_chunks::<2>();
            if !remaining.is_empty() {
                return None;
            }
            let units = pairs.iter().copied().map(|pair| {
                if order == (0xff, 0xfe) {
                    u16::from_le_bytes(pair)
                } else {
                    u16::from_be_bytes(pair)
                }
            });
            return char::decode_utf16(units)
                .collect::<Result<String, _>>()
                .ok();
        }
    }
    String::from_utf8(bytes).ok()
}

fn xml(text: &str) -> Option<Document<'_>> {
    let document = Document::parse_with_options(
        text.trim_start_matches('\u{feff}'),
        ParsingOptions {
            nodes_limit: 65_536,
            ..ParsingOptions::default()
        },
    )
    .ok()?;
    let mut depth = 0;
    for edge in traverse(document.root_element()) {
        match edge {
            NodeEdge::Open(node) if node.is_element() => {
                depth += 1;
                if depth > MAX_XML_DEPTH {
                    return None;
                }
            }
            NodeEdge::Close(node) if node.is_element() => depth -= 1,
            _ => (),
        }
    }
    Some(document)
}

fn tag(node: Node<'_, '_>, name: &str) -> bool {
    node.is_element() && node.tag_name().name() == name
}

fn office(node: Node<'_, '_>, namespace: &str, name: &str) -> bool {
    tag(node, name)
        && node.tag_name().namespace().is_some_and(|ns| {
            ns.strip_prefix(OOXML[0])
                .and_then(|part| part.strip_suffix("/2006/main"))
                == namespace.strip_suffix("/main")
                || ns.strip_prefix(OOXML[1]) == Some(namespace)
        })
}

fn odf(node: Node<'_, '_>, namespace: &str, name: &str) -> bool {
    tag(node, name)
        && node.tag_name().namespace().is_some_and(|ns| {
            ns.strip_prefix(ODF)
                .and_then(|rest| rest.strip_suffix(":1.0"))
                == Some(namespace)
        })
}

fn text_below(node: Node<'_, '_>) -> String {
    node.descendants()
        .filter(Node::is_text)
        .filter_map(|text| text.text())
        .collect()
}

fn append(output: &mut String, text: &str, separator: &str) -> Option<()> {
    let text = text.trim_end_matches(['\r', '\n']);
    if !text.trim().is_empty() {
        if output.len() + text.len() + separator.len() > MAX_TEXT_BYTES {
            return None;
        }
        output.push_str(text);
        output.push_str(separator);
    }
    Some(())
}

fn push(output: &mut String, text: &str) -> Option<()> {
    if output.len() + text.len() > MAX_TEXT_BYTES {
        return None;
    }
    output.push_str(text);
    Some(())
}

fn target_path(base: &str, href: &str) -> Option<String> {
    let href = href.split('#').next()?;
    let mut encoded = href.as_bytes().iter().copied();
    let mut bytes = Vec::with_capacity(href.len());
    while let Some(byte) = encoded.next() {
        if byte == b'%' {
            let a = char::from(encoded.next()?).to_digit(16)?;
            let b = char::from(encoded.next()?).to_digit(16)?;
            bytes.push((a * 16 + b) as u8);
        } else {
            bytes.push(byte);
        }
    }
    let decoded = str::from_utf8(&bytes).ok()?;
    if decoded.is_empty() || decoded.starts_with("//") || decoded.contains(['\\', ':', '?', '\0']) {
        return None;
    }
    let mut parts: Vec<&str> = if decoded.starts_with('/') || base.is_empty() {
        Vec::new()
    } else {
        base.split('/').collect()
    };
    for part in decoded.split('/') {
        match part {
            "" | "." => (),
            ".." => {
                parts.pop()?;
            }
            path => parts.push(path),
        }
    }
    if parts.is_empty() {
        return None;
    }
    Some(parts.join("/"))
}

fn read_blocks(output: &mut String, root: Node<'_, '_>, namespace: &str) -> Option<()> {
    let mut depth = 0;
    for edge in traverse(root) {
        match edge {
            NodeEdge::Open(n) if office(n, namespace, "p") => depth += 1,
            NodeEdge::Close(n) if office(n, namespace, "p") => {
                depth -= 1;
                if !output.ends_with("\n\n") && !output.is_empty() {
                    push(output, "\n\n")?;
                }
            }
            NodeEdge::Open(n) if depth > 0 && office(n, namespace, "t") => {
                push(output, n.text().unwrap_or_default())?
            }
            NodeEdge::Open(n) if depth > 0 && office(n, namespace, "br") => push(output, "\n")?,
            NodeEdge::Open(n) if depth > 0 && office(n, namespace, "tab") => push(output, "\t")?,
            _ => (),
        }
    }
    Some(())
}

fn odf_text(output: &mut String, node: Node<'_, '_>) -> Option<()> {
    for paragraph in node
        .descendants()
        .filter(|n| odf(*n, "text", "p") || odf(*n, "text", "h"))
    {
        append(output, &text_below(paragraph), "\n\n")?;
    }
    Some(())
}

fn odf_sheet(output: &mut String, sheet: Node<'_, '_>) -> Option<()> {
    for table in sheet.children().filter(|n| odf(*n, "table", "table")) {
        append(
            output,
            table
                .attribute(("urn:oasis:names:tc:opendocument:xmlns:table:1.0", "name"))
                .unwrap_or_default(),
            "\n\n",
        )?;
        for row in table
            .descendants()
            .filter(|n| odf(*n, "table", "table-row"))
        {
            let cells = row.children().filter(|n| {
                odf(*n, "table", "table-cell") || odf(*n, "table", "covered-table-cell")
            });
            let values: Vec<_> = cells
                .map(|cell| {
                    let shown = text_below(cell);
                    if !shown.is_empty() {
                        return shown;
                    }
                    let office = "urn:oasis:names:tc:opendocument:xmlns:office:1.0";
                    [
                        "string-value",
                        "value",
                        "date-value",
                        "boolean-value",
                        "time-value",
                    ]
                    .iter()
                    .find_map(|key| cell.attribute((office, *key)))
                    .unwrap_or_default()
                    .to_owned()
                })
                .collect();
            append(output, &values.join("\t"), "\n")?;
        }
        if !output.is_empty() && !output.ends_with("\n\n") {
            push(output, "\n")?;
        }
    }
    Some(())
}

fn relationship_id<'a, 'input>(node: Node<'a, 'input>) -> Option<&'a str> {
    node.attributes()
        .find(|a| {
            a.name() == "id"
                && a.namespace()
                    .is_some_and(|ns| ns.ends_with("/relationships"))
        })
        .map(|a| a.value())
}

fn relationship_target(relations: Node<'_, '_>, item: Node<'_, '_>, base: &str) -> Option<String> {
    let id = relationship_id(item)?;
    let mut matches = relations
        .children()
        .filter(|n| tag(*n, "Relationship") && n.attribute("Id") == Some(id));
    let target = matches.next()?;
    if matches.next().is_some() || target.attribute("TargetMode") == Some("External") {
        return None;
    }
    target_path(base, target.attribute("Target")?)
}

fn column(cell: Node<'_, '_>, next: usize) -> Option<usize> {
    let Some(address) = cell.attribute("r") else {
        return Some(next);
    };
    let mut column = 0usize;
    for byte in address.bytes().take_while(u8::is_ascii_uppercase) {
        column = column
            .checked_mul(26)?
            .checked_add(usize::from(byte - b'A') + 1)?;
        if column > 16_384 {
            return None;
        }
    }
    column.checked_sub(1).filter(|value| *value >= next)
}

fn xlsx(package: &mut Package<'_>, output: &mut String) -> Option<()> {
    let book = package.read("xl/workbook.xml")?;
    let links = package.read("xl/_rels/workbook.xml.rels")?;
    let text = if package.has("xl/sharedStrings.xml") {
        package.read("xl/sharedStrings.xml")?
    } else {
        "<sst/>".into()
    };
    let strings = xml(&text)?;
    let strings: Vec<_> = strings
        .root_element()
        .children()
        .filter(|n| tag(*n, "si"))
        .map(text_below)
        .collect();
    let book = xml(&book)?;
    let links = xml(&links)?;
    let workbook = book.root_element();
    if !office(workbook, "spreadsheetml/main", "workbook") {
        return None;
    }
    for (index, sheet) in workbook
        .descendants()
        .filter(|n| office(*n, "spreadsheetml/main", "sheet"))
        .enumerate()
    {
        if index >= MAX_SECTIONS {
            return None;
        }
        let target = relationship_target(links.root_element(), sheet, "xl")?;
        if !target.starts_with("xl/worksheets/") {
            return None;
        }
        let part = package.read(&target)?;
        let worksheet = xml(&part)?;
        if !office(worksheet.root_element(), "spreadsheetml/main", "worksheet") {
            return None;
        }
        append(output, sheet.attribute("name").unwrap_or_default(), "\n\n")?;
        for row in worksheet
            .root_element()
            .descendants()
            .filter(|n| office(*n, "spreadsheetml/main", "row"))
        {
            let mut next = 0;
            let row_start = output.len();
            for cell in row
                .children()
                .filter(|n| office(*n, "spreadsheetml/main", "c"))
            {
                let index = column(cell, next)?;
                let separators = index - next + usize::from(next != 0);
                push(output, &"\t".repeat(separators))?;
                let value = cell
                    .children()
                    .find(|n| tag(*n, "v"))
                    .and_then(|v| v.text())
                    .unwrap_or_default();
                match cell.attribute("t") {
                    Some("s") => push(output, strings.get(value.parse::<usize>().ok()?)?)?,
                    Some("inlineStr") => push(
                        output,
                        &cell
                            .children()
                            .find(|n| tag(*n, "is"))
                            .map(text_below)
                            .unwrap_or_default(),
                    )?,
                    _ => push(output, value)?,
                }
                next = index + 1;
            }
            if output.len() > row_start {
                push(output, "\n")?;
            }
        }
        if !output.is_empty() && !output.ends_with("\n\n") {
            push(output, "\n")?;
        }
    }
    Some(())
}

fn pptx(package: &mut Package<'_>, output: &mut String) -> Option<()> {
    let main = package.read("ppt/presentation.xml")?;
    let links = package.read("ppt/_rels/presentation.xml.rels")?;
    let presentation = xml(&main)?;
    let links = xml(&links)?;
    if !office(
        presentation.root_element(),
        "presentationml/main",
        "presentation",
    ) {
        return None;
    }
    for (index, slide) in presentation
        .root_element()
        .descendants()
        .filter(|n| office(*n, "presentationml/main", "sldId"))
        .enumerate()
    {
        if index >= MAX_SECTIONS {
            return None;
        }
        let path = relationship_target(links.root_element(), slide, "ppt")?;
        if !path.starts_with("ppt/slides/") {
            return None;
        }
        let text = package.read(&path)?;
        let slide = xml(&text)?;
        if !office(slide.root_element(), "presentationml/main", "sld") {
            return None;
        }
        read_blocks(output, slide.root_element(), "drawingml/main")?;
    }
    Some(())
}

fn epub(package: &mut Package<'_>, output: &mut String) -> Option<()> {
    let container = package.read("META-INF/container.xml")?;
    let container = xml(&container)?;
    let rootfile = container
        .root_element()
        .descendants()
        .find(|n| tag(*n, "rootfile"))?
        .attribute("full-path")?;
    let rootfile = target_path("", rootfile)?;
    let base = rootfile.rsplit_once('/').map_or("", |(base, _)| base);
    let contents = package.read(&rootfile)?;
    let opf = xml(&contents)?;
    let root = opf.root_element();
    if !tag(root, "package") {
        return None;
    }
    let manifest = root.children().find(|n| tag(*n, "manifest"))?;
    let spine = root.children().find(|n| tag(*n, "spine"))?;
    for (index, section) in spine.children().filter(|n| tag(*n, "itemref")).enumerate() {
        if index >= MAX_SECTIONS {
            return None;
        }
        let id = section.attribute("idref")?;
        let item = manifest
            .children()
            .find(|n| tag(*n, "item") && n.attribute("id") == Some(id))?;
        if item.attribute("media-type") != Some("application/xhtml+xml") {
            continue;
        }
        let path = target_path(base, item.attribute("href")?)?;
        let chapter = package.read(&path)?;
        let chapter = xml(&chapter)?;
        let body = chapter
            .root_element()
            .children()
            .find(|n| tag(*n, "body"))?;
        let mut hidden = 0;
        let mut line = String::new();
        for edge in traverse(body) {
            match edge {
                NodeEdge::Open(n)
                    if n.is_element()
                        && matches!(
                            n.tag_name().name(),
                            "script" | "style" | "noscript" | "template" | "svg" | "iframe"
                        ) =>
                {
                    hidden += 1
                }
                NodeEdge::Close(n)
                    if n.is_element()
                        && matches!(
                            n.tag_name().name(),
                            "script" | "style" | "noscript" | "template" | "svg" | "iframe"
                        ) =>
                {
                    hidden -= 1
                }
                NodeEdge::Open(n) if hidden == 0 && n.is_text() => {
                    line.push_str(n.text().unwrap_or_default())
                }
                NodeEdge::Open(n) if hidden == 0 && tag(n, "br") => line.push('\n'),
                NodeEdge::Close(n)
                    if hidden == 0
                        && n.is_element()
                        && matches!(
                            n.tag_name().name(),
                            "p" | "h1"
                                | "h2"
                                | "h3"
                                | "h4"
                                | "h5"
                                | "h6"
                                | "li"
                                | "tr"
                                | "div"
                                | "body"
                        ) =>
                {
                    let text = line.split_whitespace().collect::<Vec<_>>().join(" ");
                    append(output, &text, "\n\n")?;
                    line.clear();
                }
                _ => (),
            }
        }
    }
    Some(())
}

pub fn preview(bytes: &[u8]) -> Option<String> {
    if bytes.len() > MAX_INPUT_BYTES {
        return None;
    }
    if bytes.starts_with(br"{\rtf1") {
        return crate::rtf::preview(bytes, MAX_TEXT_BYTES);
    }
    let mut package = Package::new(bytes)?;
    let mut output = String::new();
    if package.has("mimetype") {
        let mime = package.read("mimetype")?;
        match mime.trim() {
            "application/epub+zip" => epub(&mut package, &mut output)?,
            mime if matches!(
                mime,
                "application/vnd.oasis.opendocument.text"
                    | "application/vnd.oasis.opendocument.spreadsheet"
                    | "application/vnd.oasis.opendocument.presentation"
            ) =>
            {
                let text = package.read("content.xml")?;
                let document = xml(&text)?;
                let root = document.root_element();
                if !odf(root, "office", "document-content") {
                    return None;
                }
                let body = root.children().find(|n| odf(*n, "office", "body"))?;
                let kind = match mime.rsplit('.').next()? {
                    "text" => "text",
                    "spreadsheet" => "spreadsheet",
                    _ => "presentation",
                };
                let content = body.children().find(|n| odf(*n, "office", kind))?;
                if kind == "spreadsheet" {
                    odf_sheet(&mut output, content)?;
                } else {
                    odf_text(&mut output, content)?;
                }
            }
            _ => return None,
        }
    } else {
        let types = package.read("[Content_Types].xml")?;
        let types = xml(&types)?;
        let root = types.root_element();
        if !tag(root, "Types") {
            return None;
        }
        let has_type = |part: &str, content: &str| {
            root.children().any(|n| {
                tag(n, "Override")
                    && n.attribute("PartName") == Some(part)
                    && n.attribute("ContentType") == Some(content)
            })
        };
        if has_type(
            "/word/document.xml",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml",
        ) {
            let text = package.read("word/document.xml")?;
            let document = xml(&text)?;
            let root = document.root_element();
            if !office(root, "wordprocessingml/main", "document") {
                return None;
            }
            let body = root
                .children()
                .find(|n| office(*n, "wordprocessingml/main", "body"))?;
            read_blocks(&mut output, body, "wordprocessingml/main")?;
        } else if has_type(
            "/xl/workbook.xml",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml",
        ) {
            xlsx(&mut package, &mut output)?;
        } else if has_type(
            "/ppt/presentation.xml",
            "application/vnd.openxmlformats-officedocument.presentationml.presentation.main+xml",
        ) {
            pptx(&mut package, &mut output)?;
        } else {
            return None;
        }
    }
    let output = output.trim();
    (!output.is_empty()).then(|| output.to_owned())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reads_ooxml_values_and_document_order() {
        let word = include_bytes!("../../../fixtures/player/documents/texto.docx");
        let sheet = include_bytes!("../../../fixtures/player/documents/planilha.xlsx");
        let slides = include_bytes!("../../../fixtures/player/documents/slides.pptx");
        assert_eq!(
            preview(word).as_deref(),
            Some("Olá, texto local!\nSegunda linha.")
        );
        assert_eq!(
            preview(sheet).as_deref(),
            Some("Dados locais\n\nPopulação\t\t42")
        );
        assert_eq!(
            preview(slides).as_deref(),
            Some("Primeiro slide\n\nConclusão")
        );
    }

    #[test]
    fn reads_opendocument_and_epub_as_text() {
        let text = include_bytes!("../../../fixtures/player/documents/aberto.odt");
        let sheet = include_bytes!("../../../fixtures/player/documents/aberto.ods");
        let slides = include_bytes!("../../../fixtures/player/documents/aberto.odp");
        let book = include_bytes!("../../../fixtures/player/documents/livro.epub");
        assert_eq!(
            preview(text).as_deref(),
            Some("Documento aberto\n\nParágrafo com acentos.")
        );
        assert_eq!(
            preview(sheet).as_deref(),
            Some("Planilha aberta\n\nTotal\t42")
        );
        assert_eq!(preview(slides).as_deref(), Some("Apresentação aberta"));
        assert_eq!(
            preview(book).as_deref(),
            Some("Começo do livro\n\nCapítulo local.\n\nFim do livro")
        );
    }

    #[test]
    fn rejects_unsupported_unbounded_and_external_parts() {
        let not_documents: &[&[u8]] = &[
            include_bytes!("../../../fixtures/player/documents/dados.zip"),
            include_bytes!("../../../fixtures/player/documents/limite.docx"),
            include_bytes!("../../../fixtures/player/documents/entidade.docx"),
            include_bytes!("../../../fixtures/player/documents/fora.epub"),
        ];
        for bytes in not_documents {
            assert_eq!(preview(bytes), None);
        }
        let valid = include_bytes!("../../../fixtures/player/documents/texto.docx");
        for length in 0..valid.len() {
            assert_eq!(preview(&valid[..length]), None);
        }
        assert!(xml(&format!("{}x{}", "<a>".repeat(129), "</a>".repeat(129))).is_none());
        assert_eq!(
            target_path("OPS", "https://player-fixture.invalid/file"),
            None
        );
    }
}
