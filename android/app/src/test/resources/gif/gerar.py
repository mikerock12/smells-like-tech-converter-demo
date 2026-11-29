"""Gera os GIFs do LeitorDeGifTest e o esperado de cada quadro composto pelo Pillow.

python -I app/src/test/resources/gif/gerar.py  (na pasta android/)
"""
import base64, json, os, random
from PIL import Image

aqui = os.path.dirname(os.path.abspath(__file__))
random.seed(7)
casos = []

def salvar(nome, quadros, **kw):
    caminho = os.path.join(aqui, nome)
    quadros[0].save(caminho, save_all=True, append_images=quadros[1:], **kw)
    im = Image.open(caminho)
    esperado = []
    for i in range(im.n_frames):
        im.seek(i)
        esperado.append({"ms": im.info.get("duration", 0), "rgba": base64.b64encode(im.convert("RGBA").tobytes()).decode()})
    casos.append({"arquivo": nome, "largura": im.size[0], "altura": im.size[1], "repeticoes": im.info.get("loop", None), "quadros": esperado})

# 1. Dois quadros 2×2 de uma cor (o asset do teste instrumentado).
q = [Image.new("P", (2, 2), i) for i in (0, 1)]
for im in q: im.putpalette([255, 0, 0, 0, 0, 255] + [0] * 762)
salvar("dois-quadros.gif", q, duration=100, loop=0, optimize=False, disposal=1)

# 2. 256 cores ao acaso, 40×30, três quadros inteiros: LZW chega a 12 bits.
pal = [random.randrange(256) for _ in range(768)]
q = []
for _ in range(3):
    im = Image.new("P", (40, 30))
    im.putdata([random.randrange(256) for _ in range(40 * 30)])
    im.putpalette(pal)
    q.append(im)
salvar("ruido-256.gif", q, duration=[50, 120, 200], loop=3, optimize=False, disposal=1)

# 3. Fundo fixo e um quadrado que anda: o Pillow grava só a diferença (quadro parcial com transparência).
q = []
for k in range(4):
    im = Image.new("RGB", (32, 24), (20, 120, 200))
    for y in range(6, 14):
        for x in range(4 + 6 * k, 12 + 6 * k):
            im.putpixel((x, y), (250, 200, 10))
    q.append(im.convert("P", palette=Image.ADAPTIVE, colors=16))
salvar("quadrado-andando.gif", q, duration=80, loop=0, optimize=True)

# 4. Um quadro entrelaçado com gradiente.
im = Image.new("RGB", (33, 17))
im.putdata([(x * 7 % 256, y * 15 % 256, (x + y) * 5 % 256) for y in range(17) for x in range(33)])
salvar("entrelacado.gif", [im.convert("P", palette=Image.ADAPTIVE)], interlace=True)

with open(os.path.join(aqui, "casos.json"), "w", encoding="utf-8") as f:
    json.dump(casos, f)
print([(c["arquivo"], len(c["quadros"])) for c in casos])
