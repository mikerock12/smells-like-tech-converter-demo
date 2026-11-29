package br.com.smellsliketech.converter.imagem

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Retoques e maquiagem: as camadas do Android são as mesmas do JS (imagem-retoques-casos.json). */
class RetoquesDaImagemTest {
    private val raiz = File("../../packages/converter-core")
    private val retoques = RetoquesDaImagem(JSONObject(File(raiz, "imagem-retoques.json").readText()))
    private val casos = JSONObject(File(raiz, "imagem-retoques-casos.json").readText())

    /** Igualdade profunda, com os números comparados pelo valor (1 e 1.0 são iguais). */
    private fun mesmo(a: Any?, b: Any?): Boolean = when {
        (a == null || a == JSONObject.NULL) && (b == null || b == JSONObject.NULL) -> true
        a is Number && b is Number -> a.toDouble() == b.toDouble()
        a is JSONObject && b is JSONObject -> a.keys().asSequence().toSet() == b.keys().asSequence().toSet() && a.keys().asSequence().all { mesmo(a.opt(it), b.opt(it)) }
        a is org.json.JSONArray && b is org.json.JSONArray -> a.length() == b.length() && (0 until a.length()).all { mesmo(a.opt(it), b.opt(it)) }
        else -> a == b
    }

    private fun igual(esperado: JSONObject, obtido: JSONObject, onde: String) =
        assertTrue("$onde\nesperado $esperado\nobtido   $obtido", mesmo(esperado, obtido))

    @Test fun assetEmDia() {
        assertEquals("copie packages/converter-core/imagem-retoques.json para os assets",
            File(raiz, "imagem-retoques.json").readText().replace("\r\n", "\n"),
            File("src/main/assets/imagem-retoques.json").readText().replace("\r\n", "\n"))
    }

    @Test fun retoquesEMaquiagensIguaisAoJs() {
        val canvas = casos.getJSONObject("canvas")
        val foto = casos.getJSONObject("foto")
        val lista = casos.getJSONArray("retoques")
        assertEquals(lista.length(), retoques.retoques.size)
        for (i in 0 until lista.length()) {
            val r = lista.getJSONObject(i)
            val id = r.getString("id")
            igual(r.getJSONObject("camada"), retoques.camada(id, foto, canvas, "r-$id"), id)
        }
        val maquiagens = casos.getJSONArray("maquiagens")
        for (i in 0 until maquiagens.length()) {
            val m = maquiagens.getJSONObject(i)
            val id = m.getString("id")
            val esperadas = m.getJSONArray("camadas")
            val obtidas = retoques.maquiagem(id, foto, canvas, List(esperadas.length()) { "m-$id-$it" })
            assertEquals(esperadas.length(), obtidas.size)
            for (j in obtidas.indices) igual(esperadas.getJSONObject(j), obtidas[j], "$id[$j]")
        }
        val doc = DocumentoDeImagem.novo("t", 640, 480)
        doc.getJSONArray("layers").put(foto).put(retoques.camada("batom", foto, canvas, "b1")).put(retoques.camada("olheiras", foto, canvas, "o1"))
        DocumentoDeImagem.conferir(doc)
        assertThrows(IllegalArgumentException::class.java) { retoques.camada("nada", foto, canvas, "x") }
        assertEquals(true, RetoquesDaImagem.apagarNaMascara(false, true))
    }
}
