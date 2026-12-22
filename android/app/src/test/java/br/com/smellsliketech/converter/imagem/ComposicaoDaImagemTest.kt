package br.com.smellsliketech.converter.imagem

import br.com.smellsliketech.converter.imagem.ComposicaoDaImagem.Area
import br.com.smellsliketech.converter.imagem.ComposicaoDaImagem.Efeito
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

class ComposicaoDaImagemTest {
    private val foto = "a".repeat(64)
    private val tamanho: (String) -> Pair<Int, Int>? = { if (it == foto) 400 to 300 else null }

    private fun documento(): JSONObject {
        val doc = DocumentoDeImagem.novo("Gato", 400, 300)
        doc.getJSONArray("layers").put(DocumentoDeImagem.camadaNova("foto", "gato.jpg").put("asset", foto))
        DocumentoDeImagem.conferir(doc)
        return doc
    }

    private fun camada(doc: JSONObject, i: Int) = doc.getJSONArray("layers").getJSONObject(i)
    private fun tela(doc: JSONObject) = doc.getJSONObject("canvas").let { it.getInt("width") to it.getInt("height") }

    @Test fun retanguloArredondaParaPixelsEMoveAsCamadas() {
        val doc = ComposicaoDaImagem.recortarRetangulo(documento(), Area(50.4, 20.0, 350.6, 280.0), tamanho)
        assertEquals(301 to 260, tela(doc))
        assertEquals(-50.0, camada(doc, 0).getDouble("x"), 0.0)
        assertEquals(-20.0, camada(doc, 0).getDouble("y"), 0.0)
    }

    @Test fun circuloViraMascaraRadialQueOSiteEOWindowsLeem() {
        val (doc, puladas) = ComposicaoDaImagem.recortarElipse(documento(), Area(100.0, 50.0, 300.0, 250.0), tamanho)
        assertEquals(0, puladas)
        assertEquals(200 to 200, tela(doc))
        val m = camada(doc, 0).getJSONObject("mascara")
        assertEquals("radial", m.getString("tipo"))
        assertEquals(1.0, AjustesDaImagem.cobertura(m, 100.0, 100.0), 1e-9)
        assertEquals(0.0, AjustesDaImagem.cobertura(m, 3.0, 3.0), 1e-9)
        DocumentoDeImagem.conferir(doc)
    }

    @Test fun camadaQueJaTinhaMascaraFicaComADela() {
        val base = documento()
        camada(base, 0).put("mascara", JSONObject().put("tipo", "linear").put("invertida", false)
            .put("x0", 0.0).put("y0", 0.0).put("x1", 10.0).put("y1", 0.0))
        val (doc, puladas) = ComposicaoDaImagem.recortarElipse(base, Area(0.0, 0.0, 400.0, 300.0), tamanho)
        assertEquals(1, puladas)
        assertEquals("linear", camada(doc, 0).getJSONObject("mascara").getString("tipo"))
    }

    /** Cobertura do pincel como o compositor desenha: pingos redondos ao longo de cada traço. */
    private fun apagado(m: JSONObject, x: Double, y: Double): Boolean {
        val tracos = m.getJSONArray("tracos")
        for (i in 0 until tracos.length()) {
            val t = tracos.getJSONObject(i)
            val r = t.getDouble("raio")
            val p = t.getJSONArray("pontos")
            val a = p.getJSONArray(0)
            val b = p.getJSONArray(p.length() - 1)
            val ax = a.getDouble(0); val ay = a.getDouble(1); val bx = b.getDouble(0); val by = b.getDouble(1)
            val comp = hypot(bx - ax, by - ay)
            val u = if (comp == 0.0) 0.0 else (((x - ax) * (bx - ax) + (y - ay) * (by - ay)) / (comp * comp)).coerceIn(0.0, 1.0)
            if (hypot(x - (ax + u * (bx - ax)), y - (ay + u * (by - ay))) <= r) return true
        }
        return false
    }

    @Test fun recorteLivrePreencheOContornoDesenhado() {
        // Um losango desenhado com o dedo.
        val contorno = listOf(doubleArrayOf(200.0, 20.0), doubleArrayOf(380.0, 150.0), doubleArrayOf(200.0, 280.0), doubleArrayOf(20.0, 150.0))
        val (doc, _) = ComposicaoDaImagem.recortarLivre(documento(), contorno, tamanho)
        assertEquals(360 to 260, tela(doc))
        val m = camada(doc, 0).getJSONObject("mascara")
        assertEquals("pincel", m.getString("tipo"))
        assertTrue("A máscara é invertida: o que o pincel apaga é o que fica", m.getBoolean("invertida"))
        assertTrue(m.getJSONArray("tracos").length() <= 480)
        // Dentro do losango (com folga) fica; fora (com folga) sai. Coordenadas já no recorte.
        for ((x, y) in listOf(180.0 to 130.0, 100.0 to 130.0, 260.0 to 130.0, 180.0 to 40.0, 180.0 to 220.0))
            assertTrue("($x, $y) deveria ficar", apagado(m, x, y))
        for ((x, y) in listOf(10.0 to 10.0, 350.0 to 10.0, 10.0 to 250.0, 350.0 to 250.0, 60.0 to 40.0))
            assertFalse("($x, $y) deveria sair", apagado(m, x, y))
        DocumentoDeImagem.conferir(doc)
    }

    @Test fun tamanhoNaProporcaoNaoCortaNada() {
        assertEquals(400 to 400, ComposicaoDaImagem.tamanhoNaProporcao(400, 300, 1.0))
        assertEquals(400 to 711, ComposicaoDaImagem.tamanhoNaProporcao(400, 300, 9 / 16.0))
        assertEquals(533 to 300, ComposicaoDaImagem.tamanhoNaProporcao(400, 300, 16 / 9.0))
    }

    @Test fun enquadrarCentralizaAFotoEOFundoCobreATela() {
        val comFundo = ComposicaoDaImagem.fundoDaFoto(documento(), Efeito.DESFOCADA, .6, tamanho)
        assertTrue(ComposicaoDaImagem.ehFundo(camada(comFundo, 0)))
        val doc = ComposicaoDaImagem.enquadrar(comFundo, 1080, 1920, tamanho)
        assertEquals(1080 to 1920, tela(doc))
        val gato = camada(doc, 1)
        assertEquals(2.7, gato.getDouble("escala"), 1e-9)
        assertEquals(0.0, gato.getDouble("x"), 1e-9)
        assertEquals((1920 - 300 * 2.7) / 2, gato.getDouble("y"), 1e-9)
        // O fundo cobre a tela inteira, sem distorcer: 300 px de altura × 6,4 = 1920.
        val fundo = camada(doc, 0)
        assertEquals(6.4, fundo.getDouble("escala"), 1e-9)
        assertTrue(fundo.getDouble("x") <= 0 && fundo.getDouble("x") + 400 * 6.4 >= 1080)
        assertEquals(0.0, fundo.getDouble("y"), 1e-9)
    }

    @Test fun fundoDaFotoTrocaSemDuplicarEGuardaOEfeito() {
        var doc = ComposicaoDaImagem.fundoDaFoto(documento(), Efeito.GRANULADA, .4, tamanho)
        doc = ComposicaoDaImagem.fundoDaFoto(doc, Efeito.NEGATIVA, .8, tamanho)
        assertEquals(2, doc.getJSONArray("layers").length())
        val fundo = ComposicaoDaImagem.fundoAtual(doc)
        assertNotNull(fundo)
        fundo!!
        assertEquals(Efeito.NEGATIVA to .8, ComposicaoDaImagem.lerFundo(fundo))
        assertEquals("[[0,1],[1,0]]", fundo.getJSONObject("ajustes").getJSONObject("curvas").getJSONArray("rgb").toString())
        assertEquals(1, ComposicaoDaImagem.semFundoDaFoto(doc).getJSONArray("layers").length())
        // O círculo não mascara o fundo: ele preenche o que sai do recorte.
        val (circulo, _) = ComposicaoDaImagem.recortarElipse(doc, Area(50.0, 0.0, 350.0, 300.0), tamanho)
        assertTrue(camada(circulo, 0).isNull("mascara"))
        assertFalse(camada(circulo, 1).isNull("mascara"))
    }

    @Test fun cadaEfeitoPassaNaConferenciaDoDocumento() {
        for (e in Efeito.entries) for (i in listOf(0.0, .5, 1.0))
            DocumentoDeImagem.conferir(ComposicaoDaImagem.fundoDaFoto(documento(), e, i, tamanho))
    }

    @Test fun corDoArcoIrisVaiEVolta() {
        assertEquals("#ff0000", ComposicaoDaImagem.corDoArcoIris(0.0, 0.0))
        assertEquals("#ffffff", ComposicaoDaImagem.corDoArcoIris(120.0, 1.0))
        assertEquals("#000000", ComposicaoDaImagem.corDoArcoIris(240.0, -1.0))
        for (m in listOf(0.0, 45.0, 120.0, 200.0, 310.0)) for (l in listOf(-.6, 0.0, .5)) {
            val cor = ComposicaoDaImagem.corDoArcoIris(m, l)
            val (m2, l2) = ComposicaoDaImagem.matizELuz(cor)
            assertEquals(cor, ComposicaoDaImagem.corDoArcoIris(m2, l2))
        }
    }

    /** imagem-composicao-casos.json (node scripts/imagem-composicao-casos.mjs) traz o resultado do site. */
    @Test fun mesmosResultadosDoSiteEDoWindows() {
        val casos = JSONObject(File("../../packages/converter-core/imagem-composicao-casos.json").readText())
        val fotos = casos.getJSONObject("tamanhoDasFotos")
        val tam: (String) -> Pair<Int, Int>? = { a -> fotos.optJSONArray(a)?.let { it.getInt(0) to it.getInt(1) } }
        fun area(o: JSONObject) = Area(o.getDouble("esquerda"), o.getDouble("topo"), o.getDouble("direita"), o.getDouble("base"))
        fun efeito(id: String) = Efeito.valueOf(id.uppercase().replace('-', '_'))
        val entradas = mutableMapOf("base" to casos.getJSONObject("base"))
        val ops = casos.getJSONArray("operacoes")
        for (k in 0 until ops.length()) {
            val o = ops.getJSONObject(k)
            val entrada = JSONObject(entradas.getValue(o.getString("entrada")).toString())
            var puladas: Int? = null
            val doc = when (o.getString("op")) {
                "recortarRetangulo" -> ComposicaoDaImagem.recortarRetangulo(entrada, area(o.getJSONObject("area")), tam)
                "recortarElipse" -> ComposicaoDaImagem.recortarElipse(entrada, area(o.getJSONObject("area")), tam).also { puladas = it.second }.first
                "recortarLivre" -> {
                    val c = o.getJSONArray("contorno")
                    ComposicaoDaImagem.recortarLivre(entrada, (0 until c.length()).map { doubleArrayOf(c.getJSONArray(it).getDouble(0), c.getJSONArray(it).getDouble(1)) }, tam)
                        .also { puladas = it.second }.first
                }
                "enquadrar" -> ComposicaoDaImagem.enquadrar(entrada, o.getInt("largura"), o.getInt("altura"), tam)
                else -> ComposicaoDaImagem.fundoDaFoto(entrada, efeito(o.getString("efeito")), o.getDouble("intensidade"), tam, o.getString("id"))
            }
            igual(o.getString("nome"), o.get("esperado"), doc)
            if (o.has("puladas")) assertEquals(o.getString("nome"), o.getInt("puladas"), puladas)
            entradas[o.getString("nome")] = doc
        }
        val efeitos = casos.getJSONArray("efeitos")
        for (k in 0 until efeitos.length()) {
            val e = efeitos.getJSONObject(k)
            igual(e.getString("efeito"), e.get("ajustes"), ComposicaoDaImagem.ajustes(efeito(e.getString("efeito")), e.getDouble("intensidade"), e.getInt("ladoMaior")))
        }
        val proporcoes = casos.getJSONArray("proporcoes")
        for (k in 0 until proporcoes.length()) {
            val p = proporcoes.getJSONObject(k)
            val (w, h) = ComposicaoDaImagem.tamanhoNaProporcao(p.getInt("largura"), p.getInt("altura"), p.getDouble("razao"))
            assertEquals(p.getJSONArray("esperado").getInt(0), w)
            assertEquals(p.getJSONArray("esperado").getInt(1), h)
        }
        val cores = casos.getJSONArray("arcoIris")
        for (k in 0 until cores.length()) {
            val c = cores.getJSONObject(k)
            assertEquals(c.getString("cor"), ComposicaoDaImagem.corDoArcoIris(c.getDouble("matiz"), c.getDouble("luz")))
        }
        val inversos = casos.getJSONArray("inversos")
        for (k in 0 until inversos.length()) {
            val c = inversos.getJSONObject(k)
            val (m, l) = ComposicaoDaImagem.matizELuz(c.getString("cor"))
            assertEquals(c.getString("cor"), c.getJSONArray("matizELuz").getDouble(0), m, 1e-9)
            assertEquals(c.getString("cor"), c.getJSONArray("matizELuz").getDouble(1), l, 1e-9)
        }
    }

    /** Compara JSON do site com o do Kotlin: número com folga, ausente igual a nulo. */
    private fun igual(onde: String, esperado: Any?, obtido: Any?) {
        val e = if (esperado == JSONObject.NULL) null else esperado
        val o = if (obtido == JSONObject.NULL) null else obtido
        when {
            e is Number && o is Number -> assertEquals(onde, e.toDouble(), o.toDouble(), 1e-6)
            e is JSONObject && o is JSONObject -> (e.keys().asSequence() + o.keys().asSequence()).toSet().forEach { igual("$onde.$it", e.opt(it), o.opt(it)) }
            e is JSONArray && o is JSONArray -> {
                assertEquals("$onde (tamanho)", e.length(), o.length())
                for (k in 0 until e.length()) igual("$onde[$k]", e.get(k), o.get(k))
            }
            else -> assertEquals(onde, e, o)
        }
    }
}
