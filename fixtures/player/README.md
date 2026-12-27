# Mídias sintéticas para o Player

As fixtures foram geradas para este repositório e podem ser redistribuídas com
seus testes. O vídeo usa padrões do filtro `testsrc2` e um tom de 440 Hz. A
imagem usa um quadro do mesmo filtro. Nenhuma mídia comercial foi usada.

```powershell
ffmpeg -f lavfi -i testsrc2=size=128x72:rate=12 -f lavfi -i sine=frequency=440:sample_rate=48000 -t 2 -threads 1 -c:v libvpx -deadline good -b:v 64k -c:a libopus -b:a 24k fixtures/player/vp8-opus.webm
ffmpeg -f lavfi -i testsrc2=size=64x40:rate=1 -frames:v 1 -threads 1 quadro.png
cjxl quadro.png fixtures/player/static-8bit.jxl -d 0
```

`vp8-opus.webm` tem 128 × 72, 12 fps, áudio mono Opus com 48 kHz e duração de
cerca de 2 segundos. `static-8bit.jxl` é JPEG XL lossless a partir de PNG de 8
bits, 64 × 40. A velocidade e o desempenho em conteúdo real precisam de
benchmarks com arquivos maiores. `scripts/player/test-browser.mjs` gera as
outras fixtures sem depender de mídia externa.

`two-audio-tracks.webm` tem 128 × 72, 24 fps, cinco segundos e duas trilhas
Opus mono de 48 kHz. Os tons de 440 Hz e 660 Hz têm níveis diferentes para
verificar que a seleção muda o PCM que sai do motor.

```powershell
ffmpeg -f lavfi -i 'testsrc2=s=128x72:r=24:d=5' -f lavfi -i 'aevalsrc=0.045*sin(2*PI*440*t):s=48000:d=5' -f lavfi -i 'aevalsrc=0.42*sin(2*PI*660*t):s=48000:d=5' -map '0:v' -map '1:a' -map '2:a' -c:v libvpx -crf 35 -b:v 0 -threads 1 -c:a libopus -b:a 36k -metadata:s:a:0 language=por -metadata:s:a:0 title=440Hz -metadata:s:a:1 language=eng -metadata:s:a:1 title=660Hz -fflags +bitexact fixtures/player/two-audio-tracks.webm
ffmpeg -i fixtures/player/two-audio-tracks.webm -map '0:a' -c:a aac -b:a 48k -movflags +faststart fixtures/player/two-audio-tracks.m4a
```

Os pacotes em `documents/` são exemplos sintéticos de DOCX, XLSX, PPTX, ODT,
ODS, ODP e EPUB. `planilha.xlsx` guarda um valor calculado e deixa uma coluna
vazia. As entradas de `slides.pptx` e `livro.epub` têm uma ordem diferente da
ordem de leitura. O corpus inclui um ZIP comum e casos para conferir o limite
de expansão, a recusa de entidades XML externas e a resolução de caminhos EPUB.
As duas fixtures RTF no mesmo diretório conferem Windows-1252, Unicode,
alternativas de texto e a recusa de um bloco binário truncado. A URL e o objeto
da fixture são dados sintéticos para confirmar o isolamento da prévia.

```powershell
python scripts/player/make-document-fixtures.py
cargo test --manifest-path native/slt-player/Cargo.toml --features documents --locked
```

`faixas-e-legendas.webm` tem 40 s de padrão de vídeo, duas faixas de áudio mudas
(português e inglês) e duas legendas WebVTT, para os menus ao lado da barra de busca.
`musica-de-teste.flac` tem 20 s de tom sintético, para o espectro da música: o ensaio
abre o navegador sempre sem som. Os dois não têm conteúdo de terceiros.
