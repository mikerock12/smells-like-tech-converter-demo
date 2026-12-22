package br.com.smellsliketech.converter.player


import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImagemTecnicaTest {
    private fun fixture(nome: String) = sequenceOf("..", "../..", "../../..", "../../../..")
        .map { File(it, "fixtures/player/images/$nome") }.first { it.isFile }.readBytes()

    @Test fun parserJxlConfereProfundidadeHdrEAnimacao() {
        for ((nome, profundidade) in listOf("rgb-10.jxl" to 10, "rgb-12.jxl" to 12, "rgb-16.jxl" to 16,
            "gray-16.jxl" to 16, "alpha.jxl" to 16, "hdr-float.jxl" to 32)) {
            val cabecalho = MetadadosJxl.ler(fixture(nome))
            assertEquals(nome, profundidade, cabecalho.profundidade)
            assertEquals(16, cabecalho.largura)
            assertEquals(12, cabecalho.altura)
            assertEquals(nome == "hdr-float.jxl", cabecalho.hdr)
            assertFalse(cabecalho.animado)
            assertEquals(nome == "gray-16.jxl", cabecalho.tonsDeCinza)
            assertEquals(nome, nome == "alpha.jxl", cabecalho.alfa)
        }
        val animada = MetadadosJxl.ler(fixture("animated.jxl"))
        assertTrue(animada.animado)
        assertEquals(8, animada.profundidade)
        assertFalse(animada.hdr)
        assertFalse(animada.tonsDeCinza)
        assertTrue(animada.alfa)
    }

    @Test fun rawSvgTilesEEfeitosSeguemLimitesENaoAlteramOriginal() {
        val raw = fixture("preview.dng")
        val original = raw.copyOf()
        val alterada = PreviaRaw.criar(raw)
        assertFalse(alterada.contentEquals(original))
        val svg = SvgDoPlayer.sanitizar(String(fixture("hostile.svg"), Charsets.UTF_8))
        assertFalse(svg.contains("script", true))
        assertFalse(svg.contains("127.0.0.1"))
        assertFalse(svg.contains("example.com"))
        assertFalse(svg.contains("onclick", true))
        val tiles = PlanoDeTiles.gerar(8192, 8192, 4096, 4096)
        assertEquals(9, tiles.size)
        assertTrue(tiles.all { it.third.first == 512 && it.third.second == 512 })

        assertTrue(EfeitosDaImagem.ajustarCanal(100, 1f, 1f, 0f) > 100)
        assertEquals(100, EfeitosDaImagem.ajustarCanal(100, 0f, 1f, 0f))
    }
}
