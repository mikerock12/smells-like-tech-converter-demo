package br.com.smellsliketech.converter.figurinhas

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SomDaFigurinhaTest {
    private val som = SomDaFigurinha(SomDaFigurinha.Origem.GRAVACAO, "som-original.m4a", inicio = 1.0, duracao = 4.0)

    @Test
    fun trechoCabeNoLimiteDoWhatsApp() {
        val animada = som.copy(duracao = 9.0).normalizado(duracaoDaFonte = 30.0)
        assertEquals(9.0, animada.duracao, 1e-9)
        val estatica = som.copy(duracao = 12.0).normalizado(duracaoDaFonte = 30.0)
        assertEquals(10.0, estatica.duracao, 1e-9)
        val curta = som.copy(inicio = 2.5, duracao = 9.0).normalizado(duracaoDaFonte = 3.0)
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
        val cmd = EdicaoDoSom.comando("entrada.m4a", "saida.opus", som)
        assertTrue(cmd.containsAll(listOf("-vn", "-map_metadata", "-1", "libopus", "ogg", "saida.opus")))
        assertEquals("1", cmd[cmd.indexOf("-ac") + 1])
        assertEquals("4", cmd[cmd.lastIndexOf("-t") + 1])
    }

    @Test
    fun velocidadeLentaNaoUltrapassaDezSegundos() {
        val longo = som.copy(duracao = 10.0, efeitos = EfeitosDoSom(velocidade = 0.5))
        val cmd = EdicaoDoSom.comando("voz.wav", "01.opus", longo)
        assertEquals("10", cmd[cmd.lastIndexOf("-t") + 1])
        assertEquals("48000", cmd[cmd.indexOf("-ar") + 1])
        assertEquals("32k", cmd[cmd.indexOf("-b:a") + 1])
    }

    @Test
    fun naoAceitaArquivoVazioTruncadoOuGrandeDemais() {
        for (dados in listOf(byteArrayOf(), "OggS".toByteArray(), ByteArray(SomDaFigurinha.MAX_BYTES + 1))) {
            assertTrue(runCatching { OpusDaFigurinha.validar(dados) }.exceptionOrNull() is IllegalArgumentException)
        }
    }

    @Test
    fun presetsSaoEditaveis() {
        assertEquals(8.0, PresetDoSom.ESQUILO.efeitos.tom, 0.0)
        assertTrue(PresetDoSom.ROBO.efeitos.robotico)
        assertTrue(PresetDoSom.ORIGINAL.efeitos.semEfeito)
    }

    @Test
    fun audioDoVideoSegueOCorteDaCamadaEFechaOLaco() {
        val doVideo = SomDaFigurinha(SomDaFigurinha.Origem.VIDEO, "", camada = "principal")
        assertTrue(doVideo.doVideo)
        // Corte de 2,5 s a 5,5 s numa animação de 3 s: o som é exatamente a cena, em um ciclo.
        val igual = EdicaoDoSom.trechoDoVideo(doVideo, 2.5, 5.5, 3.0)
        assertEquals(2.5, igual.inicio, 1e-9)
        assertEquals(3.0, igual.duracao, 1e-9)
        // A animação dura mais que a cena (outra camada é maior): o resto do ciclo fica em silêncio.
        val curta = EdicaoDoSom.trechoDoVideo(doVideo, 1.0, 2.0, 4.0)
        assertEquals(1.0, curta.duracao, 1e-9)
        val comando = EdicaoDoSom.comando("v.mp4", "s.ogg", curta, laco = 4.0)
        assertEquals("1", comando[comando.indexOf("-ss") + 1])
        assertTrue(comando[comando.indexOf("-af") + 1].endsWith(",apad"))
        // O resultado tem sempre um ciclo inteiro, para recomeçar junto com o primeiro quadro.
        assertEquals("4", comando[comando.lastIndexOf("-t") + 1])
        // Mudar a velocidade não tira o som do laço.
        val rapido = EdicaoDoSom.comando("v.mp4", "s.ogg", curta.copy(efeitos = EfeitosDoSom(velocidade = 2.0)), laco = 4.0)
        assertEquals("4", rapido[rapido.lastIndexOf("-t") + 1])
        // A cena é cortada no fim do ciclo quando é maior.
        assertEquals(3.0, EdicaoDoSom.trechoDoVideo(doVideo, 0.0, 9.0, 3.0).duracao, 1e-9)
    }

    @Test
    fun semLacoOComandoContinuaComoAntes() {
        val comando = EdicaoDoSom.comando("a.m4a", "s.ogg", som)
        assertFalse(comando[comando.indexOf("-af") + 1].contains("apad"))
        assertEquals("4", comando[comando.lastIndexOf("-t") + 1])
    }

    @Test
    fun audioDoTrechoGuardaSoOSomDoCorte() {
        val comando = EdicaoDoSom.comandoDoAudioDoTrecho("v.mp4", "som-original.m4a", 2.5, 3.0)
        assertEquals("2.5", comando[comando.indexOf("-ss") + 1])
        assertEquals("3", comando[comando.indexOf("-t") + 1])
        assertTrue(comando.contains("-vn"))
        assertTrue(Projetos.nomeDoSomValido("som-original.m4a"))
    }
}