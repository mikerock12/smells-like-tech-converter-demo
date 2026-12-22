package br.com.smellsliketech.converter.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessorChain
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicLong

internal data class EfeitosDoPlayer(val rota: Int = 0, val largura: Float = 1f, val compressor: Float = 0f,
    val crossfeed: Float = 0f, val ganho: Float = 0f, val balanco: Float = 0f, val ativo: Boolean = true,
    val medir: Boolean = true, val bandas: List<Float> = List(10) { 0f }, val centro: Float = 1f, val lfe: Float = 0f,
    val normalizar: Boolean = false, val fadeIn: Float = 0f, val fadeOut: Float = 0f)

@OptIn(UnstableApi::class)
internal class AudioDoNucleo(contexto: Context, taxa: Int) {
    private val processador = ProcessadorPcmDoPlayer(taxa)
    val player: ExoPlayer = ExoPlayer.Builder(contexto, object : DefaultRenderersFactory(contexto) {
        override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink =
            DefaultAudioSink.Builder(context).setEnableFloatOutput(false).setEnableAudioTrackPlaybackParams(false)
                .setAudioProcessorChain(CadeiaDoPlayer(processador)).build()
    }).setAudioAttributes(AudioAttributes.DEFAULT, false).build()

    var efeitos: EfeitosDoPlayer
        get() = processador.efeitos
        set(valor) { processador.efeitos = valor }
    var visualizar: Boolean
        get() = processador.visualizar
        set(valor) { processador.visualizar = valor }
    fun espectro() = processador.espectro()
    val pico get() = processador.pico
    val rms get() = processador.rms
    val canaisDaFonte get() = processador.canaisDaFonte
    fun posicionarPcm(ms: Long) { processador.posicionar(ms) }
    fun duracaoPcm(ms: Int) { processador.duracao = ms / 1000.0 }
    fun ganhoDaTag(db: Float) { processador.ganhoDaTag = db }
}

@OptIn(UnstableApi::class)
private class CadeiaDoPlayer(private val pcm: ProcessadorPcmDoPlayer) : AudioProcessorChain {
    private val processadores = arrayOf<AudioProcessor>(pcm)
    override fun getAudioProcessors(): Array<AudioProcessor> = processadores
    override fun applyPlaybackParameters(playbackParameters: PlaybackParameters): PlaybackParameters {
        pcm.parametros = playbackParameters
        return playbackParameters
    }
    override fun getMediaDuration(playoutDuration: Long): Long = pcm.parametros.getMediaTimeUsForPlayoutTimeMs(playoutDuration / 1000) +
        ((playoutDuration % 1000) * pcm.parametros.speed).toLong()
    override fun applySkipSilenceEnabled(skipSilenceEnabled: Boolean): Boolean = false
    override fun getSkippedOutputFrameCount(): Long = 0
}

@OptIn(UnstableApi::class)
internal class ProcessadorPcmDoPlayer(private val taxa: Int = 0) : BaseAudioProcessor() {
    private var handle = 0L
    private var aplicado: EfeitosDoPlayer? = null
    private var mistura: EfeitosDoPlayer? = null
    @Volatile var canaisDaFonte = 0
        private set
    private var terminando = false
    private var esgotado = false
    private val destinoPendente = AtomicLong(-1)
    private var posicaoPcm = 0.0
    private var passo = 0.0
    private var ganhoAplicado = 0f
    @Volatile var duracao = 0.0
    @Volatile var ganhoDaTag = 0f
    fun posicionar(ms: Long) { destinoPendente.set(ms.coerceAtLeast(0)) }
    var parametros: PlaybackParameters = PlaybackParameters.DEFAULT

    private val visual = AmostraParaEspectro()
    @Volatile var visualizar = false
    fun espectro(): FloatArray? = if (visualizar) visual.ler() else null

    @Volatile var efeitos = EfeitosDoPlayer()
    @Volatile var pico = 0f
        private set
    @Volatile var rms = 0f
        private set

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT || inputAudioFormat.channelCount !in listOf(1, 2, 3, 4, 5, 6, 8)
            || inputAudioFormat.sampleRate !in 8000..192000) throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        return AudioFormat(if (taxa > 0) taxa else inputAudioFormat.sampleRate, 2, C.ENCODING_PCM_16BIT)
    }

    override fun onFlush() {
        limpar()
        if (inputAudioFormat == AudioFormat.NOT_SET) return
        handle = PlayerNative.audioCreate(inputAudioFormat.sampleRate, taxa, inputAudioFormat.channelCount, parametros.speed, parametros.pitch)
        check(handle != 0L)
        canaisDaFonte = inputAudioFormat.channelCount
        passo = parametros.speed.toDouble() / (if (taxa > 0) taxa else inputAudioFormat.sampleRate)
        val destino = destinoPendente.getAndSet(-1)
        if (destino >= 0) posicaoPcm = destino / 1000.0
        else if (duracao > 0 && posicaoPcm >= duracao - .05) posicaoPcm = 0.0
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining() || handle == 0L) return
        val atual = efeitos
        if (atual !== mistura) {
            PlayerNative.audioMix(handle, if (atual.ativo) atual.centro else 1f, if (atual.ativo) atual.lfe else 0f)
            mistura = atual
        }
        val largura = inputAudioFormat.bytesPerFrame
        val blocos = minOf(2048, inputBuffer.remaining() / largura)
        val usados = PlayerNative.audioPush(handle, inputBuffer, inputBuffer.position(), blocos)
        inputBuffer.position(inputBuffer.position() + usados * largura)
    }

    override fun getOutput(): ByteBuffer {
        if (handle != 0L && !esgotado) {
            val atual = efeitos
            val ganho = (atual.ganho + if (atual.normalizar) ganhoDaTag else 0f).coerceIn(-60f, 12f)
            if (atual !== aplicado || ganho != ganhoAplicado) {
                PlayerNative.audioConfigure(handle, atual.rota, atual.largura, atual.compressor, atual.crossfeed,
                    ganho, atual.balanco, atual.ativo)
                ganhoAplicado = ganho
                if (atual.bandas !== aplicado?.bandas)
                    atual.bandas.forEachIndexed { banda, ganho -> PlayerNative.audioBand(handle, banda, ganho) }
                aplicado = atual
            }
            val output = replaceOutputBuffer(2048 * 4)
            val quadros = PlayerNative.audioRead(handle, output, posicaoPcm, passo, duracao,
                if (atual.ativo) atual.fadeIn.toDouble() else 0.0,
                if (atual.ativo && duracao > 0) atual.fadeOut.toDouble() else 0.0)
            posicaoPcm += quadros * passo
            output.limit(quadros * 4)
            if (visualizar) visual.publicar(output, quadros)
            if (quadros == 0 && terminando) esgotado = true
            if ((atual.medir || visualizar) && quadros > 0) {
                pico = PlayerNative.audioMeters(handle, 0)
                rms = PlayerNative.audioMeters(handle, 1)
            }
        }
        return super.getOutput()
    }

    override fun isEnded() = terminando && esgotado && super.isEnded()

    override fun onQueueEndOfStream() {
        terminando = true
        if (handle != 0L) PlayerNative.audioFinish(handle) else esgotado = true
    }

    override fun onReset() = limpar()

    private fun limpar() {
        if (handle != 0L) PlayerNative.audioDrop(handle)
        handle = 0L
        aplicado = null
        mistura = null
        canaisDaFonte = 0
        terminando = false
        esgotado = false
        pico = 0f
        rms = 0f
    }
}
