package br.com.smellsliketech.converter.conversao

import br.com.smellsliketech.converter.conversao.ffmpeg.Comandos
import br.com.smellsliketech.converter.conversao.ffmpeg.Sondagem
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Os casos de packages/converter-core/volume-igual-casos.json saem da regra em JS. */
class VolumeIgualTest {
    private val casos = JSONObject(File("../../packages/converter-core/volume-igual-casos.json").readText())
    private fun cada(nome: String, conferir: (JSONObject) -> Unit) {
        val lista: JSONArray = casos.getJSONArray(nome)
        assertTrue(lista.length() > 0)
        for (i in 0 until lista.length()) conferir(lista.getJSONObject(i))
    }

    @Test
    fun `segue os casos comuns`() {
        cada("filtros") { c ->
            assertEquals(c.getString("filtro"), VolumeIgual.filtro(VolumeIgual.ganho(c.getDouble("lufs"), c.getInt("alvo")), c.getDouble("pico"), c.getInt("taxa")))
        }
        cada("completar") { c ->
            assertEquals(c.getDouble("novo"), VolumeIgual.completar(c.getDouble("ganho"), VolumeIgual.Medida(c.getDouble("lufs"), c.getDouble("pico")), c.getDouble("depois"), c.getInt("alvo")), 1e-5)
        }
        cada("relatorios") { c ->
            val medida = VolumeIgual.ler(c.getString("log"))
            if (c.isNull("medida")) assertNull(medida)
            else {
                assertEquals(c.getJSONObject("medida").getDouble("lufs"), medida!!.lufs, 1e-9)
                assertEquals(c.getJSONObject("medida").getDouble("pico"), medida.pico, 1e-9)
            }
        }
        cada("extensoes") { c -> assertEquals(c.getString("saida"), VolumeIgual.extensao(c.getString("formato"), c.getString("extensao"))) }
        cada("bitrates") { c -> assertEquals(c.getInt("kbps"), VolumeIgual.taxaDeBits(c.getDouble("origem"))) }
        cada("pastas") { c -> assertEquals(c.getString("lugar"), VolumeIgual.lugarNaSaida(c.getString("pasta"), c.getString("dentro"), c.getBoolean("mesmoVolume"))) }
        cada("fora") { c -> assertEquals(c.getString("dentro"), c.getBoolean("fora"), VolumeIgual.ficaDeFora(c.getString("dentro"))) }
        assertThrows(ErroDeConversao::class.java) { VolumeIgual.ler("nada") }
        assertEquals(-14, VolumeIgual.alvoValido(-3))
    }

    @Test
    fun `a sondagem le o audio e o comando guarda a qualidade e as etiquetas`() {
        val flac = Sondagem.ler("  Duration: 00:03:20.00, start: 0.000000, bitrate: 1700 kb/s\n  Stream #0:0: Audio: flac, 96000 Hz, stereo, s32 (24 bit)\n  Stream #0:1: Video: mjpeg (Baseline), yuvj420p, 600x600 (attached pic)")
        assertEquals("flac", flac.codecDoAudio); assertEquals(96_000, flac.taxaDoAudio); assertTrue(flac.audioAcimaDe16Bits)
        assertFalse(flac.temVideo)
        val doFlac = Comandos.igualarVolume("e.flac", "s.flac", "volume=1.00dB", "flac", flac)
        assertEquals("s32", doFlac[doFlac.indexOf("-sample_fmt") + 1])
        assertEquals("96000", doFlac[doFlac.indexOf("-ar") + 1])
        assertTrue("0:v?" in doFlac && "replaygain_track_gain=" in doFlac && "-map_metadata" !in doFlac)

        val mp3 = Sondagem.ler("  Duration: 00:03:20.00, start: 0.0, bitrate: 200 kb/s\n  Stream #0:0: Audio: mp3 (mp3float), 44100 Hz, stereo, fltp, 192 kb/s")
        assertEquals("mp3", mp3.codecDoAudio); assertEquals(192.0, mp3.kbpsDoAudio!!, 0.0); assertFalse(mp3.audioAcimaDe16Bits)
        val doMp3 = Comandos.igualarVolume("e.mp3", "s.mp3", "anull", "mp3", mp3)
        assertEquals("256k", doMp3[doMp3.indexOf("-b:a") + 1])

        val opus = Comandos.igualarVolume("e.opus", "s.opus", "anull", "opus", Sondagem.ler("Stream #0:0: Audio: opus, 48000 Hz, stereo, fltp"))
        assertFalse("-ar" in opus || "0:v?" in opus)
        val medir = Comandos.medirVolume("e.mp3", "anull")
        assertEquals("info", medir[medir.indexOf("-v") + 1])
        assertTrue(medir[medir.indexOf("-af") + 1].endsWith("loudnorm=dual_mono=true:print_format=json"))
    }

    @Test
    fun `a pasta do arquivo volta na recuperacao`() {
        val opcoes = Ferramenta.AUDIO_MESMO_VOLUME.opcoesPadrao().copy(alvoDeVolume = -16)
        assertEquals(-16, OpcoesJson.desserializar(OpcoesJson.serializar(opcoes))!!.alvoDeVolume)
        val raiz = File(System.getProperty("java.io.tmpdir"), "slt-volume-${System.nanoTime()}")
        try {
            RecuperacaoDeTrabalho(raiz).apply {
                registrarConversao("a", Ferramenta.AUDIO_MESMO_VOLUME, opcoes, listOf(EntradaRecuperavel("content://x/1", "1.mp3", "AUDIO", 9, "Rock", "Ao vivo/1.mp3")))
                marcarFeitos("a", 1)
                marcarTodosPausadosParaRetomar()
            }
            val lido = RecuperacaoDeTrabalho(raiz).pendentes().single()
            assertEquals("Rock" to "Ao vivo/1.mp3", lido.entradas.single().let { it.pasta to it.dentro })
            assertEquals(1, lido.feitos)
        } finally { raiz.deleteRecursively() }
    }
}
