package br.com.smellsliketech.converter.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlataformaDoPlayerTest {
    @Test fun todosOsPresetsCumpremContrasteWcagAa() {
        for (preset in PresetDeTemaDoPlayer.entries) {
            val config = TemasDoPlayer.doPreset(preset)
            val paleta = TemasDoPlayer.derivarPaleta(config)
            val contrasteFundo = TemasDoPlayer.razaoDeContraste(paleta.texto, paleta.fundo)
            val contrasteSuperficie = TemasDoPlayer.razaoDeContraste(paleta.texto, paleta.superficie)
            val contrasteAcento = TemasDoPlayer.razaoDeContraste(paleta.textoSobreAcento, paleta.acento)

            assertTrue("${preset.id}: texto/fundo $contrasteFundo < 4.5", contrasteFundo >= 4.5)
            assertTrue("${preset.id}: texto/superficie $contrasteSuperficie < 4.5", contrasteSuperficie >= 4.5)
            assertTrue("${preset.id}: texto/acento $contrasteAcento < 4.5", contrasteAcento >= 4.5)
            assertTrue("${preset.id}: alvo de toque < 48 dp", paleta.alturaMinimaControleDp >= 48)
        }
    }

    @Test fun temaSanitizaCoresESerializaComIdaEVolta() {
        val hostil = ConfigTemaDoPlayer(
            preset = PresetDeTemaDoPlayer.CUSTOM,
            acento = "javascript:alert(1)",
            fundo = "invalido",
            estiloDeBorda = "qualquer",
            raio = 999,
            densidade = "gigante",
            opacidade = 0.1f,
            tamanhoDosControles = "enorme",
        )
        val seguro = TemasDoPlayer.normalizar(hostil)
        assertEquals("#ffad56", seguro.acento)
        assertEquals("#18181f", seguro.fundo)
        assertEquals(24, seguro.raio)
        assertEquals(0.5f, seguro.opacidade, 0.001f)

        val personalizado = ConfigTemaDoPlayer(
            preset = PresetDeTemaDoPlayer.CUSTOM,
            acento = "#00cc88",
            fundo = "#101418",
            estiloDeBorda = "soft",
            raio = 18,
            densidade = "comfortable",
            opacidade = 0.85f,
            tamanhoDosControles = "large",
        )
        val json = TemasDoPlayer.serializar(personalizado)
        val restaurado = TemasDoPlayer.desserializar(json)
        assertEquals(personalizado, restaurado)
    }

    @Test fun atalhosDeTecladoNaoInterceptamDigitacao() {
        assertEquals(AcaoAtalhoAndroid.REPRODUZIR_PAUSAR, AtalhosDoPlayerAndroid.resolver("Space", digitando = false))
        assertNull(AtalhosDoPlayerAndroid.resolver("Space", digitando = true))
        assertNull(AtalhosDoPlayerAndroid.resolver("F", digitando = true))
        assertNull(AtalhosDoPlayerAndroid.resolver("M", digitando = true))
        assertNull(AtalhosDoPlayerAndroid.resolver("J", digitando = true))
        assertEquals(AcaoAtalhoAndroid.FECHAR, AtalhosDoPlayerAndroid.resolver("Escape", digitando = true))
    }

    @Test fun gestosDoVideoCalculamSeekBrilhoVolumeZoomERespeitamTalkBack() {
        assertEquals(30_000L, GestosDoPlayerRegras.calcularSeekMs(15_000L, 120_000L, 250f, 1000f))
        assertEquals(0L, GestosDoPlayerRegras.calcularSeekMs(5_000L, 120_000L, -500f, 1000f))
        assertEquals(120_000L, GestosDoPlayerRegras.calcularSeekMs(115_000L, 120_000L, 500f, 1000f))

        assertEquals(0.75f, GestosDoPlayerRegras.calcularBrilho(0.5f, -250f, 1000f), 0.01f)
        assertEquals(0.05f, GestosDoPlayerRegras.calcularBrilho(0.1f, 500f, 1000f), 0.01f)
        assertEquals(1.0f, GestosDoPlayerRegras.calcularBrilho(0.9f, -500f, 1000f), 0.01f)

        assertEquals(10, GestosDoPlayerRegras.calcularVolume(5, 15, -333f, 1000f))
        assertEquals(0, GestosDoPlayerRegras.calcularVolume(2, 15, 500f, 1000f))
        assertEquals(15, GestosDoPlayerRegras.calcularVolume(13, 15, -500f, 1000f))

        assertEquals(2.0f, GestosDoPlayerRegras.calcularZoom(1.0f, 2.0f), 0.01f)
        assertEquals(3.0f, GestosDoPlayerRegras.calcularZoom(2.0f, 2.0f), 0.01f)
        assertEquals(1.0f, GestosDoPlayerRegras.calcularZoom(1.2f, 0.5f), 0.01f)

        assertEquals(AcaoToqueDuplo.VOLTAR_10S, GestosDoPlayerRegras.classificarToqueDuplo(100f, 900f))
        assertEquals(AcaoToqueDuplo.ALTERNAR_REPRODUCAO, GestosDoPlayerRegras.classificarToqueDuplo(450f, 900f))
        assertEquals(AcaoToqueDuplo.AVANCAR_10S, GestosDoPlayerRegras.classificarToqueDuplo(800f, 900f))

        assertTrue(GestosDoPlayerRegras.gestosPermitidos(usuarioHabilitou = true, talkBackAtivo = false, emPip = false))
        assertFalse(GestosDoPlayerRegras.gestosPermitidos(usuarioHabilitou = true, talkBackAtivo = true, emPip = false))
        assertFalse(GestosDoPlayerRegras.gestosPermitidos(usuarioHabilitou = true, talkBackAtivo = false, emPip = true))
        assertFalse(GestosDoPlayerRegras.gestosPermitidos(usuarioHabilitou = false, talkBackAtivo = false, emPip = false))
    }

    @Test fun politicaDeEnergiaReduzVisualizacaoEAsrSobEconomiaOuCalor() {
        val normal = PoliticaDeEnergiaDoPlayer.avaliar(economiaDeBateria = false, statusTermico = 0)
        assertFalse(normal.reduzirVisualizacao)
        assertFalse(normal.restringirAsrConcorrente)
        assertNull(normal.aviso)

        val economia = PoliticaDeEnergiaDoPlayer.avaliar(economiaDeBateria = true, statusTermico = 0)
        assertTrue(economia.reduzirVisualizacao)
        assertTrue(economia.restringirAsrConcorrente)
        assertNotNull(economia.aviso)

        val moderado = PoliticaDeEnergiaDoPlayer.avaliar(economiaDeBateria = false, statusTermico = PoliticaDeEnergiaDoPlayer.TERMICO_MODERADO)
        assertTrue(moderado.reduzirVisualizacao)
        assertTrue(moderado.restringirAsrConcorrente)
        assertNotNull(moderado.aviso)

        val severo = PoliticaDeEnergiaDoPlayer.avaliar(economiaDeBateria = false, statusTermico = PoliticaDeEnergiaDoPlayer.TERMICO_SEVERO)
        assertTrue(severo.reduzirVisualizacao)
        assertTrue(severo.restringirAsrConcorrente)
        assertTrue(severo.aviso!!.contains("aquecido"))
    }
}
