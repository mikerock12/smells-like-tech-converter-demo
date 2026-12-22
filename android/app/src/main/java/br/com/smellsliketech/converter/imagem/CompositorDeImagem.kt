package br.com.smellsliketech.converter.imagem

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Desenha o documento .sltimage v2 no Android (docs/image-editor/ADR-RENDER.md): transformação e
 * perspectiva pela Matrix, ajustes por [AjustesDaImagem] (a mesma conta do site e do Windows),
 * máscara, recorte e os 16 modos de mistura do W3C. A mistura é feita aqui, pixel a pixel, porque
 * o BlendMode do Canvas só existe a partir da API 29 e o PorterDuff.MULTIPLY não trata o alfa como
 * o W3C; o "normal" usa o próprio Canvas.
 *
 * [maxLado] desenha uma prévia menor: tudo é medido em pixels do documento e reduzido no fim.
 */
internal object CompositorDeImagem {
    /** O σ máximo, em pixels da camada, de um desfoque feito na escala reduzida da exportação. */
    private const val SIGMA_REDUZIDO = 8.0

    /** O conteúdo da camada: [k] pixels do bitmap por pixel do documento. */
    private class Raster(val bitmap: Bitmap, val origemX: Double, val origemY: Double, val largura: Double, val altura: Double, val k: Double,
        val kY: Double = k)

    private fun cor(hex: String): Int {
        // #rrggbbaa (CSS) → ARGB do Android.
        if (hex.length == 9) {
            val v = hex.substring(1).toLong(16)
            return ((v and 0xff) shl 24 or (v ushr 8)).toInt()
        }
        return Color.parseColor(hex)
    }

    private fun bitmap(w: Double, h: Double) =
        Bitmap.createBitmap(max(1, ceil(w).toInt()), max(1, ceil(h).toInt()), Bitmap.Config.ARGB_8888)

    fun fonte(c: JSONObject): Typeface {
        val familia = when (c.optString("fonte")) { "serif" -> Typeface.SERIF; "mono" -> Typeface.MONOSPACE; else -> Typeface.SANS_SERIF }
        val peso = if (c.optString("fonte") == "display") 900 else if (c.optBoolean("negrito")) 700 else 400
        return Typeface.create(familia, peso, c.optBoolean("italico"))
    }

    private fun textoRaster(c: JSONObject, k: Double): Raster {
        val pincel = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = fonte(c)
            textSize = c.getDouble("tamanho").toFloat()
            color = cor(c.getString("cor"))
        }
        val linhas = c.optString("texto").split('\n')
        val largura = max(1.0, linhas.maxOf { pincel.measureText(it).toDouble() })
        val altura = c.getDouble("tamanho") * c.getDouble("entrelinha")
        val total = linhas.size * altura
        val contorno = c.optJSONObject("contorno")
        val sombra = c.optJSONObject("sombra")
        val folgaSombra = sombra?.let { max(abs(it.getDouble("x")), abs(it.getDouble("y"))) + 2 * it.getDouble("desfoque") } ?: 0.0
        val m = ceil((contorno?.getDouble("largura") ?: 0.0) + folgaSombra + 2)
        val bmp = bitmap((largura + 2 * m) * k, (total + 2 * m) * k)
        val canvas = Canvas(bmp)
        canvas.scale(k.toFloat(), k.toFloat())
        val traco = contorno?.takeIf { it.getDouble("largura") > 0 }?.let { o ->
            Paint(pincel).apply {
                style = Paint.Style.STROKE
                strokeWidth = (o.getDouble("largura") * 2).toFloat()
                strokeJoin = Paint.Join.ROUND
                color = cor(o.getString("cor"))
            }
        }
        if (sombra != null) {
            // O Canvas 2D mede o desfoque como 2σ; o raio do Android vira σ = 0,57735·raio + 0,5.
            val sigma = sombra.getDouble("desfoque") / 2
            val raio = max(0.01, (sigma - 0.5) / 0.57735).toFloat()
            for (p in listOfNotNull(pincel, traco)) p.setShadowLayer(raio, sombra.getDouble("x").toFloat(), sombra.getDouble("y").toFloat(), cor(sombra.getString("cor")))
        }
        val subida = pincel.fontMetrics.ascent
        linhas.forEachIndexed { i, linha ->
            val w = pincel.measureText(linha)
            val x = m + when (c.optString("alinhamento")) { "centro" -> (largura - w) / 2; "direita" -> largura - w; else -> 0.0 }
            val y = m + i * altura - subida
            traco?.let { canvas.drawText(linha, x.toFloat(), y.toFloat(), it) }
            canvas.drawText(linha, x.toFloat(), y.toFloat(), pincel)
        }
        return Raster(bmp, -m, -m, largura, total, k)
    }

    fun ponta(largura: Double): Pair<Double, Double> {
        val comprimento = max(12.0, 4 * largura)
        return comprimento to comprimento * 0.6
    }

    private fun formaRaster(c: JSONObject, k: Double): Raster {
        val f = c.getJSONObject("forma")
        val tipo = f.getString("tipo")
        val w = f.getDouble("largura")
        val h = f.getDouble("altura")
        val preenchimento = if (f.isNull("preenchimento")) null else f.getString("preenchimento")
        val traco = f.optJSONObject("traco")
        val corTraco = traco?.getString("cor") ?: (preenchimento ?: c.optString("cor", "#ffffff"))
        val larguraTraco = traco?.getDouble("largura") ?: if (tipo == "linha" || tipo == "seta") 4.0 else null
        val cabeca = if (tipo == "seta") ponta(larguraTraco ?: 4.0).first else 0.0
        val m = ceil((larguraTraco ?: 0.0) / 2 + cabeca + 2)
        val bmp = bitmap((w + 2 * m) * k, (h + 2 * m) * k)
        val canvas = Canvas(bmp)
        canvas.scale(k.toFloat(), k.toFloat())
        canvas.translate(m.toFloat(), m.toFloat())
        val caminho = Path()
        when (tipo) {
            "retangulo" -> {
                val r = min(f.optDouble("raio", 0.0), min(w / 2, h / 2)).toFloat()
                caminho.addRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), r, r, Path.Direction.CW)
            }
            "elipse" -> caminho.addOval(RectF(0f, 0f, w.toFloat(), h.toFloat()), Path.Direction.CW)
            "poligono" -> {
                val pontos = f.getJSONArray("pontos")
                for (i in 0 until pontos.length()) {
                    val p = pontos.getJSONArray(i)
                    val x = (p.getDouble(0) * w).toFloat()
                    val y = (p.getDouble(1) * h).toFloat()
                    if (i == 0) caminho.moveTo(x, y) else caminho.lineTo(x, y)
                }
                caminho.close()
            }
            else -> { caminho.moveTo(0f, 0f); caminho.lineTo(w.toFloat(), h.toFloat()) }
        }
        if (preenchimento != null && tipo != "linha" && tipo != "seta")
            canvas.drawPath(caminho, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = cor(preenchimento) })
        if (larguraTraco != null) {
            canvas.drawPath(caminho, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = larguraTraco.toFloat()
                color = cor(corTraco)
                strokeJoin = Paint.Join.ROUND
                strokeCap = Paint.Cap.ROUND
            })
            if (tipo == "seta") {
                val (comprimento, metade) = ponta(larguraTraco)
                canvas.save()
                canvas.translate(w.toFloat(), h.toFloat())
                canvas.rotate(Math.toDegrees(atan2(h, w)).toFloat())
                val bico = Path().apply {
                    moveTo(0f, 0f)
                    lineTo((-comprimento).toFloat(), metade.toFloat())
                    lineTo((-comprimento).toFloat(), (-metade).toFloat())
                    close()
                }
                canvas.drawPath(bico, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = cor(corTraco) })
                canvas.restore()
            }
        }
        return Raster(bmp, -m, -m, w, h, k)
    }

    private fun fotoRaster(c: JSONObject, fontes: Map<String, FonteImagem>, k: Double, previa: Boolean): Raster? {
        val fonte = fontes[c.optString("asset")] ?: return null
        val w = fonte.largura.toDouble()
        val h = fonte.altura.toDouble()
        val escala = if (previa) minOf(k * c.getDouble("escala").coerceAtMost(1.0), 1536 / maxOf(w, h)) else {
            // Um desfoque forte (o fundo desfocado da composição) já apaga os detalhes finos: a camada é
            // desfocada numa escala menor, com σ de até 8 pixels, e o desenho amplia com filtro, como na
            // prévia. Grão e nitidez precisam do tamanho real. Antes: minutos numa foto de 12 megapixels.
            val a = Ajustes.de(c.optJSONObject("ajustes"))
            val sigma = a.desfoque / 2 * k
            if (sigma > SIGMA_REDUZIDO && a.granulacao == 0.0 && a.nitidez == 0.0) k * SIGMA_REDUZIDO / sigma else k
        }
        val bmp = fonte.decodificar(escala)
        return Raster(bmp, 0.0, 0.0, w, h, bmp.width / w, bmp.height / h)
    }

    /** O conteúdo da camada com os ajustes, no tamanho dela (antes da transformação). */
    private fun camadaRaster(c: JSONObject, fontes: Map<String, FonteImagem>, k: Double, previa: Boolean): Raster? {
        val ajustes = Ajustes.de(c.optJSONObject("ajustes"))
        val bruto = when (c.getString("tipo")) {
            "foto" -> fotoRaster(c, fontes, k, previa)
            "texto" -> textoRaster(c, k)
            else -> formaRaster(c, k)
        } ?: return null
        if (ajustes.neutro) return bruto
        val r = if (bruto.bitmap.isMutable) bruto else try {
            Raster(bruto.bitmap.copy(Bitmap.Config.ARGB_8888, true), bruto.origemX, bruto.origemY, bruto.largura, bruto.altura, bruto.k, bruto.kY)
        } finally { bruto.bitmap.recycle() }
        try {
            aplicarAjustes(r.bitmap, ajustes.copy(desfoque = ajustes.desfoque * min(r.k, r.kY)),
                AjustesDaImagem.semente(c.getString("id")), previa)
            return r
        } catch (erro: Throwable) {
            r.bitmap.recycle()
            throw erro
        }
    }

    /** As faixas guardam pixels originais nas bordas para o desfoque e a nitidez do próximo bloco. */
    private fun aplicarAjustes(bmp: Bitmap, ajustes: Ajustes, semente: Int, previa: Boolean) {
        val w = bmp.width
        val h = bmp.height
        // As três caixas alcançam até 3σ + 3 pixels; a gaussiana exata, 3σ.
        val raio = if (previa) 0 else ceil(ajustes.desfoque * 1.5).toInt() + (if (ajustes.desfoque > 0) 3 else 0) + if (ajustes.nitidez > 0) 3 else 0
        // Faixas de pelo menos um raio de altura: com faixas finas, a borda de cada uma refazia o desfoque várias vezes.
        val linhas = if (previa) h else max((131072 / w).coerceIn(1, min(128, h)), min(h, raio))
        val alturaDaFaixa = min(h, linhas + 2 * raio)
        val espacial = ajustes.desfoque > 0 || ajustes.nitidez > 0
        conferirMemoriaDaImagem(w, alturaDaFaixa, if (espacial) 64 else 12)
        val cores = IntArray(w * alturaDaFaixa)
        val rgba = ByteArray(w * alturaDaFaixa * 4)
        val borda = IntArray(w * min(h, raio))
        for (y in 0 until h step linhas) {
            val topo = (y - raio).coerceAtLeast(0)
            val fim = min(y + linhas, h)
            val base = min(fim + raio, h)
            val inicio = (y - topo) * w
            borda.copyInto(cores, endIndex = inicio)
            bmp.getPixels(cores, inicio, w, 0, y, w, base - y)
            if (fim < h) {
                val proximoTopo = (fim - raio).coerceAtLeast(0)
                cores.copyInto(borda, startIndex = (proximoTopo - topo) * w, endIndex = (fim - topo) * w)
            }
            for (i in 0 until (base - topo) * w) {
                val v = cores[i]
                rgba[i * 4] = (v ushr 16).toByte(); rgba[i * 4 + 1] = (v ushr 8).toByte()
                rgba[i * 4 + 2] = v.toByte(); rgba[i * 4 + 3] = (v ushr 24).toByte()
            }
            AjustesDaImagem.aplicar(rgba, w, base - topo, ajustes, semente, previa, topo, h)
            for (i in inicio until (fim - topo) * w) {
                cores[i] = ((rgba[i * 4 + 3].toInt() and 255) shl 24) or ((rgba[i * 4].toInt() and 255) shl 16) or
                    ((rgba[i * 4 + 1].toInt() and 255) shl 8) or (rgba[i * 4 + 2].toInt() and 255)
            }
            bmp.setPixels(cores, inicio, w, 0, y, w, fim - y)
        }
    }

    private fun multiplicar(a: DoubleArray, b: DoubleArray) = DoubleArray(9) { i ->
        val l = i / 3
        val col = i % 3
        a[l * 3] * b[col] + a[l * 3 + 1] * b[3 + col] + a[l * 3 + 2] * b[6 + col]
    }

    /** Pixel do raster → tela: escala da prévia · translação · rotação · escala · perspectiva · origem. */
    fun matriz(c: JSONObject, largura: Double, altura: Double, origemX: Double, origemY: Double, k: Double, s: Double, kY: Double = k): Matrix {
        val rad = c.getDouble("angulo") * Math.PI / 180
        val e = c.getDouble("escala")
        val afim = doubleArrayOf(cos(rad) * e, -sin(rad) * e, c.getDouble("x"), sin(rad) * e, cos(rad) * e, c.getDouble("y"), 0.0, 0.0, 1.0)
        val p = c.optJSONArray("perspectiva")?.let { a -> DoubleArray(8) { a.getDouble(it) } }
        val persp = if (p != null) AjustesDaImagem.homografia(largura, altura, AjustesDaImagem.cantosDaPerspectiva(largura, altura, p))
        else doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)
        val origem = doubleArrayOf(1 / k, 0.0, origemX, 0.0, 1 / kY, origemY, 0.0, 0.0, 1.0)
        val previa = doubleArrayOf(s, 0.0, 0.0, 0.0, s, 0.0, 0.0, 0.0, 1.0)
        val m = multiplicar(previa, multiplicar(multiplicar(afim, persp), origem))
        return Matrix().apply { setValues(FloatArray(9) { m[it].toFloat() }) }
    }

    /** A máscara (cobertura no alfa) no tamanho da tela; [s] é a redução da prévia. */
    private fun mascara(m: JSONObject, w: Int, h: Int, s: Double): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        if (m.getString("tipo") == "pincel") {
            val canvas = Canvas(bmp)
            canvas.drawColor(Color.WHITE)
            canvas.scale(s.toFloat(), s.toFloat())
            val tracos = m.getJSONArray("tracos")
            for (i in 0 until tracos.length()) {
                val t = tracos.getJSONObject(i)
                val raio = t.getDouble("raio")
                val dureza = t.getDouble("dureza").toFloat()
                val passo = max(1.0, raio * 0.25)
                val pincel = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    if (t.getBoolean("apagar")) xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
                }
                fun pingo(x: Double, y: Double) {
                    pincel.shader = RadialGradient(x.toFloat(), y.toFloat(), raio.toFloat(), intArrayOf(Color.WHITE, Color.WHITE, 0x00ffffff),
                        floatArrayOf(0f, dureza.coerceAtMost(0.9999f), 1f), Shader.TileMode.CLAMP)
                    canvas.drawCircle(x.toFloat(), y.toFloat(), raio.toFloat(), pincel)
                }
                val pontos = t.getJSONArray("pontos")
                for (j in 0 until pontos.length()) {
                    val p = pontos.getJSONArray(j)
                    val x = p.getDouble(0)
                    val y = p.getDouble(1)
                    if (j == 0) { pingo(x, y); continue }
                    val a = pontos.getJSONArray(j - 1)
                    val ax = a.getDouble(0)
                    val ay = a.getDouble(1)
                    val passos = max(1, ceil(hypot(x - ax, y - ay) / passo).toInt())
                    for (k in 1..passos) pingo(ax + (x - ax) * k / passos, ay + (y - ay) * k / passos)
                }
            }
            if (m.getBoolean("invertida")) {
                canvas.setMatrix(null)
                canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), Paint().apply { color = Color.WHITE; xfermode = PorterDuffXfermode(PorterDuff.Mode.XOR) })
            }
            return bmp
        }
        val cores = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val a = floor(AjustesDaImagem.cobertura(m, (x + 0.5) / s, (y + 0.5) / s) * 255 + 0.5).toInt()
            cores[y * w + x] = (a shl 24) or 0xffffff
        }
        bmp.setPixels(cores, 0, w, 0, 0, w, h)
        return bmp
    }

    /** A camada posta na tela (transformada e com a máscara), antes da opacidade e da mistura. */
    private fun naTela(c: JSONObject, fontes: Map<String, FonteImagem>, w: Int, h: Int, s: Double, previa: Boolean): Bitmap? {
        val r = camadaRaster(c, fontes, s, previa) ?: return null
        try {
            conferirMemoriaDaImagem(w, h, if (c.isNull("mascara")) 4 else 8)
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            canvas.drawBitmap(r.bitmap, matriz(c, r.largura, r.altura, r.origemX, r.origemY, r.k, s, r.kY), Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
            c.optJSONObject("mascara")?.let { m ->
                val mask = mascara(m, w, h, s)
                canvas.drawBitmap(mask, 0f, 0f, Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) })
                mask.recycle()
            }
            return bmp
        } finally { r.bitmap.recycle() }
    }

    /* ------------------------------------------------------------------ mistura W3C */

    private fun lum(r: Double, g: Double, b: Double) = 0.3 * r + 0.59 * g + 0.11 * b
    private fun cortarCor(c: DoubleArray): DoubleArray {
        val l = lum(c[0], c[1], c[2])
        val n = min(c[0], min(c[1], c[2]))
        val x = max(c[0], max(c[1], c[2]))
        val o = c.copyOf()
        if (n < 0) for (i in 0..2) o[i] = l + (o[i] - l) * l / (l - n)
        if (x > 1) for (i in 0..2) o[i] = l + (o[i] - l) * (1 - l) / (x - l)
        return o
    }
    private fun comLum(c: DoubleArray, l: Double): DoubleArray {
        val d = l - lum(c[0], c[1], c[2])
        return cortarCor(doubleArrayOf(c[0] + d, c[1] + d, c[2] + d))
    }
    private fun sat(c: DoubleArray) = max(c[0], max(c[1], c[2])) - min(c[0], min(c[1], c[2]))
    private fun comSat(c: DoubleArray, s: Double): DoubleArray {
        val o = DoubleArray(3)
        val idx = (0..2).sortedBy { c[it] }
        val (mn, md, mx) = Triple(idx[0], idx[1], idx[2])
        if (c[mx] > c[mn]) {
            o[md] = (c[md] - c[mn]) * s / (c[mx] - c[mn])
            o[mx] = s
        }
        o[mn] = 0.0
        return o
    }

    private fun separavel(modo: String, cb: Double, cs: Double): Double = when (modo) {
        "multiply" -> cb * cs
        "screen" -> cb + cs - cb * cs
        "overlay" -> separavel("hard-light", cs, cb)
        "darken" -> min(cb, cs)
        "lighten" -> max(cb, cs)
        "color-dodge" -> if (cb == 0.0) 0.0 else if (cs >= 1.0) 1.0 else min(1.0, cb / (1 - cs))
        "color-burn" -> if (cb >= 1.0) 1.0 else if (cs == 0.0) 0.0 else 1 - min(1.0, (1 - cb) / cs)
        "hard-light" -> if (cs <= 0.5) cb * 2 * cs else { val t = 2 * cs - 1; cb + t - cb * t }
        "soft-light" -> if (cs <= 0.5) cb - (1 - 2 * cs) * cb * (1 - cb) else {
            val d = if (cb <= 0.25) ((16 * cb - 12) * cb + 4) * cb else sqrt(cb)
            cb + (2 * cs - 1) * (d - cb)
        }
        "difference" -> abs(cb - cs)
        "exclusion" -> cb + cs - 2 * cb * cs
        else -> cs
    }

    private fun misturar(modo: String, b: DoubleArray, s: DoubleArray): DoubleArray = when (modo) {
        "hue" -> comLum(comSat(s, sat(b)), lum(b[0], b[1], b[2]))
        "saturation" -> comLum(comSat(b, sat(s)), lum(b[0], b[1], b[2]))
        "color" -> comLum(s, lum(b[0], b[1], b[2]))
        "luminosity" -> comLum(b, lum(s[0], s[1], s[2]))
        else -> error("Modo de mistura não separável inválido.")
    }

    /** Põe [camada] sobre [destino] pelo modo do W3C, com a opacidade da camada. */
    private fun compor(destino: Bitmap, camada: Bitmap, modo: String, opacidade: Double) {
        val w = destino.width
        val h = destino.height
        conferirMemoriaDaImagem(w, h, 8)
        val fundo = IntArray(w * h)
        val topo = IntArray(w * h)
        destino.getPixels(fundo, 0, w, 0, 0, w, h)
        camada.getPixels(topo, 0, w, 0, 0, w, h)
        val cb = DoubleArray(3)
        val cs = DoubleArray(3)
        val naoSeparavel = modo in listOf("hue", "saturation", "color", "luminosity")
        for (i in fundo.indices) {
            val t = topo[i]
            val asrc = ((t ushr 24) / 255.0) * opacidade
            if (asrc <= 0) continue
            val f = fundo[i]
            val ab = (f ushr 24) / 255.0
            cb[0] = ((f shr 16) and 255) / 255.0; cb[1] = ((f shr 8) and 255) / 255.0; cb[2] = (f and 255) / 255.0
            cs[0] = ((t shr 16) and 255) / 255.0; cs[1] = ((t shr 8) and 255) / 255.0; cs[2] = (t and 255) / 255.0
            val bm = if (naoSeparavel) misturar(modo, cb, cs) else null
            val ao = asrc + ab * (1 - asrc)
            var cor = (floor(ao * 255 + 0.5).toInt().coerceIn(0, 255)) shl 24
            for (k in 0..2) {
                val cr = (1 - ab) * cs[k] + ab * (bm?.get(k) ?: separavel(modo, cb[k], cs[k])).coerceIn(0.0, 1.0)
                val co = asrc * cr + (1 - asrc) * ab * cb[k]
                cor = cor or ((floor(co / ao * 255 + 0.5).toInt().coerceIn(0, 255)) shl (16 - 8 * k))
            }
            fundo[i] = cor
        }
        destino.setPixels(fundo, 0, w, 0, 0, w, h)
    }

    /** Renderizações no tamanho original evitam uma cópia quando a única camada cobre toda a tela. */
    private fun fotoNoTamanhoOriginal(doc: JSONObject, fontes: Map<String, FonteImagem>, w: Int, h: Int): Bitmap? {
        if (!doc.getJSONObject("canvas").isNull("fundo")) return null
        val camadas = doc.getJSONArray("layers")
        if (camadas.length() != 1) return null
        val c = camadas.getJSONObject(0)
        val foto = fontes[c.optString("asset")] ?: return null
        if (foto.largura != w || foto.altura != h || !c.getBoolean("visivel") || c.getBoolean("recorte") ||
            c.getString("mistura") != "normal" || c.getDouble("opacidade") != 1.0 || c.getDouble("escala") != 1.0 ||
            c.getDouble("x") != 0.0 || c.getDouble("y") != 0.0 || c.getDouble("angulo") != 0.0 ||
            !c.isNull("mascara") || !c.isNull("perspectiva")) return null
        return camadaRaster(c, fontes, 1.0, previa = false)?.bitmap
    }

    /** A composição inteira; [maxLado] &gt; 0 limita o maior lado (prévia). */
    fun render(doc: JSONObject, fontes: Map<String, FonteImagem>, maxLado: Int, previa: Boolean): Bitmap {
        DocumentoDeImagem.conferir(doc)
        val quadro = doc.getJSONObject("canvas")
        val largura = quadro.getInt("width")
        val altura = quadro.getInt("height")
        val s = if (maxLado > 0 && max(largura, altura) > maxLado) maxLado.toDouble() / max(largura, altura) else 1.0
        val w = max(1, (largura * s).roundToInt())
        val h = max(1, (altura * s).roundToInt())
        if (maxLado == 0) fotoNoTamanhoOriginal(doc, fontes, w, h)?.let { return it }
        conferirMemoriaDaImagem(w, h, 4)
        val saida = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(saida)
        if (!quadro.isNull("fundo")) canvas.drawColor(cor(quadro.getString("fundo")))
        val lista = doc.getJSONArray("layers")
        var base: Bitmap? = null
        try {
            for (i in 0 until lista.length()) {
                val c = lista.getJSONObject(i)
                val recorte = c.getBoolean("recorte")
                val visivel = c.getBoolean("visivel")
                val serveDeBase = !recorte && lista.optJSONObject(i + 1)?.getBoolean("recorte") == true
                if (!recorte) {
                    base?.recycle()
                    base = null
                }
                if (!visivel && !serveDeBase) continue
                if (recorte && base == null) continue
                val camada = naTela(c, fontes, w, h, s, previa) ?: continue
                try {
                    if (serveDeBase) base = camada
                    if (!visivel) continue
                    if (recorte) {
                        val mascaraDeBase = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
                        Canvas(camada).drawBitmap(base!!, 0f, 0f, mascaraDeBase)
                    }
                    val modo = c.getString("mistura")
                    val opacidade = c.getDouble("opacidade")
                    if (modo == "normal") canvas.drawBitmap(camada, 0f, 0f, Paint().apply { alpha = floor(opacidade * 255 + 0.5).toInt() })
                    else compor(saida, camada, modo, opacidade)
                } finally {
                    if (camada !== base) camada.recycle()
                }
            }
        } catch (erro: Throwable) {
            saida.recycle()
            throw erro
        } finally { base?.recycle() }
        return saida
    }
}
