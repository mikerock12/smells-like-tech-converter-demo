# Inventário do SLT Player

Base `93318d2`, Converter Windows 0.9.41 e Android 1.0.47. A árvore original
continha arquivos locais não rastreados. A implementação segue em
`codex/slt-universal-player` e o Markdown fornecido fica na cópia do titular.

| Frente | Ponto de integração | Reuso e dependências |
| --- | --- | --- |
| Windows | `desktop/src/SmellsLikeTech.Converter.Desktop/MainWindow.xaml`, `App.xaml.cs` e `desktop/installer` | Shell WinUI 3, `MediaPlayerElement` já usado por `TrimPlayer`, seletores, conversão FFmpeg, libjxl, PDF/Office e transcrição existentes |
| Android | `MainActivity.kt`, `Telas.kt`, `AndroidManifest.xml` e Gradle | Compose, SAF, `MediaPlayer` usado por `Previa`, MediaCodec do sistema, JNI e NDK 27, libjxl e transcrição distribuídos pelo pipeline existente |
| Web/PWA | `app/`, `lib/`, `scripts/pwa.mjs` e Worker Cloudflare | Vinext/React, Playwright, Mediabunny, JSquash/libjxl, PDF.js e conversão existentes |
| Plugin | `SmellsLikeTech.Converter.Bridge/Hosting/BridgeServer.cs`, `lib/plugin` e `SmellsLikeTechPlugin.iss` | Ponte Windows pareada com origem permitida e operações enumeradas. Não há extensão de navegador a empacotar |
| Estúdios | Shell WinUI, `ui/Telas.kt` e rotas web `estudio`, `editor/imagem`, `estudio-musical`, `converter` | Os pontos de ingestão recebem arquivos locais, projetos ou URIs conforme cada destino. A sincronização de projetos usa o SLT Cloud já instalado |
| CI e distribuição | `.github/workflows/check.yml`, instaladores Inno Setup, `scripts/android.mjs`, `scripts/instaladores.mjs` | Site no Worker, instaladores no R2, APK do site e AAB com o fluxo de assinatura existente |

O histórico registra falha prévia na fixture `duplicates-v1.json` e limite de
execução do GitHub Actions na run `48112991656`. Baseline web de 10/12 em
`build/player-baseline-web.log`. Rust e targets Windows e Android disponíveis;
target WASM instalado para o Player. A bancada não tem `gst-launch-1.0` no PATH.

## ADR-000

Manter o núcleo do Player em `native/slt-player`, sem substituir o núcleo C++
dos estúdios. Começar pelos decodificadores de plataforma já usados pelo produto
e pelo elemento de mídia no navegador. Medir antes de equiparar esses caminhos
ao GStreamer ou ao caminho avançado WebCodecs. O plugin permanece uma ponte
autenticada e o arquivo selecionado no Player web permanece no navegador. A
[ADR-001](ADR-001.md) detalha a escolha provisória por plataforma e a validação restante.

Os clientes usam GPL-3.0-or-later segundo `LICENSING.md`. Artefatos publicados
precisam oferecer os fontes correspondentes e os avisos de terceiros. Separar
disponibilidade de um decoder do SO de autorização para redistribuí-lo.
