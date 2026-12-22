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
ARQUIVO_MODELO = re.compile(r"^[a-z0-9.-]{1,90}\.onnx$")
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
        with open(caminho, encoding="utf-8") as f:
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
    os.makedirs(MODELOS, exist_ok=True)
    destino = os.path.join(MODELOS, nome)
    if conferir(destino, bytes_, sha256):
        return destino
    if shutil.disk_usage(BASE).free < bytes_ + (1 << 30):
        raise Erro("sem_disco", "A máquina remota não tem espaço em disco para o modelo.")
    parcial, h, feito = destino + ".baixando", hashlib.sha256(), 0
    pedido = urllib.request.Request(SITE + nome, headers={"User-Agent": "SLT-Motor/1"})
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
        raise Erro("sem_rede", f"A máquina remota não conseguiu baixar o modelo: {e}") from e
    if feito != bytes_ or h.hexdigest() != sha256:
        os.remove(parcial)
        raise Erro("modelo_divergente", "O modelo baixado na máquina remota não confere e foi descartado.")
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


ETAPAS = {"roformer": separar, "rock": separar, "dueto": dividir, "guitarra": dividir, "apollo": restaurar}


# ---------------------------------------------------------------- trabalho


class Trabalho:
    def __init__(self, id_, rede):
        self.id, self.rede = id_, rede
        self.pasta = os.path.join(TRABALHOS, id_)
        self.parar = threading.Event()
        self.faixas = {}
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
        import soundfile
        x, caminho = self.audio(nome), self.caminho(nome, ".flac")
        pico = max((float(np.abs(x[:, i:i + (1 << 20)]).max()) for i in range(0, x.shape[1], 1 << 20)), default=0)
        # Acima de 0 dBFS o FLAC cortaria: vai reduzido e o aplicativo devolve o ganho.
        ganho = 1.0 if pico < 0.999 else 0.999 / pico
        with soundfile.SoundFile(caminho, "w", TAXA, 2, "PCM_24", format="FLAC") as f:
            for i in range(0, x.shape[1], 1 << 20):
                f.write((x[:, i:i + (1 << 20)] * np.float32(ganho)).T)
        h = hashlib.sha256()
        with open(caminho, "rb") as f:
            while parte := f.read(1 << 20):
                h.update(parte)
        enviar({"tipo": "arquivo", "nome": nome, "indice": indice, "quantos": quantos, "bytes": os.path.getsize(caminho),
                "sha256": h.hexdigest(), "ganho": ganho, "quadros": x.shape[1]})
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
            if not 0 < total <= MAX_ARQUIVO or total * 12 > shutil.disk_usage(BASE).free:
                raise Erro("sem_disco", "A máquina remota não tem espaço em disco para este áudio.")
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
                self.trabalho.ler(r["nome"], r["destino"], float(r["ganho"]))
        elif cmd == "iniciar":
            self.linha = threading.Thread(target=self.executar, args=(self.trabalho, m), daemon=True)
            self.linha.start()
        elif cmd == "cancelar":
            self.cancelar(False)
        elif cmd == "limpar":
            if not (self.linha and self.linha.is_alive()):
                self.rede.sessao = self.rede.caminho = None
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
            if not saindo and not self.linha:
                enviar({"tipo": "cancelado", "trabalho": t.id})
        self.trabalho = self.recebendo = self.linha = None


def principal():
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
