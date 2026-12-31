package br.com.smellsliketech.converter.dublagem

import org.junit.Assert.assertEquals
import org.junit.Test

class FalasSemVozTest {
    private fun fala(a: Double, b: Double, frase: Pair<Double, Double>? = null) = FalaDublada(a, b, "x", emptyList(), frase)

    @Test fun soFicaComAVozOriginalOQueNinguemDisse() {
        val falas = listOf(fala(0.0, 1.0, 0.0 to 3.0), fala(2.0, 3.0, 0.0 to 3.0), fala(4.0, 5.0), fala(6.0, 7.0), fala(8.0, 9.0))
        // A segunda parte ficou sem palavras porque a primeira diz a frase toda; a quarta não teve tradução; a quinta não teve voz.
        assertEquals(listOf(3, 4), RegrasDaDublagem.semVoz(falas, arrayOf("tudo", "", "ok", null, "sem voz"), doubleArrayOf(1.0, 0.0, 1.0, 0.0, 0.0)))
    }

    @Test fun oLimiteDaFalaTemFolgaParaVozLenta() {
        assertEquals(50, Dublagem.quadrosDaVoz(0.2))
        assertEquals(162, Dublagem.quadrosDaVoz(4.0))
        assertEquals(320, Dublagem.quadrosDaVoz(60.0))
    }
}
