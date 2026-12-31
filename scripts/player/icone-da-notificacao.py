"""Gera a capa do SLT Player na notificação do Android: o guaxinim com a aura de música e as claquetes de vídeo.

Uso: python scripts/player/icone-da-notificacao.py
Saída: android/app/src/main/res/drawable-nodpi/capa_slt_player.webp
O ícone pequeno, de uma cor só, é o vetor res/drawable/ic_slt_player.xml.
"""
from math import cos, pi, sin
from pathlib import Path

from PIL import Image, ImageDraw, ImageFilter

RAIZ = Path(__file__).resolve().parents[2]
E = 2  # desenha no dobro e reduz: as bordas ficam lisas
L = 512 * E
OURO, LARANJA, CLARO = (255, 196, 40), (255, 122, 0), (255, 244, 220)

capa = Image.new("RGBA", (L, L), (10, 9, 12, 255))
meio = (L / 2, L * 0.47)


def ponto(raio, angulo):
    return meio[0] + raio * cos(angulo), meio[1] + raio * sin(angulo)


# Aura de música: um espectro em volta da cabeça.
aura = Image.new("RGBA", (L, L), (0, 0, 0, 0))
d = ImageDraw.Draw(aura)
BARRAS = 72
for i in range(BARRAS):
    a = 2 * pi * i / BARRAS - pi / 2
    altura = 0.35 + 0.35 * abs(sin(a * 5)) + 0.30 * abs(sin(a * 11 + 1))
    t = (1 + sin(a)) / 2
    cor = tuple(round(x * (1 - t) + y * t) for x, y in zip(OURO, LARANJA)) + (255,)
    d.line([ponto(L * 0.345, a), ponto(L * (0.345 + 0.115 * altura), a)], fill=cor, width=9 * E)
brilho = aura.filter(ImageFilter.GaussianBlur(14 * E))
capa.alpha_composite(brilho)
capa.alpha_composite(brilho)
capa.alpha_composite(aura)

# O guaxinim da marca, recortado do ícone.
base = Image.open(RAIZ / "public/marca/icone-512.png").convert("RGBA")
corte = base.crop((86, 62, 426, 402)).resize((round(L * 0.66),) * 2, Image.LANCZOS)
n = corte.width
mascara = Image.new("L", (n, n), 0)
ImageDraw.Draw(mascara).ellipse((n * 0.012, n * 0.012, n * 0.988, n * 0.988), fill=255)
capa.paste(corte, (round(meio[0] - n / 2), round(meio[1] - n / 2)), mascara.filter(ImageFilter.GaussianBlur(1.5 * E)))


def claquete(largura, espelhada):
    alto = round(largura * 0.92)
    im = Image.new("RGBA", (largura, alto), (0, 0, 0, 0))
    k = ImageDraw.Draw(im)
    borda = round(largura * 0.035)

    def faixa(giro):
        f = Image.new("RGBA", (largura, round(largura * 0.17)), CLARO + (255,))
        g = ImageDraw.Draw(f)
        passo = largura / 4.5
        for i in range(-1, 6):
            x = i * passo
            g.polygon([(x, f.height), (x + passo / 2, f.height), (x + passo / 2 + f.height * 0.8, 0), (x + f.height * 0.8, 0)], fill=(18, 16, 20, 255))
        g.rectangle((0, 0, largura - 1, f.height - 1), outline=OURO + (255,), width=borda)
        return f.rotate(giro, expand=True, resample=Image.BICUBIC, center=None)

    topo = round(alto * 0.40)
    k.rounded_rectangle((0, topo, largura - 1, alto - 1), radius=round(largura * 0.07), fill=(24, 21, 27, 255), outline=OURO + (255,), width=borda)
    im.alpha_composite(faixa(0), (0, topo))
    aberta = faixa(13)
    im.alpha_composite(aberta, (0, max(0, topo - aberta.height + round(largura * 0.045))))
    cx, cy, r = largura / 2, topo + (alto - topo) * 0.66, largura * 0.12
    k = ImageDraw.Draw(im)
    # A abertura espelha; a seta de reproduzir aponta sempre para a direita.
    lado = -1 if espelhada else 1
    k.polygon([(cx - lado * r * 0.75, cy - r), (cx - lado * r * 0.75, cy + r), (cx + lado * r, cy)], fill=OURO + (255,))
    return im.transpose(Image.FLIP_LEFT_RIGHT) if espelhada else im


for espelhada in (False, True):
    c = claquete(round(L * 0.31), espelhada).rotate(-9 if espelhada else 9, expand=True, resample=Image.BICUBIC)
    x = L - c.width - round(L * 0.025) if espelhada else round(L * 0.025)
    y = L - c.height - round(L * 0.02)
    sombra = Image.new("RGBA", (L, L), (0, 0, 0, 0))
    sombra.paste((0, 0, 0, 220), (x, y), c.getchannel("A"))
    capa.alpha_composite(sombra.filter(ImageFilter.GaussianBlur(9 * E)))
    capa.alpha_composite(c, (x, y))

destino = RAIZ / "android/app/src/main/res/drawable-nodpi/capa_slt_player.webp"
destino.parent.mkdir(exist_ok=True)
capa.convert("RGB").resize((512, 512), Image.LANCZOS).save(destino, "WEBP", quality=90, method=6)
print(destino.relative_to(RAIZ), destino.stat().st_size)
