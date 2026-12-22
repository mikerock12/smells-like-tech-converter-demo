# SLT Player · matriz de suporte de 13/12/2026

Converter e plugin 0.9.42, Android 1.0.52 (77), web/PWA e ABI 1.
A extensão e a assinatura orientam a abertura. A reprodução depende também
do codec, do perfil e do dispositivo. Veja as [fixtures](support-matrix.json)
e o relatório da integração.

| Fase | Caminho implementado | Cobertura e limites |
| --- | --- | --- |
| P00 | [Inventário](INVENTORY.md) e [decisões](ADR-001.md) | Baseline anterior à integração e testes de regressão locais. |
| P01 | WinRT/Media Foundation, Media3 e navegador | Medições de referência. A aceleração efetiva depende do dispositivo. |
| P02 | Núcleo Rust com ABI C, JNI e WASM, protocolo v1 | Probe limitado, sessão, comandos e validação de fontes. Domínios remotos na web dependem da ponte e das permissões de rede. |
| P03 | Transporte, fila, capítulos, saltos, A/B, marcadores e trilhas | Avanço de quadro aproximado em alguns caminhos. O teste de flashes mede relógios de software. |
| P04 | Tempo e tom, EQ, matriz de canais, reamostragem, medidores e FFT | Sinais sintéticos e análise de PCM. A taxa entregue ao dispositivo pode diferir da taxa do processamento. |
| P05 | Geometria, filtros, tela cheia, capturas PNG e JXL | Metadados PQ/HLG e saída SDR. HDR físico e 4K60 sem certificação. Detalhes de A/V. |
| P06 | Imagens, JPEG XL, animações, zoom, metadados e exportação | Corpus e backends. Uma prévia SDR não assegura a profundidade original. Formatos especiais podem exigir o plugin. |
| P07 | Editor com abas, recuperação, revisão e cópia, CSV, JSON, Markdown e codificações | Texto grande em leitura paginada. PDF com busca na camada textual. Office, OpenDocument, EPUB e RTF em prévia textual. |
| P08 | Duas legendas de texto, SRT, VTT, ASS/SSA, TTML, Whisper e OPUS-MT | Formatos, cache e tradução. A transcrição web exige a ponte. Sem garantia de fidelidade de estilos ou de legendas bitmap. |
| P09 | Encaminhamento, retorno dos estúdios e sessão | Backup de preferências e descritores opcional. Permissões de arquivos ficam no dispositivo. |
| P10 | Temas, atalhos, registro opcional e Abrir com | Instalação, atualização e remoção de associações com AppId de QA. WinUI compilado, inspeção visual dependente de desktop isolado. |
| P11 | Android SAF, intents, serviço de mídia, PiP e gestos | Roteiro de celular para Bluetooth, chamadas, sensores e gerenciadores de fabricantes. |
| P12 | Web padrão e WebCodecs, PWA, Media Session e plugin local | Navegadores sem WebCodecs dependem dos codecs nativos. Associação real da PWA depende da instalação pelo SO. O plugin usa serviço local, sem extensão MV3. |
| P13 | Entradas inválidas, dependências e [limites](SECURITY.md) | Ensaios determinísticos. Sem fuzzing contínuo, segunda máquina Windows ou ensaio prolongado de 30 min em hardware dedicado. |
| P14 | [Distribuição e retorno](RUNBOOK.md) | O titular envia o AAB e as [notas](../../android/play/ficha-1.0.52.md) à Play. |

## Desempenho e evidência

A meta inicial de 80 ms de desvio A/V não foi atingida em todas as bancadas.
O ensaio de flashes registrou até
147,1 ms no Windows com WARP, 88 ms no AVD, 42 ms no Chromium e 63 ms no Firefox.
Na rodada integrada, os máximos foram 97 ms no AVD, 64 ms no Chromium
e 47 ms no Firefox. Esses valores são amostras de relógios de software.
O P95 em saída física continua sem comprovação. Não há
certificação de sincronismo em equipamentos diferentes. Safari e Dolby Vision
ficam fora da matriz. O envio à loja e o teste no celular foram reservados ao
titular no roteiro.

## Distribuição aprovada no escopo da matriz

A aprovação de distribuição abrange as versões abaixo com os limites acima.
O relatório distingue a execução inicial das repetições.

| Arquivo | Bytes | SHA-256 |
| --- | ---: | --- |
| SmellsLikeTechConverterSetup-0.9.42.exe | 438928554 | `10f2015a6de1f397344adac352f59f92e76b7c35ffb0540dc08773d3d297c346` |
| SmellsLikeTechPluginSetup-0.9.42.exe | 406280350 | `b732b00cdc71b74af98b7b32435f7d2855a79aa7377bef0081af2d2d0b2951d3` |
| SmellsLikeTechConverter-android-1.0.52.apk | 473110307 | `d45aee424495464b9adf317781b0a424854e590d6ae7efee49fcb9d00c9f71d6` |
| SmellsLikeTechConverter-play-1.0.52.aab | 500129228 | `dc5e9e471d9b29c9a3668c15a21071347b4a52865af5025516f1f99e06f5cd77` |
