"""
Converte o modelo oficial Spleeter 4stems (Deezer, MIT) para um único ONNX usado pela
separação de faixas da criação musical, nos quatro clientes.

Não depende do TensorFlow: lê o checkpoint (TensorBundle) direto e monta o grafo com o
pacote `onnx`. A arquitetura é a de spleeter/model/functions/unet.py com a configuração
configs/4stems/base_config.json (ELU no codificador e no decodificador, máscara sigmoide).

Uso (só o dono roda; o resultado vai ao R2, não ao Git):
  pip install onnx numpy onnxruntime
  curl -L -o 4stems.tar.gz https://github.com/deezer/spleeter/releases/download/v1.4.0/4stems.tar.gz
  tar -xzf 4stems.tar.gz -C 4stems
  python scripts/musica-modelo-separacao.py 4stems saida/spleeter-4stems.onnx

Entrada do ONNX:  "magnitude" float32 [n, 2, 512, 1024]  (canais, quadros, faixas de frequência)
Saída do ONNX:    "estimativas" float32 [n, 4, 2, 512, 1024] (vozes, bateria, baixo, outros)
As estimativas já vêm multiplicadas pela entrada, como no Spleeter; a máscara de Wiener
(expoente 2) e a reconstrução ficam nos clientes (musica-separacao.mjs e espelhos).
Pesos em float16 com Cast para float32: o download cai pela metade e a conta segue em fp32.
"""

import re
import struct
import sys
from pathlib import Path

import numpy as np
import onnx
from onnx import TensorProto, helper, numpy_helper

INSTRUMENTOS = ["vocals", "drums", "bass", "other"]
EPS_BN = 1e-3  # padrão do Keras BatchNormalization


# --------------------------------------------------------------------------- checkpoint
def varint(dados, pos):
    resultado = 0
    deslocamento = 0
    while True:
        byte = dados[pos]
        pos += 1
        resultado |= (byte & 0x7F) << deslocamento
        if byte < 0x80:
            return resultado, pos
        deslocamento += 7


def bloco(dados, deslocamento, tamanho):
    """Entradas (chave, valor) de um bloco SSTable sem compressão."""
    corpo = dados[deslocamento : deslocamento + tamanho]
    if dados[deslocamento + tamanho] != 0:
        raise ValueError("bloco comprimido não suportado")
    reinicios = struct.unpack_from("<I", corpo, len(corpo) - 4)[0]
    fim = len(corpo) - 4 - 4 * reinicios
    pos = 0
    chave = b""
    entradas = []
    while pos < fim:
        compartilhado, pos = varint(corpo, pos)
        proprio, pos = varint(corpo, pos)
        tamanho_valor, pos = varint(corpo, pos)
        chave = chave[:compartilhado] + corpo[pos : pos + proprio]
        pos += proprio
        entradas.append((chave, corpo[pos : pos + tamanho_valor]))
        pos += tamanho_valor
    return entradas


def campos_proto(dados):
    pos = 0
    campos = []
    while pos < len(dados):
        chave, pos = varint(dados, pos)
        numero, tipo = chave >> 3, chave & 7
        if tipo == 0:
            valor, pos = varint(dados, pos)
        elif tipo == 2:
            tamanho, pos = varint(dados, pos)
            valor = dados[pos : pos + tamanho]
            pos += tamanho
        elif tipo == 5:
            valor = struct.unpack_from("<I", dados, pos)[0]
            pos += 4
        elif tipo == 1:
            valor = struct.unpack_from("<Q", dados, pos)[0]
            pos += 8
        else:
            raise ValueError(f"tipo protobuf {tipo}")
        campos.append((numero, valor))
    return campos


def ler_checkpoint(pasta):
    indice = (pasta / "model.index").read_bytes()
    dados = (pasta / "model.data-00000-of-00001").read_bytes()
    rodape = indice[-48:]
    if struct.unpack_from("<Q", rodape, 40)[0] != 0xDB4775248B80FB57:
        raise ValueError("model.index não é um SSTable")
    pos = 0
    _, pos = varint(rodape, pos)
    _, pos = varint(rodape, pos)
    indice_desl, pos = varint(rodape, pos)
    indice_tam, pos = varint(rodape, pos)
    tensores = {}
    for _, handle in bloco(indice, indice_desl, indice_tam):
        desl, p = varint(handle, 0)
        tam, _ = varint(handle, p)
        for chave, valor in bloco(indice, desl, tam):
            if chave == b"":
                continue  # cabeçalho do bundle
            campos = dict()
            forma = []
            for numero, v in campos_proto(valor):
                if numero == 2:
                    for n2, dim in campos_proto(v):
                        if n2 == 2:
                            forma.append(dict(campos_proto(dim)).get(1, 0))
                else:
                    campos[numero] = v
            tipo = campos.get(1, 1)
            inicio = campos.get(4, 0)
            tamanho = campos.get(5, 0)
            if tipo != 1:  # DT_FLOAT; os demais (passo global, Adam) não interessam
                continue
            tensores[chave.decode()] = np.frombuffer(dados, dtype="<f4", count=tamanho // 4, offset=inicio).reshape(forma)
    return tensores


# --------------------------------------------------------------------------- grafo
class Grafo:
    def __init__(self):
        self.nos = []
        self.iniciais = []
        self.contador = 0

    def nome(self, prefixo):
        self.contador += 1
        return f"{prefixo}_{self.contador}"

    def peso(self, valor):
        """Inicializador em fp16 + Cast para fp32."""
        nome16 = self.nome("w16")
        self.iniciais.append(numpy_helper.from_array(valor.astype(np.float16), nome16))
        nome = self.nome("w")
        self.nos.append(helper.make_node("Cast", [nome16], [nome], to=TensorProto.FLOAT))
        return nome

    def no(self, op, entradas, **atributos):
        saida = self.nome(op.lower())
        self.nos.append(helper.make_node(op, entradas, [saida], **atributos))
        return saida


def conv(g, x, kernel, vies, stride, pads, dilacao=1):
    w = g.peso(np.transpose(kernel, (3, 2, 0, 1)))  # TF [kh, kw, in, out] -> ONNX [out, in, kh, kw]
    b = g.peso(vies)
    return g.no("Conv", [x, w, b], strides=[stride, stride], pads=pads, dilations=[dilacao, dilacao])


def deconv(g, x, kernel, vies):
    w = g.peso(np.transpose(kernel, (3, 2, 0, 1)))  # TF [kh, kw, out, in] -> ONNX [in, out, kh, kw]
    b = g.peso(vies)
    # "same" com passo 2 e núcleo 5: saída completa 2n+3, o TF corta 1 no início e 2 no fim.
    return g.no("ConvTranspose", [x, w, b], strides=[2, 2], pads=[1, 1, 2, 2])


def bn(g, x, pesos):
    gama, beta, media, variancia = pesos
    escala = (gama / np.sqrt(variancia + EPS_BN)).astype(np.float32)
    deslocamento = (beta - media * escala).astype(np.float32)
    e = g.peso(escala.reshape(1, -1, 1, 1))
    d = g.peso(deslocamento.reshape(1, -1, 1, 1))
    return g.no("Add", [g.no("Mul", [x, e]), d])


def unet(g, entrada, convs, deconvs, bns):
    """spleeter apply_unet com ELU, na ordem de criação das camadas do Keras."""
    elu = lambda x: g.no("Elu", [x], alpha=1.0)
    pads = [1, 1, 2, 2]
    c = []
    x = entrada
    for i in range(6):
        ci = conv(g, x, *convs[i], 2, pads)
        c.append(ci)
        x = elu(bn(g, ci, bns[i]))
    # O decodificador parte do conv6 antes da normalização, como no original.
    u = c[5]
    for i in range(5):
        u = bn(g, elu(deconv(g, u, *deconvs[i])), bns[6 + i])
        # Dropout só no treino; na inferência é identidade.
        u = g.no("Concat", [c[4 - i], u], axis=1)
    u = bn(g, elu(deconv(g, u, *deconvs[5])), bns[11])
    mascara = g.no("Sigmoid", [conv(g, u, *convs[6], 1, [3, 3, 3, 3], dilacao=2)])
    return g.no("Mul", [mascara, entrada])


def numero_da_camada(nome):
    base = nome.split("/")[0]
    return int(base.rsplit("_", 1)[1]) if "_" in base and base.rsplit("_", 1)[1].isdigit() else 0


def agrupar(tensores, prefixo, sufixos):
    padrao = re.compile(rf"^{prefixo}(_\d+)?$")
    nomes = sorted({k.split("/")[0] for k in tensores if padrao.match(k.split("/")[0])}, key=numero_da_camada)
    nomes = [n for n in nomes if all(f"{n}/{s}" in tensores for s in sufixos)]
    return [tuple(tensores[f"{n}/{s}"] for s in sufixos) for n in nomes]


def montar(tensores):
    convs = agrupar(tensores, "conv2d", ["kernel", "bias"])
    deconvs = agrupar(tensores, "conv2d_transpose", ["kernel", "bias"])
    bns = agrupar(tensores, "batch_normalization", ["gamma", "beta", "moving_mean", "moving_variance"])
    n = len(INSTRUMENTOS)
    if (len(convs), len(deconvs), len(bns)) != (7 * n, 6 * n, 12 * n):
        raise ValueError(f"camadas inesperadas: {len(convs)} conv, {len(deconvs)} deconv, {len(bns)} bn")
    g = Grafo()
    estimativas = []
    for i in range(n):
        saida = unet(g, "magnitude", convs[7 * i : 7 * i + 7], deconvs[6 * i : 6 * i + 6], bns[12 * i : 12 * i + 12])
        estimativas.append(g.no("Unsqueeze", [saida, g.no("Constant", [], value=numpy_helper.from_array(np.array([1], dtype=np.int64)))]))
    g.nos.append(helper.make_node("Concat", estimativas, ["estimativas"], axis=1))
    grafo = helper.make_graph(
        g.nos,
        "spleeter-4stems",
        [helper.make_tensor_value_info("magnitude", TensorProto.FLOAT, ["n", 2, 512, 1024])],
        [helper.make_tensor_value_info("estimativas", TensorProto.FLOAT, ["n", 4, 2, 512, 1024])],
        g.iniciais,
    )
    modelo = helper.make_model(grafo, opset_imports=[helper.make_opsetid("", 17)], producer_name="smells-like-tech")
    modelo.ir_version = 8
    modelo.doc_string = "Spleeter 4stems (Deezer, MIT) convertido por scripts/musica-modelo-separacao.py"
    for chave, valor in {"instrumentos": ",".join(INSTRUMENTOS), "licenca": "MIT (deezer/spleeter)", "taxa": "44100"}.items():
        entrada = modelo.metadata_props.add()
        entrada.key, entrada.value = chave, valor
    onnx.checker.check_model(modelo)
    return modelo


def conferir_ordem(tensores):
    """A ordem das camadas no checkpoint segue a criação: vozes, bateria, baixo, outros."""
    for i, nome in enumerate(["conv2d", "conv2d_7", "conv2d_14", "conv2d_21"]):
        forma = tensores[f"{nome}/kernel"].shape
        if forma != (5, 5, 2, 16):
            raise ValueError(f"{nome} deveria ser a primeira camada do instrumento {i}: {forma}")


if __name__ == "__main__":
    pasta, destino = Path(sys.argv[1]), Path(sys.argv[2])
    tensores = ler_checkpoint(pasta)
    conferir_ordem(tensores)
    modelo = montar(tensores)
    destino.parent.mkdir(parents=True, exist_ok=True)
    onnx.save(modelo, destino)
    print(f"{destino}: {destino.stat().st_size} bytes, {len(tensores)} tensores lidos")
