package br.com.smellsliketech.converter.figurinhas

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import br.com.smellsliketech.converter.ui.TelaDasFigurinhas
import br.com.smellsliketech.converter.ui.TemaDoConverter
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Reeditar uma figurinha salva: guardar como outra, sem mexer na antiga, ou trocar a antiga. */
@RunWith(AndroidJUnit4::class)
class SalvarComoNovaTest {
    private val i = InstrumentationRegistry.getInstrumentation()
    private val app = i.targetContext.applicationContext as Application
    private fun tela(f: () -> Unit) = i.runOnMainSync(f)
    private fun esperar(oQue: String, f: () -> Boolean) {
        val fim = SystemClock.uptimeMillis() + 90_000
        while (SystemClock.uptimeMillis() < fim) {
            var ok = false; tela { ok = f() }; if (ok) return
            Thread.sleep(100)
        }
        error("tempo esgotado: $oQue")
    }
    private fun modelo(): FigurinhasViewModel { lateinit var m: FigurinhasViewModel; tela { m = FigurinhasViewModel(app) }; return m }
    private fun foto(nome: String): File = File(app.cacheDir, nome).also { arquivo ->
        Bitmap.createBitmap(600, 400, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(30, 90, 200)); arquivo.outputStream().use { compress(Bitmap.CompressFormat.PNG, 100, it) }; recycle()
        }
    }
    private fun abrir(m: FigurinhasViewModel, foto: File) {
        tela { m.abrir(Uri.fromFile(foto)) }; esperar("abrir") { m.ocupado == null && m.previa != null }
    }
    private fun editar(m: FigurinhasViewModel, pacote: PacoteDeFigurinhas, figurinha: Figurinha) {
        tela { m.editar(pacote, figurinha) }; esperar("reabrir") { m.ocupado == null && m.previa != null && m.editando != null }
    }
    private fun fechou(m: FigurinhasViewModel) { Thread.sleep(200); esperar("salvar") { m.ocupado == null && m.origem == null } }
    /** Tudo o que é da figurinha no disco: imagem, som e projeto. */
    private fun retrato(m: FigurinhasViewModel, pacote: PacoteDeFigurinhas, f: Figurinha): Map<String, ByteArray> =
        (listOfNotNull(f.arquivo, f.nomeDoSom).map { m.pacotes.arquivo(pacote, it) } + m.pacotes.pastaDoProjeto(pacote, f.arquivo).listFiles()!!)
            .associate { it.name to it.readBytes() }
    private fun iguais(antes: Map<String, ByteArray>, depois: Map<String, ByteArray>) {
        assertEquals(antes.keys, depois.keys); antes.forEach { (nome, bytes) -> assertArrayEquals(nome, bytes, depois[nome]) }
    }

    /** A cópia leva imagem, som e projeto próprios; a antiga não muda nem um byte. */
    @Test fun comoNovaPreservaAAntigaComSomEProjeto() = runBlocking {
        val m = modelo(); val foto = foto("como-nova.png"); val audio = tomDeTeste(app.cacheDir)
        val pacote = m.pacotes.criar("Como nova", false); val outro = m.pacotes.criar("Outro pacote", false)
        try {
            abrir(m, foto)
            tela { m.somDaGaleria(Uri.fromFile(audio)) }; esperar("som") { m.trabalhandoNoSom == null }
            tela { m.mudarSom { it.copy(inicio = 1.0, duracao = 4.0) }; m.mudar(m.edicao.copy(giro = 20)); m.emojis = listOf("🔥"); m.salvar(pacote, "") }
            fechou(m)
            val um = m.pacotes.ler(pacote.id)!!; val antiga = um.figurinhas.single(); val antes = retrato(m, um, antiga)

            editar(m, um, antiga)
            tela { m.mudar(m.edicao.copy(giro = 75)); m.mudarSom { it.copy(duracao = 2.0) }; m.emojis = listOf("😀"); m.salvar(um, "", comoNova = true) }
            fechou(m)
            val dois = m.pacotes.ler(pacote.id)!!
            assertEquals("a nova entra depois da antiga", 2, dois.figurinhas.size)
            assertEquals(antiga, dois.figurinhas.first())
            iguais(antes, retrato(m, dois, antiga))
            val nova = dois.figurinhas.last()
            assertEquals(listOf("😀"), nova.emojis)
            assertFalse(antes.getValue(antiga.arquivo).contentEquals(m.pacotes.arquivo(dois, nova.arquivo).readBytes()))
            assertTrue(m.pacotes.arquivo(dois, nova.nomeDoSom!!).length() in 1 until antes.getValue(antiga.nomeDoSom!!).size.toLong())
            assertTrue(m.aviso, m.aviso!!.contains("A antiga continua como estava"))

            // As duas reabrem com a própria edição, e a nova também vai para outro pacote.
            editar(m, dois, antiga); assertEquals(20, m.edicao.giro); tela { m.fecharEditor() }
            editar(m, dois, nova); assertEquals(75, m.edicao.giro)
            tela { m.salvar(outro, "", comoNova = true) }; fechou(m)
            assertEquals(1, m.pacotes.ler(outro.id)!!.figurinhas.size)
            assertEquals(dois, m.pacotes.ler(pacote.id))

            // Sem `comoNova`, continua trocando no lugar.
            editar(m, dois, nova)
            tela { m.mudar(m.edicao.copy(giro = 5)); m.salvar(null, "") }; fechou(m)
            val final = m.pacotes.ler(pacote.id)!!
            assertEquals(dois.figurinhas.map { it.arquivo }, final.figurinhas.map { it.arquivo })
            iguais(antes, retrato(m, final, antiga))
        } finally { for (p in listOf(pacote, outro)) m.pacotes.excluir(p); foto.delete(); audio.delete() }
    }

    private fun nos(n: AccessibilityNodeInfo? = i.uiAutomation.rootInActiveWindow): List<AccessibilityNodeInfo> =
        if (n == null) emptyList() else listOf(n) + (0 until n.childCount).flatMap { nos(n.getChild(it)) }
    private fun achar(texto: String): AccessibilityNodeInfo? {
        if (Build.VERSION.SDK_INT >= 34) i.uiAutomation.clearCache()
        return nos().lastOrNull { it.text?.toString() == texto || it.contentDescription?.toString() == texto }
    }
    private fun no(texto: String): AccessibilityNodeInfo {
        val fim = SystemClock.uptimeMillis() + 20_000
        while (SystemClock.uptimeMillis() < fim) { achar(texto)?.let { return it }; Thread.sleep(150) }
        fotografar("salvar-falha.png"); error("Controle não encontrado: $texto")
    }
    private fun tocar(texto: String) {
        val b = Rect(); no(texto).getBoundsInScreen(b); val inicio = SystemClock.uptimeMillis()
        val dedo = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER })
        val ponto = arrayOf(MotionEvent.PointerCoords().apply { x = b.centerX().toFloat(); y = b.centerY().toFloat(); pressure = 1f; size = 1f })
        for (acao in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) MotionEvent.obtain(inicio, SystemClock.uptimeMillis(), acao, 1, dedo, ponto,
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0).also { i.sendPointerSync(it); it.recycle() }
        i.waitForIdleSync(); Thread.sleep(300)
    }
    private fun fotografar(nome: String) {
        i.uiAutomation.takeScreenshot()?.let { b -> File(app.filesDir, nome).outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }; b.recycle() }
    }

    /** Pela tela: a pergunta aparece no botão Salvar e na prévia final, e cada resposta faz o que diz. */
    @Test fun aTelaPerguntaENaoSalvaSemResposta() {
        val m = modelo(); val foto = foto("como-nova-tela.png")
        val pacote = m.pacotes.criar("Pela tela", false)
        abrir(m, foto); tela { m.salvar(pacote, "") }; fechou(m)
        val um = m.pacotes.ler(pacote.id)!!; val antiga = um.figurinhas.single(); val antes = retrato(m, um, antiga)
        val a = i.startActivitySync(Intent().setClassName(app.packageName, "br.com.smellsliketech.converter.EditorDeTesteActivity")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as ComponentActivity
        try {
            editar(m, um, antiga); tela { m.aviso = null; m.mudar(m.edicao.copy(giro = 45)) }
            tela { a.setContent { TemaDoConverter { TelaDasFigurinhas(m, true, {}, {}) } } }
            tocar("Salvar alterações"); no("Como quer salvar?"); fotografar("salvar-pergunta.png")
            tocar("Cancelar"); Thread.sleep(300)
            assertNotNull("cancelar continua editando", m.origem); assertEquals(45, m.edicao.giro)
            assertEquals(um, m.pacotes.ler(pacote.id))

            tocar("Salvar alterações"); tocar("Salvar como nova figurinha"); no("Pela tela (1/30)"); fotografar("salvar-nova.png")
            tocar("Salvar"); fechou(m)
            val dois = m.pacotes.ler(pacote.id)!!
            assertEquals(2, dois.figurinhas.size); iguais(antes, retrato(m, dois, antiga))
            no("Ok"); fotografar("salvar-aviso.png"); tocar("Ok")

            // Pela prévia final: a mesma pergunta, e agora em cima da antiga.
            editar(m, dois, antiga); tela { m.mudar(m.edicao.copy(giro = 90)); m.verComoFica() }
            esperar("prévia final") { m.ocupado == null && m.exibindoPreviaFinal }
            val previa = m.previaFinal!!.arquivo.readBytes()
            tocar("Salvar alterações"); tocar("Salvar em cima da antiga"); fechou(m)
            val final = m.pacotes.ler(pacote.id)!!
            assertEquals(dois.figurinhas.map { it.arquivo }, final.figurinhas.map { it.arquivo })
            assertArrayEquals(previa, m.pacotes.arquivo(final, antiga.arquivo).readBytes())
            tocar("Ok")

            // Figurinha nova não pergunta: vai direto para a escolha do pacote.
            abrir(m, foto); tocar("Salvar no pacote"); no("Pela tela (2/30)"); assertNull(achar("Como quer salvar?")); tocar("Cancelar")
        } finally { tela { m.fecharEditor(); a.finish() }; m.pacotes.ler(pacote.id)?.let { m.pacotes.excluir(it) }; foto.delete() }
    }

    /** Pacote cheio: a nova só pode ir para outro, e a tela diz isso. */
    @Test fun pacoteCheioOfereceOutro() {
        val m = modelo(); val foto = foto("como-nova-cheio.png")
        val pacote = m.pacotes.criar("Cheio", false)
        abrir(m, foto); tela { m.salvar(pacote, "") }; fechou(m)
        var cheio = m.pacotes.ler(pacote.id)!!; val primeira = cheio.figurinhas.first()
        val webp = m.pacotes.arquivo(cheio, primeira.arquivo).readBytes()
        while (!cheio.cheio) cheio = m.pacotes.adicionar(cheio, webp, listOf("😀"))
        tela { m.recarregar() }
        val a = i.startActivitySync(Intent().setClassName(app.packageName, "br.com.smellsliketech.converter.EditorDeTesteActivity")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as ComponentActivity
        try {
            editar(m, cheio, primeira); tela { m.aviso = null }
            assertTrue(m.pacotesCompativeis().none { it.id == cheio.id })
            tela { a.setContent { TemaDoConverter { TelaDasFigurinhas(m, true, {}, {}) } } }
            tocar("Salvar alterações"); tocar("Salvar como nova figurinha")
            no("“Cheio” já tem 30 figurinhas, o máximo do WhatsApp. Escolha outro pacote."); no("Nome do pacote"); fotografar("salvar-cheio.png")
            tela { m.salvar(null, "Do cheio", comoNova = true) }; fechou(m)
            assertEquals("Do cheio", m.pacoteAberto!!.nome); assertEquals(1, m.pacoteAberto!!.figurinhas.size)
            assertEquals(cheio, m.pacotes.ler(cheio.id))
        } finally {
            tela { m.fecharEditor(); a.finish() }
            m.pacotes.listar().filter { it.nome in listOf("Cheio", "Do cheio") }.forEach { m.pacotes.excluir(it) }; foto.delete()
        }
    }
}
