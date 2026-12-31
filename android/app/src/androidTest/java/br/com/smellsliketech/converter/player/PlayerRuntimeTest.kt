package br.com.smellsliketech.converter.player

import android.app.Notification
import android.app.NotificationManager
import android.app.Instrumentation
import android.content.ComponentName
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Rect
import android.media.MediaPlayer
import android.media.session.MediaController
import android.media.session.MediaSession
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.SystemClock
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.lifecycle.Lifecycle
import br.com.smellsliketech.converter.R
import androidx.test.core.app.ActivityScenario
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import br.com.smellsliketech.converter.MainActivity
import br.com.smellsliketech.converter.player.PlayerFixtureProvider.wave
import br.com.smellsliketech.converter.traduz
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlayerRuntimeTest {
    @Test fun visualizaPacotesDeDocumentosPeloRust() {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        fun texto(nome: String) = assets.open(nome).use { PlayerNative.documentPreview(it.readBytes()) }
        assertEquals("Olá, texto local!\nSegunda linha.", texto("texto.docx"))
        assertEquals("Dados locais\n\nPopulação\t\t42", texto("planilha.xlsx"))
        assertEquals("Primeiro slide\n\nConclusão", texto("slides.pptx"))
        assertEquals("Documento aberto\n\nParágrafo com acentos.", texto("aberto.odt"))
        assertEquals("Planilha aberta\n\nTotal\t42", texto("aberto.ods"))
        assertEquals("Apresentação aberta", texto("aberto.odp"))
        assertEquals("Começo do livro\n\nCapítulo local.\n\nFim do livro", texto("livro.epub"))
        assertEquals("Olá!\n😀\t世 Local.", texto("texto.rtf"))
        for (arquivo in listOf("dados.zip", "limite.docx", "entidade.docx", "fora.epub", "truncado.rtf"))
            assertEquals(null, texto(arquivo))
        val cp1252 = byteArrayOf(0x50, 0x72, 0x65, 0xe7.toByte(), 0x6f, 0x20, 0x80.toByte(), 0x0d, 0x0a)
        assertEquals("Preço €\r\n", PlayerNative.legacyDecode(1, cp1252))
        assertArrayEquals(cp1252, PlayerNative.legacyEncode(1, "Preço €\r\n"))
        assertEquals("€", PlayerNative.legacyDecode(3, byteArrayOf(0xa4.toByte())))
        assertEquals(null, PlayerNative.legacyDecode(1, byteArrayOf(0x41, 0x81.toByte())))
        assertEquals(null, PlayerNative.legacyEncode(2, "€"))
        val legado = DocumentoDeTextoDoPlayer.abrirLegado(cp1252, 1)
        assertEquals("Preço €\n", legado.texto)
        assertArrayEquals(byteArrayOf(0x50, 0x72, 0x65, 0xe7.toByte(), 0x6f, 0x20, 0x80.toByte(), 0x20, 0x8c.toByte(), 0x0d, 0x0a), legado.copia("Preço € Œ\n"))
    }

    @Test fun abrePlayerPelaTelaInicial() {
        val inst = InstrumentationRegistry.getInstrumentation()
        ActivityScenario.launch(MainActivity::class.java).use {
            tocar(inst, "SLT Player")
            esperar {
                val tela = raiz(inst) ?: return@esperar false
                nos(tela).any { it.isVisibleToUser && nome(it) == traduz("Abrir arquivo") }
            }
        }
    }

    @Test fun playerComecaVazioEReabrePelaListaDeRecentes() {
        assumeTrue(Build.VERSION.SDK_INT >= 29)
        val inst = InstrumentationRegistry.getInstrumentation()
        val contexto = inst.targetContext
        val resolver = contexto.contentResolver
        RecentesDoPlayer.de(contexto).limpar()
        val nome = "slt-recente-${SystemClock.elapsedRealtime()}.txt"
        val uri = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, nome)
            put(MediaStore.Downloads.MIME_TYPE, "text/plain")
        }))
        try {
            requireNotNull(resolver.openOutputStream(uri)).use { it.write("conteúdo recente\n".toByteArray()) }
            val abrir = Intent(contexto, MainActivity::class.java).setAction(Intent.ACTION_VIEW)
                .setDataAndType(uri, "text/plain").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            val textos = { raiz(inst)?.let { r -> nos(r).filter { it.isVisibleToUser }.mapNotNull { (it.text ?: it.contentDescription)?.toString() }.toList() }.orEmpty() }
            ActivityScenario.launch<MainActivity>(abrir).use {
                // Abre em tela cheia, com o texto selecionável.
                esperar { textos().any { it == "conteúdo recente\n" } }
                tocar(inst, traduz("Voltar"))
                tocar(inst, "SLT Player")
                // Pela tela inicial o Player não reabre o último arquivo: mostra a lista.
                esperar { textos().contains(traduz("Abertos recentemente")) && textos().contains(nome) }
                assertTrue(textos().none { it == "conteúdo recente\n" })
                tocar(inst, nome)
                esperar { textos().any { it == "conteúdo recente\n" } }
                tocar(inst, traduz("Voltar"))
                tocar(inst, "SLT Player")
                tocar(inst, traduz("Limpar lista"))
                esperar { textos().contains(traduz("Abertos recentemente")) && textos().none { it == nome } }
                assertTrue(RecentesDoPlayer.de(contexto).listar().isEmpty())
            }
        } finally {
            resolver.delete(uri, null, null)
            RecentesDoPlayer.de(contexto).limpar()
        }
    }

    @Test fun abrirComOutroAppUsaOPlayerAvulso() {
        assumeTrue(Build.VERSION.SDK_INT >= 29)
        val inst = InstrumentationRegistry.getInstrumentation()
        val contexto = inst.targetContext
        val resolver = contexto.contentResolver
        val nome = "slt-avulso-${SystemClock.elapsedRealtime()}.txt"
        val uri = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, nome)
            put(MediaStore.Downloads.MIME_TYPE, "text/plain")
        }))
        try {
            requireNotNull(resolver.openOutputStream(uri)).use { it.write("aberto por fora\n".toByteArray()) }
            // "Abrir com": o pedido implícito chega à PlayerActivity, não à tela inicial.
            val implicito = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "text/plain").setPackage(contexto.packageName)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            val destino = requireNotNull(contexto.packageManager.resolveActivity(implicito, 0)).activityInfo
            // O "Abrir com" chega por um apelido por tipo (Música, Vídeo, Imagem, Documento) que aponta à PlayerActivity.
            assertEquals(PlayerActivity::class.java.name, destino.targetActivity ?: destino.name)
            assertEquals("${contexto.packageName}.player", destino.taskAffinity)
            val textos = { raiz(inst)?.let { r -> nos(r).filter { it.isVisibleToUser }.mapNotNull { (it.text ?: it.contentDescription)?.toString() }.toList() }.orEmpty() }
            ActivityScenario.launch<PlayerActivity>(Intent(implicito).setClassName(contexto, PlayerActivity::class.java.name)).use { cenario ->
                esperar { textos().any { it == "aberto por fora\n" } }
                // A tela inicial do Converter não foi montada.
                assertTrue(textos().none { it == traduz("O que você quer fazer?") })
                tocar(inst, traduz("Sair da tela cheia"))
                tocar(inst, traduz("Voltar"))
                esperar { cenario.state == androidx.lifecycle.Lifecycle.State.DESTROYED }
            }
        } finally {
            resolver.delete(uri, null, null)
            RecentesDoPlayer.de(contexto).limpar()
        }
    }

    @Test fun abreArquivoPeloBotaoDoPlayer() {
        assumeTrue(Build.VERSION.SDK_INT >= 29)
        val inst = InstrumentationRegistry.getInstrumentation()
        val resolver = inst.targetContext.contentResolver
        val uri = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, "slt-seletor.txt")
            put(MediaStore.Downloads.MIME_TYPE, "text/plain")
        }))
        val filtro = IntentFilter(Intent.ACTION_OPEN_DOCUMENT, "*/*").apply { addCategory(Intent.CATEGORY_OPENABLE) }
        val monitor = inst.addMonitor(filtro, Instrumentation.ActivityResult(android.app.Activity.RESULT_OK,
            Intent().setData(uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)), true)
        try {
            val texto = "Seleção pelo botão do Player"
            requireNotNull(resolver.openOutputStream(uri)).use { it.write(texto.toByteArray()) }
            ActivityScenario.launch(MainActivity::class.java).use {
                tocar(inst, "SLT Player")
                tocar(inst, "Abrir arquivo")
                tocar(inst, "Sair da tela cheia")
                esperar {
                    val tela = raiz(inst) ?: return@esperar false
                    nos(tela).any { it.isEditable && it.text?.toString() == texto }
                }
                assertEquals(1, monitor.hits)
            }
        } finally {
            inst.removeMonitor(monitor)
            resolver.delete(uri, null, null)
        }
    }

    @Test fun abreDocumentoRecebidoPeloMenuDoAndroid() {
        assumeTrue(Build.VERSION.SDK_INT >= 29)
        val instrumentacao = InstrumentationRegistry.getInstrumentation()
        val contexto = instrumentacao.targetContext
        val resolver = contexto.contentResolver
        val mime = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        val uri = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, "slt-player-teste.docx")
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }))
        try {
            instrumentacao.context.assets.open("texto.docx").use { origem ->
                requireNotNull(resolver.openOutputStream(uri)).use { destino -> origem.copyTo(destino) }
            }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            val esperada = "Olá, texto local!\nSegunda linha."
            assertEquals(esperada, runBlocking { textoDoDocumento(contexto, uri) })
            val abrir = Intent(Intent.ACTION_VIEW).setPackage(contexto.packageName).setDataAndType(uri, mime)
                .addCategory(Intent.CATEGORY_DEFAULT).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            // "Abrir com" vai ao Player avulso, numa tarefa própria.
            val resolvida = requireNotNull(contexto.packageManager.resolveActivity(abrir, 0)).activityInfo
            assertEquals(PlayerActivity::class.java.name, resolvida.targetActivity ?: resolvida.name)
            ActivityScenario.launch<PlayerActivity>(Intent(abrir).setClassName(contexto, PlayerActivity::class.java.name)).use {
                try {
                    esperar {
                        val raiz = raiz(instrumentacao) ?: return@esperar false
                        if (nos(raiz).any { it.isVisibleToUser && it.text?.toString() == esperada }) return@esperar true
                        nos(raiz).firstOrNull { it.isScrollable }?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                        false
                    }
                } catch (erro: AssertionError) {
                    val tela = raiz(instrumentacao)?.let { raiz ->
                        nos(raiz).mapNotNull { it.text }.joinToString(" | ")
                    }
                    throw AssertionError("A prévia do DOCX não ficou visível. Textos na janela: $tela", erro)
                }
            }
        } finally { resolver.delete(uri, null, null) }
    }

    @Test fun entraEmPictureInPictureComVideoLocal() {
        assumeTrue(Build.VERSION.SDK_INT >= 29)
        val instrumentacao = InstrumentationRegistry.getInstrumentation()
        val contexto = instrumentacao.targetContext
        assumeTrue(contexto.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE))
        val resolver = contexto.contentResolver
        val mime = "video/webm"
        val uri = requireNotNull(resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "slt-player-pip.webm")
            put(MediaStore.Video.Media.MIME_TYPE, mime)
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }))
        try {
            instrumentacao.context.assets.open("two-audio-tracks.webm").use { origem ->
                requireNotNull(resolver.openOutputStream(uri)).use { destino -> origem.copyTo(destino) }
            }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
            val abrir = Intent(contexto, MainActivity::class.java).setAction(Intent.ACTION_VIEW)
                .setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            ActivityScenario.launch<MainActivity>(abrir).use { cenario ->
                tocar(instrumentacao, traduz("Reproduzir"))
                tocar(instrumentacao, traduz("Janela flutuante"))
                esperar {
                    var emPip = false
                    cenario.onActivity { emPip = it.isInPictureInPictureMode }
                    emPip
                }
            }
        } finally { resolver.delete(uri, null, null) }
    }

    @Test fun encontraPaginasNoPdfComLeituraLocal() = runBlocking {
        val contexto = InstrumentationRegistry.getInstrumentation().targetContext
        val arquivo = File.createTempFile("slt-busca-pdf-", ".pdf", contexto.cacheDir)
        try {
            PDFBoxResourceLoader.init(contexto)
            PDDocument().use { pdf ->
                for (linha in listOf("Primeira", "Ensaio  do Player", "ENSAIO DO PLAYER")) {
                    val pagina = PDPage()
                    pdf.addPage(pagina)
                    PDPageContentStream(pdf, pagina).use { conteudo ->
                        conteudo.beginText()
                        conteudo.setFont(PDType1Font.HELVETICA, 14f)
                        conteudo.newLineAtOffset(64f, 600f)
                        conteudo.showText(linha)
                        conteudo.endText()
                    }
                }
                pdf.save(arquivo)
            }
            assertEquals(listOf(2, 3), buscarNoPdf(contexto, Uri.fromFile(arquivo), "ensaio do player"))
            assertEquals(emptyList<Int>(), buscarNoPdf(contexto, Uri.fromFile(arquivo), "outro termo"))
        } finally { arquivo.delete() }
    }

    @Test fun classificaConteudoPeloMesmoNucleoRust() {
        assertEquals(0x101, PlayerNative.probe(wave(2), true))
        assertEquals(0x305, PlayerNative.probe(byteArrayOf(0xff.toByte(), 0x0a), false))
        assertEquals(0, PlayerNative.probe(ByteArray(65537), true))
    }

    @Test fun decodificaUriLocalSemAbrirAtividade() {
        assumeTrue(Build.VERSION.SDK_INT >= 29)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val resolver = context.contentResolver
        val uri = requireNotNull(resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, "SLT-Player-fixture.wav")
            put(MediaStore.Audio.Media.MIME_TYPE, "audio/wav")
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }))
        val prepared = CountDownLatch(1)
        var engine: MediaPlayer? = null
        try {
            requireNotNull(resolver.openOutputStream(uri)).use { it.write(wave(2)) }
            instrumentation.runOnMainSync {
                engine = MediaPlayer().also { media ->
                    media.setDataSource(context, uri)
                    media.setVolume(0f, 0f)
                    media.setOnPreparedListener { prepared.countDown() }
                    media.prepareAsync()
                }
            }
            assertTrue(prepared.await(10, TimeUnit.SECONDS))
            instrumentation.runOnMainSync {
                assertEquals(2000, engine!!.duration)
                engine!!.start()
            }
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            var played = false
            while (!played && System.nanoTime() < deadline) {
                instrumentation.runOnMainSync { played = engine!!.currentPosition > 60 }
                if (!played) Thread.sleep(40)
            }
            assertTrue(played)
        } finally {
            instrumentation.runOnMainSync { engine?.release() }
            resolver.delete(uri, null, null)
        }
    }

    private fun fotografarNotificacao() {
        val i = InstrumentationRegistry.getInstrumentation()
        fun shell(comando: String) = android.os.ParcelFileDescriptor.AutoCloseInputStream(i.uiAutomation.executeShellCommand(comando)).use { it.readBytes() }
        shell("cmd statusbar expand-notifications")
        // A capa entra no cartão depois, com uma transição do próprio sistema.
        for (vez in 1..2) {
            Thread.sleep(if (vez == 1) 2500 else 5000)
            i.uiAutomation.takeScreenshot()?.let { b ->
                java.io.File(i.targetContext.getExternalFilesDir(null), "notificacao-do-player-$vez.png").outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            }
        }
        shell("cmd statusbar collapse")
        Thread.sleep(800)
    }

    @Test fun sessaoControlaAudioDepoisQueAtividadeSaiDaTela() {
        assumeTrue(Build.VERSION.SDK_INT >= 33)
        val contexto = InstrumentationRegistry.getInstrumentation().targetContext
        val resolver = contexto.contentResolver
        val uri = requireNotNull(resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, "SLT-Player-background.wav")
            put(MediaStore.Audio.Media.MIME_TYPE, "audio/wav")
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }))
        val conectou = CountDownLatch(1)
        lateinit var servico: ServicoDoPlayer
        val conexao = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                servico = (binder as ServicoDoPlayer.Ligacao).servico
                servico.abrir(Fonte(uri, "SLT-Player-background.wav", 0x101))
                conectou.countDown()
            }
            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        try {
            requireNotNull(resolver.openOutputStream(uri)).use { it.write(wave(40)) }
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                assertTrue(contexto.bindService(Intent(contexto, ServicoDoPlayer::class.java), conexao, Context.BIND_AUTO_CREATE))
                try {
                    assertTrue(conectou.await(10, TimeUnit.SECONDS))
                    esperar { servico.estado.value.pronto }
                    activity.onActivity { servico.reproduzir() }
                    esperar { servico.estado.value.tocando && servico.estado.value.posicao > 50 }
                    val notificacoes = contexto.getSystemService(NotificationManager::class.java)
                    val notificacao = notificacoes.activeNotifications.first { it.notification.channelId == "slt-player-media" }
                    // O guaxinim do Player, e não as setas genéricas do sistema.
                    assertEquals(R.drawable.ic_slt_player, notificacao.notification.smallIcon.resId)
                    assertTrue(notificacao.notification.getLargeIcon() != null)
                    fotografarNotificacao()
                    val token = requireNotNull(notificacao.notification.extras.getParcelable(Notification.EXTRA_MEDIA_SESSION, MediaSession.Token::class.java))
                    val controller = MediaController(contexto, token)
                    assertEquals("SLT-Player-background.wav", controller.metadata?.description?.title?.toString())
                    activity.onActivity { servico.ajustar(velocidade = .5f, modo = ModoDeTonalidade.ACOMPANHAR) }
                    esperar { servico.estado.value.modoDeTonalidade == ModoDeTonalidade.ACOMPANHAR &&
                        controller.playbackState?.playbackSpeed == .5f }
                    activity.onActivity { servico.ajustar(velocidade = 1f, semitons = 7f, modo = ModoDeTonalidade.INDEPENDENTE) }
                    esperar { servico.estado.value.modoDeTonalidade == ModoDeTonalidade.INDEPENDENTE &&
                        servico.estado.value.semitons == 7f && controller.playbackState?.playbackSpeed == 1f }
                    val posicao = servico.estado.value.posicao
                    activity.moveToState(Lifecycle.State.CREATED)
                    esperar { servico.estado.value.posicao > posicao + 100 }
                    controller.transportControls.pause()
                    esperar { !servico.estado.value.tocando }
                    controller.transportControls.seekTo(4000)
                    esperar { servico.estado.value.posicao in 3900..4100 }
                    controller.transportControls.stop()
                    esperar { notificacoes.activeNotifications.none { it.notification.channelId == "slt-player-media" } }
                } finally { contexto.unbindService(conexao) }
            }
        } finally { resolver.delete(uri, null, null) }
    }

    @Test fun preparaETocaUmPipeNaoPosicionavel() {
        val instrumentacao = InstrumentationRegistry.getInstrumentation()
        val contexto = instrumentacao.targetContext
        val provider = "content://${instrumentacao.context.packageName}.player-fixture"
        val uri = Uri.parse("$provider/wave")
        val esperando = Uri.parse("$provider/waiting")
        val cache = File(contexto.cacheDir, "slt-player-sources")
        val conectou = CountDownLatch(1)
        lateinit var servico: ServicoDoPlayer
        val conexao = object : ServiceConnection {
            override fun onServiceConnected(nome: ComponentName, binder: IBinder) {
                servico = (binder as ServicoDoPlayer.Ligacao).servico
                servico.abrir(Fonte(esperando, "waiting.wav", 0x101))
                conectou.countDown()
            }
            override fun onServiceDisconnected(nome: ComponentName) = Unit
        }
        ActivityScenario.launch(MainActivity::class.java).use { activity ->
            assertTrue(contexto.bindService(Intent(contexto, ServicoDoPlayer::class.java), conexao, Context.BIND_AUTO_CREATE))
            try {
                assertTrue(conectou.await(10, TimeUnit.SECONDS))
                esperar { servico.estado.value.carregando && cache.listFiles().orEmpty().isNotEmpty() }
                activity.onActivity { servico.abrir(Fonte(uri, "pipe.wav", 0x101)) }
                esperar { servico.estado.value.pronto && servico.estado.value.uri == uri }
                assertEquals(6000, servico.estado.value.duracao)
                esperar { cache.listFiles().orEmpty().isEmpty() }
                activity.onActivity {
                    servico.buscar(750)
                    servico.buscar(2200)
                    servico.buscar(3000)
                    servico.reproduzir()
                }
                esperar { servico.estado.value.tocando && servico.estado.value.posicao > 3100 }
                activity.onActivity { servico.fechar() }
                esperar { servico.estado.value.uri == null }
            } finally { contexto.unbindService(conexao) }
        }
    }

    @Test fun encaminhaFotoOriginalParaOEditor() {
        assumeTrue(Build.VERSION.SDK_INT >= 29)
        val instrumentacao = InstrumentationRegistry.getInstrumentation()
        val contexto = instrumentacao.targetContext
        val resolver = contexto.contentResolver
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "slt-player-handoff.png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }))
        try {
            val foto = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
            try {
                foto.eraseColor(0xffed6000.toInt())
                requireNotNull(resolver.openOutputStream(uri)).use { assertTrue(foto.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally { foto.recycle() }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            val abrir = Intent(contexto, MainActivity::class.java).setAction(Intent.ACTION_VIEW)
                .setDataAndType(uri, "image/png").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            ActivityScenario.launch<MainActivity>(abrir).use {
                tocar(instrumentacao, traduz("Sair da tela cheia"))
                tocar(instrumentacao, traduz("Editar imagem"))
                tocar(instrumentacao, traduz("Adicionar arquivo do SLT Player"))
                try {
                    esperar {
                        val raiz = raiz(instrumentacao) ?: return@esperar false
                        nos(raiz).any { nome(it) == traduz("Salvar") }
                    }
                } catch (erro: AssertionError) {
                    val tela = raiz(instrumentacao)?.let { raiz ->
                        nos(raiz).mapNotNull { it.text }.joinToString(" | ")
                    }
                    throw AssertionError("O Editor de Imagem não exibiu Salvar. Textos na janela: $tela", erro)
                }
            }
        } finally { resolver.delete(uri, null, null) }
    }

    /** Estúdio de imagem: recorte em retângulo e em círculo na tela, fundo da própria foto e tamanho 9:16. */
    @Test fun composicaoRecortaNaTelaEMudaOTamanho() {
        assumeTrue(Build.VERSION.SDK_INT >= 29)
        val instrumentacao = InstrumentationRegistry.getInstrumentation()
        val contexto = instrumentacao.targetContext
        val resolver = contexto.contentResolver
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "slt-composicao.png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }))
        fun agora(w: Int, h: Int) = esperar {
            val raiz = raiz(instrumentacao) ?: return@esperar false
            val esperado = traduz("Prévia da composição, {0} × {1} px", "$w", "$h")
            nos(raiz).any { it.contentDescription?.toString() == esperado }
        }
        try {
            val foto = Bitmap.createBitmap(400, 300, Bitmap.Config.ARGB_8888)
            try {
                foto.eraseColor(0xff2a7fd4.toInt())
                requireNotNull(resolver.openOutputStream(uri)).use { assertTrue(foto.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally { foto.recycle() }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            val abrir = Intent(contexto, MainActivity::class.java).setAction(Intent.ACTION_VIEW)
                .setDataAndType(uri, "image/png").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            ActivityScenario.launch<MainActivity>(abrir).use {
                tocar(instrumentacao, traduz("Sair da tela cheia"))
                tocar(instrumentacao, traduz("Editar imagem"))
                tocar(instrumentacao, traduz("Adicionar arquivo do SLT Player"))
                tocar(instrumentacao, traduz("Composição"))
                agora(400, 300)
                // Retângulo 1:1: a maior área quadrada com folga de 10% (270 × 270).
                tocar(instrumentacao, traduz("Recortar em retângulo"))
                tocar(instrumentacao, "1:1")
                tocar(instrumentacao, traduz("Aplicar recorte"))
                agora(270, 270)
                // Círculo perfeito (90% do quadrado, 243 px a partir de 13,5): as bordas vão para fora, 244 × 244.
                tocar(instrumentacao, traduz("Recortar em círculo"))
                tocar(instrumentacao, traduz("Aplicar recorte"))
                agora(244, 244)
                tocar(instrumentacao, traduz("A própria foto"))
                esperar {
                    val raiz = raiz(instrumentacao) ?: return@esperar false
                    nos(raiz).any { it.text?.toString() == traduz("Negativa") }.also { if (!it) rolar(raiz) }
                }
                tocar(instrumentacao, traduz("Negativa"))
                tocar(instrumentacao, "9:16")
                agora(244, 434)
                runCatching {
                    val destino = File(requireNotNull(contexto.getExternalFilesDir(null)), "composicao.png")
                    instrumentacao.uiAutomation.takeScreenshot()?.let { imagem -> destino.outputStream().use { imagem.compress(Bitmap.CompressFormat.PNG, 100, it) } }
                }
            }
        } finally { resolver.delete(uri, null, null) }
    }

    @Test fun recuperaRascunhoDeTextoDepoisQueOAppFecha() {
        assumeTrue(Build.VERSION.SDK_INT >= 29)
        val instrumentacao = InstrumentationRegistry.getInstrumentation()
        val contexto = instrumentacao.targetContext
        val resolver = contexto.contentResolver
        val pasta = File(contexto.filesDir, "player/rascunhos")
        pasta.deleteRecursively()
        val original = "linha original\n".toByteArray()
        val uri = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, "slt-player-rascunho.txt")
            put(MediaStore.Downloads.MIME_TYPE, "text/plain")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }))
        try {
            requireNotNull(resolver.openOutputStream(uri)).use { it.write(original) }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            val abrir = Intent(contexto, MainActivity::class.java).setAction(Intent.ACTION_VIEW)
                .setDataAndType(uri, "text/plain").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            val editor = {
                val raiz = raiz(instrumentacao)
                raiz?.let { nos(it).firstOrNull { no -> no.isEditable } }
            }
            ActivityScenario.launch<MainActivity>(abrir).use {
                tocar(instrumentacao, traduz("Sair da tela cheia"))
                esperar { editor()?.text?.toString() == "linha original\n" }
                val argumentos = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "rascunho não salvo\n")
                }
                esperar { editor()?.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, argumentos) == true }
                esperar { pasta.listFiles { f -> f.name.endsWith(".rascunho") }?.size == 1 }
            }
            ActivityScenario.launch<MainActivity>(abrir).use {
                tocar(instrumentacao, traduz("Sair da tela cheia"))
                esperar { editor()?.text?.toString() == "linha original\n" }
                tocar(instrumentacao, traduz("Restaurar rascunho"))
                esperar { editor()?.text?.toString() == "rascunho não salvo\n" }
            }
            assertArrayEquals(original, requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
        } finally {
            resolver.delete(uri, null, null)
            pasta.deleteRecursively()
        }
    }

    @Test fun ferramentasDoEditorPeloNucleoNativo() {
        val ferramentas = FerramentasDeTexto()
        assertEquals(listOf(3 until 7, 8 until 12, 13 until 17),
            ferramentas.buscar("😀 Café\ncafé CAFÉ", "café", FerramentasDeTexto.IGNORAR_CAIXA).trechos)
        assertEquals(FerramentasDeTexto.PADRAO_INVALIDO, ferramentas.buscar("a", "(?=a)", FerramentasDeTexto.REGEX).estado)
        val inicio = SystemClock.elapsedRealtime()
        assertTrue(ferramentas.buscar("a".repeat(100_000) + "!", "(a+)+$", FerramentasDeTexto.REGEX).trechos.isEmpty())
        assertTrue(SystemClock.elapsedRealtime() - inicio < 5000)
        assertEquals(FerramentasDeTexto.Substituicao(0, 1, "a1 <2> a3"),
            ferramentas.substituir("a1 a2 a3", "a(\\d)", "<$1>", FerramentasDeTexto.REGEX, somente = 1))
        assertEquals(FerramentasDeTexto.Contagem(2, 3, 12, 13), ferramentas.contar("um dois\ntrês"))
        assertEquals(5 to 3, ferramentas.linha("😀\nb\nc", 3))
        assertEquals(FerramentasDeTexto.Json(3, null, 2, 3), ferramentas.json("{\"a\":\n  tru}", 2))
        assertEquals(0 to "@@ -1,3 +1,3 @@\n a\n-b\n+B\n c\n", ferramentas.diferencas("a\nb\nc", "a\nB\nc"))
        val (estadoRealce, trechos) = ferramentas.realcar("{\"a\": 1}", FerramentasDeTexto.L_JSON)
        assertEquals(FerramentasDeTexto.OK, estadoRealce)
        assertTrue(trechos.any { it.inicio == 1 && it.fim == 4 && it.tipo == 5 })
        assertTrue(trechos.any { it.inicio == 6 && it.fim == 7 && it.tipo == 3 })
        val (_, blocos) = ferramentas.markdown("# Olá\n\n**b** <script>x</script> [l](javascript:alert(1))\n")
        assertEquals(FerramentasDeTexto.B_TITULO, blocos[0].tipo)
        assertEquals("Olá", blocos[0].trechos.joinToString("") { it.texto })
        assertTrue(blocos[1].trechos.joinToString("") { it.texto }.contains("<script>x</script>"))
        val (_, janela) = ferramentas.csv("a;b\n1;\"x;y\"\n", 0, 0, 100)
        assertEquals(listOf(listOf("a", "b"), listOf("1", "x;y")), janela!!.linhas)
        assertEquals(';'.code, janela.separador)
        assertEquals(FerramentasDeTexto.OK to "a;b\n1;\"2;3\"\n", ferramentas.definirCelula("a;b\n1;\"x;y\"\n", ';'.code, 1, 1, "2;3"))
        assertEquals(FerramentasDeTexto.FORA_DO_INTERVALO, ferramentas.definirCelula("a\n", ','.code, 5, 0, "x").first)
        val sjis = byteArrayOf(0x93.toByte(), 0xfa.toByte(), 0x96.toByte(), 0x7b.toByte())
        assertEquals(FerramentasDeTexto.Decodificado("日本", true), ferramentas.decodificar(sjis, 10))
        assertArrayEquals(sjis, ferramentas.codificar("日本", 10))
        assertEquals(null, ferramentas.codificar("😀", 10))
        val documento = DocumentoDeTextoDoPlayer.abrirLegado("Привет".toByteArray(charset("KOI8-R")), 17)
        assertEquals("Привет", documento.texto)
        assertTrue(documento.exato)
    }

    @Test fun editorMostraTabelaPreviaESalvaNoOriginal() {
        assumeTrue(Build.VERSION.SDK_INT >= 30)
        val instrumentacao = InstrumentationRegistry.getInstrumentation()
        val contexto = instrumentacao.targetContext
        contexto.getSharedPreferences("player-editor", android.content.Context.MODE_PRIVATE).edit().putBoolean("numeros", false).commit()
        val resolver = contexto.contentResolver
        val original = "nome,valor\nAção,1\n".toByteArray()
        val uri = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, "slt-player-tabela.csv")
            put(MediaStore.Downloads.MIME_TYPE, "text/csv")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }))
        try {
            requireNotNull(resolver.openOutputStream(uri)).use { it.write(original) }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            val abrir = Intent(contexto, MainActivity::class.java).setAction(Intent.ACTION_VIEW)
                .setDataAndType(uri, "text/csv").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            val texto = { campo(instrumentacao, traduz("Texto"))?.text?.toString() }
            val visivel = { trecho: String ->
                esperar {
                    raiz(instrumentacao)?.let { raiz ->
                        nos(raiz).any { it.text?.contains(trecho) == true || it.contentDescription?.contains(trecho) == true }
                            .also { if (!it) rolar(raiz) }
                    } == true
                }
            }
            ActivityScenario.launch<MainActivity>(abrir).use {
                tocar(instrumentacao, traduz("Sair da tela cheia"))
                esperar { texto() == String(original) }
                tocar(instrumentacao, traduz("Tabela"))
                visivel(traduz("Linha {0}, coluna {1}").replace("{0}", "2").replace("{1}", "1"))
                visivel("Ação")
                tocar(instrumentacao, traduz("Texto"))
                esperar {
                    campo(instrumentacao, traduz("Texto"))?.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,
                        Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "nome,valor\nAção,2\n") }) == true
                }
                esperar { texto() == "nome,valor\nAção,2\n" }
                tocar(instrumentacao, traduz("Salvar no original"))
                visivel(traduz("Revisar alterações antes de salvar"))
                tocar(instrumentacao, traduz("Confirmar e salvar"))
                esperar { requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }.contentEquals("nome,valor\nAção,2\n".toByteArray()) }
                visivel(traduz("Arquivo salvo"))
            }
        } finally {
            resolver.delete(uri, null, null)
            File(contexto.filesDir, "player/rascunhos").deleteRecursively()
        }
    }

    @Test fun editorFormataSubstituiDesfazERevisaAntesDeSalvar() {
        assumeTrue(Build.VERSION.SDK_INT >= 30)
        val instrumentacao = InstrumentationRegistry.getInstrumentation()
        val contexto = instrumentacao.targetContext
        contexto.getSharedPreferences("player-editor", android.content.Context.MODE_PRIVATE).edit().putBoolean("numeros", false).commit()
        val resolver = contexto.contentResolver
        val pasta = File(contexto.filesDir, "player/rascunhos")
        val original = "{\"nome\":\"Ação\",\"itens\":[1,2]}\n".toByteArray()
        val formatado = "{\n  \"nome\": \"Ação\",\n  \"itens\": [\n    1,\n    2\n  ]\n}"
        val uri = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, "slt-player-dados.json")
            put(MediaStore.Downloads.MIME_TYPE, "application/json")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }))
        try {
            requireNotNull(resolver.openOutputStream(uri)).use { it.write(original) }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            val abrir = Intent(contexto, MainActivity::class.java).setAction(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/json").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            val texto = { campo(instrumentacao, traduz("Texto"))?.text?.toString() }
            val escrever = { rotulo: String, valor: String ->
                esperar {
                    campo(instrumentacao, rotulo)?.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,
                        Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, valor) }) == true
                }
            }
            val visivel = { trecho: String ->
                esperar {
                    raiz(instrumentacao)?.let { raiz -> nos(raiz).any { it.text?.contains(trecho) == true }.also { if (!it) rolar(raiz) } } == true
                }
            }
            ActivityScenario.launch<MainActivity>(abrir).use {
                tocar(instrumentacao, traduz("Sair da tela cheia"))
                esperar { texto() == String(original) }
                tocar(instrumentacao, traduz("Formatar JSON"))
                esperar { texto() == formatado }
                escrever(traduz("Localizar"), "(\\d)")
                escrever(traduz("Substituir por"), "<$1>")
                tocar(instrumentacao, traduz("Expressão regular"))
                tocar(instrumentacao, traduz("Substituir tudo"))
                esperar { texto()?.contains("<1>,") == true && texto()?.contains("<2>") == true }
                tocar(instrumentacao, traduz("Desfazer"))
                esperar { texto() == formatado }
                tocar(instrumentacao, traduz("Refazer"))
                esperar { texto()?.contains("<1>,") == true }
                escrever(traduz("Ir à linha"), "3")
                esperar { campo(instrumentacao, traduz("Ir à linha"))?.performAction(android.R.id.accessibilityActionImeEnter) == true }
                visivel(traduz("Linha {0}, coluna {1}").replace("{0}", "3").replace("{1}", "1"))
                tocar(instrumentacao, traduz("Salvar cópia do texto"))
                visivel(traduz("Revisar alterações antes de salvar"))
                visivel("+    <1>,")
                tocar(instrumentacao, traduz("Voltar à edição"))
                esperar {
                    raiz(instrumentacao)?.let { raiz ->
                        nos(raiz).none { it.text?.toString() == traduz("Revisar alterações antes de salvar") }
                    } == true
                }
                esperar { texto()?.contains("<2>") == true }
            }
            assertArrayEquals(original, requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
        } finally {
            resolver.delete(uri, null, null)
            pasta.deleteRecursively()
        }
    }

    /** Os botões do Player são ícones com descrição: o rótulo é o texto ou, sem ele, a descrição. */
    private fun nome(no: AccessibilityNodeInfo) = (no.text ?: no.contentDescription)?.toString()

    private fun tocar(instrumentacao: Instrumentation, rotulo: String) {
        try {
            esperar {
                val raiz = raiz(instrumentacao) ?: return@esperar false
                val achado = nos(raiz).firstOrNull { nome(it) == rotulo } ?: nos(raiz).firstOrNull { nome(it)?.startsWith(rotulo) == true }
                // O primeiro ancestral clicável é o próprio botão; um botão ainda
                // desabilitado não pode delegar o toque a um contêiner acima dele.
                val botao = generateSequence(achado) { it.parent }.firstOrNull { it.isClickable }
                if (botao != null && !botao.isEnabled) return@esperar false
                if (botao?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) return@esperar true
                val limites = Rect()
                achado?.getBoundsInScreen(limites)
                if (!limites.isEmpty && achado?.isVisibleToUser == true && achado.isEnabled) {
                    val agora = SystemClock.uptimeMillis()
                    for (acao in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                        val toque = MotionEvent.obtain(agora, agora, acao, limites.centerX().toFloat(), limites.centerY().toFloat(), 0)
                        try { instrumentacao.sendPointerSync(toque) } finally { toque.recycle() }
                    }
                    return@esperar true
                }
                rolar(raiz)
                false
            }
        } catch (erro: AssertionError) {
            val tela = raiz(instrumentacao)?.let { raiz ->
                raiz.packageName.toString() + ": " + nos(raiz).mapNotNull { it.text ?: it.contentDescription }.joinToString(" | ")
            }
            val janelas = instrumentacao.uiAutomation.windows.joinToString { "${it.type}/${it.title}/${it.isActive}" }
            runCatching {
                val destino = File(requireNotNull(instrumentacao.targetContext.getExternalFilesDir(null)), "falha.png")
                destino.outputStream().use { instrumentacao.uiAutomation.takeScreenshot()?.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            throw AssertionError("Botão '$rotulo' indisponível. Janelas: $janelas. Textos na janela ativa: $tela", erro)
        }
    }

    private var sentido = AccessibilityNodeInfo.ACTION_SCROLL_FORWARD

    /** Rola a tela um passo; no fim da página, inverte o sentido. O Compose só expõe nós visíveis. */
    private fun rolar(raiz: AccessibilityNodeInfo) {
        // Fora da tela cheia, o visor fica fixo no alto e os ajustes rolam embaixo: a área
        // rolável mais baixa da tela é a de ajustes (a fileira de abas também rola, na horizontal).
        val rolavel = nos(raiz).filter { it.isScrollable && !it.isEditable }.maxByOrNull { no ->
            Rect().also { no.getBoundsInScreen(it) }.let { it.bottom * 4096L + it.height() }
        } ?: return
        if (!rolavel.performAction(sentido)) {
            sentido = if (sentido == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            else AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            rolavel.performAction(sentido)
        }
    }

    /** Campo editável pelo rótulo; rola até ele quando está fora da tela. */
    private fun campo(instrumentacao: Instrumentation, rotulo: String): AccessibilityNodeInfo? {
        val raiz = raiz(instrumentacao) ?: return null
        val achado = nos(raiz).firstOrNull { no ->
            no.isEditable && (no.hintText?.toString() == rotulo || nos(no).drop(1).any { it.text?.toString() == rotulo })
        }
        if (achado == null) rolar(raiz)
        return achado
    }

    /** A UiAutomation guarda os nós; sem limpar, ela não vê o que a composição acrescentou depois. */
    private fun raiz(instrumentacao: Instrumentation): AccessibilityNodeInfo? {
        if (Build.VERSION.SDK_INT >= 34) instrumentacao.uiAutomation.clearCache()
        return instrumentacao.uiAutomation.rootInActiveWindow
    }

    private fun nos(raiz: AccessibilityNodeInfo): Sequence<AccessibilityNodeInfo> = sequence {
        yield(raiz)
        for (i in 0 until raiz.childCount) raiz.getChild(i)?.let { yieldAll(nos(it)) }
    }

    private fun esperar(condicao: () -> Boolean) {
        val limite = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (System.nanoTime() < limite) {
            if (condicao()) return
            Thread.sleep(50)
        }
        val instrumentacao = InstrumentationRegistry.getInstrumentation()
        val tela = raiz(instrumentacao)?.let { raiz ->
            raiz.packageName.toString() + ": " + nos(raiz).mapNotNull { no ->
                (no.text ?: no.contentDescription)?.let { if (no.isEditable) "[campo] $it" else it }
            }.joinToString(" | ")
        }
        runCatching {
            val destino = File(requireNotNull(instrumentacao.targetContext.getExternalFilesDir(null)), "falha.png")
            instrumentacao.uiAutomation.takeScreenshot()?.let { imagem -> destino.outputStream().use { imagem.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        }
        throw AssertionError("O Player não chegou ao estado esperado em 10 segundos. Tela: $tela")
    }

}
