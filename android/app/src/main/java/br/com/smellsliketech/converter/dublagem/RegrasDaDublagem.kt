package br.com.smellsliketech.converter.dublagem

import br.com.smellsliketech.converter.player.PlayerNative
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.json.JSONArray
import org.json.JSONObject

/** [partes] são os trechos entre as pausas da voz original; [frase], o início e o fim da frase a que uma parte pertence; [amostras], trechos da pessoa para imitar a voz, um por tentativa; [citacao], um trecho longo dela com as palavras que diz. */
data class FalaDublada(val inicio: Double, val fim: Double, val texto: String, val partes: List<FalaDublada> = emptyList(), val frase: Pair<Double, Double>? = null,
    val amostras: List<Pair<Double, Double>> = emptyList(), val citacao: FalaDublada? = null) {
    val segundos get() = fim - inicio
    /** Segundos com voz, sem as pausas. */
    val comVoz get() = if (partes.isEmpty()) segundos else partes.sumOf { it.segundos }
    val inicioDaFrase get() = frase?.first ?: inicio
    val fimDaFrase get() = frase?.second ?: fim
    fun paraJson(): JSONObject = JSONObject().put("inicio", inicio).put("fim", fim).put("texto", texto).apply {
        if (partes.isNotEmpty()) put("partes", lista(partes))
        frase?.let { put("frase", par(it)) }
        if (amostras.isNotEmpty()) put("amostras", JSONArray().apply { amostras.forEach { put(par(it)) } })
        citacao?.let { put("citacao", it.paraJson()) }
    }
    companion object {
        private fun par(p: Pair<Double, Double>) = JSONArray().put(p.first).put(p.second)
        private fun par(a: JSONArray) = a.getDouble(0) to a.getDouble(1)
        fun lista(falas: List<FalaDublada>) = JSONArray().apply { falas.forEach { put(it.paraJson()) } }
        fun ler(a: JSONArray): List<FalaDublada> = List(a.length()) { ler(a.getJSONObject(it)) }
        fun ler(o: JSONObject): FalaDublada = FalaDublada(o.getDouble("inicio"), o.getDouble("fim"), o.optString("texto"),
            o.optJSONArray("partes")?.let(::ler).orEmpty(), o.optJSONArray("frase")?.let(::par),
            o.optJSONArray("amostras")?.let { a -> List(a.length()) { par(a.getJSONArray(it)) } }.orEmpty(), o.optJSONObject("citacao")?.let(::ler))
    }
}
/** As frases traduzidas abertas em partes: uma tomada para cada trecho da voz original. */
class PartesDaDublagem(val falas: List<FalaDublada>, val textos: List<String>, val volumes: DoubleArray, val elenco: String, val legendas: List<FalaDublada>)
data class Personagem(val voz: Int?, val referencia: List<Int>, val f0: Double = 0.0)
data class Elenco(val falas: List<Int>, val pessoas: List<Personagem>)
/** [escolha]: fica a tomada de maior valor; entre as claras, a mais parecida com a pessoa. */
data class Conferencia(val nota: Double, val clara: Boolean, val escolha: Double)
/** [razao]: duração natural da tomada sobre a da voz original; [ritmo]: o que pedir a uma voz que aceita ritmo, 1 quando já está perto. */
class Encaixe(val refazer: Boolean, val razao: Double, val ritmo: Double, val pcm: FloatArray)

/**
 * As regras da dublagem no núcleo Rust (`native/slt-player/src/dubbing.rs`), as mesmas do Windows e
 * do site: quais falas dublar, quem fala, como a voz nova cabe no tempo e a mistura final.
 */
internal object RegrasDaDublagem {
    private const val TOM = 32
    private const val PESSOAS = 33
    private const val PEDIDO = 34
    private const val RESPOSTA = 35
    private const val ENCAIXE = 36
    private const val MISTURA = 37
    private const val VOLUME = 38
    private const val ALINHAR = 39
    private const val CONFERIR = 40
    private const val FRASES = 41
    private const val PARTES = 42
    private const val VOZ = 43

    private fun chamar(op: Int, dados: ByteArray, argumento: ByteArray = ByteArray(0)): ByteBuffer {
        val saida = PlayerNative.textTool(op, dados, argumento)
        check(saida != null && saida.isNotEmpty() && saida[0].toInt() == 0) { "O núcleo da dublagem recusou estes dados." }
        return ByteBuffer.wrap(saida, 1, saida.size - 1).order(ByteOrder.LITTLE_ENDIAN)
    }
    private fun texto(b: ByteBuffer, n: Int = b.remaining()) = ByteArray(n).also { b.get(it) }.toString(Charsets.UTF_8)
    private fun bytes(o: Any) = o.toString().toByteArray(Charsets.UTF_8)
    private fun bytes(pcm: FloatArray): ByteArray = ByteArray(pcm.size * 4).also { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().put(pcm) }
    private fun numeros(b: ByteBuffer) = FloatArray(b.remaining() / 4).also { b.asFloatBuffer().get(it) }
    private fun falasDe(b: ByteBuffer) = FalaDublada.ler(JSONArray(texto(b)))

    /** Volume a cada 20 ms de um trecho mono a 16 kHz. */
    fun volume(pcm: FloatArray) = numeros(chamar(VOLUME, bytes(pcm)))
    /** Os trechos com voz, sem texto, prontos para o reconhecedor. */
    fun trechos(volume: FloatArray) = falasDe(chamar(ALINHAR, bytes(volume)))
    /**
     * Leva o texto reconhecido ao instante em que a voz separada realmente soa: uma fala por frase, com as partes entre as
     * pausas. [folga] é o quanto, em segundos, os tempos recebidos podem estar errados.
     */
    fun frases(volume: FloatArray, falas: List<FalaDublada>, folga: Double, manter: Boolean) =
        falasDe(chamar(FRASES, bytes(volume), bytes(JSONObject().put("falas", FalaDublada.lista(falas)).put("folga", folga).put("manter", manter))))

    /** Abre as frases traduzidas nas partes que as vozes vão dizer. */
    fun partes(falas: List<FalaDublada>, textos: Array<String?>, volumes: DoubleArray, elenco: String): PartesDaDublagem {
        val o = JSONObject(texto(chamar(PARTES, bytes(JSONObject().put("falas", FalaDublada.lista(falas)).put("textos", JSONArray().apply { textos.forEach { put(it ?: "") } })
            .put("volumes", JSONArray(volumes.toList())).put("elenco", JSONObject(elenco))))))
        val (novos, niveis) = o.getJSONArray("textos") to o.getJSONArray("volumes")
        return PartesDaDublagem(FalaDublada.ler(o.getJSONArray("falas")), List(novos.length(), novos::getString), DoubleArray(niveis.length(), niveis::getDouble),
            o.getJSONObject("elenco").toString(), FalaDublada.ler(o.getJSONArray("legendas")))
    }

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
            Personagem(if (p.isNull("voz")) null else p.getInt("voz"), inteiros(p.getJSONArray("referencia")), p.optDouble("f0", 0.0))
        })
    }

    fun pedido(idioma: String, fala: FalaDublada, longa: String): String =
        JSONObject(texto(chamar(PEDIDO, bytes(JSONObject().put("idioma", idioma).put("texto", fala.texto).put("segundos", fala.comVoz).put("longa", longa)
            .put("partes", FalaDublada.lista(fala.partes)))))).getString("pedido")

    /** O texto limpo (as palavras de cada parte separadas por " | "), a duração prevista e se ele passa do tempo da fala original. */
    fun resposta(idioma: String, resposta: String, fala: FalaDublada): Triple<String, Double, Boolean> =
        JSONObject(texto(chamar(RESPOSTA, bytes(JSONObject().put("idioma", idioma).put("resposta", resposta).put("original", fala.texto).put("segundos", fala.comVoz)
            .put("partes", FalaDublada.lista(fala.partes))))))
            .let { Triple(it.getString("texto"), it.getDouble("previsto"), it.getBoolean("longa")) }

    /**
     * Quanto da fala se entende na tomada e se já está clara, pelo que o reconhecedor ouviu. [semelhanca] é o quanto a voz
     * parece a da pessoa e [tentativa], quantas tomadas a fala já teve antes desta.
     */
    fun conferir(texto: String, ouvido: String, razao: Double, idioma: String = "", semelhanca: Double? = null, tentativa: Int = 0): Conferencia =
        JSONObject(texto(chamar(CONFERIR, bytes(JSONObject().put("texto", texto).put("ouvido", ouvido).put("idioma", idioma).put("razao", razao)
            .putOpt("semelhanca", semelhanca).put("tentativa", tentativa))))).let { Conferencia(it.getDouble("nota"), it.getBoolean("clara"), it.getDouble("escolha")) }

    /** Leva um som mono aos 16 kHz que o modelo de quem fala escuta. */
    fun voz(pcm: FloatArray, taxa: Int): FloatArray = numeros(chamar(VOZ, bytes(pcm), bytes(JSONObject().put("taxa", taxa))))

    /** Cosseno entre duas vozes: 1 é a mesma, perto de 0 são pessoas diferentes. */
    fun semelhanca(a: FloatArray, b: FloatArray): Double {
        var (junto, x, y) = Triple(0.0, 0.0, 0.0)
        for (i in 0 until minOf(a.size, b.size)) { junto += a[i] * b[i]; x += a[i] * a[i]; y += b[i] * b[i] }
        return if (x > 0 && y > 0) junto / kotlin.math.sqrt(x * y) else 0.0
    }

    /** Apara, ajusta a duração e o volume e leva a tomada à taxa final. */
    fun encaixar(pcm: FloatArray, taxa: Int, saida: Int, idioma: String, texto: String, alvo: Double, maximo: Double, rms: Double, f0: Double = 0.0): Encaixe {
        // Uma voz imitada pode não parar de falar. O excesso nunca caberia na fala, e o núcleo recusa áudio longo demais.
        val util = if (pcm.size > 30 * taxa) pcm.copyOf(30 * taxa) else pcm
        val b = chamar(ENCAIXE, bytes(util), bytes(JSONObject().put("taxa", taxa).put("saida", saida).put("idioma", idioma).put("texto", texto)
            .put("alvo", alvo).put("maximo", maximo).put("rms", rms).put("f0", f0)))
        val o = JSONObject(texto(b, b.getInt()))
        return Encaixe(o.getBoolean("refazer"), o.getDouble("razao"), o.getDouble("ritmo"), numeros(b))
    }

    /**
     * As falas que nenhuma voz conseguiu dizer e as frases que ficaram sem tradução: nelas a voz original permanece.
     * Uma parte sem palavras não conta quando as outras partes da mesma frase já dizem a tradução.
     */
    fun semVoz(falas: List<FalaDublada>, textos: Array<String?>, tomadas: DoubleArray): List<Int> {
        fun frase(f: FalaDublada) = f.inicioDaFrase to f.fimDaFrase
        val ditas = falas.indices.filter { !textos[it].isNullOrBlank() }.map { frase(falas[it]) }.toSet()
        return falas.indices.filter { tomadas[it] <= 0 && (!textos[it].isNullOrBlank() || frase(falas[it]) !in ditas) }
    }

    /**
     * Fundo e voz originais (estéreo intercalado) seguidos das vozes novas (mono); devolve estéreo intercalado.
     * A voz original só volta em [originais], em segundos.
     */
    fun misturar(dados: FloatArray, taxa: Int, inicio: Long, originais: List<Pair<Double, Double>>, fundo: Double) =
        numeros(chamar(MISTURA, bytes(dados), bytes(JSONObject().put("taxa", taxa).put("inicio", inicio).put("fundo", fundo)
            .put("originais", JSONArray().apply { originais.forEach { put(JSONArray().put(it.first).put(it.second)) } }))))
}
