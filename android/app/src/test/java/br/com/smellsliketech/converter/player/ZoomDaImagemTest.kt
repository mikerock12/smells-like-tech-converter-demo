package br.com.smellsliketech.converter.player

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

/** Os casos de packages/converter-core/player-zoom-casos.json saem da regra em JS (node scripts/player-zoom-casos.mjs). */
class ZoomDaImagemTest {
    private val casos = JSONObject(File("../../packages/converter-core/player-zoom-casos.json").readText(Charsets.UTF_8))

    @Test
    fun igualAoNucleo() {
        val encaixe = casos.getJSONArray("encaixe")
        for (i in 0 until encaixe.length()) {
            val caso = encaixe.getJSONObject(i)
            val e = caso.getJSONArray("entrada")
            assertEquals("encaixe $i", caso.getDouble("escala"),
                ZoomDaImagem.encaixe(e.getDouble(0), e.getDouble(1), e.getDouble(2), e.getDouble(3), e.getDouble(4), e.getBoolean(5)), 1e-9)
        }
        val roda = casos.getJSONArray("roda")
        for (i in 0 until roda.length()) {
            val caso = roda.getJSONObject(i)
            assertEquals("roda $i", caso.getDouble("fator"), ZoomDaImagem.fatorDaRoda(caso.getDouble("passos")), 1e-9)
        }
        val zoom = casos.getJSONArray("zoom")
        for (i in 0 until zoom.length()) {
            val caso = zoom.getJSONObject(i)
            val e = caso.getJSONArray("entrada")
            val saida = ZoomDaImagem.noPonto(e.getDouble(0), e.getDouble(1), e.getDouble(2), e.getDouble(3), e.getDouble(4), e.getDouble(5))
            assertEquals("zoom $i", caso.getDouble("zoom"), saida.zoom, 1e-9)
            assertEquals("panX $i", caso.getDouble("panX"), saida.panX, 1e-9)
            assertEquals("panY $i", caso.getDouble("panY"), saida.panY, 1e-9)
        }
    }
}
