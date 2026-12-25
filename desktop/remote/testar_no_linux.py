# SPDX-License-Identifier: GPL-3.0-or-later
"""Ensaio do motor remoto num Linux de verdade: preparo, prova, um trabalho com o Apollo, uma
transcrição, uma conversão com volume igual, cancelamento e limpeza. Usa só a biblioteca padrão; nenhum áudio é tocado.
fala-ensaio.flac foi sintetizado com o Kokoro-82M do próprio Converter.

    python3 desktop/remote/testar_no_linux.py
"""
import hashlib
import io
import json
import os
import platform
import shutil
import subprocess
import sys
import tarfile
import tempfile
import time
import urllib.request
import uuid

AQUI = os.path.dirname(os.path.abspath(__file__))
UV = {
    "x86_64": ("uv-x86_64-unknown-linux-gnu.tar.gz", "5ef099434875a9c9178db4c6d058b829f9b0619aaf9258ee38dec848acc216b9"),
    "aarch64": ("uv-aarch64-unknown-linux-gnu.tar.gz", "8c02faed8eca1fba99194a9ee56c4795ff78d894bb28559cc2898257d7a88fef"),
}
APOLLO = {"arquivo": "apollo-restauracao-fp32-v1.onnx", "bytes": 73947536,
          "sha256": "bd0e9aeb69c84056715e7bfc6386cbb8cf17e7e980add13b87177afceec2d893"}


class Canal:
    def __init__(self, base):
        self.p = subprocess.Popen(["./venv/bin/python", "slt_motor.py", "servir"], cwd=base, stdin=subprocess.PIPE, stdout=subprocess.PIPE)
        assert self.p.stdout.readline() == b"SLT-MOTOR 1\n"

    def ler(self, *tipos):
        """A próxima mensagem de um dos tipos; as outras são mostradas e descartadas."""
        while True:
            linha = self.p.stdout.readline()
            assert linha, "o motor fechou a conexão"
            m = json.loads(linha)
            m["dados"] = self.p.stdout.read(m["n"]) if m.get("n") else b""
            if m["tipo"] == "erro" and "erro" not in tipos:
                raise AssertionError(m)
            if m["tipo"] in tipos:
                return m

    def enviar(self, dados=b"", **m):
        if dados:
            m["n"] = len(dados)
        self.p.stdin.write(json.dumps(m).encode() + b"\n" + dados)
        self.p.stdin.flush()

    def trabalho(self, flac, modelo):
        self.enviar(cmd="trabalho", id=uuid.uuid4().hex)
        self.enviar(cmd="arquivo", nome="entrada", bytes=len(flac), sha256=hashlib.sha256(flac).hexdigest(), ganho=1)
        for i in range(0, len(flac), 1 << 18):
            self.enviar(flac[i:i + (1 << 18)], cmd="bloco")
        self.enviar(cmd="iniciar", etapas=[{"tipo": "apollo", "modelo": modelo, "entrada": "entrada", "saida": "restaurado", "corteHz": 8000, "mistura": 1}], entregar=["restaurado"])

    def transcrever(self, flac, nome="tiny"):
        self.enviar(cmd="trabalho", id=uuid.uuid4().hex)
        self.enviar(cmd="arquivo", nome="audio", bytes=len(flac), sha256=hashlib.sha256(flac).hexdigest(), ganho=1, bruto=True)
        self.enviar(flac, cmd="bloco")
        self.enviar(cmd="iniciar", etapas=[{"tipo": "fala", "nome": nome, "idioma": "pt", "entrada": "audio"}], entregar=["legenda"])

    def igualar(self, flac):
        """O volume igual do lote: mede, aplica o ganho e grava em MP3; o primeiro codificador falha de propósito."""
        inicio = ["-hide_banner", "-nostdin", "-v", "error", "-n", "-progress", "pipe:1", "-nostats", "-i", "{entrada}"]
        self.enviar(cmd="trabalho", id=uuid.uuid4().hex)
        self.enviar(cmd="arquivo", nome="arquivo", bytes=len(flac), sha256=hashlib.sha256(flac).hexdigest(), ganho=1, bruto=True)
        self.enviar(flac, cmd="bloco")
        self.enviar(cmd="iniciar", entregar=["convertido"], etapas=[{
            "tipo": "midia", "entrada": "arquivo", "extensaoEntrada": "flac", "extensao": "mp3", "duracao": 13.6,
            "medir": ["info" if a == "error" else a for a in inicio] + ["-af", "{filtro},loudnorm=print_format=json", "-f", "null", "-"],
            "volume": {"alvo": -20, "teto": -1, "taxa": 24000},
            "comandos": [inicio + ["-c:a", "nao_existe", "{saida}"], inicio + ["-af", "{filtro}", "-c:a", "libmp3lame", "-b:a", "128k", "{saida}"]]}])

    def fechar(self):
        self.p.stdin.close()
        self.p.wait(30)


def main():
    base = tempfile.mkdtemp(prefix="slt-motor-")
    try:
        arquivo, sha = UV[platform.machine()]
        pacote = urllib.request.urlopen(f"https://github.com/astral-sh/uv/releases/download/0.14.0/{arquivo}").read()
        assert hashlib.sha256(pacote).hexdigest() == sha, "uv diferente do fixado"
        with tarfile.open(fileobj=io.BytesIO(pacote)) as t:
            uv = next(m for m in t.getmembers() if m.name.endswith("/uv"))
            with open(os.path.join(base, "uv"), "wb") as f:
                f.write(t.extractfile(uv).read())
        for nome in ("slt_motor.py", "instalar.sh"):
            shutil.copy(os.path.join(AQUI, nome), base)
        inicio = time.time()
        saida = subprocess.run(["sh", os.path.join(base, "instalar.sh"), "ensaio"], stdout=subprocess.PIPE, text=True, check=True).stdout
        assert saida.strip().endswith("SLT 1 pronto"), saida
        with open(os.path.join(base, "versao"), encoding="utf-8") as f:
            assert f.read().strip() == "ensaio"
        assert not os.path.exists(os.path.join(base, "cache"))
        print(f"preparo em {time.time() - inicio:.0f} s")

        flac = os.path.join(base, "ensaio.flac")
        subprocess.run(["./venv/bin/python", "-c", """
import numpy as np, soundfile, sys
t = np.arange(66150) / 44100
r = np.random.default_rng(7)
s = 0.4 * np.sin(2 * np.pi * 220 * t) + 0.1 * np.sin(2 * np.pi * 3000 * t) + 0.02 * r.standard_normal(t.size)
soundfile.write(sys.argv[1], np.stack([s, s * 0.8], 1), 44100, subtype="PCM_24")
""", flac], cwd=base, check=True)
        with open(flac, "rb") as f:
            audio = f.read()

        canal = Canal(base)
        ola = canal.ler("ola")
        print("motor:", ola["dispositivo"], ola["motor"], ola["cpus"], "CPUs")
        maquina = canal.ler("maquina")
        assert maquina["ramTotal"] > 0 and maquina["discoTotal"] > 0
        # O segundo motor na mesma máquina é recusado em vez de disputar a GPU.
        outro = Canal(base)
        assert outro.ler("erro")["codigo"]
        outro.fechar()

        modelo = APOLLO
        canal.trabalho(audio, modelo)
        cab = canal.ler("arquivo")
        dados = b""
        while len(dados) < cab["bytes"]:
            dados += canal.ler("bloco")["dados"]
        assert hashlib.sha256(dados).hexdigest() == cab["sha256"] and dados[:4] == b"fLaC"
        assert cab["quadros"] == 66150
        pronto = canal.ler("pronto")
        print(f"Apollo: 1,5 s de áudio em {pronto['segundos']} s")

        def limpo():
            fim = time.monotonic() + 10
            while os.listdir(os.path.join(base, "trabalhos")):
                assert time.monotonic() < fim, "o áudio ficou na máquina"
                time.sleep(0.1)

        limpo()
        canal.trabalho(audio, modelo)
        canal.ler("progresso")
        canal.enviar(cmd="cancelar")
        canal.ler("cancelado")
        limpo()

        with open(os.path.join(AQUI, "fala-ensaio.flac"), "rb") as f:
            fala = f.read()
        inicio = time.time()
        canal.transcrever(fala)
        canal.ler("arquivo")
        srt = canal.ler("bloco")["dados"].decode()
        pronto = canal.ler("pronto")
        assert srt.startswith("1\n00:00:0") and srt.count(" --> ") == 3 and "legenda" in srt and "café" in srt, srt
        print(f"transcrição: 13,6 s de fala em {pronto['segundos']} s ({time.time() - inicio:.0f} s com o preparo)")
        limpo()
        # A segunda vez usa as bibliotecas e o modelo que já estão lá; cancelar encerra o processo do Whisper.
        canal.transcrever(fala)
        while canal.ler("progresso")["fase"] != "carregando":
            pass
        canal.enviar(cmd="cancelar")
        canal.ler("cancelado")
        limpo()
        canal.transcrever(fala, "inexistente")
        assert canal.ler("erro")["codigo"] == "pedido_invalido"
        limpo()

        canal.igualar(fala)
        cab, dados = canal.ler("arquivo"), b""
        while len(dados) < cab["bytes"]:
            dados += canal.ler("bloco")["dados"]
        pronto = canal.ler("pronto")
        assert hashlib.sha256(dados).hexdigest() == cab["sha256"] and (dados[:3] == b"ID3" or dados[0] == 0xFF)
        print(f"volume igual: 13,6 s de áudio em {pronto['segundos']} s")
        limpo()

        # Conexão que cai no meio: o motor termina sozinho e não deixa o áudio para trás.
        canal.trabalho(audio, modelo)
        canal.ler("progresso")
        canal.fechar()
        limpo()
        falso = Canal(base)
        falso.ler("ola")
        falso.trabalho(audio, {**modelo, "arquivo": "../fora.onnx"})
        falso.ler("erro")
        falso.fechar()
        print("cancelamento, queda da conexão e recusa: ok")
    finally:
        shutil.rmtree(base, ignore_errors=True)


if __name__ == "__main__":
    sys.exit(main())
