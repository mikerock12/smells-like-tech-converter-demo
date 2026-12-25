# SPDX-License-Identifier: GPL-3.0-or-later
"""Motor remoto do Smells Like Tech Converter: roda na VPS ou no Colab do próprio cliente.

O aplicativo Windows envia este arquivo por SSH e conversa com ele pela entrada e pela saída
padrão do mesmo canal: nenhuma porta é aberta na máquina e nada passa por servidores nossos.
Cada mensagem é uma linha JSON; quando ela traz "n", os n bytes seguintes são o conteúdo.
Quando a conexão cai (fim da entrada), o trabalho é cancelado e os áudios dele são apagados.

As contas repetem as do aplicativo (MusicRoFormer, MusicRockDuet, MusicApollo e o núcleo
slt_native): mesmas janelas, transições e máscaras. Só muda onde a rede neural roda.
"""

import base64
import hashlib
import json
import math
import os
import re
import shutil
import subprocess
import sys
import threading
import time
import urllib.request

import numpy as np

PROTOCOLO = 1
MARCA = b"SLT-MOTOR 1\n"
SITE = os.environ.get("SLT_MOTOR_MODELOS", "https://converter.smellsliketech.com.br/modelos/")
TAXA = 44100
BLOCO = 1 << 18
MAX_ARQUIVO = 4 << 30
BASE = os.path.dirname(os.path.abspath(__file__))
MODELOS = os.path.join(BASE, "modelos")
TRABALHOS = os.path.join(BASE, "trabalhos")
NOME = re.compile(r"^[a-z0-9_]{1,40}$")
# llama.cpp (MIT) com versão e SHA-256 fixos: traduz as falas e gera as vozes da dublagem.
LLAMA = "https://github.com/ggml-org/llama.cpp/releases/download/b13678/"
LLAMA_GPU = [("llama-b13678-bin-ubuntu-cuda-12.8-x64.tar.gz", 255020723, "acfbe9ca73460c745743c13c8198fde579be4a53fcda75280e1f81b747de52a9"),
             ("cudart-llama-b13678-bin-ubuntu-cuda-12.8-x64.tar.gz", 594379589, "9d0f275d7e84fb08d458937f2c365a01836c5335de4173eff15d2312a510f41e")]
LLAMA_CPU = [("llama-b13678-bin-ubuntu-x64.tar.gz", 24821060, "8b2d4ac1c4d03bf7b31e847bc091919c155cc63f5ec5f1d0d744651b6c680316")]
ARQUIVO_GGUF = re.compile(r"^dub-[a-z0-9.-]{1,80}\.gguf$")
HF_GGUF = re.compile(r"^https://huggingface\.co/[A-Za-z0-9._-]+/[A-Za-z0-9._-]+/resolve/[0-9a-f]{40}/[A-Za-z0-9._-]+\.gguf$")
ARQUIVO_MODELO = re.compile(r"^[a-z0-9.-]{1,90}\.onnx$")
# Whisper em CTranslate2 (pesos MIT da OpenAI, convertidos pela Systran), com versão e SHA-256 fixos.
FALA = "https://huggingface.co/Systran/faster-whisper-{}/resolve/{}/{}"
_TOKENS = ("tokenizer.json", 2203239, "fb7b63191e9bb045082c79fd742a3106a12c99513ab30df4a0d47fa6cb6fd0ab")
_VOCABULARIO = ("vocabulary.txt", 459861, "34ce3fe1c5041027b3f8d42912270993f986dbc4bb34cf27f951e34a1e453913")
MODELOS_FALA = {
    "tiny": ("tiny", "d90ca5fe260221311c53c58e660288d3deb8d356", [
        ("model.bin", 75538270, "dcb76c6586fc06cbdac6dd21f14cfd129cc4cdd9dce19bf4ffa62e59cbe6e6d1"),
        ("config.json", 2249, "a73a28cdfe1c43ccc7202fa333d1f89c202477271407ae9a7f19afa52039cac8"), _TOKENS, _VOCABULARIO]),
    "base": ("base", "ebe41f70d5b6dfa9166e2c581c45c9c0cfc57b66", [
        ("model.bin", 145217532, "d01c3014881c9c6f3133c182f3d2887eb6ca1c789a7538c5c007196857a0a6a9"),
        ("config.json", 2309, "56a6d8110d311f19c8f0471e562832c7527f146b567275bfca59fcf7c184da9a"), _TOKENS, _VOCABULARIO]),
    "small": ("small", "536b0662742c02347bc0e980a01041f333bce120", [
        ("model.bin", 483546902, "3e305921506d8872816023e4c273e75d2419fb89b24da97b4fe7bce14170d671"),
        ("config.json", 2370, "b55496ac7940a7ae47d2c01eab40edfd8701feec1229d9cce3b40014383fb828"), _TOKENS, _VOCABULARIO]),
    "medium": ("medium", "08e178d48790749d25932bbc082711ddcfdfbc4f", [
        ("model.bin", 1527906378, "9b45e1009dcc4ab601eff815b61d80e60ce3fd8c74c1a14f4a282258286b51ae"),
        ("config.json", 2257, "3622a2ddc41ec0e0fd4e68c13c6830f03b90c38d89aaad184de02c8c642cf807"), _TOKENS, _VOCABULARIO]),
    "large": ("large-v3", "edaa852ec7e145841d8ffdb056a99866b5f0a478", [
        ("model.bin", 3087284237, "69f74147e3334731bc3a76048724833325d2ec74642fb52620eda87352e3d4f1"),
        ("config.json", 2394, "a9306624f5ec14270a014b647e5c316b6e03a662c369758d1b90697a7b0655b9"),
        ("tokenizer.json", 2480617, "6d8cbd7cd0d8d5815e478dac67b85a26bbe77c1f5e0c6d76d1ce2abc0e5f21ca"),
        ("vocabulary.json", 1068114, "c69260f2ab26d659b7c398f9a2b2b48ed0df16c3b47d7326782fd9cba71690c1"),
        ("preprocessor_config.json", 340, "7ccc62c6f2765af1f3b46c00c9b5894426835a05021c8b9c01eecb6dfb542711")]),
}
# Música cantada: ACE-Step 1.5 (MIT), com a montagem do próprio projeto diffusers (Apache-2.0), tudo com versão e SHA-256 fixos.
CANTO = "https://huggingface.co/ACE-Music/Ace-Step1.5/resolve/19671f406d603126926c1b7e2adc169acbcade22/{}"
MODELOS_CANTO = [
    ("acestep-v15-turbo/model.safetensors", 4787825604, "3f6e0797fad420a39bd33979eb6e840e30989e34a3794e843d23b60ec6e422d7"),
    ("Qwen3-Embedding-0.6B/model.safetensors", 1191586416, "0437e45c94563b09e13cb7a64478fc406947a93cb34a7e05870fc8dcd48e23fd"),
    ("vae/diffusion_pytorch_model.safetensors", 337431388, "da17edb604c40deaf09e9b24974e590d1ca83a374070e5d0884cfa4bed9a99b0"),
    ("Qwen3-Embedding-0.6B/tokenizer.json", 11423705, "def76fb086971c7867b829c23a26261e38d9d74e02139253b38aeb9df8b4b50a"),
    ("acestep-v15-turbo/silence_latent.pt", 3841215, "a778e9dd942f5e8b2c09c55370782d318834432b03dabbcdf70e6ed49ad6358b"),
    ("Qwen3-Embedding-0.6B/vocab.json", 2776833, "ca10d7e9fb3ed18575dd1e277a2579c16d108e32f27439684afa0e10b1440910"),
    ("Qwen3-Embedding-0.6B/merges.txt", 1671853, "8831e4f1a044471340f7c0a83d7bd71306a5b867e95fd870f74d0c5308a904d5"),
    ("Qwen3-Embedding-0.6B/added_tokens.json", 707, "c0284b582e14987fbd3d5a2cb2bd139084371ed9acbae488829a1c900833c680"),
    ("Qwen3-Embedding-0.6B/chat_template.jinja", 4116, "87a2728cb8dc9fe424d624542f6060ec05a1d285ebbec578bb078900e33396b5"),
    ("Qwen3-Embedding-0.6B/config.json", 1359, "bb23c1607cfe059a58d8f0196cf1cebb52082b1056b8e358a579da80a5759420"),
    ("Qwen3-Embedding-0.6B/special_tokens_map.json", 613, "76862e765266b85aa9459767e33cbaf13970f327a0e88d1c65846c2ddd3a1ecd"),
    ("Qwen3-Embedding-0.6B/tokenizer_config.json", 5404, "443bfa629eb16387a12edbf92a76f6a6f10b2af3b53d87ba1550adfcf45f7fa0"),
    ("acestep-v15-turbo/config.json", 1968, "74745ff704ea49164c3d2d1c99fc0670f3fc635a869f0aec2d1311e6a52d400a"),
    ("vae/config.json", 425, "14e019904df567f26df750317a70e2bd08f9f8f3c40ff4a24c97d1cd3f20ccd2"),
]
TORCH_CUDA12 = ("https://download-r2.pytorch.org/whl/cu126/torch-2.14.1%2Bcu126-cp312-cp312-manylinux_2_28_x86_64.whl"
                "#sha256=75727245346d8f92224a860bf40c56bd681edcfa0456d01d7dfcb0bf6f0cf86c")
MONTAGEM = ("https://raw.githubusercontent.com/huggingface/diffusers/v0.43.0/scripts/convert_ace_step_to_diffusers.py",
            21522, "8f8c655325a256edc0cd429011d969c86b2028ae3bae07716d150ee3cff1ebe3")
# Uma convolução 1x1 em ONNX: prova que CUDA e cuDNN carregam de verdade nesta máquina.
PROVA = "CAg6YwoPCgF4CgF3EgF5IgRDb252EgFwKhMIAQgBCAEIARABIgQAAABAQgF3WhsKAXgSFgoUCAESEAoCCAEKAggBCgIIBAoCCARiGwoBeRIWChQIARIQCgIIAQoCCAEKAggECgIIBEIECgAQEQ=="

saida = sys.stdout.buffer
trava_saida = threading.Lock()


class Erro(Exception):
    def __init__(self, codigo, mensagem):
        super().__init__(mensagem)
        self.codigo = codigo


class Cancelado(Exception):
    pass


def enviar(mensagem, dados=b""):
    if dados:
        mensagem = {**mensagem, "n": len(dados)}
    linha = json.dumps(mensagem, ensure_ascii=True, separators=(",", ":")).encode() + b"\n"
    with trava_saida:
        saida.write(linha)
        if dados:
            saida.write(dados)
        saida.flush()


# ---------------------------------------------------------------- máquina


def texto(caminho):
    try:
        with open(caminho, encoding="utf-8", errors="replace") as f:
            return f.read()
    except OSError:
        return ""


def gpu():
    """A GPU mais folgada, pelo nvidia-smi. None sem NVIDIA."""
    programa = shutil.which("nvidia-smi")
    if not programa:
        return None
    campos = "name,utilization.gpu,memory.used,memory.total,temperature.gpu,power.draw"
    try:
        r = subprocess.run([programa, f"--query-gpu={campos}", "--format=csv,noheader,nounits"],
                           capture_output=True, text=True, timeout=10, check=False)
    except (OSError, subprocess.TimeoutExpired):
        return None
    if r.returncode != 0 or not r.stdout.strip():
        return None
    v = [x.strip() for x in r.stdout.splitlines()[0].split(",")]

    def numero(i):
        try:
            return float(v[i])
        except (IndexError, ValueError):
            return None

    return {"nome": v[0], "uso": numero(1), "memoria": numero(2), "memoriaTotal": numero(3), "temperatura": numero(4), "potencia": numero(5)}


class Medidor:
    def __init__(self):
        self.antes = None

    def cpu(self):
        linha = texto("/proc/stat").partition("\n")[0].split()[1:]
        if len(linha) < 5:
            return None
        n = [int(x) for x in linha[:8]]
        total, parado = sum(n), n[3] + n[4]
        antes, self.antes = self.antes, (total, parado)
        if not antes or total <= antes[0]:
            return None
        return round(100 * (1 - (parado - antes[1]) / (total - antes[0])), 1)

    def ler(self):
        memoria = dict(re.findall(r"^(\w+):\s+(\d+) kB", texto("/proc/meminfo"), re.M))
        total = int(memoria.get("MemTotal", 0)) * 1024
        disco = shutil.disk_usage(BASE)
        return {"tipo": "maquina", "cpu": self.cpu(), "ram": total - int(memoria.get("MemAvailable", 0)) * 1024,
                "ramTotal": total, "disco": disco.used, "discoTotal": disco.total, "gpu": gpu()}


# ---------------------------------------------------------------- modelos


def conferir(caminho, bytes_, sha256):
    if not os.path.isfile(caminho) or os.path.getsize(caminho) != bytes_:
        return False
    # O SHA-256 fica anotado ao lado com o tamanho e a data: não relê 600 MB a cada trabalho.
    nota = f"{sha256} {bytes_} {os.stat(caminho).st_mtime_ns}"
    if texto(caminho + ".ok") == nota:
        return True
    h = hashlib.sha256()
    with open(caminho, "rb") as f:
        while parte := f.read(1 << 20):
            h.update(parte)
    if h.hexdigest() != sha256:
        return False
    with open(caminho + ".ok", "w", encoding="utf-8") as f:
        f.write(nota)
    return True


def baixar(modelo, progresso, parar):
    nome, bytes_, sha256 = modelo["arquivo"], int(modelo["bytes"]), modelo["sha256"]
    if not ARQUIVO_MODELO.match(nome) or not re.fullmatch(r"[0-9a-f]{64}", sha256):
        raise Erro("pedido_invalido", "Modelo inválido no pedido.")
    return buscar(SITE + nome, os.path.join(MODELOS, nome), bytes_, sha256, progresso, parar)


def buscar(url, destino, bytes_, sha256, progresso, parar):
    os.makedirs(os.path.dirname(destino), exist_ok=True)
    if conferir(destino, bytes_, sha256):
        return destino
    if shutil.disk_usage(BASE).free < bytes_ + (1 << 30):
        raise Erro("sem_disco", "Não há espaço em disco para o modelo.")
    parcial, h, feito = destino + ".baixando", hashlib.sha256(), 0
    pedido = urllib.request.Request(url, headers={"User-Agent": "SLT-Motor/1"})
    try:
        with urllib.request.urlopen(pedido, timeout=60) as r, open(parcial, "wb") as f:
            while parte := r.read(1 << 20):
                if parar.is_set():
                    raise Cancelado
                feito += len(parte)
                if feito > bytes_:
                    break
                f.write(parte)
                h.update(parte)
                progresso(feito / bytes_)
    except OSError as e:
        raise Erro("sem_rede", f"Não foi possível baixar o modelo: {e}") from e
    if feito != bytes_ or h.hexdigest() != sha256:
        os.remove(parcial)
        raise Erro("modelo_divergente", "O modelo baixado não confere e foi descartado.")
    os.replace(parcial, destino)
    conferir(destino, bytes_, sha256)
    return destino


class Rede:
    """Uma sessão ONNX por vez: a troca de modelo libera a memória da GPU antes."""

    def __init__(self, ort):
        self.ort, self.caminho, self.sessao, self.opcoes = ort, None, None, None
        self.provedores = ["CPUExecutionProvider"]
        if "CUDAExecutionProvider" in ort.get_available_providers():
            if hasattr(ort, "preload_dlls"):
                ort.preload_dlls()
            self.provedores = [("CUDAExecutionProvider", {"arena_extend_strategy": "kSameAsRequested"}), "CPUExecutionProvider"]
        self.dispositivo = "CPU"
        self.processo = None
        self.llama = Llamas()

    def provar(self):
        s = self.ort.InferenceSession(base64.b64decode(PROVA), providers=self.provedores)
        x = np.arange(16, dtype=np.float32).reshape(1, 1, 4, 4)
        if not np.allclose(s.run(None, {"x": x})[0], 2 * x):
            raise Erro("motor_invalido", "O motor da máquina remota não calculou a prova corretamente.")
        self.dispositivo = "GPU" if s.get_providers()[0].startswith("CUDA") else "CPU"
        if self.dispositivo == "CPU":
            self.provedores = ["CPUExecutionProvider"]

    def abrir(self, caminho):
        if self.caminho == caminho:
            return
        self.sessao = self.caminho = None
        o = self.ort.SessionOptions()
        o.log_severity_level = 3
        self.sessao = self.ort.InferenceSession(caminho, o, providers=self.provedores)
        self.caminho = caminho

    def rodar(self, entradas, nome, parar):
        if parar.is_set():
            raise Cancelado
        self.opcoes = self.ort.RunOptions()
        try:
            return self.sessao.run([nome], entradas, self.opcoes)[0]
        except Exception:
            if parar.is_set():
                raise Cancelado from None
            raise
        finally:
            self.opcoes = None

    def interromper(self):
        o = self.opcoes
        if o is not None:
            o.terminate = True
        p = self.processo
        if p is not None:
            p.kill()
        self.llama.fechar()

    def fechar(self):
        self.sessao = self.caminho = None


# ---------------------------------------------------------------- sinal


class Stft:
    """slt_complex_stft: Hann periódica, centro com reflexão, [quadro][bin][canal][re, im]."""

    def __init__(self, janela, passo, comprimento):
        self.janela, self.passo, self.comprimento = janela, passo, comprimento
        self.quadros = comprimento // passo + 1
        self.hann = 0.5 - 0.5 * np.cos(2 * np.pi * np.arange(janela) / janela)
        self.energia = np.zeros(comprimento + janela)
        for q in range(self.quadros):
            self.energia[q * passo:q * passo + janela] += self.hann ** 2

    def analisar(self, pcm):
        m = self.janela // 2
        x = np.pad(pcm.astype(np.float64), ((0, 0), (m, m)), mode="reflect")
        q = np.lib.stride_tricks.sliding_window_view(x, self.janela, axis=1)[:, :self.quadros * self.passo:self.passo]
        c = np.fft.rfft(q * self.hann, axis=2).transpose(1, 2, 0)
        return np.stack((c.real, c.imag), axis=3).astype(np.float32)

    def sintetizar(self, espectro, mascara):
        """Aplica a máscara complexa, zera a componente DC e volta ao tempo."""
        a = espectro[..., 0].astype(np.float64) + 1j * espectro[..., 1]
        c = a * (mascara[..., 0] + 1j * mascara[..., 1].astype(np.float64))
        c[:, 0] = 0
        q = np.fft.irfft(c.transpose(2, 0, 1), self.janela, axis=2) * self.hann
        soma = np.zeros((2, self.comprimento + self.janela))
        for i in range(self.quadros):
            soma[:, i * self.passo:i * self.passo + self.janela] += q[:, i]
        m = self.janela // 2
        return (soma[:, m:m + self.comprimento] / self.energia[m:m + self.comprimento]).astype(np.float32)


def suavizar(campo):
    antes, depois = np.concatenate((campo[:1], campo[:-1])), np.concatenate((campo[1:], campo[-1:]))
    grave, agudo = campo.copy(), campo.copy()
    grave[:, 2:] = campo[:, 1:-1]
    agudo[:, :-1] = campo[:, 1:]
    return (4 * campo + antes + depois + grave + agudo) / 8


def reconciliar_rock(espectro, mascaras, forca):
    """slt_rock_precision_masks: divide a voz e recupera a bateria sem mudar a soma."""
    e = (espectro.astype(np.float64) ** 2).sum(3)

    def energia(cabeca):
        return ((mascaras[cabeca].astype(np.float64) ** 2).sum(3) * e).sum(2)

    principal, fundo = energia(5), energia(6)
    voz = ((principal + 1e-16) / (principal + fundo + 1e-16)).astype(np.float32)
    kit, filho = energia(1), np.zeros_like(principal)
    for c in range(7, len(mascaras)):
        filho = np.maximum(filho, energia(c))
    evidencia = np.maximum(filho, kit)
    potencia = e.sum(2)
    suporte = evidencia / (evidencia + energia(0) + energia(2) + energia(3) + energia(4) + 0.12 * potencia + 1e-16)
    bateria = np.clip((suporte - 0.55) / 0.45, 0, 1).astype(np.float32)
    potencia = potencia.astype(np.float32)
    anterior = np.concatenate((potencia[:1], potencia[:-1]))
    ataque = np.clip((potencia - anterior) / (potencia + np.float64(1e-16)), 0, 1)
    recuperar = (0.0, 0.25, 0.45, 0.65)[forca] * suavizar(bateria) * (0.6 + 0.4 * ataque).astype(np.float32)
    recuperar[:, 0] = 0
    resto = -mascaras[:5].sum(0)
    resto[..., 0] += 1
    mascaras[1] += (recuperar[..., None, None] * resto).astype(np.float32)
    mascaras[5] = suavizar(voz)[..., None, None] * mascaras[0]
    mascaras[6] = mascaras[0] - mascaras[5]


def refletidos(inicio, quantos, quadros):
    """Índices com reflexão nas pontas, sem repetir a primeira e a última amostra."""
    periodo = max(1, 2 * (quadros - 1))
    p = np.arange(inicio, inicio + quantos) % periodo
    return np.minimum(p, periodo - p)


def pegar(audio, indices):
    menor = int(indices.min())
    return np.asarray(audio[:, menor:int(indices.max()) + 1])[:, indices - menor]


def finito(x, quem):
    if not np.isfinite(x).all():
        raise Erro("saida_invalida", f"{quem} devolveu uma amostra inválida.")
    return x


# ---------------------------------------------------------------- etapas


def separar(ctx, etapa, progresso):
    """RoFormer e Rock Precision: blocos de 5 s sobrepostos pela metade."""
    entrada = ctx.audio(etapa["entrada"])
    quadros = entrada.shape[1]
    amostras = 220500
    passo, transicao = amostras // 2, amostras // 10
    rampa = np.arange(transicao, dtype=np.float32) / np.float32(transicao - 1)
    cabecas = etapa["cabecas"]
    saidas = [ctx.novo(c["id"], quadros) for c in cabecas]
    pesos = np.zeros(amostras, np.float32)
    somas = np.zeros((len(cabecas), 2, amostras), np.float32)
    stft = Stft(2048, 512, amostras)
    margem = min(passo, quadros - 1)
    fim = quadros + margem
    for inicio in range(-margem, quadros, passo):
        validos = min(amostras, fim - inicio)
        pcm = np.zeros((2, amostras), np.float32)
        pcm[:, :validos] = pegar(entrada, refletidos(inicio, validos, quadros))
        if validos > amostras - validos:
            pcm[:, validos:] = pcm[:, 2 * (validos - 1) - np.arange(validos, amostras)]
        espectro = stft.analisar(pcm)
        r = ctx.rede.rodar({"espectro": espectro.reshape(1, stft.quadros, -1)}, "mascaras", ctx.parar)
        mascaras = np.array(r[0], np.float32).reshape(-1, stft.quadros, 1025, 2, 2)
        if etapa["tipo"] == "rock":
            reconciliar_rock(espectro, mascaras, int(etapa["forca"]))
        peso = np.ones(validos, np.float32)
        if inicio > -margem:
            n = min(transicao, validos)
            peso[:n] = rampa[:n]
        if inicio + validos < fim:
            peso[amostras - transicao:] = rampa[::-1]
        pesos[:validos] += peso
        for i, c in enumerate(cabecas):
            somas[i, :, :validos] += stft.sintetizar(espectro, mascaras[int(c["indice"])])[:, :validos] * peso
        a, b = max(0, -inicio), min(max(quadros - inicio, 0), passo)
        if b > a:
            for i, s in enumerate(saidas):
                s[:, inicio + a:inicio + b] = finito(somas[i, :, a:b] / pesos[a:b], "O RoFormer")
        for v in (pesos, *somas):
            v[..., :passo] = v[..., passo:]
            v[..., passo:] = 0
        progresso(min(1, max(0, (inicio + passo) / quadros)))


def dividir(ctx, etapa, progresso):
    """Dry Paint: duas vozes (com guia) ou guitarra base e solo."""
    dueto = etapa["tipo"] == "dueto"
    quadros_rede, passo_stft = int(etapa["quadros"]), 441
    bloco, contexto = (quadros_rede - 1) * passo_stft, int(etapa["contexto"]) * passo_stft
    transicao = int(etapa["transicao"]) * passo_stft
    util = bloco - 2 * contexto
    passo = util - transicao
    if dueto:
        guia = ctx.audio(etapa["guia"])
        entrada = ctx.novo("_vozes", guia.shape[1])
        fundo = ctx.audio(etapa["fundo"])
        for i in range(0, guia.shape[1], 1 << 20):
            entrada[:, i:i + (1 << 20)] = guia[:, i:i + (1 << 20)] + fundo[:, i:i + (1 << 20)]
    else:
        guia, entrada = None, ctx.audio(etapa["entrada"])
    total = entrada.shape[1]
    principal, outra = ctx.novo("_principal", total), ctx.novo("_outra", total)
    stft = Stft(2048, passo_stft, bloco)
    rampa = np.arange(transicao, dtype=np.float32) / np.float32(transicao - 1)
    sobra = None
    for inicio in range(0, total, passo):
        indices = refletidos(inicio - contexto, bloco, total)
        mistura = pegar(entrada, indices)
        espectro = stft.analisar(mistura)
        r = ctx.rede.rodar({"espectro": espectro.reshape(1, quadros_rede, -1)}, "mascaras", ctx.parar)
        mascaras = finito(np.asarray(r, np.float32), "O Dry Paint").reshape(-1, quadros_rede, 1025, 2, 2)
        a = stft.sintetizar(espectro, mascaras[0])
        if dueto:
            b = stft.sintetizar(espectro, mascaras[1])
            if ((a - b).astype(np.float64) * pegar(guia, indices)).sum() < 0:
                a, b = b, a
            a = a + np.float32(0.5) * (mistura - a - b)
        ultimo = inicio + util >= total
        pronto = total - inicio if ultimo else passo
        x = a[:, contexto:contexto + pronto].copy()
        if sobra is not None:
            n = min(transicao, pronto)
            x[:, :n] = sobra[:, :n] + x[:, :n] * rampa[:n]
        if not ultimo:
            sobra = a[:, contexto + passo:contexto + passo + transicao] * (1 - rampa)
        principal[:, inicio:inicio + pronto] = x
        outra[:, inicio:inicio + pronto] = mistura[:, contexto:contexto + pronto] - x
        progresso((inicio + pronto) / total)
        if ultimo:
            break
    ctx.trocar("_principal", etapa["principal"])
    ctx.trocar("_outra", etapa["outra"])


def restaurar(ctx, etapa, progresso):
    """Apollo: reparo de compressão, blocos de 5 s com transição de meio segundo."""
    entrada = ctx.audio(etapa["entrada"])
    quadros, amostras = entrada.shape[1], 220500
    passo, transicao = amostras // 2, amostras // 10
    rampa = np.arange(transicao, dtype=np.float32) / np.float32(transicao - 1)
    fora = ctx.novo(etapa["saida"], quadros)
    corte = np.array([etapa["corteHz"]], np.float32)
    mistura = np.array([min(1, max(0, etapa["mistura"]))], np.float32)
    inicios = list(range(0, max(1, quadros - passo), passo))
    sobra, sobra_peso = np.zeros((2, amostras), np.float32), np.zeros(amostras, np.float32)
    for k, inicio in enumerate(inicios):
        fim = min(quadros, inicio + amostras)
        validos = fim - inicio
        bloco = np.zeros((1, 2, amostras), np.float32)
        bloco[0, :, :validos] = entrada[:, inicio:fim]
        y = ctx.rede.rodar({"audio": bloco, "corte": corte, "mistura": mistura}, "restaurado", ctx.parar)[0, :, :validos]
        peso = np.ones(validos, np.float32)
        if inicio > 0:
            n = min(transicao, validos)
            peso[:n] = rampa[:n]
        if fim < quadros:
            peso[-transicao:] = np.minimum(peso[-transicao:], rampa[::-1])
        soma, total = sobra, sobra_peso
        soma[:, :validos] += y * peso
        total[:validos] += peso
        pronto = inicios[k + 1] - inicio if k + 1 < len(inicios) else validos
        fora[:, inicio:inicio + pronto] = finito(soma[:, :pronto] / np.where(total[:pronto] > 1e-9, total[:pronto], 1), "O Apollo")
        sobra, sobra_peso = np.zeros_like(soma), np.zeros_like(total)
        sobra[:, :amostras - pronto], sobra_peso[:amostras - pronto] = soma[:, pronto:], total[pronto:]
        progresso((k + 1) / len(inicios))


# ---------------------------------------------------------------- fala


def rodar_processo(ctx, comando, ambiente, entrada=b""):
    """Roda um programa entregando cada linha da saída dele; cancelar o encerra. Devolve o código no fim."""
    registro = ctx.caminho("processo", ".log")
    with open(registro, "wb") as erros:
        p = subprocess.Popen(comando, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=erros, env=ambiente, cwd=BASE)
    ctx.rede.processo = p
    try:
        try:
            p.stdin.write(entrada)
            p.stdin.close()
        except OSError:
            pass
        yield from p.stdout
        codigo = p.wait()
        if ctx.parar.is_set():
            raise Cancelado
        if codigo:
            linhas = texto(registro).strip().splitlines()
            raise RuntimeError(linhas[-1] if linhas else f"o processo terminou com o código {codigo}")
    finally:
        ctx.rede.processo = None
        if p.poll() is None:
            p.kill()
            p.wait()


def preparar_ambiente(ctx, nome, pacotes, livre, uso):
    """Bibliotecas de uma etapa, num ambiente à parte do motor de música, instaladas no primeiro uso."""
    pasta, feito = os.path.join(BASE, nome), os.path.join(BASE, nome + ".ok")
    python = os.path.join(pasta, "bin", "python")
    if texto(feito) != " ".join(pacotes) or not os.path.isfile(python):
        if shutil.disk_usage(BASE).free < livre:
            raise Erro("sem_disco", f"A máquina remota não tem espaço em disco para {uso}.")
        shutil.rmtree(pasta, ignore_errors=True)
        cache = os.path.join(BASE, "cache")
        ambiente = {**os.environ, "UV_CACHE_DIR": cache, "UV_PYTHON_INSTALL_DIR": os.path.join(BASE, "python"), "UV_PYTHON_PREFERENCE": "only-managed",
                    "UV_NO_PROGRESS": "1", "UV_NO_CONFIG": "1", "UV_LINK_MODE": "copy", "UV_EXCLUDE_NEWER": "2026-12-15T00:00:00Z"}
        uv = os.path.join(BASE, "uv")
        try:
            for comando in ([uv, "venv", "--quiet", "--python", "3.12", pasta],
                            [uv, "pip", "install", "--quiet", "--only-binary", ":all:", "--python", python, *pacotes]):
                for _ in rodar_processo(ctx, comando, ambiente):
                    pass
        except RuntimeError as e:
            raise Erro("sem_rede", f"A máquina remota não conseguiu instalar {uso}: {e}") from e
        finally:
            shutil.rmtree(cache, ignore_errors=True)
        with open(feito, "w", encoding="utf-8") as f:
            f.write(" ".join(pacotes))
    return python


def preparar_fala(ctx):
    placa = ctx.rede.dispositivo == "GPU" and os.uname().machine == "x86_64"
    # O faster-whisper 1.2.1 não abre áudio com o PyAV 17 ou mais novo.
    pacotes = ["faster-whisper==1.2.1", "ctranslate2==4.9.3", "av==16.1.0"] + (["nvidia-cublas-cu12==12.9.3.13"] if placa else [])
    return preparar_ambiente(ctx, "fala", pacotes, 4 << 30 if placa else 2 << 30, "a transcrição"), placa


def relogio(segundos):
    ms = max(0, round(segundos * 1000))
    return f"{ms // 3600000:02}:{ms // 60000 % 60:02}:{ms // 1000 % 60:02},{ms % 1000:03}"


def transcrever(ctx, etapa, avisar):
    """Whisper na GPU (ou na CPU) da máquina do cliente. Devolve um SRT."""
    if etapa["nome"] not in MODELOS_FALA or not re.fullmatch(r"auto|[a-z]{2}", etapa["idioma"]):
        raise Erro("pedido_invalido", "Modelo ou idioma desconhecido na transcrição.")
    arquivo = ctx.brutos.get(etapa["entrada"])
    if not arquivo:
        raise Erro("pedido_invalido", "O áudio da transcrição não foi enviado.")
    avisar("preparando", 0, True)
    python, placa = preparar_fala(ctx)
    repositorio, revisao, arquivos = MODELOS_FALA[etapa["nome"]]
    pasta = os.path.join(MODELOS, "fala-" + repositorio)
    for nome, bytes_, sha256 in arquivos:
        buscar(FALA.format(repositorio, revisao, nome), os.path.join(pasta, nome), bytes_, sha256,
               (lambda f: avisar("modelo", f)) if nome == "model.bin" else (lambda f: None), ctx.parar)
    avisar("carregando", 0, True)
    ctx.rede.fechar()
    memoria = (gpu() or {}).get("memoriaTotal") or 0
    ambiente = {**os.environ, "HF_HUB_OFFLINE": "1", "PYTHONIOENCODING": "utf-8"}
    if placa:
        cublas = os.path.join(BASE, "fala", "lib", "python3.12", "site-packages", "nvidia", "cublas", "lib")
        ambiente["LD_LIBRARY_PATH"] = os.pathsep.join(filter(None, [cublas, os.environ.get("LD_LIBRARY_PATH")]))
    pedido = {"pasta": pasta, "arquivo": arquivo, "idioma": etapa["idioma"], "dispositivo": "cuda" if placa else "cpu",
              "tipo": ("float16" if memoria >= 6000 else "int8_float16") if placa else "int8"}
    comeco, partes = None, []
    for linha in rodar_processo(ctx, [python, os.path.abspath(__file__), "transcrever"], ambiente, json.dumps(pedido).encode()):
        s = json.loads(linha)
        if comeco is None:
            comeco = time.monotonic()
            avisar("rodando", 0, True)
        if "texto" in s:
            partes.append(f"{len(partes) + 1}\n{relogio(s['inicio'])} --> {relogio(s['fim'])}\n{s['texto']}\n")
            f = min(1, s["fim"] / max(s["total"], 0.001))
            passou = time.monotonic() - comeco
            avisar("rodando", f, falta=passou * (1 - f) / f if f > 0.01 else None)
    if not partes:
        raise Erro("sem_fala", "Nenhuma fala foi reconhecida neste áudio.")
    caminho = ctx.caminho("legenda", ".srt")
    with open(caminho, "w", encoding="utf-8", newline="\n") as f:
        f.write("\n".join(partes))
    ctx.prontos["legenda"] = caminho


def whisper():
    """O processo da transcrição: lê o pedido da entrada e escreve uma linha JSON por trecho."""
    from faster_whisper import WhisperModel
    p = json.loads(sys.stdin.buffer.read())
    modelo = WhisperModel(p["pasta"], device=p["dispositivo"], compute_type=p["tipo"], cpu_threads=os.cpu_count() or 4)
    print("{}", flush=True)
    # O filtro de voz pula o silêncio, onde o Whisper inventa frases. Música cantada pode sumir nele:
    # se nada sobrar, a segunda passada lê o áudio inteiro.
    for filtro in (True, False):
        trechos, info = modelo.transcribe(p["arquivo"], language=None if p["idioma"] == "auto" else p["idioma"], beam_size=5,
                                          vad_filter=filtro, vad_parameters={"threshold": 0.35} if filtro else None,
                                          word_timestamps=True, condition_on_previous_text=False)
        achou = False
        for t in trechos:
            fala = " ".join(t.text.split())
            if fala and t.end > t.start:
                achou = True
                print(json.dumps({"inicio": t.start, "fim": t.end, "total": info.duration, "texto": fala}), flush=True)
        if achou:
            break
    return 0


# ---------------------------------------------------------------- dublagem


def morrer_junto():
    """Se o motor morrer sem aviso (a VPS encerrou a sessão), o llama-server vai junto."""
    import ctypes
    ctypes.CDLL(None).prctl(1, 9)


class Llama:
    """Um llama-server da dublagem, que continua aberto entre os pedidos da mesma conexão."""

    def __init__(self):
        self.processo = self.modelos = self.porta = self.chave = self.registro = None

    def fechar(self):
        p, self.processo, self.modelos = self.processo, None, None
        if p and p.poll() is None:
            p.kill()
            p.wait()
        if self.registro and os.path.exists(self.registro):
            os.remove(self.registro)

    def abrir(self, ctx, programa, bibliotecas, arquivos, placa):
        if self.modelos == arquivos and self.processo and self.processo.poll() is None:
            return
        self.fechar()
        import secrets
        import socket
        with socket.socket() as s:
            s.bind(("127.0.0.1", 0))
            self.porta = s.getsockname()[1]
        self.chave = secrets.token_hex(24)
        # A chave vai pelo ambiente: na linha de comando, outros usuários da VPS a leriam.
        ambiente = {**os.environ, "LLAMA_API_KEY": self.chave,
                    "LD_LIBRARY_PATH": os.pathsep.join([*bibliotecas, *filter(None, [os.environ.get("LD_LIBRARY_PATH")])])}
        comando = [programa, "-m", arquivos[0], "--host", "127.0.0.1", "--port", str(self.porta), "--no-ui", "-np", "1", "-c", "4096"]
        if len(arquivos) > 1:
            comando += ["--mmproj", arquivos[1]]
        if placa:
            comando += ["-ngl", "999"]
        registro = self.registro = os.path.join(BASE, f"llama-{self.porta}.log")
        with open(registro, "wb") as erros:
            p = self.processo = subprocess.Popen(comando, stdin=subprocess.DEVNULL, stdout=erros, stderr=erros, env=ambiente, cwd=BASE, preexec_fn=morrer_junto)
        limite = time.monotonic() + 300
        while True:
            if ctx.parar.is_set():
                self.fechar()
                raise Cancelado
            if p.poll() is not None or time.monotonic() > limite:
                fim = " ".join(texto(registro).strip().splitlines()[-1:])[:200]
                self.fechar()
                raise Erro("motor_invalido", f"O motor de dublagem não abriu na máquina remota. {fim}")
            try:
                with urllib.request.urlopen(f"http://127.0.0.1:{self.porta}/health", timeout=2):
                    break
            except OSError:
                time.sleep(0.2)
        self.modelos = arquivos

    def pedir(self, ctx, rota, corpo, som=None):
        import http.client
        tipo, dados = "application/json", json.dumps(corpo).encode()
        if som is not None:
            tipo = "multipart/form-data; boundary=slt-fala-7c1e"
            campos = "".join(f'--slt-fala-7c1e\r\nContent-Disposition: form-data; name="{n}"\r\n\r\n{v}\r\n' for n, v in corpo.items())
            dados = (campos + '--slt-fala-7c1e\r\nContent-Disposition: form-data; name="file"; filename="fala.wav"\r\n\r\n').encode() + som + b"\r\n--slt-fala-7c1e--\r\n"
        c = http.client.HTTPConnection("127.0.0.1", self.porta, timeout=600)
        try:
            c.request("POST", rota, dados, {"Content-Type": tipo, "Authorization": f"Bearer {self.chave}"})
            r = c.getresponse()
            return r.status, r.read()
        except (OSError, http.client.HTTPException) as e:
            if ctx.parar.is_set():
                raise Cancelado from e
            self.fechar()
            raise Erro("motor_invalido", "O motor de dublagem parou na máquina remota.") from e
        finally:
            c.close()


class Llamas:
    """Os modelos da dublagem abertos. Com 11 GB de placa ficam dois: refazer uma fala alterna entre a voz e a
    escuta, e reabrir a voz (com o aquecimento) levava até dois minutos por rodada no Colab."""

    def __init__(self):
        self.abertos = []

    def fechar(self):
        for s in self.abertos:
            s.fechar()
        self.abertos = []

    def abrir(self, ctx, programa, bibliotecas, arquivos, placa):
        """O mais recente fica no fim da lista: é ele que atende os pedidos."""
        atual = next((s for s in self.abertos if s.modelos == arquivos), None) or Llama()
        self.abertos = [s for s in self.abertos if s is not atual]
        if atual.modelos is None:
            quantos = 1 if placa and ((gpu() or {}).get("memoriaTotal") or 0) >= 11000 else 0
            while len(self.abertos) > quantos:
                self.abertos.pop(0).fechar()
        self.abertos.append(atual)
        try:
            atual.abrir(ctx, programa, bibliotecas, arquivos, placa)
        except Erro:
            if len(self.abertos) == 1:
                raise
            # Outro programa pode estar usando a placa: tenta de novo com ela livre.
            self.fechar()
            self.abertos = [atual]
            atual.abrir(ctx, programa, bibliotecas, arquivos, placa)

    def pedir(self, ctx, rota, corpo, som=None):
        return self.abertos[-1].pedir(ctx, rota, corpo, som)


def preparar_llama(ctx, avisar):
    import tarfile
    if os.uname().machine != "x86_64":
        raise Erro("motor_invalido", "A dublagem remota precisa de uma máquina x86-64.")
    placa = ctx.rede.dispositivo == "GPU"
    pacotes = LLAMA_GPU if placa else LLAMA_CPU
    pasta, feito = os.path.join(BASE, "llama"), os.path.join(BASE, "llama.ok")
    versao = " ".join(p[2] for p in pacotes)
    if texto(feito) != versao:
        shutil.rmtree(pasta, ignore_errors=True)
        total, antes = sum(p[1] for p in pacotes), 0
        for nome, bytes_, sha256 in pacotes:
            pacote = buscar(LLAMA + nome, os.path.join(BASE, "cache-llama", nome), bytes_, sha256,
                            lambda f, a=antes, b=bytes_: avisar("motor", (a + f * b) / total), ctx.parar)
            with tarfile.open(pacote) as t:
                t.extractall(pasta, filter="data")
            antes += bytes_
        shutil.rmtree(os.path.join(BASE, "cache-llama"), ignore_errors=True)
        with open(feito, "w", encoding="utf-8") as f:
            f.write(versao)
    programa, bibliotecas = None, set()
    for raiz, _, nomes in os.walk(pasta):
        if "llama-server" in nomes:
            programa = os.path.join(raiz, "llama-server")
        if any(".so" in n for n in nomes):
            bibliotecas.add(raiz)
    if not programa:
        raise Erro("motor_invalido", "O motor de dublagem veio incompleto.")
    return programa, sorted(bibliotecas), placa


def dublar(ctx, etapa, avisar):
    """Uma lista de pedidos ao llama-server: traduções (texto), falas (voz) ou a conferência delas (escuta). O aplicativo decide tudo; aqui só roda a rede."""
    import zipfile
    arquivo = ctx.brutos.get(etapa["entrada"])
    if not arquivo or etapa["tarefa"] not in ("texto", "voz", "escuta"):
        raise Erro("pedido_invalido", "Os pedidos da dublagem não foram enviados.")
    avisar("preparando", 0, True)
    programa, bibliotecas, placa = preparar_llama(ctx, avisar)
    modelos, total, antes = [], sum(int(m["bytes"]) for m in etapa["arquivos"]), 0
    for m in etapa["arquivos"][:2]:
        url = m.get("url") or SITE + m["arquivo"]
        if not ARQUIVO_GGUF.match(m["arquivo"]) or not re.fullmatch(r"[0-9a-f]{64}", m["sha256"]) or (m.get("url") and not HF_GGUF.match(url)):
            raise Erro("pedido_invalido", "Modelo inválido no pedido.")
        modelos.append(buscar(url, os.path.join(MODELOS, m["arquivo"]), int(m["bytes"]), m["sha256"],
                              lambda f, a=antes, b=int(m["bytes"]): avisar("modelo", (a + f * b) / total), ctx.parar))
        antes += int(m["bytes"])
    avisar("carregando", 0, True)
    ctx.rede.fechar()
    ctx.rede.llama.abrir(ctx, programa, bibliotecas, modelos, placa)
    comeco, caminho = time.monotonic(), ctx.caminho("respostas", ".zip")
    with zipfile.ZipFile(arquivo) as entrada, zipfile.ZipFile(caminho, "w", zipfile.ZIP_STORED) as resposta:
        pedidos = json.loads(entrada.read("pedidos.json"))
        peso = sum(p.get("peso", 1) for p in pedidos) or 1
        feito, primeiro, falhas = 0, 0, {}
        for i, p in enumerate(pedidos):
            if ctx.parar.is_set():
                raise Cancelado
            corpo = p["corpo"]
            if etapa["tarefa"] == "voz":
                if p.get("referencia"):
                    corpo["speaker_ref_b64"] = base64.b64encode(entrada.read(p["referencia"])).decode()
                codigo, dados = ctx.rede.llama.pedir(ctx, "/tts", {**corpo, "response_format": "wav"})
                nome = f"{i}.wav"
            elif etapa["tarefa"] == "escuta":
                codigo, dados = ctx.rede.llama.pedir(ctx, "/v1/audio/transcriptions", corpo, entrada.read(p["referencia"]))
                nome = f"{i}.json"
            else:
                codigo, dados = ctx.rede.llama.pedir(ctx, "/v1/chat/completions", corpo)
                nome = f"{i}.json"
            if codigo == 200:
                resposta.writestr(nome, dados)
            else:
                falhas[i] = f"{codigo} {dados[:200].decode('utf-8', 'replace')}"
            feito += p.get("peso", 1)
            if i == 0:
                # A primeira resposta inclui o aquecimento da placa (minutos, no Colab): ela não serve de ritmo.
                comeco, primeiro = time.monotonic(), feito
            ritmo = (time.monotonic() - comeco) / (feito - primeiro) if feito > primeiro else None
            avisar("rodando", feito / peso, falta=ritmo * (peso - feito) if ritmo else None)
        resposta.writestr("falhas.json", json.dumps(falhas))
    ctx.prontos["respostas"] = caminho


# ---------------------------------------------------------------- canto


def driver():
    try:
        return int(subprocess.run(["nvidia-smi", "--query-gpu=driver_version", "--format=csv,noheader"], capture_output=True, text=True, timeout=20).stdout.split(".")[0])
    except (OSError, ValueError, subprocess.TimeoutExpired):
        return 0


def baixar_canto(progresso, parar):
    pasta, total, antes = os.path.join(MODELOS, "canto-ace-step-1.5"), sum(m[1] for m in MODELOS_CANTO), 0
    montagem = buscar(MONTAGEM[0], os.path.join(pasta, "montagem.py"), MONTAGEM[1], MONTAGEM[2], lambda f: None, parar)
    for nome, bytes_, sha256 in MODELOS_CANTO:
        buscar(CANTO.format(nome), os.path.join(pasta, nome), bytes_, sha256, lambda f, a=antes, b=bytes_: progresso((a + f * b) / total), parar)
        antes += bytes_
    return pasta, montagem


def cantar_local():
    """O mesmo canto no computador do cliente (Windows): o aplicativo já instalou as bibliotecas."""
    pedido, ultimo = json.loads(sys.stdin.buffer.read()), 0.0

    def baixando(f):
        nonlocal ultimo
        if time.monotonic() - ultimo > 0.5:
            ultimo = time.monotonic()
            print(json.dumps({"modelo": round(f, 4)}), flush=True)

    try:
        pasta, montagem = baixar_canto(baixando, threading.Event())
        return ace_step({**pedido, "pasta": pasta, "montagem": montagem})
    except Erro as e:
        print(json.dumps({"erro": str(e)}), flush=True)
    except Exception as e:  # noqa: BLE001 - o aplicativo precisa saber o que houve
        print(json.dumps({"erro": (str(e).splitlines() or [type(e).__name__])[0][:300]}), flush=True)
    return 1


def cantar(ctx, etapa, avisar):
    """Refaz a música com a letra nova: mesma melodia e mesmo tempo, com voz e instrumentos recriados."""
    arquivo = ctx.brutos.get(etapa["entrada"])
    if not arquivo or not re.fullmatch(r"[a-z]{2}", etapa["idioma"]) or not 0 < len(etapa["letra"]) <= 20000 or len(etapa["estilo"]) > 1000:
        raise Erro("pedido_invalido", "A música ou a letra não foi enviada.")
    if ctx.rede.dispositivo != "GPU" or os.uname().machine != "x86_64" or ((gpu() or {}).get("memoriaTotal") or 0) < 11000:
        raise Erro("sem_placa", "A música cantada precisa de uma máquina com placa NVIDIA de 12 GB ou mais.")
    avisar("preparando", 0, True)
    # O torch do PyPI pede um driver NVIDIA 580 ou mais novo; abaixo dele vai a versão com CUDA 12.6.
    torch = "torch==2.14.1" if driver() >= 580 else TORCH_CUDA12
    python = preparar_ambiente(ctx, "canto", [torch, "diffusers==0.43.0", "transformers==5.27.1", "accelerate==1.16.0", "soundfile==0.14.0"],
                               18 << 30, "a música cantada")
    pasta, montagem = baixar_canto(lambda f: avisar("modelo", f), ctx.parar)
    avisar("carregando", 0, True)
    ctx.rede.fechar()
    ctx.rede.llama.fechar()
    caminho = ctx.caminho("cantada", ".flac")
    pedido = {"pasta": pasta, "montagem": montagem, "arquivo": arquivo, "saida": caminho, "letra": etapa["letra"], "idioma": etapa["idioma"],
              "estilo": etapa["estilo"], "semente": int(etapa.get("semente", 7))}
    ambiente = {**os.environ, "HF_HUB_OFFLINE": "1", "PYTHONIOENCODING": "utf-8", "PYTORCH_CUDA_ALLOC_CONF": "expandable_segments:True"}
    comeco = None
    for linha in rodar_processo(ctx, [python, os.path.abspath(__file__), "cantar"], ambiente, json.dumps(pedido).encode()):
        if not linha.startswith(b'{"f"'):
            continue
        f = json.loads(linha)["f"]
        comeco = comeco or time.monotonic()
        passou = time.monotonic() - comeco
        avisar("rodando", f, True, passou * (1 - f) / f if f > 0.05 and passou > 1 else None)
    if not os.path.isfile(caminho):
        raise Erro("falha", "A máquina remota não devolveu a música.")
    ctx.prontos["cantada"] = caminho


def ace_step(p):
    """O processo do canto. Monta o modelo direto na placa: a RAM de um Colab gratuito não aguenta a cópia inteira."""
    import gc
    from types import SimpleNamespace

    # Sem isto o transformers busca código pronto na internet para acelerar o modelo; aqui só entra o que foi conferido.
    os.environ.update(USE_HUB_KERNELS="NO", HF_HUB_OFFLINE="1", HF_HUB_DISABLE_TELEMETRY="1", DIFFUSERS_VERBOSITY="error")
    import soundfile
    import torch

    def andou(f):
        print(json.dumps({"f": round(f, 3)}), flush=True)

    with open(p["montagem"], encoding="utf-8") as f:
        fonte = f.read()

    def trocar(de, para):
        nonlocal fonte
        if fonte.count(de) != 1:
            raise RuntimeError("a montagem do modelo mudou")
        fonte = fonte.replace(de, para)

    trocar("state_dict.update(load_file(p))", 'state_dict.update(load_file(p, device="cuda"))')
    trocar('    pipe.save_pretrained(output_dir, safe_serialization=True, max_shard_size="5GB")', "    return pipe")
    trocar('print("\\nConstructing transformer ...")', "state_dict.clear()")
    for parte in ("transformer", "condition_encoder", "audio_tokenizer", "audio_token_detokenizer"):
        trocar(f"{parte}.load_state_dict({parte}_sd, strict=True)", f"{parte}.load_state_dict({parte}_sd, strict=True); {parte}_sd.clear(); torch.cuda.empty_cache()")
    modulo = {"__name__": "montagem"}
    exec(compile(fonte, "montagem.py", "exec"), modulo)  # noqa: S102 - conferido por SHA-256
    # Em fp16 o modelo estoura e devolve silêncio; bf16 roda até na T4.
    torch.set_default_device("cuda")
    torch.set_default_dtype(torch.bfloat16)
    pipe = modulo["convert_ace_step_weights"](p["pasta"], "acestep-v15-turbo", "", "bf16")
    torch.set_default_device("cpu")
    torch.set_default_dtype(torch.float32)
    gc.collect()
    torch.cuda.empty_cache()
    pipe = pipe.to("cuda")
    pipe.vae.to(torch.float32)
    pipe.set_progress_bar_config(disable=True)
    andou(0.1)

    # O VAE da música inteira pede mais de 13 GB por minuto: aos pedaços de 12 s, com 1 s de sobra de cada lado.
    salto, passo, sobra = 1920, 300, 25
    decodificar, codificar = pipe.vae.decode, pipe.vae.encode

    def pedacos(n, fazer):
        partes = []
        for i in range(0, n, passo):
            x, y = max(0, i - sobra), min(n, i + passo + sobra)
            partes.append(fazer(x, y, i - x, min(n, i + passo) - x))
            torch.cuda.empty_cache()
        return torch.cat(partes, -1)

    def vae_decode(z, *_, **__):
        som = pedacos(z.shape[-1], lambda x, y, a, b: decodificar(z[..., x:y].float()).sample[..., a * salto:b * salto].cpu())
        return SimpleNamespace(sample=som)

    def vae_encode(som, *_, **__):
        latente = pedacos(som.shape[-1] // salto, lambda x, y, a, b: codificar(som[..., x * salto:y * salto].float()).latent_dist.sample()[..., a:b].cpu()).to(som.device)
        return SimpleNamespace(latent_dist=SimpleNamespace(sample=lambda *_, **__: latente))

    pipe.vae.decode, pipe.vae.encode = vae_decode, vae_encode
    audio, taxa = soundfile.read(p["arquivo"], dtype="float32", always_2d=True)
    if taxa != 48000 or audio.shape[1] != 2:
        raise RuntimeError("a música precisa ser estéreo a 48 kHz")
    musica = torch.from_numpy(audio.T.copy())
    passos = 8

    def no_passo(_, i, *__):
        andou(0.2 + 0.65 * (i + 1) / passos)
        return {}

    som = pipe(prompt=p["estilo"], lyrics=p["letra"], vocal_language=p["idioma"], task_type="cover", src_audio=musica, reference_audio=musica,
               audio_duration=musica.shape[1] / 48000, audio_cover_strength=1.0, num_inference_steps=passos,
               generator=torch.Generator("cpu").manual_seed(p["semente"]), callback_on_step_end=no_passo).audios
    som = torch.as_tensor(som).float().cpu().reshape(-1, torch.as_tensor(som).shape[-1])[:2].numpy().T
    if not np.isfinite(som).all() or np.abs(som).max() < 1e-4:
        raise RuntimeError("o modelo devolveu silêncio")
    quadros = audio.shape[0]
    som = np.pad(som, ((0, max(0, quadros - len(som))), (0, 0)))[:quadros]
    # Mesmo volume médio da original, sem passar do teto.
    ganho = float(np.sqrt((audio ** 2).mean()) / max(1e-6, np.sqrt((som ** 2).mean())))
    som = som * min(ganho, 0.98 / float(np.abs(som).max()))
    soundfile.write(p["saida"], som, 48000, "PCM_24", format="FLAC")
    andou(1)
    return 0


# ---------------------------------------------------------------- vídeo e áudio


def achar_ffmpeg(ctx):
    """O FFmpeg do Colab usa a placa de vídeo; sem ele, um FFmpeg próprio com versão fixa."""
    sistema = shutil.which("ffmpeg")
    if sistema and ctx.rede.dispositivo == "GPU":
        try:
            if b"h264_nvenc" in subprocess.run([sistema, "-hide_banner", "-encoders"], stdin=subprocess.DEVNULL, capture_output=True, timeout=30).stdout:
                return sistema
        except (OSError, subprocess.SubprocessError):
            pass
    preparar_ambiente(ctx, "midia", ["imageio-ffmpeg==0.6.0"], 1 << 30, "o conversor de vídeo e áudio")
    pasta = os.path.join(BASE, "midia", "lib", "python3.12", "site-packages", "imageio_ffmpeg", "binaries")
    programa = next((os.path.join(pasta, n) for n in sorted(os.listdir(pasta)) if n.startswith("ffmpeg-")), None)
    if not programa:
        raise Erro("motor_invalido", "O conversor de vídeo e áudio veio incompleto.")
    os.chmod(programa, 0o755)
    return programa


def filtro_de_volume(ganho, pico, teto, taxa):
    """Igual a LoudnessPlan.Filter no aplicativo."""
    if pico + ganho <= teto:
        return f"volume={ganho:.2f}dB"
    limite = 10 ** (teto / 20)
    return f"volume={ganho:.2f}dB,aresample=176400,alimiter=limit={limite:.4f}:attack=5:release=80:level=disabled:latency=1,aresample={taxa}"


def completar_ganho(ganho, volume, pico, depois, alvo, teto):
    """O ganho que falta depois de medir com o limitador, pelo que rendeu cada dB acima do teto."""
    rendeu = min(1, max(1 / 3, 1 - (volume + ganho - depois) / max(ganho - (teto - pico), 0.01)))
    return min(20.0, ganho + (alvo - depois) / rendeu)


def ler_volume(registro):
    """O resumo do loudnorm: (volume em LUFS, pico em dBTP), ou None no silêncio."""
    achado = re.findall(r"\{[^{}]*\"input_i\"[^{}]*\}", registro)
    if not achado:
        raise RuntimeError("o volume não pôde ser medido")
    m = json.loads(achado[-1])
    volume, pico = float(m["input_i"]), float(m["input_tp"])
    return (volume, pico) if math.isfinite(volume) and volume > -70 else None


def converter(ctx, etapa, avisar):
    """Uma conversão do aplicativo, com os argumentos montados lá. Cada tentativa troca só o codificador."""
    arquivo = ctx.brutos.get(etapa["entrada"])
    if not arquivo or not all(re.fullmatch(r"[a-z0-9]{2,5}", etapa[c]) for c in ("extensao", "extensaoEntrada")) or not etapa["comandos"]:
        raise Erro("pedido_invalido", "O arquivo da conversão não foi enviado.")
    avisar("preparando", 0, True)
    programa = achar_ffmpeg(ctx)
    # O nome certo ajuda o FFmpeg a reconhecer o formato.
    certo = ctx.caminho("original", "." + etapa["extensaoEntrada"])
    os.replace(arquivo, certo)
    ctx.brutos[etapa["entrada"]] = certo
    saida_, duracao, filtro = ctx.caminho("convertido", "." + etapa["extensao"]), float(etapa.get("duracao") or 0), ""

    def rodar(argumentos, de, ate):
        trocas = {"{entrada}": certo, "{saida}": saida_, "{filtro}": filtro}
        comando = [programa, *(trocas.get(a, a.replace("{filtro}", filtro)) for a in argumentos)]
        comeco = time.monotonic()
        for linha in rodar_processo(ctx, comando, os.environ):
            if linha.startswith(b"out_time_us=") and duracao > 0 and linha[12:].strip().isdigit():
                f = min(1, int(linha[12:]) / 1e6 / duracao)
                passou = time.monotonic() - comeco
                avisar("rodando", de + (ate - de) * f, falta=passou * (1 - f) / f if f > 0.02 else None)
        return texto(os.path.join(ctx.pasta, "processo.log"))

    avisar("rodando", 0, True)
    comeco = 0.0
    if volume := etapa.get("volume"):
        alvo, teto, taxa, comeco = float(volume["alvo"]), float(volume["teto"]), int(volume["taxa"]), 0.5
        filtro = "anull"
        medido = ler_volume(rodar(etapa["medir"], 0, 0.25))
        if medido:
            ganho = min(20.0, alvo - medido[0])
            filtro = filtro_de_volume(ganho, medido[1], teto, taxa)
            # O limitador tira um pouco do volume: confere e completa. Uma correção pequena dispensa nova medida.
            for medida in (1, 2, 3):
                depois = ler_volume(rodar(etapa["medir"], 0.17 + medida * 0.08, 0.25 + medida * 0.08)) if medido[1] + ganho > teto else None
                falta = completar_ganho(ganho, *medido, depois[0], alvo, teto) - ganho if depois else 0
                if medida == 3 or abs(falta) < 0.05:
                    break
                ganho += falta
                filtro = filtro_de_volume(ganho, medido[1], teto, taxa)
                if abs(falta) <= 1:
                    break
    for i, argumentos in enumerate(etapa["comandos"]):
        try:
            if os.path.exists(saida_):
                os.remove(saida_)
            rodar(argumentos, comeco, 1)
            break
        except RuntimeError as e:
            if i + 1 == len(etapa["comandos"]):
                raise Erro("conversao", f"A conversão falhou na máquina remota: {str(e)[:200]}") from e
    if not os.path.isfile(saida_) or not os.path.getsize(saida_):
        raise Erro("conversao", "A máquina remota não devolveu o arquivo convertido.")
    ctx.prontos["convertido"] = saida_


ETAPAS = {"roformer": separar, "rock": separar, "dueto": dividir, "guitarra": dividir, "apollo": restaurar}


# ---------------------------------------------------------------- trabalho


class Trabalho:
    def __init__(self, id_, rede):
        self.id, self.rede = id_, rede
        self.pasta = os.path.join(TRABALHOS, id_)
        self.parar = threading.Event()
        self.faixas = {}
        # Arquivos enviados e entregues como estão (a transcrição não passa pelo FLAC estéreo das faixas).
        self.brutos, self.prontos = {}, {}
        self.criadas = 0
        os.makedirs(self.pasta)

    def caminho(self, nome, extensao):
        if not NOME.match(nome):
            raise Erro("pedido_invalido", "Nome de faixa inválido.")
        return os.path.join(self.pasta, nome + extensao)

    def novo(self, nome, quadros):
        # Um arquivo por faixa criada: reabrir um que ainda está mapeado estragaria a faixa anterior.
        self.criadas += 1
        caminho = self.caminho(nome, f"-{self.criadas}.npy")
        self.faixas[nome] = np.lib.format.open_memmap(caminho, "w+", np.float32, (2, quadros))
        return self.faixas[nome]

    def audio(self, nome):
        if nome not in self.faixas:
            raise Erro("pedido_invalido", f"A faixa {nome} não foi enviada.")
        return self.faixas[nome]

    def trocar(self, de, para):
        self.caminho(para, ".npy")
        self.faixas[para] = self.faixas.pop(de)

    def ler(self, nome, arquivo, ganho):
        import soundfile
        with soundfile.SoundFile(arquivo) as f:
            if f.samplerate != TAXA or f.channels != 2 or f.frames <= 0:
                raise Erro("pedido_invalido", "O áudio enviado precisa ser estéreo a 44,1 kHz.")
            destino, i = self.novo(nome, f.frames), 0
            for parte in f.blocks(1 << 20, dtype="float32", always_2d=True):
                destino[:, i:i + len(parte)] = parte.T / np.float32(ganho)
                i += len(parte)
        os.remove(arquivo)

    def entregar(self, nome, indice, quantos):
        if nome in self.prontos:
            self.mandar(nome, self.prontos.pop(nome), indice, quantos, 1.0, 0)
            return
        import soundfile
        x, caminho = self.audio(nome), self.caminho(nome, ".flac")
        pico = max((float(np.abs(x[:, i:i + (1 << 20)]).max()) for i in range(0, x.shape[1], 1 << 20)), default=0)
        # Acima de 0 dBFS o FLAC cortaria: vai reduzido e o aplicativo devolve o ganho.
        ganho = 1.0 if pico < 0.999 else 0.999 / pico
        with soundfile.SoundFile(caminho, "w", TAXA, 2, "PCM_24", format="FLAC") as f:
            for i in range(0, x.shape[1], 1 << 20):
                f.write((x[:, i:i + (1 << 20)] * np.float32(ganho)).T)
        self.mandar(nome, caminho, indice, quantos, ganho, x.shape[1])

    def mandar(self, nome, caminho, indice, quantos, ganho, quadros):
        h = hashlib.sha256()
        with open(caminho, "rb") as f:
            while parte := f.read(1 << 20):
                h.update(parte)
        enviar({"tipo": "arquivo", "nome": nome, "indice": indice, "quantos": quantos, "bytes": os.path.getsize(caminho),
                "sha256": h.hexdigest(), "ganho": ganho, "quadros": quadros})
        with open(caminho, "rb") as f:
            while parte := f.read(BLOCO):
                if self.parar.is_set():
                    raise Cancelado
                enviar({"tipo": "bloco"}, parte)
        os.remove(caminho)

    def executar(self, pedido):
        inicio = time.monotonic()
        etapas = pedido["etapas"]
        for i, etapa in enumerate(etapas):
            tipo = etapa["tipo"]
            if tipo == "fala":
                self.rede.llama.fechar()
                transcrever(self, etapa, lambda fase, f, ja=False, falta=None, i=i: self.avisar(fase, "fala", i, len(etapas), f, ja, falta))
                continue
            if tipo == "dublagem":
                dublar(self, etapa, lambda fase, f, ja=False, falta=None, i=i: self.avisar(fase, "dublagem", i, len(etapas), f, ja, falta))
                continue
            if tipo == "canto":
                cantar(self, etapa, lambda fase, f, ja=False, falta=None, i=i: self.avisar(fase, "canto", i, len(etapas), f, ja, falta))
                continue
            if tipo == "midia":
                converter(self, etapa, lambda fase, f, ja=False, falta=None, i=i: self.avisar(fase, "midia", i, len(etapas), f, ja, falta))
                continue
            self.rede.llama.fechar()
            if tipo not in ETAPAS:
                raise Erro("pedido_invalido", "Etapa desconhecida: atualize o motor remoto.")

            def baixando(f, tipo=tipo, i=i):
                self.avisar("modelo", tipo, i, len(etapas), f)

            modelo = baixar(etapa["modelo"], baixando, self.parar)
            self.avisar("carregando", tipo, i, len(etapas), 0, True)
            self.rede.abrir(modelo)
            comeco = time.monotonic()

            def andou(f, tipo=tipo, i=i, comeco=comeco):
                passou = time.monotonic() - comeco
                self.avisar("rodando", tipo, i, len(etapas), f, falta=passou * (1 - f) / f if f > 0.01 else None)

            ETAPAS[tipo](self, etapa, andou)
            self.avisar("rodando", tipo, i, len(etapas), 1, True)
        calculo = time.monotonic() - inicio
        for k, nome in enumerate(pedido["entregar"]):
            self.entregar(nome, k, len(pedido["entregar"]))
        enviar({"tipo": "pronto", "trabalho": self.id, "segundos": round(calculo, 2), "dispositivo": self.rede.dispositivo})

    ultimo_aviso = 0.0

    def avisar(self, fase, etapa, indice, quantas, fracao, ja=False, falta=None):
        agora = time.monotonic()
        if not ja and agora - self.ultimo_aviso < 0.25:
            return
        self.ultimo_aviso = agora
        enviar({"tipo": "progresso", "fase": fase, "etapa": etapa, "indice": indice, "quantas": quantas, "fracao": round(fracao, 4),
                "falta": None if falta is None else round(falta, 1)})

    def apagar(self):
        self.faixas.clear()
        shutil.rmtree(self.pasta, ignore_errors=True)


def trancar():
    """Um motor por máquina: dois aplicativos não disputam a mesma GPU."""
    try:
        import fcntl
    except ImportError:
        return True
    f = open(os.path.join(BASE, "motor.trava"), "w", encoding="utf-8")
    try:
        fcntl.flock(f, fcntl.LOCK_EX | fcntl.LOCK_NB)
    except OSError:
        return None
    return f


class Servidor:
    def __init__(self):
        self.entrada = sys.stdin.buffer
        self.trabalho = self.linha = None
        self.recebendo = None
        import onnxruntime
        onnxruntime.set_default_logger_severity(3)
        self.rede = Rede(onnxruntime)

    def servir(self):
        saida.write(MARCA)
        saida.flush()
        trava = trancar()
        if trava is None:
            enviar({"tipo": "erro", "codigo": "ocupada", "mensagem": "A máquina já está em uso por outra janela do Converter."})
            return
        # Restos de uma conexão que caiu.
        shutil.rmtree(TRABALHOS, ignore_errors=True)
        os.makedirs(TRABALHOS, exist_ok=True)
        self.rede.provar()
        placa = gpu()
        enviar({"tipo": "ola", "protocolo": PROTOCOLO, "dispositivo": self.rede.dispositivo, "gpu": placa and placa["nome"],
                "cpus": os.cpu_count(), "motor": self.rede.ort.__version__,
                "modelos": sorted(m for m in os.listdir(MODELOS) if m.endswith(".onnx")) if os.path.isdir(MODELOS) else []})
        threading.Thread(target=self.medir, daemon=True).start()
        try:
            while linha := self.entrada.readline(1 << 20):
                self.tratar(json.loads(linha))
        finally:
            self.cancelar(True)

    def medir(self):
        m = Medidor()
        while True:
            try:
                enviar(m.ler())
            except (OSError, ValueError):
                os._exit(0)
            time.sleep(2)

    def bytes_(self, n):
        dados = self.entrada.read(n)
        if len(dados) != n:
            raise EOFError
        return dados

    def tratar(self, m):
        cmd = m.get("cmd")
        if cmd == "trabalho":
            # O trabalho anterior já entregou tudo e só falta apagar a pasta dele.
            if self.linha:
                self.linha.join(10)
            if self.linha and self.linha.is_alive():
                enviar({"tipo": "erro", "codigo": "ocupada", "mensagem": "Já existe um trabalho rodando."})
                return
            if not re.fullmatch(r"[0-9a-f]{32}", m["id"]):
                raise ValueError("id")
            if self.trabalho:
                self.trabalho.apagar()
            self.trabalho = Trabalho(m["id"], self.rede)
        elif cmd == "arquivo":
            total = int(m["bytes"])
            if not 0 < total <= MAX_ARQUIVO or total * (3 if m.get("bruto") else 12) > shutil.disk_usage(BASE).free:
                raise Erro("sem_disco", "A máquina remota não tem espaço em disco para este arquivo.")
            destino = self.trabalho.caminho(m["nome"], ".flac")
            self.recebendo = {**m, "destino": destino, "f": open(destino, "wb"), "h": hashlib.sha256(), "feito": 0, "avisado": 0}
        elif cmd == "bloco":
            dados, r = self.bytes_(int(m["n"])), self.recebendo
            if r is None:
                return
            r["f"].write(dados)
            r["h"].update(dados)
            r["feito"] += len(dados)
            if r["feito"] - r["avisado"] >= 1 << 19 or r["feito"] >= r["bytes"]:
                r["avisado"] = r["feito"]
                enviar({"tipo": "recebido", "nome": r["nome"], "bytes": r["feito"]})
            if r["feito"] >= r["bytes"]:
                r["f"].close()
                self.recebendo = None
                if r["feito"] != r["bytes"] or r["h"].hexdigest() != r["sha256"]:
                    raise Erro("envio_divergente", "O áudio chegou diferente na máquina remota.")
                if r.get("bruto"):
                    self.trabalho.brutos[r["nome"]] = r["destino"]
                else:
                    self.trabalho.ler(r["nome"], r["destino"], float(r["ganho"]))
        elif cmd == "iniciar":
            self.linha = threading.Thread(target=self.executar, args=(self.trabalho, m), daemon=True)
            self.linha.start()
        elif cmd == "cancelar":
            self.cancelar(False)
        elif cmd == "limpar":
            if not (self.linha and self.linha.is_alive()):
                self.rede.fechar()
                shutil.rmtree(MODELOS, ignore_errors=True)
            enviar({"tipo": "limpo"})

    def executar(self, trabalho, pedido):
        try:
            trabalho.executar(pedido)
        except Cancelado:
            enviar({"tipo": "cancelado", "trabalho": trabalho.id})
        except Erro as e:
            enviar({"tipo": "erro", "codigo": e.codigo, "mensagem": str(e)})
        except MemoryError:
            enviar({"tipo": "erro", "codigo": "sem_memoria", "mensagem": "A máquina remota ficou sem memória RAM."})
        except Exception as e:  # noqa: BLE001 - o aplicativo precisa saber o que houve
            curto = str(e).splitlines()[0][:300] if str(e) else type(e).__name__
            memoria = "allocate memory" in str(e) or "out of memory" in str(e).lower()
            enviar({"tipo": "erro", "codigo": "sem_memoria" if memoria else "falha",
                    "mensagem": "A GPU da máquina remota ficou sem memória." if memoria else f"Falha no motor remoto: {curto}"})
        finally:
            trabalho.apagar()

    def cancelar(self, saindo):
        t = self.trabalho
        if t:
            t.parar.set()
            fim = time.monotonic() + 20
            while self.linha and self.linha.is_alive() and time.monotonic() < fim:
                self.rede.interromper()
                self.linha.join(0.2)
            t.apagar()
        if saindo:
            self.rede.llama.fechar()
        if t:
            if not saindo and not self.linha:
                enviar({"tipo": "cancelado", "trabalho": t.id})
        self.trabalho = self.recebendo = self.linha = None


def principal():
    if sys.argv[1:] == ["transcrever"]:
        return whisper()
    if sys.argv[1:] == ["cantar"]:
        return ace_step(json.loads(sys.stdin.buffer.read()))
    if sys.argv[1:] == ["cantar-local"]:
        return cantar_local()
    if sys.argv[1:] != ["servir"]:
        print("uso: slt_motor.py servir", file=sys.stderr)
        return 2
    servidor = Servidor()
    try:
        servidor.servir()
    except Erro as e:
        enviar({"tipo": "erro", "codigo": e.codigo, "mensagem": str(e)})
        servidor.cancelar(True)
    except (EOFError, BrokenPipeError):
        servidor.cancelar(True)
    return 0


if __name__ == "__main__":
    codigo = principal()
    try:
        saida.flush()
    except OSError:
        pass
    os._exit(codigo)
