package br.com.smellsliketech.converter.player

import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import br.com.smellsliketech.converter.cloudsync.AndroidCloudSyncStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PlayerHandoffRuntimeTest {
    private val contexto get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun leasesDeHandoffERetornoAFilaPreservamOriginalPosicaoETrilhas() {
        val original = Uri.parse("content://br.com.smellsliketech.converter.teste/original.mp4")
        val exportado = Uri.parse("content://br.com.smellsliketech.converter.teste/original-editado.mp4")
        val intervalo = IntervaloDoPlayer(2_000_000L, 9_500_000L)
        val trilhas = mapOf("audio" to "track-audio-1", "subtitle" to "subtitle-pt")

        val oferta = CoordenadorDeHandoff.oferecer("video-studio", original, "original.mp4", "video", 4_500_000L, intervalo, trilhas)
        assertEquals("slt.player.handoff.v1", oferta.contrato.getString("schema"))
        assertNull(CoordenadorDeHandoff.consumir("converter"))
        val consumido = CoordenadorDeHandoff.consumir("video-studio")
        assertNotNull(consumido)
        assertEquals(intervalo, consumido!!.intervalo)
        assertEquals("track-audio-1", consumido.trilhas["audio"])

        CoordenadorDeHandoff.lembrarSessao(listOf(original), original, 4_500_000L, trilhas, intervalo)
        CoordenadorDeHandoff.oferecerRetornoAoPlayer(exportado, "original-editado.mp4", "video")
        val retorno = CoordenadorDeHandoff.consumir("player")
        val sessao = CoordenadorDeHandoff.retomarSessao()
        assertNotNull(retorno)
        assertNotNull(sessao)
        assertEquals(exportado, retorno!!.uri)
        assertEquals(listOf(original), sessao!!.filaUris)
        assertEquals(4_500_000L, sessao.posicaoUs)
        assertEquals("track-audio-1", sessao.trilhas["audio"])
        val filaFinal = sessao.filaUris + retorno.uri
        assertEquals(listOf(original, exportado), filaFinal)

        // Revogação impede consumo posterior
        CoordenadorDeHandoff.oferecer("image-editor", original, "foto.png", "image")
        assertTrue(CoordenadorDeHandoff.revogarPendente())
        assertNull(CoordenadorDeHandoff.consumir("image-editor"))
    }

    @Test
    fun backupOptInNoAndroidCloudSyncStoreNaoEnviaMidiaOuUrisEUsaTombstonesAoDesativar() {
        val store = AndroidCloudSyncStore(contexto.applicationContext)
        val pastaSessao = File(contexto.cacheDir, "player-handoff-rt-${System.nanoTime()}")
        try {
            val armazenamento = ArmazenamentoDeSessaoDoPlayer(pastaSessao)
            val estadoBase = armazenamento.salvar(
                EstadoDoPlayerLocal(
                    cloudBackupEnabled = false,
                    preferences = PreferenciasDoPlayer(volume = 0.85, tempo = 1.25, pitchSemitones = -2.0, pitchMode = "independent"),
                    playlists = listOf(
                        PlaylistDoPlayer(
                            "pl-rt",
                            "C:\\privado\\Lista",
                            listOf(DescritorDeFila("content://provider/segredo/faixa.flac", "audio")),
                            500L,
                        ),
                    ),
                    session = SnapshotDeSessao(
                        localUris = listOf("content://provider/segredo/clipe.mp4"),
                        queue = listOf(DescritorDeFila("content://provider/segredo/clipe.mp4", "video")),
                        activeIndex = 0,
                        positionUs = 7_000_000L,
                        tracks = mapOf("audio" to "track-audio-2"),
                        selection = IntervaloDoPlayer(1_000_000L, 5_000_000L),
                        updatedAtMs = 600L,
                    ),
                ),
            )
            // Opt-in desligado: não envia
            val (enviouDesligado, removeuDesligado) = store.sincronizarBackupDoPlayer(estadoBase, limparAoDesativar = false)
            assertFalse(enviouDesligado)
            assertFalse(removeuDesligado)

            // Opt-in ligado: grava sob scope=module, moduleId=player, sem URIs ou caminhos
            val ligado = armazenamento.salvar(estadoBase.copy(cloudBackupEnabled = true))
            val (enviouLigado, _) = store.sincronizarBackupDoPlayer(ligado)
            assertTrue(enviouLigado)
            val regSessao = store.getSyncableSetting(
                ArmazenamentoDeSessaoDoPlayer.CHAVE_SESSAO,
                "module",
                ArmazenamentoDeSessaoDoPlayer.MODULO_CLOUD,
            )
            assertNotNull(regSessao)
            val texto = regSessao.toString()
            assertFalse(texto.contains("content://"))
            assertFalse(texto.contains("segredo"))
            assertEquals("track-audio-2", regSessao!!.getJSONObject("value").getJSONObject("tracks").getString("audio"))

            val (restaurado, achou) = store.restaurarBackupDoPlayer(EstadoDoPlayerLocal())
            assertTrue(achou)
            assertEquals(1.25, restaurado.preferences.tempo, 0.001)
            assertEquals(7_000_000L, restaurado.session.positionUs)
            assertEquals("Lista", restaurado.playlists[0].name)

            // Desativar: grava tombstones e impede restauração
            val desligado = armazenamento.salvar(ligado.copy(cloudBackupEnabled = false))
            val (_, tombstoned) = store.sincronizarBackupDoPlayer(desligado, limparAoDesativar = true)
            assertTrue(tombstoned)
            assertTrue(store.getSyncableSetting(ArmazenamentoDeSessaoDoPlayer.CHAVE_PREFERENCIAS, "module", ArmazenamentoDeSessaoDoPlayer.MODULO_CLOUD)!!.getBoolean("tombstone"))
            assertTrue(store.getSyncableSetting(ArmazenamentoDeSessaoDoPlayer.CHAVE_PLAYLISTS, "module", ArmazenamentoDeSessaoDoPlayer.MODULO_CLOUD)!!.getBoolean("tombstone"))
            assertTrue(store.getSyncableSetting(ArmazenamentoDeSessaoDoPlayer.CHAVE_SESSAO, "module", ArmazenamentoDeSessaoDoPlayer.MODULO_CLOUD)!!.getBoolean("tombstone"))
            assertFalse(store.restaurarBackupDoPlayer(EstadoDoPlayerLocal()).second)
        } finally {
            pastaSessao.deleteRecursively()
        }
    }
}
