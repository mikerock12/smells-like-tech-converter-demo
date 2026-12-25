package br.com.smellsliketech.converter.dublagem

import br.com.smellsliketech.converter.player.PlayerNative
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.json.JSONArray
import org.json.JSONObject

data class FalaDublada(val inicio: Double, val fim: Double, val texto: String) {
    val segundos get() = fim - inicio
    fun paraJson(): JSONObject = JSONObject().put("inicio", inicio).put("fim", fim).put("texto", texto)
    companion object { fun ler(o: JSONObject) = FalaDublada(o.getDouble("inicio"), o.getDouble("fim"), o.optString("texto")) }
}
data class Personagem(val voz: Int?, val referencia: List<Int>)
data class Elenco(val falas: List<Int>, val pessoas: List<Personagem>)
class Encaixe(val refazer: Boolean, val pcm: FloatArray)

/**
 * As regras da dublagem no núcleo Rust (`native/slt-player/src/dubbing.rs`), as mesmas do Windows e
 * do site: quais falas dublar, quem fala, como a voz nova cabe no tempo e a mistura final.
 */
internal object RegrasDaDublagem {
    private const val FALAS = 30
    private const val TOM = 32
    private const val PESSOAS = 33
    private const val PEDIDO = 34
    private const val RESPOSTA = 35
    private const val ENCAIXE = 36
    private const val MISTURA = 37
    private const val VOLUME = 38
    private const val ALINHAR = 39
    private const val CONFERIR = 40

    private fun chamar(op: Int, dados: ByteArray, argumento: ByteArray = ByteArray(0)): ByteBuffer {
        val saida = PlayerNative.textTool(op, dados, argumento)
        check(saida != null && saida.isNotEmpty() && saida[0].toInt() == 0) { "O núcleo da dublagem recusou estes dados." }
        return ByteBuffer.wrap(saida, 1, saida.size - 1).order(ByteOrder.LITTLE_ENDIAN)
    }
    private fun texto(b: ByteBuffer, n: Int = b.remaining()) = ByteArray(n).also { b.get(it) }.toString(Charsets.UTF_8)
    private fun bytes(o: Any) = o.toString().toByteArray(Charsets.UTF_8)
    private fun bytes(pcm: FloatArray): ByteArray = ByteArray(pcm.size * 4).also { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().put(pcm) }
    private fun numeros(b: ByteBuffer) = FloatArray(b.remaining() / 4).also { b.asFloatBuffer().get(it) }
    private fun lista(falas: List<FalaDublada>) = JSONArray().apply { falas.forEach { put(it.paraJson()) } }
    private fun falasDe(b: ByteBuffer) = JSONArray(texto(b)).let { a -> List(a.length()) { FalaDublada.ler(a.getJSONObject(it)) } }

    fun falas(lista: List<FalaDublada>) = falasDe(chamar(FALAS, bytes(lista(lista))))
    /** Volume a cada 20 ms de um trecho mono a 16 kHz. */
    fun volume(pcm: FloatArray) = numeros(chamar(VOLUME, bytes(pcm)))
    /** Sem falas, devolve os trechos com voz; com falas, leva cada uma ao instante certo ou, com `dividir`, uma por frase. */
    fun alinhar(volume: FloatArray, falas: List<FalaDublada>, manter: Boolean = false, dividir: Boolean = false) =
        falasDe(chamar(ALINHAR, bytes(volume), bytes(JSONObject().put("falas", lista(falas)).put("manter", manter).put("dividir", dividir))))

    /** Altura e volume de uma fala (mono, 16 kHz). */
    fun tom(pcm: FloatArray): Pair<Double, Double> = JSONObject(texto(chamar(TOM, bytes(pcm)))).let { it.getDouble("f0") to it.getDouble("rms") }

    fun pessoas(vetores: List<FloatArray>, falas: List<FalaDublada>, tons: List<Double>, quantas: Int, vozes: VozesProntas?): String {
        val dimensao = vetores.first().size
        val tudo = FloatArray(vetores.size * dimensao)
        vetores.forEachIndexed { i, v -> v.copyInto(tudo, i * dimensao) }
        return texto(chamar(PESSOAS, bytes(tudo), bytes(JSONObject().put("dimensao", dimensao).put("pessoas", quantas)
            .put("falas", JSONArray().apply { falas.forEachIndexed { i, f -> put(JSONObject().put("segundos", f.segundos).put("f0", tons[i])) } })
            .put("femininas", JSONArray(vozes?.femininas.orEmpty())).put("masculinas", JSONArray(vozes?.masculinas.orEmpty())))))
    }

    fun elenco(json: String): Elenco = JSONObject(json).let { o ->
        fun inteiros(a: JSONArray) = List(a.length()) { a.getInt(it) }
        val pessoas = o.getJSONArray("pessoas")
        Elenco(inteiros(o.getJSONArray("falas")), List(pessoas.length()) {
            val p = pessoas.getJSONObject(it)
            Personagem(if (p.isNull("voz")) null else p.getInt("voz"), inteiros(p.getJSONArray("referencia")))
        })
    }

    fun pedido(idioma: String, texto: String, segundos: Double, longa: String): String =
        JSONObject(texto(chamar(PEDIDO, bytes(JSONObject().put("idioma", idioma).put("texto", texto).put("segundos", segundos).put("longa", longa))))).getString("pedido")

    /** O texto limpo, a duração prevista e se ele passa do tempo da fala original. */
    fun resposta(idioma: String, resposta: String, original: String, segundos: Double): Triple<String, Double, Boolean> =
        JSONObject(texto(chamar(RESPOSTA, bytes(JSONObject().put("idioma", idioma).put("resposta", resposta).put("original", original).put("segundos", segundos)))))
            .let { Triple(it.getString("texto"), it.getDouble("previsto"), it.getBoolean("longa")) }

    /** Quanto da fala se entende na tomada e se já está clara, pelo que o reconhecedor ouviu. */
    fun conferir(texto: String, ouvido: String): Pair<Double, Boolean> =
        JSONObject(texto(chamar(CONFERIR, bytes(JSONObject().put("texto", texto).put("ouvido", ouvido))))).let { it.getDouble("nota") to it.getBoolean("clara") }

    /** Apara, ajusta a duração e o volume e leva a tomada à taxa final. */
    fun encaixar(pcm: FloatArray, taxa: Int, saida: Int, idioma: String, texto: String, alvo: Double, maximo: Double, rms: Double): Encaixe {
        // Uma voz imitada pode não parar de falar. O excesso nunca caberia na fala, e o núcleo recusa áudio longo demais.
        val util = if (pcm.size > 30 * taxa) pcm.copyOf(30 * taxa) else pcm
        val b = chamar(ENCAIXE, bytes(util), bytes(JSONObject().put("taxa", taxa).put("saida", saida).put("idioma", idioma).put("texto", texto)
            .put("alvo", alvo).put("maximo", maximo).put("rms", rms)))
        val o = JSONObject(texto(b, b.getInt()))
        return Encaixe(o.getBoolean("refazer"), numeros(b))
    }

    /** Fundo e voz originais (estéreo intercalado) seguidos das vozes novas (mono); devolve estéreo intercalado. */
    fun misturar(dados: FloatArray, taxa: Int, inicio: Long, falas: List<Pair<Double, Double>>, fundo: Double) =
        numeros(chamar(MISTURA, bytes(dados), bytes(JSONObject().put("taxa", taxa).put("inicio", inicio).put("fundo", fundo)
            .put("falas", JSONArray().apply { falas.forEach { put(JSONArray().put(it.first).put(it.second)) } }))))
}
