package br.com.smellsliketech.converter.figurinhas

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LegendaDaFigurinhaTest {
    private fun fala(de: Double, ate: Double, texto: String) = FalaDaFigurinha(de, ate, texto)

    @Test fun fraseLongaViraPedacosQueCabemECobremOMesmoTempo() {
        val frase = "Eu avisei que não era para mexer nesse computador antes de fazer o backup de tudo"
        val falas = LegendaDaFigurinha.preparar(listOf(fala(1.0, 7.0, "  $frase ")), 10.0)
        assertTrue(falas.size >= 3)
        assertTrue(falas.all { LegendaDaFigurinha.largura(it.texto) <= LegendaDaFigurinha.LARGURA })
        assertEquals(frase, falas.joinToString(" ") { it.texto })
        assertEquals(1.0, falas.first().inicio, 1e-9)
        assertEquals(7.0, falas.last().fim, 1e-9)
        falas.zipWithNext().forEach { (a, b) -> assertEquals(a.fim, b.inicio, 1e-9) }
    }

    @Test fun chinesSemEspacosTambemEDividido() {
        val frase = "我早就告诉过你在备份所有文件之前不要动这台电脑因为它随时可能会坏掉"
        val falas = LegendaDaFigurinha.preparar(listOf(fala(0.0, 6.0, frase)), 10.0)
        assertTrue(falas.size >= 2)
        assertTrue(falas.all { LegendaDaFigurinha.largura(it.texto) <= LegendaDaFigurinha.LARGURA })
        assertEquals(frase, falas.joinToString("") { it.texto })
    }

    @Test fun falaRapidaNaoViraPiscaPisca() {
        val falas = LegendaDaFigurinha.preparar(listOf(fala(0.0, 0.8, "uma frase bem comprida dita correndo demais para dividir em muitos pedaços pequenos")), 10.0)
        assertTrue(falas.size <= 2)
        assertTrue(falas.all { it.fim - it.inicio > 0.2 })
    }

    @Test fun nadaPassaDaFigurinhaNemSeSobrepoe() {
        val falas = LegendaDaFigurinha.preparar(listOf(fala(4.0, 12.0, "fim"), fala(-1.0, 2.0, "começo"), fala(1.5, 3.0, "meio"), fala(6.0, 7.0, "fora"), fala(1.0, 1.0, "vazia"), fala(2.0, 3.0, " ")), 5.0)
        assertEquals(listOf("começo", "meio", "fim"), falas.map { it.texto })
        assertEquals(0.0, falas[0].inicio, 0.0)
        assertTrue(falas.zipWithNext().all { (a, b) -> a.fim <= b.inicio })
        assertEquals(5.0, falas.last().fim, 0.0)
    }

    @Test fun mostraAFalaDoMomentoEAcompanhaCorteEVelocidade() {
        val falas = listOf(fala(1.0, 2.0, "um"), fala(3.0, 4.0, "dois"))
        assertNull(LegendaDaFigurinha.em(falas, 0.5))
        assertEquals("um", LegendaDaFigurinha.em(falas, 1.0)?.texto)
        assertNull(LegendaDaFigurinha.em(falas, 2.0))
        // O corte passou a começar meio segundo depois: a fala chega meio segundo antes.
        assertEquals("um", LegendaDaFigurinha.em(LegendaDaFigurinha.deslocar(falas, 0.5), 0.5)?.texto)
        assertEquals("dois", LegendaDaFigurinha.em(LegendaDaFigurinha.acelerar(falas, 2.0), 1.6)?.texto)
        assertEquals("dois", LegendaDaFigurinha.maisLarga(falas))
    }

    @Test fun projetoGuardaLegendaEDublagem() {
        val pasta = File.createTempFile("figurinha-", "").apply { delete(); mkdirs() }
        try {
            File(pasta, "principal.mp4").writeText("v"); File(pasta, "som-original.m4a").writeText("a")
            val falas = listOf(fala(0.2, 1.4, "Olá, mundo!"), fala(1.4, 2.0, "Tudo bem?"))
            val projeto = ProjetoSalvo(true, 10, 0.0, 3.0, 0, null, listOf("😀"),
                CamadaSalva("principal", "v.mp4", TipoDaOrigem.VIDEO, "principal.mp4", null, Edicao()),
                listOf(CamadaSalva("l", "Legendas", null, null, null, Edicao(texto = "Olá, mundo!"), texto = true, falas = falas, fonteDasFalas = "principal")),
                som = SomDaFigurinha(SomDaFigurinha.Origem.DUBLAGEM, "som-original.m4a", camada = "principal", desde = 1.5))
            Projetos.gravar(pasta, projeto)
            val lido = Projetos.ler(pasta)!!
            assertEquals(falas, lido.camadas.single().falas)
            assertEquals("principal", lido.camadas.single().fonteDasFalas)
            assertEquals(1.5, lido.som!!.desde, 0.0)
            assertTrue(lido.som!!.dublado && lido.som!!.doVideo)
            // Projetos de antes (versão 6) não têm esses campos.
            val antigo = File(pasta, Projetos.ARQUIVO).readText().replace(Regex("\"falas\":\\[[^]]*],?"), "").replace("\"versao\":7", "\"versao\":6").replace("\"desde\":1.5,", "")
            File(pasta, Projetos.ARQUIVO).writeText(antigo)
            assertTrue(Projetos.ler(pasta)!!.camadas.single().falas.isEmpty())
        } finally { pasta.deleteRecursively() }
    }

    @Test fun dublagemDeUmSomQualquerNaoSegueOVideo() {
        assertFalse(SomDaFigurinha(SomDaFigurinha.Origem.DUBLAGEM, "som-dublado.m4a").doVideo)
    }
}
