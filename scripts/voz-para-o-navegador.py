"""Prepara a parte de áudio do Qwen3-TTS para o navegador.

    python scripts/voz-para-o-navegador.py <dub-qwen3-tts-0.6b-audio.gguf> <dub-qwen3-tts-0.6b-audio-web.gguf>

Troca de F16 para BF16 os pesos do decodificador de voz (`a.gen.wav.*`), no mesmo lugar do arquivo. Com eles, o
llama.cpp faz as convoluções em F32, que o WebAssembly calcula com instruções vetoriais. O F16 ele converte número por
número. Precisa de `pip install gguf numpy`. O resultado vai para o R2 e o SHA-256 dele, para `dublagem-modelos.json`.
"""
import hashlib, shutil, struct, sys

import numpy as np
from gguf import GGUFReader

F16, BF16 = 1, 30
origem, destino = sys.argv[1:3]
shutil.copyfile(origem, destino)
with open(origem, "rb") as f:
    cabecalho = f.read(64 << 20)
trocados = 0
with open(destino, "r+b") as f:
    for peso in GGUFReader(origem).tensors:
        if not peso.name.startswith("a.gen.wav.") or int(peso.tensor_type) != F16:
            continue
        bits = np.frombuffer(np.asarray(peso.data).tobytes(), np.float16).astype(np.float32).view(np.uint32).astype(np.uint64)
        # Arredonda para o mais próximo, com empate para o par, como o ggml.
        f.seek(int(peso.data_offset))
        f.write(((bits + 0x7FFF + ((bits >> 16) & 1)) >> 16).astype(np.uint16).tobytes())
        nome = peso.name.encode()
        chave = struct.pack("<Q", len(nome)) + nome
        em = cabecalho.index(chave) + len(chave)
        em += 4 + 8 * struct.unpack_from("<I", cabecalho, em)[0]
        assert struct.unpack_from("<I", cabecalho, em)[0] == F16, peso.name
        f.seek(em)
        f.write(struct.pack("<I", BF16))
        trocados += 1
assert trocados == 29, trocados
with open(destino, "rb") as f:
    print(trocados, "pesos trocados;", f.seek(0, 2), "bytes;", (f.seek(0), hashlib.file_digest(f, "sha256").hexdigest())[1])
