package br.com.smellsliketech.converter

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

internal data class IdiomaDisponivel(val id: String, val nome: String, val rtl: Boolean, val bytes: Int, val sha256: String)

internal object IdiomaDoApp {
    private data class Selecao(val id: String, val mensagens: Map<String, String>, val rtl: Boolean)

    const val BASE = "pt-BR"
    private val ativo = mutableStateOf(Selecao(BASE, emptyMap(), false))
    private val espacos = Regex("[\\p{Z}\\s]+")
    private val argumento = Regex("\\{(\\d+)\\}")
    private lateinit var contexto: Context
    private val complementos by lazy {
        listOf("player.json", "figurinhas.json").map { nome ->
            contexto.assets.open(nome).bufferedReader().use { JSONObject(it.readText()) }
        }
    }
    private lateinit var pasta: File
    private var versao = 0
    lateinit var idiomas: List<IdiomaDisponivel>
        private set

    val atual get() = ativo.value.id
    val rtl get() = ativo.value.rtl

    fun inicializar(context: Context) {
        if (::contexto.isInitialized) return
        contexto = context.applicationContext
        val indice = contexto.assets.open("indice.json").bufferedReader().use { JSONObject(it.readText()) }
        versao = indice.getInt("versao")
        pasta = File(contexto.filesDir, "idiomas/v$versao")
        val lista = indice.getJSONArray("idiomas")
        idiomas = List(lista.length()) {
            val dado = lista.getJSONObject(it)
            IdiomaDisponivel(dado.getString("id"), dado.getString("nome"), dado.getBoolean("rtl"), dado.optInt("bytes"), dado.optString("sha256"))
        }
        val salvo = preferencia().getString("atual", BASE)
        idiomas.find { it.id == salvo && it.id != BASE }?.let { idioma ->
            runCatching { lerLocal(idioma) }.onSuccess { ativo.value = it }
        }
    }

    fun traduzir(original: String, partes: Array<out Any?>): String {
        val aparado = original.trim()
        val chave = aparado.replace(espacos, " ")
        val frase = ativo.value.mensagens[chave]?.let { original.replace(aparado, it) } ?: original
        return if (partes.isEmpty()) frase else argumento.replace(frase) { m ->
            m.groupValues[1].toIntOrNull()?.let(partes::getOrNull)?.toString() ?: m.value
        }
    }

    fun instalado(idioma: IdiomaDisponivel): Boolean = idioma.id == BASE || (idioma.bytes > 0 && arquivo(idioma).length() == idioma.bytes.toLong())

    suspend fun baixar(idioma: IdiomaDisponivel) = withContext(Dispatchers.IO) {
        if (idioma.id == BASE) return@withContext
        check(idioma in idiomas && idioma.bytes > 0)
        val conexao = URL("https://converter.smellsliketech.com.br/idiomas/v$versao/${idioma.id}.json").openConnection() as HttpsURLConnection
        try {
            conexao.connectTimeout = 15_000
            conexao.readTimeout = 15_000
            conexao.instanceFollowRedirects = false
            if (conexao.responseCode != 200) throw IOException("HTTP ${conexao.responseCode}")
            val bytes = conexao.inputStream.use { entrada ->
                val dados = ByteArray(idioma.bytes)
                var lidos = 0
                while (lidos < dados.size) {
                    val n = entrada.read(dados, lidos, dados.size - lidos)
                    if (n < 0) throw IOException("Pacote de idioma incompleto.")
                    lidos += n
                }
                if (entrada.read() != -1) throw IOException("Pacote de idioma incompatível.")
                dados
            }
            instalar(idioma, bytes)
        } finally { conexao.disconnect() }
    }

    internal suspend fun instalar(idioma: IdiomaDisponivel, bytes: ByteArray) = withContext(Dispatchers.IO) {
        check(idioma in idiomas && idioma.id != BASE)
        ler(idioma, bytes)
        pasta.mkdirs()
        val temp = File.createTempFile("idioma-", ".partial", pasta)
        try {
            temp.writeBytes(bytes)
            Files.move(temp.toPath(), arquivo(idioma).toPath(), StandardCopyOption.REPLACE_EXISTING)
            Unit
        } finally { temp.delete() }
    }

    suspend fun escolher(idioma: IdiomaDisponivel) {
        val novo = withContext(Dispatchers.IO) {
            check(idioma in idiomas)
            val selecao = if (idioma.id == BASE) Selecao(BASE, emptyMap(), false) else lerLocal(idioma)
            check(preferencia().edit().putString("atual", selecao.id).commit())
            selecao
        }
        ativo.value = novo
    }

    suspend fun excluir(idioma: IdiomaDisponivel) {
        if (idioma.id == BASE) return
        if (atual == idioma.id) escolher(idiomas.first { it.id == BASE })
        withContext(Dispatchers.IO) {
            check(idioma in idiomas)
            Files.deleteIfExists(arquivo(idioma).toPath())
        }
    }

    private fun ler(idioma: IdiomaDisponivel, dados: ByteArray): Selecao {
        val hash = MessageDigest.getInstance("SHA-256").digest(dados).joinToString("") { "%02x".format(it) }
        check(dados.size == idioma.bytes && hash == idioma.sha256) { "Pacote de idioma inválido." }
        val json = JSONObject(dados.toString(Charsets.UTF_8))
        check(json.getInt("versao") == versao && json.getString("idioma") == idioma.id)
        val traducoes = json.getJSONObject("mensagens")
        val mensagens = buildMap {
            // Os textos do app são revisados depois do pacote distribuído, então valem sobre ele.
            for (bloco in listOf(traducoes) + complementos.mapNotNull { it.optJSONObject(idioma.id) }) {
                for (chave in bloco.keys()) put(chave, bloco.getString(chave))
            }
        }
        return Selecao(idioma.id, mensagens, idioma.rtl)
    }

    private fun lerLocal(idioma: IdiomaDisponivel): Selecao {
        check(instalado(idioma)) { "Pacote de idioma incompatível." }
        return ler(idioma, arquivo(idioma).readBytes())
    }

    private fun arquivo(idioma: IdiomaDisponivel) = File(pasta, "${idioma.id}.json")
    private fun preferencia() = contexto.getSharedPreferences("idioma-da-interface", Context.MODE_PRIVATE)
}

internal fun traduz(original: String, vararg partes: Any?): String = IdiomaDoApp.traduzir(original, partes)

/** Frase que já vem com o número no meio ("O clipe 2 termina antes de começar."): procura a exata e, depois, o molde com {0}. */
internal fun traduzNumerada(frase: String): String {
    val exata = traduz(frase)
    val numero = Regex("\\d+").find(frase)
    return if (exata != frase || numero == null) exata else traduz(frase.replaceRange(numero.range, "{0}"), numero.value)
}
