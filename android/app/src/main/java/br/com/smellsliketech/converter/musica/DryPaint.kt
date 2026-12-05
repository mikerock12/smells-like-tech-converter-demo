package br.com.smellsliketech.converter.musica

import android.content.Context
import kotlinx.coroutines.ensureActive
import org.json.JSONObject
import java.io.File
import java.nio.ByteOrder
import kotlin.coroutines.coroutineContext
import kotlin.math.abs

internal data class ModeloDryPaint(
    val id: String, val arquivo: String, val bytes: Long, val hash: String,
    val quadros: Int, val cabecas: Int, val contexto: Int, val transicao: Int,
)

internal object DryPaint {
    fun carregar(contexto: Context): Map<String, ModeloDryPaint> {
        val json = contexto.assets.open("roformer-especialistas-local.json").bufferedReader().use { JSONObject(it.readText()) }
        return listOf("dueto", "guitarra").associateWith { chave ->
            val m = json.getJSONObject(chave)
            ModeloDryPaint(m.getString("id"), m.getString("file"), m.getLong("bytes"), m.getString("sha256"),
                m.getInt("frames"), m.getInt("heads"), m.getInt("context"), m.getInt("transition"))
        }
    }

    suspend fun separar(arquivo: File, modelo: ModeloDryPaint, pai: File, outraVoz: File?,
                        primeira: File, segunda: File, progresso: (Double) -> Unit) {
        FonteWav(pai).use { fonte ->
            outraVoz?.let { FonteWav(it) }.use { apoio ->
                val n = fonte.quadros
                require(n > 0 && (apoio == null || apoio.quadros == n))
                val hop = 441
                val bloco = hop * (modelo.quadros - 1)
                val contexto = hop * modelo.contexto
                val transicao = hop * modelo.transicao
                val util = bloco - 2 * contexto
                val passo = util - transicao
                val periodo = maxOf(1L, 2 * (n - 1))
                val posicoes = LongArray(bloco)
                val fonteLinear = FloatArray(bloco)
                val auxLinear = FloatArray(bloco)
                val pcm = List(2) { FloatArray(bloco) }
                val guia = List(2) { FloatArray(bloco) }
                val a = List(2) { FloatArray(bloco) }
                val b = List(2) { FloatArray(bloco) }
                val copia = List(2) { FloatArray(transicao) }
                val entrada = List(2) { NucleoNativo.plano(bloco) }
                val mascara = NucleoNativo.plano(modelo.quadros * 4100 * modelo.cabecas)
                val umaCabeca = modelo.quadros * 4100 * Float.SIZE_BYTES
                val mascaras = List(modelo.cabecas) { i ->
                    mascara.duplicate().apply { position(i * umaCabeca); limit((i + 1) * umaCabeca) }.slice().order(ByteOrder.nativeOrder())
                }
                val formaEntrada = longArrayOf(1, modelo.quadros.toLong(), 4100)
                val formaSaida = longArrayOf(modelo.cabecas.toLong(), modelo.quadros.toLong(), 4100)
                NucleoNativo.StftComplexa(2048, hop, bloco).use { stft ->
                    val espectro = NucleoNativo.plano(stft.tamanho)
                    InferenciaOnnx(arquivo.absolutePath, 2, true, false).use { sessao ->
                        EscritorDeWav(primeira, 2, 44100).use { lead ->
                            EscritorDeWav(segunda, 2, 44100).use { back ->
                                var inicio = 0L
                                while (inicio < n) {
                                    coroutineContext.ensureActive()
                                    for (i in 0 until bloco) {
                                        val p = abs(inicio - contexto + i) % periodo
                                        posicoes[i] = if (p < n) p else periodo - p
                                    }
                                    val menor = posicoes.min()
                                    val tamanho = (posicoes.max() - menor + 1).toInt()
                                    for (c in 0..1) {
                                        fonte.copiar(c, menor, tamanho, fonteLinear)
                                        apoio?.copiar(c, menor, tamanho, auxLinear)
                                        for (i in 0 until bloco) {
                                            val j = (posicoes[i] - menor).toInt()
                                            guia[c][i] = fonteLinear[j]
                                            pcm[c][i] = fonteLinear[j] + if (apoio == null) 0f else auxLinear[j]
                                        }
                                        entrada[c].asFloatBuffer().put(pcm[c])
                                    }
                                    stft.analisar(entrada[0], entrada[1], espectro)
                                    sessao.executarDireto(espectro, formaEntrada, "espectro", mascara, formaSaida, "mascaras")
                                    for ((i, m) in mascaras.withIndex()) {
                                        val valores = m.asFloatBuffer()
                                        while (valores.hasRemaining()) check(valores.get().isFinite()) { "O Dry Paint devolveu uma máscara inválida." }
                                        stft.sintetizar(espectro, m, entrada[0], entrada[1], true)
                                        for (c in 0..1) entrada[c].asFloatBuffer().get(if (i == 0) a[c] else b[c])
                                    }
                                    var afinidade = 0.0
                                    if (apoio != null) for (c in 0..1) for (i in 0 until bloco)
                                        afinidade += (a[c][i] - b[c][i]) * guia[c][i]
                                    val principal = if (afinidade >= 0) a else b
                                    val complemento = if (afinidade >= 0) b else a
                                    val ultimo = inicio + util >= n
                                    val prontos = if (ultimo) (n - inicio).toInt() else passo
                                    for (c in 0..1) {
                                        if (apoio != null) for (i in 0 until bloco)
                                            principal[c][i] += (pcm[c][i] - principal[c][i] - complemento[c][i]) * 0.5f
                                        for (i in 0 until prontos) {
                                            var valor = principal[c][contexto + i]
                                            if (inicio > 0 && i < transicao) {
                                                val peso = i.toFloat() / (transicao - 1)
                                                valor = valor * peso + copia[c][i] * (1 - peso)
                                            }
                                            principal[c][i] = valor
                                            complemento[c][i] = pcm[c][contexto + i] - valor
                                        }
                                        if (!ultimo) principal[c].copyInto(copia[c], 0, contexto + passo, contexto + passo + transicao)
                                    }
                                    lead.escreverCanais(principal, prontos)
                                    back.escreverCanais(complemento, prontos)
                                    progresso((inicio + prontos).toDouble() / n)
                                    if (ultimo) break
                                    inicio += passo
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
