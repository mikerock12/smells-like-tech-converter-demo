package br.com.smellsliketech.converter.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class FaixasDeAudioTest {
    private val duasFaixas = """
        Input #0, matroska,webm, from 'filme.mkv':
          Duration: 00:01:00.00, start: 0.000000, bitrate: 900 kb/s
          Stream #0:0: Video: h264 (High), yuv420p, 1280x720, 30 fps, 30 tbr
          Stream #0:1(por): Audio: ac3, 48000 Hz, 5.1(side), fltp, 384 kb/s (default)
          Stream #0:2(eng): Audio: aac (LC), 48000 Hz, stereo, fltp
          Stream #0:3(por): Subtitle: subrip
    """.trimIndent()

    @Test fun reservaLevaTodasAsFaixasDeAudio() {
        assertEquals(listOf("ac3", "aac"), ReservaDoFfmpegNoPlayer.codecsDeAudio(duasFaixas))
        val copia = ReservaDoFfmpegNoPlayer.argumentos("e", "s.mkv", duasFaixas, recodificar = false).joinToString(" ")
        assertTrue(copia, "-map 0:V:0 -map 0:a?" in copia)
        // O AC3 vira AAC; o AAC, que o aparelho já toca, é só copiado.
        assertTrue(copia, "-c:v copy -c:a:0 aac -b:a:0 192k -c:a:1 copy" in copia)
        val recodificada = ReservaDoFfmpegNoPlayer.argumentos("e", "s.mkv", duasFaixas, recodificar = true).joinToString(" ")
        assertTrue(recodificada, "-c:a:0 aac -b:a:0 192k -c:a:1 aac -b:a:1 192k" in recodificada)
        assertFalse(recodificada, "copy" in recodificada)
    }

    @Test fun idiomaDaFaixaSaiPorExtenso() {
        val tela = Locale.forLanguageTag("pt-BR")
        assertEquals("Português", nomeDoIdioma("por", tela))
        assertEquals("Inglês", nomeDoIdioma("eng", tela))
        assertEquals("Alemão", nomeDoIdioma("ger", tela))
        assertNull(nomeDoIdioma("und", tela))
        assertNull(nomeDoIdioma(null, tela))
    }
}
