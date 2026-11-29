package br.com.smellsliketech.converter.licenca

import java.net.HttpURLConnection
import java.net.URL
import java.time.Duration
import java.time.Instant

/**
 * Com rede, uma vez por abertura: baixa a lista assinada de revogadas (no máximo uma vez
 * por dia) e registra este celular para a chave guardada (auditoria PAY-01 e LIC-01).
 * Sem rede, não muda nada: a chave continua valendo, e o registro tem sete dias de folga.
 * Nunca envia arquivo, nome ou e-mail: só a chave e o identificador aleatório do celular.
 */
class SincronizacaoDaLicenca(private val acesso: Acesso, private val site: String = "https://converter.smellsliketech.com.br") {
    fun sincronizar(agora: Instant = Instant.now()) {
        registrarAvaliacao()
        try {
            if (Duration.between(acesso.listaDeRevogadasBaixadaEm(), agora).toHours() >= 24) {
                pedir("GET", "$site/api/licenca/revogadas", null)?.let { (codigo, corpo) -> if (codigo == 200) acesso.guardarListaDeRevogadas(corpo) }
            }
            val chave = acesso.chaveGuardada() ?: return
            val carga = (Licenca.verificar(chave) as? Licenca.Resultado.Valida)?.carga ?: return
            if (!carga.liberaAndroid || acesso.ativacaoConfere(carga.id)) return
            val corpo = """{"chave":${json(chave)},"dispositivo":${json(acesso.dispositivo())},"plataforma":"android"}"""
            val (codigo, resposta) = pedir("POST", "$site/api/licenca/ativar", corpo) ?: return
            when (codigo) {
                200 -> (JsonPlano.ler(resposta)?.get("ativacao") as? String)?.let { acesso.guardarAtivacao(it, carga.id) }
                409 -> acesso.marcarLimiteDeAparelhos(carga.id)
            }
        } catch (_: Exception) {
            // Sem rede ou servidor fora: a licença segue como estava.
        }
    }

    private fun registrarAvaliacao() {
        try {
            val id = acesso.idDaAvaliacao() ?: return
            val corpo = """{"dispositivo":${json(id)}}"""
            val (codigo, resposta) = pedir("POST", "$site/api/licenca/teste-android", corpo) ?: return
            if (codigo == 200) (JsonPlano.ler(resposta)?.get("inicio") as? Number)?.let {
                acesso.guardarInicioDaAvaliacao(it.toLong())
            }
        } catch (_: Exception) {
            // O teste local continua valendo enquanto não houver conexão.
        }
    }

    private fun pedir(metodo: String, endereco: String, corpo: String?): Pair<Int, String>? {
        val conexao = URL(endereco).openConnection() as HttpURLConnection
        return try {
            conexao.requestMethod = metodo
            conexao.connectTimeout = 8_000
            conexao.readTimeout = 10_000
            if (corpo != null) {
                conexao.doOutput = true
                conexao.setRequestProperty("Content-Type", "application/json")
                conexao.outputStream.use { it.write(corpo.toByteArray(Charsets.UTF_8)) }
            }
            val codigo = conexao.responseCode
            val fluxo = if (codigo in 200..299) conexao.inputStream else conexao.errorStream
            codigo to (fluxo?.use { it.readBytes().toString(Charsets.UTF_8) } ?: "")
        } finally {
            conexao.disconnect()
        }
    }

    private fun json(texto: String) = "\"" + texto.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
}