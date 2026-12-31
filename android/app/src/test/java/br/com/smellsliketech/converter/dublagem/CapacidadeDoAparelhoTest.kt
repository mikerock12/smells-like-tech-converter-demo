package br.com.smellsliketech.converter.dublagem

import br.com.smellsliketech.converter.dublagem.Aparelho.Falta
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

class CapacidadeDoAparelhoTest {
    private val catalogo = CatalogoDaDublagem(generateSequence(File("").absoluteFile) { it.parentFile }
        .map { File(it, "packages/converter-core/dublagem/dublagem-modelos.json") }.first { it.isFile }.readText())
    private fun falta(a: Aparelho, modelo: String = "voz") = a.falta(catalogo.modelo(modelo).celular!!)
    /** Os números que o CPU-Z mostra num POCO X7 Pro de 12 GB, o celular de referência. */
    private val poco = Aparelho("Mediatek MT6899Z_A/ZA", List(4) { 2100 } + List(3) { 3000 } + 3250, setOf("fp", "asimd", "asimddp", "i8mm"), 11_312, 5_128, "Mali-G720 MC7", true)

    @Test fun oCelularDeReferenciaRodaAsDuasQualidades() {
        assertEquals(emptyList<Falta>(), falta(poco))
        assertEquals(emptyList<Falta>(), falta(poco, "rapida"))
    }

    @Test fun poucaMemoriaOuProcessadorFracoBloqueiam() {
        assertEquals(listOf(Falta.MEMORIA), falta(poco.copy(memoriaMb = 5_600)))
        assertEquals(emptyList<Falta>(), falta(poco.copy(memoriaMb = 5_600), "rapida"))
        assertEquals(listOf(Falta.MEMORIA), falta(poco.copy(memoriaMb = 3_700), "rapida"))
        assertEquals(listOf(Falta.PROCESSADOR), falta(poco.copy(frequencias = List(6) { 2000 } + List(2) { 2800 })))
        assertEquals(listOf(Falta.PROCESSADOR), falta(poco.copy(instrucoes = setOf("fp", "asimd"))))
        assertEquals(listOf(Falta.MOTOR), falta(poco.copy(motor = false)))
    }

    @Test fun oQueOSistemaNaoInformaNaoBloqueia() =
        assertEquals(emptyList<Falta>(), falta(poco.copy(frequencias = List(8) { 0 }, instrucoes = null, placa = "")))

    @Test fun todaQualidadeDoCelularDizOQueExige() =
        catalogo.doAparelho.forEach { check(it.celular != null) { it.id } }
}
