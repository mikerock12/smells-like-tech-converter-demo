package br.com.smellsliketech.converter.conversao

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class JpegXlNoAparelhoTest {
    @Test fun codecDaOficinaPreservaPixelsETransparencia() = runBlocking {
        val contexto = InstrumentationRegistry.getInstrumentation().targetContext
        val arquivo = File.createTempFile("teste-jxl-", ".bin", contexto.cacheDir)
        val original = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
        val pixels = intArrayOf(Color.RED, Color.argb(128, 0, 255, 0), Color.TRANSPARENT, Color.BLUE)
        original.setPixels(pixels, 0, 2, 0, 0, 2, 2)
        try {
            arquivo.outputStream().use { Imagem.comprimir(original, "jxl", 100, it) }
            val bytes = arquivo.readBytes()
            assertTrue(bytes.size > 12)
            assertTrue((bytes[0] == (-1).toByte() && bytes[1] == 10.toByte()) ||
                bytes.copyOfRange(4, 8).contentEquals("JXL ".toByteArray()))
            val entrada = Entrada(Uri.fromFile(arquivo), arquivo.name, Tipo.IMAGEM, arquivo.length())
            val resultado = Imagem.carregar(contexto, entrada)
            try {
                assertEquals(2, resultado.width)
                assertEquals(2, resultado.height)
                val lidos = IntArray(4)
                resultado.getPixels(lidos, 0, 2, 0, 0, 2, 2)
                assertArrayEquals(pixels, lidos)
            } finally { resultado.recycle() }
        } finally {
            original.recycle()
            arquivo.delete()
        }
        Unit
    }

    private fun entrada(arquivo: File) = Entrada(Uri.fromFile(arquivo), arquivo.name, Tipo.IMAGEM, arquivo.length())

    /** JPEG → JXL reversível → JPG: os mesmos bytes do JPEG original. */
    @Test fun jpegReversivelVoltaByteAByte() = runBlocking {
        val contexto = InstrumentationRegistry.getInstrumentation().targetContext
        val jpeg = File.createTempFile("foto-", ".jpg", contexto.cacheDir)
        val foto = Bitmap.createBitmap(96, 64, Bitmap.Config.ARGB_8888)
        for (y in 0 until 64) for (x in 0 until 96) foto.setPixel(x, y, Color.rgb(x * 2, y * 3, 128))
        jpeg.outputStream().use { foto.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        foto.recycle()
        val jxl = JpegXl.semPixels(contexto, entrada(jpeg), Opcoes(formato = "jxl", perfilJxl = PerfisJxl.JPEG_REVERSIVEL))!!
        assertTrue(jxl.size < jpeg.length())
        val arquivoJxl = File.createTempFile("foto-", ".jxl", contexto.cacheDir).apply { writeBytes(jxl) }
        val deVolta = JpegXl.semPixels(contexto, entrada(arquivoJxl), Opcoes(formato = "jpg"))!!
        assertArrayEquals(jpeg.readBytes(), deVolta)
        jpeg.delete(); arquivoJxl.delete()
        Unit
    }

    /** RGBA_F16 → JXL sem perdas → RGBA_F16: os tons entre os de 8 bits continuam lá. */
    @Test fun dezesseisBitsGuardaMaisQue256Tons() = runBlocking {
        val contexto = InstrumentationRegistry.getInstrumentation().targetContext
        val largura = 1024
        val f16 = Bitmap.createBitmap(largura, 1, Bitmap.Config.RGBA_F16)
        val dados = java.nio.ShortBuffer.allocate(largura * 4)
        for (x in 0 until largura) {
            val v = android.util.Half.toHalf(x / (largura - 1f))
            dados.put(v); dados.put(v); dados.put(v); dados.put(android.util.Half.toHalf(1f))
        }
        dados.rewind()
        f16.copyPixelsFromBuffer(dados)
        val arquivo = File.createTempFile("f16-", ".jxl", contexto.cacheDir)
        arquivo.outputStream().use { JpegXl.gravar(f16, PerfisJxl.parametros("sem-perdas", bits = 16), it) }
        val lido = Imagem.carregar(contexto, entrada(arquivo), dezesseisBits = true)
        assertEquals(Bitmap.Config.RGBA_F16, lido.config)
        val volta = java.nio.ShortBuffer.allocate(largura * 4)
        lido.copyPixelsToBuffer(volta)
        val tons = (0 until largura).map { volta.get(it * 4) }.toSet()
        assertTrue("tons distintos: ${tons.size}", tons.size > 256)
        f16.recycle(); lido.recycle(); arquivo.delete()
        Unit
    }

    /** GIF animado → JXL animado (gif2JXL) → GIF animado pelo FFmpeg, com os mesmos quadros. */
    @Test fun gifAnimadoViraJxlAnimado() = runBlocking {
        val contexto = InstrumentationRegistry.getInstrumentation().targetContext
        val gif = File.createTempFile("animado-", ".gif", contexto.cacheDir)
        // GIF89a de 2 quadros 2×2 (vermelho e azul) gerado pelo Pillow: ver androidTest/assets/README.md.
        InstrumentationRegistry.getInstrumentation().context.assets.open("animado-2-quadros.gif").use { e -> gif.outputStream().use { e.copyTo(it) } }
        val jxl = JpegXl.semPixels(contexto, entrada(gif), Opcoes(formato = "jxl", perfilJxl = "sem-perdas"))!!
        com.awxkee.jxlcoder.JxlAnimatedImage(jxl, com.awxkee.jxlcoder.PreferredColorConfig.RGBA_8888, com.awxkee.jxlcoder.ScaleMode.FIT,
            com.awxkee.jxlcoder.JxlResizeFilter.BILINEAR).use { assertEquals(2, it.numberOfFrames) }
        val arquivoJxl = File.createTempFile("animado-", ".jxl", contexto.cacheDir).apply { writeBytes(jxl) }
        val deVolta = File.createTempFile("de-volta-", ".gif", contexto.cacheDir)
        assertTrue(JpegXl.animadoParaGif(contexto, entrada(arquivoJxl), deVolta))
        assertTrue(deVolta.length() > 20)
        gif.delete(); arquivoJxl.delete(); deVolta.delete()
        Unit
    }
}
