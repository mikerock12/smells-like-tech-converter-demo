package br.com.smellsliketech.converter.dublagem

import br.com.smellsliketech.converter.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Denúncia de voz ou fala criada por IA, sem sair do app (exigência da Google Play). Vai só o motivo, a versão,
 * a qualidade e o idioma: nenhum arquivo, texto ou identificação.
 */
object DenunciaDeIa {
    val MOTIVOS = listOf(
        "ofensivo" to "Ofensivo ou discurso de ódio",
        "sexual" to "Conteúdo sexual",
        "voz" to "Imita a voz de alguém sem autorização",
        "golpe" to "Golpe ou informação falsa",
        "outro" to "Outro problema",
    )

    fun corpo(motivo: String, modelo: String, idioma: String): String = JSONObject()
        .put("motivo", motivo).put("app", "android").put("versao", BuildConfig.VERSION_NAME.takeWhile { it.isDigit() || it == '.' })
        .put("modelo", modelo).put("idioma", idioma).toString()

    suspend fun enviar(motivo: String, modelo: String, idioma: String): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val conexao = URL("https://converter.smellsliketech.com.br/api/denuncia-ia").openConnection() as HttpURLConnection
            try {
                conexao.requestMethod = "POST"
                conexao.instanceFollowRedirects = false
                conexao.connectTimeout = 12_000
                conexao.readTimeout = 15_000
                conexao.doOutput = true
                conexao.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                conexao.outputStream.use { it.write(corpo(motivo, modelo, idioma).toByteArray()) }
                conexao.responseCode == 200
            } finally { conexao.disconnect() }
        }.getOrDefault(false)
    }
}
