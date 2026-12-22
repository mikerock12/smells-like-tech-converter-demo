package br.com.smellsliketech.converter.player

import androidx.annotation.Keep

@Keep
internal object PlayerNative {
    const val probeLimit = 65536
    init { System.loadLibrary("slt_player") }
    @JvmStatic external fun probe(bytes: ByteArray, complete: Boolean): Int
    @JvmStatic external fun audioCreate(rate: Int, outputRate: Int, channels: Int, speed: Float, pitch: Float): Long
    @JvmStatic external fun audioPush(handle: Long, buffer: java.nio.ByteBuffer, offset: Int, frames: Int): Int
    @JvmStatic external fun audioRead(handle: Long, buffer: java.nio.ByteBuffer, position: Double, step: Double,
        duration: Double, fadeIn: Double, fadeOut: Double): Int
    @JvmStatic external fun audioTagGain(bytes: ByteArray): Float
    @JvmStatic external fun audioConfigure(handle: Long, route: Int, width: Float, compressor: Float,
        crossfeed: Float, gain: Float, balance: Float, enabled: Boolean)
    @JvmStatic external fun audioMix(handle: Long, center: Float, lfe: Float)
    @JvmStatic external fun audioBand(handle: Long, band: Int, gain: Float)
    @JvmStatic external fun audioSpectrum(buffer: java.nio.ByteBuffer): FloatArray?
    @JvmStatic external fun audioMeters(handle: Long, meter: Int): Float
    @JvmStatic external fun audioFinish(handle: Long)
    @JvmStatic external fun audioDrop(handle: Long)
    @JvmStatic external fun readChapters(bytes: ByteArray, matroska: Boolean): ByteArray?
    @JvmStatic external fun documentPreview(bytes: ByteArray): String?
    @JvmStatic external fun legacyDecode(encoding: Int, bytes: ByteArray): String?
    @JvmStatic external fun legacyEncode(encoding: Int, text: String): ByteArray?
    @JvmStatic external fun textTool(op: Int, text: ByteArray, arg: ByteArray): ByteArray?
    @JvmStatic external fun sessionCreate(): Long
    @JvmStatic external fun sessionCommand(handle: Long, operation: Int, generation: Long, value: Long): Long
    @JvmStatic external fun sessionDestroy(handle: Long)
    @JvmStatic external fun protocolCreate(): Long
    @JvmStatic external fun protocolExecute(handle: Long, request: String): String?
    @JvmStatic external fun protocolCapabilities(platform: Int, backend: Int): String?
    @JvmStatic external fun protocolDestroy(handle: Long)
}

internal enum class ComandoDeSessao(val codigo: Int) {
    ABRIR(1), FECHAR(2), PRONTO(3), REPRODUZINDO(4), PAUSADO(5), BUFFER(6), RELOGIO(7),
    FIM(8), FALHOU(9), BUSCAR(10), BUSCOU(11), SEEK_REJEITADO(12), SEEK_EXPIRADO(13), ESTADO(14), POSICAO(15),
}

/** O handle fica no serviço. Todos os comandos chegam pelo looper principal. */
internal class TransporteDoPlayer : AutoCloseable {
    private var handle = PlayerNative.sessionCreate()
    fun comando(op: ComandoDeSessao, geracao: Long, valor: Long = 0) =
        if (handle == 0L) -1L else PlayerNative.sessionCommand(handle, op.codigo, geracao, valor)

    override fun close() {
        val ativo = handle
        handle = 0
        if (ativo != 0L) PlayerNative.sessionDestroy(ativo)
    }
}
