package br.com.smellsliketech.converter.figurinhas

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SomDaFigurinhaTest {
    private val som = SomDaFigurinha(SomDaFigurinha.Origem.GRAVACAO, "som-original.m4a", inicio = 1.0, duracao = 4.0)

    @Test
    fun trechoCabeNoLimiteDoWhatsApp() {
        val animada = som.copy(duracao = 9.0).normalizado(animada = true, duracaoDaFonte = 30.0)
        assertEquals(5.0, animada.duracao, 1e-9)
        val estatica = som.copy(duracao = 12.0).normalizado(animada = false, duracaoDaFonte = 30.0)
        assertEquals(10.0, estatica.duracao, 1e-9)
        val curta = som.copy(inicio = 2.5, duracao = 9.0).normalizado(animada = false, duracaoDaFonte = 3.0)
        assertEquals(0.5, curta.duracao, 1e-9)
    }

    @Test
    fun tomNaoMudaADuracaoEVelocidadeMuda() {
        val filtros = EdicaoDoSom.filtros(EfeitosDoSom(tom = 12.0))
        assertTrue(filtros.contains("asetrate=96000"))
        assertTrue(filtros.contains("atempo=0.5"))
        assertEquals(4.0, EdicaoDoSom.duracaoFinal(som.copy(efeitos = EfeitosDoSom(tom = 12.0))), 1e-9)
        assertEquals(2.0, EdicaoDoSom.duracaoFinal(som.copy(efeitos = EfeitosDoSom(velocidade = 2.0))), 1e-9)
    }

    @Test
    fun atempoEncadeiaForaDaFaixa() {
        assertEquals("atempo=2,atempo=1.5", EdicaoDoSom.atempo(3.0))
        assertEquals("atempo=0.5,atempo=0.8", EdicaoDoSom.atempo(0.4))
    }

    @Test
    fun cadaEfeitoEntraNaCadeia() {
        val todos = EdicaoDoSom.filtros(EfeitosDoSom(reduzirRuido = true, robotico = true, tremolo = 1.0, eco = 1.0, reverb = 1.0, timbre = Timbre.RADIO, volume = 1.5))
        listOf("afftdn", "afftfilt", "tremolo", "aecho", "highpass=f=300", "volume=1.5", "alimiter").forEach { assertTrue(it, todos.contains(it)) }
        assertFalse(EdicaoDoSom.filtros(EfeitosDoSom()).contains("aecho"))
        assertTrue(EfeitosDoSom().semEfeito)
    }

    @Test
    fun valoresForaDaFaixaSaoContidos() {
        val e = EfeitosDoSom(tom = 40.0, velocidade = 9.0, reverb = -1.0, volume = 5.0).normalizado()
        assertEquals(12.0, e.tom, 0.0); assertEquals(2.0, e.velocidade, 0.0); assertEquals(0.0, e.reverb, 0.0); assertEquals(2.0, e.volume, 0.0)
    }

    @Test
    fun comandoGravaOpusMonoSemVideo() {
        val cmd = EdicaoDoSom.comando("entrada.m4a", "saida.ogg", som, animada = true)
        assertTrue(cmd.containsAll(listOf("-vn", "libopus", "ogg", "saida.ogg")))
        assertEquals("1", cmd[cmd.indexOf("-ac") + 1])
        assertEquals("4", cmd[cmd.lastIndexOf("-t") + 1])
    }

    @Test
    fun presetsSaoEditaveis() {
        assertEquals(8.0, PresetDoSom.ESQUILO.efeitos.tom, 0.0)
        assertTrue(PresetDoSom.ROBO.efeitos.robotico)
        assertTrue(PresetDoSom.ORIGINAL.efeitos.semEfeito)
    }
}