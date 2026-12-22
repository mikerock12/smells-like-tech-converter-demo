from pathlib import Path
import argparse
import json
import struct
import subprocess
from PIL import Image, TiffImagePlugin

parser = argparse.ArgumentParser()
parser.add_argument("--libjxl", required=True)
parser.add_argument("--ffmpeg", default="ffmpeg")
parser.add_argument("--out", default="fixtures/player/images")
args = parser.parse_args()
out = Path(args.out)
out.mkdir(parents=True, exist_ok=True)
tools = Path(args.libjxl)
width, height = 16, 12

def pnm(path, kind, maxval, channels, depth=2):
    header = (f"{kind}\n" if kind.startswith("P7") else f"{kind}\n{width} {height}\n{maxval}\n").encode()
    body = bytearray()
    for y in range(height):
        for x in range(width):
            values = (x * 255 // (width - 1), y * 255 // (height - 1), (x + y) * 255 // (width + height - 2), 255 if (x + y) % 3 else 80)
            for value in values[:channels]:
                body.extend(round(value * maxval / 255).to_bytes(depth, "big"))
    path.write_bytes(header + body)

def run(tool, *arguments):
    subprocess.run([str(tool), *map(str, arguments)], check=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE)

samples = {}
for bits in (10, 12, 16):
    source = out / f"rgb-{bits}.ppm"
    pnm(source, "P6", (1 << bits) - 1, 3)
    target = out / f"rgb-{bits}.jxl"
    run(tools / "cjxl.exe", source, target, "-d", 0, "-e", 1, "--num_threads=0", f"--override_bitdepth={bits}", "--compress_boxes=0")
    samples[target.name] = {"bit_depth": bits, "float": False, "alpha": False, "grayscale": False, "frames": 1, "sample_rgba16": [65535, 0, 0, 65535]}
    source.unlink()

source = out / "gray-16.pgm"
pnm(source, "P5", 65535, 1)
target = out / "gray-16.jxl"
run(tools / "cjxl.exe", source, target, "-d", 0, "-e", 1, "--num_threads=0", "--override_bitdepth=16", "--compress_boxes=0")
samples[target.name] = {"bit_depth": 16, "float": False, "alpha": False, "grayscale": True, "frames": 1, "sample_rgba16": [0, 0, 0, 65535]}
source.unlink()

source = out / "alpha.pam"
pnm(source, f"P7\nWIDTH {width}\nHEIGHT {height}\nDEPTH 4\nMAXVAL 65535\nTUPLTYPE RGB_ALPHA\nENDHDR", 65535, 4)
target = out / "alpha.jxl"
run(tools / "cjxl.exe", source, target, "-d", 0, "-e", 1, "--num_threads=0", "--override_bitdepth=16", "--compress_boxes=0")
samples[target.name] = {"bit_depth": 16, "float": False, "alpha": True, "grayscale": False, "frames": 1, "sample_rgba16": [65535, 0, 0, 20560]}
source.unlink()

header = b"PF\n16 12\n-1.0\n"
body = bytearray()
for y in range(height):
    for x in range(width):
        for value in (x / 7.5, y / 5.5, 0.25):
            body.extend(struct.pack(">f", value))
source = out / "hdr.pfm"
source.write_bytes(header + body)
target = out / "hdr-float.jxl"
run(tools / "cjxl.exe", source, target, "-d", 0.5, "-e", 1, "--num_threads=0", "-x", "color_space=Rec2100PQ", "--intensity_target=1000", "--compress_boxes=0")
samples[target.name] = {"bit_depth": 32, "float": True, "alpha": False, "grayscale": False, "frames": 1, "color_space": "Rec2100PQ"}
source.unlink()

frames = []
for index, color in enumerate(((255, 0, 0), (0, 255, 0), (0, 0, 255))):
    frame = Image.new("RGBA", (16, 12), color + (255,))
    for x in range(4 + index * 3, 8 + index * 3):
        for y in range(3, 8):
            frame.putpixel((x, y), (255, 255, 255, 128))
    frames.append(frame)
gif = out / "animation.gif"
frames[0].save(gif, save_all=True, append_images=frames[1:], duration=[80, 120, 160], loop=2, disposal=2, transparency=0)
target = out / "animated.jxl"
run(tools / "cjxl.exe", gif, target, "-d", 0, "-e", 1, "--num_threads=0", "--compress_boxes=0")
samples[target.name] = {"bit_depth": 8, "float": False, "alpha": True, "grayscale": False, "frames": 3, "durations_ms": [80, 120, 160], "loops": 2}
run(tools / "djxl.exe", target, out / "animated.png", "--bits_per_sample=8", "--quiet")

avif_frames = [frame.convert("RGB") for frame in frames]
avif_frames[0].save(out / "static.avif", quality=100)
run(args.ffmpeg, "-hide_banner", "-loglevel", "error", "-y", "-i", out / "static.avif", "-vf", "scale=64:48", "-frames:v", "1", "-c:v", "libx265", "-x265-params", "lossless=1", "-tag:v", "hvc1", "-f", "mp4", "-brand", "heic", out / "static.heic")
try:
    avif_frames[0].save(out / "animated.avif", save_all=True, append_images=avif_frames[1:], duration=[80, 120, 160], loop=0)
except (OSError, ValueError):
    run(args.ffmpeg, "-hide_banner", "-loglevel", "error", "-y", "-framerate", "10", "-i", str(out / "frame-%d.png"), "-c:v", "libaom-av1", "-still-picture", "0", out / "animated.avif")

pages = [Image.new("RGB", (16, 12), color) for color in ((255, 0, 0), (0, 255, 0), (0, 0, 255))]
pages[0].save(out / "multipage.tiff", save_all=True, append_images=pages[1:], compression="tiff_deflate")

# DNG: a primeira IFD é uma prévia RGB; a segunda guarda um plano CFA de 16 bits.
preview = pages[0]
raw = Image.new("I;16", (32, 24))
for y in range(24):
    for x in range(32):
        raw.putpixel((x, y), (x + y) * 1000)
tags = TiffImagePlugin.ImageFileDirectory_v2()
tags[254] = 1
tags[50706] = (1, 4, 0, 0)
tags[50708] = "SLT"
tags[50709] = "Fixture"
tags[50710] = (1, 1, 1, 1)
tags[50717] = 8
tags[50718] = 0
tags[50719] = 0
tags[50720] = 0
tags[50721] = (2, 2)
tags[50722] = b"\x00\x01\x01\x02"
preview.save(out / "preview.dng", format="TIFF", save_all=True, append_images=[raw], tiffinfo=tags)

# PSD RGB de 8 bits com imagem composta, sem camadas nem compactação.
psd = bytearray(b"8BPS\0\1" + b"\0" * 6 + struct.pack(">HIIHH", 3, 12, 16, 8, 3))
psd.extend(b"\0" * 14)
for channel in range(3):
    for y in range(12):
        for x in range(16):
            psd.append((x * 17, y * 21, (x + y) * 9)[channel])
(out / "composite.psd").write_bytes(psd)

(out / "safe.svg").write_text('<svg xmlns="http://www.w3.org/2000/svg" width="16" height="12"><rect width="16" height="12" fill="#ff8000"/><circle cx="8" cy="6" r="3" fill="#fff"/></svg>')
(out / "hostile.svg").write_text('<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink"><script>alert(1)</script><image href="https://127.0.0.1/a" xlink:href="file:///tmp/a"/><rect width="16" height="12" onclick="alert(2)"/><foreignObject><iframe src="https://example.com"/></foreignObject></svg>')
Image.new("RGB", (8192, 8192), (20, 110, 230)).save(out / "large-67mp.png", optimize=True)

info = subprocess.check_output([str(tools / "jxlinfo.exe"), str(out / "rgb-16.jxl")], text=True)
(out / "jxlinfo-rgb-16.txt").write_text(info)
(out / "manifest.json").write_text(json.dumps({"schema": "slt.player.image-fixtures.v1", "jxl": samples}, indent=2, ensure_ascii=False) + "\n")
print(f"Corpus de imagens gerado em {out}")
