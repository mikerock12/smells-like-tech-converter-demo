package br.com.smellsliketech.converter.player

import android.graphics.Rect
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.app.Instrumentation
import android.content.ContentValues
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import br.com.smellsliketech.converter.MainActivity
import br.com.smellsliketech.converter.traduz
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertArrayEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Abas do editor de texto: cada arquivo guarda as próprias alterações, e "Salvar como" grava onde o usuário escolher. */
@RunWith(AndroidJUnit4::class)
class PlayerAbasRuntimeTest {
    private val instrumentacao = InstrumentationRegistry.getInstrumentation()
    private val contexto = instrumentacao.targetContext
    private val resolver = contexto.contentResolver

    private fun criar(nome: String, conteudo: String): Uri {
        val uri = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, nome)
            put(MediaStore.Downloads.MIME_TYPE, "text/plain")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }))
        requireNotNull(resolver.openOutputStream(uri)).use { it.write(conteudo.toByteArray()) }
        resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        return uri
    }

    private fun abrir(uri: Uri) = Intent(contexto, MainActivity::class.java).setAction(Intent.ACTION_VIEW)
        .setDataAndType(uri, "text/plain").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)

    private fun ler(uri: Uri) = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

    @Test fun abasGuardamAlteracoesEFecharPedeConfirmacao() {
        assumeTrue(Build.VERSION.SDK_INT >= 30)
        contexto.getSharedPreferences("player-editor", android.content.Context.MODE_PRIVATE).edit().putBoolean("numeros", false).commit()
        val a = criar("slt-player-aba-a.txt", "alfa\n")
        val b = criar("slt-player-aba-b.txt", "beta\n")
        val destino = criar("slt-player-aba-como.txt", "")
        // O pedido de "Salvar como" leva a categoria OPENABLE e o tipo text/plain: o filtro precisa dos dois.
        val filtro = IntentFilter(Intent.ACTION_CREATE_DOCUMENT, "text/plain").apply { addCategory(Intent.CATEGORY_OPENABLE) }
        val monitor = instrumentacao.addMonitor(filtro,
            Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(destino)), true)
        try {
            ActivityScenario.launch<MainActivity>(abrir(a)).use {
                tocar(traduz("Sair da tela cheia"))
                esperar { texto() == "alfa\n" }
                escrever("alfa editada\n")
                contexto.startActivity(abrir(b).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                tocar(traduz("Sair da tela cheia"))
                esperar { texto() == "beta\n" }
                // A aba de A ficou marcada como alterada e devolve o texto editado.
                tocarAba("● slt-player-aba-a.txt")
                esperar { texto() == "alfa editada\n" }
                assertArrayEquals("alfa\n".toByteArray(), ler(a))

                tocar(traduz("Salvar como"))
                tocar(traduz("Confirmar e salvar"))
                esperar { ler(destino).contentEquals("alfa editada\n".toByteArray()) }
                // Salva, a aba deixa de ter alterações pendentes; o original não muda.
                esperar { textos().none { it.startsWith("● slt-player-aba-a.txt") } }
                assertArrayEquals("alfa\n".toByteArray(), ler(a))

                tocarAba("slt-player-aba-b.txt")
                esperar { texto() == "beta\n" }
                escrever("beta editada\n")
                tocarNaFileira { it.contentDescription?.toString() == "${traduz("Fechar aba")} slt-player-aba-b.txt" }
                tocar(traduz("Descartar alterações"))
                // A edição de A foi para a cópia no "Salvar como": a aba reabre o original, que não mudou.
                esperar { texto() == "alfa\n" && textos().none { it.contains("slt-player-aba-b.txt") } }
                assertArrayEquals("beta\n".toByteArray(), ler(b))
            }
        } finally {
            instrumentacao.removeMonitor(monitor)
            for (uri in listOf(a, b, destino)) resolver.delete(uri, null, null)
            File(contexto.filesDir, "player/rascunhos").deleteRecursively()
        }
    }

    private fun texto() = campo(traduz("Texto"))?.text?.toString()

    private fun escrever(valor: String) {
        esperar {
            campo(traduz("Texto"))?.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,
                Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, valor) }) == true
        }
        esperar { texto() == valor }
        campo(traduz("Texto"))?.performAction(AccessibilityNodeInfo.ACTION_CLEAR_FOCUS)
    }

    private fun textos() = raiz()?.let { raiz -> nos(raiz).mapNotNull { (it.text ?: it.contentDescription)?.toString() }.toList() }.orEmpty()

    private fun tocar(rotulo: String) = clicar { (it.text ?: it.contentDescription)?.toString()?.startsWith(rotulo) == true }

    /** Toca um item da fileira de abas, que rola na horizontal: percorre a fileira até o alvo aparecer. */
    private fun tocarNaFileira(filtro: (AccessibilityNodeInfo) -> Boolean) {
        var passo = 0
        esperar {
            val raiz = raiz() ?: return@esperar false
            val fileira = nos(raiz).firstOrNull { it.contentDescription?.toString() == traduz("Abas abertas") }
            if (fileira == null) {
                // A página rolou para baixo (por exemplo, depois de salvar): volta ao topo, onde ficam as abas.
                nos(raiz).firstOrNull { it.isScrollable && !it.isEditable }?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
                return@esperar false
            }
            val achado = nos(raiz).firstOrNull(filtro)
            val botao = generateSequence(achado) { it.parent }.firstOrNull { it.isClickable }
            if (botao != null && botao.isEnabled && botao.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return@esperar true
            // Vai até o início e depois avança aos poucos.
            if (passo++ == 0) repeat(10) { fileira.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) }
            else if (!fileira.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) passo = 0
            false
        }
    }

    private fun tocarAba(rotulo: String) = tocarNaFileira { it.text?.toString() == rotulo }

    private fun clicar(filtro: (AccessibilityNodeInfo) -> Boolean) = esperar {
        val raiz = raiz() ?: return@esperar false
        val achado = nos(raiz).firstOrNull(filtro)
        val botao = generateSequence(achado) { it.parent }.firstOrNull { it.isClickable }
        if (botao != null && botao.isEnabled && botao.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return@esperar true
        if (achado == null) rolar(raiz)
        false
    }

    private var sentido = AccessibilityNodeInfo.ACTION_SCROLL_FORWARD

    private fun rolar(raiz: AccessibilityNodeInfo) {
        // Fora da tela cheia, o visor fica fixo no alto e os ajustes rolam embaixo: a área
        // rolável mais baixa da tela é a de ajustes (a fileira de abas também rola, na horizontal).
        val rolavel = nos(raiz).filter { it.isScrollable && !it.isEditable }.maxByOrNull { no ->
            Rect().also { no.getBoundsInScreen(it) }.let { it.bottom * 4096L + it.height() }
        } ?: return
        if (!rolavel.performAction(sentido)) {
            sentido = if (sentido == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            else AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            rolavel.performAction(sentido)
        }
    }

    private fun campo(rotulo: String): AccessibilityNodeInfo? {
        val raiz = raiz() ?: return null
        val achado = nos(raiz).firstOrNull { no ->
            no.isEditable && (no.hintText?.toString() == rotulo || nos(no).drop(1).any { it.text?.toString() == rotulo })
        }
        if (achado == null) rolar(raiz)
        return achado
    }

    /**
     * Raiz da janela do próprio app. Com o campo de texto em foco, a janela ativa pode ser um popup
     * que só expõe o texto do campo; por isso a busca percorre as janelas interativas.
     */
    private fun raiz(): AccessibilityNodeInfo? {
        val automacao = instrumentacao.uiAutomation
        if (Build.VERSION.SDK_INT >= 34) automacao.clearCache()
        val info = automacao.serviceInfo
        if (info.flags and AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS == 0) {
            info.flags = info.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            automacao.serviceInfo = info
        }
        val pacote = contexto.packageName
        // Popups do campo de texto também são janelas do app: fica a janela do app com mais nós.
        return automacao.windows.mapNotNull { it.root }.filter { it.packageName == pacote }
            .maxByOrNull { nos(it).count() } ?: automacao.rootInActiveWindow
    }

    private fun nos(raiz: AccessibilityNodeInfo): Sequence<AccessibilityNodeInfo> = sequence {
        yield(raiz)
        for (i in 0 until raiz.childCount) raiz.getChild(i)?.let { yieldAll(nos(it)) }
    }

    private fun esperar(condicao: () -> Boolean) {
        val limite = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (System.nanoTime() < limite) {
            if (condicao()) return
            Thread.sleep(50)
        }
        val tela = raiz()?.let { raiz -> nos(raiz).mapNotNull { it.text ?: it.contentDescription }.joinToString(" | ") }
        throw AssertionError("O Player não chegou ao estado esperado em 10 segundos. Tela: $tela")
    }
}
