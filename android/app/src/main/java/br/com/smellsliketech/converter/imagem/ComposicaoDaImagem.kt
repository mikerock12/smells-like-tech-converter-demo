package br.com.smellsliketech.converter.imagem

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Recorte em forma (retângulo, círculo ou livre), tamanho da imagem e fundo feito da própria foto.
 * Tudo vira o documento .sltimage versão 2 que o site e o Windows já leem: o círculo é uma máscara
 * radial, o recorte livre é uma máscara de pincel que preenche o contorno e o fundo da foto é uma
 * camada de foto comum (id começando com "fundo-") com os ajustes de desfoque, granulação etc.
 */
internal object ComposicaoDaImagem {
    const val PREFIXO_DO_FUNDO = "fundo-"

    /** Um retângulo em pixels do documento. */
    data class Area(val esquerda: Double, val topo: Double, val direita: Double, val base: Double) {
        val largura get() = direita - esquerda
        val altura get() = base - topo
    }

    enum class Efeito(val rotulo: String) {
        DESFOCADA("Desfocada"), GRANULADA("Granulada"), NEGATIVA("Negativa"), ESTOURADA("Estourada"),
        PRETO_E_BRANCO("Preto e branco"), NATURAL("Sem efeito"),
    }

    fun ehFundo(c: JSONObject) = c.optString("id").startsWith(PREFIXO_DO_FUNDO)

    private fun copia(o: JSONObject) = JSONObject(o.toString())

    /** A área inteira dentro da tela, com pelo menos um pixel. */
    fun limitar(area: Area, largura: Int, altura: Int): Area {
        val e = area.esquerda.coerceIn(0.0, largura - 1.0)
        val t = area.topo.coerceIn(0.0, altura - 1.0)
        return Area(e, t, area.direita.coerceIn(e + 1, largura.toDouble()), area.base.coerceIn(t + 1, altura.toDouble()))
    }

    /** Recorta a tela na [area] (arredondada para pixels inteiros). */
    fun recortarRetangulo(doc: JSONObject, area: Area, tamanho: (String) -> Pair<Int, Int>?): JSONObject {
        val quadro = doc.getJSONObject("canvas")
        val w = quadro.getInt("width")
        val h = quadro.getInt("height")
        val a = limitar(area, w, h)
        val esquerda = floor(a.esquerda).toInt()
        val topo = floor(a.topo).toInt()
        val direita = (w - ceil(a.direita).toInt()).coerceAtLeast(0)
        val base = (h - ceil(a.base).toInt()).coerceAtLeast(0)
        val novo = if (esquerda == 0 && topo == 0 && direita == 0 && base == 0) copia(doc)
        else DocumentoDeImagem.recortar(doc, esquerda, topo, direita, base)
        return cobrirComOFundo(novo, tamanho)
    }

    /**
     * Recorta no retângulo que envolve a elipse e põe nela uma máscara radial em cada camada.
     * Camadas que já tinham máscara ficam com a delas; a resposta diz quantas foram puladas.
     */
    fun recortarElipse(doc: JSONObject, area: Area, tamanho: (String) -> Pair<Int, Int>?): Pair<JSONObject, Int> {
        val novo = recortarRetangulo(doc, area, tamanho)
        val quadro = novo.getJSONObject("canvas")
        val w = quadro.getInt("width").toDouble()
        val h = quadro.getInt("height").toDouble()
        val mascara = JSONObject().put("tipo", "radial").put("invertida", false).put("cx", w / 2).put("cy", h / 2)
            .put("rx", max(1.0, w / 2)).put("ry", max(1.0, h / 2)).put("suavidade", 0.0)
        return novo to mascarar(novo, mascara)
    }

    /** Recorta no contorno desenhado com o dedo (pontos em pixels do documento). */
    fun recortarLivre(doc: JSONObject, contorno: List<DoubleArray>, tamanho: (String) -> Pair<Int, Int>?): Pair<JSONObject, Int> {
        require(contorno.size >= 3) { "Desenhe uma volta em torno da área que fica." }
        val quadro = doc.getJSONObject("canvas")
        val area = limitar(Area(contorno.minOf { it[0] }, contorno.minOf { it[1] }, contorno.maxOf { it[0] }, contorno.maxOf { it[1] }),
            quadro.getInt("width"), quadro.getInt("height"))
        val novo = recortarRetangulo(doc, area, tamanho)
        val dx = floor(area.esquerda)
        val dy = floor(area.topo)
        val local = contorno.map { doubleArrayOf(it[0] - dx, it[1] - dy) }
        val q = novo.getJSONObject("canvas")
        val mascara = JSONObject().put("tipo", "pincel").put("invertida", true)
            .put("tracos", tracosQuePreenchem(local, q.getInt("width"), q.getInt("height")))
        return novo to mascarar(novo, mascara)
    }

    private fun mascarar(doc: JSONObject, mascara: JSONObject): Int {
        val lista = doc.getJSONArray("layers")
        var puladas = 0
        for (i in 0 until lista.length()) {
            val c = lista.getJSONObject(i)
            if (ehFundo(c)) continue
            if (!c.isNull("mascara")) { puladas++; continue }
            c.put("mascara", JSONObject(mascara.toString()))
        }
        DocumentoDeImagem.conferir(doc)
        return puladas
    }

    /**
     * Preenche o polígono com traços horizontais de pincel (apagando; a máscara é invertida, então o
     * que foi apagado é o que aparece). O raio cresce até caber nos limites do formato (512 traços).
     */
    fun tracosQuePreenchem(poligono: List<DoubleArray>, largura: Int, altura: Int): JSONArray {
        var raio = max(1.0, altura / 240.0)
        while (true) {
            val tracos = JSONArray()
            var y = raio
            while (y <= altura - raio * 0.5) {
                val cortes = mutableListOf<Double>()
                for (i in poligono.indices) {
                    val a = poligono[i]
                    val b = poligono[(i + 1) % poligono.size]
                    if ((a[1] <= y && b[1] > y) || (b[1] <= y && a[1] > y)) cortes += a[0] + (y - a[1]) / (b[1] - a[1]) * (b[0] - a[0])
                }
                cortes.sort()
                var k = 0
                while (k + 1 < cortes.size) {
                    // Encolhe as pontas pelo raio, para o pincel redondo não passar da borda.
                    var x0 = cortes[k].coerceIn(0.0, largura.toDouble())
                    var x1 = cortes[k + 1].coerceIn(0.0, largura.toDouble())
                    if (x1 - x0 > 2 * raio) { x0 += raio; x1 -= raio } else { val m = (x0 + x1) / 2; x0 = m; x1 = m }
                    tracos.put(JSONObject().put("raio", (raio * 100).roundToInt() / 100.0).put("dureza", 1.0).put("apagar", true)
                        .put("pontos", JSONArray(listOf(JSONArray(listOf(r1(x0), r1(y))), JSONArray(listOf(r1(x1), r1(y)))))))
                    k += 2
                }
                y += raio
            }
            if (tracos.length() <= 480 || raio >= 2048) return tracos
            raio *= 1.5
        }
    }

    private fun r1(v: Double) = (v * 10).roundToInt() / 10.0

    /** Largura e altura na proporção [razao] (largura ÷ altura) que contêm a tela atual sem cortar. */
    fun tamanhoNaProporcao(largura: Int, altura: Int, razao: Double): Pair<Int, Int> =
        if (largura.toDouble() / altura < razao) (altura * razao).roundToInt().coerceAtLeast(1) to altura
        else largura to (largura / razao).roundToInt().coerceAtLeast(1)

    /**
     * Muda a tela para [largura] × [altura]: o conteúdo é reduzido ou ampliado para caber inteiro e fica
     * no centro; o espaço que sobra é o fundo (cor, transparência ou a camada de fundo da foto).
     */
    fun enquadrar(doc: JSONObject, largura: Int, altura: Int, tamanho: (String) -> Pair<Int, Int>?): JSONObject {
        require(largura in 1..16384 && altura in 1..16384) { "Escolha um tamanho entre 1 e 16384 pixels." }
        val novo = copia(doc)
        val quadro = novo.getJSONObject("canvas")
        val w = quadro.getInt("width").toDouble()
        val h = quadro.getInt("height").toDouble()
        val f = min(largura / w, altura / h)
        val dx = (largura - w * f) / 2
        val dy = (altura - h * f) / 2
        quadro.put("width", largura).put("height", altura)
        val lista = novo.getJSONArray("layers")
        for (i in 0 until lista.length()) {
            val c = lista.getJSONObject(i)
            c.put("x", (c.getDouble("x") * f + dx).coerceIn(-32768.0, 32768.0)).put("y", (c.getDouble("y") * f + dy).coerceIn(-32768.0, 32768.0))
                .put("escala", (c.getDouble("escala") * f).coerceIn(0.01, 16.0))
            c.optJSONObject("mascara")?.let { escalarMascara(it, f, dx, dy) }
        }
        return cobrirComOFundo(novo, tamanho)
    }

    private fun escalarMascara(m: JSONObject, f: Double, dx: Double, dy: Double) {
        fun px(k: String) = m.put(k, m.getDouble(k) * f + dx)
        fun py(k: String) = m.put(k, m.getDouble(k) * f + dy)
        when (m.getString("tipo")) {
            "linear" -> { px("x0"); px("x1"); py("y0"); py("y1") }
            "radial" -> { px("cx"); py("cy"); m.put("rx", max(1.0, m.getDouble("rx") * f)); m.put("ry", max(1.0, m.getDouble("ry") * f)) }
            "pincel" -> {
                val tracos = m.getJSONArray("tracos")
                for (i in 0 until tracos.length()) {
                    val t = tracos.getJSONObject(i)
                    t.put("raio", (t.getDouble("raio") * f).coerceIn(1.0, 2048.0))
                    val pontos = t.getJSONArray("pontos")
                    for (j in 0 until pontos.length()) {
                        val p = pontos.getJSONArray(j)
                        pontos.put(j, JSONArray(listOf(p.getDouble(0) * f + dx, p.getDouble(1) * f + dy)))
                    }
                }
            }
        }
    }

    /** Refaz a posição das camadas de fundo para cobrirem a tela inteira, sem distorcer. */
    fun cobrirComOFundo(doc: JSONObject, tamanhoDaFoto: (String) -> Pair<Int, Int>?): JSONObject {
        val quadro = doc.getJSONObject("canvas")
        val w = quadro.getInt("width").toDouble()
        val h = quadro.getInt("height").toDouble()
        val lista = doc.getJSONArray("layers")
        for (i in 0 until lista.length()) {
            val c = lista.getJSONObject(i)
            if (!ehFundo(c)) continue
            val (fw, fh) = tamanhoDaFoto(c.optString("asset")) ?: continue
            val e = max(w / fw, h / fh).coerceIn(0.01, 16.0)
            c.put("escala", e).put("angulo", 0.0).put("perspectiva", JSONObject.NULL).put("mascara", JSONObject.NULL)
                .put("x", (w - fw * e) / 2).put("y", (h - fh * e) / 2)
        }
        DocumentoDeImagem.conferir(doc)
        return doc
    }

    /** Os ajustes de cada efeito; [intensidade] de 0 a 1. O desfoque acompanha o tamanho da tela. */
    fun ajustes(efeito: Efeito, intensidade: Double, ladoMaior: Int): JSONObject {
        val i = intensidade.coerceIn(0.0, 1.0)
        val a = JSONObject(Ajustes.NEUTROS.toString())
        val borrao = (ladoMaior / 1000.0 * 6).coerceIn(2.0, 40.0)
        when (efeito) {
            Efeito.DESFOCADA -> a.put("desfoque", (ladoMaior / 1000.0 * 30 * (0.2 + i)).coerceIn(2.0, 100.0))
            Efeito.GRANULADA -> a.put("granulacao", 0.25 + 0.75 * i).put("desfoque", borrao)
            Efeito.NEGATIVA -> a.put("curvas", JSONObject().put("rgb", JSONArray(listOf(JSONArray(listOf(0.0, 1.0)), JSONArray(listOf(1.0, 0.0)))))
                .put("r", JSONObject.NULL).put("g", JSONObject.NULL).put("b", JSONObject.NULL)).put("desfoque", borrao * i)
            Efeito.ESTOURADA -> a.put("exposicao", 0.6 + 2.4 * i).put("contraste", 1.2 + 0.6 * i).put("desfoque", borrao)
            Efeito.PRETO_E_BRANCO -> a.put("saturacao", 0.0).put("contraste", 1.0 + 0.4 * i).put("desfoque", borrao * i)
            Efeito.NATURAL -> a.put("desfoque", borrao * i)
        }
        return a
    }

    /** A foto que vira fundo: a de baixo que não é fundo (normalmente a foto original). */
    fun fotoDeBase(doc: JSONObject): String? {
        val lista = doc.getJSONArray("layers")
        for (i in 0 until lista.length()) {
            val c = lista.getJSONObject(i)
            if (c.optString("tipo") == "foto" && !ehFundo(c) && c.optString("asset").isNotEmpty()) return c.getString("asset")
        }
        return null
    }

    /** A camada de fundo feita da foto, se houver. */
    fun fundoAtual(doc: JSONObject): JSONObject? {
        val lista = doc.getJSONArray("layers")
        return (0 until lista.length()).map { lista.getJSONObject(it) }.firstOrNull(::ehFundo)
    }

    /** Põe (ou troca) a camada de fundo feita da própria foto, embaixo de tudo. */
    fun fundoDaFoto(doc: JSONObject, efeito: Efeito, intensidade: Double, tamanhoDaFoto: (String) -> Pair<Int, Int>?,
                    id: String = UUID.randomUUID().toString()): JSONObject {
        val novo = semFundoDaFoto(doc)
        val asset = fotoDeBase(novo) ?: throw IllegalArgumentException("Abra uma foto para usar como fundo.")
        val quadro = novo.getJSONObject("canvas")
        val camada = DocumentoDeImagem.camadaNova("foto", "Fundo: ${efeito.rotulo} ${(intensidade * 100).roundToInt()}%",
            (PREFIXO_DO_FUNDO + id).take(36))
            .put("asset", asset).put("bloqueada", true)
            .put("ajustes", ajustes(efeito, intensidade, max(quadro.getInt("width"), quadro.getInt("height"))))
        val lista = novo.getJSONArray("layers")
        require(lista.length() < 64) { "O limite é de 64 camadas." }
        val nova = JSONArray().put(camada)
        for (i in 0 until lista.length()) nova.put(lista.get(i))
        novo.put("layers", nova)
        return cobrirComOFundo(novo, tamanhoDaFoto)
    }

    fun semFundoDaFoto(doc: JSONObject): JSONObject {
        val novo = copia(doc)
        val lista = novo.getJSONArray("layers")
        val nova = JSONArray()
        for (i in 0 until lista.length()) if (!ehFundo(lista.getJSONObject(i))) nova.put(lista.get(i))
        return novo.put("layers", nova)
    }

    /** Efeito e intensidade guardados no nome da camada de fundo ("Fundo: Desfocada 60%"). */
    fun lerFundo(c: JSONObject): Pair<Efeito, Double>? {
        val nome = c.optString("nome").removePrefix("Fundo: ")
        val efeito = Efeito.entries.firstOrNull { nome.startsWith(it.rotulo) } ?: return null
        val porcento = nome.removePrefix(efeito.rotulo).trim().removeSuffix("%").toIntOrNull() ?: 60
        return efeito to porcento / 100.0
    }

    // ---- Cor do fundo pelo arco-íris ----

    /** Matiz (0–360) e luz (-1 escuro … 0 cor pura … 1 claro) → #rrggbb. */
    fun corDoArcoIris(matiz: Double, luz: Double): String {
        val h = ((matiz % 360) + 360) % 360 / 60
        val x = 1 - kotlin.math.abs(h % 2 - 1)
        val (r, g, b) = when (h.toInt()) {
            0 -> Triple(1.0, x, 0.0); 1 -> Triple(x, 1.0, 0.0); 2 -> Triple(0.0, 1.0, x)
            3 -> Triple(0.0, x, 1.0); 4 -> Triple(x, 0.0, 1.0); else -> Triple(1.0, 0.0, x)
        }
        val l = luz.coerceIn(-1.0, 1.0)
        fun canal(v: Double) = (if (l >= 0) v + (1 - v) * l else v * (1 + l)).let { (it * 255).roundToInt().coerceIn(0, 255) }
        return "#%02x%02x%02x".format(canal(r), canal(g), canal(b))
    }

    /** O inverso aproximado de [corDoArcoIris], para o seletor abrir na cor atual. */
    fun matizELuz(cor: String): Pair<Double, Double> {
        val v = cor.removePrefix("#").take(6).toLong(16)
        val r = ((v shr 16) and 255) / 255.0
        val g = ((v shr 8) and 255) / 255.0
        val b = (v and 255) / 255.0
        val mx = maxOf(r, g, b)
        val mn = minOf(r, g, b)
        val d = mx - mn
        val matiz = when {
            d < 1e-9 -> 0.0
            mx == r -> 60 * (((g - b) / d) % 6)
            mx == g -> 60 * ((b - r) / d + 2)
            else -> 60 * ((r - g) / d + 4)
        }.let { (it + 360) % 360 }
        // Cinzas não têm matiz: só a luz conta (branco 1, preto -1).
        val luz = when {
            d < 1e-9 -> mx * 2 - 1
            mx >= 0.999 -> mn
            mn <= 0.001 -> mx - 1
            else -> mn - (1 - mx)
        }
        return matiz to luz.coerceIn(-1.0, 1.0)
    }
}
