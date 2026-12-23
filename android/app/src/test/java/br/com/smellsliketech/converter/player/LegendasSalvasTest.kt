package br.com.smellsliketech.converter.player

import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class LegendasSalvasTest {
    private val texto = generateSequence(File("").absoluteFile) { it.parentFile }
        .map { File(it, "fixtures/player/legenda-salva/exemplo.json") }.first { it.isFile }.readText().trim()

    /** O mesmo arquivo que a web e o Windows conferem. */
    @Test
    fun leEEscreveOArquivoDosTresAplicativos() {
        val trilhas = LegendasSalvas.ler(texto)
        assertEquals(AjusteDaLegenda(-1_500_000, 1.001), trilhas[0]!!.ajuste)
        assertEquals("Olá, ação!\nSegunda linha", trilhas[0]!!.falas[0].texto)
        val escrito = LegendasSalvas.escrever(trilhas) { it.nome.contains("Tradução") }
        assertEquals(simples(JSONObject(texto)), simples(JSONObject(escrito)))
        assertEquals(null, LegendasSalvas.ler(LegendasSalvas.escrever(listOf(null, trilhas[1])) { true })[0])
    }

    /** O JSON como mapas e listas, para comparar sem depender da ordem nem de inteiro × decimal. */
    private fun simples(valor: Any?): Any? = when (valor) {
        is JSONObject -> valor.keys().asSequence().associateWith { simples(valor.get(it)) }
        is JSONArray -> (0 until valor.length()).map { simples(valor.get(it)) }
        is Number -> valor.toDouble()
        else -> valor
    }

    @Test
    fun recusaVazioEArquivoEstragado() {
        assertThrows(ErroDeLegenda::class.java) { LegendasSalvas.escrever(listOf(null, null)) { false } }
        for (ruim in listOf(texto.replace(".v1", ".v9"), texto.replace("\"escala\":1.001", "\"escala\":0"),
            texto.replace("\"trilha\":1", "\"trilha\":2"), texto.replace("\"fim\":2500000", "\"fim\":1")))
            assertThrows(Exception::class.java) { LegendasSalvas.ler(ruim) }
    }
}
