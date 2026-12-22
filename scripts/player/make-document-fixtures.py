"""Create local, synthetic read-only Player fixtures using standard ZIP packages."""
from pathlib import Path
from zipfile import ZIP_DEFLATED, ZIP_STORED, ZipFile, ZipInfo

ROOT = Path(__file__).resolve().parents[2] / "fixtures" / "player" / "documents"
MAIN = "http://schemas.openxmlformats.org/"
REL = MAIN + "officeDocument/2006/relationships"
ODF = "urn:oasis:names:tc:opendocument:xmlns:"


def package(filename, parts):
    ROOT.mkdir(parents=True, exist_ok=True)
    with ZipFile(ROOT / filename, "w") as archive:
        for name, data in parts.items():
            entry = ZipInfo(name, (2024, 1, 1, 0, 0, 0))
            entry.compress_type = ZIP_STORED if name == "mimetype" else ZIP_DEFLATED
            entry.external_attr = 0o100644 << 16
            archive.writestr(entry, data.encode("utf-8") if isinstance(data, str) else data)


def office_bundle(filename, kind, main, parts):
    content_types = f'''<Types xmlns="{MAIN}package/2006/content-types">
        <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
        <Default Extension="xml" ContentType="application/xml"/>
        <Override PartName="/{main}" ContentType="application/vnd.openxmlformats-officedocument.{kind}.main+xml"/>
    </Types>'''
    root_links = links([("document", main, "officeDocument")])
    package(filename, {"[Content_Types].xml": content_types, "_rels/.rels": root_links, **parts})


def links(entries):
    body = "".join(f'<Relationship Id="{key}" Target="{target}" Type="{REL}/{kind}"/>' for key, target, kind in entries)
    return f'<Relationships xmlns="{MAIN}package/2006/relationships">{body}</Relationships>'


word = f'<w:document xmlns:w="{MAIN}wordprocessingml/2006/main"><w:body><w:p><w:r><w:t>Olá, </w:t></w:r><w:r><w:t>texto local!</w:t><w:br/><w:t>Segunda linha.</w:t></w:r></w:p></w:body></w:document>'
office_bundle("texto.docx", "wordprocessingml.document", "word/document.xml", {"word/document.xml": word})
office_bundle("limite.docx", "wordprocessingml.document", "word/document.xml", {
    "word/document.xml": word.replace("texto local!", "A" * (2 * 1024 * 1024)),
})
office_bundle("entidade.docx", "wordprocessingml.document", "word/document.xml", {
    "word/document.xml": '<!DOCTYPE root [<!ENTITY remote SYSTEM "https://player-fixture.invalid/xxe">]>' + word.replace("texto local!", "&remote;"),
})

spread = MAIN + "spreadsheetml/2006/main"
office_bundle("planilha.xlsx", "spreadsheetml.sheet", "xl/workbook.xml", {
    "xl/workbook.xml": f'<workbook xmlns="{spread}" xmlns:r="{REL}"><sheets><sheet name="Dados locais" sheetId="1" r:id="tab"/></sheets></workbook>',
    "xl/_rels/workbook.xml.rels": links([("tab", "worksheets/sheet1.xml", "worksheet"), ("labels", "sharedStrings.xml", "sharedStrings")]),
    "xl/sharedStrings.xml": f'<sst xmlns="{spread}"><si><r><t>Popu</t></r><r><t>lação</t></r></si></sst>',
    "xl/worksheets/sheet1.xml": f'<worksheet xmlns="{spread}"><sheetData><row r="1"><c r="A1" t="s"><v>0</v></c><c r="C1"><f>2*21</f><v>42</v></c></row></sheetData></worksheet>',
})

present = MAIN + "presentationml/2006/main"
drawing = MAIN + "drawingml/2006/main"
office_bundle("slides.pptx", "presentationml.presentation", "ppt/presentation.xml", {
    "ppt/presentation.xml": f'<p:presentation xmlns:p="{present}" xmlns:r="{REL}"><p:sldIdLst><p:sldId id="256" r:id="intro"/><p:sldId id="257" r:id="end"/></p:sldIdLst></p:presentation>',
    "ppt/_rels/presentation.xml.rels": links([("end", "slides/slide1.xml", "slide"), ("intro", "slides/slide2.xml", "slide")]),
    **{f"ppt/slides/slide{i}.xml": f'<p:sld xmlns:p="{present}" xmlns:a="{drawing}"><p:cSld><p:spTree><p:sp><p:txBody><a:p><a:r><a:t>{text}</a:t></a:r></a:p></p:txBody></p:sp></p:spTree></p:cSld></p:sld>'
       for i, text in [(1, "Conclusão"), (2, "Primeiro slide")]},
})

for extension, category, content in [
    ("odt", "text", "<text:h>Documento aberto</text:h><text:p>Parágrafo com acentos.</text:p>"),
    ("ods", "spreadsheet", '<table:table table:name="Planilha aberta"><table:table-row><table:table-cell><text:p>Total</text:p></table:table-cell><table:table-cell office:value="42" table:formula="of:=2*21"/></table:table-row></table:table>'),
    ("odp", "presentation", '<draw:page><draw:frame><draw:text-box><text:p>Apresentação aberta</text:p></draw:text-box></draw:frame></draw:page>'),
]:
    mime = "application/vnd.oasis.opendocument." + category
    xml = f'''<office:document-content xmlns:office="{ODF}office:1.0" xmlns:text="{ODF}text:1.0" xmlns:table="{ODF}table:1.0" xmlns:draw="{ODF}drawing:1.0" office:version="1.3">
        <office:body><office:{category}>{content}</office:{category}></office:body></office:document-content>'''
    package("aberto." + extension, {"mimetype": mime, "content.xml": xml})

epub = {
    "mimetype": "application/epub+zip",
    "META-INF/container.xml": '<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container" version="1.0"><rootfiles><rootfile full-path="OPS/livro.opf" media-type="application/oebps-package+xml"/></rootfiles></container>',
    "OPS/livro.opf": '''<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id">
        <metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="id">urn:slt:fixture</dc:identifier><dc:title>Livro de teste</dc:title><dc:language>pt-BR</dc:language></metadata>
        <manifest><item id="fim" href="fim.xhtml" media-type="application/xhtml+xml"/>
        <item id="inicio" href="cap%C3%ADtulo%201.xhtml" media-type="application/xhtml+xml"/></manifest>
        <spine><itemref idref="inicio"/><itemref idref="fim"/></spine></package>''',
    "OPS/capítulo 1.xhtml": '<html xmlns="http://www.w3.org/1999/xhtml"><head><title>Livro de teste</title></head><body><h1>Começo do livro</h1><p>Capítulo local.</p><img src="https://player-fixture.invalid/rede" alt=""/><script>NAO-MOSTRAR-CONTEUDO-ATIVO</script></body></html>',
    "OPS/fim.xhtml": '<html xmlns="http://www.w3.org/1999/xhtml"><head><title>Fim</title></head><body><p>Fim do livro</p></body></html>',
}
package("livro.epub", epub)
package("fora.epub", {**epub, "OPS/livro.opf": epub["OPS/livro.opf"].replace("cap%C3%ADtulo%201.xhtml", "%2e%2e/%2e%2e/fora.xhtml")})
package("dados.zip", {"dados.txt": "É um ZIP comum."})
