# Dublagem de vídeos e de áudio nos três apps

Troca as falas de um vídeo ou de um áudio por falas em outro idioma, com a música e os efeitos originais. Funciona no
Converter (`video.dublar` e `audio.dublar`), no SLT Player, no Estúdio de Vídeo e, como experimental, no Estúdio Musical. No Android, também nas figurinhas
([figurinhas-legendas-e-dublagem.md](figurinhas-legendas-e-dublagem.md)).
Idiomas: português, inglês, espanhol, chinês, hindi e árabe.

O catálogo é um só: `packages/converter-core/dublagem/dublagem-modelos.json` (arquivos, tamanho, SHA-256, memória, ritmo).
As regras são do núcleo Rust, iguais nos três (`native/slt-player/src/dubbing.rs`, operações 31 a 40, e `dubbing_sync.rs`, 41 e 42).

## Qualidades

| Qualidade | Modelo | Onde roda | O que faz |
| --- | --- | --- | --- |
| Rápida | Supertonic 3 (chinês: Kokoro-82M) | Windows, plugin, Android, navegador | Vozes prontas, uma por personagem, pelo tom da voz original |
| Mantém a voz | Qwen3-TTS 0.6B Base (Q8) | os mesmos, VPS e Colab | Imita a voz de cada pessoa; só português, inglês e espanhol |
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
5. Criar as vozes. Na voz imitada, o Qwen3-ASR ouve cada fala e fica a melhor de até quatro tentativas normais.
   Na Qualidade máxima as tentativas alternam a amostra (a própria fala, pela emoção, e a amostra da pessoa) e, se nenhuma ficar
   clara, a fala vai para o Qwen3-TTS (pt, en e es; no computador, só se o modelo já estiver baixado). O registro `speech.log` guarda
   a clareza de cada tentativa e o resultado avisa quantas falas ficaram pouco claras.
   O CAM++ compara cada tomada com a voz original da pessoa: entre as claras fica a mais parecida, e a primeira que sair
   muito diferente (menos de 0,4) ganha outra chance. Uma tomada que vira apito ou ronco parado é recusada (`collapsed`).
   Se nenhuma tentativa produzir áudio aceito, há duas chances extras só para a fala que falta. A primeira usa,
   se disponível, outra fala já dublada da mesma pessoa com nota de pelo menos 0,75 e duração de 1 a 12 s.
   A segunda usa uma amostra original. Ambas passam pela mesma conferência de idioma. A fala que ainda assim não sair fica com a
   voz original, e o resultado avisa quantas foram: uma fala ruim não derruba mais a dublagem inteira. Em Rápida, uma tomada vazia é refeita
   a 85% da velocidade com a mesma voz.
6. Misturar sobre o som original e gravar. O vídeo não é recodificado; o som original fica como segunda faixa.

Cada etapa pronta fica guardada por arquivo e opções: cancelar, fechar ou reiniciar não perde o trabalho. O andamento tem
porcentagem e tempo restante (`DubbingClock`, `RelogioDaDublagem`, `Relogio`), que aprendem o ritmo da máquina.

## Voz, idioma e pausas a partir da 1.0.67

A opção **Mantém a voz** usa amostras de quem fala e é o padrão para novos trabalhos em português, inglês e espanhol. Respeite a escolha salva. **Rápida** usa vozes prontas.
O núcleo separa frases com pausas de pelo menos 750 ms e considera o tom na identificação de quem fala.
Uma pergunta e sua resposta às vezes entram na mesma frase. Por isso o CAM++ recebe os trechos entre pausas
individualmente, ainda que sejam traduzidos juntos. Em uma frase com pessoas diferentes, cada trecho tem sua própria
janela de referência. Quando há dois trechos contínuos de pelo menos 1,3 s da mesma pessoa, as tentativas alternam entre eles.
Acima de 4.000 trechos, limite da identificação, ou em trabalhos antigos com o elenco salvo, vale a identificação por frase.
Quando a voz imitada se afasta do registro da pessoa, o ajuste é limitado a cerca de um semitom. O ajuste de tempo compensa essa mudança.
O modo automático pode confundir pessoas falando juntas. O controle de quantidade de pessoas não separa vozes sobrepostas.

A trilha dublada soma o fundo e as tomadas. Não volta a incluir a voz original nas lacunas da transcrição, o que também pode tirar risos e respirações.
A voz original só permanece nas falas que nenhuma voz conseguiu dizer. Um ruído de ambiente muito leve, no máximo o que a gravação já tinha,
preenche as pausas, para não haver silêncio digital, e cada tomada entra em 12 ms e sai em 45 ms.
Ainda podem sobrar sons de voz no fundo se a separação for incompleta. A faixa original permanece disponível quando selecionada.
Um filtro de palavras características de português e inglês pede nova tradução e rejeita tomadas com sinais de troca de idioma.
É uma heurística, sujeita a falhas de reconhecimento e a falsos positivos. A versão do cache de trabalho passou a 6 na 1.0.69.

## Sincronia com a voz original

Cada **parte** da voz nova começa e termina junto com a parte correspondente da voz original. Uma parte é o que se fala entre duas
pausas audíveis; uma **frase** (até 10 s e seis partes) é o que se traduz e o que vira legenda.

1. **Onde a voz soa** vem do volume da voz separada, a cada 20 ms, e não dos tempos do reconhecedor (o Whisper arredonda e erra por
   até 3 s; o Qwen3-ASR não dá tempo nenhum). Pausa a partir de 0,28 s; em trechos com mais de 2,8 s, também as micropausas de 0,12 s.
2. **O que foi dito em cada parte** (`share`, operação 41): programação dinâmica que casa a duração das palavras com a de cada
   trecho, prefere cortar na pontuação e evita terminar numa palavrinha ("o", "e"). O que nenhuma voz explica é descartado.
3. **A tradução** leva as marcas `|` nos mesmos pontos da frase e o Hy-MT3 as devolve no lugar certo. Sem elas, ou se uma parte
   ficar impossível de dizer no tempo, `allot` redistribui as palavras. Continua o pedido de uma versão mais curta quando não cabe.
4. **Cada parte tem a sua tomada** (operação 42 abre as frases em partes). O Supertonic e o Kokoro são chamados de novo no ritmo
   certo, porque falar mais rápido soa melhor que esticar; o resto é acertado por `fit`, que tira as pausas que o original não tem
   e o sopro antes da primeira palavra e estica entre 0,75× e 1,6×. A voz imitada não aceita ritmo: a tentativa muito longa ou muito curta perde nota e é refeita.
   A amostra da voz imitada alterna entre um trecho contínuo de 3 a 10 s da pessoa com a transcrição dele (`citacao`, de preferência um que
   termine uma frase; sem ele, o texto ganha o ponto que falta) e vários trechos dela juntos. O VoxCPM2 segue com **um trecho só**.
5. **O som começa no zero do vídeo** mesmo quando a trilha começa depois (`aresample=async=1:first_pts=0`; no site, o início da trilha).
   Vale também para "Tirar ou isolar a voz" de vídeo.

Para medir: `scripts/medir-sincronia-dublagem.py <original> <dublado>` (Python com `sherpa-onnx` e o Spleeter dele) separa a voz dos dois arquivos e compara os trechos.
Medições de 27/12/2026 no arquivo entregue, comparando onde cada voz soa (começo e fim de cada trecho falado):

| Onde | Material | Começo: mediana / pior | Fim: mediana / pior |
| --- | --- | --- | --- |
| Antes (0.9.57, Rápida) | narração pt→en | — / 3,13 s | — / 1,94 s |
| Plugin por HTTP, Rápida | narração pt→en | 0,02 / 0,10 s | 0,02 / 0,08 s |
| Windows, Mantém a voz | narração pt→en | 0,02 / 0,06 s | 0,07 / 0,22 s |
| Android (emulador), Rápida, som 0,5 s atrasado | narração pt→en | 0,02 / 0,04 s | 0,02 / 0,14 s |
| Android (emulador), Rápida | cena de filme en→pt, com risos e ruídos | 0,02 / 0,60 s | 0,08 / 0,82 s |
| Navegador, Rápida | a mesma cena | 0,02 / 2,16 s | 0,10 / 2,30 s |

Os piores casos da cena vêm de risos e ruídos, que não são falas e não são dublados. Limites: fala muito mais curta que a tradução
(menos de 1 s) pode invadir um pouco do silêncio seguinte, e a voz imitada ainda erra algumas palavras soltas em cenas ruidosas.
Na mesma cena, a troca da amostra levou as falas pouco claras de 3 para 1 e o tempo de 24 para 7 minutos.

## O que o celular precisa ter (Android, a partir da 1.0.69)

O aplicativo mede memória, processador e placa de vídeo (`CapacidadeDoAparelho.kt`) e mostra o resultado em "Seu celular". A placa aparece só
para informar: a dublagem usa o processador. As exigências ficam no catálogo, em `celular`:

| Qualidade | Memória | Processador |
| --- | --- | --- |
| Rápida | 6 GB | ARM de 64 bits, 2 núcleos de 2 GHz |
| Mantém a voz | 8 GB (12 GB é o ideal) | ARM de 64 bits com `asimddp`, 4 núcleos de 2,2 GHz |

Aparelho de referência: POCO X7 Pro de 12 GB (Dimensity 8400-Ultra). Quem não atende vê o motivo e o link da versão para PC, e a geração fica
bloqueada em todas as telas e também em trabalho retomado (`exigir`). O que o sistema não informa não bloqueia ninguém.

## Troca do ZONOS3-Mini pelo Qwen3-TTS (30/12/2026)

O ZONOS3 às vezes devolvia um ronco ou apito parado no lugar da fala e errava palavras. Em 408 falas (68 por modelo), ouvidas pelo Whisper small, saíram claras
100% das do Qwen3-TTS 1.7B e 87% das do ZONOS3. O 0.6B, que cabe no celular, chegou a 97% com a amostra só de som e a 98 a 100% com um trecho longo transcrito.
Licença Apache-2.0. Pesos: 1,23 GB (eram 2,0 GB). Os arquivos do ZONOS3 continuam no R2 para as versões antigas.

**Velocidade.** O decodificador do Qwen3-TTS trabalha em janelas fixas de 5,8 s de áudio e cobra a janela inteira até de "Hello."; com a amostra
transcrita (`citacao`) são duas. Medido em 31/12/2026: 20 s por segundo de fala num i5-6500 (Windows) e uns 45 s no navegador, sem placa de vídeo.
O navegador usa os mesmos pesos em BF16 (`web` no catálogo, feitos por `scripts/voz-para-o-navegador.py`): o WebAssembly não tem instruções para F16, e
a fala com citação caiu de 108 para cerca de 50 s. O som difere em 31 a 43 dB abaixo da voz, sem diferença audível. O motor do navegador tem no máximo
4 GB e não devolve tudo depois de uma fala: `dizer`, em `lib/converter/pagina/dublagem.ts`, o reabre quando a memória acaba.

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
