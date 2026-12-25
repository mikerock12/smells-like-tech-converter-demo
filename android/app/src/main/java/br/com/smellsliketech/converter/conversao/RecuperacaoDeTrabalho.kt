package br.com.smellsliketech.converter.conversao

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class EntradaRecuperavel(
    val uri: String,
    val nome: String,
    val tipo: String,
    val bytes: Long,
    val pasta: String = "",
    val dentro: String = "",
)

data class RegistroRecuperavel(
    val id: String,
    val tipo: String,
    val titulo: String,
    val estado: String,
    val iniciadoEmMs: Long,
    val progresso: Int? = null,
    val etapa: String? = null,
    val ferramenta: String? = null,
    val opcoesJson: String? = null,
    val entradas: List<EntradaRecuperavel> = emptyList(),
    val textoNarracao: String? = null,
    val destinoTela: String? = null,
    /** Num lote, quantas entradas já terminaram: ao retomar, elas não são refeitas. */
    val feitos: Int = 0,
)

/**
 * Serialização completa de [Opcoes] em JSON para permitir retomar conversões interrompidas
 * após fechamento abrupto ou pausa proposital.
 */
object OpcoesJson {
    fun serializar(o: Opcoes): String = JSONObject().apply {
        put("formato", o.formato)
        put("qualidade", o.qualidade)
        put("larguraMaxima", o.larguraMaxima)
        put("proporcao", o.proporcao.name)
        put("encaixe", o.encaixe.name)
        put("graus", o.graus)
        put("espelharHorizontal", o.espelharHorizontal)
        put("espelharVertical", o.espelharVertical)
        put("perfilJxl", o.perfilJxl)
        put("esforcoJxl", o.esforcoJxl)
        put("profundidadeJxl", o.profundidadeJxl)
        put("reconstruirJpeg", o.reconstruirJpeg)
        put("bitrate", o.bitrate)
        put("taxaDeAmostragem", o.taxaDeAmostragem)
        put("canais", o.canais)
        put("normalizar", o.normalizar)
        put("volume", o.volume)
        put("fadeEntrada", o.fadeEntrada)
        put("fadeSaida", o.fadeSaida)
        put("inicioSegundos", o.inicioSegundos)
        put("fimSegundos", o.fimSegundos)
        put("alturaDoVideo", o.alturaDoVideo)
        put("quadrosPorSegundo", o.quadrosPorSegundo)
        put("qualidadeDoVideo", o.qualidadeDoVideo)
        put("velocidade", o.velocidade)
        put("removerAudio", o.removerAudio)
        put("fpsDoGif", o.fpsDoGif)
        put("larguraDoGif", o.larguraDoGif)
        put("quadrosExtraidosPorSegundo", o.quadrosExtraidosPorSegundo)
        put("maximoDeQuadros", o.maximoDeQuadros)
        put("repeticoesDoGif", o.repeticoesDoGif)
        put("vezesDoGif", o.vezesDoGif)
        put("atrasoLegendaSegundos", o.atrasoLegendaSegundos)
        put("modelo", o.modelo)
        put("idioma", o.idioma)
        put("velocidadeDaFala", o.velocidadeDaFala.toDouble())
        put("vozDaNarracao", o.vozDaNarracao)
        put("dpi", o.dpi)
        put("compressaoPdf", o.compressaoPdf.name)
        put("modoDeDividir", o.modoDeDividir.name)
        put("paginas", o.paginas)
        put("paginasPorBloco", o.paginasPorBloco)
        put("pacote", o.pacote)
        put("restauracao", o.restauracao)
        put("dublagem", o.dublagem)
        put("alvoDeVolume", o.alvoDeVolume)
    }.toString()

    fun desserializar(json: String): Opcoes? = runCatching {
        val o = JSONObject(json)
        Opcoes(
            formato = o.optString("formato", ""),
            qualidade = o.optInt("qualidade", 85),
            larguraMaxima = o.optInt("larguraMaxima", 0),
            proporcao = enumSeguro(Proporcao.entries, o.optString("proporcao"), Proporcao.ORIGINAL),
            encaixe = enumSeguro(Encaixe.entries, o.optString("encaixe"), Encaixe.RECORTAR),
            graus = o.optInt("graus", 0),
            espelharHorizontal = o.optBoolean("espelharHorizontal", false),
            espelharVertical = o.optBoolean("espelharVertical", false),
            perfilJxl = o.optString("perfilJxl", "qualidade"),
            esforcoJxl = o.optInt("esforcoJxl", 7),
            profundidadeJxl = o.optInt("profundidadeJxl", 8),
            reconstruirJpeg = o.optBoolean("reconstruirJpeg", true),
            bitrate = o.optInt("bitrate", 0),
            taxaDeAmostragem = o.optInt("taxaDeAmostragem", 0),
            canais = o.optInt("canais", 0),
            normalizar = o.optBoolean("normalizar", false),
            volume = o.optDouble("volume", 1.0),
            fadeEntrada = o.optDouble("fadeEntrada", 0.0),
            fadeSaida = o.optDouble("fadeSaida", 0.0),
            inicioSegundos = o.optDouble("inicioSegundos", 0.0),
            fimSegundos = o.optDouble("fimSegundos", 0.0),
            alturaDoVideo = o.optInt("alturaDoVideo", 0),
            quadrosPorSegundo = o.optInt("quadrosPorSegundo", 0),
            qualidadeDoVideo = o.optInt("qualidadeDoVideo", 65),
            velocidade = o.optDouble("velocidade", 1.0),
            removerAudio = o.optBoolean("removerAudio", false),
            fpsDoGif = o.optInt("fpsDoGif", 12),
            larguraDoGif = o.optInt("larguraDoGif", 480),
            quadrosExtraidosPorSegundo = o.optDouble("quadrosExtraidosPorSegundo", 1.0),
            maximoDeQuadros = o.optInt("maximoDeQuadros", 300),
            repeticoesDoGif = o.optInt("repeticoesDoGif", 1),
            vezesDoGif = o.optInt("vezesDoGif", 0),
            atrasoLegendaSegundos = o.optDouble("atrasoLegendaSegundos", 0.0),
            modelo = o.optString("modelo", "small"),
            idioma = o.optString("idioma", "pt"),
            velocidadeDaFala = o.optDouble("velocidadeDaFala", 1.0).toFloat(),
            vozDaNarracao = o.optString("vozDaNarracao", "pf_dora"),
            dpi = o.optInt("dpi", 150),
            compressaoPdf = enumSeguro(CompressaoPdf.entries, o.optString("compressaoPdf"), CompressaoPdf.EQUILIBRADA),
            modoDeDividir = enumSeguro(ModoDeDividir.entries, o.optString("modoDeDividir"), ModoDeDividir.CADA_PAGINA),
            paginas = o.optString("paginas", "1"),
            paginasPorBloco = o.optInt("paginasPorBloco", 10),
            pacote = o.optString("pacote", ""),
            restauracao = o.optString("restauracao", ""),
            dublagem = o.optString("dublagem", ""),
            alvoDeVolume = o.optInt("alvoDeVolume", VolumeIgual.ALVO_PADRAO),
        )
    }.getOrNull()

    private fun <T : Enum<T>> enumSeguro(valores: List<T>, nome: String?, padrao: T): T =
        valores.firstOrNull { it.name == nome } ?: padrao
}

/**
 * Diário atômico (`recovery-journal.json`) de trabalhos ativos ou pausados para continuar depois.
 * Diferencia fechamento abrupto (`ESTADO_RODANDO`) de pausa explícita (`ESTADO_PAUSADO`).
 */
class RecuperacaoDeTrabalho internal constructor(private val rootDir: File) {
    private val arquivo = File(rootDir, "recovery-journal.json")
    private val lock = Any()
    private val registros = mutableListOf<RegistroRecuperavel>()

    init {
        rootDir.mkdirs()
        registros += carregarDoDisco()
    }

    fun registrarConversao(
        id: String,
        ferramenta: Ferramenta,
        opcoes: Opcoes,
        entradas: List<EntradaRecuperavel>,
    ) {
        val primeiro = entradas.firstOrNull()?.nome.orEmpty()
        val titulo = when {
            entradas.size > 1 -> "${ferramenta.titulo} · ${entradas.size} arquivos ($primeiro)"
            primeiro.isNotBlank() -> "${ferramenta.titulo} · $primeiro"
            else -> ferramenta.titulo
        }
        upsert(
            RegistroRecuperavel(
                id = id,
                tipo = TIPO_CONVERSAO,
                titulo = titulo,
                estado = ESTADO_RODANDO,
                iniciadoEmMs = System.currentTimeMillis(),
                progresso = 0,
                etapa = "Na fila…",
                ferramenta = ferramenta.name,
                opcoesJson = OpcoesJson.serializar(opcoes),
                entradas = entradas,
                destinoTela = "converter",
            ),
        )
    }

    fun registrarNarracao(id: String, texto: String, opcoes: Opcoes) {
        val trecho = texto.trim().take(50) + if (texto.trim().length > 50) "…" else ""
        upsert(
            RegistroRecuperavel(
                id = id,
                tipo = TIPO_NARRACAO,
                titulo = if (trecho.isNotBlank()) "Narração · $trecho" else "Narração",
                estado = ESTADO_RODANDO,
                iniciadoEmMs = System.currentTimeMillis(),
                progresso = 0,
                etapa = "Preparando…",
                ferramenta = Ferramenta.TEXTO_NARRAR.name,
                opcoesJson = OpcoesJson.serializar(opcoes),
                textoNarracao = texto,
                destinoTela = "converter",
            ),
        )
    }

    fun registrarOperacao(id: String, tipo: String, titulo: String, destinoTela: String? = null) {
        upsert(
            RegistroRecuperavel(
                id = id,
                tipo = tipo,
                titulo = titulo,
                estado = ESTADO_RODANDO,
                iniciadoEmMs = System.currentTimeMillis(),
                progresso = 0,
                destinoTela = destinoTela,
            ),
        )
    }

    /** Só na memória: vai ao disco com a próxima mudança de progresso ou com a pausa. */
    fun marcarFeitos(id: String, feitos: Int) {
        synchronized(lock) {
            val idx = registros.indexOfFirst { it.id == id }
            if (idx >= 0) registros[idx] = registros[idx].copy(feitos = feitos)
        }
    }

    fun atualizarProgresso(id: String, progresso: Int?, etapa: String?) {
        synchronized(lock) {
            val idx = registros.indexOfFirst { it.id == id }
            if (idx < 0) return
            val atual = registros[idx]
            if (atual.estado == ESTADO_PAUSADO) return

            val pct = progresso?.coerceIn(0, 100) ?: atual.progresso
            val novaEtapa = etapa?.takeIf { it.isNotBlank() } ?: atual.etapa
            val mudouPct = pct != atual.progresso && (atual.progresso == null || pct == null || kotlin.math.abs(pct - atual.progresso) >= 5)
            val mudouEtapa = novaEtapa != atual.etapa
            if (!mudouPct && !mudouEtapa) return

            registros[idx] = atual.copy(progresso = pct, etapa = novaEtapa)
            salvarLocked()
        }
    }

    /**
     * Remove um registro encerrado normalmente.
     * Se o registro foi marcado como [ESTADO_PAUSADO] antes de encerrar, ele é preservado no disco.
     */
    fun concluir(id: String) {
        synchronized(lock) {
            val idx = registros.indexOfFirst { it.id == id }
            if (idx < 0) return
            if (registros[idx].estado == ESTADO_PAUSADO) return
            registros.removeAt(idx)
            salvarLocked()
        }
    }

    fun marcarTodosPausadosParaRetomar(): Int {
        synchronized(lock) {
            var count = 0
            for (i in registros.indices) {
                if (registros[i].estado == ESTADO_RODANDO) {
                    registros[i] = registros[i].copy(estado = ESTADO_PAUSADO)
                    count++
                }
            }
            if (count > 0) salvarLocked()
            return count
        }
    }

    fun limparTodos() {
        synchronized(lock) {
            registros.clear()
            runCatching { if (arquivo.exists()) arquivo.delete() }
        }
    }

    fun pendentes(excluirIds: Set<String> = emptySet()): List<RegistroRecuperavel> = synchronized(lock) {
        registros.filter { it.id !in excluirIds }
    }

    private fun upsert(registro: RegistroRecuperavel) {
        synchronized(lock) {
            val idx = registros.indexOfFirst { it.id == registro.id }
            if (idx >= 0) registros[idx] = registro else registros += registro
            salvarLocked()
        }
    }

    private fun carregarDoDisco(): List<RegistroRecuperavel> = runCatching {
        if (!arquivo.isFile) return emptyList()
        val root = JSONObject(arquivo.readText(Charsets.UTF_8))
        val arr = root.optJSONArray("entries") ?: return emptyList()
        buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id").takeIf { it.isNotBlank() } ?: continue
                val tipo = obj.optString("tipo").takeIf { it.isNotBlank() } ?: continue
                val titulo = obj.optString("titulo").takeIf { it.isNotBlank() } ?: continue
                val estado = obj.optString("estado", ESTADO_RODANDO)
                val entradasJson = obj.optJSONArray("entradas")
                val entradas = buildList {
                    if (entradasJson != null) {
                        for (j in 0 until entradasJson.length()) {
                            val e = entradasJson.optJSONObject(j) ?: continue
                            val uri = e.optString("uri").takeIf { it.isNotBlank() } ?: continue
                            add(
                                EntradaRecuperavel(
                                    uri = uri,
                                    nome = e.optString("nome", "arquivo"),
                                    tipo = e.optString("tipo", "IMAGEM"),
                                    bytes = e.optLong("bytes", 0L),
                                    pasta = e.optString("pasta", ""),
                                    dentro = e.optString("dentro", ""),
                                ),
                            )
                        }
                    }
                }
                add(
                    RegistroRecuperavel(
                        id = id,
                        tipo = tipo,
                        titulo = titulo,
                        estado = estado,
                        iniciadoEmMs = obj.optLong("iniciadoEmMs", 0L),
                        progresso = if (obj.has("progresso") && !obj.isNull("progresso")) obj.optInt("progresso") else null,
                        etapa = obj.optString("etapa").takeIf { it.isNotBlank() },
                        ferramenta = obj.optString("ferramenta").takeIf { it.isNotBlank() },
                        opcoesJson = obj.optString("opcoesJson").takeIf { it.isNotBlank() },
                        entradas = entradas,
                        textoNarracao = obj.optString("textoNarracao").takeIf { it.isNotBlank() },
                        destinoTela = obj.optString("destinoTela").takeIf { it.isNotBlank() },
                        feitos = obj.optInt("feitos", 0),
                    ),
                )
            }
        }
    }.getOrDefault(emptyList())

    private fun salvarLocked() {
        runCatching {
            if (registros.isEmpty()) {
                if (arquivo.exists()) arquivo.delete()
                return
            }
            rootDir.mkdirs()
            val arr = JSONArray()
            for (r in registros) {
                arr.put(
                    JSONObject().apply {
                        put("id", r.id)
                        put("tipo", r.tipo)
                        put("titulo", r.titulo)
                        put("estado", r.estado)
                        put("iniciadoEmMs", r.iniciadoEmMs)
                        if (r.progresso != null) put("progresso", r.progresso)
                        if (!r.etapa.isNullOrBlank()) put("etapa", r.etapa)
                        if (!r.ferramenta.isNullOrBlank()) put("ferramenta", r.ferramenta)
                        if (!r.opcoesJson.isNullOrBlank()) put("opcoesJson", r.opcoesJson)
                        if (!r.textoNarracao.isNullOrBlank()) put("textoNarracao", r.textoNarracao)
                        if (!r.destinoTela.isNullOrBlank()) put("destinoTela", r.destinoTela)
                        if (r.feitos > 0) put("feitos", r.feitos)
                        if (r.entradas.isNotEmpty()) {
                            val eArr = JSONArray()
                            for (e in r.entradas) {
                                eArr.put(
                                    JSONObject().apply {
                                        put("uri", e.uri)
                                        put("nome", e.nome)
                                        put("tipo", e.tipo)
                                        put("bytes", e.bytes)
                                        if (e.pasta.isNotEmpty()) { put("pasta", e.pasta); put("dentro", e.dentro) }
                                    },
                                )
                            }
                            put("entradas", eArr)
                        }
                    },
                )
            }
            val payload = JSONObject().apply {
                put("schemaVersion", 1)
                put("entries", arr)
            }.toString()
            val tmp = File(rootDir, "recovery-journal.${UUID.randomUUID()}.tmp")
            tmp.writeText(payload, Charsets.UTF_8)
            if (arquivo.exists()) arquivo.delete()
            if (!tmp.renameTo(arquivo)) {
                tmp.copyTo(arquivo, overwrite = true)
                tmp.delete()
            }
        }
    }

    companion object {
        const val TIPO_CONVERSAO = "conversao"
        const val TIPO_NARRACAO = "narracao"
        const val TIPO_CLOUD_SYNC = "cloud_sync"
        const val TIPO_CLOUD_BACKUP = "cloud_backup"
        const val TIPO_EXTERNO = "externo"

        const val ESTADO_RODANDO = "rodando"
        const val ESTADO_PAUSADO = "pausado_para_retomar"

        @Volatile
        private var instancia: RecuperacaoDeTrabalho? = null

        fun obter(contexto: Context): RecuperacaoDeTrabalho = instancia ?: synchronized(this) {
            instancia ?: RecuperacaoDeTrabalho(contexto.applicationContext.filesDir).also { instancia = it }
        }

        fun descrever(itens: List<RegistroRecuperavel>): String {
            if (itens.isEmpty()) return ""
            if (itens.size == 1) {
                val item = itens.first()
                val prog = item.progresso?.takeIf { it in 1..99 }?.let { p ->
                    val etapa = item.etapa?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""
                    " ($p%$etapa)"
                } ?: ""
                return "${item.titulo}$prog"
            }
            val previa = itens.take(2).joinToString(", ") { it.titulo }
            val extra = if (itens.size > 2) " e mais ${itens.size - 2}" else ""
            return "${itens.size} processos ($previa$extra)"
        }

        fun inferirDestinoTela(titulo: String): String {
            val lower = titulo.lowercase()
            return when {
                "músic" in lower || "music" in lower || "faixa" in lower || "stem" in lower || "separar" in lower -> "musica"
                "vídeo" in lower || "video" in lower || "estúdio" in lower || "estudio" in lower -> "estudio"
                "imagem" in lower || "jxl" in lower -> "imagem"
                "cloud" in lower || "backup" in lower || "sincroniz" in lower -> "cloud"
                else -> "converter"
            }
        }
    }
}
