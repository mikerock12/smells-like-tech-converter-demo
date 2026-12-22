package br.com.smellsliketech.converter.player

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class HandoffDoPlayerTest {
    @Test fun fixtureCompartilhadaValidaEControlaLeases() {
        val fixture = sequenceOf("..", "../..", "../../..", "../../../..")
            .map { File(it, "packages/player-contracts/fixtures/slt-player-handoff-v1.json") }.first { it.isFile }.readText().let(::JSONObject)
        val valid = fixture.getJSONObject("valid")
        assertEquals("slt.player.handoff.v1", ContratoDeHandoff.validar(valid, 1000).getString("schema"))
        assertEquals(20000000, ContratoDeHandoff.ler(valid.toString().toByteArray(), 1000).getJSONObject("selection").getLong("end_us"))
        val semSelecao = JSONObject(valid.toString()).apply { remove("selection") }
        assertEquals("slt.player.handoff.v1", ContratoDeHandoff.validar(semSelecao, 1000).getString("schema"))
        val selecaoNula = JSONObject(valid.toString()).put("selection", JSONObject.NULL)
        assertEquals("slt.player.handoff.v1", ContratoDeHandoff.validar(selecaoNula, 1000).getString("schema"))
        try {
            ContratoDeHandoff.ler(ByteArray(0), 1000)
            throw AssertionError("Aceitou vazio")
        } catch (erro: ErroDeHandoff) { assertEquals("ResourceLimit", erro.codigo) }
        val invalidos = fixture.getJSONArray("invalid")
        for (indice in 0 until invalidos.length()) {
            val caso = invalidos.getJSONObject(indice)
            val alterado = JSONObject(valid.toString()).put(caso.getString("field"), caso.get("value"))
            try {
                ContratoDeHandoff.validar(alterado, 1000)
                throw AssertionError("Aceitou ${caso.getString("field")}")
            } catch (erro: ErroDeHandoff) { assertEquals(caso.getString("error"), erro.codigo) }
        }
        val registro = RegistroDeHandoff()
        val id = valid.getString("handoff_id")
        assertEquals("active", registro.oferecer(valid, 1000).getString("state"))
        assertEquals("active", registro.oferecer(valid, 1000).getString("state"))
        val conflito = JSONObject(valid.toString()).put("position_us", 1)
        assertEquals("IdempotencyConflict", registro.oferecer(conflito, 1000).getJSONObject("error").getString("code"))
        assertEquals("PermissionDenied", registro.consumir(id, "converter", 1000).getJSONObject("error").getString("code"))
        assertEquals("consumed", registro.consumir(id, "music-studio", 1000).getString("state"))
        assertEquals("consumed", registro.consumir(id, "music-studio", 1000).getString("state"))
        assertEquals("revoked", registro.revogar(id, 1000).getString("state"))
        assertEquals("HandoffRevoked", registro.consumir(id, "music-studio", 1000).getJSONObject("error").getString("code"))
        assertEquals("HandoffRevoked", registro.consumir(id, "music-studio", 61000).getJSONObject("error").getString("code"))
        val expirado = RegistroDeHandoff()
        expirado.oferecer(valid, 1000)
        assertEquals("HandoffExpired", expirado.consumir(id, "music-studio", 61000).getJSONObject("error").getString("code"))
        assertEquals("HandoffExpired", expirado.revogar(id, 61000).getJSONObject("error").getString("code"))
    }

    @Test fun sessaoLocalSanitizaCaminhosUrisEModelosEAplicaIntervaloNaoDestrutivo() {
        val pasta = kotlin.io.path.createTempDirectory("slt-player-sessao-").toFile()
        try {
            val store = ArmazenamentoDeSessaoDoPlayer(pasta)
            val salvo = store.salvar(
                EstadoDoPlayerLocal(
                    cloudBackupEnabled = true,
                    preferences = PreferenciasDoPlayer(volume = 0.75, tempo = 1.5, pitchSemitones = -1.0, pitchMode = "independent", repeat = true),
                    playlists = listOf(
                        PlaylistDoPlayer(
                            "pl-1",
                            "C:\\segredo\\Favoritas",
                            listOf(DescritorDeFila("content://com.android.providers/doc/9/audio.flac", "audio")),
                            100L,
                        ),
                    ),
                    session = SnapshotDeSessao(
                        localUris = listOf("content://org.example/media/1"),
                        queue = listOf(
                            DescritorDeFila("/storage/emulated/0/Download/clipe.mp4", "video"),
                            DescritorDeFila("whisper-base.gguf", "unknown"),
                        ),
                        activeIndex = 0,
                        positionUs = 12_500_000L,
                        tracks = mapOf("audio" to "track-audio-1", "subtitle" to "subtitle-pt"),
                        selection = IntervaloDoPlayer(2_000_000L, 12_000_000L),
                        updatedAtMs = 200L,
                    ),
                ),
            )
            val carregado = store.carregar()
            assertEquals(12_500_000L, carregado.session.positionUs)
            assertEquals("track-audio-1", carregado.session.tracks["audio"])
            assertEquals("clipe.mp4", carregado.session.queue[0].label)
            assertEquals("item", carregado.session.queue[1].label)
            assertEquals("audio.flac", carregado.playlists[0].items[0].label)
            val (prefs, playlists, sessao) = ArmazenamentoDeSessaoDoPlayer.construirPayloadNuvem(salvo)
            val serializado = "$prefs$playlists$sessao"
            org.junit.Assert.assertFalse(serializado.contains("content://"))
            org.junit.Assert.assertFalse(serializado.contains("/storage/"))
            org.junit.Assert.assertFalse(serializado.contains("segredo"))

            val ajustado = carregado.session.selection!!.ajustarParaDuracao(10.0)
            assertEquals(2.0, ajustado!!.first, 0.001)
            assertEquals(10.0, ajustado.second, 0.001)
        } finally {
            pasta.deleteRecursively()
        }
    }
}
