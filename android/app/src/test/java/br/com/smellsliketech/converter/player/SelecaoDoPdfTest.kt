package br.com.smellsliketech.converter.player

import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

/** Os casos de packages/converter-core/pdf-selecao-casos.json saem da regra em JS (node scripts/pdf-selecao-casos.mjs). */
class SelecaoDoPdfTest {
    private val casos = JSONObject(File("../../packages/converter-core/pdf-selecao-casos.json").readText(Charsets.UTF_8)).getJSONArray("casos")

    private fun glifos(lista: JSONArray) = List(lista.length()) { i ->
        val g = lista.getJSONObject(i)
        GlifoDoPdf(g.getString("t"), g.getDouble("x"), g.getDouble("y"), g.getDouble("w"), g.getDouble("h"))
    }

    @Test
    fun consultasEIntervalosIguaisAoNucleo() {
        var conferidos = 0
        for (c in 0 until casos.length()) {
            val caso = casos.getJSONObject(c)
            val nome = caso.getString("nome")
            val pagina = glifos(caso.getJSONArray("glifos"))
            val consultas = caso.getJSONArray("consultas")
            for (q in 0 until consultas.length()) {
                val consulta = consultas.getJSONObject(q)
                val indice = SelecaoDoPdf.glifoNoPonto(pagina, consulta.getDouble("x"), consulta.getDouble("y"))
                assertEquals("$nome glifo $q", consulta.getInt("glifo"), indice)
                val palavra = consulta.getJSONArray("palavra")
                assertEquals("$nome palavra $q", palavra.getInt(0) to palavra.getInt(1), SelecaoDoPdf.palavraEm(pagina, indice))
                conferidos++
            }
            val intervalos = caso.getJSONArray("intervalos")
            for (k in 0 until intervalos.length()) {
                val intervalo = intervalos.getJSONObject(k)
                val (a, b) = intervalo.getInt("inicio") to intervalo.getInt("fim")
                assertEquals("$nome texto $k", intervalo.getString("texto"), SelecaoDoPdf.texto(pagina, a, b))
                val esperadas = intervalo.getJSONArray("retangulos")
                val caixas = SelecaoDoPdf.retangulos(pagina, a, b)
                assertEquals("$nome retângulos $k", esperadas.length(), caixas.size)
                for (r in caixas.indices) {
                    val e = esperadas.getJSONObject(r)
                    assertEquals(e.getDouble("x"), caixas[r].x, 1e-9)
                    assertEquals(e.getDouble("y"), caixas[r].y, 1e-9)
                    assertEquals(e.getDouble("w"), caixas[r].w, 1e-9)
                    assertEquals(e.getDouble("h"), caixas[r].h, 1e-9)
                }
                conferidos++
            }
        }
        assertEquals(36, conferidos)
    }
}
