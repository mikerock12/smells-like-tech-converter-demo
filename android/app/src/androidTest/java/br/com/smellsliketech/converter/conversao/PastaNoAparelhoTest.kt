package br.com.smellsliketech.converter.conversao

import android.accessibilityservice.AccessibilityServiceInfo
import android.os.ParcelFileDescriptor
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import br.com.smellsliketech.converter.MainActivity
import br.com.smellsliketech.converter.conversao.ffmpeg.Comandos
import br.com.smellsliketech.converter.conversao.ffmpeg.Ffmpeg
import br.com.smellsliketech.converter.traduz
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Do começo ao fim, pela tela e pelo seletor de pastas do Android: "Mesmo volume nas músicas" abre a
 * pasta, iguala tudo e grava em Downloads com as mesmas subpastas. Nada é tocado.
 * Dados em /data/local/tmp/volume/ (avd.ps1 -Dados build/volume/volume).
 */
@RunWith(AndroidJUnit4::class)
class PastaNoAparelhoTest {
    private val instrumentacao = InstrumentationRegistry.getInstrumentation()
    private val contexto = instrumentacao.targetContext
    private val musicas = "/sdcard/Music/Rock"
    private val saida = "/sdcard/Download/SmellsLikeTech/Rock - mesmo volume"

    @After fun limpar() { sh("rm -rf '$musicas' '$saida'") }

    @Test fun igualaUmaPastaInteiraPelaTela() {
        limpar()
        val origem = "/data/local/tmp/volume"
        for (pasta in listOf(musicas, "$musicas/Ao vivo", "$musicas/Antigas - mesmo volume")) sh("mkdir -p '$pasta'")
        for ((de, para) in listOf("alta.mp3" to "1 alta.mp3", "baixa.flac" to "2 baixa.flac", "defeito.mp3" to "3 defeito.mp3", "picos.m4a" to "10 picos.m4a",
            "mono.mp3" to "Ao vivo/4 mono.mp3", "ogg.ogg" to "Ao vivo/5 ogg.ogg", "mono.mp3" to "Antigas - mesmo volume/velha.mp3")) sh("cp $origem/$de '$musicas/$para'")
        val fila = FilaDeConversoes.obter(contexto)

        ActivityScenario.launch(MainActivity::class.java).use {
            tocar("Mesmo volume nas músicas")
            // O seletor é do sistema (em inglês no emulador): Música → Rock → Usar esta pasta → Permitir.
            // Numa segunda rodada ele já abre na última pasta usada.
            Thread.sleep(4000)
            if (textos().none { it == "Files in Rock" }) { navegarAte("Music"); navegarAte("Rock") }
            tocarEm(setOf("use this folder", "usar esta pasta")); tocarEm(setOf("allow", "permitir"))

            esperar(60) { textos().any { it.contains("2 baixa.flac") } }
            foto("volume-lista")
            // A mais "10" vem depois da "3", e o resultado de uma rodada anterior fica de fora.
            assertFalse(textos().any { "velha" in it })
            tocar("${traduz("Deixar todas no mesmo volume")} (6)")
            esperar(20) { fila.trabalhos.isNotEmpty() }
            val trabalho = fila.trabalhos.first()
            esperar(180) { trabalho.terminado }
            foto("volume-pronto")
            assertEquals(null, trabalho.erro)
            assertEquals(listOf("3 defeito.mp3"), trabalho.falhas.map { it.first })
            Log.i(MARCA, "falha: ${trabalho.falhas}")
            assertEquals(5, trabalho.resultados.size)
            trabalho.resultados.forEach { Log.i(MARCA, "${it.nome}: ${it.nota}") }
        }

        val gravados = sh("cd '$saida' && find . -type f").lines().map { it.trim().removePrefix("./") }.filter { it.isNotEmpty() }.sorted()
        assertEquals(listOf("1 alta.mp3", "10 picos.m4a", "2 baixa.flac", "Ao vivo/4 mono.mp3", "Ao vivo/5 ogg.ogg"), gravados)
        for (resultado in fila.trabalhos.first().resultados) {
            val copia = File(contexto.cacheDir, "conferir.${resultado.nome.substringAfterLast('.')}")
            contexto.contentResolver.openInputStream(resultado.uri)!!.use { fonte -> copia.outputStream().use { fonte.copyTo(it) } }
            val log = StringBuffer()
            runBlocking { Ffmpeg.executar(contexto, Comandos.medirVolume(copia.absolutePath, "anull"), null, aoLerLog = { log.append(it).append('\n') }) }
            val medida = VolumeIgual.ler(log.toString())!!
            Log.i(MARCA, "${resultado.nome}: ${medida.lufs} LUFS, pico ${medida.pico}")
            assertEquals(resultado.nome, -14.0, medida.lufs, 0.9)
            assertTrue("${resultado.nome}: pico ${medida.pico}", medida.pico <= 0.3)
            assertTrue("${resultado.nome}: título", "Cancao" in log)
            assertFalse("${resultado.nome}: ganho antigo", "-9 dB" in log)
            if (resultado.nome.startsWith("1 ")) assertTrue("capa", "attached pic" in log)
            if (resultado.nome.endsWith(".flac")) assertTrue("96 kHz e 24 bits", "96000 Hz" in log && "(24 bit)" in log)
            copia.delete()
        }
    }

    private fun navegarAte(nome: String) {
        // A tela de pastas abre onde a pessoa parou; sem o nome à vista, volta à raiz pelo menu.
        esperar(40) {
            if (tentarTocar(setOf(nome.lowercase()))) return@esperar true
            if (tentarTocar(setOf("show roots"))) { Thread.sleep(800); tentarTocar(setOf("sdk_gphone64_x86_64", "sdk_gphone16k_x86_64", "internal storage")) }
            Thread.sleep(800); false
        }
        Thread.sleep(1200)
    }

    private fun tocarEm(rotulos: Set<String>) = esperar(30) { tentarTocar(rotulos) }
    private fun tentarTocar(rotulos: Set<String>): Boolean {
        val achado = nos().firstOrNull { (it.text?.toString()?.lowercase() in rotulos || it.contentDescription?.toString()?.lowercase() in rotulos) && it.isVisibleToUser } ?: return false
        return generateSequence(achado) { it.parent }.firstOrNull { it.isClickable && it.isEnabled }?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
    }

    private fun tocar(texto: String) = esperar(40) {
        if (tentarTocar(setOf(traduz(texto).lowercase()))) return@esperar true
        nos().filter { it.isScrollable }.lastOrNull()?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
        Thread.sleep(500); false
    }

    private fun nos(): List<AccessibilityNodeInfo> {
        val ui = instrumentacao.uiAutomation
        ui.serviceInfo = ui.serviceInfo.apply { flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS }
        ui.clearCache()
        fun descer(no: AccessibilityNodeInfo?): Sequence<AccessibilityNodeInfo> = sequence {
            if (no == null) return@sequence
            yield(no); for (i in 0 until no.childCount) yieldAll(descer(no.getChild(i)))
        }
        return ui.windows.flatMap { descer(it.root).toList() }
    }
    private fun textos() = nos().mapNotNull { it.text?.toString() }

    private fun esperar(segundos: Int, condicao: () -> Boolean) {
        val prazo = System.currentTimeMillis() + segundos * 1000L
        while (!condicao()) {
            if (System.currentTimeMillis() > prazo) { foto("falha"); throw AssertionError("Não aconteceu em $segundos s. Na tela: ${textos().take(60)}") }
            Thread.sleep(300)
        }
    }

    private fun foto(nome: String) {
        val imagem = instrumentacao.uiAutomation.takeScreenshot() ?: return
        File(contexto.getExternalFilesDir(null), "$nome.png").outputStream().use { imagem.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }
    /** O executeShellCommand não entende aspas nem "&&": o comando vai pela entrada de um sh. */
    private fun sh(comando: String): String {
        val (saida, entrada) = instrumentacao.uiAutomation.executeShellCommandRw("sh")
        ParcelFileDescriptor.AutoCloseOutputStream(entrada).use { it.write("$comando\n".toByteArray()) }
        return ParcelFileDescriptor.AutoCloseInputStream(saida).use { it.readBytes().decodeToString() }
    }

    private companion object { const val MARCA = "VOLUME" }
}
