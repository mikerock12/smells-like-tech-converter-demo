package br.com.smellsliketech.converter.player

import java.io.ByteArrayInputStream
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

class LegendaAutomaticaTest {
    /** Os mesmos casos que a web e o Windows conferem, em fixtures/player/asr/impressao.json. */
    @Test
    fun impressaoIgualNosTresAplicativos() {
        val json = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "fixtures/player/asr/impressao.json") }.first { it.isFile }.readText()
        val casos = Regex("""\{\s*"size":\s*(\d+),\s*"model":\s*"([^"]+)",\s*"language":\s*"([^"]+)",\s*"key":\s*"([0-9a-f]{64})"\s*}""")
            .findAll(json).toList()
        assertEquals(4, casos.size)
        for (caso in casos) {
            val (tamanho, modelo, idioma, chave) = caso.destructured
            val bytes = ByteArray(tamanho.toInt()) { ((it * 31 + 7) and 255).toByte() }
            assertEquals(chave, LegendaAutomatica.impressao(bytes.size.toLong(), modelo, idioma) { ByteArrayInputStream(bytes) })
        }
    }
}
