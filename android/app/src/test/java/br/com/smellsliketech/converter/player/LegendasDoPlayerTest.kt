package br.com.smellsliketech.converter.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class LegendasDoPlayerTest {
    private val fala = Fala(1_000_000, 3_000_000, "Olá mundo")

    @Test
    fun divideUneEConfereTempos() {
        val (divididas, indice) = Legendas.alterar(listOf(fala), 0, fala, 2_000_000, 3)
        assertEquals(0, indice)
        assertEquals(listOf(Fala(1_000_000, 2_000_000, "Olá"), Fala(2_000_000, 3_000_000, "mundo")), divididas)
        assertThrows(ErroDeLegenda::class.java) { Legendas.alterar(listOf(fala), 0, fala, 2_000_000, 0) }
        assertThrows(ErroDeLegenda::class.java) { Legendas.alterar(listOf(fala), 0, fala.copy(fim = 1)) }
        assertThrows(ErroDeLegenda::class.java) { Legendas.alterar(listOf(fala), 0, fala.copy(texto = "a\n\nb")) }
        assertEquals(listOf(Fala(1_000_000, 3_000_000, "Olá\nmundo")), Legendas.unir(divididas, 0).first)
    }

    @Test
    fun ajusteBuscaETempoDigitado() {
        val trilha = TrilhaDeLegenda("a", 1, listOf(fala), AjusteDaLegenda(-500_000, 1.0))
        assertEquals(1, Legendas.ativas(trilha, 600_000).size)
        assertEquals(0, Legendas.ativas(trilha, 2_600_000).size)
        assertEquals(listOf(0), Legendas.buscar(listOf(Fala(0, 1, "Ação rápida"), Fala(1, 2, "outra")), "ACAO"))
        assertEquals(3_723_456_000L, Legendas.lerTempo("1:02:03.456"))
        assertEquals(83_500_000L, Legendas.lerTempo("1:23,5"))
        assertEquals(1_250_000L, Legendas.lerTempo("1.25"))
        assertNull(Legendas.lerTempo("1:75"))
        assertNull(Legendas.lerTempo("-1"))
        assertEquals("1:02:03.456", Legendas.relogio(3_723_456_000))
    }

    @Test
    fun amostrasTx3gViramFalasAteAProxima() {
        fun amostra(texto: String) = texto.toByteArray().let { byteArrayOf((it.size shr 8).toByte(), it.size.toByte()) + it }
        val falas = Legendas.deTx3g(listOf(500_000L to amostra("Olá"), 1_200_000L to amostra(""), 1_400_000L to amostra("fim")), 2_000_000)
        assertEquals(listOf(Fala(500_000, 1_200_000, "Olá"), Fala(1_400_000, 2_000_000, "fim")), falas)
    }
}
