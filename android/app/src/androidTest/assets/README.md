# Arquivo artificial de teste

`video-com-audio.mp4` contém dois segundos de barras/padrão e tom de 440 Hz, sem dados
de usuário. Foi gerado no computador com FFmpeg, pois o binário Android enxuto não
inclui a entrada de geração `lavfi`:

```sh
ffmpeg -f lavfi -i testsrc=size=320x240:rate=8:duration=2 -f lavfi -i sine=frequency=440:duration=2 -c:v mpeg4 -pix_fmt yuv420p -c:a aac -shortest video-com-audio.mp4
```

O vídeo é empacotado somente no APK de testes, nunca no app publicado.

`animado-2-quadros.gif` tem dois quadros 2×2 (vermelho e depois azul, 100 ms cada, repetição
sem fim), para o teste de GIF animado → JPEG XL animado. Foi gerado com o Pillow:

```python
from PIL import Image
q = [Image.new("P", (2, 2), i) for i in (0, 1)]
for im in q: im.putpalette([255, 0, 0, 0, 0, 255] + [0] * 762)
q[0].save("animado-2-quadros.gif", save_all=True, append_images=q[1:], duration=100, loop=0, optimize=False, disposal=1)
```

`duas-faixas.mkv` é um padrão de vídeo sintético com duas faixas de áudio mudas (português e
inglês) e duas legendas SRT, para os menus de áudio e legendas do SLT Player.
