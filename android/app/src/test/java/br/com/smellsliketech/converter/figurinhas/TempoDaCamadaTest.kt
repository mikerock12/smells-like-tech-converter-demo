package br.com.smellsliketech.converter.figurinhas

import br.com.smellsliketech.converter.conversao.TempoDoCorte
import org.junit.Assert.*
import org.junit.Test

class TempoDaCamadaTest {
    /** Todo quadro da animação tem imagem, com qualquer corte e com o áudio passando do vídeo. */
    @Test fun oUltimoQuadroSempreTemImagem() {
        for (fps in listOf(8, 10, 12, 15)) for (centesimos in 20..1000) {
            val duracao = centesimos / 100.0
            // O FFmpeg arredonda para o quadro mais próximo; o vídeo pode acabar até 0,15 s antes do áudio.
            for (imagem in listOf(duracao, duracao - .05, duracao - .15)) {
                val entregues = Math.round(imagem * fps).toInt().coerceAtLeast(1)
                val total = TempoDaCamada.quadrosDaAnimacao(duracao, fps, listOf(duracao to entregues))
                assertTrue(total in 1..entregues)
                for (n in 0 until total) assertEquals("$fps q/s, $duracao s", n, TempoDaCamada.indice(n.toDouble() / fps, duracao, fps, entregues))
            }
        }
    }

    @Test fun aAnimacaoSoEncurtaQuandoOVideoADefine() {
        assertEquals(40, TempoDaCamada.quadrosDaAnimacao(4.04, 10, listOf(4.04 to 40)))
        // Um vídeo curto sobre um GIF ou uma composição mais longa não corta a animação.
        assertEquals(50, TempoDaCamada.quadrosDaAnimacao(5.0, 10, listOf(2.0 to 20)))
        // Dois vídeos: vale o que tem mais imagem.
        assertEquals(40, TempoDaCamada.quadrosDaAnimacao(5.0, 10, listOf(5.0 to 20, 4.0 to 40)))
        assertEquals(30, TempoDaCamada.quadrosDaAnimacao(3.0, 10, emptyList()))
    }

    /** A camada que dura a composição inteira segura o último quadro enquanto falta pouco. */
    @Test fun faltaPequenaNoFimNaoApagaACamada() {
        assertEquals(39, TempoDaCamada.indice(4.0, 4.04, 10, 40))
        assertNull(TempoDaCamada.indice(4.04, 4.04, 10, 40))
        assertNull(TempoDaCamada.indice(3.0, 4.04, 10, 20))
    }

    @Test fun inspecaoDoFimEntreQuadrosMostraOUltimoSemAlterarAComposicao() {
        // 1,025 s de corte, mas a versão leve só tem quadros até 1,0 s.
        for (fps in listOf(8, 10, 12, 15)) {
            assertNull(TempoDaCamada.indice(1.025, 1.025, fps, fps))
            // A prévia parada bem no fim mostra o último quadro, não uma figurinha vazia.
            assertEquals(fps - 1, TempoDaCamada.indice(1.025, 1.025, fps, fps, ultimoNaBorda = true))
            assertEquals(fps - 1, TempoDaCamada.indice(1.025, 1.025, fps, fps, inspecionar = true))
            assertEquals(fps - 1, TempoDaCamada.indice(4.0, 1.025, fps, fps, inspecionar = true))
            assertNull(TempoDaCamada.indice(4.0, 1.025, fps, fps))
        }
    }
    @Test fun inspecaoNaoInventaQuadrosDeUmTrechoVazio() {
        assertNull(TempoDaCamada.indice(0.0, 1.0, 8, 0, inspecionar = true))
        assertNull(TempoDaCamada.indice(0.0, Double.NaN, 8, 8, inspecionar = true))
        assertNull(TempoDaCamada.indice(0.0, 0.0, 8, 8, inspecionar = true))
    }
    @Test fun videosSomemNoFimDoTrechoSemVoltarAoInicio() {
        assertEquals(4, TempoDaCamada.indice(.5, 1.0, 8, 8))
        assertNull(TempoDaCamada.indice(1.0, 1.0, 8, 8))
        assertNull(TempoDaCamada.indice(3.5, 1.0, 8, 8))
        assertEquals(7, TempoDaCamada.indice(1.0, 1.0, 8, 8, ultimoNaBorda = true))
    }
    @Test fun arquivoCurtoNaoCongelaNemRepeteAteOFimMarcado() {
        assertNull(TempoDaCamada.indice(2.0, 5.0, 10, 20))
        assertEquals(19, TempoDaCamada.indice(1.99, 5.0, 10, 20, arredondar = true))
    }
    @Test fun cortesFracionariosRespeitamOTempoEAcabamNoFimExato() {
        assertEquals(8, TempoDaCamada.indice(1.04, 1.05, 8, 9))
        assertNull(TempoDaCamada.indice(1.05, 1.05, 8, 9))
        assertEquals(12, TempoDaCamada.indice(.99996, 2.0, 12, 24, arredondar = true))
        assertNull(TempoDaCamada.indice(Double.NaN, 1.0, 8, 8))
    }
    @Test fun gifContinuaRepetindo() {
        assertEquals(4, TempoDaCamada.indice(1.5, 1.0, 8, 8, repetir = true))
    }
    @Test fun digitacaoAceitaPrecisaoDeMilissegundos() {
        assertEquals(10.125, TempoDoCorte.ler("10.125")!!, .000001)
        assertEquals(10.125, TempoDoCorte.ler("10,125")!!, .000001)
        assertEquals(65.125, TempoDoCorte.ler("1:05,125")!!, .000001)
        assertEquals(3723.125, TempoDoCorte.ler("01:02:03.125")!!, .000001)
        assertEquals(65.0, TempoDoCorte.ler("1-05")!!, .000001)
    }
    @Test fun digitacaoRecusaValoresInvalidos() {
        for (s in listOf("", "NaN", "Infinity", "-1", "0:60", "1:2:3:4", "abc")) assertNull(s, TempoDoCorte.ler(s))
    }
}
