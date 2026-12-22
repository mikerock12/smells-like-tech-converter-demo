package br.com.smellsliketech.converter.imagem

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import com.awxkee.jxlcoder.JxlCoder
import com.awxkee.jxlcoder.PreferredColorConfig
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.math.roundToInt

/** Os projetos guardam as dimensões e o arquivo original. Cada render recebe seu próprio bitmap. */
internal data class FonteImagem(
    val id: String,
    val bytes: ByteArray,
    val largura: Int,
    val altura: Int,
    private val jpegXl: Boolean,
) {
    fun decodificar(escala: Double = 1.0): Bitmap {
        val w = (largura * escala).roundToInt().coerceIn(1, largura)
        val h = (altura * escala).roundToInt().coerceIn(1, altura)
        val original = w == largura && h == altura
        if (jpegXl) {
            // O codec pode precisar decodificar o quadro antes de reduzir.
            conferirMemoriaDaImagem(largura, altura, 8)
            return if (original) JxlCoder.decode(bytes, PreferredColorConfig.RGBA_8888)
            else JxlCoder.decodeSampled(bytes, w, h, PreferredColorConfig.RGBA_8888)
        }
        val amostra = Integer.highestOneBit((maxOf(largura, altura) / maxOf(w, h)).coerceAtLeast(1))
        conferirMemoriaDaImagem((largura - 1) / amostra + 1, (altura - 1) / amostra + 1, 4)
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
            inSampleSize = amostra
            inMutable = true
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }) ?: error("Não foi possível ler os pixels da foto.")
        if (bitmap.width == w && bitmap.height == h) return bitmap
        return try { Bitmap.createScaledBitmap(bitmap, w, h, true) } finally { bitmap.recycle() }
    }
}

/** Protege alocações de uma operação. O tamanho da foto original não limita a abertura do projeto. */
internal fun conferirMemoriaDaImagem(largura: Int, altura: Int, bytesPorPixel: Int, mensagem: String =
    "Memória insuficiente para esta operação no tamanho original. Ao exportar, escolha uma resolução menor.") {
    val runtime = Runtime.getRuntime()
    val disponivel = runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory())
    require(largura > 0 && altura > 0 && largura.toLong() * altura <= disponivel / bytesPorPixel) { mensagem }
}

internal object ProjetoImagem {
    const val MIME = "application/vnd.smellsliketech.image-project+zip"
    const val MAX_FOTO_EM_BYTES = 64 * 1024 * 1024
    private const val MAX = 128 * 1024 * 1024

    fun ler(fluxo: InputStream, limite: Int): ByteArray {
        val resultado = ByteArrayOutputStream()
        val bloco = ByteArray(32768)
        while (true) {
            val n = fluxo.read(bloco)
            if (n < 0) break
            require(n <= limite - resultado.size()) { "Arquivo de imagem acima do limite." }
            resultado.write(bloco, 0, n)
        }
        return resultado.toByteArray()
    }

    fun fonte(dados: ByteArray): FonteImagem {
        val tamanho = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(dados, 0, dados.size, tamanho)
        if (tamanho.outWidth > 0 && tamanho.outHeight > 0) {
            return FonteImagem(id(dados), dados, tamanho.outWidth, tamanho.outHeight, jpegXl = false)
        }
        val info = JxlCoder.getSize(dados) ?: error("Imagem incompatível ou corrompida.")
        require(info.width > 0 && info.height > 0) { "Imagem JPEG XL inválida." }
        return FonteImagem(id(dados), dados, info.width, info.height, jpegXl = true)
    }

    private fun id(dados: ByteArray) = MessageDigest.getInstance("SHA-256").digest(dados).joinToString("") { "%02x".format(it) }

    /** Uma colagem tem várias fotos e tela de até 1920 px. Reduz durante a leitura e conserva o alfa. */
    fun fonteDeColagem(dados: ByteArray): FonteImagem {
        val limite = 2048
        val bitmap = try {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(dados))) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
                val (w, h) = info.size.width to info.size.height
                val s = limite.toDouble() / maxOf(w, h)
                if (s < 1) decoder.setTargetSize((w * s).roundToInt().coerceAtLeast(1), (h * s).roundToInt().coerceAtLeast(1))
            }
        } catch (erro: ImageDecoder.DecodeException) {
            val tamanho = JxlCoder.getSize(dados) ?: throw erro
            fonte(dados).decodificar(minOf(1.0, limite.toDouble() / maxOf(tamanho.width, tamanho.height)))
        }
        try {
            val comprimido = ByteArrayOutputStream()
            val formato = if (bitmap.hasAlpha()) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
            check(bitmap.compress(formato, 95, comprimido)) { "Não foi possível preparar a foto da colagem." }
            // A prévia e a reabertura devem ler a mesma fonte, inclusive quando gravada como JPEG.
            return fonte(comprimido.toByteArray())
        } finally { bitmap.recycle() }
    }

    fun camada(tipo: String, nome: String) = DocumentoDeImagem.camadaNova(tipo, nome)

    fun novo(nome: String, fonte: FonteImagem) = DocumentoDeImagem.novo(nome, fonte.largura, fonte.altura)

    fun conferir(doc: JSONObject) = DocumentoDeImagem.conferir(doc)

    fun recortar(doc: JSONObject, esquerda: Int, topo: Int, direita: Int, base: Int) =
        DocumentoDeImagem.recortar(doc, esquerda, topo, direita, base)

    fun abrir(fluxo: InputStream): Pair<JSONObject, Map<String, FonteImagem>> {
        val entradas = mutableMapOf<String, ByteArray>()
        var total = 0
        ZipInputStream(fluxo.buffered()).use { zip ->
            while (true) {
                val entrada = zip.nextEntry ?: break
                val nome = entrada.name
                require(entrada.method == ZipEntry.STORED && entradas.size < 66 && nome !in entradas)
                val teto = when {
                    nome == "mimetype" -> MIME.length
                    nome == "manifest.json" -> 2 * 1024 * 1024
                    nome.matches(Regex("assets/[0-9a-f]{64}")) -> MAX_FOTO_EM_BYTES
                    else -> error("Entrada de projeto incompatível.")
                }
                require(entrada.size in 0..minOf(teto, MAX - total).toLong())
                val bytes = ler(zip, entrada.size.toInt())
                total += bytes.size
                entradas[nome] = bytes
            }
        }
        require(entradas["mimetype"]?.toString(Charsets.UTF_8) == MIME)
        val doc = DocumentoDeImagem.migrar(JSONObject(entradas.getValue("manifest.json").toString(Charsets.UTF_8)))
        conferir(doc)
        val fontes = mutableMapOf<String, FonteImagem>()
        val lista = doc.getJSONArray("layers")
        for (i in 0 until lista.length()) {
            val c = lista.getJSONObject(i)
            if (c.getString("tipo") != "foto") continue
            val id = c.getString("asset")
            if (id in fontes) continue
            val f = fonte(entradas.getValue("assets/" + id))
            require(f.id == id) { "Uma foto do projeto está corrompida." }
            fontes[id] = f
        }
        return doc to fontes
    }

    fun salvar(doc: JSONObject, fontes: Map<String, FonteImagem>, destino: OutputStream) {
        conferir(doc)
        val lista = doc.getJSONArray("layers")
        val fotos = (0 until lista.length()).map { lista.getJSONObject(it) }
            .filter { it.getString("tipo") == "foto" }.map { it.getString("asset") }.toSet().map(fontes::getValue)
        val manifesto = doc.toString().toByteArray()
        require(manifesto.size <= 2 * 1024 * 1024 && fotos.all { it.bytes.size <= MAX_FOTO_EM_BYTES } &&
            fotos.sumOf { it.bytes.size.toLong() } + manifesto.size + MIME.length <= MAX) { "O arquivo do projeto ficou muito grande para salvar." }
        ZipOutputStream(destino.buffered()).use { zip ->
            fun adicionar(nome: String, dados: ByteArray) {
                zip.putNextEntry(ZipEntry(nome).apply {
                    method = ZipEntry.STORED
                    size = dados.size.toLong()
                    compressedSize = size
                    crc = CRC32().apply { update(dados) }.value
                })
                zip.write(dados)
                zip.closeEntry()
            }
            adicionar("mimetype", MIME.toByteArray())
            adicionar("manifest.json", manifesto)
            for (foto in fotos) adicionar("assets/" + foto.id, foto.bytes)
        }
    }

    /** A composição (docs/image-editor/ADR-RENDER.md); [maxLado] &gt; 0 desenha uma prévia menor. */
    /** O tamanho que [render] vai dar com [maxLado], sem desenhar. */
    fun tamanhoDaExportacao(doc: JSONObject, maxLado: Int): Pair<Int, Int> {
        val quadro = doc.getJSONObject("canvas")
        val largura = quadro.getInt("width")
        val altura = quadro.getInt("height")
        val maior = maxOf(largura, altura)
        val s = if (maxLado > 0 && maior > maxLado) maxLado.toDouble() / maior else 1.0
        return maxOf(1, kotlin.math.round(largura * s).toInt()) to maxOf(1, kotlin.math.round(altura * s).toInt())
    }

    fun render(doc: JSONObject, fontes: Map<String, FonteImagem>, maxLado: Int = 0, previa: Boolean = maxLado > 0): Bitmap =
        CompositorDeImagem.render(doc, fontes, maxLado, previa)
}
