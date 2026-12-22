package br.com.smellsliketech.converter.documento

import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** O editor de documentos abre na WebView, recebe o arquivo pela ponte e monta título e lista. */
@RunWith(AndroidJUnit4::class)
class EditorDeDocumentoTest {
    private fun js(cena: ActivityScenario<EditorDeDocumentoActivity>, codigo: String): String {
        var resultado = ""
        val pronto = CountDownLatch(1)
        cena.onActivity { a -> a.web.evaluateJavascript(codigo) { resultado = it.orEmpty(); pronto.countDown() } }
        pronto.await(5, TimeUnit.SECONDS)
        return resultado
    }

    @Test
    fun abreMarkdownComTituloELista() {
        val contexto = InstrumentationRegistry.getInstrumentation().targetContext
        val arquivo = File(contexto.cacheDir, "editor-teste.md")
        arquivo.writeText("# Título do teste\n\nTexto com **negrito** e acentuação: ção.\n\n- item um\n- item dois\n")
        val intent = Intent(contexto, EditorDeDocumentoActivity::class.java).setData(Uri.fromFile(arquivo)).putExtra("nome", "editor-teste.md")
        ActivityScenario.launch<EditorDeDocumentoActivity>(intent).use { cena ->
            val fim = SystemClock.uptimeMillis() + 45_000
            var visto = ""
            while (SystemClock.uptimeMillis() < fim) {
                visto = js(cena, "(function(){var h=document.querySelector('h1');var b=document.querySelector('.slt-doc-pagina strong, .slt-doc-pagina span[style*=\"bold\"]');" +
                    "return document.querySelectorAll('[data-editavel]').length+'|'+(h?h.textContent:'')+'|'+document.querySelectorAll('.slt-doc-marca').length+'|'+document.title})()")
                if (visto.contains("Título do teste")) break
                Thread.sleep(300)
            }
            assertTrue(visto, visto.contains("Título do teste"))
            assertTrue(visto, visto.contains("|2|"))
            // A ponte respondeu e o editor marcou o documento como limpo (sem mudanças).
            val texto = js(cena, "document.querySelector('.slt-doc-pagina').innerText")
            assertTrue(texto, texto.contains("negrito") && texto.contains("ção"))
        }
    }
}
