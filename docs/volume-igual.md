# Mesmo volume nas músicas de uma pasta, e o lote por pasta

A pessoa escolhe a pasta e todas as músicas saem no mesmo volume, em `<pasta> - mesmo volume`, com as mesmas subpastas. As
originais não mudam. Windows (`audio.normalize`), Android (`AUDIO_MESMO_VOLUME`) e site (`audio.normalizar`). O mesmo seletor de
pasta serve a qualquer conversão nos três: aí a saída fica em `<pasta>`, sem o sufixo.

## Regra comum

- `packages/converter-core/volume-igual.mjs`, com os casos em `volume-igual-casos.json` (`node scripts/volume-igual-casos.mjs`;
  `--conferir`). Espelhos: `LoudnessPlan.cs` e `BatchFolder.cs`, `VolumeIgual.kt`; `slt_motor.py` repete as contas na máquina remota.
- Mede em LUFS (EBU R128), aplica **um ganho só** na música inteira e segura picos acima de −1 dBTP. Quando o limitador age, mede
  de novo e completa pelo que cada dB rendeu (`completarGanho`, até três medidas). Alvos: −11, −14 (padrão), −16 e −18 LUFS. O ganho não passa de 20 dB, para não levantar só ruído.
- **Mono é medido como soa nas duas caixas** (`loudnorm=dual_mono=true`). Sem isso, música mono saía uns 3 dB mais alta que as
  estéreo. O Windows e o plugin até a 0.9.55 têm esse defeito; a correção está no código e sai na próxima versão deles.
- O formato é o da música, com taxa de bits igual ou maior. Etiquetas e capa ficam; o ReplayGain antigo é apagado, senão o
  tocador mudaria o volume de novo. OGG e Opus perdem a capa.
- Uma música que falhe não para as outras. Arquivos escondidos e pastas "- mesmo volume" ficam de fora. Até 5.000 arquivos.

## Windows

**Início → Mesmo volume nas músicas** e **Vários arquivos**. Um trabalho por música, com a chave da VPS ou do Colab. WMA vira M4A.

## Android

- **Início → Mesmo volume nas músicas**, ou **Escolher uma pasta** na tela de conversão. Seletor do sistema (`OpenDocumentTree`), com a
  permissão da árvore guardada, para o lote poder ser retomado. O Android não libera a pasta Downloads inteira, só as de dentro.
- `PastaEscolhida.kt` lê a pasta fora da tela. O lote é **um** trabalho no serviço em primeiro plano: a notificação mostra "Arquivo 3
  de 120". Os endereços dos arquivos de uma pasta não vão no `Intent` do serviço (milhares estouram o limite do sistema).
- A subpasta de saída vale pela coroutine (`Saida.naPasta`), em `Downloads/SmellsLikeTech/<pasta>`. Vale para todas as conversões.
- Ao retomar um lote interrompido, os arquivos já prontos não são refeitos (`RegistroRecuperavel.feitos`).

## Site

- `/converter/mesmo-volume-nas-musicas`: escolher ou arrastar a pasta. No fim, **Baixar tudo em .zip** (em partes de até 3,5 GB) ou
  **Salvar numa pasta** (só Chrome e Edge). Celulares sem seletor de pasta ficam com "Escolher arquivos".
- A página decodifica e o worker mede, ajusta e grava (`lib/converter/motores/volume.ts`). Não há FFmpeg: a medição e o limitador
  estão em `volume-igual.mjs`. FLAC é gravado pelo `@mediabunny/flac-encoder` (libFLAC), porque nenhum navegador o codifica.
- O limitador do site não achata batidas isoladas: uma faixa só de batidas secas, sem nada entre elas, pode ficar uns 2,5 dB
  abaixo do alvo. O volume mostrado é sempre o medido no resultado.
- OGG sai em Opus, e AAC/MP3 acima de 48 kHz são reduzidos. Som ambiente vira estéreo. O grátis continua em 5 arquivos por vez.
- Lotes com mais de 20 arquivos têm um registro de recuperação só, sem cópia dos arquivos no navegador: ao fechar a página, escolha a
  pasta de novo. Com o plugin ligado, a escolha de quem converte é a mesma das outras ferramentas.

## Testes

- Regra: `tests/volume-igual.test.mjs`, `LoudnessTests.cs`, `VolumeIgualTest.kt`.
- Navegador, sem som: `web-qa.ps1 -Testes scripts/player/test-browser-mesmo-volume.mjs` (Chromium e Firefox; volume, capa e etiquetas
  conferidos pelo FFmpeg).
- Android, pelo seletor de verdade: `PastaNoAparelhoTest` (`avd.ps1 -Dados build/volume/volume`).
