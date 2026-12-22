package br.com.smellsliketech.converter.figurinhas

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import br.com.smellsliketech.converter.conversao.ErroDeConversao
import br.com.smellsliketech.converter.conversao.ffmpeg.Ffmpeg
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * O caminho inteiro das figurinhas, menos o toque no WhatsApp: desenhar, codificar dentro dos
 * limites, montar o pacote e ler pelo provedor como o WhatsApp lê.
 */
@RunWith(AndroidJUnit4::class)
class FigurinhasTest {
    private val contexto = InstrumentationRegistry.getInstrumentation().targetContext
    private val pacotes = Pacotes(contexto)
    private val criados = mutableListOf<PacoteDeFigurinhas>()

    @After fun limpar() = criados.forEach(pacotes::excluir)

    private fun imagem(cor: Int): Bitmap = Bitmap.createBitmap(900, 600, Bitmap.Config.ARGB_8888).apply {
        val tela = Canvas(this)
        tela.drawColor(cor)
        tela.drawCircle(450f, 300f, 220f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.YELLOW })
    }

    @Test fun estaticaComTextoFiltroEContornoCabeNoLimite() {
        val edicao = Edicao(texto = "Bom dia!", filtro = Filtro.VIVIDO, contorno = true, brilho = 0.2f)
        val figurinha = Renderizador(contexto).desenhar(imagem(Color.BLUE), null, edicao)
        assertEquals(Regras.LADO, figurinha.width)
        assertEquals(Regras.LADO, figurinha.height)
        val webp = Producao.estatica(figurinha)
        assertTrue("${webp.size} bytes", webp.size <= Regras.ESTATICA_MAX_BYTES)
        val lida = BitmapFactory.decodeByteArray(webp, 0, webp.size)
        assertEquals(Regras.LADO, lida.width)
    }

    /** Metade esquerda vermelha, direita azul: espelhar e girar trocam os lados como na tela. */
    @Test fun girarEEspelharMudamOsLadosEOPincelAcompanha() {
        val fonte = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888).apply {
            Canvas(this).apply {
                drawRect(0f, 0f, 100f, 200f, Paint().apply { color = Color.RED })
                drawRect(100f, 0f, 200f, 200f, Paint().apply { color = Color.BLUE })
            }
        }
        val renderizador = Renderizador(contexto)
        fun cor(edicao: Edicao, x: Int, y: Int) = renderizador.desenhar(fonte, null, edicao).getPixel(x, y)
        assertEquals(Color.RED, cor(Edicao(), 100, 256))
        assertEquals(Color.BLUE, cor(Edicao(espelharHorizontal = true), 100, 256))
        // Girada 90° no sentido do relógio, a metade esquerda (vermelha) vai para cima.
        assertEquals(Color.RED, cor(Edicao(giro = 90), 256, 100))
        assertEquals(Color.BLUE, cor(Edicao(giro = 90), 256, 412))
        assertEquals(Color.BLUE, cor(Edicao(giro = 90, espelharVertical = true), 256, 100))
        // O pincel: tocar em cima da figurinha girada cai na metade esquerda da imagem original.
        val (x, y, _) = renderizador.pontoNaImagem(0.5f, 0.2f, 0.05f, 200, 200, Edicao(giro = 90))
        assertTrue("x=$x", x < 0.5f)
        assertEquals(0.5f, y, 0.01f)
        val (x2, _, _) = renderizador.pontoNaImagem(0.2f, 0.5f, 0.05f, 200, 200, Edicao(espelharHorizontal = true))
        assertTrue("x2=$x2", x2 > 0.5f)
    }

    @Test fun mascaraRecortaOFundo() {
        val fonte = imagem(Color.BLUE)
        // Só o círculo é figura: o canto do quadrado (fundo) tem de ficar transparente.
        val mascara = Bitmap.createBitmap(fonte.width, fonte.height, Bitmap.Config.ARGB_8888)
        Canvas(mascara).drawCircle(450f, 300f, 220f, Paint().apply { color = Color.WHITE })
        val figurinha = Renderizador(contexto).desenhar(fonte, mascara, Edicao(removerFundo = true))
        assertEquals(0, Color.alpha(figurinha.getPixel(5, 256)))
        assertEquals(255, Color.alpha(figurinha.getPixel(256, 256)))
    }

    @Test fun camadasMantemFiltroMascaraOpacidadeEOrdemIndependentes() {
        val azul = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        val vermelho = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        val mascara = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply {
            Canvas(this).drawRect(0f, 0f, 32f, 64f, Paint().apply { color = Color.WHITE })
        }
        val inferior = CamadaDeFigurinha(nome = "Azul", imagem = azul, ordem = 0, edicao = Edicao())
        val superior = CamadaDeFigurinha(nome = "Vermelho", imagem = vermelho, mascara = mascara,
            edicao = Edicao(removerFundo = true, opacidade = 0.5f, filtro = Filtro.PRETO_E_BRANCO))
        val compositor = CompositorDeFigurinhas(contexto)
        val desenho = compositor.desenhar(listOf(inferior, superior))
        assertEquals(Color.BLUE, desenho.getPixel(400, 256))
        val misturado = desenho.getPixel(100, 256)
        assertTrue(Color.blue(misturado) > Color.red(misturado))
        assertTrue(Color.red(misturado) in 20..80)
        assertEquals(Color.RED, vermelho.getPixel(10, 10))
        val invertido = compositor.desenhar(listOf(inferior.copy(ordem = 2), superior))
        assertEquals(Color.BLUE, invertido.getPixel(100, 256))
        val oculto = compositor.desenhar(listOf(superior.copy(visivel = false)), Color.GREEN)
        assertEquals(Color.GREEN, oculto.getPixel(256, 256))
        listOf(azul, vermelho, mascara, desenho, invertido, oculto).forEach { it.recycle() }
    }

    @Test fun perspectivaLivreMantemPincelNaSuperficie() {
        val edicao = Edicao(giro = 37, inclinacaoX = -28f, inclinacaoY = 42f, zoom = 0.7f)
        val matriz = Perspectiva.matriz(200, 150, 512, 512, edicao)!!
        val pontos = floatArrayOf(50f, 90f)
        matriz.mapPoints(pontos)
        val (x, y, _) = Renderizador(contexto).pontoNaImagem(pontos[0] / 512, pontos[1] / 512, 0.02f, 200, 150, edicao)
        assertEquals(0.25f, x, 0.001f)
        assertEquals(0.6f, y, 0.001f)
        assertTrue(Perspectiva.matriz(200, 150, 512, 512, Edicao(inclinacaoY = 90f)) == null)
    }

    @Test fun pacoteDeTresApareceParaOWhatsAppPeloProvedor() {
        var pacote = pacotes.criar("Teste do provedor", animado = false).also { criados += it }
        listOf(Color.RED, Color.GREEN, Color.BLUE).forEach { cor ->
            val webp = Producao.estatica(Renderizador(contexto).desenhar(imagem(cor), null, Edicao()))
            pacote = pacotes.adicionar(pacote, webp, listOf("🔥"))
        }
        assertTrue(pacote.prontoParaWhatsApp)
        val autoridade = ProvedorDeFigurinhas.autoridade(contexto.packageName)
        val resolvedor = contexto.contentResolver

        resolvedor.query(Uri.parse("content://$autoridade/metadata/${pacote.id}"), null, null, null, null)!!.use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(pacote.id, cursor.getString(cursor.getColumnIndexOrThrow("sticker_pack_identifier")))
            assertEquals("Teste do provedor", cursor.getString(cursor.getColumnIndexOrThrow("sticker_pack_name")))
            assertEquals(Pacotes.BANDEJA, cursor.getString(cursor.getColumnIndexOrThrow("sticker_pack_icon")))
            assertEquals(0, cursor.getInt(cursor.getColumnIndexOrThrow("animated_sticker_pack")))
            assertEquals(pacote.versao.toString(), cursor.getString(cursor.getColumnIndexOrThrow("image_data_version")))
        }
        val arquivos = resolvedor.query(Uri.parse("content://$autoridade/stickers/${pacote.id}"), null, null, null, null)!!.use { cursor ->
            generateSequence { if (cursor.moveToNext()) cursor.getString(0) to cursor.getString(1) else null }.toList()
        }
        assertEquals(3, arquivos.size)
        assertTrue(arquivos.all { it.second == "🔥" })

        // Os arquivos saem pelo provedor iguais aos gravados; a bandeja é PNG 96×96 de até 50 KB.
        arquivos.forEach { (nome, _) ->
            val lidos = resolvedor.openInputStream(Uri.parse("content://$autoridade/stickers_asset/${pacote.id}/$nome"))!!.use { it.readBytes() }
            assertArrayEquals(pacotes.arquivo(pacote, nome).readBytes(), lidos)
        }
        val bandeja = resolvedor.openInputStream(Uri.parse("content://$autoridade/stickers_asset/${pacote.id}/${Pacotes.BANDEJA}"))!!.use { it.readBytes() }
        assertTrue(bandeja.size <= Regras.BANDEJA_MAX_BYTES)
        assertEquals(Regras.BANDEJA_LADO, BitmapFactory.decodeByteArray(bandeja, 0, bandeja.size).width)

        // Pacote com menos de 3 não aparece na lista que o WhatsApp lê.
        val incompleto = pacotes.criar("Incompleto", animado = false).also { criados += it }
        val ids = resolvedor.query(Uri.parse("content://$autoridade/metadata"), null, null, null, null)!!.use { cursor ->
            generateSequence { if (cursor.moveToNext()) cursor.getString(0) else null }.toList()
        }
        assertTrue(pacote.id in ids)
        assertTrue(incompleto.id !in ids)
    }

    @Test fun provedorNaoEntregaArquivoForaDoPacote() {
        val pacote = pacotes.criar("Seguro", animado = false).also { criados += it }
        File(pacotes.pasta(pacote.id), "segredo.webp").writeText("x")
        val autoridade = ProvedorDeFigurinhas.autoridade(contexto.packageName)
        val falhou = runCatching {
            contexto.contentResolver.openInputStream(Uri.parse("content://$autoridade/stickers_asset/${pacote.id}/segredo.webp"))?.close()
        }.isFailure
        assertTrue("arquivo fora da lista do pacote não pode sair", falhou)
    }

    @Test fun animadaComFfmpegCabeEmQuinhentosKb() = runBlocking {
        assumeTrue("FFmpeg do app", Ffmpeg.disponivel(contexto))
        val pasta = File(contexto.cacheDir, "teste-animada").apply { deleteRecursively(); mkdirs() }
        val renderizador = Renderizador(contexto)
        val crus = Producao.QuadrosCrus(File(pasta, "desenhados.argb"), porSegundo = 12)
        crus.use {
            repeat(24) { indice ->
                val fonte = Bitmap.createBitmap(600, 600, Bitmap.Config.ARGB_8888).apply {
                    Canvas(this).drawCircle(100f + indice * 16f, 300f, 90f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.MAGENTA })
                }
                crus.gravar(renderizador.desenhar(fonte, null, Edicao(texto = "oi", contorno = true)))
            }
        }
        val avancos = mutableListOf<Double>()
        val webp = Producao.animada(contexto, crus) { avancos += it }.webp
        assertTrue("o andamento nunca volta", avancos.zipWithNext().all { (antes, depois) -> depois >= antes })
        pasta.deleteRecursively()
        assertTrue("${webp.size} bytes", webp.size in 1..Regras.ANIMADA_MAX_BYTES)
        // RIFF....WEBPVP8X com o bit de animação ligado.
        assertEquals("RIFF", String(webp.copyOfRange(0, 4)))
        assertEquals("WEBP", String(webp.copyOfRange(8, 12)))
        assertEquals("VP8X", String(webp.copyOfRange(12, 16)))
        assertTrue("animada", webp[20].toInt() and 0x02 != 0)
        assertTrue(Producao.descrever(webp), Producao.temImagem(webp))
        val info = WebpAnimado.ler(webp)
        assertTrue(info.quadros.size > 1)
        assertTrue(info.quadros.all { it.duracaoMs >= 8 })
        assertTrue(info.duracaoMs <= 2_000)
        var pacote = pacotes.criar("Animado", animado = true).also { criados += it }
        val tom = tomDeTeste(contexto.cacheDir)
        val opus = try {
            SomDoEditor(contexto).exportar(tom, SomDaFigurinha(SomDaFigurinha.Origem.GALERIA, tom.name, duracao = 10.0))
        } finally { tom.delete() }
        pacote = pacotes.adicionar(pacote, webp, listOf("🎉"), opus)
        repeat(2) { pacote = pacotes.adicionar(pacote, webp, listOf("🎉")) }
        val base = "content://" + ProvedorDeFigurinhas.autoridade(contexto.packageName)
        contexto.contentResolver.query(Uri.parse("$base/stickers/${pacote.id}"), null, null, null, null)!!.use { cursor ->
            val coluna = cursor.getColumnIndexOrThrow("sticker_sound_file_name")
            assertTrue(cursor.moveToFirst())
            assertEquals("01.opus", cursor.getString(coluna))
            assertTrue(cursor.moveToNext() && cursor.isNull(coluna))
            assertTrue(cursor.moveToNext() && cursor.isNull(coluna))
        }
        val som = pacotes.arquivo(pacote, "01.opus")
        som.writeBytes(opus.copyOf(opus.size - 1))
        assertTrue(runCatching { pacotes.prepararParaWhatsApp(pacote) }.isFailure)
        som.writeBytes(opus)

        // Simula pacotes existentes no celular: cada quadro com 500 ms passa de 10 s.
        val antiga = webp.copyOf()
        info.quadros.forEach { quadro ->
            repeat(3) { k -> antiga[quadro.posicaoDoTempo + k] = (500 ushr (8 * k)).toByte() }
        }
        assertTrue(WebpAnimado.ler(antiga).duracaoMs > 10_000)
        pacote.figurinhas.forEach { pacotes.arquivo(pacote, it.arquivo).writeBytes(antiga) }
        val atualizado = pacotes.prepararParaWhatsApp(pacote)
        assertEquals(pacote.id, atualizado.id)
        assertEquals(pacote.figurinhas, atualizado.figurinhas)
        assertEquals(pacote.versao + 1, atualizado.versao)
        assertEquals(atualizado, pacotes.ler(pacote.id))
        assertEquals(atualizado, pacotes.prepararParaWhatsApp(atualizado))
        val autoridade = ProvedorDeFigurinhas.autoridade(contexto.packageName)
        atualizado.figurinhas.forEach { figurinha ->
            val uri = Uri.parse("content://$autoridade/stickers_asset/${pacote.id}/${figurinha.arquivo}")
            val lida = contexto.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
            assertEquals(10_000L, WebpAnimado.ler(lida).duracaoMs)
            // Além do cabeçalho, o decodificador real precisa conseguir abrir a animação.
            val desenho = ImageDecoder.decodeDrawable(ImageDecoder.createSource(contexto.contentResolver, uri))
            assertTrue(desenho is AnimatedImageDrawable)
            assertEquals(512, desenho.intrinsicWidth)
            assertEquals(512, desenho.intrinsicHeight)
        }
    }

    @Test fun animadaVaziaViraErro() = runBlocking {
        assumeTrue("FFmpeg do app", Ffmpeg.disponivel(contexto))
        val pasta = File(contexto.cacheDir, "teste-vazia").apply { deleteRecursively(); mkdirs() }
        val crus = Producao.QuadrosCrus(File(pasta, "desenhados.argb"), porSegundo = 10)
        val vazio = Bitmap.createBitmap(Regras.LADO, Regras.LADO, Bitmap.Config.ARGB_8888)
        crus.use { repeat(10) { crus.gravar(vazio) } }
        val erro = runCatching { Producao.animada(contexto, crus) }.exceptionOrNull()
        pasta.deleteRecursively()
        assertTrue("$erro", erro is ErroDeConversao)
    }
}
