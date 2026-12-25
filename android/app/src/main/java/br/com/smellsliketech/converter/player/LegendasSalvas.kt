package br.com.smellsliketech.converter.player

import android.content.Context
import android.net.Uri
import br.com.smellsliketech.converter.traduz
import java.io.File
import java.io.InputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Legendas que a pessoa salvou para um vídeo: as duas trilhas, com as falas editadas e o ajuste de
 * sincronia. O arquivo é achado pela impressão digital, então a legenda volta mesmo se o vídeo mudar
 * de pasta ou de nome. Mesmo formato nos três apps (`fixtures/player/legenda-salva/exemplo.json`).
 * Diferente do cache da transcrição, nada aqui é apagado sozinho.
 */
internal object LegendasSalvas {
    private const val FORMATO = "slt.player-legendas.v1"
    private const val LIMITE_DE_FALAS = 12_000

    fun chave(tamanho: Long, abrir: () -> InputStream) = LegendaAutomatica.impressao(tamanho, "legenda-salva", "v1", abrir)

    fun escrever(trilhas: List<TrilhaDeLegenda?>, traduzida: (TrilhaDeLegenda) -> Boolean): String {
        val lista = JSONArray()
        trilhas.forEachIndexed { indice, trilha ->
            if (trilha == null || trilha.falas.isEmpty()) return@forEachIndexed
            val falas = JSONArray()
            for (fala in trilha.falas) falas.put(JSONObject().put("inicio", fala.inicio).put("fim", fala.fim).put("texto", fala.texto))
            lista.put(JSONObject().put("trilha", indice).put("nome", trilha.nome).put("atrasoUs", trilha.ajuste.atraso)
                .put("escala", trilha.ajuste.escala).put("traduzida", traduzida(trilha)).put("falas", falas))
        }
        if (lista.length() == 0) throw ErroDeLegenda("Abra ou gere uma legenda antes de salvar.")
        return JSONObject().put("formato", FORMATO).put("trilhas", lista).toString()
    }

    /** As trilhas 1 e 2; um arquivo estragado ou de outra versão não abre nada. */
    fun ler(texto: String): List<TrilhaDeLegenda?> {
        val json = JSONObject(texto)
        require(json.getString("formato") == FORMATO)
        val saida = arrayOfNulls<TrilhaDeLegenda>(2)
        val trilhas = json.getJSONArray("trilhas")
        for (i in 0 until trilhas.length()) {
            val item = trilhas.getJSONObject(i)
            val falas = item.getJSONArray("falas")
            val escala = item.getDouble("escala")
            require(falas.length() in 1..LIMITE_DE_FALAS && escala.isFinite() && escala > 0)
            saida[item.getInt("trilha")] = TrilhaDeLegenda(item.getString("nome"), FerramentasDeTexto.SRT, List(falas.length()) {
                val fala = falas.getJSONObject(it)
                Fala(fala.getLong("inicio"), fala.getLong("fim"), fala.getString("texto")).also { f -> require(f.inicio >= 0 && f.fim > f.inicio) }
            }, AjusteDaLegenda(item.getLong("atrasoUs"), escala))
        }
        return saida.toList()
    }

    private fun pasta(context: Context) = File(context.filesDir, "player/legendas-salvas")

    private fun arquivo(context: Context, uri: Uri): File {
        val tamanho = context.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize }?.takeIf { it >= 0 }
            ?: throw ErroDeLegenda("Não foi possível reconhecer este vídeo para guardar a legenda.")
        return File(pasta(context), chave(tamanho) { requireNotNull(context.contentResolver.openInputStream(uri)) } + ".json")
    }

    /** As falas no idioma do vídeo que a pessoa salvou, já sincronizadas; nulo se só houver traduções ou nada. */
    suspend fun falasOriginais(context: Context, uri: Uri): List<Fala>? = withContext(Dispatchers.IO) {
        runCatching {
            if (pasta(context).list().isNullOrEmpty()) return@runCatching null
            val texto = arquivo(context, uri).takeIf { it.isFile }?.readText() ?: return@runCatching null
            val trilhas = JSONObject(texto).getJSONArray("trilhas")
            val original = (0 until trilhas.length()).map(trilhas::getJSONObject).firstOrNull { !it.optBoolean("traduzida") } ?: return@runCatching null
            ler(texto)[original.getInt("trilha")]?.let { t -> t.falas.map { Fala(t.ajuste.aplicar(it.inicio), t.ajuste.aplicar(it.fim), it.texto) } }
        }.getOrNull()
    }

    suspend fun salvar(context: Context, uri: Uri, sessao: SessaoDeLegendas) {
        val texto = escrever(sessao.trilhas.toList()) { it.nome.contains(traduz("Tradução para o português")) }
        withContext(Dispatchers.IO) {
            val destino = arquivo(context, uri)
            destino.parentFile?.mkdirs()
            val temporario = File(destino.path + ".parcial")
            temporario.writeText(texto)
            if (!temporario.renameTo(destino)) { temporario.delete(); throw ErroDeLegenda("Não foi possível salvar a legenda.") }
        }
        sessao.salva = true
    }

    suspend fun esquecer(context: Context, uri: Uri, sessao: SessaoDeLegendas) {
        withContext(Dispatchers.IO) { arquivo(context, uri).delete() }
        sessao.salva = false
    }

    /** Ao abrir o vídeo, uma vez por sessão: preenche as trilhas vazias com a legenda salva. */
    suspend fun abrir(context: Context, uri: Uri, sessao: SessaoDeLegendas) {
        if (sessao.salva != null) return
        val trilhas = withContext(Dispatchers.IO) {
            runCatching {
                // Sem nada salvo, nem lê o vídeo para calcular a impressão.
                if (pasta(context).list().isNullOrEmpty()) null else arquivo(context, uri).takeIf { it.isFile }?.let { ler(it.readText()) }
            }.getOrNull()
        }
        sessao.salva = trilhas != null
        if (trilhas == null || sessao.trilhas.any { it != null }) return
        trilhas.forEachIndexed { indice, trilha -> sessao.trilhas[indice] = trilha }
        sessao.selecionada = trilhas.indexOfFirst { it != null }.coerceAtLeast(0)
        sessao.aviso = "Legenda salva carregada"
    }
}
