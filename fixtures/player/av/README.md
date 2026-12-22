# Mídia sintética de reprodução

Gere os dois arquivos com `node scripts/player/gerar-av.mjs`. O roteiro usa filtros
do FFmpeg para criar imagens e PCM, sem amostras externas. Cada arquivo tem 5 s,
320 × 180 a 30 quadros/s e áudio mono a 48 kHz. Em 1, 2, 3 e 4 s, o quadro
branco começa junto com o pulso senoidal de 2 kHz. Há dois capítulos, em 0 e 2 s.

`hdr-pq.webm` e `hdr-hlg.webm` são rampas neutras VP9 de 10 bits, com BT.2020 e faixa limitada. A primeira aplica a função PQ à luminância de até 1.000 cd/m². A segunda usa a função de transferência HLG. `node scripts/player/gerar-av.mjs --hdr` regenera só essas rampas.

Os arquivos de teste gerados pelo roteiro são dedicados ao domínio público (CC0).

| Fixture | SHA-256 |
| --- | --- |
| `flash.mp4` | `570e59e2ecfb3be28bc977f6468ff12f45e3f3b999f88d05655b975fd66b96ce` |
| `flash.webm` | `70170a5b022fec80212d49d613a7856144bc7b66e47a0d58bc210e27a048023b` |
| `hdr-pq.webm` | `15e12443d7e7dd146dd44bfcca080e241926761d1cb83e9ec2daa61c4b5cad71` |
| `hdr-hlg.webm` | `52022653d6f83ec5dd6d6d179fb0f8f45b8111f082c573562f8b9c36e83824a2` |
