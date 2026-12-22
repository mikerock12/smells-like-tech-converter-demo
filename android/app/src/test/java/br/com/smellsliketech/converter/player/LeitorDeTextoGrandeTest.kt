package br.com.smellsliketech.converter.player

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LeitorDeTextoGrandeTest {
    @Test fun partesRecompoemOTextoSemPartirCaracteres() {
        val texto = buildString { repeat(200_000) { append(if (it % 7 == 0) "😀ç\n" else "ab") } }
        for ((nome, bom) in listOf(
            "UTF-8" to byteArrayOf(), "UTF-8" to byteArrayOf(0xef.toByte(), 0xbb.toByte(), 0xbf.toByte()),
            "UTF-16LE" to byteArrayOf(-1, -2), "UTF-16BE" to byteArrayOf(-2, -1), "UTF-32LE" to byteArrayOf(-1, -2, 0, 0),
        )) {
            val bytes = bom + texto.toByteArray(charset(nome))
            val disposicao = LeitorDeTextoGrande.detectar(bytes.copyOf(4), bytes.size.toLong())
            assertTrue(disposicao.partes > 1)
            val partes = List(disposicao.partes) { LeitorDeTextoGrande.ler({ bytes.inputStream() }, disposicao, it) }
            assertFalse(partes.any { '�' in it })
            assertEquals(nome, texto, partes.joinToString(""))
        }
    }
}

class DocumentoLegadoExatoTest {
    @Test fun codificacaoQueNaoDevolveOsMesmosBytesAbreSoParaLeitura() {
        val bytes = byteArrayOf(0x1b, 0x24, 0x42, 0x46, 0x7c, 0x1b, 0x28, 0x42)
        val exato = DocumentoDeTextoDoPlayer.abrirLegado(bytes, 12, { _, _ -> "日" }, { _, _ -> bytes })
        assertTrue(exato.exato)
        assertArrayEquals(bytes, exato.copia("日"))
        val inexato = DocumentoDeTextoDoPlayer.abrirLegado(bytes, 12, { _, _ -> "日" }, { _, _ -> byteArrayOf(0x46, 0x7c) })
        assertFalse(inexato.exato)
        assertArrayEquals("sem edição devolve o original", bytes, inexato.copia("日"))
        assertThrows(IllegalArgumentException::class.java) { inexato.copia("月") }
    }
}
