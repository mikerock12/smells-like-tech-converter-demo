# Barra de reprodução e espectro do SLT Player

A partir do Android 1.0.64, do Windows 0.9.57 e do site de 26/12/2026. O que se usa durante a reprodução fica ao lado
da barra de busca, igual na janela e na tela cheia; as configurações guardam só o ajuste fino.

## Vídeos HDR de celular no Windows

Em alguns computadores o Windows abre a trilha de áudio de um vídeo HEVC com HDR10
sem apresentar a imagem nem avisar que houve falha. Nos vídeos HEVC com BT.2020 e PQ,
o SLT Player usa o FFmpeg para decodificar a imagem quando os dois executáveis estão
disponíveis em Configurações → Motores. O ffprobe confirma o codec e a orientação.
O arquivo original é preservado. A saída de vídeo desse decodificador é NV12 de 8 bits,
sem reprodução dos metadados dinâmicos de HDR10+.

Para conferir a imagem sem abrir janelas, indique em `SLT_TESTE_VIDEO_HDR` um vídeo
HEVC PQ vertical com áudio e execute `VideoHdrDeCelularEntregaImagemVerticalComSom`.
O teste lê os pixels de oito quadros no Windows e verifica a orientação e a trilha de som.

## O que há na barra

- **Faixa de áudio:** idioma, título e número de canais de cada faixa. Trocar mantém a posição.
- **Legendas:** Desativada, legendas do próprio arquivo, as que já foram abertas neste vídeo, Segunda legenda, Abrir
  legenda… e Mais opções de legenda (automática, tradução, sincronia e aparência).
- **Velocidade, volume e tela cheia.**
- Com um menu aberto, os controles não somem. A legenda sobe quando eles aparecem.
- No site e no Windows os menus funcionam pelo teclado (setas, Início, Fim e Esc).

## Onde está

| | Android (`player/`) | Windows (`Desktop/`) | Site |
| --- | --- | --- | --- |
| Menus | `MenusDoPlayer.kt` | `Controls/PlayerTransportBar.xaml`, `Pages/PlayerPage.Transport.cs` | `app/player/MenuDaBarra.tsx`, `MediaPreview.tsx` |
| Faixas | `ServicoDoPlayer.kt` | `PlayerFfmpegInfo.Tracks` | `lib/player/audio-tracks.ts` |
| Espectro | o que já existia | `Services/PlayerSpectrumFollower.cs`, `Controls/PlayerAudioVisual.cs` | `lib/player/spectrum.ts`, `app/player/MusicStage.tsx` |

- **Espectro da música:** aparece sozinho. O Windows e o site leem o arquivo uma segunda vez, só para desenhar; a
  reprodução não passa por esse caminho. Antes, no Windows, ele só existia dentro do painel de áudio avançado, com a
  opção "Visualizar áudio" desligada.
- **Site:** o navegador não troca de faixa na reprodução comum. Escolher outra faixa liga a decodificação avançada
  (WebCodecs). Sem suporte aos codecs do arquivo, a faixa aparece desligada no menu.
- **Android, cópia de reserva do FFmpeg:** leva todas as faixas de áudio, e não só a primeira.

## Cuidados no Windows

- **Trocar de arquivo:** espere `PreviewMedia.SettledAsync()` antes de abrir o próximo. Abrir um arquivo enquanto outra
  linha de execução descarta o `MediaPlayer` parava a tela para sempre.
- **Volume no áudio avançado:** é aplicado ao PCM. `WasapiOut.Volume` falha na linha de execução da tela (`E_NOINTERFACE`) e impedia o
  áudio avançado de ligar em música.
- `PlaybackSession.BufferingProgress` lança exceção em alguns formatos locais: use `Buffered()`.

## Testes

`MenusDaBarraTest` e `FaixasDeAudioTest` (Android), `PlayerFfmpegMediaTests` (.NET), `tests/player-barra.test.mjs` e
`scripts/player/test-browser-barra.mjs` (Chromium e Firefox, sempre mudos). A prova da tela do Windows roda num desktop
isolado.
