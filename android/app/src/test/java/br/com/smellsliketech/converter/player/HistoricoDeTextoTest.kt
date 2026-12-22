package br.com.smellsliketech.converter.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class HistoricoDeTextoTest {
    @Test fun agrupaDigitacaoESeparaSubstituicoes() {
        val historico = HistoricoDeTexto("a")
        historico.registrar("ab", 0)
        historico.registrar("abc", 500)
        historico.registrar("ABC", 600, agrupar = false)
        assertEquals("abc", historico.desfazer())
        assertEquals("a", historico.desfazer())
        assertFalse(historico.podeDesfazer)
        assertEquals("abc", historico.refazer())
        historico.registrar("abcd", 9000)
        assertFalse(historico.podeRefazer)
        assertNull(HistoricoDeTexto("x").desfazer())
    }

    @Test fun orcamentoGuardaOUltimoPassoEPosicaoContaCaracteres() {
        val historico = HistoricoDeTexto("", orcamento = 10)
        for (tamanho in 1..8) historico.registrar("x".repeat(tamanho), tamanho * 5000L)
        var passos = 0
        while (historico.desfazer() != null) passos++
        assertEquals(1, passos)
        assertEquals(2 to 3, HistoricoDeTexto.posicao("😀a\rbç", 6))
        assertEquals(3 to 1, HistoricoDeTexto.posicao("a\r\nb\nc", 5))
        assertEquals(1 to 1, HistoricoDeTexto.posicao("abc", -4))
    }

    @Test fun ferramentasCodificamArgumentosELeemRespostas() {
        var recebido: Triple<Int, String, ByteArray>? = null
        val ferramentas = FerramentasDeTexto { op, texto, argumento ->
            recebido = Triple(op, String(texto), argumento)
            val saida = ByteBuffer.allocate(1 + 4 * 5 + 3).order(ByteOrder.LITTLE_ENDIAN)
            when (op) {
                1 -> saida.put(0).putInt(2).putInt(0).putInt(1).putInt(3).putInt(5)
                2 -> saida.put(0).putInt(1).put("x".toByteArray())
                else -> saida.put(3).putInt(4).putInt(5)
            }
            saida.array().copyOf(saida.position())
        }
        assertEquals(listOf(0 until 1, 3 until 5), ferramentas.buscar("abcde", "a", FerramentasDeTexto.REGEX).trechos)
        assertEquals(1, recebido!!.first)
        assertEquals(FerramentasDeTexto.Substituicao(0, 1, "x"), ferramentas.substituir("a", "a", "x", 0, somente = 2))
        val argumento = ByteBuffer.wrap(recebido!!.third).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0, argumento.get().toInt())
        assertEquals(2, argumento.int)
        assertEquals(1, argumento.int)
        assertEquals(FerramentasDeTexto.Json(3, null, 4, 5), ferramentas.json("{", 2))
    }
}
