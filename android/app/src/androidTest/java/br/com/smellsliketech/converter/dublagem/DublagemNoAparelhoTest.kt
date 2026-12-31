package br.com.smellsliketech.converter.dublagem

import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import br.com.smellsliketech.converter.conversao.ffmpeg.Ffmpeg
import java.io.File
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.delay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A dublagem inteira no aparelho, com os modelos de verdade em /data/local/tmp/dublagem/ (avd.ps1 -Dados).
 * Um vídeo curto de teste vai junto como entrada.mp4. O teste interrompe a dublagem no meio e confere que
 * ela continua de onde parou. Um idioma.txt ao lado troca o idioma da dublagem (sem ele, português).
 * Para fixar o idioma original, use o argumento de instrumentação -e origem pt.
 */
@RunWith(AndroidJUnit4::class)
class DublagemNoAparelhoTest {
    private val contexto = InstrumentationRegistry.getInstrumentation().targetContext
    private val dados = File("/data/local/tmp/dublagem")
    private val idioma = File(dados, "idioma.txt").takeIf { it.exists() }?.readText()?.trim() ?: "pt"

    @org.junit.After fun limpar() { CapacidadeDoAparelho.simulado = null }

    private fun preparar(modelo: String): Pair<CatalogoDaDublagem, OpcoesDaDublagem> {
        val catalogo = CatalogoDaDublagem.obter(contexto)
        // O emulador tem menos memória do que a dublagem exige; aqui interessa o caminho inteiro, não a trava do aparelho.
        CapacidadeDoAparelho.simulado = Aparelho("Mediatek MT6899", listOf(2100, 2100, 2100, 2100, 3000, 3000, 3000, 3250), null, 11_312, 5_128, "", true)
        assumeTrue("motor de dublagem neste processador", CatalogoDaDublagem.suportado(contexto))
        val idiomaOriginal = InstrumentationRegistry.getArguments().getString("origem", "auto")
        val opcoes = OpcoesDaDublagem.ler("""{"idioma":"$idioma","modelo":"$modelo","origem":"$idiomaOriginal"}""", catalogo)
        assertEquals(idiomaOriginal, opcoes.origem)
        val pasta = File(contexto.filesDir, "modelos/dublagem").apply { mkdirs() }
        for (chave in catalogo.chavesDe(catalogo.modelo(modelo), idioma)) {
            val a = catalogo.arquivos.getValue(chave)
            val origem = File(dados, a.nome)
            assumeTrue("${a.nome} em $dados", origem.length() == a.bytes)
            val destino = File(pasta, a.nome)
            // Um atalho evita uma segunda cópia de gigabytes no emulador.
            if (!destino.exists()) android.system.Os.symlink(origem.path, destino.path)
        }
        return catalogo to opcoes
    }

    @Test
    fun dublaUmVideoERetomaDeOndeParou() = runBlocking {
        val (_, opcoes) = preparar("rapida")
        val video = File(contexto.cacheDir, "entrada.mp4").also { File(dados, "entrada.mp4").copyTo(it, true) }
        val inicio = SystemClock.elapsedRealtime()
        val etapas = mutableListOf<Pair<String, Int>>()
        var ultima = ""
        val avisar = { texto: String, porcentagem: Int, _: Int ->
            synchronized(etapas) { etapas += texto to porcentagem }
            if (texto != ultima) { ultima = texto; Log.i("DublagemTeste", "${(SystemClock.elapsedRealtime() - inicio) / 1000} s $porcentagem% $texto") }
        }
        val primeira = launch { Dublagem(contexto, avisar).criar(video, Uri.fromFile(video), opcoes, "mp4") }
        while (primeira.isActive && synchronized(etapas) { etapas.none { it.first.startsWith("Criando as vozes") } }) delay(200)
        primeira.cancel(); primeira.join()
        assertTrue("foi interrompida no meio", primeira.isCancelled)
        synchronized(etapas) { etapas.clear() }

        val pronta = Dublagem(contexto, avisar).criar(video, Uri.fromFile(video), opcoes, "mp4")
        synchronized(etapas) {
            assertTrue("não separou de novo", etapas.none { it.first.startsWith("Separando") || it.first.startsWith("Entendendo") })
            assertTrue("a porcentagem nunca anda para trás", etapas.zipWithNext().all { (a, b) -> b.second >= a.second })
        }
        Log.i("DublagemTeste", "pronto em ${(SystemClock.elapsedRealtime() - inicio) / 1000} s: ${pronta.nota}")
        val sondagem = Ffmpeg.sondar(contexto, pronta.arquivo)
        assertTrue(sondagem.temVideo && sondagem.temAudio)
        assertEquals(Ffmpeg.sondar(contexto, video).duracaoSegundos!!, sondagem.duracaoSegundos!!, 0.3)
        // As falas saem dentro do vídeo, em ordem e sem as marcas das partes.
        assertTrue(pronta.falas.isNotEmpty() && pronta.falas.zipWithNext().all { (a, b) -> b.inicio >= a.fim - 0.01 } && pronta.falas.none { '|' in it.texto })
        pronta.falas.forEach { Log.i("DublagemTeste", "%.2f-%.2f %s".format(it.inicio, it.fim, it.texto)) }
        pronta.arquivo.copyTo(File(contexto.getExternalFilesDir(null), "dublado.mp4"), true)
        Unit
    }

    @Test
    fun dublaVideoImitandoAVoz() = runBlocking {
        val (_, opcoes) = preparar("voz")
        val video = File(contexto.cacheDir, "entrada.mp4").also { File(dados, "entrada.mp4").copyTo(it, true) }
        var ultima = ""
        val pronta = Dublagem(contexto) { texto, porcentagem, _ ->
            if (texto != ultima) { ultima = texto; Log.i("DublagemTeste", "$porcentagem% $texto") }
        }.criar(video, Uri.fromFile(video), opcoes, "mp4")
        val saida = Ffmpeg.sondar(contexto, pronta.arquivo)
        assertTrue(saida.temVideo && saida.temAudio)
        assertEquals(Ffmpeg.sondar(contexto, video).duracaoSegundos!!, saida.duracaoSegundos!!, 0.3)
        assertTrue(pronta.falas.isNotEmpty())
        assertTrue(pronta.falas.all { it.inicio < it.fim && it.texto.isNotBlank() && '|' !in it.texto })
        assertTrue(pronta.falas.zipWithNext().all { (a, b) -> b.inicio >= a.fim - 0.01 })
        Log.i("DublagemTeste", pronta.nota)
        pronta.falas.forEach { Log.i("DublagemTeste", "%.2f-%.2f %s".format(it.inicio, it.fim, it.texto)) }
        pronta.arquivo.copyTo(File(contexto.getExternalFilesDir(null), "dublado.mp4"), true)
        Unit
    }

    @Test
    fun dublaSoAudioImitandoAVoz() = runBlocking {
        val (_, opcoes) = preparar("voz")
        val som = File(contexto.cacheDir, "entrada.wav")
        Ffmpeg.executar(contexto, listOf("-y", "-i", File(dados, "entrada.mp4").path, "-vn", "-t", "20", som.path), null) {}
        var ultima = ""
        val inicio = SystemClock.elapsedRealtime()
        val pronta = Dublagem(contexto) { texto, porcentagem, _ ->
            if (texto != ultima) { ultima = texto; Log.i("DublagemTeste", "${(SystemClock.elapsedRealtime() - inicio) / 1000} s $porcentagem% $texto") }
        }.criar(som, Uri.fromFile(som), opcoes, "wav")
        Log.i("DublagemTeste", "pronto em ${(SystemClock.elapsedRealtime() - inicio) / 1000} s: ${pronta.nota}")
        pronta.arquivo.copyTo(File(contexto.getExternalFilesDir(null), "dublado.wav"), true)
        Unit
    }
}
