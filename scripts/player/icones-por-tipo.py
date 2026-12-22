"""Gera os ícones do SLT Player por tipo de arquivo: o guaxinim do Converter com um selo.

Uso: python scripts/player/icones-por-tipo.py
Saída: desktop/src/SmellsLikeTech.Converter.Desktop/Assets/player-{audio,video,image,document}.ico
"""
from pathlib import Path
from PIL import Image, ImageDraw

RAIZ = Path(__file__).resolve().parents[2]
ASSETS = RAIZ / "desktop/src/SmellsLikeTech.Converter.Desktop/Assets"
BASE = Image.open(ASSETS / "icon-256.png").convert("RGBA").resize((256, 256), Image.LANCZOS)
CORES = {"audio": (236, 72, 153), "video": (59, 130, 246), "image": (34, 197, 94), "document": (245, 158, 11)}
TAMANHOS = [(16, 16), (24, 24), (32, 32), (48, 48), (64, 64), (128, 128), (256, 256)]


def selo(tipo: str) -> Image.Image:
    s = Image.new("RGBA", (120, 120), (0, 0, 0, 0))
    d = ImageDraw.Draw(s)
    d.ellipse((2, 2, 118, 118), fill=CORES[tipo] + (255,), outline=(255, 255, 255, 255), width=8)
    b = (255, 255, 255, 255)
    if tipo == "audio":
        d.rectangle((62, 28, 72, 78), fill=b)
        d.polygon([(72, 28), (92, 36), (92, 48), (72, 42)], fill=b)
        d.ellipse((38, 66, 70, 92), fill=b)
    elif tipo == "video":
        d.rounded_rectangle((26, 38, 78, 82), radius=8, fill=b)
        d.polygon([(80, 52), (98, 40), (98, 80), (80, 68)], fill=b)
    elif tipo == "image":
        d.rounded_rectangle((24, 30, 96, 90), radius=8, outline=b, width=8)
        d.polygon([(32, 84), (54, 56), (68, 72), (78, 62), (90, 84)], fill=b)
        d.ellipse((70, 38, 84, 52), fill=b)
    else:
        d.polygon([(34, 22), (74, 22), (90, 38), (90, 98), (34, 98)], fill=b)
        for y in (50, 64, 78):
            d.rectangle((44, y, 80, y + 6), fill=CORES[tipo] + (255,))
    return s


for tipo in CORES:
    icone = BASE.copy()
    icone.alpha_composite(selo(tipo), (136, 136))
    destino = ASSETS / f"player-{tipo}.ico"
    icone.save(destino, format="ICO", sizes=TAMANHOS)
    print(destino.relative_to(RAIZ), destino.stat().st_size)
