package br.com.smellsliketech.converter.dublagem

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DenunciaDeIaTest {
    @Test
    fun levaSoMotivoVersaoQualidadeEIdioma() {
        val corpo = JSONObject(DenunciaDeIa.corpo("voz", "rapida", "en"))
        assertEquals(setOf("motivo", "app", "versao", "modelo", "idioma"), corpo.keys().asSequence().toSet())
        assertTrue(corpo.getString("versao").matches(Regex("^[0-9.]{1,16}$")))
    }
}
