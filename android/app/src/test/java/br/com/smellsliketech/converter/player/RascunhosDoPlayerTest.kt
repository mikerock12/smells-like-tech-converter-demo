package br.com.smellsliketech.converter.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RascunhosDoPlayerTest {
    @get:Rule val pasta = TemporaryFolder()

    @Test fun rascunhosFicamPorArquivoExpiramENuncaSubstituemOTextoAberto() {
        val bytes = "original\n".toByteArray()
        val chave = RascunhosDoPlayer.chave(bytes, "notas.txt")
        assertTrue(chave.matches(Regex("[0-9a-f]{64}")))
        assertEquals(chave, RascunhosDoPlayer.chave(bytes.copyOf(), "notas.txt"))
        assertNotEquals(chave, RascunhosDoPlayer.chave(bytes, "notas.txt", 1))
        assertNotEquals(chave, RascunhosDoPlayer.chave("outro\n".toByteArray(), "notas.txt"))

        val rascunhos = RascunhosDoPlayer(pasta.root)
        val agora = 2_000_000_000_000L
        rascunhos.guardar(RascunhoDoPlayer(chave, "notas.txt", "editado ✓ 世\n", agora))
        assertEquals("editado ✓ 世\n", rascunhos.recuperar(chave, "original\n", agora)?.texto)
        assertNull(rascunhos.recuperar(chave, "editado ✓ 世\n", agora))
        assertNull(rascunhos.recuperar(chave, "original\n", agora))

        val vencido = agora - RascunhosDoPlayer.IDADE_MAXIMA - 1
        rascunhos.guardar(RascunhoDoPlayer(chave, "notas.txt", "antigo", vencido))
        assertNull(rascunhos.recuperar(chave, "original\n", agora))

        val chaves = List(RascunhosDoPlayer.LIMITE_DE_RASCUNHOS + 5) { RascunhosDoPlayer.chave(byteArrayOf(it.toByte()), "$it.txt") }
        chaves.forEachIndexed { indice, item -> rascunhos.guardar(RascunhoDoPlayer(item, "$indice.txt", "$indice", agora + indice)) }
        assertEquals(RascunhosDoPlayer.LIMITE_DE_RASCUNHOS, pasta.root.listFiles { f -> f.name.endsWith(".rascunho") }!!.size)
        assertTrue(pasta.root.listFiles { f -> f.name.endsWith(".tmp") }!!.isEmpty())
        assertNull(rascunhos.recuperar(chaves.first(), "", agora))
        assertNotNull(rascunhos.recuperar(chaves.last(), "", agora))
    }

    @Test fun arquivoCorrompidoOuChaveEstranhaSaoRecusados() {
        val rascunhos = RascunhosDoPlayer(pasta.root)
        val chave = RascunhosDoPlayer.chave(byteArrayOf(1), "a.txt")
        pasta.root.resolve("$chave.rascunho").writeBytes(byteArrayOf(0, 0, 0, 1, 2))
        assertNull(rascunhos.recuperar(chave, "", 0))
        assertThrows(IllegalArgumentException::class.java) { rascunhos.apagar("../fora") }
    }
}
