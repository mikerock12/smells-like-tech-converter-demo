package br.com.smellsliketech.converter.loja

import br.com.smellsliketech.converter.licenca.JsonPlano
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal enum class SituacaoNoServidor { VALIDA, INVALIDA, INDISPONIVEL }

internal suspend fun verificarNaPlay(produto: String, token: String): SituacaoNoServidor = withContext(Dispatchers.IO) {
    val conexao = URL("https://converter.smellsliketech.com.br/api/play/verificar").openConnection() as HttpURLConnection
    try {
        conexao.requestMethod = "POST"
        conexao.connectTimeout = 4_000
        conexao.readTimeout = 7_000
        conexao.instanceFollowRedirects = false
        conexao.doOutput = true
        conexao.setRequestProperty("Content-Type", "application/json")
        val corpo = JSONObject().put("produto", produto).put("token", token).toString()
        conexao.outputStream.use { it.write(corpo.toByteArray(Charsets.UTF_8)) }
        when (conexao.responseCode) {
            200 -> when (JsonPlano.ler(conexao.inputStream.bufferedReader().use { it.readText() })?.get("estado")) {
                "valida" -> SituacaoNoServidor.VALIDA
                "invalida" -> SituacaoNoServidor.INVALIDA
                else -> SituacaoNoServidor.INDISPONIVEL
            }
            400 -> SituacaoNoServidor.INVALIDA
            else -> SituacaoNoServidor.INDISPONIVEL
        }
    } catch (_: IOException) {
        SituacaoNoServidor.INDISPONIVEL
    } finally {
        conexao.disconnect()
    }
}
