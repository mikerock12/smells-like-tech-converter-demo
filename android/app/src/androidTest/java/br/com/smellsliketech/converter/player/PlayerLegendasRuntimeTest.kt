package br.com.smellsliketech.converter.player

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Legendas do Player no aparelho: núcleo Rust pela JNI, tx3g pelo MediaExtractor e MKV pelo FFmpeg do app. */
@RunWith(AndroidJUnit4::class)
class PlayerLegendasRuntimeTest {
    private val instrumentacao = InstrumentationRegistry.getInstrumentation()
    private val contexto = instrumentacao.targetContext
    private val ferramentas = FerramentasDeTexto()

    private fun bytes(nome: String) = instrumentacao.context.assets.open(nome).use { it.readBytes() }

    private fun arquivo(nome: String): Uri {
        val destino = File(contexto.cacheDir, "legendas-teste").apply { mkdirs() }.resolve(nome)
        destino.writeBytes(bytes(nome))
        return Uri.fromFile(destino)
    }

    @Test
    fun nucleoLeSrtAssTtmlECodificacaoLegada() {
        val srt = Legendas.ler(ferramentas, "a.srt", bytes("exemplo.srt"))
        assertEquals(FerramentasDeTexto.SRT, srt.formato)
        assertEquals(listOf(Fala(500_000, 1_200_000, "Olá, ação"), Fala(1_400_000, 1_900_000, "segunda linha")), srt.falas)
        val ass = Legendas.ler(ferramentas, "a.ass", bytes("exemplo.ass"))
        assertEquals(listOf(Fala(600_000, 1_500_000, "duas\nlinhas")), ass.falas)
        val ttml = Legendas.ler(ferramentas, "a.ttml", bytes("exemplo.ttml"))
        assertEquals(listOf(Fala(500_000, 1_200_000, "Olá\nTTML")), ttml.falas)
        assertThrows(ErroDeLegenda::class.java) { Legendas.ler(ferramentas, "l.srt", bytes("latin1.srt")) }
        assertEquals("Olá, ação", Legendas.ler(ferramentas, "l.srt", bytes("latin1.srt"), 1).falas[0].texto)

        val escrita = Legendas.escrever(ferramentas, srt.copy(ajuste = AjusteDaLegenda(-100_000)), FerramentasDeTexto.ASS)
        val relida = Legendas.ler(ferramentas, "b.ass", escrita.toByteArray())
        assertEquals(400_000L, relida.falas[0].inicio)
        assertEquals("Olá, ação", relida.falas[0].texto)
        assertThrows(ErroDeLegenda::class.java) {
            Legendas.escrever(ferramentas, TrilhaDeLegenda("x", 1, listOf(Fala(0, 1000, "{x}"))), FerramentasDeTexto.ASS)
        }
    }

    @Test
    fun legendaTx3gDoMp4VemPeloMediaExtractor() = runBlocking {
        val uri = arquivo("mov-text.mp4")
        val trilhas = LegendasEmbutidas.listar(contexto, uri, "mov-text.mp4")
        assertEquals(1, trilhas.size)
        assertTrue(trilhas[0].texto)
        assertTrue(trilhas[0].faixaMp4 >= 0)
        val lida = LegendasEmbutidas.extrair(contexto, uri, trilhas[0], ferramentas, "mp4")
        assertEquals(listOf("Olá, ação", "segunda linha"), lida.falas.map { it.texto })
        assertEquals(500_000L, lida.falas[0].inicio)
        assertEquals(1_200_000L, lida.falas[0].fim)
    }

    @Test
    fun legendasDoMkvVemPeloFfmpegDoApp() = runBlocking {
        val uri = arquivo("srt-ass.mkv")
        val antes = File(contexto.cacheDir, "legendas-teste/srt-ass.mkv").readBytes()
        val trilhas = LegendasEmbutidas.listar(contexto, uri, "srt-ass.mkv")
        assertEquals(listOf("subrip", "ass"), trilhas.map { it.codec })
        assertEquals("por", trilhas[0].idioma)
        assertNull(trilhas[1].idioma)
        val srt = LegendasEmbutidas.extrair(contexto, uri, trilhas[0], ferramentas, "mkv")
        assertEquals(listOf(Fala(500_000, 1_200_000, "Olá, ação"), Fala(1_400_000, 1_900_000, "segunda linha")), srt.falas)
        val ass = LegendasEmbutidas.extrair(contexto, uri, trilhas[1], ferramentas, "mkv")
        assertEquals(FerramentasDeTexto.ASS, ass.formato)
        assertEquals("duas\nlinhas", ass.falas.single().texto)
        assertTrue(antes.contentEquals(File(contexto.cacheDir, "legendas-teste/srt-ass.mkv").readBytes()))
    }
}
