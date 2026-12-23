#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# Prepara o motor remoto do Smells Like Tech Converter na VPS ou no Colab do cliente.
# Tudo fica nesta pasta (~/.slt-converter): sem root, sem serviço e sem porta aberta.
# Cada linha "SLT <fração> <etapa>" é o andamento; "SLT-ERRO <código>" diz o que faltou.
set -e
umask 077
cd "$(dirname "$0")"
versao="$1"

erro() { echo "SLT-ERRO $1"; exit 3; }
passo() { echo "SLT $1 $2"; }

passo 0.02 maquina
[ "$(uname -s)" = Linux ] || erro sistema
getconf GNU_LIBC_VERSION >/dev/null 2>&1 || erro glibc

# A versão do ONNX Runtime depende do driver NVIDIA: CUDA 13 pede 580 ou mais novo, CUDA 12 pede 525.
motor="onnxruntime==1.30.0"
minimo=2500
if command -v nvidia-smi >/dev/null 2>&1; then
  driver=$(nvidia-smi --query-gpu=driver_version --format=csv,noheader 2>/dev/null | head -n 1 | cut -d. -f1)
  case "$driver" in ''|*[!0-9]*) driver=0 ;; esac
  if [ "$driver" -ge 580 ]; then motor="onnxruntime-gpu[cuda,cudnn]==1.30.0"; minimo=9000
  elif [ "$driver" -ge 525 ] && [ "$(uname -m)" = x86_64 ]; then motor="onnxruntime-gpu[cuda,cudnn]==1.26.0"; minimo=9000
  fi
fi
requisitos="python3.12 $motor numpy==2.5.3 soundfile==0.14.0"

if [ "$(cat requisitos.ok 2>/dev/null)" != "$requisitos" ] || [ ! -x venv/bin/python ]; then
  livre=$(df -Pm . | awk 'NR==2 {print $4}')
  [ "$livre" -ge "$minimo" ] || erro disco
  rm -rf venv requisitos.ok
  export UV_CACHE_DIR="$PWD/cache" UV_PYTHON_INSTALL_DIR="$PWD/python" UV_PYTHON_PREFERENCE=only-managed
  export UV_NO_PROGRESS=1 UV_NO_CONFIG=1 UV_LINK_MODE=copy UV_EXCLUDE_NEWER=2026-12-15T00:00:00Z
  chmod 700 uv
  passo 0.10 python
  ./uv venv --quiet --python 3.12 venv >&2 || erro python
  passo 0.25 bibliotecas
  ./uv pip install --quiet --only-binary :all: --python venv/bin/python "$motor" numpy==2.5.3 soundfile==0.14.0 >&2 || erro bibliotecas
  rm -rf cache
  echo "$requisitos" > requisitos.ok
fi

passo 0.92 prova
./venv/bin/python -c "import numpy, soundfile, onnxruntime" >&2 || erro bibliotecas
# O uv fica: a transcrição instala as bibliotecas dela só quando for usada (slt_motor.py).
echo "$versao" > versao
passo 1 pronto
