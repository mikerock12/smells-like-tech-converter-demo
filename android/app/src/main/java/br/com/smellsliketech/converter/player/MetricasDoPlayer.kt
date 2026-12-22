package br.com.smellsliketech.converter.player

import android.os.SystemClock
import org.json.JSONObject

/** Métricas somente na memória do aparelho, exportadas por comando explícito. */
internal class MetricasDoPlayer(private val relogio: () -> Long = { SystemClock.elapsedRealtimeNanos() / 1_000 }) {
    private var abrindo: Long? = null
    private var buscando: Long? = null
    var aberturaUs: Long? = null
    var buscaUs: Long? = null
    var quadrosPerdidos = 0L
    var bytesDeBuffer = 0L
    var memoriaEstimada = 0L

    fun iniciarAbertura() {
        abrindo = relogio()
        aberturaUs = null
        quadrosPerdidos = 0
        bytesDeBuffer = 0
        memoriaEstimada = 0
    }

    fun concluirAbertura() {
        abrindo?.let { aberturaUs = relogio() - it }
        abrindo = null
    }

    fun iniciarBusca() { buscando = relogio() }
    fun concluirBusca() {
        buscando?.let { buscaUs = relogio() - it }
        buscando = null
    }

    fun atualizar(quadros: Long, buffer: Long, memoria: Long) {
        require(quadros >= 0 && buffer >= 0 && memoria >= 0)
        quadrosPerdidos = quadros
        bytesDeBuffer = buffer
        memoriaEstimada = memoria
    }

    fun diagnostico() = JSONObject()
        .put("schema", "slt.player.diagnostics.v1")
        .put("metrics", JSONObject()
            .put("open_us", aberturaUs?.let(JSONObject::wrap) ?: JSONObject.NULL)
            .put("last_seek_us", buscaUs?.let(JSONObject::wrap) ?: JSONObject.NULL)
            .put("dropped_frames", quadrosPerdidos)
            .put("buffered_bytes", bytesDeBuffer)
            .put("estimated_memory_bytes", memoriaEstimada))
        .put("note", "Métricas locais; sem nome, caminho, URL, conteúdo ou telemetria.")
        .toString()
}
