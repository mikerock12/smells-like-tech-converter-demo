# Desempenho

O probe lê no máximo 64 KiB e as trilhas de mídia avançam pelo decoder do
dispositivo. O DSP estéreo pré-aloca seu buffer de processamento no AudioWorklet.
Equalizadores de ganho nulo pulam o filtro e a UI recebe medição de pico em
frequência limitada. As prévias de imagem, PDF e texto são carregadas por tipo.

`scripts/player/test-browser.mjs` mede a navegação até o botão de abertura e a
seleção da fixture WAV até o avanço do relógio de reprodução. O teste não mede
latência entre o dispositivo de áudio e o alto-falante. Em uma execução
do componente com Chrome headless 158.0.8127.108 no Windows, a navegação levou
2.422 ms, a seleção de WAV até o avanço do relógio 1.826 ms e a de WebM 800 ms.
O WebM tem apenas 128 × 72 pixels. `build/player-browser-component.log` guarda
as medições dessa execução, sem cálculo de P95.

O site compilado servindo localmente pelo Wrangler, no Firefox 153 headless,
registrou 2.034 ms para navegação, 2.099 ms da seleção até o relógio do WAV e
517 ms até o relógio do WebM. O log está em `build/player-browser-final-firefox.log`.
No Chrome 158 headless com sandbox, a mesma sequência registrou 1.482 ms,
2.131 ms e 367 ms. O log está em `build/player-browser-final.log`.

No Chromium 158.0.8127.109, `scripts/player/test-reopen.mjs` completou
100 ciclos de abrir, reproduzir e fechar o WebM de 128 × 72 no build
`82f7c59c4fde`. Da seleção do arquivo ao avanço do relógio, P50 de 227 ms
e P95 de 246 ms. O heap JS após coleta de lixo passou de 5.433.436 para
6.120.972 bytes. O log está em `build/player/session-reopen.log`.
[DevTools Protocol](https://chromedevtools.github.io/devtools-protocol/tot/Performance/)

## Integração de 13/12/2026

Veja os ensaios de áudio e vídeo
e as medições de plataforma.
As medições individuais foram feitas nas branches de origem, antes da integração.
No AVD, o ensaio de plataforma mediu abertura de 1.182 ms, busca de 62 ms e
PSS de 115.550 KiB. A sequência de 100 ciclos web mediu 246 ms no P95 do relógio
e aumento de 970.476 bytes de heap após coleta. Não extrapolar latências de
emulador para dispositivos físicos nem usar heap JS como RSS do navegador.

O teste de cliques e flashes excedeu a meta inicial de 80 ms em alguns eventos
com WARP e no AVD. A [matriz](SUPPORT_MATRIX.md) registra as medições e as
restrições antes de uma alegação de suporte a HDR, 4K60 ou reprodução prolongada.
