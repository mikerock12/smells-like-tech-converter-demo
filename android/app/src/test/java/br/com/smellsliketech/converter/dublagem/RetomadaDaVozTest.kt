package br.com.smellsliketech.converter.dublagem

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RetomadaDaVozTest {
    @Test fun retomadaNaoRepeteAsSementesEContinuaLimitada() {
        assertEquals(listOf(6, 6, 6, 6, 8, 8, 10), listOf(0, 3, 4, 5, 6, 7, 8).map { Dublagem.limiteDeTentativas(it) })
    }

    @Test fun referenciaExigeOutraFalaClaraDaMesmaPessoa() {
        val pessoas = listOf(0, 1, 0, 0, 0, 0, 0)
        val duracoes = doubleArrayOf(4.0, 5.0, 0.8, 3.0, 1.2, 2.0, 13.0)
        val notas = doubleArrayOf(1.0, 1.0, 1.0, 0.7, 0.9, 0.8, 1.0)
        assertEquals(5, Dublagem.referenciaClara(0, pessoas, duracoes, notas))
        assertNull(Dublagem.referenciaClara(1, pessoas, duracoes, notas))
    }
}
