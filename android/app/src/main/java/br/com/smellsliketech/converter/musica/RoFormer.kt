package br.com.smellsliketech.converter.musica

import kotlinx.coroutines.ensureActive
import java.nio.ByteOrder
import kotlin.coroutines.coroutineContext
import kotlin.math.min

internal object RoFormer {
    const val ROCK = "rock-precision-v1"
    const val ID = "mvsep-mega53-v1-onnx-int8-5s"
    const val ARQUIVO = "mega53-espectral-int8-5s-atencao64.onnx"
    const val BYTES = 96842472L
    const val SHA256 = "c7c3e822ac3ffe49c16f2824ad5af75211e2d780bdbf20c40b86d2792646381f"
    val disponivel get() = android.os.Process.is64Bit() && NucleoNativo.temStftComplexa
    val modo = ModoDeSeparacao("6", "Voz, bateria, baixo, guitarra, piano e resíduo", listOf(
        "vozes" to "Voz", "bateria" to "Bateria", "baixo" to "Baixo", "guitarra" to "Guitarra",
        "piano" to "Piano", "outros" to "Outros (resíduo)",
    ).map { (id, nome) -> FaixaDoModo(id, nome, listOf(id)) })

    fun modoRock(dividirVoz: Boolean, dividirGuitarra: Boolean = false) = ModoDeSeparacao(ROCK, "Rock Precision",
        ((if (dividirVoz) listOf("voz_principal" to "Voz principal", "backing_vocal" to "Backing vocal") else listOf("vozes" to "Voz")) +
            (if (dividirGuitarra) listOf("guitarra_base" to "Guitarra base", "guitarra_solo" to "Guitarra solo") else listOf("guitarra" to "Guitarra")) +
            listOf("baixo" to "Baixo", "bateria" to "Bateria", "piano" to "Piano", "outros" to "Outros (resíduo)"))
            .map { (id, nome) -> FaixaDoModo(id, nome, listOf(id)) })

    suspend fun separar(fonte: FonteWav, sessao: InferenciaOnnx, saidas: List<EscritorDeWav>,
                        manifesto: ManifestoRoFormer, definicao: ModoDeSeparacao, intensidade: Int, progresso: (Double) -> Unit) {
        require(fonte.quadros > 0) { "O áudio está vazio." }
        val tamanho = manifesto.amostras
        val passo = tamanho / 2
        val transicao = tamanho / 10
        val cabecas = definicao.faixas.dropLast(1).map { manifesto.ids.indexOf(it.id) }
        check(definicao.faixas.last().id == "outros" && saidas.size == definicao.faixas.size && cabecas.all { it >= 0 })
        val esquerda = NucleoNativo.plano(tamanho)
        val direita = NucleoNativo.plano(tamanho)
        val pcm = List(2) { FloatArray(tamanho) }
        val original = FloatArray(tamanho)
        val reconstruido = List(2) { FloatArray(tamanho) }
        val paraEscrever = List(2) { FloatArray(passo) }
        val somas = List(cabecas.size) { List(2) { FloatArray(tamanho) } }
        val pesos = FloatArray(tamanho)
        val pesoDoBloco = FloatArray(tamanho)
        val posicoes = LongArray(tamanho)
        val margem = min(passo.toLong(), fonte.quadros - 1)
        val fim = fonte.quadros + margem
        var inicio = -margem
        val buffersDeSoma = somas.flatten() + listOf(pesos)
        NucleoNativo.StftComplexa(manifesto.janela, manifesto.passo, tamanho).use { stft ->
            val espectro = NucleoNativo.plano(stft.tamanho)
            val quantidade = Math.multiplyExact(stft.tamanho, manifesto.ids.size)
            val mascaras = NucleoNativo.plano(quantidade)
            val folhas = cabecas.map { indice ->
                val inicioBytes = 4 * indice * stft.tamanho
                mascaras.duplicate().apply { position(inicioBytes); limit(inicioBytes + 4 * stft.tamanho) }
                    .slice().order(ByteOrder.nativeOrder())
            }
            while (inicio < fonte.quadros) {
                coroutineContext.ensureActive()
                val validos = min(tamanho.toLong(), fim - inicio).toInt()
                var menor = fonte.quadros - 1
                var maior = 0L
                for (i in 0 until validos) {
                    var pos = inicio + i
                    if (pos < 0) pos = -pos
                    if (pos >= fonte.quadros) pos = 2 * (fonte.quadros - 1) - pos
                    posicoes[i] = pos
                    menor = minOf(menor, pos)
                    maior = maxOf(maior, pos)
                    val entradaPeso = if (inicio > -margem) i.toFloat() / (transicao - 1) else 1f
                    val saidaPeso = if (inicio + validos < fim) (tamanho - 1 - i).toFloat() / (transicao - 1) else 1f
                    pesoDoBloco[i] = minOf(1f, entradaPeso, saidaPeso)
                    pesos[i] += pesoDoBloco[i]
                }
                for (c in 0..1) {
                    fonte.copiar(min(c, fonte.canais - 1), menor, (maior - menor + 1).toInt(), original)
                    for (i in 0 until validos) pcm[c][i] = original[(posicoes[i] - menor).toInt()]
                    if (validos > tamanho - validos) {
                        for (i in validos until tamanho) pcm[c][i] = pcm[c][2 * (validos - 1) - i]
                    } else pcm[c].fill(0f, validos)
                }
                esquerda.asFloatBuffer().put(pcm[0])
                direita.asFloatBuffer().put(pcm[1])
                stft.analisar(esquerda, direita, espectro)
                sessao.executarDireto(espectro, manifesto.formaEntrada, manifesto.nomeEntrada, mascaras, manifesto.formaSaida, manifesto.nomeSaida)
                coroutineContext.ensureActive()
                if (manifesto.rock) stft.reconciliarRock(espectro, mascaras, quantidade, intensidade)
                for ((f, mascara) in folhas.withIndex()) {
                    coroutineContext.ensureActive()
                    stft.sintetizar(espectro, mascara, esquerda, direita, zerarDc = manifesto.zerarDc)
                    esquerda.asFloatBuffer().get(reconstruido[0])
                    direita.asFloatBuffer().get(reconstruido[1])
                    for (c in 0..1) for (i in 0 until validos) somas[f][c][i] += reconstruido[c][i] * pesoDoBloco[i]
                }
                val primeiro = maxOf(0L, -inicio).toInt()
                val ultimo = (fonte.quadros - inicio).coerceIn(0L, passo.toLong()).toInt()
                if (ultimo > primeiro) {
                    for (c in 0..1) for (i in primeiro until ultimo) {
                        var residuo = pcm[c][i].toDouble()
                        for (f in 0 until cabecas.size) {
                            val valor = somas[f][c][i] / pesos[i]
                            check(valor.isFinite()) { "O RoFormer devolveu uma amostra inválida." }
                            somas[f][c][i] = valor
                            residuo -= valor
                        }
                        reconstruido[c][i] = residuo.toFloat()
                    }
                    for (f in saidas.indices) {
                        val canais = if (f < cabecas.size) somas[f] else reconstruido
                        for (c in 0..1) canais[c].copyInto(paraEscrever[c], 0, primeiro, ultimo)
                        saidas[f].escreverCanais(paraEscrever, ultimo - primeiro)
                    }
                }
                for (buffer in buffersDeSoma) {
                    buffer.copyInto(buffer, 0, passo)
                    buffer.fill(0f, passo)
                }
                inicio += passo
                progresso((inicio.toDouble() / fonte.quadros).coerceIn(0.0, 1.0))
            }
        }
    }
}
