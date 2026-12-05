package br.com.smellsliketech.converter

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class IdiomaDoAppTest {
    @Test fun validaAtivaEExcluiPacoteSemRede() = runBlocking {
        val teste = InstrumentationRegistry.getInstrumentation()
        IdiomaDoApp.inicializar(teste.targetContext)
        val arabico = IdiomaDoApp.idiomas.first { it.id == "ar" }
        val arquivo = teste.context.assets.open("ar.json").use { it.readBytes() }
        IdiomaDoApp.excluir(arabico)
        try {
            val estragado = arquivo.copyOf().apply { this[30] = (this[30].toInt() xor 1).toByte() }
            assertTrue(runCatching { IdiomaDoApp.instalar(arabico, estragado) }.isFailure)
            assertFalse(IdiomaDoApp.instalado(arabico))
            IdiomaDoApp.instalar(arabico, arquivo)
            assertTrue(IdiomaDoApp.instalado(arabico))
            IdiomaDoApp.escolher(arabico)
            assertEquals("اللغة", traduz("Idioma"))
            assertTrue(IdiomaDoApp.rtl)
        } finally { IdiomaDoApp.excluir(arabico) }
        assertEquals(IdiomaDoApp.BASE, IdiomaDoApp.atual)
        assertFalse(IdiomaDoApp.instalado(arabico))
    }
}
