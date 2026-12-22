package br.com.smellsliketech.converter.figurinhas

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Uma ou duas figurinhas: o pacote vai ao WhatsApp completado com cópias (28/11/2026). */
class UmaFigurinhaTest {
    private fun pacote(n: Int) = PacoteDeFigurinhas("p", "Pacote", "Autor", false, 1,
        (1..n).map { Figurinha("%02d.webp".format(it), listOf("😀")) })

    @Test
    fun umaFigurinhaViraTresParaOWhatsApp() {
        val lista = pacote(1).figurinhasParaOWhatsApp
        assertEquals(listOf("01.webp", "01-copia2.webp", "01-copia3.webp"), lista.map { it.arquivo })
        assertTrue(pacote(1).prontoParaWhatsApp)
        assertEquals(2, pacote(1).copiasParaOMinimo)
    }

    @Test
    fun duasFigurinhasGanhamUmaCopiaETresNenhuma() {
        assertEquals(listOf("01.webp", "02.webp", "01-copia2.webp"), pacote(2).figurinhasParaOWhatsApp.map { it.arquivo })
        assertEquals(pacote(3).figurinhas, pacote(3).figurinhasParaOWhatsApp)
    }

    @Test
    fun copiaDoSomAcompanhaAImagemSemDuplicarOArquivo() {
        val misto = pacote(2).copy(figurinhas = listOf(
            Figurinha("01.webp", listOf("😀"), EstadoDoSom.PRONTO),
            Figurinha("02.webp", listOf("😀")),
        ))
        assertTrue(misto.temSom)
        assertEquals(listOf("01.opus", null, "01-copia2.opus"), misto.figurinhasParaOWhatsApp.map { it.nomeDoSom })
        assertEquals("01.opus", PacoteDeFigurinhas.original("01-copia2.opus"))
    }

    @Test
    fun pacoteVazioNaoVai() {
        assertFalse(pacote(0).prontoParaWhatsApp)
        assertTrue(pacote(0).figurinhasParaOWhatsApp.isEmpty())
    }

    @Test
    fun copiaApontaParaOOriginalENadaMais() {
        assertEquals("01.webp", PacoteDeFigurinhas.original("01-copia2.webp"))
        assertEquals("01.webp", PacoteDeFigurinhas.original("01-copia3.webp"))
        assertEquals("01-copia4.webp", PacoteDeFigurinhas.original("01-copia4.webp"))
        assertEquals("../x.webp", PacoteDeFigurinhas.original("../x.webp"))
    }
}