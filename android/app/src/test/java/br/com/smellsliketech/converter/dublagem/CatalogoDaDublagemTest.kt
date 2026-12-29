package br.com.smellsliketech.converter.dublagem

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogoDaDublagemTest {
    private val catalogo = CatalogoDaDublagem(generateSequence(File("").absoluteFile) { it.parentFile }
        .map { File(it, "packages/converter-core/dublagem/dublagem-modelos.json") }.first { it.isFile }.readText())

    @Test fun seisIdiomasEDuasQualidadesNoCelular() {
        assertEquals(listOf("pt", "en", "zh", "hi", "es", "ar").sorted(), catalogo.idiomas.map { it.first }.sorted())
        assertEquals(listOf("rapida", "voz"), catalogo.doAparelho.map { it.id })
        for ((idioma, _) in catalogo.idiomas) {
            assertTrue(idioma, catalogo.modelo("rapida").fala(idioma))
            for (modelo in catalogo.doAparelho) for (chave in catalogo.chavesDe(modelo, idioma)) catalogo.arquivos.getValue(chave).let {
                assertTrue(it.nome, it.bytes > 0 && Regex("[0-9a-f]{64}").matches(it.sha256) && it.url.startsWith("https://"))
            }
        }
    }

    @Test fun imitarAVozSoNosIdiomasAprovados() {
        val voz = catalogo.modelo("voz")
        assertTrue(voz.clona && listOf("pt", "en", "es").all(voz::fala))
        assertFalse(listOf("zh", "hi", "ar").any(voz::fala))
        assertEquals("rapida", OpcoesDaDublagem.ler("""{"idioma":"ar","modelo":"voz"}""", catalogo).modelo)
    }

    @Test fun prefereImitarAVozSemTrocarUmaEscolhaExplicita() {
        assertEquals("voz", OpcoesDaDublagem().modelo)
        assertEquals("voz", OpcoesDaDublagem.ler("""{"idioma":"en"}""", catalogo).modelo)
        assertEquals("rapida", OpcoesDaDublagem.ler("""{"idioma":"en","modelo":"rapida"}""", catalogo).modelo)
        assertEquals("rapida", OpcoesDaDublagem.ler("""{"idioma":"zh"}""", catalogo).modelo)
    }

    @Test fun opcoesVoltamIguaisERecusamValoresEstranhos() {
        val o = OpcoesDaDublagem("es", "voz", "en", 3, 40, manterOriginal = false, legenda = true)
        assertEquals(o, OpcoesDaDublagem.ler(o.paraJson().toString(), catalogo))
        assertEquals(OpcoesDaDublagem(), OpcoesDaDublagem.ler("", catalogo))
        val estranho = OpcoesDaDublagem.ler("""{"idioma":"xx","modelo":"maxima","origem":"??","pessoas":99,"fundo":-5}""", catalogo)
        assertEquals(OpcoesDaDublagem(pessoas = 20, fundo = 0), estranho)
    }
}
