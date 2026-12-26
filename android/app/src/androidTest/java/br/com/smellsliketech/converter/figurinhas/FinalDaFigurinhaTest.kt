package br.com.smellsliketech.converter.figurinhas

import android.app.Application
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Relato do titular (26/12/2026): às vezes a figurinha animada acabava num instante preto ou vazio e
 * dava um pulo ao recomeçar. final-audio.mp4 tem 3 s de imagem e 3,15 s de áudio.
 */
@RunWith(AndroidJUnit4::class)
class FinalDaFigurinhaTest {
    private val i = InstrumentationRegistry.getInstrumentation()
    private val contexto = i.targetContext
    private fun tela(bloco: () -> Unit) = i.runOnMainSync(bloco)
    private fun esperar(condicao: () -> Boolean) {
        val limite = System.currentTimeMillis() + 180_000
        while (System.currentTimeMillis() < limite) {
            var ok = false
            tela { ok = condicao() }
            if (ok) return
            Thread.sleep(100)
        }
        error("tempo esgotado")
    }

    private fun quadrosVazios(webp: ByteArray): List<Int> = WebpAnimado.ler(webp).quadros.mapIndexedNotNull { n, q ->
        val anmf = q.posicaoDoTempo - 20
        val tamanho = (0..3).fold(0) { soma, k -> soma or ((webp[anmf + 4 + k].toInt() and 255) shl (8 * k)) }
        val estatico = webp.copyOfRange(0, 30) + webp.copyOfRange(anmf + 24, anmf + 8 + tamanho)
        repeat(4) { k -> estatico[4 + k] = ((estatico.size - 8) ushr (8 * k)).toByte() }
        estatico[20] = (estatico[20].toInt() and 0xfd).toByte()
        val imagem = BitmapFactory.decodeByteArray(estatico, 0, estatico.size)
        n.takeIf { imagem == null || Color.alpha(imagem.getPixel(imagem.width / 2, imagem.height / 2)) < 250 }
    }

    @Test fun nenhumQuadroVazioEmQualquerCorte() {
        val origem = File("/data/local/tmp/dublagem/final-audio.mp4")
        assumeTrue("final-audio.mp4 em ${origem.parent}", origem.isFile)
        val video = File(contexto.cacheDir, "final-audio.mp4")
        origem.copyTo(video, true)
        val falhas = mutableListOf<String>()
        lateinit var m: FigurinhasViewModel
        tela { m = FigurinhasViewModel(contexto.applicationContext as Application) }
        try {
            // null: o vídeo inteiro, como o editor abre. Os outros caem entre dois quadros ou no fim do áudio.
            for (corte in listOf(null, 0.0 to 1.04, 0.3 to 2.33, 1.0 to 3.0, 0.5 to 3.15)) {
                tela { m.abrir(Uri.fromFile(video)) }
                esperar { m.ocupado == null && m.previa != null }
                if (corte != null) { tela { m.mudarTrecho(corte.first, corte.second) }; Thread.sleep(400); esperar { m.ocupado == null } }
                tela { m.usarAudioDoVideo() }
                esperar { m.trabalhandoNoSom == null && m.som != null }
                tela { m.verComoFica() }
                Thread.sleep(200)
                esperar { m.ocupado == null && m.previaFinal != null }
                val final = m.previaFinal!!
                val webp = final.arquivo.readBytes()
                val vazios = quadrosVazios(webp)
                val animacao = WebpAnimado.ler(webp).duracaoMs / 1000.0
                val som = SomDoEditorDuracao.segundos(final.som!!)
                Log.i("FinalDaFigurinha", "$corte: ${WebpAnimado.ler(webp).quadros.size} quadros, $animacao s, som $som s, vazios $vazios")
                if (vazios.isNotEmpty()) falhas += "$corte: vazios $vazios"
                // O laço do som dura o mesmo que a animação, senão os dois se separam a cada volta.
                if (kotlin.math.abs(som - animacao) > 0.03) falhas += "$corte: som $som s, animação $animacao s"
                tela { m.exibindoPreviaFinal = false; m.fecharEditor() }
            }
        } finally { tela { m.fecharEditor() }; video.delete() }
        assertTrue(falhas.joinToString("; "), falhas.isEmpty())
    }

    @Test fun aDuracaoAbertaEADaImagem() = assumeTrue(File("/data/local/tmp/dublagem/final-audio.mp4").isFile).also {
        assertEquals(3.0, Producao.segundosDaImagem(File("/data/local/tmp/dublagem/final-audio.mp4"))!!, 0.02)
    }

    private object SomDoEditorDuracao {
        fun segundos(arquivo: File): Double = android.media.MediaExtractor().run {
            try {
                setDataSource(arquivo.absolutePath)
                getTrackFormat(0).getLong(android.media.MediaFormat.KEY_DURATION) / 1e6
            } finally { release() }
        }
    }
}
