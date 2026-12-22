package br.com.smellsliketech.converter.imagem

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/** Uma faixa do HSL por cor: deslocamento de matiz (graus), saturação e luminância (−1 a 1). */
internal data class FaixaHsl(val h: Double, val s: Double, val l: Double)

/** Pontos de uma curva (x, y em 0 a 1, x crescente) por canal; nulo é a curva reta. */
internal data class Curvas(val rgb: List<DoubleArray>?, val r: List<DoubleArray>?, val g: List<DoubleArray>?, val b: List<DoubleArray>?)

/** Os ajustes de uma camada do documento .sltimage v2 (os nomes são os do JSON). */
internal data class Ajustes(
    val exposicao: Double = 0.0, val brilho: Double = 0.0, val contraste: Double = 1.0, val saturacao: Double = 1.0,
    val vibrance: Double = 0.0, val temperatura: Double = 0.0, val matiz: Double = 0.0,
    val realces: Double = 0.0, val sombras: Double = 0.0, val brancos: Double = 0.0, val pretos: Double = 0.0, val gama: Double = 1.0,
    val curvas: Curvas? = null, val hsl: List<FaixaHsl>? = null,
    val vinheta: Double = 0.0, val granulacao: Double = 0.0, val nitidez: Double = 0.0, val desfoque: Double = 0.0,
) {
    val neutro get() = this == Ajustes()

    fun json(): JSONObject {
        fun pontos(p: List<DoubleArray>?) = p?.let { JSONArray(it.map { q -> JSONArray(listOf(q[0], q[1])) }) } ?: JSONObject.NULL
        return JSONObject().put("exposicao", exposicao).put("brilho", brilho).put("contraste", contraste).put("saturacao", saturacao)
            .put("vibrance", vibrance).put("temperatura", temperatura).put("matiz", matiz).put("realces", realces).put("sombras", sombras)
            .put("brancos", brancos).put("pretos", pretos).put("gama", gama)
            .put("curvas", curvas?.let { JSONObject().put("rgb", pontos(it.rgb)).put("r", pontos(it.r)).put("g", pontos(it.g)).put("b", pontos(it.b)) } ?: JSONObject.NULL)
            .put("hsl", hsl?.let { JSONArray(it.map { f -> JSONObject().put("h", f.h).put("s", f.s).put("l", f.l) }) } ?: JSONObject.NULL)
            .put("vinheta", vinheta).put("granulacao", granulacao).put("nitidez", nitidez).put("desfoque", desfoque)
    }

    companion object {
        /** Os limites de cada ajuste numérico (os mesmos de LIMITES_DOS_AJUSTES do JS). */
        val LIMITES = mapOf(
            "exposicao" to -4.0..4.0, "brilho" to -1.0..1.0, "contraste" to 0.0..4.0, "saturacao" to 0.0..4.0, "vibrance" to -1.0..1.0,
            "temperatura" to -1.0..1.0, "matiz" to -1.0..1.0, "realces" to -1.0..1.0, "sombras" to -1.0..1.0, "brancos" to -1.0..1.0,
            "pretos" to -1.0..1.0, "gama" to 0.1..10.0, "vinheta" to -1.0..1.0, "granulacao" to 0.0..1.0, "nitidez" to 0.0..2.0, "desfoque" to 0.0..100.0,
        )
        val NEUTROS = Ajustes().json()

        private fun pontos(v: Any?): List<DoubleArray>? {
            if (v == null || v == JSONObject.NULL) return null
            val a = v as JSONArray
            return (0 until a.length()).map { val p = a.getJSONArray(it); doubleArrayOf(p.getDouble(0), p.getDouble(1)) }
        }

        fun de(o: JSONObject?): Ajustes {
            if (o == null) return Ajustes()
            fun d(k: String, padrao: Double) = if (o.has(k) && !o.isNull(k)) o.getDouble(k) else padrao
            val c = o.optJSONObject("curvas")
            val h = o.optJSONArray("hsl")
            return Ajustes(
                d("exposicao", 0.0), d("brilho", 0.0), d("contraste", 1.0), d("saturacao", 1.0), d("vibrance", 0.0), d("temperatura", 0.0),
                d("matiz", 0.0), d("realces", 0.0), d("sombras", 0.0), d("brancos", 0.0), d("pretos", 0.0), d("gama", 1.0),
                c?.let { Curvas(pontos(it.opt("rgb")), pontos(it.opt("r")), pontos(it.opt("g")), pontos(it.opt("b"))) },
                h?.let { (0 until it.length()).map { i -> val f = it.getJSONObject(i); FaixaHsl(f.getDouble("h"), f.getDouble("s"), f.getDouble("l")) } },
                d("vinheta", 0.0), d("granulacao", 0.0), d("nitidez", 0.0), d("desfoque", 0.0),
            )
        }
    }
}

/**
 * A matemática de pixel do editor de imagem: espelho de packages/converter-core/imagem-documento.mjs
 * (e de Engine.Image/ImageAdjustments.cs no Windows), conferido por imagem-casos.json.
 */
internal object AjustesDaImagem {
    val CENTROS_HSL = doubleArrayOf(0.0, 30.0, 60.0, 120.0, 180.0, 240.0, 270.0, 300.0)

    private fun lim(v: Double, a: Double, b: Double) = if (v < a) a else if (v > b) b else v
    fun linear(c: Double) = if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    fun srgb(c: Double) = if (c <= 0.0031308) c * 12.92 else 1.055 * c.pow(1 / 2.4) - 0.055

    /** Interpolação monótona (Fritsch–Carlson), como curvaMonotona do JS. */
    fun curvaMonotona(pontos: List<DoubleArray>): (Double) -> Double {
        val n = pontos.size
        val xs = DoubleArray(n) { pontos[it][0] }
        val ys = DoubleArray(n) { pontos[it][1] }
        val d = DoubleArray(n - 1) { (ys[it + 1] - ys[it]) / (xs[it + 1] - xs[it]) }
        val m = DoubleArray(n)
        m[0] = d[0]
        m[n - 1] = d[n - 2]
        for (i in 1 until n - 1) m[i] = if (d[i - 1] * d[i] <= 0) 0.0 else (d[i - 1] + d[i]) / 2
        for (i in 0 until n - 1) {
            if (d[i] == 0.0) { m[i] = 0.0; m[i + 1] = 0.0; continue }
            val a = m[i] / d[i]
            val b = m[i + 1] / d[i]
            val s = a * a + b * b
            if (s > 9) { val t = 3 / sqrt(s); m[i] = t * a * d[i]; m[i + 1] = t * b * d[i] }
        }
        return fun(x: Double): Double {
            if (x <= xs[0]) return ys[0]
            if (x >= xs[n - 1]) return ys[n - 1]
            var i = 0
            while (i < n - 2 && x > xs[i + 1]) i++
            val h = xs[i + 1] - xs[i]
            val t = (x - xs[i]) / h
            val t2 = t * t
            val t3 = t2 * t
            return (2 * t3 - 3 * t2 + 1) * ys[i] + (t3 - 2 * t2 + t) * h * m[i] + (-2 * t3 + 3 * t2) * ys[i + 1] + (t3 - t2) * h * m[i + 1]
        }
    }

    fun tabelasTonais(a: Ajustes): Array<DoubleArray> {
        val lo = -0.2 * a.pretos
        val hi = 1 - 0.2 * a.brancos
        val crgb = a.curvas?.rgb?.let(::curvaMonotona)
        val canais = listOf(a.curvas?.r, a.curvas?.g, a.curvas?.b).map { it?.let(::curvaMonotona) }
        val base = DoubleArray(256) { i ->
            var x = i / 255.0
            x = (x - lo) / (hi - lo)
            x = lim(x, 0.0, 1.0)
            x += 0.5 * a.sombras * 4 * x * (1 - x) * (1 - x) + 0.5 * a.realces * 4 * x * x * (1 - x)
            x += a.brilho * x * (1 - x)
            x = (x - 0.5) * a.contraste + 0.5
            x = lim(x, 0.0, 1.0)
            if (a.gama != 1.0) x = x.pow(1 / a.gama)
            if (crgb != null) x = lim(crgb(x), 0.0, 1.0)
            x
        }
        return Array(3) { k -> val c = canais[k]; DoubleArray(256) { if (c == null) base[it] else lim(c(base[it]), 0.0, 1.0) } }
    }

    private fun amostra(t: DoubleArray, x: Double): Double {
        val p = lim(x, 0.0, 1.0) * 255
        val i = floor(p).toInt()
        if (i >= 255) return t[255]
        val f = p - i
        return t[i] + (t[i + 1] - t[i]) * f
    }

    private fun paraHsl(r: Double, g: Double, b: Double): DoubleArray {
        val mx = max(r, max(g, b))
        val mn = min(r, min(g, b))
        val l = (mx + mn) / 2
        if (mx == mn) return doubleArrayOf(0.0, 0.0, l)
        val d = mx - mn
        val s = if (l > 0.5) d / (2 - mx - mn) else d / (mx + mn)
        val h = when (mx) {
            r -> (g - b) / d + (if (g < b) 6 else 0)
            g -> (b - r) / d + 2
            else -> (r - g) / d + 4
        }
        return doubleArrayOf(h * 60, s, l)
    }

    private fun deHsl(h: Double, s: Double, l: Double): DoubleArray {
        if (s == 0.0) return doubleArrayOf(l, l, l)
        val q = if (l < 0.5) l * (1 + s) else l + s - l * s
        val p = 2 * l - q
        fun canal(t: Double): Double {
            var u = t
            if (u < 0) u += 1
            if (u > 1) u -= 1
            if (u < 1.0 / 6) return p + (q - p) * 6 * u
            if (u < 1.0 / 2) return q
            if (u < 2.0 / 3) return p + (q - p) * (2.0 / 3 - u) * 6
            return p
        }
        // O % do Kotlin, como o do JavaScript, dá o resto com o sinal do dividendo.
        val hh = ((h % 360 + 360) % 360) / 360
        return doubleArrayOf(canal(hh + 1.0 / 3), canal(hh), canal(hh - 1.0 / 3))
    }

    private fun pesosHsl(h: Double): DoubleArray {
        val n = CENTROS_HSL.size
        return DoubleArray(n) { i ->
            val c = CENTROS_HSL[i]
            val antes = CENTROS_HSL[(i + n - 1) % n]
            val depois = CENTROS_HSL[(i + 1) % n]
            val dist = (h - c + 540) % 360 - 180
            val largura = if (dist < 0) (c - antes + 360) % 360 else (depois - c + 360) % 360
            max(0.0, 1 - abs(dist) / largura)
        }
    }

    fun ajustarCor(r: Double, g: Double, b: Double, a: Ajustes, tabelas: Array<DoubleArray> = tabelasTonais(a)): DoubleArray {
        val exposicao = 2.0.pow(a.exposicao)
        val fatores = fatoresDeCor(a)
        val rgb = doubleArrayOf(r, g, b)
        for (canal in 0..2) rgb[canal] = tom(rgb[canal], exposicao, fatores[canal], tabelas[canal])
        ajustarCoresJuntas(rgb, a)
        return rgb
    }

    private fun fatoresDeCor(a: Ajustes) = doubleArrayOf(1 + 0.2 * a.temperatura, 1 - 0.2 * a.matiz, 1 - 0.2 * a.temperatura)

    private fun tom(v: Double, exposicao: Double, fator: Double, tabela: DoubleArray) =
        amostra(tabela, srgb(lim(linear(v) * exposicao * fator, 0.0, 1.0)))

    private fun ajustarCoresJuntas(rgb: DoubleArray, a: Ajustes) {
        var sr = rgb[0]
        var sg = rgb[1]
        var sb = rgb[2]
        if (a.saturacao != 1.0 || a.vibrance != 0.0) {
            val lum = 0.2126 * sr + 0.7152 * sg + 0.0722 * sb
            val atual = max(sr, max(sg, sb)) - min(sr, min(sg, sb))
            val k = a.saturacao * (1 + a.vibrance * (1 - atual))
            sr = lum + (sr - lum) * k
            sg = lum + (sg - lum) * k
            sb = lum + (sb - lum) * k
        }
        sr = lim(sr, 0.0, 1.0)
        sg = lim(sg, 0.0, 1.0)
        sb = lim(sb, 0.0, 1.0)
        val hsl = a.hsl
        if (hsl != null) {
            val (h, s, l) = paraHsl(sr, sg, sb)
            if (s > 0) {
                val w = pesosHsl(h)
                var dh = 0.0
                var ds = 0.0
                var dl = 0.0
                for (i in w.indices) {
                    if (w[i] == 0.0) continue
                    dh += w[i] * hsl[i].h
                    ds += w[i] * hsl[i].s
                    dl += w[i] * hsl[i].l
                }
                val c = deHsl(h + dh, lim(s * (1 + ds), 0.0, 1.0), lim(l + dl * s * 0.5, 0.0, 1.0))
                sr = c[0]; sg = c[1]; sb = c[2]
            }
        }
        rgb[0] = sr; rgb[1] = sg; rgb[2] = sb
    }

    /** Ruído determinístico em [−1, 1] (hash de 32 bits, igual ao Math.imul do JS). */
    fun ruido(x: Int, y: Int, semente: Int): Double {
        var h = (x * 0x27d4eb2d) xor (y * 0x165667b1) xor semente
        h = (h xor (h ushr 15)) * 0x85ebca6b.toInt()
        h = h xor (h ushr 13)
        h *= 0xc2b2ae35.toInt()
        h = h xor (h ushr 16)
        return (h and 0xffff) / 32767.5 - 1
    }

    /** FNV-1a de 32 bits do id (sobre as unidades UTF-16, como charCodeAt). */
    fun semente(id: String): Int {
        var h = 0x811c9dc5.toInt()
        for (ch in id) h = (h xor ch.code) * 0x01000193
        return h
    }

    private fun gauss(canal: DoubleArray, w: Int, h: Int, sigma: Double): DoubleArray {
        if (!(sigma > 0)) return canal
        val raio = ceil(3 * sigma).toInt()
        val nucleo = DoubleArray(2 * raio + 1) { val i = it - raio; exp(-(i * i) / (2 * sigma * sigma)) }
        val soma = nucleo.sum()
        for (i in nucleo.indices) nucleo[i] /= soma
        val meio = DoubleArray(canal.size)
        val saida = DoubleArray(canal.size)
        for (y in 0 until h) for (x in 0 until w) {
            var v = 0.0
            for (k in -raio..raio) v += nucleo[k + raio] * canal[y * w + (x + k).coerceIn(0, w - 1)]
            meio[y * w + x] = v
        }
        for (y in 0 until h) for (x in 0 until w) {
            var v = 0.0
            for (k in -raio..raio) v += nucleo[k + raio] * meio[(y + k).coerceIn(0, h - 1) * w + x]
            saida[y * w + x] = v
        }
        return saida
    }

    /**
     * Acima de σ = 2, três caixas separáveis aproximam a gaussiana em tempo linear no número de pixels,
     * na prévia e na exportação (a gaussiana exata levava minutos numa foto grande). A mesma conta do
     * `desfocar` do núcleo JS e do C#.
     */
    private fun desfoqueEmCaixas(canal: DoubleArray, w: Int, h: Int, sigma: Double): DoubleArray {
        val ideal = sqrt(4 * sigma * sigma + 1)
        val menor = max(1, floor(ideal).toInt() or 1).let { if (it > ideal) it - 2 else it }
        val maiores = ((3 * (4 * sigma * sigma + 1 - menor * menor)) / (4 * menor + 4) + 0.5).toInt().coerceIn(0, 3)
        val temporario = DoubleArray(canal.size)
        fun caixa(origem: DoubleArray, destino: DoubleArray, linhas: Int, tamanho: Int, passo: Int, distancia: Int, raio: Int) {
            val divisor = (2 * raio + 1).toDouble()
            repeat(linhas) { linha ->
                val base = linha * distancia
                val ultimo = tamanho - 1
                var soma = 0.0
                for (i in -raio..raio) soma += origem[base + i.coerceIn(0, ultimo) * passo]
                for (i in 0..ultimo) {
                    destino[base + i * passo] = soma / divisor
                    soma += origem[base + (i + raio + 1).coerceAtMost(ultimo) * passo] -
                        origem[base + (i - raio).coerceAtLeast(0) * passo]
                }
            }
        }
        repeat(3) { i ->
            val raio = (menor - 1) / 2 + if (i < maiores) 1 else 0
            caixa(canal, temporario, h, w, 1, w, raio)
            caixa(temporario, canal, w, h, w, 1, raio)
        }
        return canal
    }

    /** A camada inteira (RGBA8 sem pré-multiplicar) pelos ajustes, no lugar. */
    @Suppress("UNUSED_PARAMETER") // A prévia e a exportação usam o mesmo desfoque desde a 1.0.56.
    fun aplicar(pixels: ByteArray, w: Int, h: Int, a: Ajustes, semente: Int, previa: Boolean = false, inicioY: Int = 0, alturaInteira: Int = h) {
        if (a.neutro) return
        val tabelas = tabelasTonais(a)
        val exposicao = 2.0.pow(a.exposicao)
        val fatores = fatoresDeCor(a)
        val tons = Array(3) { k -> DoubleArray(256) { tom(it / 255.0, exposicao, fatores[k], tabelas[k]) } }
        val rgb = DoubleArray(3)
        val conjuntas = a.saturacao != 1.0 || a.vibrance != 0.0 || a.hsl != null
        val n = w * h
        fun lerCor(i: Int) {
            for (k in 0..2) rgb[k] = tons[k][pixels[4 * i + k].toInt() and 255]
            if (conjuntas) ajustarCoresJuntas(rgb, a)
        }
        fun escreverCor(i: Int) {
            for (k in 0..2) pixels[i * 4 + k] = floor(lim(rgb[k], 0.0, 1.0) * 255 + 0.5).toInt().toByte()
        }
        val vizinhos = a.desfoque > 0 || a.nitidez > 0
        val canais = if (vizinhos) Array(3) { DoubleArray(n) } else null
        if (canais != null) {
            for (i in 0 until n) {
                lerCor(i)
                for (k in 0..2) canais[k][i] = rgb[k]
            }
            val sigma = a.desfoque / 2
            if (sigma > 0) for (k in 0..2) canais[k] = if (sigma > 2) desfoqueEmCaixas(canais[k], w, h, sigma)
                else gauss(canais[k], w, h, sigma)
            if (a.nitidez > 0) for (k in 0..2) {
                val suave = gauss(canais[k], w, h, 1.0)
                for (i in 0 until n) canais[k][i] += a.nitidez * (canais[k][i] - suave[i])
            }
        }
        val cx = (w - 1) / 2.0
        val cy = (alturaInteira - 1) / 2.0
        val metade = sqrt(cx * cx + cy * cy).takeIf { it > 0 } ?: 1.0
        for (i in 0 until n) {
            if (canais == null) lerCor(i) else for (k in 0..2) rgb[k] = canais[k][i]
            if (a.vinheta != 0.0) {
                val dx = i % w - cx
                val dy = inicioY + i / w - cy
                val d = sqrt(dx * dx + dy * dy) / metade
                val t = lim((d - 0.4) / 0.6, 0.0, 1.0)
                val m = t * t * (3 - 2 * t)
                if (a.vinheta > 0) {
                    val k = 1 - 0.8 * a.vinheta * m
                    for (c in 0..2) rgb[c] *= k
                } else {
                    val k = -0.8 * a.vinheta * m
                    for (c in 0..2) rgb[c] += (1 - rgb[c]) * k
                }
            }
            if (a.granulacao > 0) {
                val v = a.granulacao * 0.15 * ruido(i % w, inicioY + i / w, semente)
                for (k in 0..2) rgb[k] += v
            }
            escreverCor(i)
        }
    }

    /** Cobertura (0 a 1) de uma máscara por gradiente ("linear" ou "radial") num ponto da tela. */
    fun cobertura(m: JSONObject, x: Double, y: Double): Double {
        val v = if (m.getString("tipo") == "linear") {
            val x0 = m.getDouble("x0")
            val y0 = m.getDouble("y0")
            val dx = m.getDouble("x1") - x0
            val dy = m.getDouble("y1") - y0
            var comp = dx * dx + dy * dy
            if (comp == 0.0) comp = 1.0
            val t = lim(((x - x0) * dx + (y - y0) * dy) / comp, 0.0, 1.0)
            1 - t * t * (3 - 2 * t)
        } else {
            val ex = (x - m.getDouble("cx")) / m.getDouble("rx")
            val ey = (y - m.getDouble("cy")) / m.getDouble("ry")
            val d = sqrt(ex * ex + ey * ey)
            val dentro = 1 - m.getDouble("suavidade")
            val t = lim((d - dentro) / max(1e-6, 1 - dentro), 0.0, 1.0)
            1 - t * t * (3 - 2 * t)
        }
        return if (m.getBoolean("invertida")) 1 - v else v
    }

    fun cantosDaPerspectiva(w: Double, h: Double, p: DoubleArray?): Array<DoubleArray> {
        fun q(i: Int) = p?.get(i) ?: 0.0
        return arrayOf(doubleArrayOf(q(0), q(1)), doubleArrayOf(w + q(2), q(3)), doubleArrayOf(w + q(4), h + q(5)), doubleArrayOf(q(6), h + q(7)))
    }

    /** A homografia do retângulo w × h para os 4 cantos (3×3 por linhas), como homografia do JS. */
    fun homografia(w: Double, h: Double, c: Array<DoubleArray>): DoubleArray {
        val (x0, y0) = c[0][0] to c[0][1]
        val (x1, y1) = c[1][0] to c[1][1]
        val (x2, y2) = c[2][0] to c[2][1]
        val (x3, y3) = c[3][0] to c[3][1]
        val dx1 = x1 - x2
        val dx2 = x3 - x2
        val dy1 = y1 - y2
        val dy2 = y3 - y2
        val sx = x0 - x1 + x2 - x3
        val sy = y0 - y1 + y2 - y3
        var det = dx1 * dy2 - dx2 * dy1
        if (det == 0.0) det = 1e-12
        val g = (sx * dy2 - dx2 * sy) / det
        val hh = (dx1 * sy - sx * dy1) / det
        val a = x1 - x0 + g * x1
        val b = x3 - x0 + hh * x3
        val d = y1 - y0 + g * y1
        val e = y3 - y0 + hh * y3
        return doubleArrayOf(a / w, b / h, x0, d / w, e / h, y0, g / w, hh / h, 1.0)
    }
}
