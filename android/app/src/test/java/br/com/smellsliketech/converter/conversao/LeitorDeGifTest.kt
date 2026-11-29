package br.com.smellsliketech.converter.conversao

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File
import java.util.Base64

/**
 * O leitor de GIF entrega os mesmos quadros compostos que o Pillow: 256 cores (LZW até 12 bits),
 * quadros parciais com transparência, entrelaçado e repetições. Os GIFs e o esperado saem de
 * src/test/resources/gif/gerar.py.
 */
class LeitorDeGifTest {
    private val pasta = File("src/test/resources/gif")

    @Test fun quadrosIguaisAoPillow() {
        val casos = JSONArray(File(pasta, "casos.json").readText())
        for (i in 0 until casos.length()) {
            val caso = casos.getJSONObject(i)
            val nome = caso.getString("arquivo")
            val leitor = LeitorDeGif(File(pasta, nome).readBytes())
            val esperados = caso.getJSONArray("quadros")
            var n = 0
            val total = leitor.ler { tela, ms ->
                val e = esperados.getJSONObject(n)
                val rgba = Base64.getDecoder().decode(e.getString("rgba"))
                for (p in tela.indices) {
                    val a = rgba[p * 4 + 3].toInt() and 255
                    val esperado = if (a == 0) 0 else (a shl 24) or ((rgba[p * 4].toInt() and 255) shl 16) or
                        ((rgba[p * 4 + 1].toInt() and 255) shl 8) or (rgba[p * 4 + 2].toInt() and 255)
                    val obtido = if (tela[p] ushr 24 == 0) 0 else tela[p]
                    assertEquals("$nome quadro $n pixel $p", Integer.toHexString(esperado), Integer.toHexString(obtido))
                }
                val msEsperado = e.getInt("ms").let { if (it <= 10) 100 else it }
                assertEquals("$nome quadro $n", msEsperado, ms)
                n++
            }
            assertEquals(nome, esperados.length(), total)
            assertEquals(caso.getInt("largura"), leitor.largura)
            assertEquals(caso.getInt("altura"), leitor.altura)
            if (!caso.isNull("repeticoes")) assertEquals(nome, caso.getInt("repeticoes"), leitor.repeticoes)
        }
    }

    @Test fun recusaOQueNaoEGifOuPassaDoLimite() {
        assertThrows(IllegalArgumentException::class.java) { LeitorDeGif("PNG nada".toByteArray()).ler { _, _ -> } }
        val gif = File(pasta, "ruido-256.gif").readBytes()
        assertThrows(IllegalArgumentException::class.java) { LeitorDeGif(gif, maxPixels = 100).ler { _, _ -> } }
        assertThrows(IllegalArgumentException::class.java) { LeitorDeGif(gif, maxQuadros = 2).ler { _, _ -> } }
        assertThrows(IllegalArgumentException::class.java) { LeitorDeGif(gif.copyOf(60)).ler { _, _ -> } }
    }
}
