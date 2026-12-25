"""Prepara o motor da dublagem (llama.cpp, MIT) com versão e SHA-256 fixos.

    python scripts/dublagem.py windows   # packages/dublagem/windows, para o aplicativo e o plugin
    python scripts/dublagem.py android   # android/app/src/main/jniLibs/arm64-v8a
"""
import hashlib
import io
import os
import pathlib
import subprocess
import sys
import tarfile
import urllib.request
import zipfile

RAIZ = pathlib.Path(__file__).resolve().parent.parent
VERSAO = 'b13678'
PACOTES = {
    'windows': ('llama-b13678-bin-win-vulkan-x64.zip', '4e82d3af94b8f50085916fd837c54f2e1b9f5d15a3aba3fceeaec718d0e2d6ae'),
    'android': ('llama-b13678-bin-android-arm64.tar.gz', '96da7011be62b44f58cd7064e992fb087a229246948e3243d3b23f82e4f4161c'),
}
# Só o servidor: os outros programas do pacote não são usados.
COMUNS = ['llama-server', 'llama-server-impl', 'llama-common', 'llama', 'mtmd', 'ggml', 'ggml-base']


def baixar(alvo):
    nome, sha = PACOTES[alvo]
    guardado = RAIZ / 'outputs' / 'dublagem' / nome
    if not guardado.exists() or hashlib.sha256(guardado.read_bytes()).hexdigest() != sha:
        guardado.parent.mkdir(parents=True, exist_ok=True)
        dados = urllib.request.urlopen(f'https://github.com/ggml-org/llama.cpp/releases/download/{VERSAO}/{nome}').read()
        if hashlib.sha256(dados).hexdigest() != sha:
            raise SystemExit(f'{nome} não confere com o SHA-256 fixado.')
        guardado.write_bytes(dados)
    return guardado.read_bytes(), sha


def limpar(pasta, padrao='*'):
    pasta.mkdir(parents=True, exist_ok=True)
    for antigo in pasta.rglob(padrao):
        if antigo.is_file():
            antigo.unlink()


def windows():
    dados, sha = baixar('windows')
    destino = RAIZ / 'packages/dublagem/windows'
    limpar(destino)
    (destino / 'gpu').mkdir(exist_ok=True)
    with zipfile.ZipFile(io.BytesIO(dados)) as z:
        for item in z.namelist():
            nome = pathlib.PurePosixPath(item).name
            base = nome.rsplit('.', 1)[0]
            if nome == 'ggml-vulkan.dll':
                # Alguns drivers antigos derrubam o processo só de carregar esta DLL: o aplicativo a testa à parte.
                (destino / 'gpu' / nome).write_bytes(z.read(item))
            elif base in COMUNS and nome != 'llama.exe' or base.startswith('ggml-cpu-') or nome in ('libomp.dll', 'LICENSE-LLVM-OpenMP'):
                (destino / nome).write_bytes(z.read(item))
    licenca = RAIZ / 'packages/dublagem/llama.cpp-LICENSE.txt'
    (destino / 'llama.cpp-LICENSE.txt').write_bytes(licenca.read_bytes())
    (destino / 'versao.txt').write_text(f'llama.cpp {VERSAO} {sha}\n', encoding='utf-8')
    print(f'Motor da dublagem em {destino} ({sum(f.stat().st_size for f in destino.rglob("*") if f.is_file()) // 2**20} MB).')


def strip():
    sdk = pathlib.Path(os.environ.get('ANDROID_HOME') or pathlib.Path(os.environ.get('LOCALAPPDATA', '')) / 'Android/Sdk')
    achados = sorted((sdk / 'ndk/27.0.12077973').glob('toolchains/llvm/prebuilt/*/bin/llvm-strip*'))
    if not achados:
        raise SystemExit('Instale o NDK 27.0.12077973 no Android SDK.')
    return achados[0]


def android():
    dados, sha = baixar('android')
    destino = RAIZ / 'android/app/src/main/jniLibs/arm64-v8a'
    destino.mkdir(parents=True, exist_ok=True)
    ferramenta, feitos = strip(), []
    with tarfile.open(fileobj=io.BytesIO(dados)) as t:
        for item in t.getmembers():
            nome = pathlib.PurePosixPath(item.name).name
            base = nome.removeprefix('lib').rsplit('.so', 1)[0]
            if not item.isfile() or not (nome == 'llama-server' or nome.endswith('.so') and (base in COMUNS or base.startswith('ggml-cpu-'))):
                continue
            # O Android só extrai, com permissão de executar, o que se chama lib*.so.
            saida = destino / ('libllama-server.so' if nome == 'llama-server' else nome)
            saida.write_bytes(t.extractfile(item).read())
            subprocess.run([str(ferramenta), '--strip-unneeded', str(saida)], check=True)
            feitos.append(saida)
    print(f'{len(feitos)} arquivos do motor da dublagem em {destino} ({sum(f.stat().st_size for f in feitos) // 2**20} MB, {sha[:12]}).')


if __name__ == '__main__':
    alvos = {'windows': windows, 'android': android}
    if len(sys.argv) != 2 or sys.argv[1] not in alvos:
        raise SystemExit(__doc__)
    alvos[sys.argv[1]]()
