package br.com.smellsliketech.converter.imagem

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * O documento .sltimage versão 2 (o mesmo JSON do site e do Windows): camadas de foto, texto e
 * forma, com mistura, opacidade, recorte, transformação e perspectiva, ajustes e máscara.
 * Espelho de packages/converter-core/imagem-documento.mjs. A versão 1 abre por [migrar].
 */
internal object DocumentoDeImagem {
    const val VERSAO = 2
    val MISTURAS = listOf("normal", "multiply", "screen", "overlay", "darken", "lighten", "color-dodge", "color-burn",
        "hard-light", "soft-light", "difference", "exclusion", "hue", "saturation", "color", "luminosity")
    val ROTULOS_DAS_MISTURAS = listOf("Normal", "Multiplicar", "Tela", "Sobrepor", "Escurecer", "Clarear", "Subexposição de cor",
        "Superexposição de cor", "Luz direta", "Luz suave", "Diferença", "Exclusão", "Matiz", "Saturação", "Cor", "Luminosidade")
    val FORMAS = listOf("retangulo", "elipse", "linha", "seta", "poligono")
    val ROTULOS_DAS_FORMAS = listOf("Retângulo", "Elipse", "Linha", "Seta", "Polígono")
    val FONTES = listOf("sans", "serif", "mono", "display")
    val ALINHAMENTOS = listOf("esquerda", "centro", "direita")
    private val ID = Regex("[a-zA-Z0-9-]{1,64}")
    private val COR = Regex("#[0-9a-fA-F]{6}([0-9a-fA-F]{2})?")
    private val FOTO = Regex("[a-f0-9]{64}")
    private const val PIXELS = 16L * 1024 * 1024

    fun cor(v: Any?) = v is String && COR.matches(v)

    fun poligono(lados: Int) = JSONArray((0 until lados).map { i ->
        val a = -Math.PI / 2 + i * 2 * Math.PI / lados
        JSONArray(listOf(0.5 + 0.5 * Math.cos(a), 0.5 + 0.5 * Math.sin(a)))
    })

    fun camadaNova(tipo: String, nome: String, id: String = UUID.randomUUID().toString()): JSONObject {
        val c = JSONObject().put("id", id).put("nome", nome.take(512)).put("tipo", tipo).put("visivel", true).put("bloqueada", false)
            .put("opacidade", 1.0).put("mistura", "normal").put("recorte", false).put("x", 0.0).put("y", 0.0).put("escala", 1.0)
            .put("angulo", 0.0).put("perspectiva", JSONObject.NULL).put("ajustes", JSONObject(Ajustes.NEUTROS.toString()))
            .put("mascara", JSONObject.NULL)
        return when (tipo) {
            "texto" -> c.put("texto", "Texto").put("cor", "#ffffff").put("tamanho", 48.0).put("fonte", "sans").put("negrito", false)
                .put("italico", false).put("alinhamento", "esquerda").put("entrelinha", 1.2).put("contorno", JSONObject.NULL).put("sombra", JSONObject.NULL)
            "forma" -> c.put("cor", "#ffffff").put("forma", JSONObject().put("tipo", "retangulo").put("largura", 200.0).put("altura", 120.0)
                .put("preenchimento", "#ff7a00").put("traco", JSONObject.NULL).put("raio", 0.0).put("pontos", JSONObject.NULL))
            else -> c.put("asset", "")
        }
    }

    fun novo(nome: String, largura: Int, altura: Int) = JSONObject().put("documentId", UUID.randomUUID().toString())
        .put("schemaVersion", VERSAO).put("title", nome.take(512))
        .put("canvas", JSONObject().put("width", largura).put("height", altura).put("colorSpace", "sRGB").put("pixelFormat", "RGBA8").put("fundo", JSONObject.NULL))
        .put("layers", JSONArray())

    private fun copia(o: JSONObject) = JSONObject(o.toString())

    /** Completa com o neutro o que falta (o Windows omite os nulos) e traz a versão 1 para a 2. */
    fun migrar(entrada: JSONObject): JSONObject {
        val doc = copia(entrada)
        val versao = doc.optInt("schemaVersion", -1)
        require(versao == 1 || versao == VERSAO) { "Documento de imagem incompatível." }
        val canvas = doc.getJSONObject("canvas")
        if (versao == 1 || canvas.isNull("fundo")) canvas.put("fundo", JSONObject.NULL)
        val lista = doc.getJSONArray("layers")
        val nova = JSONArray()
        for (i in 0 until lista.length()) {
            val c = lista.getJSONObject(i)
            val base = camadaNova(c.optString("tipo"), c.optString("nome"), c.optString("id"))
            for (k in c.keys()) base.put(k, c.get(k))
            val ajustes = JSONObject(Ajustes.NEUTROS.toString())
            if (versao == 1) {
                for (k in listOf("exposicao", "contraste", "saturacao")) {
                    if (c.has(k) && !c.isNull(k)) ajustes.put(k, c.getDouble(k))
                    base.remove(k)
                }
            } else c.optJSONObject("ajustes")?.let { a -> for (k in a.keys()) ajustes.put(k, a.get(k)) }
            for (k in listOf("curvas", "hsl")) if (ajustes.isNull(k)) ajustes.put(k, JSONObject.NULL)
            base.put("ajustes", ajustes)
            for (k in listOf("perspectiva", "mascara")) if (base.isNull(k)) base.put(k, JSONObject.NULL)
            if (base.optString("tipo") == "texto") for (k in listOf("contorno", "sombra")) if (base.isNull(k)) base.put(k, JSONObject.NULL)
            base.optJSONObject("forma")?.let { f ->
                for (k in listOf("preenchimento", "traco", "pontos")) if (f.isNull(k)) f.put(k, JSONObject.NULL)
                if (!f.has("raio")) f.put("raio", 0.0)
            }
            nova.put(base)
        }
        return doc.put("schemaVersion", VERSAO).put("layers", nova)
    }

    private fun entre(o: JSONObject, k: String, faixa: ClosedFloatingPointRange<Double>): Boolean {
        val v = o.opt(k)
        return v is Number && v.toDouble().let { it.isFinite() && it in faixa }
    }

    private fun bool(o: JSONObject, k: String) = o.opt(k) is Boolean

    private fun conferirAjustes(a: JSONObject?): Boolean {
        if (a == null) return false
        for ((k, faixa) in Ajustes.LIMITES) if (!entre(a, k, faixa)) return false
        if (!a.isNull("curvas")) {
            val curvas = a.optJSONObject("curvas") ?: return false
            for (canal in listOf("rgb", "r", "g", "b")) {
                if (curvas.isNull(canal)) continue
                val pontos = curvas.optJSONArray(canal) ?: return false
                if (pontos.length() !in 2..16) return false
                var anterior = -1.0
                for (i in 0 until pontos.length()) {
                    val p = pontos.optJSONArray(i) ?: return false
                    if (p.length() != 2) return false
                    val x = p.optDouble(0, Double.NaN)
                    val y = p.optDouble(1, Double.NaN)
                    if (!(x in 0.0..1.0) || !(y in 0.0..1.0) || x <= anterior) return false
                    anterior = x
                }
            }
        }
        if (!a.isNull("hsl")) {
            val hsl = a.optJSONArray("hsl") ?: return false
            if (hsl.length() != AjustesDaImagem.CENTROS_HSL.size) return false
            for (i in 0 until hsl.length()) {
                val f = hsl.optJSONObject(i) ?: return false
                if (!entre(f, "h", -180.0..180.0) || !entre(f, "s", -1.0..1.0) || !entre(f, "l", -1.0..1.0)) return false
            }
        }
        return true
    }

    private fun conferirMascara(m: JSONObject?, canvas: JSONObject): Boolean {
        if (m == null) return true
        if (!bool(m, "invertida")) return false
        val lado = 4.0 * maxOf(canvas.getInt("width"), canvas.getInt("height"))
        val ponto = -lado..lado
        return when (m.optString("tipo")) {
            "linear" -> listOf("x0", "y0", "x1", "y1").all { entre(m, it, ponto) }
            "radial" -> entre(m, "cx", ponto) && entre(m, "cy", ponto) && entre(m, "rx", 1.0..lado) && entre(m, "ry", 1.0..lado) && entre(m, "suavidade", 0.0..1.0)
            "pincel" -> {
                val tracos = m.optJSONArray("tracos") ?: return false
                if (tracos.length() > 512) return false
                var total = 0
                for (i in 0 until tracos.length()) {
                    val t = tracos.optJSONObject(i) ?: return false
                    if (!entre(t, "raio", 1.0..2048.0) || !entre(t, "dureza", 0.0..1.0) || !bool(t, "apagar")) return false
                    val pontos = t.optJSONArray("pontos") ?: return false
                    total += pontos.length()
                    if (total > 20000) return false
                    for (j in 0 until pontos.length()) {
                        val p = pontos.optJSONArray(j) ?: return false
                        if (p.length() != 2 || !(p.optDouble(0, Double.NaN) in ponto) || !(p.optDouble(1, Double.NaN) in ponto)) return false
                    }
                }
                true
            }
            else -> false
        }
    }

    /** Confere tudo o que vem de fora (projeto aberto de outro aparelho). Lança se algo não fecha. */
    fun conferir(doc: JSONObject) {
        fun falha(motivo: String): Nothing = throw IllegalArgumentException("Documento de imagem incompatível: $motivo.")
        if (doc.optInt("schemaVersion", -1) != VERSAO) falha("versão")
        if (!ID.matches(doc.optString("documentId")) || doc.opt("title") !is String || doc.getString("title").length > 512) falha("identificação")
        val c = doc.optJSONObject("canvas") ?: falha("tela")
        val w = c.opt("width")
        val h = c.opt("height")
        if (c.optString("colorSpace") != "sRGB" || c.optString("pixelFormat") !in listOf("RGBA8", "RGBA16") || w !is Int || h !is Int ||
            w !in 1..16384 || h !in 1..16384 || w.toLong() * h > PIXELS || !(c.isNull("fundo") || cor(c.opt("fundo")))) falha("tela")
        val lista = doc.optJSONArray("layers") ?: falha("camadas")
        if (lista.length() > 64) falha("camadas")
        val ids = mutableSetOf<String>()
        for (i in 0 until lista.length()) {
            val l = lista.optJSONObject(i) ?: falha("camada")
            val nome = l.optString("nome")
            if (!ID.matches(l.optString("id")) || !ids.add(l.getString("id")) || l.opt("nome") !is String || nome.length > 512) falha("camada")
            if (l.optString("tipo") !in listOf("foto", "texto", "forma") || !bool(l, "visivel") || !bool(l, "bloqueada") || !bool(l, "recorte")) falha("camada")
            if (l.optString("mistura") !in MISTURAS || !entre(l, "opacidade", 0.0..1.0) || !entre(l, "x", -32768.0..32768.0) ||
                !entre(l, "y", -32768.0..32768.0) || !entre(l, "escala", 0.01..16.0) || !entre(l, "angulo", -360.0..360.0)) falha("transformação de $nome")
            if (!l.isNull("perspectiva")) {
                val p = l.optJSONArray("perspectiva") ?: falha("perspectiva")
                if (p.length() != 8 || (0 until 8).any { !(p.optDouble(it, Double.NaN) in -32768.0..32768.0) }) falha("perspectiva")
            }
            if (!conferirAjustes(l.optJSONObject("ajustes"))) falha("ajustes de $nome")
            if (!l.isNull("mascara") && l.optJSONObject("mascara") == null) falha("máscara de $nome")
            if (!conferirMascara(l.optJSONObject("mascara"), c)) falha("máscara de $nome")
            when (l.getString("tipo")) {
                "foto" -> if (!FOTO.matches(l.optString("asset"))) falha("foto")
                "texto" -> {
                    val contorno = l.optJSONObject("contorno")
                    val sombra = l.optJSONObject("sombra")
                    if (l.opt("texto") !is String || l.getString("texto").length > 4096 || !cor(l.opt("cor")) || !entre(l, "tamanho", 1.0..4096.0) ||
                        l.optString("fonte") !in FONTES || l.optString("alinhamento") !in ALINHAMENTOS || !bool(l, "negrito") || !bool(l, "italico") ||
                        !entre(l, "entrelinha", 0.5..4.0) ||
                        !(l.isNull("contorno") || contorno != null && cor(contorno.opt("cor")) && entre(contorno, "largura", 0.0..256.0)) ||
                        !(l.isNull("sombra") || sombra != null && cor(sombra.opt("cor")) && entre(sombra, "x", -512.0..512.0) &&
                            entre(sombra, "y", -512.0..512.0) && entre(sombra, "desfoque", 0.0..256.0))) falha("texto")
                }
                "forma" -> {
                    val f = l.optJSONObject("forma") ?: falha("forma")
                    val traco = f.optJSONObject("traco")
                    val pontos = f.optJSONArray("pontos")
                    if (f.optString("tipo") !in FORMAS || !entre(f, "largura", 1.0..32768.0) || !entre(f, "altura", 0.0..32768.0) || !entre(f, "raio", 0.0..16384.0) ||
                        !(f.isNull("preenchimento") || cor(f.opt("preenchimento"))) ||
                        !(f.isNull("traco") || traco != null && cor(traco.opt("cor")) && entre(traco, "largura", 0.5..512.0)) ||
                        !(f.isNull("pontos") || pontos != null && pontos.length() in 3..256 && (0 until pontos.length()).all { j ->
                            val p = pontos.optJSONArray(j)
                            p != null && p.optDouble(0, Double.NaN) in 0.0..1.0 && p.optDouble(1, Double.NaN) in 0.0..1.0
                        }) || (f.getString("tipo") == "poligono" && f.isNull("pontos"))) falha("forma")
                }
            }
        }
    }

    private fun moverMascara(m: JSONObject, dx: Double, dy: Double) {
        when (m.getString("tipo")) {
            "linear" -> { for (k in listOf("x0", "x1")) m.put(k, m.getDouble(k) + dx); for (k in listOf("y0", "y1")) m.put(k, m.getDouble(k) + dy) }
            "radial" -> { m.put("cx", m.getDouble("cx") + dx); m.put("cy", m.getDouble("cy") + dy) }
            "pincel" -> {
                val tracos = m.getJSONArray("tracos")
                for (i in 0 until tracos.length()) {
                    val pontos = tracos.getJSONObject(i).getJSONArray("pontos")
                    for (j in 0 until pontos.length()) {
                        val p = pontos.getJSONArray(j)
                        pontos.put(j, JSONArray(listOf(p.getDouble(0) + dx, p.getDouble(1) + dy)))
                    }
                }
            }
        }
    }

    /** Recorta a composição pelas margens (px); as camadas e as máscaras acompanham. */
    fun recortar(doc: JSONObject, esquerda: Int, topo: Int, direita: Int, base: Int): JSONObject {
        val novo = copia(doc)
        val quadro = novo.getJSONObject("canvas")
        val largura = quadro.getInt("width")
        val altura = quadro.getInt("height")
        require(minOf(esquerda, topo, direita, base) >= 0 && esquerda.toLong() + direita < largura && topo.toLong() + base < altura) {
            "As margens devem deixar pelo menos um pixel de largura e altura."
        }
        quadro.put("width", largura - esquerda - direita).put("height", altura - topo - base)
        val lista = novo.getJSONArray("layers")
        for (i in 0 until lista.length()) {
            val c = lista.getJSONObject(i)
            c.put("x", c.getDouble("x") - esquerda).put("y", c.getDouble("y") - topo)
            c.optJSONObject("mascara")?.let { moverMascara(it, -esquerda.toDouble(), -topo.toDouble()) }
        }
        conferir(novo)
        return novo
    }

    /** Gira a tela inteira 90° no sentido horário (as camadas giram em torno do centro). */
    fun girar90(doc: JSONObject): JSONObject {
        val novo = copia(doc)
        val quadro = novo.getJSONObject("canvas")
        val h = quadro.getInt("height").toDouble()
        fun girar(x: Double, y: Double) = doubleArrayOf(h - y, x)
        quadro.put("width", h.toInt()).put("height", doc.getJSONObject("canvas").getInt("width"))
        val lista = novo.getJSONArray("layers")
        for (i in 0 until lista.length()) {
            val c = lista.getJSONObject(i)
            val p = girar(c.getDouble("x"), c.getDouble("y"))
            var angulo = c.getDouble("angulo") + 90
            if (angulo > 360) angulo -= 360
            c.put("x", p[0]).put("y", p[1]).put("angulo", angulo)
            val m = c.optJSONObject("mascara") ?: continue
            when (m.getString("tipo")) {
                "linear" -> {
                    val a = girar(m.getDouble("x0"), m.getDouble("y0"))
                    val b = girar(m.getDouble("x1"), m.getDouble("y1"))
                    m.put("x0", a[0]).put("y0", a[1]).put("x1", b[0]).put("y1", b[1])
                }
                "radial" -> {
                    val a = girar(m.getDouble("cx"), m.getDouble("cy"))
                    val rx = m.getDouble("rx")
                    m.put("cx", a[0]).put("cy", a[1]).put("rx", m.getDouble("ry")).put("ry", rx)
                }
                "pincel" -> {
                    val tracos = m.getJSONArray("tracos")
                    for (t in 0 until tracos.length()) {
                        val pontos = tracos.getJSONObject(t).getJSONArray("pontos")
                        for (j in 0 until pontos.length()) {
                            val q = pontos.getJSONArray(j)
                            pontos.put(j, JSONArray(girar(q.getDouble(0), q.getDouble(1)).toList()))
                        }
                    }
                }
            }
        }
        conferir(novo)
        return novo
    }
}
