package br.com.smellsliketech.converter.player

import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Tradução de legendas (P08.5) no aparelho, com os modelos OPUS-MT de verdade no ONNX Runtime do
 * app e o núcleo Rust pela JNI. Os seis arquivos publicados vão antes para /data/local/tmp/traducao/
 * (scripts/player/agentes/avd.ps1 não os envia; ver docs/player/agentes/entregas/claude/RELATORIO.md).
 */
@RunWith(AndroidJUnit4::class)
class TraducaoDeLegendasNoAparelhoTest {
    private val instrumentacao = InstrumentationRegistry.getInstrumentation()
    private val contexto = instrumentacao.targetContext

    private fun traducao(): TraducaoDeLegendas {
        val catalogo = contexto.assets.open(TraducaoDeLegendas.CATALOGO).use { String(it.readBytes(), Charsets.UTF_8) }
        val pasta = File(contexto.cacheDir, "traducao-teste").apply { mkdirs() }
        val traducao = TraducaoDeLegendas(pasta, catalogo)
        for (arquivo in traducao.modelos.values.flatMap { it.arquivos }) {
            val destino = traducao.arquivo(arquivo)
            if (destino.length() == arquivo.bytes) continue
            ParcelFileDescriptor.AutoCloseInputStream(instrumentacao.uiAutomation.executeShellCommand("cat /data/local/tmp/traducao/${arquivo.nome}"))
                .use { entrada -> destino.outputStream().use { entrada.copyTo(it) } }
        }
        assumeTrue("modelos OPUS-MT em /data/local/tmp/traducao", traducao.instalado(false))
        return traducao
    }

    @Test
    fun traduzInglesEPeloPivoComOsMesmosTempos() = runBlocking {
        val traducao = traducao()
        val andamento = mutableListOf<TraducaoDeLegendas.Andamento>()
        val ingles = traducao.traduzir(listOf(
            Fala(6_500_000, 9_000_000, "- Who's there?\n- It's me, open the door."),
            Fala(10_000_000, 11_000_000, "♪♪"),
        ), true, andamento = { andamento += it })
        assertEquals(listOf(6_500_000L to 9_000_000L, 10_000_000L to 11_000_000L), ingles.map { it.inicio to it.fim })
        assertEquals("- Quem está aí?\n- Sou eu, abra a porta.", ingles[0].texto)
        assertEquals("♪♪", ingles[1].texto)
        assertTrue(andamento.any { it.feitas == it.total })

        val espanhol = traducao.traduzir(listOf(Fala(1_000_000, 3_000_000, "¿Dónde está la estación de tren?")), false)
        assertTrue(espanhol.single().texto, espanhol.single().texto.contains("estação"))
    }
}
