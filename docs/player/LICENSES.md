# Licenças do candidato SLT Player

O núcleo e as adaptações próprias seguem a licença GPL-3.0-or-later do
Converter. O `Cargo.lock` inclui `jni` 0.21.1 e dependências transitivas para
Android. O player usa a API do sistema para áudio e vídeo nativos e reaproveita
PDF.js, JSquash/libjxl e libjxl Android já usados pelo Converter.

| Componente | Origem no projeto | Licença de referência |
| --- | --- | --- |
| `jni` 0.21.1 | `native/slt-player/Cargo.lock` | MIT ou Apache-2.0 |
| PDF.js | `package-lock.json` | Apache-2.0 |
| PdfPig e PDFBox-Android | Projetos de documentos e app Android | Apache-2.0 |
| Mediabunny 1.59.1 | `package-lock.json` | MPL-2.0 |
| `zip` 9.0.5, `roxmltree` 0.21.2 e `zlib-rs` 0.6.9 | `native/slt-player/Cargo.lock` | MIT, MIT ou Apache-2.0 e Zlib |
| `regex` 1.12.2, `regex-automata` 0.4.18, `regex-syntax` 0.8.11, `aho-corasick` 1.1.5 e `memchr` 2.8.4 | `native/slt-player/Cargo.lock` | MIT ou Apache-2.0; `aho-corasick` e `memchr` também Unlicense |
| `pulldown-cmark` 0.13.6, `unicase` 2.10.0 e `bitflags` 2.13.2 | `native/slt-player/Cargo.lock` (recurso `text-tools`) | MIT; `unicase` e `bitflags` MIT ou Apache-2.0 |
| `encoding_rs` 0.8.35 | `native/slt-player/Cargo.lock` (recurso `text-tools`) | (Apache-2.0 ou MIT) e BSD-3-Clause (índices WHATWG) |
| `@jsquash/jxl` e libjxl | `package-lock.json`, `scripts/libjxl-windows.ps1` e os avisos de JXL | Apache-2.0 e BSD-3-Clause |
| APIs WinUI/Media Foundation e Android | SDKs e decodificadores do SO | Termos da plataforma e do sistema distribuído |

Para inventariar dependências do candidato, execute `cargo metadata --locked
--manifest-path native/slt-player/Cargo.toml --format-version 1`, `npm sbom
--sbom-format cyclonedx --omit=dev`, `dotnet list ... package --include-transitive
--format json` para os projetos Windows e plugin, e o relatório de
`siteReleaseRuntimeClasspath` do Gradle. Esses relatórios precisam ser
conciliados com os binários empacotados, avisos, fontes, modelos e direitos de
redistribuição antes de promover a versão. A publicação dos fontes do commit usa
`scripts/exportar-clientes.py` e continua sujeita a `LICENSING.md`.

A página **Código aberto** aponta para o pacote Mediabunny 1.59.1 com o
diretório `src/` e a licença da biblioteca. O build usa a versão fixada
no lockfile. [Pacote e fontes](https://registry.npmjs.org/mediabunny/-/mediabunny-1.59.1.tgz)
[Mozilla sobre distribuição de JavaScript MPL](https://www.mozilla.org/en-US/MPL/2.0/FAQ/#q16-is-minified-javascript-source-code)

O leitor Rust de documentos habilita apenas o suporte ZIP necessário para armazenamento
e DEFLATE. A leitura confere a consistência dos cabeçalhos no `zip` 9.0.5.
O instalador e o AAB incluem os avisos das dependências do leitor. O WASM documental
usa o mesmo conjunto de dependências e é carregado no worker ao abrir um documento.
[Avisos do leitor](../../public/licencas/player/player-documentos-licencas.txt)
[RUSTSEC sobre a validação dos cabeçalhos](https://rustsec.org/advisories/RUSTSEC-2026-0548.html)

O editor de texto usa `regex`, `pulldown-cmark`, `encoding_rs` e dependências no
recurso `text-tools`, presente na DLL do Windows, na biblioteca Android e no
`slt_player_text.wasm`. O Markdown vira blocos estruturados sem HTML nem rede, e
as codificações legadas passam por ida e volta antes de liberar a edição. Os
avisos acompanham o instalador, o AAB (assets) e o site.
[Avisos do editor](../../public/licencas/player/player-texto-licencas.txt)

## Distribuição de 13/12

O protocolo usa serde e serde_json 1.0.157. Os avisos do núcleo acompanham
os dois instaladores, a pasta de assets Android e o [site](../../public/licencas/player/player-protocolo-licencas.txt).
A leitura Android de SVG sanitizado usa AndroidSVG 1.4 (Apache-2.0).
A auditoria de acessibilidade usa axe-core 4.14.1 (MPL-2.0) somente nos testes.

Os modelos OPUS-MT en-ROMANCE e mul-en (Helsinki-NLP, CC BY 4.0) passam por
exportação ONNX e quantização INT8. Os arquivos são baixados sob demanda.
Veja preparação e origem e o relatório de tradução.
