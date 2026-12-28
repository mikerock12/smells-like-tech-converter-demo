package br.com.smellsliketech.converter

import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import br.com.smellsliketech.converter.ui.OficinaViewModel
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TelasEmOutroIdiomaTest {
    @Test fun idiomasComDadosLocais() = runBlocking {
        val teste = InstrumentationRegistry.getInstrumentation()
        IdiomaDoApp.inicializar(teste.targetContext)
        val anterior = IdiomaDoApp.atual
        for (id in listOf("en-US", "ar")) {
            val idioma = IdiomaDoApp.idiomas.first { it.id == id }
            val instalado = IdiomaDoApp.instalado(idioma)
            if (!instalado) IdiomaDoApp.instalar(idioma, teste.context.assets.open("$id.json").use { it.readBytes() })
            try {
                val antes = SystemClock.elapsedRealtime()
                IdiomaDoApp.escolher(idioma)
                val pronto = SystemClock.elapsedRealtime()
                assertEquals(id == "ar", IdiomaDoApp.rtl)
                assertEquals(if (id == "ar") "تأكيد الحذف" else "Confirm deletion", traduz("Confirmar exclusão"))
                check("Voz 9.wav" in traduz("Excluir {0}", "Voz 9.wav"))
                ActivityScenario.launch(MainActivity::class.java).use { app ->
                    Log.i("TelasIdioma", "$id pacote=${pronto - antes} ms, abertura=${SystemClock.elapsedRealtime() - pronto} ms")
                    for (tela in listOf("INICIO", "LICENCA", "CLOUD", "CONVERTER", "MUSICA", "ESTUDIO", "IMAGEM")) {
                        app.onActivity {
                            val modelo = ViewModelProvider(it)[OficinaViewModel::class.java]
                            modelo.mostrarLicenca = tela == "LICENCA"
                            modelo.mostrarCloudSync = tela == "CLOUD"
                            modelo.tela = OficinaViewModel.Tela.entries.find { opcao -> opcao.name == tela } ?: OficinaViewModel.Tela.INICIO
                            modelo.aviso = if (tela == "CONVERTER") "Falta espaço" else null
                        }
                        teste.waitForIdleSync()
                        SystemClock.sleep(1300)
                        val captura = checkNotNull(teste.uiAutomation.takeScreenshot())
                        File(teste.targetContext.getExternalFilesDir(null), "$id-$tela.png").outputStream().use {
                            check(captura.compress(Bitmap.CompressFormat.PNG, 100, it))
                        }
                        captura.recycle()
                    }
                }
            } finally {
                IdiomaDoApp.escolher(IdiomaDoApp.idiomas.first { it.id == anterior })
                if (!instalado) IdiomaDoApp.excluir(idioma)
            }
        }
    }
}
