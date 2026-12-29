package br.com.smellsliketech.converter.dublagem

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject

data class ArquivoDaDublagem(val nome: String, val bytes: Long, val sha256: String, val url: String)
data class VozesProntas(val arquivos: List<String>, val femininas: List<Int>, val masculinas: List<Int>)
data class ModeloDeDublagem(
    val id: String, val rotulo: String, val resumo: String, val tecnico: String, val clona: Boolean,
    val arquivos: List<String>, val vozes: Map<String, VozesProntas>, val passos: Int, val memoriaMb: Int,
    val locais: List<String>, val idiomas: List<String>,
) {
    /** Imitar a voz não funciona em todo idioma: o catálogo só libera os que passaram na medição. */
    fun fala(idioma: String) = idiomas.isEmpty() || idioma in idiomas
    fun vozesDe(idioma: String): VozesProntas? = vozes[idioma] ?: vozes["padrao"]
}

/** Os modelos da dublagem e o que cada um exige: o mesmo arquivo do site e do Windows. */
class CatalogoDaDublagem(json: String) {
    val idiomas: List<Pair<String, String>>
    val modelos: List<ModeloDeDublagem>
    val arquivos: Map<String, ArquivoDaDublagem>
    private val comuns: List<String>
    private val ritmo: JSONObject

    init {
        val o = JSONObject(json)
        val endereco = o.getString("endereco")
        idiomas = o.getJSONArray("idiomas").objetos().map { it.getString("id") to it.getString("rotulo") }
        arquivos = o.getJSONObject("arquivos").let { todos ->
            todos.keys().asSequence().associateWith { chave ->
                val a = todos.getJSONObject(chave)
                ArquivoDaDublagem(a.getString("nome"), a.getLong("bytes"), a.getString("sha256"), a.optString("url").ifEmpty { endereco + a.getString("nome") })
            }
        }
        comuns = o.getJSONObject("comuns").let { c -> listOf("personagens", "escuta", "traducao").flatMap { c.getJSONArray(it).textos() } }
        ritmo = o.getJSONObject("ritmo")
        modelos = o.getJSONArray("modelos").objetos().map { m ->
            val vozes = m.optJSONObject("vozes")
            ModeloDeDublagem(
                m.getString("id"), m.getString("rotulo"), m.getString("resumo"), m.getString("tecnico"), m.getBoolean("clona"),
                m.optJSONArray("arquivos").textos(),
                vozes?.keys()?.asSequence()?.associateWith { k ->
                    val v = vozes.getJSONObject(k)
                    VozesProntas(v.getJSONArray("arquivos").textos(), v.getJSONArray("femininas").inteiros(), v.getJSONArray("masculinas").inteiros())
                }.orEmpty(),
                m.optInt("passos", 8), m.getInt("memoriaMb"), m.getJSONArray("locais").textos(), m.optJSONArray("idiomas").textos(),
            )
        }
    }

    val doAparelho: List<ModeloDeDublagem> get() = modelos.filter { "android" in it.locais }
    fun modelo(id: String) = modelos.first { it.id == id }
    fun ritmoDe(etapa: String) = ritmo.optDouble(etapa, 1.0)

    /** Tradutor, ouvido, identificador de vozes e a voz escolhida. */
    fun chavesDe(modelo: ModeloDeDublagem, idioma: String, escutar: Boolean = true): List<String> =
        (comuns + (modelo.vozesDe(idioma)?.arquivos ?: modelo.arquivos)).filter { escutar || !it.startsWith("escuta") }

    companion object {
        @Volatile private var pronto: CatalogoDaDublagem? = null
        fun obter(contexto: Context): CatalogoDaDublagem = pronto ?: CatalogoDaDublagem(
            contexto.applicationContext.assets.open("dublagem-modelos.json").use { String(it.readBytes(), Charsets.UTF_8) },
        ).also { pronto = it }

        /** O motor (llama.cpp) vem só para celulares de 64 bits. */
        fun suportado(contexto: Context): Boolean = Build.SUPPORTED_64_BIT_ABIS.isNotEmpty() && ServidorLlama.disponivel(contexto)

        fun memoriaDoAparelho(contexto: Context): Long = ActivityManager.MemoryInfo().also {
            contexto.getSystemService(ActivityManager::class.java).getMemoryInfo(it)
        }.totalMem
    }
}

private fun JSONArray.objetos() = List(length()) { getJSONObject(it) }
private fun JSONArray?.textos() = this?.let { a -> List(a.length()) { a.getString(it) } }.orEmpty()
private fun JSONArray.inteiros() = List(length()) { getInt(it) }

/** As escolhas da pessoa: o mesmo JSON do site. */
data class OpcoesDaDublagem(
    val idioma: String = "pt",
    val modelo: String = "voz",
    val origem: String = "auto",
    val pessoas: Int = 0,
    val fundo: Int = 100,
    val manterOriginal: Boolean = true,
    val legenda: Boolean = false,
) {
    fun paraJson(): JSONObject = JSONObject().put("idioma", idioma).put("modelo", modelo).put("origem", origem).put("pessoas", pessoas)
        .put("fundo", fundo).put("manterOriginal", manterOriginal).put("legenda", legenda)

    companion object {
        val ORIGENS = linkedMapOf("auto" to "Detectar automaticamente", "pt" to "Português", "en" to "Inglês", "es" to "Espanhol", "fr" to "Francês",
            "de" to "Alemão", "it" to "Italiano", "ja" to "Japonês", "zh" to "Chinês", "hi" to "Hindi", "ar" to "Árabe")

        fun ler(texto: String, catalogo: CatalogoDaDublagem): OpcoesDaDublagem {
            val o = runCatching { JSONObject(texto) }.getOrNull() ?: return OpcoesDaDublagem()
            val idioma = o.optString("idioma").takeIf { i -> catalogo.idiomas.any { it.first == i } } ?: "pt"
            return OpcoesDaDublagem(
                idioma,
                o.optString("modelo").takeIf { id -> catalogo.doAparelho.any { it.id == id && it.fala(idioma) } }
                    ?: if (catalogo.modelo("voz").fala(idioma)) "voz" else "rapida",
                o.optString("origem").takeIf { it in ORIGENS } ?: "auto",
                o.optInt("pessoas", 0).coerceIn(0, 20), o.optInt("fundo", 100).coerceIn(0, 200),
                o.optBoolean("manterOriginal", true), o.optBoolean("legenda", false),
            )
        }
    }
}
