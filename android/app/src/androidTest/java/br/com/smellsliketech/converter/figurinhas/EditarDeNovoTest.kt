package br.com.smellsliketech.converter.figurinhas

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Editar de novo uma figurinha do pacote: o projeto é guardado ao salvar, reabre com as mesmas
 * camadas e ajustes, a prévia final é a mesma figurinha que o Salvar grava, e salvar troca a
 * figurinha no lugar (sem acrescentar outra).
 */
@RunWith(AndroidJUnit4::class)
class EditarDeNovoTest {
    private val instrumentacao = InstrumentationRegistry.getInstrumentation()
    private val contexto = instrumentacao.targetContext

    private fun modelo(): FigurinhasViewModel {
        lateinit var modelo: FigurinhasViewModel
        instrumentacao.runOnMainSync { modelo = FigurinhasViewModel(contexto.applicationContext as Application) }
        return modelo
    }

    private fun foto(nome: String, largura: Int, altura: Int): File = File(contexto.cacheDir, nome).apply {
        Bitmap.createBitmap(largura, altura, Bitmap.Config.ARGB_8888).apply {
            Canvas(this).apply { drawColor(Color.rgb(30, 90, 200)); drawCircle(largura / 2f, altura / 2f, altura / 3f, Paint().apply { color = Color.YELLOW }) }
            outputStream().use { compress(Bitmap.CompressFormat.PNG, 100, it) }
            recycle()
        }
    }

    private fun esperar(condicao: () -> Boolean) {
        val limite = System.currentTimeMillis() + 300_000
        while (System.currentTimeMillis() < limite) {
            var ok = false
            instrumentacao.runOnMainSync { ok = condicao() }
            if (ok) return
            Thread.sleep(150)
        }
        error("tempo esgotado")
    }

    private fun naTela(bloco: () -> Unit) = instrumentacao.runOnMainSync(bloco)

    /** A prévia final toca o som: o mesmo Opus que o Salvar grava no pacote. */
    @Test fun previaFinalTocaOMesmoSomQueOSalvarGrava() = runBlocking {
        val m = modelo()
        val foto = foto("foto-previa-som.png", 600, 600)
        val audio = tomDeTeste(contexto.cacheDir)
        val pacote = m.pacotes.criar("Prévia com som", false)
        try {
            naTela { m.abrir(Uri.fromFile(foto)) }
            esperar { m.ocupado == null && m.previa != null }
            naTela { m.somDaGaleria(Uri.fromFile(audio)) }
            esperar { m.trabalhandoNoSom == null }
            naTela { m.mudarSom { it.copy(inicio = 1.0, duracao = 3.0, efeitos = EfeitosDoSom(velocidade = 1.5)) } }
            // A prévia ao vivo dos efeitos também toca o som, sem travar.
            naTela { m.tocarEfeito() }
            Thread.sleep(1500)
            naTela { m.pararEfeito() }
            naTela { m.verComoFica() }
            Thread.sleep(200)
            esperar { m.ocupado == null && m.previaFinal != null }
            val previa = m.previaFinal!!
            val som = requireNotNull(previa.som) { "a prévia final não preparou o som" }
            val bytes = som.readBytes()
            OpusDaFigurinha.validar(bytes)
            assertFalse("figurinha estática toca o som uma vez", previa.somEmLaco)
            naTela { m.exibindoPreviaFinal = false; m.salvar(pacote, "") }
            Thread.sleep(200)
            esperar { m.ocupado == null && m.origem == null }
            val salvo = m.pacotes.ler(pacote.id)!!
            val nome = requireNotNull(salvo.figurinhas.single().nomeDoSom)
            assertArrayEquals("o pacote recebe o mesmo som da prévia", bytes, m.pacotes.arquivo(salvo, nome).readBytes())
            assertFalse("o som da prévia é apagado ao fechar o editor", som.exists())
        } finally {
            m.pacotes.ler(pacote.id)?.let { m.pacotes.excluir(it) }
            foto.delete(); audio.delete()
        }
    }

    @Test fun somNoPacoteReabreMigraTrocaERemove() = runBlocking {
        val m = modelo()
        val foto = foto("foto-som.png", 600, 600)
        val audio = tomDeTeste(contexto.cacheDir)
        val pacote = m.pacotes.criar("Som de teste", false)
        val base = "content://" + ProvedorDeFigurinhas.autoridade(contexto.packageName)
        val provedor = contexto.contentResolver
        fun uri(nome: String) = Uri.parse("$base/stickers_asset/${pacote.id}/$nome")
        fun sons(): List<String?> {
            val colunas = arrayOf("sticker_file_name", "sticker_emoji", "sticker_accessibility_text", "sticker_sound_file_name")
            return provedor.query(Uri.parse("$base/stickers/${pacote.id}"), colunas, null, null, null)!!.use { cursor ->
                val nomes = mutableListOf<String?>()
                while (cursor.moveToNext()) nomes.add(cursor.getString(cursor.getColumnIndexOrThrow(colunas.last())))
                nomes
            }
        }
        fun salvar() {
            naTela { m.salvar(pacote, "") }
            esperar { m.ocupado == null }
            assertTrue(m.aviso, m.origem == null)
        }
        try {
            naTela { m.abrir(Uri.fromFile(foto)) }
            esperar { m.ocupado == null && m.previa != null }
            naTela { m.somDaGaleria(Uri.fromFile(audio)) }
            esperar { m.trabalhandoNoSom == null }
            assertNotNull(m.aviso, m.som)
            naTela { m.mudarSom { it.copy(inicio = 1.0, duracao = 6.0, efeitos = EfeitosDoSom(velocidade = 0.5)) } }
            salvar()
            val salvo = m.pacotes.ler(pacote.id)!!
            val unica = salvo.figurinhas.single()
            val nome = requireNotNull(unica.nomeDoSom)
            val bytes = m.pacotes.arquivo(salvo, nome).readBytes()
            assertTrue(bytes.size in 1..100_000)
            assertEquals(listOf(nome, "01-copia2.opus", "01-copia3.opus"), sons())
            for (som in sons().filterNotNull()) {
                assertEquals("audio/ogg", provedor.getType(uri(som)))
                assertArrayEquals(bytes, provedor.openInputStream(uri(som))!!.use { it.readBytes() })
            }
            for (outro in listOf("som-original.wav", "som.ogg", "02.opus", "01-copia4.opus", "projetos%2F01%2Fsom.ogg")) {
                assertTrue(outro, runCatching { provedor.openInputStream(uri(outro))!!.close() }.isFailure)
            }
            // Antes da API o projeto guardava o original, mas o som.ogg podia faltar.
            val json = m.pacotes.arquivo(salvo, Pacotes.ARQUIVO)
            val antigo = JSONObject(json.readText())
            antigo.getJSONArray("figurinhas").getJSONObject(0).remove("som")
            json.writeText(antigo.toString())
            m.pacotes.arquivo(salvo, nome).delete()
            val legado = m.pacotes.ler(pacote.id)!!
            assertTrue(legado.temSom)
            val migrado = m.pacotes.prepararParaWhatsApp(legado)
            assertEquals(salvo.versao + 1, migrado.versao)
            assertEquals(migrado, m.pacotes.prepararParaWhatsApp(migrado))
            assertEquals(nome, sons().first())
            naTela { m.editar(migrado, migrado.figurinhas.single()) }
            esperar { m.ocupado == null && m.editando != null }
            assertEquals(0.5, m.som!!.efeitos.velocidade, 0.0)
            assertTrue(m.brutoDoSom!!.segundos > 9)
            naTela { m.mudarSom { it.copy(inicio = 8.0, duracao = 1.0) } }
            salvar()
            val trocado = m.pacotes.ler(pacote.id)!!
            assertEquals(migrado.versao + 1, trocado.versao)
            assertTrue(m.pacotes.arquivo(trocado, nome).length() < bytes.size / 2)
            naTela { m.editar(trocado, trocado.figurinhas.single()) }
            esperar { m.ocupado == null && m.editando != null }
            naTela { m.removerSom() }
            salvar()
            assertEquals(trocado.versao + 1, m.pacotes.ler(pacote.id)!!.versao)
            assertTrue(sons().all { it == null })
            assertFalse(m.pacotes.arquivo(trocado, nome).exists())
            assertTrue(runCatching { provedor.openInputStream(uri(nome))!!.close() }.isFailure)
        } finally {
            m.pacotes.excluir(pacote)
            foto.delete()
            audio.delete()
        }
    }

    @Test fun reabreTrocaNoLugarEReaproveitaAPreviaFinal() {
        val m = modelo()
        val arquivo = foto("reeditar.png", 1600, 900)
        naTela { m.abrir(Uri.fromFile(arquivo)) }
        esperar { m.ocupado == null && m.previa != null }
        naTela {
            m.mudar(m.edicao.copy(zoom = 1.3f, giro = 15, filtro = Filtro.SEPIA))
            m.adicionarTexto("Olá")
            m.selecionarCamada(null)
            m.emojis = listOf("😀", "🔥")
            m.salvar(null, "Reeditar")
        }
        Thread.sleep(200)
        esperar { m.ocupado == null && m.origem == null }
        val pacote = m.pacoteAberto!!
        val figurinha = pacote.figurinhas.single()
        try {
            assertTrue("projeto guardado", m.podeEditar(pacote, figurinha))

            naTela { m.editar(pacote, figurinha) }
            esperar { m.ocupado == null && m.previa != null && m.editando != null }
            var antes: Edicao? = null
            naTela { antes = m.edicao }
            assertEquals(1.3f, antes!!.zoom, 0.0001f)
            assertEquals(15, antes!!.giro)
            assertEquals(Filtro.SEPIA, antes!!.filtro)
            assertEquals(1, m.camadas.size)
            assertEquals("Olá", m.camadas.single().edicao.texto)
            assertEquals(listOf("😀", "🔥"), m.emojis)

            // Preencher: a imagem deitada cobre a figurinha inteira.
            naTela { m.preencher() }
            var depois: Edicao? = null
            naTela { depois = m.edicao }
            val caixa = Guias.caixa(1600, 900, depois!!)!!
            assertEquals(0f, caixa.topo, 0.002f)
            assertEquals(1f, caixa.base, 0.002f)
            assertEquals(0, depois!!.giro)

            naTela { m.verComoFica() }
            Thread.sleep(200)
            esperar { m.ocupado == null && m.previaFinal != null }
            val previa = m.previaFinal!!.arquivo.readBytes()
            assertTrue(m.exibindoPreviaFinal)
            naTela { m.exibindoPreviaFinal = false; m.salvar(null, "") }
            Thread.sleep(200)
            esperar { m.ocupado == null && m.origem == null }

            val atualizado = m.pacotes.ler(pacote.id)!!
            assertEquals("troca no lugar", 1, atualizado.figurinhas.size)
            assertEquals(figurinha.arquivo, atualizado.figurinhas.single().arquivo)
            assertTrue(atualizado.versao > pacote.versao)
            assertArrayEquals("o Salvar grava a mesma figurinha da prévia final", previa, m.pacotes.arquivo(atualizado, figurinha.arquivo).readBytes())

            // Remover a figurinha leva o projeto junto.
            naTela { m.remover(atualizado, atualizado.figurinhas.single()) }
            assertFalse(m.pacotes.pastaDoProjeto(atualizado, figurinha.arquivo).exists())
        } finally {
            m.pacotes.ler(pacote.id)?.let { m.pacotes.excluir(it) }
            arquivo.delete()
        }
    }

    /** Vídeo: o projeto guarda só o trecho (leve) e reabre animada, na mesma taxa de quadros. */
    @Test fun videoReabreComOTrechoEATaxa() {
        val videos = File(contexto.filesDir, "videos-de-teste").listFiles { f -> f.extension == "mp4" }.orEmpty()
        assumeTrue("sem vídeos de teste", videos.isNotEmpty())
        val video = videos.minBy { it.length() }
        for (taxa in listOf(8, 12)) {
        val m = modelo()
        naTela { m.mudarQuadrosPorSegundo(taxa); m.abrir(Uri.fromFile(video)) }
        esperar { m.ocupado == null && m.previa != null }
        naTela { m.inicio = 1.0; m.fim = 4.0; m.salvar(null, "Reeditar vídeo $taxa fps") }
        Thread.sleep(200)
        esperar { m.ocupado == null && m.origem == null }
        val pacote = m.pacoteAberto!!
        val figurinha = pacote.figurinhas.single()
        try {
            val bytes = m.pacotes.arquivo(pacote, figurinha.arquivo).readBytes()
            val animacao = WebpAnimado.ler(bytes)
            assertTrue(bytes.size <= Regras.ANIMADA_MAX_BYTES)
            assertTrue(animacao.quadros.size > 1)
            if (taxa == 8) assertTrue("8 fps usa períodos de 125 ms", animacao.quadros.all { it.duracaoMs > 0 && it.duracaoMs % 125 == 0 })
            val pasta = m.pacotes.pastaDoProjeto(pacote, figurinha.arquivo)
            val trecho = File(pasta, "principal.mp4")
            assertTrue(trecho.isFile)
            assertTrue("trecho bem menor que o vídeo", trecho.length() < video.length())
            naTela { m.mudarQuadrosPorSegundo(10) }
            naTela { m.editar(pacote, figurinha) }
            esperar { m.ocupado == null && m.previa != null && m.editando != null }
            assertTrue(m.animada)
            assertEquals(taxa, m.quadrosPorSegundo)
            assertEquals(3.0, m.fim - m.inicio, 0.01)
            assertNotNull(m.origem?.copia)
            assertEquals(TipoDaOrigem.VIDEO, m.origem!!.tipo)
            naTela { m.fecharEditor() }
        } finally {
            m.pacotes.ler(pacote.id)?.let { m.pacotes.excluir(it) }
            naTela { m.mudarQuadrosPorSegundo(Regras.QUADROS_POR_SEGUNDO_PADRAO) }
        }
        }
    }
}
