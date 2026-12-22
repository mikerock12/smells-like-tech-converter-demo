package br.com.smellsliketech.converter.conversao

import android.content.Context
import android.graphics.Bitmap
import com.awxkee.jxlcoder.JxlAnimatedEncoder
import com.awxkee.jxlcoder.JxlAnimatedImage
import com.awxkee.jxlcoder.JxlChannelsConfiguration
import com.awxkee.jxlcoder.JxlCoder
import com.awxkee.jxlcoder.JxlCompressionOption
import com.awxkee.jxlcoder.JxlDecodingSpeed
import com.awxkee.jxlcoder.JxlEffort
import com.awxkee.jxlcoder.JxlEncodingDataPixelFormat
import com.awxkee.jxlcoder.JxlResizeFilter
import com.awxkee.jxlcoder.PreferredColorConfig
import com.awxkee.jxlcoder.ScaleMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream

/**
 * JPEG XL no celular, pelo jxl-coder 2.6 (libjxl): estático em 8 ou 16 bits (RGBA_F16, que
 * também guarda HDR), perfis do plano (PerfisJxl), JPEG reversível (o JPEG inteiro dentro do
 * JXL, de volta byte a byte) e animação (GIF → JXL e JXL animado → GIF pelo FFmpeg).
 */
internal object JpegXl {
    private const val MAX_BYTES = 64 * 1024 * 1024
    private const val MAX_PIXELS = 16L * 1024 * 1024
    private val caixa = byteArrayOf(0, 0, 0, 12, 74, 88, 76, 32, 13, 10, -121, 10)

    fun ehJxl(b: ByteArray) = (b.size >= 2 && b[0] == (-1).toByte() && b[1] == 10.toByte()) ||
        (b.size >= caixa.size && b.copyOfRange(0, caixa.size).contentEquals(caixa))
    private fun ehJpeg(b: ByteArray) = b.size >= 3 && b[0] == (-1).toByte() && b[1] == (-40).toByte() && b[2] == (-1).toByte()
    private fun ehGif(b: ByteArray) = b.size >= 4 && b[0] == 'G'.code.toByte() && b[1] == 'I'.code.toByte() && b[2] == 'F'.code.toByte() && b[3] == '8'.code.toByte()

    /** O arquivo inteiro na memória (até 64 MiB), ou nulo quando nem começa como [aceita]. */
    private fun ler(context: Context, entrada: Entrada, aceita: (ByteArray) -> Boolean): ByteArray? =
        context.contentResolver.openInputStream(entrada.uri)?.buffered()?.use { fluxo ->
            fluxo.mark(caixa.size)
            val inicio = ByteArray(caixa.size)
            var lidos = 0
            while (lidos < inicio.size) {
                val n = fluxo.read(inicio, lidos, inicio.size - lidos)
                if (n <= 0) break
                lidos += n
            }
            if (!aceita(inicio.copyOf(lidos))) return null
            if (entrada.bytes > MAX_BYTES) throw ErroDeConversao("O arquivo excede o limite de 64 MiB.")
            fluxo.reset()
            val memoria = ByteArrayOutputStream()
            val bloco = ByteArray(32768)
            while (true) {
                val n = fluxo.read(bloco)
                if (n < 0) break
                if (memoria.size() + n > MAX_BYTES) throw ErroDeConversao("O arquivo excede o limite de 64 MiB.")
                memoria.write(bloco, 0, n)
            }
            memoria.toByteArray()
        }

    /** JXL → Bitmap (primeiro quadro), em 8 bits ou em RGBA_F16 (16 bits por canal, HDR). */
    fun abrir(context: Context, entrada: Entrada, dezesseisBits: Boolean = false): Bitmap? {
        val dados = ler(context, entrada, ::ehJxl) ?: return null
        val tamanho = JxlCoder.getSize(dados) ?: throw ErroDeConversao("Cabeçalho JPEG XL inválido.")
        conferir(tamanho.width, tamanho.height)
        return JxlCoder.decode(dados, if (dezesseisBits) PreferredColorConfig.RGBA_F16 else PreferredColorConfig.RGBA_8888)
    }

    private fun esforco(e: Int): JxlEffort = JxlEffort.entries[(e.coerceIn(1, 9) - 1).coerceIn(0, JxlEffort.entries.size - 1)]

    /** Bitmap → JXL com o perfil (distância → qualidade, a conta da libjxl), o esforço e a profundidade do Bitmap. */
    fun gravar(imagem: Bitmap, parametros: PerfisJxl.Parametros, destino: OutputStream) {
        conferir(imagem.width, imagem.height)
        val dados = JxlCoder.encode(imagem, channelsConfiguration = JxlChannelsConfiguration.RGBA,
            compressionOption = if (parametros.semPerdas) JxlCompressionOption.LOSSLESS else JxlCompressionOption.LOSSY,
            effort = esforco(parametros.esforco),
            quality = if (parametros.semPerdas) 100 else floor(parametros.qualidade).coerceIn(1, 99),
            decodingSpeed = JxlDecodingSpeed.SLOWEST)
        val tamanho = if (ehJxl(dados)) JxlCoder.getSize(dados) else null
        if (tamanho == null || tamanho.width != imagem.width || tamanho.height != imagem.height) {
            throw ErroDeConversao("O codificador não gerou uma imagem JPEG XL válida. Tente reduzir a resolução.")
        }
        destino.write(dados)
    }

    private fun floor(v: Double) = kotlin.math.floor(v + 0.5).toInt()

    fun gravar(imagem: Bitmap, qualidade: Int, destino: OutputStream) = gravar(imagem, PerfisJxl.parametros(null, qualidade.toDouble()), destino)

    /**
     * Os caminhos que não passam pelos pixels, quando cabem: JPEG reversível, JXL feito de JPEG
     * → o JPEG original e GIF → JXL (animado ou não). Nulo: segue pela conversão comum.
     */
    fun semPixels(context: Context, entrada: Entrada, opcoes: Opcoes): ByteArray? {
        val semMudanca = opcoes.graus == 0 && !opcoes.espelharHorizontal && !opcoes.espelharVertical &&
            opcoes.proporcao == Proporcao.ORIGINAL && opcoes.larguraMaxima == 0
        if (opcoes.formato == "jxl" && opcoes.perfilJxl == PerfisJxl.JPEG_REVERSIVEL) {
            val jpeg = ler(context, entrada, ::ehJpeg) ?: throw ErroDeConversao("O JPEG reversível só aceita JPEG na entrada.")
            if (!semMudanca) throw ErroDeConversao("O JPEG reversível guarda o JPEG como está: tire as mudanças de tamanho, proporção, giro e espelho.")
            return JxlCoder.Convenience.construct(jpeg)
        }
        if (!semMudanca) return null
        if (opcoes.formato == "jpg" && opcoes.reconstruirJpeg) {
            val jxl = ler(context, entrada, ::ehJxl) ?: return null
            // Sem os dados de reconstrução, a libjxl recusa: aí o JPEG sai dos pixels, como sempre.
            return runCatching { JxlCoder.Convenience.reconstructJPEG(jxl) }.getOrNull()
        }
        if (opcoes.formato == "jxl") {
            val gif = ler(context, entrada, ::ehGif) ?: return null
            val p = PerfisJxl.parametros(opcoes.perfilJxl, opcoes.qualidade.toDouble(), opcoes.esforcoJxl, opcoes.profundidadeJxl)
            // O gif2JXL da jxl-coder 2.6 aborta o processo com qualidade 100 (AnimatedEncoderError no
            // construtor): sem perdas, os quadros vão um a um para o codificador animado LOSSLESS.
            if (p.semPerdas) return gifSemPerdas(gif, p.esforco)
            return JxlCoder.Convenience.gif2JXL(gif, floor(p.qualidade).coerceIn(1, 99), esforco(p.esforco), JxlDecodingSpeed.SLOWEST)
        }
        return null
    }

    /** GIF → JXL animado sem perdas: cada quadro composto, com a duração e as repetições do GIF. */
    fun gifSemPerdas(gif: ByteArray, esforco: Int): ByteArray {
        val leitor = LeitorDeGif(gif, MAX_PIXELS)
        var codificador: JxlAnimatedEncoder? = null
        var quadro: Bitmap? = null
        try {
            leitor.ler { tela, ms ->
                val w = leitor.largura
                val h = leitor.altura
                val c = codificador ?: JxlAnimatedEncoder(w, h, leitor.repeticoes, JxlChannelsConfiguration.RGBA, JxlCompressionOption.LOSSLESS,
                    esforco.coerceIn(1, 9), 100, JxlDecodingSpeed.SLOWEST, JxlEncodingDataPixelFormat.UNSIGNED_8).also { codificador = it }
                val b = quadro ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { quadro = it }
                b.setPixels(tela, 0, w, 0, 0, w, h)
                c.addFrame(b, ms)
            }
            return codificador!!.encode()
        } finally {
            codificador?.close()
            quadro?.recycle()
        }
    }

    /** JXL animado → GIF: os quadros com os tempos de cada um, pelo FFmpeg (paleta por quadro). Nulo se não for animado. */
    suspend fun animadoParaGif(context: Context, entrada: Entrada, destino: File): Boolean {
        val dados = ler(context, entrada, ::ehJxl) ?: return false
        JxlAnimatedImage(dados, PreferredColorConfig.RGBA_8888, ScaleMode.FIT, JxlResizeFilter.CATMULL_ROM).use { animacao ->
            val quadros = animacao.numberOfFrames
            if (quadros <= 1) return false
            conferir(animacao.getWidth(), animacao.getHeight())
            val pasta = File(context.cacheDir, "jxl-quadros-${System.nanoTime()}").apply { mkdirs() }
            try {
                val lista = StringBuilder("ffconcat version 1.0\n")
                for (i in 0 until quadros) {
                    val png = File(pasta, "q%05d.png".format(i))
                    animacao.getFrame(i, animacao.getWidth(), animacao.getHeight()).let { quadro ->
                        png.outputStream().use { quadro.compress(Bitmap.CompressFormat.PNG, 100, it) }
                        quadro.recycle()
                    }
                    lista.append("file '${png.name}'\nduration ${animacao.getFrameDuration(i).coerceAtLeast(10) / 1000.0}\n")
                }
                // O último quadro precisa aparecer de novo para a duração dele valer no concat.
                lista.append("file 'q%05d.png'\n".format(quadros - 1))
                val roteiro = File(pasta, "quadros.txt").apply { writeText(lista.toString()) }
                val repeticoes = animacao.loopsCount
                br.com.smellsliketech.converter.conversao.ffmpeg.Ffmpeg.executar(context, listOf("-hide_banner", "-nostdin", "-v", "error", "-y",
                    "-f", "concat", "-safe", "0", "-i", roteiro.absolutePath,
                    "-filter_complex", "split[a][b];[a]palettegen=reserve_transparent=1[p];[b][p]paletteuse",
                    "-loop", if (repeticoes <= 0) "0" else "${repeticoes - 1}", destino.absolutePath), null)
            } finally {
                pasta.deleteRecursively()
            }
        }
        return true
    }

    private fun conferir(largura: Int, altura: Int) {
        if (largura <= 0 || altura <= 0 || largura.toLong() * altura > MAX_PIXELS)
            throw ErroDeConversao("O limite de JPEG XL no celular é de 16 megapixels.")
    }
}
