package br.com.smellsliketech.converter.player

import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.media.Image
import android.media.ImageReader
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Handler
import android.os.HandlerThread
import java.io.File
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

internal object AvifAnimado {
    private const val MAX_QUADROS = 120
    private const val LIMITE_PIXELS = 32L * 1024 * 1024
    private const val MAX_LADO = 1600f

    fun decodificar(arquivo: File): List<QuadroDaImagem> {
        val mimes = mutableListOf<String>()
        val nomeCodec = escolherDecoderAv1()
        val erroDireto = runCatching {
            return decodificarDireto(arquivo, nomeCodec, mimes)
        }.exceptionOrNull()
        val erroSuperficie = runCatching {
            return decodificarPorSuperficie(arquivo, nomeCodec, mimes)
        }.exceptionOrNull()
        throw IllegalArgumentException(
            "O decodificador AV1 ($nomeCodec) não entregou quadros. " +
                "MIMEs=$mimes; direto=${erroDireto?.message}; superfície=${erroSuperficie?.message}",
            erroDireto ?: erroSuperficie,
        )
    }

    private fun escolherDecoderAv1(): String = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
        .filter { !it.isEncoder && it.supportedTypes.any { tipo -> tipo.equals(MediaFormat.MIMETYPE_VIDEO_AV1, true) } }
        .minByOrNull { info ->
            val nome = info.name.lowercase()
            when {
                "dav1d" in nome || "software" in nome || nome.startsWith("c2.android") || nome.startsWith("omx.google") -> 0
                "qcom" in nome || "exynos" in nome || "mediatek" in nome || "hw" in nome -> 2
                else -> 1
            }
        }?.name ?: error("Este aparelho não oferece decodificação AV1.")

    private fun abrirTrilha(arquivo: File, mimes: MutableList<String>): Pair<MediaExtractor, MediaFormat> {
        val extractor = MediaExtractor()
        extractor.setDataSource(arquivo.absolutePath)
        var trilha = -1
        var formato: MediaFormat? = null
        mimes.clear()
        for (indice in 0 until extractor.trackCount) {
            val candidato = extractor.getTrackFormat(indice)
            val mime = candidato.getString(MediaFormat.KEY_MIME).orEmpty()
            mimes += mime
            if (mime != MediaFormat.MIMETYPE_VIDEO_AV1) continue
            trilha = indice
            formato = candidato
        }
        if (trilha < 0 || formato == null) {
            extractor.release()
            throw IllegalArgumentException("AVIF sem trilha AV1 (trilhas=$mimes).")
        }
        val largura = formato.getInteger(MediaFormat.KEY_WIDTH)
        val altura = formato.getInteger(MediaFormat.KEY_HEIGHT)
        if (largura.toLong() * altura > LIMITE_PIXELS) {
            extractor.release()
            throw IllegalArgumentException("A imagem excede o orçamento de pixels.")
        }
        extractor.selectTrack(trilha)
        return extractor to formato
    }

    private fun decodificarDireto(arquivo: File, nomeCodec: String, mimes: MutableList<String>): List<QuadroDaImagem> {
        val (extractor, formato) = abrirTrilha(arquivo, mimes)
        var codec: MediaCodec? = null
        try {
            formato.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            codec = MediaCodec.createByCodecName(nomeCodec).apply {
                configure(formato, null, null, 0)
                start()
            }
            val info = MediaCodec.BufferInfo()
            val quadros = mutableListOf<QuadroDaImagem>()
            val tempos = mutableListOf<Long>()
            var formatoSaida = formato
            var entradaEncerrada = false
            var saidaEncerrada = false
            var amostrasEnviadas = 0
            var saidasRecebidas = 0
            var imagensNulas = 0
            var iteracoes = 0
            while (!saidaEncerrada && quadros.size < MAX_QUADROS && ++iteracoes < 4096) {
                if (Thread.currentThread().isInterrupted) error("Decodificação AVIF cancelada.")
                if (!entradaEncerrada) {
                    val indice = codec.dequeueInputBuffer(10_000)
                    if (indice >= 0) {
                        val buffer = codec.getInputBuffer(indice)!!
                        val bytes = extractor.readSampleData(buffer, 0)
                        if (bytes < 0) {
                            codec.queueInputBuffer(indice, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            entradaEncerrada = true
                        } else {
                            val tempo = extractor.sampleTime.coerceAtLeast(0L)
                            val flags = if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) {
                                MediaCodec.BUFFER_FLAG_KEY_FRAME
                            } else 0
                            codec.queueInputBuffer(indice, 0, bytes, tempo, flags)
                            amostrasEnviadas++
                            extractor.advance()
                        }
                    }
                }
                when (val indice = codec.dequeueOutputBuffer(info, 10_000)) {
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> formatoSaida = codec.outputFormat
                    MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                    else -> if (indice >= 0) {
                        val fim = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                        if (!config && (info.size > 0 || !fim)) {
                            saidasRecebidas++
                            val imagem = codec.getOutputImage(indice)
                            if (imagem != null) {
                                imagem.use {
                                    val faixaCompleta = formatoSaida.containsKey(MediaFormat.KEY_COLOR_RANGE) &&
                                        formatoSaida.getInteger(MediaFormat.KEY_COLOR_RANGE) == MediaFormat.COLOR_RANGE_FULL
                                    quadros += QuadroDaImagem(escalar(paraBitmap(it, faixaCompleta)), 0)
                                    tempos += info.presentationTimeUs
                                }
                            } else {
                                imagensNulas++
                            }
                        }
                        codec.releaseOutputBuffer(indice, false)
                        if (fim) saidaEncerrada = true
                    }
                }
            }
            require(quadros.isNotEmpty()) {
                "Sem quadros diretos (amostras=$amostrasEnviadas, saídas=$saidasRecebidas, imagensNulas=$imagensNulas, iter=$iteracoes)."
            }
            return finalizarDurations(quadros, tempos, formato)
        } finally {
            runCatching { codec?.stop() }
            codec?.release()
            extractor.release()
        }
    }

    private fun decodificarPorSuperficie(arquivo: File, nomeCodec: String, mimes: MutableList<String>): List<QuadroDaImagem> {
        val (extractor, formato) = abrirTrilha(arquivo, mimes)
        val largura = formato.getInteger(MediaFormat.KEY_WIDTH)
        val altura = formato.getInteger(MediaFormat.KEY_HEIGHT)
        var codec: MediaCodec? = null
        var reader: ImageReader? = null
        val thread = HandlerThread("slt-avif-reader").apply { start() }
        try {
            val disponiveis = Semaphore(0)
            reader = ImageReader.newInstance(largura, altura, ImageFormat.YUV_420_888, 4).apply {
                setOnImageAvailableListener({ disponiveis.release() }, Handler(thread.looper))
            }
            codec = MediaCodec.createByCodecName(nomeCodec).apply {
                configure(formato, reader.surface, null, 0)
                start()
            }
            val info = MediaCodec.BufferInfo()
            val quadros = mutableListOf<QuadroDaImagem>()
            val tempos = mutableListOf<Long>()
            var formatoSaida = formato
            var entradaEncerrada = false
            var saidaEncerrada = false
            var amostrasEnviadas = 0
            var saidasRecebidas = 0
            var iteracoes = 0
            while (!saidaEncerrada && quadros.size < MAX_QUADROS && ++iteracoes < 4096) {
                if (Thread.currentThread().isInterrupted) error("Decodificação AVIF cancelada.")
                if (!entradaEncerrada) {
                    val indice = codec.dequeueInputBuffer(10_000)
                    if (indice >= 0) {
                        val buffer = codec.getInputBuffer(indice)!!
                        val bytes = extractor.readSampleData(buffer, 0)
                        if (bytes < 0) {
                            codec.queueInputBuffer(indice, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            entradaEncerrada = true
                        } else {
                            val tempo = extractor.sampleTime.coerceAtLeast(0L)
                            val flags = if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) {
                                MediaCodec.BUFFER_FLAG_KEY_FRAME
                            } else 0
                            codec.queueInputBuffer(indice, 0, bytes, tempo, flags)
                            amostrasEnviadas++
                            extractor.advance()
                        }
                    }
                }
                when (val indice = codec.dequeueOutputBuffer(info, 10_000)) {
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> formatoSaida = codec.outputFormat
                    MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                    else -> if (indice >= 0) {
                        val fim = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                        val renderizar = !config && (info.size > 0 || !fim)
                        codec.releaseOutputBuffer(indice, renderizar)
                        if (renderizar) {
                            saidasRecebidas++
                            if (disponiveis.tryAcquire(2, TimeUnit.SECONDS)) {
                                reader.acquireNextImage()?.use { imagem ->
                                    val faixaCompleta = formatoSaida.containsKey(MediaFormat.KEY_COLOR_RANGE) &&
                                        formatoSaida.getInteger(MediaFormat.KEY_COLOR_RANGE) == MediaFormat.COLOR_RANGE_FULL
                                    quadros += QuadroDaImagem(escalar(paraBitmap(imagem, faixaCompleta)), 0)
                                    tempos += info.presentationTimeUs
                                }
                            }
                        }
                        if (fim) saidaEncerrada = true
                    }
                }
            }
            require(quadros.isNotEmpty()) {
                "Sem quadros na superfície (amostras=$amostrasEnviadas, saídas=$saidasRecebidas, iter=$iteracoes)."
            }
            return finalizarDurations(quadros, tempos, formato)
        } finally {
            runCatching { codec?.stop() }
            codec?.release()
            reader?.close()
            thread.quitSafely()
            extractor.release()
        }
    }

    private fun finalizarDurations(quadros: List<QuadroDaImagem>, tempos: List<Long>, formato: MediaFormat): List<QuadroDaImagem> {
        if (quadros.size <= 1) return quadros.map { it.copy(duracaoMs = 0) }
        val duracaoTotal = if (formato.containsKey(MediaFormat.KEY_DURATION)) formato.getLong(MediaFormat.KEY_DURATION) else 0L
        var ultimaValida = 100
        return quadros.mapIndexed { indice, quadro ->
            val proximo = tempos.getOrNull(indice + 1)
            val ms = when {
                proximo != null && proximo > tempos[indice] -> ((proximo - tempos[indice]) / 1000L).toInt().coerceAtLeast(1)
                proximo == null && duracaoTotal > tempos[indice] -> ((duracaoTotal - tempos[indice]) / 1000L).toInt().coerceAtLeast(1)
                else -> ultimaValida
            }
            ultimaValida = ms
            quadro.copy(duracaoMs = ms)
        }
    }

    private fun escalar(bitmap: Bitmap): Bitmap {
        val escala = (MAX_LADO / maxOf(bitmap.width, bitmap.height)).coerceAtMost(1f)
        if (escala >= 1f) return bitmap
        val escalado = Bitmap.createScaledBitmap(
            bitmap,
            (bitmap.width * escala).toInt().coerceAtLeast(1),
            (bitmap.height * escala).toInt().coerceAtLeast(1),
            true,
        )
        if (escalado !== bitmap) bitmap.recycle()
        return escalado
    }

    private fun paraBitmap(imagem: Image, faixaCompleta: Boolean): Bitmap {
        val recorte = imagem.cropRect
        val largura = recorte.width().coerceAtLeast(1)
        val altura = recorte.height().coerceAtLeast(1)
        val pixels = IntArray(largura * altura)
        val planos = imagem.planes
        val bufY = planos[0].buffer.duplicate()
        val bufU = planos[1].buffer.duplicate()
        val bufV = planos[2].buffer.duplicate()
        val strideY = planos[0].rowStride
        val pixelY = planos[0].pixelStride
        val strideU = planos[1].rowStride
        val pixelU = planos[1].pixelStride
        val strideV = planos[2].rowStride
        val pixelV = planos[2].pixelStride
        val left = recorte.left
        val top = recorte.top
        for (y in 0 until altura) {
            val linhaY = (top + y) * strideY
            val cy = (top + y) shr 1
            val linhaU = cy * strideU
            val linhaV = cy * strideV
            val base = y * largura
            for (x in 0 until largura) {
                val cx = (left + x) shr 1
                val yVal = bufY.get(linhaY + (left + x) * pixelY).toInt() and 0xFF
                val uVal = (bufU.get(linhaU + cx * pixelU).toInt() and 0xFF) - 128
                val vVal = (bufV.get(linhaV + cx * pixelV).toInt() and 0xFF) - 128
                val r: Int
                val g: Int
                val b: Int
                if (faixaCompleta) {
                    r = (yVal + 1.402f * vVal).roundToInt().coerceIn(0, 255)
                    g = (yVal - 0.344136f * uVal - 0.714136f * vVal).roundToInt().coerceIn(0, 255)
                    b = (yVal + 1.772f * uVal).roundToInt().coerceIn(0, 255)
                } else {
                    val c = (yVal - 16).coerceAtLeast(0)
                    r = ((298 * c + 409 * vVal + 128) shr 8).coerceIn(0, 255)
                    g = ((298 * c - 100 * uVal - 208 * vVal + 128) shr 8).coerceIn(0, 255)
                    b = ((298 * c + 516 * uVal + 128) shr 8).coerceIn(0, 255)
                }
                pixels[base + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return Bitmap.createBitmap(pixels, largura, altura, Bitmap.Config.ARGB_8888)
    }
}
