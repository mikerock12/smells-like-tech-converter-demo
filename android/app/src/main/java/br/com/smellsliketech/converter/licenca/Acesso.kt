package br.com.smellsliketech.converter.licenca

import android.annotation.SuppressLint
import android.content.Context
import android.provider.Settings
import java.security.MessageDigest
import br.com.smellsliketech.converter.BuildConfig
import java.time.Duration
import java.time.Instant

/**
 * Quem pode converter: 7 dias de teste completo desde a primeira abertura, e depois só com
 * a licença do Android (ou a "Tudo, para sempre") ou com a compra feita pela Google Play.
 * A chave e o recibo ficam guardados no próprio celular e são conferidos a cada abertura,
 * sem internet.
 */
class Acesso(
    private val context: Context,
    /** A chave pública de licenciamento do Play Console; vazia na versão do site. */
    private val chaveDaPlay: String = BuildConfig.CHAVE_DA_PLAY,
) {
    private val preferencias = context.getSharedPreferences("licenca", Context.MODE_PRIVATE)

    sealed interface Situacao {
        val podeConverter: Boolean
        data class Teste(val diasRestantes: Int) : Situacao { override val podeConverter = true }
        data class Unificada(val ate: Instant?) : Situacao { override val podeConverter = true }
        data class Ativa(val carga: Licenca.Carga) : Situacao { override val podeConverter = true }
        data class Comprada(val recibo: ReciboDaPlay.Recibo) : Situacao { override val podeConverter = true }
        /** Assinatura mensal da Play, confirmada por ela em `confirmadaEm`. */
        data class Assinada(val recibo: ReciboDaPlay.Recibo, val confirmadaEm: Instant) : Situacao { override val podeConverter = true }
        data object TesteAcabou : Situacao { override val podeConverter = false }
    }

    fun atualizarConta(plano: String?, fim: Long? = null, inicio: Long? = null,
                       dias: Int? = null, visto: Long? = null, bloqueada: Boolean = false) {
        val edicao = preferencias.edit().putLong("conta_fim", when {
            bloqueada -> 0L
            plano == "lifetime" -> Long.MAX_VALUE
            plano == "temporary" -> fim ?: 0L
            else -> 0L
        }).putBoolean("conta_bloqueada", bloqueada)
            .putInt("teste_conta", (dias ?: DIAS_DE_TESTE).coerceIn(7, 366))
        if (inicio != null) edicao.putLong(PRIMEIRA_ABERTURA, minOf(inicio, preferencias.getLong(PRIMEIRA_ABERTURA, inicio)))
        if (visto != null) edicao.putLong(ULTIMO_VISTO, maxOf(visto, preferencias.getLong(ULTIMO_VISTO, 0)))
        edicao.apply()
    }

    fun situacao(agoraDoRelogio: Instant = Instant.now()): Situacao {
        // Relógio voltado não devolve dias (AND-01): vale o maior instante já visto.
        val visto = preferencias.getLong(ULTIMO_VISTO, 0L)
        val agora = if (visto > agoraDoRelogio.toEpochMilli()) Instant.ofEpochMilli(visto)
        else agoraDoRelogio.also { preferencias.edit().putLong(ULTIMO_VISTO, it.toEpochMilli()).apply() }
        val guardada = preferencias.getString(CHAVE, null)
        if (guardada != null) {
            val resultado = Licenca.verificar(guardada)
            if (resultado is Licenca.Resultado.Valida && resultado.carga.liberaAndroid && !resultado.carga.vencida(agora)
                && recusa(resultado.carga, agora) == null) {
                return Situacao.Ativa(resultado.carga)
            }
        }
        compraGuardada()?.let { return Situacao.Comprada(it) }
        assinaturaGuardada(agora)?.let { return it }
        if (preferencias.getBoolean("conta_bloqueada", false)) return Situacao.TesteAcabou
        val fim = preferencias.getLong("conta_fim", 0)
        if (fim > agora.toEpochMilli()) return Situacao.Unificada(if (fim == Long.MAX_VALUE) null else Instant.ofEpochMilli(fim))
        val inicio = preferencias.getLong(PRIMEIRA_ABERTURA, 0L).takeIf { it > 0 }
            ?: agora.toEpochMilli().also { preferencias.edit().putLong(PRIMEIRA_ABERTURA, it).apply() }
        val restantes = diasDeTeste(Instant.ofEpochMilli(inicio), agora) + preferencias.getInt("teste_conta", DIAS_DE_TESTE) - DIAS_DE_TESTE
        return if (restantes > 0) Situacao.Teste(restantes) else Situacao.TesteAcabou
    }

    /**
     * Por que uma chave válida não liberou o app, ou nulo (PAY-01, LIC-01): revogada por
     * estorno, no limite de aparelhos, ou sem registrar este celular há mais de sete dias.
     */
    fun recusa(carga: Licenca.Carga, agora: Instant = Instant.now()): String? {
        val revogadas = DocumentosAssinados.idsRevogados(preferencias.getString(LISTA_DE_REVOGADAS, null))
        if (revogadas?.contains(carga.id) == true) return "Esta chave foi revogada porque o pagamento foi estornado ou contestado."
        if (DocumentosAssinados.ativacaoConfere(preferencias.getString(ATIVACAO, null), carga.id, dispositivo())) return null
        if (preferencias.getString(RECUSADA_POR_LIMITE, null) == carga.id) {
            return "Esta chave já está ativa no número máximo de celulares. Libere um deles em converter.smellsliketech.com.br/conta."
        }
        // Chave guardada antes desta versão: a tolerância começa a contar agora.
        if (!preferencias.contains(CHAVE_GUARDADA_EM)) preferencias.edit().putLong(CHAVE_GUARDADA_EM, agora.toEpochMilli()).apply()
        val guardadaEm = Instant.ofEpochMilli(preferencias.getLong(CHAVE_GUARDADA_EM, agora.toEpochMilli()))
        return if (Duration.between(guardadaEm, agora).toDays() > TOLERANCIA_DA_ATIVACAO) "Conecte o celular à internet uma vez para registrar a licença neste aparelho." else null
    }

    /** A recusa da chave guardada, para a tela de licença. */
    fun recusaDaChaveGuardada(): String? {
        val guardada = preferencias.getString(CHAVE, null) ?: return null
        val resultado = Licenca.verificar(guardada) as? Licenca.Resultado.Valida ?: return null
        return recusa(resultado.carga)
    }

    /** Identificador aleatório deste celular, só para contar ativações. Nunca o IMEI nem o ANDROID_ID. */
    fun dispositivo(): String = preferencias.getString(DISPOSITIVO, null) ?: java.util.UUID.randomUUID().toString().replace("-", "")
        .also { preferencias.edit().putString(DISPOSITIVO, it).apply() }

    /** O servidor recebe só o resumo do identificador restrito a este app e usuário do Android. */
    @SuppressLint("HardwareIds")
    fun idDaAvaliacao(): String? {
        if (preferencias.getBoolean(AVALIACAO_REGISTRADA, false)) return null
        val id = Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
        if (id.isNullOrBlank()) return null
        val bytes = MessageDigest.getInstance("SHA-256").digest("${context.packageName}|avaliacao|$id".toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }

    @Synchronized
    fun guardarInicioDaAvaliacao(inicio: Long) {
        if (inicio <= 0) return
        val local = preferencias.getLong(PRIMEIRA_ABERTURA, inicio)
        preferencias.edit().putLong(PRIMEIRA_ABERTURA, minOf(local, inicio))
            .putBoolean(AVALIACAO_REGISTRADA, true).apply()
    }

    fun chaveGuardada(): String? = preferencias.getString(CHAVE, null)

    fun listaDeRevogadasBaixadaEm(): Instant = Instant.ofEpochMilli(preferencias.getLong(REVOGADAS_EM, 0L))

    fun guardarListaDeRevogadas(texto: String) {
        if (DocumentosAssinados.idsRevogados(texto) != null) {
            preferencias.edit().putString(LISTA_DE_REVOGADAS, texto.trim()).putLong(REVOGADAS_EM, System.currentTimeMillis()).apply()
        }
    }

    fun guardarAtivacao(texto: String, licenca: String): Boolean {
        if (!DocumentosAssinados.ativacaoConfere(texto, licenca, dispositivo())) return false
        preferencias.edit().putString(ATIVACAO, texto.trim()).remove(RECUSADA_POR_LIMITE).apply()
        return true
    }

    fun marcarLimiteDeAparelhos(licenca: String) {
        preferencias.edit().putString(RECUSADA_POR_LIMITE, licenca).apply()
    }

    fun ativacaoConfere(licenca: String): Boolean =
        DocumentosAssinados.ativacaoConfere(preferencias.getString(ATIVACAO, null), licenca, dispositivo())

    sealed interface Ativacao {
        data class Ativada(val carga: Licenca.Carga) : Ativacao
        data class Recusada(val motivo: String) : Ativacao
    }

    fun ativar(texto: String): Ativacao {
        return when (val resultado = Licenca.verificar(texto)) {
            is Licenca.Resultado.Invalida -> Ativacao.Recusada(
                if (resultado.motivo == Licenca.Motivo.FORMATO) "Isso não parece uma chave. Ela começa com SLT1. e tem três partes separadas por ponto."
                else "Essa chave não foi emitida por nós, ou foi alterada. Confira se copiou inteira.",
            )
            is Licenca.Resultado.Valida -> when {
                !resultado.carga.liberaAndroid -> Ativacao.Recusada(
                    "Esta chave é de outro produto (${resultado.carga.plano}) e não libera o app para Android.",
                )
                resultado.carga.vencida() -> Ativacao.Recusada("Esta chave venceu.")
                else -> {
                    preferencias.edit().putString(CHAVE, texto.trim().replace(Regex("\\s+"), ""))
                        .putLong(CHAVE_GUARDADA_EM, System.currentTimeMillis()).remove(ATIVACAO).remove(RECUSADA_POR_LIMITE).apply()
                    Ativacao.Ativada(resultado.carga)
                }
            }
        }
    }

    fun chaveAndroidAtiva(): String? =
        if (situacao() is Situacao.Ativa) preferencias.getString(CHAVE, null) else null

    fun remover() {
        preferencias.edit().remove(CHAVE).apply()
    }

    /**
     * Guarda a compra da Google Play se o recibo conferir. Nulo para recibo que não confere.
     * Assinatura mensal: guarda também quando a Play a confirmou (a cada abertura do app).
     */
    fun guardarCompra(json: String, assinatura: String, agora: Instant = Instant.now()): ReciboDaPlay.Recibo? {
        val recibo = ReciboDaPlay.conferir(json, assinatura, chaveDaPlay, context.packageName) ?: return null
        if (recibo.mensal) {
            preferencias.edit().putString(RECIBO_MENSAL, json).putString(ASSINATURA_DO_MENSAL, assinatura)
                .putLong(MENSAL_CONFIRMADA_EM, agora.toEpochMilli()).apply()
        } else {
            preferencias.edit().putString(RECIBO, json).putString(ASSINATURA_DO_RECIBO, assinatura).apply()
        }
        return recibo
    }

    /** A Google Play diz que esta conta não tem a compra vitalícia (estornada, ou nunca feita). */
    fun esquecerCompra() {
        preferencias.edit().remove(RECIBO).remove(ASSINATURA_DO_RECIBO).apply()
    }

    /** A Google Play diz que a assinatura não está mais ativa (cancelada e vencida, ou estornada). */
    fun esquecerAssinatura() {
        preferencias.edit().remove(RECIBO_MENSAL).remove(ASSINATURA_DO_MENSAL).remove(MENSAL_CONFIRMADA_EM).apply()
    }

    /**
     * A assinatura guardada, enquanto a última confirmação da Play tiver no máximo
     * [DIAS_SEM_CONFIRMAR] dias: um mês e uma folga para quem fica sem a Play Store por uns dias.
     */
    private fun assinaturaGuardada(agora: Instant): Situacao.Assinada? {
        val json = preferencias.getString(RECIBO_MENSAL, null) ?: return null
        val assinatura = preferencias.getString(ASSINATURA_DO_MENSAL, null) ?: return null
        val recibo = ReciboDaPlay.conferir(json, assinatura, chaveDaPlay, context.packageName)?.takeIf { it.mensal } ?: return null
        val confirmada = Instant.ofEpochMilli(preferencias.getLong(MENSAL_CONFIRMADA_EM, 0L))
        if (confirmada.isAfter(agora.plus(Duration.ofDays(1))) || Duration.between(confirmada, agora).toDays() > DIAS_SEM_CONFIRMAR) return null
        return Situacao.Assinada(recibo, confirmada)
    }

    private fun compraGuardada(): ReciboDaPlay.Recibo? {
        val json = preferencias.getString(RECIBO, null) ?: return null
        val assinatura = preferencias.getString(ASSINATURA_DO_RECIBO, null) ?: return null
        return ReciboDaPlay.conferir(json, assinatura, chaveDaPlay, context.packageName)
    }

    companion object {
        const val DIAS_DE_TESTE = 7

        /** Dias de teste que restam; nunca mais que [DIAS_DE_TESTE], mesmo com relógio voltado (AND-01). */
        fun diasDeTeste(inicio: Instant, agora: Instant): Int {
            val usados = Duration.between(inicio, agora).toDays().toInt().coerceAtLeast(0)
            return minOf(DIAS_DE_TESTE, DIAS_DE_TESTE - usados)
        }

        /** O instante que vale: o relógio, ou o maior já visto quando o relógio voltou. */
        fun instanteQueVale(relogio: Instant, maiorVisto: Instant?): Instant =
            if (maiorVisto != null && maiorVisto.isAfter(relogio)) maiorVisto else relogio
        const val DIAS_SEM_CONFIRMAR = 35L
        private const val RECIBO_MENSAL = "recibo_mensal_da_play"
        private const val ASSINATURA_DO_MENSAL = "assinatura_do_recibo_mensal_da_play"
        private const val MENSAL_CONFIRMADA_EM = "mensal_confirmada_em"
        private const val CHAVE = "chave"
        private const val RECIBO = "recibo_da_play"
        private const val ASSINATURA_DO_RECIBO = "assinatura_do_recibo_da_play"
        private const val AVALIACAO_REGISTRADA = "avaliacao_registrada"
        private const val PRIMEIRA_ABERTURA = "primeira_abertura"
        private const val ULTIMO_VISTO = "ultimo_instante_visto"
        private const val LISTA_DE_REVOGADAS = "lista_de_revogadas"
        private const val REVOGADAS_EM = "revogadas_baixadas_em"
        private const val ATIVACAO = "ativacao_do_aparelho"
        private const val RECUSADA_POR_LIMITE = "recusada_por_limite"
        private const val CHAVE_GUARDADA_EM = "chave_guardada_em"
        private const val DISPOSITIVO = "dispositivo"
        const val TOLERANCIA_DA_ATIVACAO = 7L
    }
}
