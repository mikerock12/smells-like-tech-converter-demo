package br.com.smellsliketech.converter.player

import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerImagemRuntimeTest {
    private val contexto get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun abrir(nome: String, formato: Int): ImagemAberta {
        val uri = InstrumentationRegistry.getInstrumentation().context.assets.open(nome).use { entrada ->
            val destino = java.io.File(contexto.cacheDir, nome)
            destino.outputStream().use { saida -> entrada.copyTo(saida) }
            Uri.fromFile(destino)
        }
        return runBlocking { DecodificadorDeImagem.abrir(contexto, Fonte(uri, nome, formato)) }
    }

    @Test fun jxlRealConfereProfundidadeAlfaGrayHdrEAnimacao() {

        for ((nome, profundidade) in listOf("rgb-10.jxl" to 10, "rgb-12.jxl" to 12, "rgb-16.jxl" to 16,
            "gray-16.jxl" to 16, "alpha.jxl" to 16, "hdr-float.jxl" to 32)) {
            val imagem = abrir(nome, 0x305)
            assertEquals(nome, profundidade, imagem.profundidade)
            assertEquals(1, imagem.quadros.size)
            assertTrue(imagem.quadros.first().bitmap.width > 0)
            if (nome == "rgb-10.jxl") {
                val pixel = imagem.quadros.first().bitmap.getPixel(15, 0)
                assertEquals(255, android.graphics.Color.red(pixel))
                assertEquals(0, android.graphics.Color.green(pixel))
                assertTrue("pixel=$pixel", android.graphics.Color.red(pixel) != android.graphics.Color.blue(pixel))
            }
            if (nome == "gray-16.jxl") assertTrue(imagem.tonsDeCinza)
            else assertFalse("$nome pixel=${imagem.quadros.first().bitmap.getPixel(15, 0)}", imagem.tonsDeCinza)
            assertEquals(nome, nome == "alpha.jxl", imagem.alfa)
            assertEquals(nome == "hdr-float.jxl", imagem.hdr)
        }
        val animada = abrir("animated.jxl", 0x305)
        assertEquals(3, animada.quadros.size)
        assertEquals(listOf(80, 120, 160), animada.quadros.map { it.duracaoMs })
    }

    @Test fun tiffAvifPsdRawSvgEGrandeAbremComOrcamento() {
        assertEquals(3, abrir("multipage.tiff", 0x308).quadros.size)
        assertEquals(3, abrir("animated.avif", 0x306).quadros.size)
        assertTrue(abrir("composite.psd", 0x30c).previaEmbutida)
        assertTrue(abrir("preview.dng", 0x308).previaEmbutida)
        assertTrue(abrir("hostile.svg", 0x30b).quadros.first().bitmap.width > 0)
        val grande = abrir("large-67mp.png", 0x302)
        assertTrue(grande.quadros.first().bitmap.width <= 1600 && grande.quadros.first().bitmap.height <= 1600)
    }

    @Test fun heicEstaticoTambemAbre() {
        assertTrue(abrir("static.heic", 0x307).quadros.first().bitmap.width > 0)
    }
}
