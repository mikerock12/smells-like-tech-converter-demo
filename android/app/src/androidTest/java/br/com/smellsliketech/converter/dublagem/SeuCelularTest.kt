package br.com.smellsliketech.converter.dublagem

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import br.com.smellsliketech.converter.ui.AjustesDaDublagem
import br.com.smellsliketech.converter.ui.TemaDoConverter
import br.com.smellsliketech.converter.ui.podeDublar
import java.io.File
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** O cartão "Seu celular" e a trava da geração, num aparelho que dá conta, num que só faz a Rápida e num que não roda. */
@RunWith(AndroidJUnit4::class)
class SeuCelularTest {
    private val i = InstrumentationRegistry.getInstrumentation()
    private val contexto = i.targetContext

    @After fun limpar() { CapacidadeDoAparelho.simulado = null }

    @Test fun cadaCelularVeOQueRodaNele() {
        i.uiAutomation.serviceInfo = i.uiAutomation.serviceInfo.apply { flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS }
        val topo = Aparelho("Mediatek MT6899Z_A/ZA", listOf(2100, 2100, 2100, 2100, 3000, 3000, 3000, 3250), setOf("asimd", "asimddp"), 11_312, 5_128, "Mali-G720 MC7", true)
        val casos = listOf(
            Triple("topo", topo, true),
            Triple("medio", topo.copy(processador = "Qualcomm SM6225", frequencias = List(4) { 1900 } + List(4) { 2400 }, memoriaMb = 5_700, livreMb = 2_100, placa = "Adreno 610"), false),
            Triple("simples", topo.copy(processador = "Unisoc T606", frequencias = List(6) { 1600 } + List(2) { 1600 }, memoriaMb = 3_700, livreMb = 1_100, placa = "Mali-G57"), false),
        )
        for ((nome, aparelho, roda) in casos) {
            CapacidadeDoAparelho.simulado = aparelho
            val rolagem = ScrollState(0)
            val atividade = i.startActivitySync(Intent().setClassName(contexto.packageName, "br.com.smellsliketech.converter.EditorDeTesteActivity")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as ComponentActivity
            try {
                i.runOnMainSync {
                    atividade.setContent {
                        TemaDoConverter {
                            Surface {
                                Column(Modifier.verticalScroll(rolagem).padding(16.dp)) {
                                    Spacer(Modifier.height(32.dp))
                                    // A escolha não muda aqui: o botão precisa travar mesmo que a tela ainda peça a voz imitada.
                                    AjustesDaDublagem(null, VOZ) {}
                                    Button(enabled = podeDublar(VOZ), onClick = {}) { Text(CRIAR) }
                                }
                            }
                        }
                    }
                }
                esperar("Seu celular")
                esperar(aparelho.placa)
                Thread.sleep(800)
                fotografar("celular-$nome.png")
                assertTrue(nome, CapacidadeDoAparelho.podeGerar(contexto, VOZ) == roda)
                // A árvore do Compose só traz o que está à vista: junta os textos descendo a tela.
                val textos = mutableSetOf<String>()
                do {
                    textos += textos()
                    val chegou = rolagem.value >= rolagem.maxValue
                    i.runOnMainSync { MainScope().launch { rolagem.scrollTo(rolagem.value + 300) } }
                    Thread.sleep(400)
                } while (!chegou)
                fotografar("celular-$nome-fim.png")
                assertTrue(CRIAR in textos)
                assertTrue("botão", todos().first { it.text?.toString() == CRIAR }.let { it.isEnabled && it.parent?.isEnabled != false } == roda)
                if (nome == "simples") assertTrue(textos.any { it.startsWith("Este celular não tem o necessário") } && textos.any { it == "Ver a versão para PC" })
                else assertFalse(textos.any { it == "Ver a versão para PC" })
                if (nome == "medio") assertTrue(textos.any { "Não roda neste celular" in it && "GB de memória e ele tem" in it })
            } finally { i.runOnMainSync { atividade.finish() } }
        }
    }

    private fun todos(): List<AccessibilityNodeInfo> {
        if (Build.VERSION.SDK_INT >= 34) i.uiAutomation.clearCache()
        fun abrir(n: AccessibilityNodeInfo): List<AccessibilityNodeInfo> = listOf(n) + (0 until n.childCount).mapNotNull(n::getChild).flatMap(::abrir)
        return i.uiAutomation.windows.mapNotNull { it.root }.flatMap(::abrir)
    }
    private fun textos() = todos().mapNotNull { it.text?.toString() }
    private fun esperar(parte: String) {
        val limite = SystemClock.uptimeMillis() + 30_000
        while (textos().none { parte in it }) {
            if (SystemClock.uptimeMillis() > limite) { fotografar("celular-falha.png"); error("Não apareceu: $parte") }
            Thread.sleep(300)
        }
    }
    private fun fotografar(nome: String) {
        i.uiAutomation.takeScreenshot()?.let { b -> File(contexto.getExternalFilesDir(null), nome).outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }
    }

    private companion object {
        const val VOZ = """{"idioma":"en","modelo":"voz"}"""
        const val CRIAR = "Criar dublagem de teste"
    }
}
