package br.com.smellsliketech.converter.player

import android.graphics.Bitmap
import android.graphics.Color
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

internal data class CabecalhoJxl(
    val largura: Int,
    val altura: Int,
    val profundidade: Int,
    val hdr: Boolean,
    val animado: Boolean,
    val orientacao: Int?,
    val tonsDeCinza: Boolean,
    val alfa: Boolean = false,
)

internal object MetadadosJxl {
    private class Bits(private val bytes: ByteArray) {
        var posicao = 16
        fun ler(quantidade: Int): Long {
            require(posicao + quantidade <= bytes.size * 8) { "JPEG XL truncado" }
            var valor = 0L
            repeat(quantidade) {
                valor += ((bytes[posicao / 8].toInt() shr (posicao % 8)) and 1).toLong() shl it
                posicao++
            }
            return valor
        }
        fun dimensoes(): Pair<Int, Int> {
            val pequeno = ler(1) == 1L
            fun lado(): Int = if (pequeno) (ler(5).toInt() + 1) * 8 else 1 + ler(intArrayOf(9, 13, 18, 30)[ler(2).toInt()]).toInt()
            val altura = lado()
            val razao = ler(3).toInt()
            val proporcoes = arrayOf(1 to 1, 1 to 1, 6 to 5, 4 to 3, 3 to 2, 16 to 9, 5 to 4, 2 to 1)
            val (n, d) = proporcoes[razao]
            return (if (razao == 0) lado() else altura * n / d) to altura
        }
        fun u32(direto0: Int, direto1: Int, bits2: Int, offset2: Int, bits3: Int, offset3: Int): Int = when (val seletor = ler(2).toInt()) {
            0 -> direto0
            1 -> direto1
            2 -> ler(bits2).toInt() + offset2
            else -> ler(bits3).toInt() + offset3
        }
        fun enumerado(): Int = u32(0, 1, 4, 2, 6, 18)
        fun profundidade() {
            val flutuante = ler(1) == 1L
            if (flutuante) {
                when (ler(2).toInt()) {
                    0 -> 32
                    1 -> 16
                    2 -> 24
                    else -> 1 + ler(6).toInt()
                }
                ler(4)
            } else u32(8, 10, 6, 1, 6, 1)
        }
        fun customxy() {
            when (ler(2).toInt()) {
                0 -> ler(19)
                1 -> ler(19) + 524288
                2 -> ler(20) + 1048576
                else -> ler(21) + 2097152
            }
        }
        fun canalExtra(): Boolean {
            if (ler(1) == 1L) return true
            val tipo = enumerado()
            profundidade()
            u32(0, 3, 3, 4, 3, 1)
            val nome = u32(0, 0, 4, 1, 8, 16)
            ler(nome * 8)
            if (tipo == 0) ler(1)
            if (tipo == 2) ler(128)
            if (tipo == 5) u32(1, 0, 2, 0, 4, 3)
            return tipo == 0
        }
        fun corEAlfa(): Pair<Boolean, Boolean> {
            ler(1)
            val extras = u32(0, 1, 4, 2, 12, 1)
            require(extras in 0..16)
            var alfa = false
            repeat(extras) { if (canalExtra()) alfa = true }
            ler(1)
            if (ler(1) == 1L) return false to alfa
            ler(1)
            val espaco = enumerado()
            if (espaco != 2) {
                val branco = enumerado()
                if (branco == 1) repeat(2) { customxy() }
            }
            if (espaco == 0 || espaco == 3) {
                val primarias = enumerado()
                if (primarias == 1) repeat(6) { customxy() }
            }
            if (espaco != 2) {
                if (ler(1) == 1L) ler(24) else enumerado()
                enumerado()
            }
            return (espaco == 1) to alfa
        }
    }

    private fun codestream(bytes: ByteArray): ByteArray {
        if (bytes[0] == 0xff.toByte() && bytes[1] == 10.toByte()) return bytes
        require(bytes.size >= 12 && bytes.copyOfRange(4, 8).toString(Charsets.US_ASCII) == "JXL ")
        var posicao = 12
        while (posicao + 8 <= bytes.size) {
            val tamanho = java.nio.ByteBuffer.wrap(bytes, posicao, 4).int
            val tipo = bytes.copyOfRange(posicao + 4, posicao + 8).toString(Charsets.US_ASCII)
            val inicio = posicao + 8
            require(tamanho >= 8 && posicao + tamanho <= bytes.size) { "Contêiner JPEG XL truncado" }
            if (tipo == "jxlc") return bytes.copyOfRange(inicio, posicao + tamanho)
            if (tipo == "jxlp") return bytes.copyOfRange(inicio + 4, posicao + tamanho)
            posicao += tamanho
        }
        throw IllegalArgumentException("JPEG XL sem codestream")
    }

    fun ler(bytes: ByteArray): CabecalhoJxl {
        val bits = Bits(codestream(bytes))
        val (largura, altura) = bits.dimensoes()
        if (bits.ler(1) == 1L) return CabecalhoJxl(largura, altura, 8, false, false, null, false)
        var orientacao: Int? = null
        var animado = false
        if (bits.ler(1) == 1L) {
            orientacao = bits.ler(3).toInt()
            if (bits.ler(1) == 1L) bits.dimensoes()
            if (bits.ler(1) == 1L) {
                // PreviewHeader: raríssimo, mas pulamos conforme ISO/IEC 18181-1.
                val div8 = bits.ler(1) == 1L
                fun ladoPrevia() = if (div8) bits.u32(16, 32, 5, 1, 9, 33) else bits.u32(1, 65, 8, 321, 12, 4096)
                ladoPrevia()
                if (bits.ler(3) == 0L) ladoPrevia()
            }
            animado = bits.ler(1) == 1L
            if (animado) {
                bits.u32(100, 1000, 10, 1, 30, 1)
                bits.u32(1, 1001, 8, 1, 10, 1)
                when (bits.ler(2).toInt()) {
                    0 -> Unit
                    1 -> bits.ler(3)
                    2 -> bits.ler(16)
                    else -> bits.ler(32)
                }
                bits.ler(1)
            }
        }
        val hdr = bits.ler(1) == 1L

        val classe = bits.ler(2).toInt()
        val profundidade = if (hdr) {
            when (classe) { 0 -> 32; 1 -> 16; 2 -> 24; else -> 1 + bits.ler(6).toInt() }
            bits.ler(4)
            32
        } else if (classe == 3) 1 + bits.ler(6).toInt() else intArrayOf(8, 10, 12)[classe]
        val (cinza, alfa) = bits.corEAlfa()
        return CabecalhoJxl(largura, altura, if (hdr) 32 else profundidade, hdr, animado, orientacao, cinza, alfa)
    }
}

internal object PreviaRaw {
    fun criar(bytes: ByteArray): ByteArray {
        require(bytes.size >= 8)
        val little = bytes[0].toInt() == 73 && bytes[1].toInt() == 73
        val copia = bytes.copyOf()
        val buffer = ByteBuffer.wrap(copia).order(if (little) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN)
        require(buffer.getShort(2).toInt() == 42) { "RAW sem prévia TIFF" }
        val ifd = buffer.getInt(4)
        require(ifd >= 8 && ifd + 2 <= copia.size) { "IFD RAW inválido" }
        val quantidade = buffer.getShort(ifd).toInt() and 0xffff
        require(quantidade in 1..512)
        val proximo = ifd + 2 + quantidade * 12
        require(proximo + 4 <= copia.size) { "IFD RAW truncado" }
        var encontrada = false
        repeat(quantidade) { indice ->
            val entrada = ifd + 2 + indice * 12
            val tag = buffer.getShort(entrada).toInt() and 0xffff
            if (tag >= 50700) encontrada = true
        }
        require(encontrada) { "O RAW não tem prévia DNG identificável" }
        // Isola apenas a primeira IFD (prévia RGB), preservando todas as tags válidas sem sobrescrever o original.
        buffer.putInt(proximo, 0)
        return copia
    }
}

internal object TiffMultiplas {
    fun separar(bytes: ByteArray): List<ByteArray> {
        require(bytes.size >= 8)
        val little = bytes[0].toInt() == 73 && bytes[1].toInt() == 73
        val buffer = ByteBuffer.wrap(bytes).order(if (little) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN)
        require(buffer.getShort(2).toInt() == 42)
        val paginas = mutableListOf<ByteArray>()
        var ifd = buffer.getInt(4)
        while (ifd != 0 && paginas.size < 120) {
            val quantidade = buffer.getShort(ifd).toInt()
            require(quantidade in 1..512)
            val proximo = ifd + 2 + quantidade * 12
            val pagina = bytes.copyOf()
            ByteBuffer.wrap(pagina).order(buffer.order()).apply {
                putInt(4, ifd)
                putInt(proximo, 0)
            }
            paginas += pagina
            ifd = buffer.getInt(proximo)
        }
        require(paginas.isNotEmpty())
        return paginas
    }
}

internal object SvgDoPlayer {
    private val proibidos = setOf("script", "foreignObject", "iframe", "object", "embed", "audio", "video", "style", "set", "animate", "animateMotion", "animateTransform")
    fun sanitizar(origem: String): String {
        require(origem.length <= 2 * 1024 * 1024 && !origem.contains("<!ENTITY", true))
        val documento = Jsoup.parse(origem, "", Parser.xmlParser())
        val raiz = documento.selectFirst("svg") ?: throw IllegalArgumentException("SVG inválido")
        fun limpar(elemento: org.jsoup.nodes.Element) {
            for (filho in elemento.children().toList()) {
                if (filho.tagName() in proibidos) filho.remove() else limpar(filho)
            }
            for (atributo in elemento.attributes().toList()) {
                val nome = atributo.key.lowercase()
                val valor = atributo.value.trim()
                if (nome.startsWith("on") || nome in setOf("style", "srcdoc", "formaction") ||
                    (nome in setOf("href", "xlink:href", "src", "poster", "data") && !valor.startsWith("#")) ||
                    (valor.contains("url(", true) || valor.startsWith("javascript:", true) || valor.startsWith("http:", true) ||
                        valor.startsWith("https:", true) || valor.startsWith("file:", true)) && !valor.startsWith("#")) {
                    elemento.removeAttr(atributo.key)
                }
            }
        }
        limpar(raiz)
        return raiz.outerHtml()
    }
}

internal object EfeitosDaImagem {
    fun ajustarCanal(canal: Int, exposicao: Float, gama: Float, offset: Float): Int =
        ((Math.pow(canal / 255.0, 1.0 / gama) * Math.pow(2.0, exposicao.toDouble()) + offset) * 255)
            .roundToInt().coerceIn(0, 255)

    fun aplicar(original: Bitmap, exposicao: Float, gama: Float, temperatura: Float): Bitmap {
        val saida = original.copy(original.config ?: Bitmap.Config.ARGB_8888, true)

        val quente = temperatura / 4
        fun ajustar(canal: Int, offset: Float): Int = ajustarCanal(canal, exposicao, gama, offset)
        for (y in 0 until original.height) for (x in 0 until original.width) {
            val cor = original.getPixel(x, y)
            saida.setPixel(x, y, Color.argb(Color.alpha(cor), ajustar(Color.red(cor), quente), ajustar(Color.green(cor), 0f), ajustar(Color.blue(cor), -quente)))
        }
        return saida
    }
}

internal object PlanoDeTiles {
    const val TAMANHO = 512
    fun gerar(largura: Int, altura: Int, centroX: Int, centroY: Int, raio: Int = 1): List<Triple<Int, Int, Pair<Int, Int>>> {
        val meioX = centroX / TAMANHO
        val meioY = centroY / TAMANHO
        val tiles = mutableListOf<Triple<Int, Int, Pair<Int, Int>>>()
        for (y in (meioY - raio)..(meioY + raio)) for (x in (meioX - raio)..(meioX + raio)) {
            if (x < 0 || y < 0 || x * TAMANHO >= largura || y * TAMANHO >= altura) continue
            tiles.add(Triple(x, y, minOf(TAMANHO, largura - x * TAMANHO) to minOf(TAMANHO, altura - y * TAMANHO)))
        }
        return tiles
    }
}
