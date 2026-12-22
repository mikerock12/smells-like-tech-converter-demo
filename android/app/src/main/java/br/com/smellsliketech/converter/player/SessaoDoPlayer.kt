package br.com.smellsliketech.converter.player

import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class IntervaloDoPlayer(val inicioUs: Long, val fimUs: Long) {
    val valido: Boolean get() = inicioUs >= 0L && fimUs > inicioUs

    fun ajustarParaDuracao(duracaoSegundos: Double): Pair<Double, Double>? {
        if (!valido || !duracaoSegundos.isFinite() || duracaoSegundos <= 0.0) return null
        val inicio = (inicioUs / 1_000_000.0).coerceIn(0.0, duracaoSegundos)
        val fim = (fimUs / 1_000_000.0).coerceIn(0.0, duracaoSegundos)
        return if (inicio < fim) inicio to fim else null
    }
}

data class PreferenciasDoPlayer(
    val volume: Double = 1.0,
    val tempo: Double = 1.0,
    val pitchSemitones: Double = 0.0,
    val pitchMode: String = "preserve",
    val repeat: Boolean = false,
    val shuffle: Boolean = false,
)

data class DescritorDeFila(
    val label: String,
    val mediaKind: String = "unknown",
    val durationUs: Long? = null,
)

data class PlaylistDoPlayer(
    val id: String,
    val name: String,
    val items: List<DescritorDeFila>,
    val updatedAtMs: Long = 0L,
)

data class SnapshotDeSessao(
    val localUris: List<String> = emptyList(),
    val queue: List<DescritorDeFila> = emptyList(),
    val activeIndex: Int = 0,
    val positionUs: Long = 0L,
    val tracks: Map<String, String> = emptyMap(),
    val selection: IntervaloDoPlayer? = null,
    val updatedAtMs: Long = 0L,
)

data class EstadoDoPlayerLocal(
    val schema: String = ArmazenamentoDeSessaoDoPlayer.ESQUEMA,
    val cloudBackupEnabled: Boolean = false,
    val preferences: PreferenciasDoPlayer = PreferenciasDoPlayer(),
    val playlists: List<PlaylistDoPlayer> = emptyList(),
    val session: SnapshotDeSessao = SnapshotDeSessao(),
)

internal class ArmazenamentoDeSessaoDoPlayer(pasta: File) {
    companion object {
        const val ESQUEMA = "slt.player.session.v1"
        const val MODULO_CLOUD = "player"
        const val CHAVE_PREFERENCIAS = "player.preferences"
        const val CHAVE_PLAYLISTS = "player.playlists"
        const val CHAVE_SESSAO = "player.session"

        private val idValido = Regex("^[A-Za-z0-9_-]{1,96}$")
        private val tiposValidos = setOf("audio", "video", "image", "document", "text", "unknown")
        private val caminhoOuUriProibido = Regex(
            "(?:[a-z][a-z0-9+.-]*://|^[a-zA-Z]:[\\\\/]|^\\\\\\\\|^/(?:Users|home|storage|data|sdcard|mnt|var|tmp|etc)/|^data:)",
            RegexOption.IGNORE_CASE,
        )
        private val modeloProibido = Regex("\\.(?:gguf|onnx|safetensors|bin|ckpt|pt|pth)$", RegexOption.IGNORE_CASE)
        private val payloadProibido = Regex(
            "(?:file://|content://|https?://|blob:|data:|[a-zA-Z]:\\\\\\\\|[a-zA-Z]:\\\\|/Users/|/storage/emulated/|\\.gguf\\b|\\.onnx\\b)",
            RegexOption.IGNORE_CASE,
        )

        fun sanitizarRotulo(bruto: String?): String {
            if (bruto.isNullOrBlank()) return "item"
            val semEsquema = bruto.trim().replace(Regex("^[a-z][a-z0-9+.-]*://[^/]*/?", RegexOption.IGNORE_CASE), "")
            val base = semEsquema.split('/', '\\').lastOrNull { it.isNotBlank() } ?: "item"
            val limpo = base.filter { it.code >= 32 && it.code != 127 }.take(120).trim()
            if (limpo.isEmpty() || caminhoOuUriProibido.containsMatchIn(limpo) || modeloProibido.containsMatchIn(limpo)) return "item"
            return limpo
        }

        fun inferirTipoMidia(nome: String?): String = when (nome.orEmpty().substringAfterLast('.', "").lowercase()) {
            "mp3", "wav", "flac", "ogg", "opus", "m4a", "aac", "aiff" -> "audio"
            "mp4", "webm", "mkv", "mov", "avi", "m4v" -> "video"
            "png", "jpg", "jpeg", "webp", "gif", "avif", "heic", "heif", "jxl", "tif", "tiff", "psd", "dng", "svg" -> "image"
            "pdf", "docx", "odt", "xlsx", "ods", "pptx", "odp", "epub", "rtf" -> "document"
            "txt", "md", "json", "csv", "tsv", "srt", "vtt", "ass", "ssa", "ttml", "xml", "yaml", "yml", "toml", "ini", "log" -> "text"
            else -> "unknown"
        }

        fun sanitizarTrilhas(brutas: Map<String, String>?): Map<String, String> {
            if (brutas.isNullOrEmpty()) return emptyMap()
            return buildMap {
                for ((chave, valor) in brutas) {
                    if (chave in setOf("audio", "video", "subtitle") && idValido.matches(valor) && !caminhoOuUriProibido.containsMatchIn(valor)) {
                        put(chave, valor)
                    }
                }
            }
        }

        fun sanitizar(estado: EstadoDoPlayerLocal): EstadoDoPlayerLocal {
            val p = estado.preferences
            val prefs = PreferenciasDoPlayer(
                volume = if (p.volume.isFinite()) p.volume.coerceIn(0.0, 1.0) else 1.0,
                tempo = if (p.tempo.isFinite()) p.tempo.coerceIn(0.25, 4.0) else 1.0,
                pitchSemitones = if (p.pitchSemitones.isFinite()) p.pitchSemitones.coerceIn(-12.0, 12.0) else 0.0,
                pitchMode = if (p.pitchMode in setOf("preserve", "follow", "independent")) p.pitchMode else "preserve",
                repeat = p.repeat,
                shuffle = p.shuffle,
            )
            val playlists = estado.playlists.take(32).mapIndexed { idx, pl ->
                PlaylistDoPlayer(
                    id = if (idValido.matches(pl.id)) pl.id else "pl-${idx + 1}",
                    name = sanitizarRotulo(pl.name).take(80),
                    items = pl.items.take(200).map {
                        DescritorDeFila(
                            sanitizarRotulo(it.label),
                            if (it.mediaKind in tiposValidos) it.mediaKind else "unknown",
                            it.durationUs?.takeIf { d -> d >= 0L },
                        )
                    },
                    updatedAtMs = pl.updatedAtMs.coerceAtLeast(0L),
                )
            }
            val uris = estado.session.localUris.filter { it.isNotBlank() }.take(200)
            val fila = if (estado.session.queue.isNotEmpty()) {
                estado.session.queue.take(200).map {
                    DescritorDeFila(
                        sanitizarRotulo(it.label),
                        if (it.mediaKind in tiposValidos) it.mediaKind else inferirTipoMidia(it.label),
                        it.durationUs?.takeIf { d -> d >= 0L },
                    )
                }
            } else {
                uris.map { DescritorDeFila(sanitizarRotulo(it), inferirTipoMidia(it)) }
            }
            val maxIdx = maxOf(0, maxOf(uris.size, fila.size) - 1)
            val sessao = SnapshotDeSessao(
                localUris = uris,
                queue = fila,
                activeIndex = estado.session.activeIndex.coerceIn(0, maxIdx),
                positionUs = estado.session.positionUs.coerceAtLeast(0L),
                tracks = sanitizarTrilhas(estado.session.tracks),
                selection = estado.session.selection?.takeIf { it.valido },
                updatedAtMs = estado.session.updatedAtMs.coerceAtLeast(0L),
            )
            return EstadoDoPlayerLocal(ESQUEMA, estado.cloudBackupEnabled, prefs, playlists, sessao)
        }

        fun construirPayloadNuvem(estado: EstadoDoPlayerLocal): Triple<JSONObject, JSONArray, JSONObject> {
            val limpo = sanitizar(estado)
            val prefJson = JSONObject()
                .put("volume", limpo.preferences.volume)
                .put("tempo", limpo.preferences.tempo)
                .put("pitchSemitones", limpo.preferences.pitchSemitones)
                .put("pitchMode", limpo.preferences.pitchMode)
                .put("repeat", limpo.preferences.repeat)
                .put("shuffle", limpo.preferences.shuffle)
            val playlistsJson = JSONArray()
            for (pl in limpo.playlists) {
                val itens = JSONArray()
                for (it in pl.items) {
                    val o = JSONObject().put("label", it.label).put("mediaKind", it.mediaKind)
                    if (it.durationUs != null) o.put("durationUs", it.durationUs)
                    itens.put(o)
                }
                playlistsJson.put(
                    JSONObject().put("id", pl.id).put("name", pl.name).put("items", itens).put("updatedAtMs", pl.updatedAtMs),
                )
            }
            val trilhasJson = JSONObject()
            for ((k, v) in limpo.session.tracks) trilhasJson.put(k, v)
            val filaJson = JSONArray()
            for (it in limpo.session.queue) {
                val o = JSONObject().put("label", it.label).put("mediaKind", it.mediaKind)
                if (it.durationUs != null) o.put("durationUs", it.durationUs)
                filaJson.put(o)
            }
            val sessaoJson = JSONObject()
                .put("activeIndex", limpo.session.activeIndex)
                .put("positionUs", limpo.session.positionUs)
                .put("tracks", trilhasJson)
                .put(
                    "selection",
                    limpo.session.selection?.let { JSONObject().put("startUs", it.inicioUs).put("endUs", it.fimUs) } ?: JSONObject.NULL,
                )
                .put("queue", filaJson)
                .put("updatedAtMs", limpo.session.updatedAtMs)
            val verificacao = JSONObject().put("preferences", prefJson).put("playlists", playlistsJson).put("session", sessaoJson).toString()
            if (verificacao.length > 64 * 1024) throw ErroDeHandoff("ResourceLimit")
            if (payloadProibido.containsMatchIn(verificacao)) throw ErroDeHandoff("PermissionDenied")
            return Triple(prefJson, playlistsJson, sessaoJson)
        }

        fun aplicarPayloadNuvem(
            atual: EstadoDoPlayerLocal,
            prefObj: JSONObject?,
            playlistsArr: JSONArray?,
            sessaoObj: JSONObject?,
        ): EstadoDoPlayerLocal {
            val prefs = if (prefObj != null) {
                PreferenciasDoPlayer(
                    volume = prefObj.optDouble("volume", atual.preferences.volume),
                    tempo = prefObj.optDouble("tempo", atual.preferences.tempo),
                    pitchSemitones = prefObj.optDouble("pitchSemitones", atual.preferences.pitchSemitones),
                    pitchMode = prefObj.optString("pitchMode", atual.preferences.pitchMode),
                    repeat = prefObj.optBoolean("repeat", atual.preferences.repeat),
                    shuffle = prefObj.optBoolean("shuffle", atual.preferences.shuffle),
                )
            } else atual.preferences
            val playlists = if (playlistsArr != null) {
                (0 until minOf(32, playlistsArr.length())).mapNotNull { i ->
                    val o = playlistsArr.optJSONObject(i) ?: return@mapNotNull null
                    val arr = o.optJSONArray("items") ?: JSONArray()
                    val itens = (0 until minOf(200, arr.length())).mapNotNull { j ->
                        val io = arr.optJSONObject(j) ?: return@mapNotNull null
                        DescritorDeFila(
                            sanitizarRotulo(io.optString("label")),
                            io.optString("mediaKind", "unknown"),
                            if (io.has("durationUs") && !io.isNull("durationUs")) io.optLong("durationUs") else null,
                        )
                    }
                    PlaylistDoPlayer(o.optString("id", "pl-${i + 1}"), sanitizarRotulo(o.optString("name")), itens, o.optLong("updatedAtMs", 0L))
                }
            } else atual.playlists
            val sessao = if (sessaoObj != null) {
                val trilhas = buildMap {
                    val t = sessaoObj.optJSONObject("tracks")
                    if (t != null) {
                        val chaves = t.keys()
                        while (chaves.hasNext()) {
                            val k = chaves.next()
                            t.optString(k).takeIf { it.isNotBlank() }?.let { put(k, it) }
                        }
                    }
                }
                val sel = sessaoObj.optJSONObject("selection")?.let { s ->
                    IntervaloDoPlayer(s.optLong("startUs", -1L), s.optLong("endUs", -1L)).takeIf { it.valido }
                }
                val arr = sessaoObj.optJSONArray("queue")
                val fila = if (arr != null) {
                    (0 until minOf(200, arr.length())).mapNotNull { i ->
                        val io = arr.optJSONObject(i) ?: return@mapNotNull null
                        DescritorDeFila(
                            sanitizarRotulo(io.optString("label")),
                            io.optString("mediaKind", "unknown"),
                            if (io.has("durationUs") && !io.isNull("durationUs")) io.optLong("durationUs") else null,
                        )
                    }
                } else atual.session.queue
                SnapshotDeSessao(
                    localUris = atual.session.localUris,
                    queue = fila,
                    activeIndex = sessaoObj.optInt("activeIndex", atual.session.activeIndex),
                    positionUs = sessaoObj.optLong("positionUs", atual.session.positionUs),
                    tracks = sanitizarTrilhas(trilhas),
                    selection = sel,
                    updatedAtMs = sessaoObj.optLong("updatedAtMs", atual.session.updatedAtMs),
                )
            } else atual.session
            return sanitizar(EstadoDoPlayerLocal(ESQUEMA, atual.cloudBackupEnabled, prefs, playlists, sessao))
        }
    }

    private val arquivo = File(pasta, "session.json")

    fun carregar(): EstadoDoPlayerLocal {
        if (!arquivo.isFile) return EstadoDoPlayerLocal()
        return runCatching {
            val raiz = JSONObject(arquivo.readText(Charsets.UTF_8))
            val uris = raiz.optJSONArray("localUris")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
            val base = EstadoDoPlayerLocal(
                cloudBackupEnabled = raiz.optBoolean("cloudBackupEnabled", false),
                session = SnapshotDeSessao(localUris = uris),
            )
            aplicarPayloadNuvem(
                base,
                raiz.optJSONObject("preferences"),
                raiz.optJSONArray("playlists"),
                raiz.optJSONObject("session"),
            )
        }.getOrElse { EstadoDoPlayerLocal() }
    }

    fun salvar(estado: EstadoDoPlayerLocal): EstadoDoPlayerLocal {
        val limpo = sanitizar(estado)
        val (prefJson, playlistsJson, sessaoJson) = construirPayloadNuvem(limpo)
        val urisArr = JSONArray()
        limpo.session.localUris.forEach { urisArr.put(it) }
        val completo = JSONObject()
            .put("schema", ESQUEMA)
            .put("cloudBackupEnabled", limpo.cloudBackupEnabled)
            .put("localUris", urisArr)
            .put("preferences", prefJson)
            .put("playlists", playlistsJson)
            .put("session", sessaoJson)
        arquivo.parentFile?.mkdirs()
        val temp = File(arquivo.parentFile, ".session-${UUID.randomUUID()}.tmp")
        try {
            temp.writeText(completo.toString(), Charsets.UTF_8)
            if (!temp.renameTo(arquivo)) {
                temp.copyTo(arquivo, overwrite = true)
                temp.delete()
            }
        } finally {
            if (temp.exists()) temp.delete()
        }
        return limpo
    }
}

internal data class EnvelopeDeHandoff(
    val handoffId: String,
    val uri: Uri,
    val nome: String,
    val destino: String,
    val tipoMidia: String,
    val posicaoUs: Long,
    val intervalo: IntervaloDoPlayer?,
    val trilhas: Map<String, String>,
    val contrato: JSONObject,
)

internal data class SessaoPausadaDoPlayer(
    val filaUris: List<Uri>,
    val ativa: Uri?,
    val posicaoUs: Long,
    val trilhas: Map<String, String>,
    val intervalo: IntervaloDoPlayer?,
    val expiraEmMs: Long,
)

internal object CoordenadorDeHandoff {
    private val registro = RegistroDeHandoff()
    private var pendente: EnvelopeDeHandoff? = null
    private var pausada: SessaoPausadaDoPlayer? = null

    @Synchronized
    fun oferecer(
        destino: String,
        uri: Uri,
        nome: String,
        tipoMidia: String,
        posicaoUs: Long = 0L,
        intervalo: IntervaloDoPlayer? = null,
        trilhas: Map<String, String> = emptyMap(),
        velocidade: Double = 1.0,
        semitons: Double = 0.0,
        modoTom: String = "preserve",
    ): EnvelopeDeHandoff {
        val agora = System.currentTimeMillis()
        val handoffId = "handoff-${UUID.randomUUID()}"
        val assetId = "asset-${UUID.randomUUID()}"
        val sessionId = "session-${UUID.randomUUID()}"
        val trilhasLimpas = ArmazenamentoDeSessaoDoPlayer.sanitizarTrilhas(trilhas)
        val trilhasJson = JSONObject().apply { trilhasLimpas.forEach { (k, v) -> put(k, v) } }
        val intervaloValido = intervalo?.takeIf { it.valido }
        val contrato = JSONObject()
            .put("schema", ContratoDeHandoff.ESQUEMA)
            .put("handoff_id", handoffId)
            .put("asset_id", assetId)
            .put("source_kind", "content-uri")
            .put("media_kind", if (tipoMidia in setOf("audio", "video", "image", "document", "text")) tipoMidia else "document")
            .put("target", destino)
            .put("position_us", posicaoUs.coerceAtLeast(0L))
            .put(
                "selection",
                intervaloValido?.let { JSONObject().put("start_us", it.inicioUs).put("end_us", it.fimUs) } ?: JSONObject.NULL,
            )
            .put("tracks", trilhasJson)
            .put(
                "preview_settings",
                JSONObject()
                    .put("tempo", velocidade.coerceIn(0.25, 4.0))
                    .put("pitch_semitones", semitons.coerceIn(-12.0, 12.0))
                    .put("pitch_mode", if (modoTom in setOf("preserve", "follow", "independent")) modoTom else "preserve"),
            )
            .put("apply_preview_settings", false)
            .put("subtitle_asset_ids", JSONArray())
            .put("return_session_id", sessionId)
            .put("expires_at_ms", agora + 60_000L)
        val resposta = registro.oferecer(contrato, agora)
        resposta.optJSONObject("error")?.let { throw ErroDeHandoff(it.optString("code", "InvalidHandoff")) }
        val envelope = EnvelopeDeHandoff(
            handoffId,
            uri,
            nome,
            destino,
            contrato.getString("media_kind"),
            posicaoUs.coerceAtLeast(0L),
            intervaloValido,
            trilhasLimpas,
            resposta.getJSONObject("handoff"),
        )
        pendente = envelope
        return envelope
    }

    @Synchronized
    fun oferecerRetornoAoPlayer(uri: Uri, nome: String, tipoMidia: String = ArmazenamentoDeSessaoDoPlayer.inferirTipoMidia(nome)): EnvelopeDeHandoff =
        oferecer("player", uri, nome, if (tipoMidia == "unknown") "document" else tipoMidia)

    @Synchronized
    fun consumir(destino: String): EnvelopeDeHandoff? {
        val atual = pendente ?: return null
        if (atual.destino != destino) return null
        val resposta = registro.consumir(atual.handoffId, destino, System.currentTimeMillis())
        val erro = resposta.optJSONObject("error")?.optString("code")
        if (erro != null) {
            if (erro != "PermissionDenied") pendente = null
            return null
        }
        pendente = null
        return atual
    }

    @Synchronized
    fun revogarPendente(): Boolean {
        val atual = pendente ?: return false
        val resposta = registro.revogar(atual.handoffId, System.currentTimeMillis())
        pendente = null
        return resposta.optJSONObject("error") == null
    }

    @Synchronized
    fun lembrarSessao(fila: List<Uri>, ativa: Uri?, posicaoUs: Long, trilhas: Map<String, String>, intervalo: IntervaloDoPlayer?) {
        val lista = fila.distinct().take(200).let { if (ativa != null && ativa !in it) it + ativa else it }
        pausada = SessaoPausadaDoPlayer(
            lista,
            ativa,
            posicaoUs.coerceAtLeast(0L),
            ArmazenamentoDeSessaoDoPlayer.sanitizarTrilhas(trilhas),
            intervalo?.takeIf { it.valido },
            System.currentTimeMillis() + 30L * 60_000L,
        )
    }

    @Synchronized
    fun retomarSessao(): SessaoPausadaDoPlayer? {
        val atual = pausada
        pausada = null
        return atual?.takeIf { it.expiraEmMs > System.currentTimeMillis() }
    }
}
