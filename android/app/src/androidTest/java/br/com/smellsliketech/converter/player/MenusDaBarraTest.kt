package br.com.smellsliketech.converter.player

import android.app.Instrumentation
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import android.provider.MediaStore
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import br.com.smellsliketech.converter.traduz
import java.io.File
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Faixa de áudio e legendas ao lado da barra de busca, dentro e fora da tela cheia. O vídeo do teste é mudo. */
@RunWith(AndroidJUnit4::class)
class MenusDaBarraTest {
    private val inst: Instrumentation = InstrumentationRegistry.getInstrumentation()
    private val contexto = inst.targetContext

    @Test fun nomesDosIdiomas() {
        val pt = Locale.forLanguageTag("pt-BR")
        assertEquals("Português", nomeDoIdioma("por", pt))
        assertEquals("Inglês", nomeDoIdioma("eng", pt))
        assertEquals("Alemão", nomeDoIdioma("ger", pt))
        assertEquals("Espanhol", nomeDoIdioma("es-419", pt))
        assertNull(nomeDoIdioma("und", pt))
        assertNull(nomeDoIdioma("", pt))
    }

    @Test fun trocaFaixaELegendaAoLadoDaBarra() {
        val nome = "slt-faixas-${SystemClock.elapsedRealtime()}.mkv"
        val resolver = contexto.contentResolver
        val uri = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, nome)
            put(MediaStore.Downloads.MIME_TYPE, "video/x-matroska")
        }))
        try {
            inst.context.assets.open("duas-faixas.mkv").use { entrada -> requireNotNull(resolver.openOutputStream(uri)).use(entrada::copyTo) }
            val abrir = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/x-matroska").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                .setClassName(contexto, PlayerActivity::class.java.name)
            ActivityScenario.launch<PlayerActivity>(abrir).use {
                // Tela cheia: os botões ficam na mesma linha da barra de busca.
                val barra = traduz("Posição da reprodução")
                esperar("barra") { mostrarControles(); achar(barra) != null }
                val meio = limites(barra).centerY()
                for (botao in listOf("Faixa de áudio", "Legendas", "Sair da tela cheia"))
                    assertTrue("$botao fora da linha da barra", kotlin.math.abs(limites(traduz(botao)).centerY() - meio) < 24)
                foto("1-tela-cheia")

                tocar("Faixa de áudio")
                esperar("menu de áudio") { marcada("Faixa 1 · Português") == true && marcada("Faixa 2 · Inglês") == false }
                foto("2-menu-audio")
                // Com o menu aberto, os controles não somem.
                Thread.sleep(5000)
                assertEquals(true, marcada("Faixa 1 · Português"))
                tocar("Faixa 2 · Inglês")
                tocar("Faixa de áudio")
                // O estado vem do próprio MediaPlayer.
                esperar("segunda faixa") { marcada("Faixa 2 · Inglês") == true && marcada("Faixa 1 · Português") == false }
                tocar("Faixa 2 · Inglês")

                tocar("Legendas")
                esperar("menu de legendas") { marcada("Desativada") == true && achar("Legenda 1 · Português") != null }
                foto("3-menu-legendas")
                tocar("Legenda 1 · Português")
                esperar("legenda na tela") { achar("Legenda em português") != null }
                // A mídia tem 40 s. Mesmo em um emulador lento as duas legendas
                // precisam ser comparadas no mesmo instante, antes de chegar ao fim.
                tocar("Pausar")
                esperar("legenda pausada") { achar(traduz("Reproduzir")) != null && achar("Legenda em português") != null }
                tocar("Legendas")
                esperar("marcada") { marcada("Legenda 1 · Português") == true }
                tocar("Segunda legenda")
                tocar("Legenda 2 · Inglês")
                esperar("as duas legendas") { achar("Legenda em português") != null && achar("English subtitle") != null }
                esperar("legenda acima dos controles") { mostrarControles(); achar(barra)?.let { b ->
                    val r = Rect().also(b::getBoundsInScreen); val l = Rect(); achar("Legenda em português")?.getBoundsInScreen(l); !l.isEmpty && l.bottom <= r.top } == true }
                foto("4-duas-legendas")
                tocar("Legendas")
                tocar("Desativada")
                esperar("primeira some") { achar("Legenda em português") == null && achar("English subtitle") != null }

                // "Mais opções" sai da tela cheia e mostra o painel; os botões continuam ao lado da barra.
                tocar("Legendas")
                tocar("Mais opções de legenda")
                esperar("painel de legendas") { achar(traduz("Tela cheia")) != null && achar(traduz("Legenda 1")) != null }
                foto("5-fora-da-tela-cheia")
                esperar("ações do arquivo") { achar(traduz("Compartilhar")) != null }
                tocar("Informações da mídia")
                esperar("dados do vídeo") { raiz()?.let { r -> nos(r).any { it.text?.contains(nome) == true } } == true &&
                    achar(traduz("Fechar")) != null }
                foto("6-informacoes")
                tocar("Fechar")
                val envio = compartilharMidia(contexto, Fonte(uri, nome, 2 shl 8))
                assertEquals(Intent.ACTION_SEND, envio.action)
                assertEquals(uri, envio.clipData?.getItemAt(0)?.uri)
                assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, envio.flags)
                assertEquals(resolver.getType(uri), envio.type)
                val linha = limites(barra).centerY()
                for (botao in listOf("Faixa de áudio", "Tela cheia"))
                    assertTrue("$botao fora da linha", kotlin.math.abs(limites(traduz(botao)).centerY() - linha) < 24)
                tocar("Faixa de áudio")
                esperar("menu fora da tela cheia") { marcada("Faixa 2 · Inglês") == true }
                tocar("Faixa 1 · Português")
            }
        } finally {
            resolver.delete(uri, null, null)
            RecentesDoPlayer.de(contexto).limpar()
        }
    }

    private fun raiz(): AccessibilityNodeInfo? { inst.uiAutomation.clearCache(); return inst.uiAutomation.rootInActiveWindow }

    private fun nos(no: AccessibilityNodeInfo): Sequence<AccessibilityNodeInfo> = sequence {
        yield(no)
        for (i in 0 until no.childCount) no.getChild(i)?.let { yieldAll(nos(it)) }
    }

    private fun achar(rotulo: String): AccessibilityNodeInfo? = raiz()?.let { r ->
        nos(r).filter { it.isVisibleToUser && (it.text?.toString() == rotulo || it.contentDescription?.toString() == rotulo) }
            .sortedByDescending { it.isClickable }.firstOrNull()
    }

    private fun clicavel(no: AccessibilityNodeInfo) = generateSequence(no) { it.parent }.firstOrNull { it.isClickable }

    private fun marcada(rotulo: String): Boolean? = achar(rotulo)?.let { no -> generateSequence(no) { it.parent }.take(4).any { it.isSelected || it.isChecked } }

    private fun limites(rotulo: String) = Rect().also { r ->
        esperar(rotulo) { mostrarControles(); achar(rotulo)?.getBoundsInScreen(r) != null }
    }

    /** Os controles somem sozinhos no vídeo em tela cheia: sem a barra à vista, um toque no meio os traz. */
    private fun mostrarControles() {
        if (achar(traduz("Posição da reprodução")) != null || achar(traduz("Desativada")) != null) return
        val r = Rect().also { raiz()?.getBoundsInScreen(it) }
        if (r.isEmpty) return
        inst.uiAutomation.executeShellCommand("input tap ${r.centerX()} ${r.height() / 3}").close()
        Thread.sleep(700)
    }

    private fun tocar(texto: String) = esperar("tocar em $texto") {
        val rotulo = traduz(texto)
        val no = achar(rotulo)
        if (no == null) { mostrarControles(); false } else clicavel(no)?.takeIf { it.isEnabled }?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
    }

    private fun esperar(oque: String, condicao: () -> Boolean) {
        val limite = SystemClock.elapsedRealtime() + 20_000
        while (SystemClock.elapsedRealtime() < limite) { if (condicao()) return; Thread.sleep(100) }
        foto("falha")
        throw AssertionError("Não aconteceu: $oque. Na tela: " + raiz()?.let { r -> nos(r).mapNotNull { it.text ?: it.contentDescription }.joinToString(" | ") })
    }

    private fun foto(nome: String) {
        val destino = File(requireNotNull(contexto.getExternalFilesDir(null)), "barra-$nome.png")
        inst.uiAutomation.takeScreenshot()?.let { imagem -> destino.outputStream().use { imagem.compress(Bitmap.CompressFormat.PNG, 100, it) } }
    }
}
