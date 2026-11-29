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

internal data class FonteImagem(val id: String, val bytes: ByteArray, val bitmap: Bitmap)

internal object ProjetoImagem {
    const val MIME = "application/vnd.smellsliketech.image-project+zip"
    private const val MAX = 128 * 1024 * 1024
    private const val PIXELS = 16L * 1024 * 1024
    private val idFonte = Regex("[a-f0-9]{64}")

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
        val bitmap = if (tamanho.outWidth > 0) {
            dimensoes(tamanho.outWidth, tamanho.outHeight)
            BitmapFactory.decodeByteArray(dados, 0, dados.size)
        } else {
            val info = JxlCoder.getSize(dados) ?: error("Imagem incompatível.")
            dimensoes(info.width, info.height)
            JxlCoder.decode(dados, PreferredColorConfig.RGBA_8888)
        }
        return FonteImagem(id(dados), dados, bitmap ?: error("Não foi possível abrir a imagem."))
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
            dimensoes(tamanho.width, tamanho.height)
            val jxl = JxlCoder.decode(dados, PreferredColorConfig.RGBA_8888)
            val s = limite.toDouble() / maxOf(jxl.width, jxl.height)
            if (s >= 1) jxl else try {
                Bitmap.createScaledBitmap(jxl, (jxl.width * s).roundToInt().coerceAtLeast(1), (jxl.height * s).roundToInt().coerceAtLeast(1), true)
            } finally { jxl.recycle() }
        }
        try {
            val comprimido = ByteArrayOutputStream()
            val formato = if (bitmap.hasAlpha()) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
            check(bitmap.compress(formato, 95, comprimido)) { "Não foi possível preparar a foto da colagem." }
            // A prévia e a reabertura devem ler a mesma fonte, inclusive quando gravada como JPEG.
            return fonte(comprimido.toByteArray())
        } finally { bitmap.recycle() }
    }

    private fun dimensoes(w: Int, h: Int) {
        require(w in 1..16384 && h in 1..16384 && w.toLong() * h <= PIXELS) { "O limite por imagem é de 16 megapixels." }
    }

    fun camada(tipo: String, nome: String) = DocumentoDeImagem.camadaNova(tipo, nome)

    fun novo(nome: String, fonte: FonteImagem) = DocumentoDeImagem.novo(nome, fonte.bitmap.width, fonte.bitmap.height)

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
                    nome.matches(Regex("assets/[0-9a-f]{64}")) -> 64 * 1024 * 1024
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
        try {
            val lista = doc.getJSONArray("layers")
            var totalPixels = 0L
            for (i in 0 until lista.length()) {
                val c = lista.getJSONObject(i)
                if (c.getString("tipo") != "foto") continue
                val id = c.getString("asset")
                if (id in fontes) continue
                val f = fonte(entradas.getValue("assets/" + id))
                fontes[id] = f
                totalPixels += f.bitmap.width.toLong() * f.bitmap.height
                require(f.id == id && totalPixels <= 2 * PIXELS) { "Fonte corrompida ou projeto muito grande." }
            }
            return doc to fontes
        } catch (e: Exception) { fontes.values.forEach { it.bitmap.recycle() }; throw e }
    }

    fun salvar(doc: JSONObject, fontes: Map<String, FonteImagem>, destino: OutputStream) {
        conferir(doc)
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
            adicionar("manifest.json", doc.toString().toByteArray())
            val lista = doc.getJSONArray("layers")
            val ids = (0 until lista.length()).map { lista.getJSONObject(it) }
                .filter { it.getString("tipo") == "foto" }.map { it.getString("asset") }.toSet()
            require(ids.sumOf { fontes.getValue(it).bytes.size.toLong() } <= MAX - 1024 * 1024)
            for (id in ids) adicionar("assets/" + id, fontes.getValue(id).bytes)
        }
    }

    /** A composição (docs/image-editor/ADR-RENDER.md); [maxLado] &gt; 0 desenha uma prévia menor. */
    fun render(doc: JSONObject, fontes: Map<String, FonteImagem>, maxLado: Int = 0): Bitmap = CompositorDeImagem.render(doc, fontes, maxLado)
}
