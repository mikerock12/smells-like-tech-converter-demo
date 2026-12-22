package br.com.smellsliketech.converter.player

import android.content.Context
import android.content.Intent
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Um arquivo aberto há pouco no Player. Só o endereço e o nome: o arquivo continua onde estava. */
internal data class RecenteDoPlayer(val uri: Uri, val nome: String, val formato: Int, val abertoEm: Long)

/**
 * Lista dos últimos arquivos abertos. O Player nunca reabre sozinho o último arquivo: ele começa
 * vazio e mostra esta lista, que o usuário toca para reabrir ou limpa quando quiser.
 */
internal class RecentesDoPlayer(private val arquivo: File) {
    companion object {
        const val LIMITE = 40

        fun de(contexto: Context) = RecentesDoPlayer(File(contexto.filesDir, "player/recentes.json"))

        /** Pede ao Android para lembrar a permissão de leitura; sem ela o item ainda aparece, mas pode não abrir depois. */
        fun guardarPermissao(contexto: Context, uri: Uri) {
            runCatching { contexto.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        }

        fun soltarPermissao(contexto: Context, uri: Uri) {
            runCatching { contexto.contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        }
    }

    @Synchronized
    fun listar(): List<RecenteDoPlayer> = runCatching {
        if (!arquivo.isFile || arquivo.length() > 512 * 1024) return@runCatching emptyList()
        val lista = JSONArray(arquivo.readText())
        buildList {
            for (i in 0 until minOf(lista.length(), LIMITE)) {
                val item = lista.optJSONObject(i) ?: continue
                val uri = Uri.parse(item.optString("uri"))
                if (uri.scheme != "content" || uri.authority.isNullOrEmpty()) continue
                add(RecenteDoPlayer(uri, item.optString("nome").take(512).ifBlank { "Arquivo" },
                    item.optInt("formato"), item.optLong("abertoEm")))
            }
        }
    }.getOrDefault(emptyList())

    /** Põe o arquivo no topo, sem repetir, e corta a lista no limite. */
    @Synchronized
    fun registrar(uri: Uri, nome: String, formato: Int, agora: Long = System.currentTimeMillis()): List<RecenteDoPlayer> {
        if (uri.scheme != "content") return listar()
        val nova = (listOf(RecenteDoPlayer(uri, nome.take(512), formato, agora)) + listar().filter { it.uri != uri }).take(LIMITE)
        gravar(nova)
        return nova
    }

    @Synchronized
    fun remover(uri: Uri): List<RecenteDoPlayer> {
        val nova = listar().filter { it.uri != uri }
        gravar(nova)
        return nova
    }

    @Synchronized
    fun limpar() {
        arquivo.delete()
    }

    private fun gravar(lista: List<RecenteDoPlayer>) {
        arquivo.parentFile?.mkdirs()
        val json = JSONArray()
        for (item in lista) json.put(JSONObject()
            .put("uri", item.uri.toString())
            .put("nome", item.nome)
            .put("formato", item.formato)
            .put("abertoEm", item.abertoEm))
        val temporario = File(arquivo.parentFile, arquivo.name + ".tmp")
        temporario.writeText(json.toString())
        if (!temporario.renameTo(arquivo)) {
            arquivo.delete()
            temporario.renameTo(arquivo)
        }
    }
}
