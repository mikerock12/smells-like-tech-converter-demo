package br.com.smellsliketech.converter.player

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Notification
import android.app.NotificationManager
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import br.com.smellsliketech.converter.conversao.ModeloWhisper
import br.com.smellsliketech.converter.conversao.ModelosWhisper
import br.com.smellsliketech.converter.traduz
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A transcrição do Player com o Whisper de verdade continua ao girar, ao recriar a tela e com o app
 * fora da frente, mostra o andamento na barra e, depois de salva, volta sozinha ao abrir o vídeo.
 * Dados em /data/local/tmp/legenda/ (avd.ps1 -Dados): fala.mp4 e ggml-tiny.bin.
 */
@RunWith(AndroidJUnit4::class)
class LegendaEmSegundoPlanoTest {
    private val instrumentacao = InstrumentationRegistry.getInstrumentation()
    private val contexto = instrumentacao.targetContext
    private val barra = contexto.getSystemService(NotificationManager::class.java)

    @Test fun continuaAoGirarESairEVoltaSalva() {
        val modelo = ModelosWhisper.arquivo(contexto, ModeloWhisper.TINY)
        modelo.parentFile!!.mkdirs()
        if (modelo.length() < 70_000_000) modelo.outputStream().use { copiar("ggml-tiny.bin", it) }
        assumeTrue("ggml-tiny.bin em /data/local/tmp/legenda", modelo.length() > 70_000_000)
        val uri = video()
        // Sem legenda salva nem transcrição em cache de uma rodada anterior.
        listOf("player/legendas-salvas", "player/legendas-automaticas").forEach { File(contexto.filesDir, it).deleteRecursively() }
        barra.cancelAll()

        val abrir = Intent(contexto, PlayerActivity::class.java).setAction(Intent.ACTION_VIEW)
            .setDataAndType(uri, "video/mp4").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        ActivityScenario.launch<PlayerActivity>(abrir).use { tela ->
            tocar("Sair da tela cheia")
            tocar("Gerar legenda automática")
            esperar(30) { TarefasDeLegenda.atual?.trabalho != null }
            val tarefa = TarefasDeLegenda.atual!!
            esperar(15) { andamento() != null }
            registrar("na barra: ${andamento()}")

            tela.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
            Thread.sleep(1500)
            assertSame("girar não reinicia a transcrição", tarefa, TarefasDeLegenda.atual)
            tela.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
            tela.recreate()
            assertSame("recriar a tela não reinicia a transcrição", tarefa, TarefasDeLegenda.atual)

            instrumentacao.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
            val vistos = sortedSetOf<Int>()
            esperar(240) {
                andamento()?.let { vistos += it }
                TarefasDeLegenda.atual == null
            }
            registrar("porcentagens na barra com o app fora da frente: $vistos")
            assertTrue("o andamento avança na barra: $vistos", vistos.size >= 2)

            val sessao = TarefasDeLegenda.sessao(contexto, uri)
            assertEquals("Legenda automática pronta", sessao.aviso)
            val trilha = sessao.trilhas[0]
            assertNotNull("a legenda abriu na trilha", trilha)
            registrar("legenda: ${trilha!!.falas.size} trechos · ${trilha.falas.first().texto}")
            assertTrue(trilha.falas.joinToString(" ") { it.texto }.contains("legenda", true))
            esperar(5) { barra.activeNotifications.any { it.id == PRONTA } }
            val pronta = barra.activeNotifications.first { it.id == PRONTA }.notification
            assertEquals(traduz("Legenda automática pronta"), pronta.extras.getCharSequence(Notification.EXTRA_TEXT).toString())

            // O toque no aviso volta ao Player com o mesmo arquivo; salvar guarda a legenda dele.
            contexto.startActivity(Intent(abrir).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            esperar(20) { textos().any { it == traduz("Sair da tela cheia") } || textos().any { it == traduz("Tela cheia") } }
            if (textos().any { it == traduz("Sair da tela cheia") }) tocar("Sair da tela cheia")
            tocar("Salvar legenda para este vídeo")
            esperar(15) { sessao.salva == true }
        }

        val outra = SessaoDeLegendas(contexto)
        runBlocking { LegendasSalvas.abrir(contexto, uri, outra) }
        assertEquals("Legenda salva carregada", outra.aviso)
        assertEquals(TarefasDeLegenda.sessao(contexto, uri).trilhas[0]!!.falas, outra.trilhas[0]!!.falas)
        runBlocking { LegendasSalvas.esquecer(contexto, uri, outra) }
        contexto.contentResolver.delete(uri, null, null)
    }

    private fun video(): Uri {
        val resolver = contexto.contentResolver
        val uri = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, "fala-${System.nanoTime()}.mp4")
            put(MediaStore.Downloads.MIME_TYPE, "video/mp4")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }))
        requireNotNull(resolver.openOutputStream(uri)).use { copiar("fala.mp4", it) }
        resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        return uri
    }

    private fun copiar(nome: String, para: OutputStream) {
        val entrada: InputStream = ParcelFileDescriptor.AutoCloseInputStream(
            instrumentacao.uiAutomation.executeShellCommand("cat /data/local/tmp/legenda/$nome"))
        entrada.use { it.copyTo(para) }
    }

    /** A porcentagem na notificação do serviço, ou null quando ela não está na barra. */
    private fun andamento(): Int? = barra.activeNotifications.firstOrNull { it.id == ANDAMENTO }?.notification?.extras
        ?.takeIf { it.getInt(Notification.EXTRA_PROGRESS_MAX) > 0 }?.getInt(Notification.EXTRA_PROGRESS)

    private fun registrar(texto: String) { Log.i("LEGENDA", texto) }

    private fun textos() = raiz()?.let { raiz -> nos(raiz).flatMap { sequenceOf(it.text, it.contentDescription) }
        .mapNotNull { it?.toString() }.toList() }.orEmpty()

    private fun tocar(texto: String) = esperar(40) {
        val rotulo = traduz(texto)
        val raiz = raiz() ?: return@esperar false
        val achado = nos(raiz).firstOrNull { it.text?.toString() == rotulo || it.contentDescription?.toString() == rotulo }
        val botao = generateSequence(achado) { it.parent }.firstOrNull { it.isClickable }
        if (botao != null && botao.isEnabled && botao.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return@esperar true
        if (achado == null) rolar(raiz)
        false
    }

    private var sentido = AccessibilityNodeInfo.ACTION_SCROLL_FORWARD

    private fun rolar(raiz: AccessibilityNodeInfo) {
        val area = nos(raiz).filter { it.isScrollable && !it.isEditable }.maxByOrNull { no ->
            Rect().also { no.getBoundsInScreen(it) }.let { it.bottom * 4096L + it.height() }
        } ?: return
        if (area.performAction(sentido)) return
        sentido = if (sentido == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        else AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        area.performAction(sentido)
    }

    private fun raiz(): AccessibilityNodeInfo? {
        val automacao = instrumentacao.uiAutomation
        if (Build.VERSION.SDK_INT >= 34) automacao.clearCache()
        val info = automacao.serviceInfo
        if (info.flags and AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS == 0) {
            info.flags = info.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            automacao.serviceInfo = info
        }
        return automacao.windows.mapNotNull { it.root }.filter { it.packageName == contexto.packageName }.maxByOrNull { nos(it).count() }
    }

    private fun nos(raiz: AccessibilityNodeInfo): Sequence<AccessibilityNodeInfo> = sequence {
        yield(raiz)
        for (i in 0 until raiz.childCount) raiz.getChild(i)?.let { yieldAll(nos(it)) }
    }

    private fun esperar(segundos: Int, condicao: () -> Boolean) {
        val limite = System.nanoTime() + segundos * 1_000_000_000L
        while (System.nanoTime() < limite) {
            if (condicao()) return
            Thread.sleep(80)
        }
        throw AssertionError("Condição não atingida em $segundos s. Tela: ${textos().joinToString(" | ")} · aviso: ${TarefasDeLegenda.atual?.nome}")
    }

    private companion object {
        const val ANDAMENTO = 41
        const val PRONTA = 47
    }
}
