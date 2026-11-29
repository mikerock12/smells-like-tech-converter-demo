package br.com.smellsliketech.converter.imagem

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * A matemática de pixel e o documento do editor de imagem são os mesmos do site e do Windows:
 * imagem-casos.json (node scripts/imagem-casos.mjs) traz o esperado calculado em JS.
 */
class AjustesDaImagemTest {
    private val casos = JSONObject(File("../../packages/converter-core/imagem-casos.json").readText())

    @Test fun coresBatemComOJs() {
        val lista = casos.getJSONArray("cor")
        for (i in 0 until lista.length()) {
            val caso = lista.getJSONObject(i)
            val a = Ajustes.de(caso.getJSONObject("ajustes"))
            val cores = caso.getJSONArray("cores")
            for (j in 0 until cores.length()) {
                val e = cores.getJSONObject(j).getJSONArray("entrada")
                val s = cores.getJSONObject(j).getJSONArray("saida")
                val o = AjustesDaImagem.ajustarCor(e.getDouble(0), e.getDouble(1), e.getDouble(2), a)
                for (k in 0..2) assertEquals("${caso.getJSONObject("ajustes")} $e", s.getDouble(k), o[k], 1e-9)
            }
        }
    }

    @Test fun imagensBatemComOJs() {
        val w = casos.getInt("largura")
        val h = casos.getInt("altura")
        val semente = casos.getLong("semente").toInt()
        val base = casos.getJSONArray("base").let { a -> ByteArray(a.length()) { a.getInt(it).toByte() } }
        val imagens = casos.getJSONArray("imagens")
        for (i in 0 until imagens.length()) {
            val caso = imagens.getJSONObject(i)
            val pixels = base.copyOf()
            AjustesDaImagem.aplicar(pixels, w, h, Ajustes.de(caso.getJSONObject("ajustes")), semente)
            val esperado = caso.getJSONArray("saida").let { a -> ByteArray(a.length()) { a.getInt(it).toByte() } }
            assertArrayEquals(caso.getJSONObject("ajustes").toString(), esperado, pixels)
        }
    }

    @Test fun desfoqueDaPreviaSeAproximaDaExportacaoEPreservaAlfa() {
        val w = 240
        val h = 160
        val imagem = ByteArray(w * h * 4) { i ->
            val x = i / 4 % w
            when (i % 4) {
                0 -> if (x < w / 2) 20 else 220
                1 -> x
                2 -> w - x
                else -> 40 + x / 2
            }.toByte()
        }
        val exportacao = imagem.copyOf()
        val previa = imagem.copyOf()
        val a = Ajustes(desfoque = 60.0)
        AjustesDaImagem.aplicar(exportacao, w, h, a, 0)
        AjustesDaImagem.aplicar(previa, w, h, a, 0, previa = true)
        for (i in imagem.indices) {
            if (i % 4 == 3) assertEquals(imagem[i], previa[i])
            else assertTrue(kotlin.math.abs((exportacao[i].toInt() and 255) - (previa[i].toInt() and 255)) <= 8)
        }
        assertTrue(previa[4 * (w / 2)] != imagem[4 * (w / 2)])
    }

    @Test fun mascarasRuidoSementesEPerspectivaBatemComOJs() {
        val mascaras = casos.getJSONArray("mascaras")
        for (i in 0 until mascaras.length()) {
            val caso = mascaras.getJSONObject(i)
            val pontos = caso.getJSONArray("pontos")
            for (j in 0 until pontos.length()) {
                val p = pontos.getJSONObject(j)
                assertEquals(p.getDouble("v"), AjustesDaImagem.cobertura(caso.getJSONObject("mascara"), p.getDouble("x"), p.getDouble("y")), 1e-9)
            }
        }
        val ruido = casos.getJSONArray("ruido")
        for (i in 0 until ruido.length()) {
            val r = ruido.getJSONObject(i)
            assertEquals(r.getDouble("v"), AjustesDaImagem.ruido(r.getInt("x"), r.getInt("y"), r.getLong("semente").toInt()), 0.0)
        }
        val sementes = casos.getJSONArray("sementes")
        for (i in 0 until sementes.length()) {
            val s = sementes.getJSONObject(i)
            assertEquals(s.getLong("semente").toInt(), AjustesDaImagem.semente(s.getString("id")))
        }
        val p8 = casos.getJSONObject("perspectiva")
        val d = p8.getJSONArray("deslocamentos").let { a -> DoubleArray(a.length()) { a.getDouble(it) } }
        val (w, h) = p8.getDouble("largura") to p8.getDouble("altura")
        val m = AjustesDaImagem.homografia(w, h, AjustesDaImagem.cantosDaPerspectiva(w, h, d))
        val esperada = p8.getJSONArray("matriz")
        for (i in 0 until 9) assertEquals("matriz[$i]", esperada.getDouble(i), m[i], 1e-9)
    }

    @Test fun ajustesIdaEVoltaPeloJson() {
        val a = Ajustes(exposicao = 0.5, curvas = Curvas(listOf(doubleArrayOf(0.0, 0.0), doubleArrayOf(1.0, 0.9)), null, null, null),
            hsl = List(8) { FaixaHsl(it.toDouble(), 0.1, -0.1) }, granulacao = 0.3)
        val lido = Ajustes.de(a.json())
        assertEquals(0.5, lido.exposicao, 0.0)
        assertEquals(0.9, lido.curvas!!.rgb!![1][1], 0.0)
        assertEquals(a.hsl, lido.hsl)
        assertTrue(Ajustes.de(Ajustes.NEUTROS).neutro)
    }
}

class DocumentoDeImagemTest {
    private fun v1() = JSONObject("""{"schemaVersion":1,"documentId":"doc-1","title":"Foto","canvas":{"width":32,"height":24,"colorSpace":"sRGB","pixelFormat":"RGBA8"},
        "layers":[{"id":"l1","nome":"Foto","tipo":"foto","asset":"${"a".repeat(64)}","cor":"#ffffff","tamanho":48,"x":0,"y":0,"escala":1,"angulo":0,"opacidade":1,"visivel":true,"exposicao":0.5,"contraste":1.2,"saturacao":0.8},
        {"id":"l2","nome":"Título","tipo":"texto","texto":"Oi","cor":"#ff0000","tamanho":30,"x":4,"y":4,"escala":1,"angulo":0,"opacidade":0.5,"visivel":true,"exposicao":0,"contraste":1,"saturacao":1}]}""")

    @Test fun v1MigraParaV2() {
        val v2 = DocumentoDeImagem.migrar(v1())
        assertEquals(2, v2.getInt("schemaVersion"))
        val foto = v2.getJSONArray("layers").getJSONObject(0)
        assertEquals(0.5, foto.getJSONObject("ajustes").getDouble("exposicao"), 0.0)
        assertEquals(1.2, foto.getJSONObject("ajustes").getDouble("contraste"), 0.0)
        assertTrue(!foto.has("exposicao"))
        assertEquals("normal", v2.getJSONArray("layers").getJSONObject(1).getString("mistura"))
        DocumentoDeImagem.conferir(v2)
    }

    @Test fun v2SemOsNulosDoWindowsECompletado() {
        val doc = DocumentoDeImagem.novo("Arte", 40, 30)
        val forma = DocumentoDeImagem.camadaNova("forma", "Caixa", "l3")
        forma.getJSONObject("forma").put("preenchimento", JSONObject.NULL)
        doc.getJSONArray("layers").put(DocumentoDeImagem.camadaNova("texto", "Título", "l2")).put(forma)
        DocumentoDeImagem.conferir(doc)
        // O serializador do Windows omite as chaves nulas.
        fun semNulos(v: Any): Any = when (v) {
            is JSONObject -> JSONObject().also { o -> for (k in v.keys()) if (!v.isNull(k)) o.put(k, semNulos(v.get(k))) }
            is JSONArray -> JSONArray((0 until v.length()).map { semNulos(v.get(it)) })
            else -> v
        }
        val lido = DocumentoDeImagem.migrar(semNulos(doc) as JSONObject)
        DocumentoDeImagem.conferir(lido)
        assertEquals(doc.toString().length, lido.toString().length)
    }

    @Test fun recorteEGiroLevamAsMascaras() {
        val doc = DocumentoDeImagem.novo("Arte", 40, 30)
        val c = DocumentoDeImagem.camadaNova("forma", "Caixa", "l1").put("x", 10.0).put("y", 5.0)
            .put("mascara", JSONObject().put("tipo", "radial").put("invertida", false).put("cx", 20.0).put("cy", 10.0).put("rx", 8.0).put("ry", 4.0).put("suavidade", 0.5))
        doc.getJSONArray("layers").put(c)
        val recortado = DocumentoDeImagem.recortar(doc, 4, 2, 6, 3)
        val r = recortado.getJSONArray("layers").getJSONObject(0)
        assertEquals(30, recortado.getJSONObject("canvas").getInt("width"))
        assertEquals(6.0, r.getDouble("x"), 0.0)
        assertEquals(16.0, r.getJSONObject("mascara").getDouble("cx"), 0.0)
        val girado = DocumentoDeImagem.girar90(doc)
        val g = girado.getJSONArray("layers").getJSONObject(0)
        assertEquals(30, girado.getJSONObject("canvas").getInt("width"))
        assertEquals(40, girado.getJSONObject("canvas").getInt("height"))
        assertEquals(25.0, g.getDouble("x"), 0.0)
        assertEquals(10.0, g.getDouble("y"), 0.0)
        assertEquals(90.0, g.getDouble("angulo"), 0.0)
        assertEquals(4.0, g.getJSONObject("mascara").getDouble("rx"), 0.0)
        assertThrows(IllegalArgumentException::class.java) { DocumentoDeImagem.recortar(doc, 20, 0, 20, 0) }
    }

    @Test fun recusaODocumentoForaDasRegras() {
        val doc = DocumentoDeImagem.novo("Arte", 40, 30)
        doc.getJSONArray("layers").put(DocumentoDeImagem.camadaNova("forma", "Caixa", "l1").put("mistura", "javascript:alert(1)"))
        assertThrows(IllegalArgumentException::class.java) { DocumentoDeImagem.conferir(doc) }
        val ruim = DocumentoDeImagem.novo("Arte", 40, 30)
        val c = DocumentoDeImagem.camadaNova("forma", "Caixa", "l1")
        c.getJSONObject("ajustes").put("curvas", JSONObject().put("rgb", JSONArray("[[0,0],[0,1]]")))
        ruim.getJSONArray("layers").put(c)
        assertThrows(IllegalArgumentException::class.java) { DocumentoDeImagem.conferir(ruim) }
    }
}
