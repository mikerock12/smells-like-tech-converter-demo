# Dublagem de vídeos e de áudio nos três apps

Troca as falas de um vídeo ou de um áudio por falas em outro idioma, com a música e os efeitos originais. Funciona no
Converter (`video.dublar` e `audio.dublar`), no SLT Player, no Estúdio de Vídeo e, como experimental, no Estúdio Musical. No Android, também nas figurinhas
([figurinhas-legendas-e-dublagem.md](figurinhas-legendas-e-dublagem.md)).
Idiomas: português, inglês, espanhol, chinês, hindi e árabe.

O catálogo é um só: `packages/converter-core/dublagem/dublagem-modelos.json` (arquivos, tamanho, SHA-256, memória, ritmo).
As regras são do núcleo Rust, iguais nos três (`native/slt-player/src/dubbing.rs`, operações 30 a 40).

## Qualidades

| Qualidade | Modelo | Onde roda | O que faz |
| --- | --- | --- | --- |
| Rápida | Supertonic 3 (chinês: Kokoro-82M) | Windows, plugin, Android, navegador | Vozes prontas, uma por personagem, pelo tom da voz original |
| Mantém a voz | ZONOS3-Mini | os mesmos, VPS e Colab | Imita a voz de cada pessoa; só português, inglês e espanhol |
| Qualidade máxima | VoxCPM2 | Windows com placa de 8 GB, VPS e Colab | Imita voz, emoção e jeito de cada fala |
| Música cantada (experimental) | ACE-Step 1.5 | Windows com placa NVIDIA de 12 GB, VPS e Colab | Recria a música com a letra em outro idioma |

Requisitos e tempos para o cliente: tabela em `/converter/dublar-video` e `/converter/dublar-audio`
(`app/converter/RequisitosDaDublagem.tsx`) e, em cada app, ao lado de cada qualidade, com a conta feita para o arquivo escolhido.
Mudou o catálogo ou o ritmo medido? Mude a tabela também.

## Etapas

1. Separar a voz da música e dos efeitos (Spleeter; RoFormer na máquina remota).
2. Entender as falas (Whisper no Windows; Qwen3-ASR no Android e no navegador). A legenda salva no SLT Player vale mais.
3. Descobrir quem fala (CAM++).
4. Traduzir (Hy-MT3 1.8B), com uma segunda versão mais curta quando não cabe no tempo. **Não envie a frase anterior como contexto:**
   o tradutor a repetia (7 de 24 frases erradas; sem ela, nenhuma). Endereço de site ou e-mail da fala original prevalece na tradução.
5. Criar as vozes. Na voz imitada, o Qwen3-ASR ouve cada fala e ela é refeita até 4 vezes; fica a melhor.
   Na Qualidade máxima as tentativas alternam a amostra (a própria fala, pela emoção, e a amostra da pessoa) e, se nenhuma ficar
   clara, a fala vai para o ZONOS3 (pt, en e es; no computador, só se o modelo já estiver baixado). O registro `speech.log` guarda
   a clareza de cada tentativa e o resultado avisa quantas falas ficaram pouco claras.
6. Misturar sobre o som original e gravar. O vídeo não é recodificado; o som original fica como segunda faixa.

Cada etapa pronta fica guardada por arquivo e opções: cancelar, fechar ou reiniciar não perde o trabalho. O andamento tem
porcentagem e tempo restante (`DubbingClock`, `RelogioDaDublagem`, `Relogio`), que aprendem o ritmo da máquina.

## Música cantada

- É uma **versão nova**: a melodia, a harmonia e o tempo seguem o original, e a voz e os instrumentos são recriados.
- A letra é entendida, traduzida por estrofe (o refrão uma vez só) e enviada com `[Verse]` e `[Chorus]`. A pessoa pode
  escrever a própria letra. A letra usada sai em `.letra.txt` ao lado, para corrigir um verso e refazer.
- De 10 segundos a 6 minutos. Máquina remota: etapa `canto` do `desktop/remote/slt_motor.py`. No computador: o mesmo programa
  por `LocalSinger.cs`, num Python à parte instalado no primeiro uso (`Models/dublagem/canto`, uns 14 GB), que dá para apagar na tela.
- Bibliotecas e pesos com versão e SHA-256 fixos. `USE_HUB_KERNELS=NO`: o transformers não pode baixar código por conta própria.
- **fp16 devolve silêncio**; o modelo roda em bf16 e o VAE em float32, aos pedaços de 12 s.
- A execução no computador nunca foi testada numa placa de verdade: o PC de desenvolvimento não tem NVIDIA.

## Preparar para compilar

`python scripts/dublagem.py windows` e `python scripts/dublagem.py android` baixam o motor (`llama.cpp` b13678) com SHA-256 fixo.
Os pesos ficam no R2, em `modelos/dub-*`. A máquina remota baixa da origem pública (`url` ou `origem` no catálogo).

## Regras de uso

Vozes e músicas criadas por IA levam essa informação no arquivo. Os pesos do Supertonic têm regras de uso (Open RAIL-M),
repassadas em `/modelos/dublagem-creditos.txt` e nos Termos. A tela pede autorização para imitar a voz de alguém.

**Denunciar conteúdo criado por IA:** a Google Play exige que app que cria voz por IA receba a denúncia sem sair do app. O botão fica
nas opções da dublagem dos três apps (`DenunciaDeIa.kt`, `AiContentReport.cs`, `DenunciarConteudoDeIa.tsx`) e envia a
`POST /api/denuncia-ia` só o motivo, a versão, a qualidade e o idioma, todos de listas fechadas. O aviso chega por e-mail a converter@.
Não tire o botão nem publique o app antes de a rota estar no ar.
