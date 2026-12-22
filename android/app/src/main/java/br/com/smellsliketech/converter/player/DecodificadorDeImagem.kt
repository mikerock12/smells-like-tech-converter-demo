package br.com.smellsliketech.converter.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Picture
import android.graphics.drawable.PictureDrawable
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import androidx.core.net.toUri
import com.awxkee.jxlcoder.JxlAnimatedImage
import com.awxkee.jxlcoder.JxlCoder
import com.awxkee.jxlcoder.PreferredColorConfig
import br.com.smellsliketech.converter.conversao.Entrada
import br.com.smellsliketech.converter.conversao.Tipo
import br.com.smellsliketech.converter.conversao.ffmpeg.Ffmpeg
import java.io.ByteArrayInputStream
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class QuadroDaImagem(val bitmap: Bitmap, val duracaoMs: Int)
internal data class ImagemAberta(
    val formato: String,
    val largura: Int,
    val altura: Int,
    val profundidade: Int?,
    val hdr: Boolean,
    val alfa: Boolean,
    val tonsDeCinza: Boolean,
    val animada: Boolean,
    val loops: Int,
    val espacoDeCor: String,
    val previaEmbutida: Boolean,
    val exif: Map<String, String>,
    val xmp: String?,
    val iptc: String?,
    val icc: String?,
    val gps: String?,
    val quadros: List<QuadroDaImagem>,
)

internal object DecodificadorDeImagem {
    private const val LIMITE = 64 * 1024 * 1024
    private const val MAX_QUADROS = 120
    private val brutos = setOf("dng", "cr2", "cr3", "nef", "arw", "raf", "orf", "rw2", "pef")

    suspend fun abrir(context: Context, fonte: Fonte): ImagemAberta = withContext(Dispatchers.IO) {
        val bytes = context.contentResolver.openInputStream(fonte.uri)!!.use { it.readBounded(LIMITE + 1) }
        require(bytes.size <= LIMITE) { "A imagem excede 64 MiB." }
        val entrada = Entrada(fonte.uri, fonte.nome, Tipo.IMAGEM, bytes.size.toLong())
        val exif = lerExif(bytes)
        if (entrada.extensao in brutos) return@withContext abrirRaw(context, entrada, bytes, exif)
        return@withContext when (fonte.formato) {
            0x305 -> abrirJxl(bytes, exif)
            0x30b -> abrirSvg(bytes, exif)
            0x308, 0x30c -> abrirPeloFfmpeg(context, entrada, bytes, exif, fonte.formato)
            0x306, 0x307 -> abrirPeloFfmpeg(context, entrada, bytes, exif, fonte.formato)
            else -> {
                if (fonte.formato == 0x304 || fonte.formato == 0x302 && bytes.hasApng()) {
                    abrirPeloFfmpeg(context, entrada, bytes, exif, fonte.formato)
                } else abrirComum(context, fonte, bytes, exif)
            }
        }
    }

    private fun base(formato: String, largura: Int, altura: Int, quadros: List<QuadroDaImagem>, exif: Map<String, String>,
        profundidade: Int? = null, hdr: Boolean = false, animada: Boolean = quadros.size > 1,
        previaEmbutida: Boolean = false, espacoDeCor: String = "sRGB", icc: String? = null,
        xmp: String? = null, iptc: String? = null, gps: String? = null, loops: Int = 0,
        tonsDeCinza: Boolean? = null, alfaExplicito: Boolean? = null): ImagemAberta {
        val primeiro = quadros.first().bitmap
        val alfa = alfaExplicito ?: primeiro.hasAlpha()
        val amostrasX = minOf(32, primeiro.width)
        val amostrasY = minOf(32, primeiro.height)
        val cinza = tonsDeCinza ?: (0 until amostrasY).all { amostraY ->
            val y = amostraY * (primeiro.height - 1) / maxOf(1, amostrasY - 1)
            (0 until amostrasX).all { amostraX ->
                val x = amostraX * (primeiro.width - 1) / maxOf(1, amostrasX - 1)
                val cor = primeiro.getPixel(x, y)
                android.graphics.Color.red(cor) == android.graphics.Color.green(cor) && android.graphics.Color.green(cor) == android.graphics.Color.blue(cor)
            }
        }
        return ImagemAberta(formato, largura, altura, profundidade, hdr, alfa, cinza, animada, loops,
            espacoDeCor, previaEmbutida, exif, xmp, iptc, icc, gps, quadros)
    }

    private fun abrirJxl(bytes: ByteArray, exif: Map<String, String>): ImagemAberta {
        val cabecalho = MetadadosJxl.ler(bytes)
        require(cabecalho.largura.toLong() * cabecalho.altura <= 128L * 1024 * 1024)
        if (!cabecalho.animado) {
            val bitmap = JxlCoder.decode(bytes, PreferredColorConfig.RGBA_8888)
            require(bitmap.width.toLong() * bitmap.height <= 32L * 1024 * 1024)
            return base("JPEG XL", cabecalho.largura, cabecalho.altura, listOf(QuadroDaImagem(bitmap, 0)), exif,
                cabecalho.profundidade, cabecalho.hdr, false, espacoDeCor = if (cabecalho.hdr) "Rec.2100 PQ · prévia SDR" else "sRGB",
                tonsDeCinza = cabecalho.tonsDeCinza, alfaExplicito = cabecalho.alfa)
        }
        val animada = JxlAnimatedImage(bytes, PreferredColorConfig.RGBA_8888)
        val quadros = mutableListOf<QuadroDaImagem>()
        val loops = animada.loopsCount
        animada.use { imagem ->
            val total = maxOf(1, imagem.numberOfFrames).coerceAtMost(MAX_QUADROS)
            for (indice in 0 until total) {
                val bitmap = imagem.getFrame(indice, 1600, 1600)
                require(bitmap.width.toLong() * bitmap.height <= 32L * 1024 * 1024)
                quadros += QuadroDaImagem(bitmap, imagem.getFrameDuration(indice))
            }
        }
        return base(if (cabecalho.hdr) "JPEG XL · float/HDR" else if (cabecalho.animado) "JPEG XL · animado" else "JPEG XL",
            cabecalho.largura, cabecalho.altura, quadros, exif, cabecalho.profundidade, cabecalho.hdr,
            cabecalho.animado, espacoDeCor = if (cabecalho.hdr) "Rec.2100 PQ · prévia SDR" else "sRGB", loops = loops,
            tonsDeCinza = cabecalho.tonsDeCinza, alfaExplicito = cabecalho.alfa)
    }

    private fun abrirAvifHeic(context: Context, fonte: Fonte, exif: Map<String, String>): ImagemAberta {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, fonte.uri)
            val total = (retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toIntOrNull()
                ?: retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_IMAGE_COUNT)?.toIntOrNull() ?: 1).coerceIn(1, MAX_QUADROS)
            val duracaoTotal = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toIntOrNull() ?: 0
            val quadros = mutableListOf<QuadroDaImagem>()
            for (indice in 0 until total) {
                val bitmap = requireNotNull(retriever.getImageAtIndex(indice) ?: retriever.getFrameAtIndex(indice)) { "Quadro AVIF/HEIF inválido" }
                require(bitmap.width.toLong() * bitmap.height <= 32L * 1024 * 1024)
                quadros += QuadroDaImagem(bitmap, if (duracaoTotal > 0) duracaoTotal / total else 0)
            }
            return base(if (fonte.formato == 0x306) "AVIF" else "HEIC/HEIF", quadros.first().bitmap.width,
                quadros.first().bitmap.height, quadros, exif)
        } finally { retriever.release() }
    }

    private fun abrirComum(context: Context, fonte: Fonte, bytes: ByteArray, exif: Map<String, String>): ImagemAberta {
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, fonte.uri)) { decoder, info, _ ->
            require(info.size.width.toLong() * info.size.height <= 128L * 1024 * 1024)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val escala = (1600f / maxOf(info.size.width, info.size.height)).coerceAtMost(1f)
            decoder.setTargetSize((info.size.width * escala).toInt().coerceAtLeast(1), (info.size.height * escala).toInt().coerceAtLeast(1))
        }
        return base(fonte.nome.substringAfterLast('.').uppercase(), bitmap.width, bitmap.height, listOf(QuadroDaImagem(bitmap, 0)), exif)
    }

    private suspend fun abrirRaw(context: Context, entrada: Entrada, bytes: ByteArray, exif: Map<String, String>): ImagemAberta {
        val pasta = File(context.cacheDir, "player-raw/${UUID.randomUUID()}").apply { mkdirs() }
        try {
            val temporario = File(pasta, "previa.tif").apply { writeBytes(PreviaRaw.criar(bytes)) }
            val destino = File(pasta, "quadro-001.png")
            Ffmpeg.executar(context, listOf("-hide_banner", "-nostdin", "-v", "error", "-y", "-i", temporario.absolutePath,
                "-vf", "scale='min(1600,iw)':-2", "-frames:v", "1", "-update", "1", destino.absolutePath), null)
            val bitmap = BitmapFactory.decodeFile(destino.absolutePath) ?: error("Prévia RAW inválida")
            require(bitmap.width.toLong() * bitmap.height <= 32L * 1024 * 1024)
            return base("RAW · prévia embutida", bitmap.width, bitmap.height, listOf(QuadroDaImagem(bitmap, 0)), exif, previaEmbutida = true)
        } finally { pasta.deleteRecursively() }
    }

    private suspend fun abrirPeloFfmpeg(context: Context, entrada: Entrada, bytes: ByteArray, exif: Map<String, String>, formato: Int): ImagemAberta {
        if (formato == 0x308) return abrirTiff(context, entrada, bytes, exif)
        if (formato == 0x306) return Ffmpeg.comCopia(context, entrada) { copia ->
            val retriever = MediaMetadataRetriever()
            val trilha = try {
                retriever.setDataSource(copia.absolutePath)
                val total = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_NUM_TRACKS)?.toIntOrNull() ?: 1
                if (total > 1) "0:v:1" else "0:v:0"
            } catch (_: Exception) {
                "0:v:0"
            } finally {
                runCatching { retriever.release() }
            }
            val mp4 = File.createTempFile("player-avif-", ".mp4", context.cacheDir)
            try {
                Ffmpeg.executar(context, listOf("-hide_banner", "-nostdin", "-v", "error", "-y", "-i", copia.absolutePath,
                    "-map", trilha, "-c:v", "copy", "-tag:v", "av01", "-movflags", "+faststart", mp4.absolutePath), null)
                val quadros = AvifAnimado.decodificar(mp4)
                base("AVIF", quadros.first().bitmap.width, quadros.first().bitmap.height, quadros, exif)
            } finally { mp4.delete() }
        }
        return Ffmpeg.comCopia(context, entrada) { copia ->
            decodificarQuadros(context, copia, when (formato) {
                0x306 -> "AVIF"
                0x307 -> "HEIC/HEIF"
                0x308 -> "TIFF"
                0x30c -> "PSD · imagem composta"
                else -> entrada.extensao.uppercase()
            }, exif, formato == 0x30c)
        }
    }

    private suspend fun abrirTiff(context: Context, entrada: Entrada, bytes: ByteArray, exif: Map<String, String>): ImagemAberta {
        val pasta = File(context.cacheDir, "player-tiff/${UUID.randomUUID()}").apply { mkdirs() }
        val quadros = mutableListOf<QuadroDaImagem>()
        try {
            for ((indice, bytesDaPagina) in TiffMultiplas.separar(bytes).withIndex()) {
                val pagina = File(pasta, "pagina-${indice + 1}.tif").apply { writeBytes(bytesDaPagina) }
                val destino = File(pasta, "quadro-%03d.png".format(indice + 1))
                Ffmpeg.executar(context, listOf("-hide_banner", "-nostdin", "-v", "error", "-y", "-i", pagina.absolutePath,
                    "-vf", "scale='min(1600,iw)':-2", "-frames:v", "1", "-update", "1", destino.absolutePath), null)
                val bitmap = BitmapFactory.decodeFile(destino.absolutePath) ?: error("Página TIFF inválida")
                require(bitmap.width.toLong() * bitmap.height <= 32L * 1024 * 1024)
                quadros += QuadroDaImagem(bitmap, 0)
            }
            return base("TIFF", quadros.first().bitmap.width, quadros.first().bitmap.height, quadros, exif)
        } finally { pasta.deleteRecursively() }
    }

    private suspend fun decodificarQuadros(context: Context, arquivo: File, formato: String, exif: Map<String, String>, previa: Boolean): ImagemAberta {
        val pasta = File(context.cacheDir, "player-quadros/${UUID.randomUUID()}").apply { mkdirs() }
        val tempos = mutableListOf<Double>()
        try {
            val destino = File(pasta, "quadro-%03d.png")
            val trilha = if (arquivo.extension == "avif" && MediaMetadataRetriever().run {
                apply { setDataSource(arquivo.absolutePath) }
                val total = extractMetadata(MediaMetadataRetriever.METADATA_KEY_NUM_TRACKS)?.toIntOrNull() ?: 1
                release()
                total > 1
            }) listOf("-map", "0:v:1") else listOf("-map", "0:v:0")
            val erros = StringBuilder()
            try {
                Ffmpeg.executar(context, listOf("-hide_banner", "-nostdin", "-v", "info", "-y", "-i", arquivo.absolutePath,
                    *trilha.toTypedArray(), "-vf", "showinfo,scale='min(1600,iw)':-2", "-fps_mode", "passthrough", destino.absolutePath), null, aoLerLog = { linha ->
                        erros.appendLine(linha)
                        Regex("pts_time:([0-9.]+)").find(linha)?.groupValues?.get(1)?.toDoubleOrNull()?.let(tempos::add)
                    })
            } catch (falha: Exception) {
                throw IllegalStateException("FFmpeg detalhe: ${falha.message}\n$erros", falha)
            }
            val arquivos = pasta.listFiles { file -> file.extension == "png" }?.sortedBy { it.name }.orEmpty()
            require(arquivos.size in 1..MAX_QUADROS) { "A imagem não tem quadros ou excede 120." }
            val quadros = arquivos.mapIndexed { indice, arquivo ->
                val bitmap = BitmapFactory.decodeFile(arquivo.absolutePath) ?: error("Quadro inválido")
                require(bitmap.width.toLong() * bitmap.height <= 32L * 1024 * 1024)
                val inicio = tempos.getOrNull(indice) ?: 0.0
                val duracao = tempos.getOrNull(indice + 1)?.let { ((it - inicio) * 1000).toInt().coerceAtLeast(1) } ?: 0
                QuadroDaImagem(bitmap, duracao)
            }
            return base(formato, quadros.first().bitmap.width, quadros.first().bitmap.height, quadros, exif, previaEmbutida = previa)
        } finally { pasta.deleteRecursively() }
    }

    private fun abrirSvg(bytes: ByteArray, exif: Map<String, String>): ImagemAberta {
        val svg = com.caverock.androidsvg.SVG.getFromString(SvgDoPlayer.sanitizar(String(bytes, Charsets.UTF_8)))
        val picture = svg.renderToPicture()
        val largura = picture.width.coerceAtLeast(1)
        val altura = picture.height.coerceAtLeast(1)
        require(largura.toLong() * altura <= 32L * 1024 * 1024)
        val bitmap = Bitmap.createBitmap(largura, altura, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).drawPicture(picture)
        return base("SVG · sanitizado", largura, altura, listOf(QuadroDaImagem(bitmap, 0)), exif)
    }

    private fun lerExif(bytes: ByteArray): Map<String, String> {
        val valores = mutableMapOf<String, String>()
        runCatching {
            ExifInterface(ByteArrayInputStream(bytes)).apply {
                for ((tag, nome) in listOf(ExifInterface.TAG_MAKE to "Make", ExifInterface.TAG_MODEL to "Model",
                    ExifInterface.TAG_ORIENTATION to "orientation", ExifInterface.TAG_SOFTWARE to "Software",
                    ExifInterface.TAG_DATETIME to "DateTime", ExifInterface.TAG_ARTIST to "Artist")) {
                    getAttribute(tag)?.let { valores[nome] = it.take(1024) }
                }
                getAttribute(ExifInterface.TAG_GPS_LATITUDE)?.let { latitude ->
                    val longitude = getAttribute(ExifInterface.TAG_GPS_LONGITUDE)
                    if (longitude != null) valores["GPS"] = "$latitude, $longitude"
                }
            }
        }
        val texto = String(bytes, Charsets.ISO_8859_1)
        if ("<x:xmpmeta" in texto || "<xmpmeta" in texto) valores["XMP"] = texto.substring(maxOf(0, texto.indexOf("<x:xmpmeta").coerceAtLeast(0)), texto.indexOf("</x:xmpmeta>").takeIf { it > 0 }?.plus(12) ?: texto.length).take(16384)
        if ("Photoshop 3.0" in texto) valores["IPTC"] = "IPTC incorporado"
        if ("iCCP" in texto || "ICC_PROFILE" in texto) valores["ICC"] = "ICC incorporado"
        return valores
    }

    private fun ByteArray.hasApng(): Boolean {
        val texto = String(this, Charsets.ISO_8859_1)
        return "acTL" in texto
    }
}
