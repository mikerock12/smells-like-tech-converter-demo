package br.com.smellsliketech.converter.player

import java.io.File
import java.net.InetAddress
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtocoloDoPlayerTest {
    @Test fun contratoCompartilhadoCobreEnvelopeRedeCapabilitiesEMetricas() {
        val fixture = sequenceOf("..", "../..", "../../..", "../../../..")
            .map { File(it, "packages/player-contracts/fixtures/slt-player-v1.json") }.first { it.isFile }.readText()
        val steps = JSONObject(fixture).getJSONArray("steps")
        assertTrue(steps.length() >= 12)
        val commands = (0 until steps.length()).map { steps.getJSONObject(it).getJSONObject("request").getString("command") }.toSet()
        assertTrue(commands.containsAll(setOf("Open", "MediaProbed", "GetCapabilities", "ValidateRemote", "ResourceStats", "GetMetrics")))
        assertEquals("abrir", steps.getJSONObject(0).getJSONObject("request").getString("request_id"))
        assertEquals(steps.getJSONObject(0).getJSONObject("expect").toString(), steps.getJSONObject(1).getJSONObject("expect").toString())
    }

    @Test fun politicaRemotaRecusaRedesPrivadasEArquivos() {
        for (url in listOf("https://example.com/a", "http://8.8.8.8/a", "https://[2606:4700:4700::1111]/a")) {
            assertEquals(url, PoliticaRemota.validar(url).toString())
        }
        for (url in listOf("file:///tmp/a", "http://localhost/a", "http://127.0.0.1/a", "http://10.0.0.1/a",
            "http://172.16.0.1/a", "http://192.168.0.1/a", "http://169.254.169.254/a", "http://[::1]/a",
            "http://[::ffff:192.168.0.1]/a", "https://user:pass@example.com/a")) {
            var recusado = false
            try { PoliticaRemota.validar(url) } catch (_: ErroRemoto) { recusado = true }
            assertTrue(url, recusado)
        }
        assertTrue(PoliticaRemota.ipPublico(InetAddress.getByName("1.1.1.1")))
        assertFalse(PoliticaRemota.ipPublico(InetAddress.getByName("100.64.0.1")))
        assertFalse(PoliticaRemota.ipPublico(InetAddress.getByName("fc00::1")))
    }

    @Test fun diagnosticoUsaRelogioMonotonicoENaoContemIdentificadores() {
        var agora = 1_000L
        val metricas = MetricasDoPlayer { agora }
        metricas.iniciarAbertura()
        agora += 250
        metricas.concluirAbertura()
        metricas.iniciarBusca()
        agora += 75
        metricas.concluirBusca()
        metricas.atualizar(3, 4096, 8192)
        val json = JSONObject(metricas.diagnostico())
        assertEquals(250L, json.getJSONObject("metrics").getLong("open_us"))
        assertEquals(75L, json.getJSONObject("metrics").getLong("last_seek_us"))
        assertFalse(json.toString().contains("http"))
        assertFalse(json.toString().contains(":\\"))
    }
}
