package br.com.smellsliketech.converter.licenca

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Documentos assinados pelo packages/licenca do site, com um par de teste (PAY-01, LIC-01). */
class DocumentosAssinadosTest {
    private val publica = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEt3_97BZ-sXH0PErP2o5E2mnZCQuanGJ8nRM1nXFcgBlZ7_AnfgYjoif8To73LJxwmmP9qzGvN9-7AHlnC5l_Lg"
    private val lista = "SLR1.eyJ2IjoxLCJnZXJhZGFFbSI6IjIwMjYtMTEtMjhUMDA6MDA6MDAuMDAwWiIsImlkcyI6WyJTTFQtQUFBQS1CQkJCIl19.qSFs6zcsOOe6CVnDXTZeLWgwN_9IMVU6P3TcwYfQF-FzWF36WJbGteGUFHyS7fXoRDFcTC4q_iZd5_DErGbffw"
    private val ativacao = "SLA1.eyJ2IjoxLCJpZCI6IlNMVC1DQ0NDLUREREQiLCJkaXNwb3NpdGl2byI6IjAxMjM0NTY3ODlhYmNkZWYwMTIzNDU2Nzg5YWJjZGVmIiwiZW1pdGlkYSI6IjIwMjYtMTEtMjhUMDA6MDA6MDAuMDAwWiJ9.fEenthglww4RNg11vT_5CpgSEZ_ODTFKKwlu-Drr_zQ8qUPDbQaxTPRTVY1PW6T7BD9YRXzJ30-KWcBLZuYXfw"

    @Test
    fun leAListaDeRevogadasDoSite() {
        assertEquals(setOf("SLT-AAAA-BBBB"), DocumentosAssinados.idsRevogados(lista, publica))
    }

    @Test
    fun recusaDocumentoTrocadoOuDeOutroPar() {
        assertNull(DocumentosAssinados.idsRevogados("SLR1" + ativacao.substring(4), publica))
        assertNull(DocumentosAssinados.idsRevogados(lista))
        val partes = lista.split(".")
        assertNull(DocumentosAssinados.idsRevogados("${partes[0]}.${partes[1]}A.${partes[2]}", publica))
    }

    @Test
    fun ativacaoValeSoParaALicencaEOCelularDela() {
        assertTrue(DocumentosAssinados.ativacaoConfere(ativacao, "SLT-CCCC-DDDD", "0123456789abcdef0123456789abcdef", publica))
        assertFalse(DocumentosAssinados.ativacaoConfere(ativacao, "SLT-CCCC-DDDD", "outro", publica))
        assertFalse(DocumentosAssinados.ativacaoConfere(ativacao, "SLT-XXXX-YYYY", "0123456789abcdef0123456789abcdef", publica))
    }
}
/** AND-01: voltar o relógio não estende nem reinicia o teste. */
class TesteDoAndroidTest {
    @Test
    fun relogioVoltadoNaoSobeOContador() {
        val inicio = java.time.Instant.parse("2026-11-01T00:00:00Z")
        val visto = inicio.plus(java.time.Duration.ofDays(6))
        val voltado = inicio.minus(java.time.Duration.ofDays(30))
        val agora = Acesso.instanteQueVale(voltado, visto)
        assertEquals(1, Acesso.diasDeTeste(inicio, agora))
        assertTrue(Acesso.diasDeTeste(inicio, voltado) <= Acesso.DIAS_DE_TESTE)
        assertEquals(Acesso.DIAS_DE_TESTE, Acesso.diasDeTeste(inicio, inicio))
    }
}
