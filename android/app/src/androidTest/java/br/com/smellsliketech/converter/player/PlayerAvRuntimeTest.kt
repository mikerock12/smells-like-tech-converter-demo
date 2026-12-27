package br.com.smellsliketech.converter.player

import android.app.Instrumentation
import android.content.ComponentName
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Color
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.SystemClock
import android.provider.MediaStore
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import br.com.smellsliketech.converter.MainActivity
import br.com.smellsliketech.converter.traduz
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.sin

@RunWith(AndroidJUnit4::class)
@OptIn(UnstableApi::class)
class PlayerAvRuntimeTest {
    @Test fun audioProcessadorConservaDuracaoETrocaOCanalEsquerdo() {
        val pcm = ProcessadorPcmDoPlayer()
        pcm.efeitos = EfeitosDoPlayer(rota = 4)
        pcm.configure(AudioProcessor.AudioFormat(16000, 2, C.ENCODING_PCM_16BIT))
        pcm.flush()
        try {
            val buffer = ByteBuffer.allocateDirect(2048 * 4).order(ByteOrder.nativeOrder())
            repeat(2048) { buffer.putShort(8192).putShort(0) }
            buffer.flip()
            pcm.queueInput(buffer)
            val output = pcm.output.order(ByteOrder.nativeOrder())
            var total = output.remaining()
            assertTrue(total in 4..2048 * 4)
            output.position(output.limit() - 4)
            assertTrue(output.short in 0..300)
            assertTrue(output.short > 7500)
            assertTrue(pcm.pico > .24f)
            // O filtro retém parte do bloco até receber a próxima amostra ou o fim do fluxo.
            pcm.queueEndOfStream()
            repeat(64) { if (!pcm.isEnded) total += pcm.output.remaining() }
            assertTrue(pcm.isEnded)
            assertEquals(2048 * 4, total)
        } finally { pcm.reset() }
    }

    @Test fun tempoETransposicaoVaoAoRustEmPcmTemporizado() {
        val pcm = ProcessadorPcmDoPlayer()
        pcm.parametros = PlaybackParameters(0.5f, 2f)
        pcm.configure(AudioProcessor.AudioFormat(16000, 1, C.ENCODING_PCM_16BIT))
        pcm.flush()
        try {
            val output = ArrayList<Short>(32000)
            fun drenar() {
                val bloco = pcm.output.order(ByteOrder.nativeOrder())
                while (bloco.remaining() >= 4) {
                    output.add(bloco.short)
                    bloco.short
                }
            }
            repeat(16) { bloco ->
                val input = ByteBuffer.allocateDirect(1000 * 2).order(ByteOrder.nativeOrder())
                repeat(1000) { n -> input.putShort((7400 * sin((bloco * 1000 + n) * 2 * PI * 440 / 16000)).toInt().toShort()) }
                input.flip()
                var tentativas = 0
                while (input.hasRemaining() && tentativas++ < 64) { pcm.queueInput(input); drenar() }
                assertTrue(!input.hasRemaining())
                drenar()
            }
            pcm.queueEndOfStream()
            repeat(64) { if (!pcm.isEnded) drenar() }
            assertTrue(pcm.isEnded)
            assertEquals(32000, output.size)
            val frequencia = (16001 until 24001).count { output[it - 1] <= 0 && output[it] > 0 } * 2
            assertTrue("Frequência $frequencia", frequencia in 865..895)
        } finally { pcm.reset() }
    }

    @Test fun reamostraPcmNasQuatroTaxasEmBlocosComDuracaoExata() {
        for (taxa in listOf(44100, 48000, 96000, 192000)) {
            val pcm = ProcessadorPcmDoPlayer(taxa)
            pcm.visualizar = true
            val formato = pcm.configure(AudioProcessor.AudioFormat(16000, 1, C.ENCODING_PCM_16BIT))
            assertEquals(taxa, formato.sampleRate)
            pcm.flush()
            try {
                val entrada = ByteBuffer.allocateDirect(3200).order(ByteOrder.nativeOrder())
                repeat(1600) { entrada.putShort((7400 * sin(it * 2 * PI * 440 / 16000)).toInt().toShort()) }
                entrada.flip()
                pcm.queueInput(entrada)
                assertTrue(!entrada.hasRemaining())
                pcm.queueEndOfStream()
                var amostras = 0
                repeat(64) { if (!pcm.isEnded) amostras += pcm.output.remaining() / 4 }
                assertTrue(pcm.isEnded)
                assertEquals(taxa / 10, amostras)
                assertTrue(pcm.pico > .2f)
                assertTrue((pcm.espectro()?.maxOrNull() ?: 0f) > .75f)
            } finally { pcm.reset() }
        }
    }

    @Test fun alternaMotorDoServicoBuscaEContinuaSemPerderAFonte() {
        val instrumentacao = InstrumentationRegistry.getInstrumentation()
        val contexto = instrumentacao.targetContext
        val resolver = contexto.contentResolver
        val mime = "audio/wav"
        val uri = requireNotNull(resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, "slt-audio-nucleo-${SystemClock.elapsedRealtime()}.wav")
            put(MediaStore.Audio.Media.MIME_TYPE, mime)
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }))
        try {
            requireNotNull(resolver.openOutputStream(uri)).use { it.write(PlayerFixtureProvider.wave(12)) }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }, null, null)
            ActivityScenario.launch(MainActivity::class.java).use { cenario ->
                val ligado = CountDownLatch(1)
                lateinit var servico: ServicoDoPlayer
                val conexao = object : ServiceConnection {
                    override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                        servico = (service as ServicoDoPlayer.Ligacao).servico
                        ligado.countDown()
                    }
                    override fun onServiceDisconnected(name: ComponentName?) = Unit
                }
                cenario.onActivity { activity ->
                    assertTrue(activity.bindService(Intent(activity, ServicoDoPlayer::class.java), conexao, Context.BIND_AUTO_CREATE))
                }
                try {
                    assertTrue(ligado.await(10, TimeUnit.SECONDS))
                    cenario.onActivity { servico.abrir(Fonte(uri, "ensaio.wav", 0x101)) }
                    esperar { servico.estado.value.pronto }
                    cenario.onActivity { servico.buscar(2500) }
                    esperar { servico.estado.value.posicao in 2400..2600 }
                    cenario.onActivity { servico.alternarNucleo() }
                    esperar { servico.estado.value.nucleo && servico.estado.value.pronto }
                    esperar { servico.estado.value.posicao in 2400..2600 }
                    cenario.onActivity {
                        servico.visualizarAudio(true)
                        servico.ajustar(.5f, 12f, ModoDeTonalidade.INDEPENDENTE)
                        servico.reproduzir()
                    }
                    esperar { servico.estado.value.tocando && servico.estado.value.posicao > 2740 && servico.estado.value.pico > .05f }
                    esperar { servico.estado.value.formaDeOnda.any { it > .05f } }
                    cenario.onActivity { servico.mudarTaxaPcm(48000) }
                    esperar { servico.estado.value.pronto && servico.estado.value.nucleo && servico.estado.value.taxaPcm == 48000 }
                    esperar { servico.estado.value.tocando && servico.estado.value.posicao > 3000 && servico.estado.value.pico > .05f }
                    cenario.onActivity { servico.pausar(); servico.alternarNucleo() }
                    esperar { servico.estado.value.pronto && !servico.estado.value.nucleo }
                    assertEquals(uri, servico.estado.value.uri)
                } finally {
                    cenario.onActivity { activity ->
                        if (ligado.count == 0L) servico.fechar()
                        activity.unbindService(conexao)
                    }
                }
            }
        } finally { resolver.delete(uri, null, null) }
    }

    @Test fun videoComCapitulosEntregaQuadrosComRustETocaEmModoSoAudio() {
        val instrumentacao = InstrumentationRegistry.getInstrumentation()
        val contexto = instrumentacao.targetContext
        val resolver = contexto.contentResolver
        val esperado = listOf(CapituloDoPlayer(0, "Início"), CapituloDoPlayer(2000, "Revisão"))

        fun comVideo(extensao: String, executar: (Fonte) -> Unit) {
            val arquivo = instrumentacao.context.assets.open("flash.$extensao").use { it.readBytes() }
            val uri = requireNotNull(resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, "slt-capitulo-${SystemClock.elapsedRealtime()}.$extensao")
                put(MediaStore.Video.Media.MIME_TYPE, "video/$extensao")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }))
            try {
                requireNotNull(resolver.openOutputStream(uri)).use { it.write(arquivo) }
                resolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
                val fonte = Fonte(uri, "flash.$extensao", 0x201)
                assertEquals(esperado, runBlocking { lerCapitulos(contexto, fonte) })
                executar(fonte)
                assertArrayEquals(arquivo, requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
            } finally { resolver.delete(uri, null, null) }
        }

        comVideo("webm") { }
        comVideo("mp4") { fonte ->
            val quadro = requireNotNull(runBlocking { quadroDoPlayer(contexto, fonte.uri, 1000, 160) })
            try {
                assertEquals(160, quadro.width)
                assertEquals(90, quadro.height)
                val png = ByteArrayOutputStream().also { gravarQuadroDoPlayer(quadro, false, it) }.toByteArray()
                assertArrayEquals(byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 13, 10, 26, 10), png.copyOfRange(0, 8))
                val jxl = ByteArrayOutputStream().also { gravarQuadroDoPlayer(quadro, true, it) }.toByteArray()
                val cru = jxl.size > 2 && jxl[0] == 0xff.toByte() && jxl[1] == 0x0a.toByte()
                val caixa = jxl.size >= 12 && jxl.copyOfRange(4, 8).contentEquals("JXL ".toByteArray())
                assertTrue(cru || caixa)
            } finally { quadro.recycle() }
            ActivityScenario.launch(MainActivity::class.java).use { cenario ->
                val ligado = CountDownLatch(1)
                val quadros = AtomicInteger()
                val superficiePronta = CountDownLatch(1)
                lateinit var servico: ServicoDoPlayer
                val desvios = java.util.concurrent.ConcurrentHashMap<Int, Long>()
                var medir = false
                val amostra = android.graphics.Bitmap.createBitmap(1, 1, android.graphics.Bitmap.Config.ARGB_8888)
                var superficie: Surface? = null
                val conexao = object : ServiceConnection {
                    override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                        servico = (service as ServicoDoPlayer.Ligacao).servico
                        ligado.countDown()
                    }
                    override fun onServiceDisconnected(name: ComponentName?) = Unit
                }
                cenario.onActivity { activity ->
                    val video = TextureView(activity)
                    video.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        override fun onSurfaceTextureAvailable(textura: SurfaceTexture, largura: Int, altura: Int) {
                            superficie = Surface(textura)
                            superficiePronta.countDown()
                        }
                        override fun onSurfaceTextureSizeChanged(textura: SurfaceTexture, largura: Int, altura: Int) = Unit
                        override fun onSurfaceTextureUpdated(textura: SurfaceTexture) {
                            quadros.incrementAndGet()
                            if (!medir) return
                            val relogio = servico.lerPosicao() / 1000
                            if (Color.red(video.getBitmap(amostra)?.getPixel(0, 0) ?: 0) < 220) return
                            val flash = ((relogio + 500) / 1000).toInt()
                            if (flash in 1..3) desvios.putIfAbsent(flash, relogio - flash * 1000L)
                        }
                        override fun onSurfaceTextureDestroyed(textura: SurfaceTexture) = true
                    }
                    activity.addContentView(video, FrameLayout.LayoutParams(320, 180))
                    assertTrue(activity.bindService(Intent(activity, ServicoDoPlayer::class.java), conexao, Context.BIND_AUTO_CREATE))
                }
                try {
                    assertTrue(ligado.await(10, TimeUnit.SECONDS))
                    assertTrue(superficiePronta.await(10, TimeUnit.SECONDS))
                    cenario.onActivity {
                        servico.anexar(requireNotNull(superficie))
                        servico.abrir(fonte)
                    }
                    esperar { servico.estado.value.pronto }
                    cenario.onActivity { servico.buscar(esperado[1].posicao) }
                    esperar { servico.estado.value.posicao in 1900..2110 }
                    cenario.onActivity { servico.buscar(700) }
                    esperar { servico.estado.value.posicao in 630..780 }
                    cenario.onActivity { servico.alternarNucleo() }
                    esperar { servico.estado.value.pronto && servico.estado.value.nucleo }
                    val antes = quadros.get()
                    cenario.onActivity { medir = true; servico.reproduzir() }
                    esperar {
                        val atual = servico.estado.value
                        atual.nucleo && atual.tocando && atual.posicao > 3100 && quadros.get() > antes + 3 &&
                            atual.tecnica.contains("video/avc") && atual.tecnica.contains("audio/mp4a-latm")
                    }
                    assertTrue("Pares flash/relógio capturados: $desvios", desvios.size >= 2)
                    assertTrue("Desvios do relógio em milissegundos: $desvios", desvios.values.all { kotlin.math.abs(it) <= 150 })
                    instrumentacao.sendStatus(2, Bundle().apply {
                        putString(Instrumentation.REPORT_KEY_STREAMRESULT,
                            "\nA/V Android no relógio Media3, desvio do flash em ms: ${desvios.toSortedMap()}\n")
                    })
                    cenario.onActivity {
                        medir = false
                        servico.alternarSoAudio()
                        servico.anexar(null)
                    }
                    esperar {
                        val atual = servico.estado.value
                        atual.soAudio && atual.tocando && atual.posicao > 3900 && "video/avc" !in atual.tecnica
                    }
                } finally {
                    cenario.onActivity { activity ->
                        if (ligado.count == 0L) servico.fechar()
                        medir = false
                        superficie?.release()
                        amostra.recycle()
                        activity.unbindService(conexao)
                    }
                }
            }
        }
    }

    @Test fun canaisReaisEGanhoDoFadePassamPeloRust() {
        val pcm = ProcessadorPcmDoPlayer()
        pcm.duracao = .2
        pcm.efeitos = EfeitosDoPlayer(centro = 0f, lfe = 1f, fadeOut = .05f)
        pcm.configure(AudioProcessor.AudioFormat(16000, 6, C.ENCODING_PCM_16BIT))
        pcm.flush()
        try {
            assertEquals(6, pcm.canaisDaFonte)
            val input = ByteBuffer.allocateDirect(3200 * 12).order(ByteOrder.nativeOrder())
            repeat(3200) { index ->
                input.putShort(0).putShort(0)
                    .putShort(if (index < 1600) 24000 else 0)
                    .putShort(if (index >= 1600) 24000 else 0)
                    .putShort(0).putShort(0)
            }
            input.flip()
            val samples = ArrayList<Short>(3200)
            fun drenar() {
                val bloco = pcm.output.order(ByteOrder.nativeOrder())
                while (bloco.remaining() >= 4) {
                    val left = bloco.short
                    assertEquals(left, bloco.short)
                    samples.add(left)
                }
            }
            repeat(16) { if (input.hasRemaining()) { pcm.queueInput(input); drenar() } }
            assertTrue(!input.hasRemaining())
            pcm.queueEndOfStream()
            repeat(64) { if (!pcm.isEnded) drenar() }
            assertEquals(3200, samples.size)
            assertTrue(samples.subList(64, 1450).all { it == 0.toShort() })
            assertTrue(samples[1900] > 2000)
            assertTrue(samples.last() in 0..16)
        } finally { pcm.reset() }
    }

    @Test fun identificaPqEHlgComBt2020SemConfundirComSdr() {
        val instrumentacao = InstrumentationRegistry.getInstrumentation()
        for ((arquivo, transferencia) in listOf(
            "hdr-pq.webm" to MediaFormat.COLOR_TRANSFER_ST2084, "hdr-hlg.webm" to MediaFormat.COLOR_TRANSFER_HLG,
        )) {
            val decoder = MediaExtractor()
            try {
                instrumentacao.context.assets.openFd(arquivo).use { fonte ->
                    decoder.setDataSource(fonte.fileDescriptor, fonte.startOffset, fonte.length)
                    val formato = decoder.getTrackFormat(0)
                    assertEquals(MediaFormat.COLOR_STANDARD_BT2020, formato.getInteger(MediaFormat.KEY_COLOR_STANDARD))
                    assertEquals(transferencia, formato.getInteger(MediaFormat.KEY_COLOR_TRANSFER))
                    assertEquals(MediaFormat.COLOR_RANGE_LIMITED, formato.getInteger(MediaFormat.KEY_COLOR_RANGE))
                }
            } finally { decoder.release() }
        }
    }

    @Test fun entraESaiDaTelaCheiaComVideoLocal() {
        assumeTrue(Build.VERSION.SDK_INT >= 29)
        val instrumentacao = InstrumentationRegistry.getInstrumentation()
        val contexto = instrumentacao.targetContext
        val resolver = contexto.contentResolver
        val mime = "video/webm"
        val uri = requireNotNull(resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "ensaio-tela-cheia.webm")
            put(MediaStore.Video.Media.MIME_TYPE, mime)
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }))
        fun nos(raiz: AccessibilityNodeInfo): Sequence<AccessibilityNodeInfo> = sequence {
            yield(raiz)
            for (indice in 0 until raiz.childCount) raiz.getChild(indice)?.let { yieldAll(nos(it)) }
        }

        var sentido = AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        fun tocar(rotulo: String) {
            val texto = traduz(rotulo)
            var visiveis = emptyList<String>()
            try {
                esperar {
                    val automacao = instrumentacao.uiAutomation
                    if (Build.VERSION.SDK_INT >= 34) automacao.clearCache()
                    val raiz = automacao.rootInActiveWindow ?: return@esperar false
                    val elementos = nos(raiz).toList()
                    visiveis = elementos.mapNotNull { (it.text ?: it.contentDescription)?.toString() }
                    val no = elementos.firstOrNull { (it.text ?: it.contentDescription)?.toString() == texto && it.isVisibleToUser }
                    val botao = generateSequence(no) { it.parent }.firstOrNull { it.isClickable }
                    if (botao != null && !botao.isEnabled) return@esperar false
                    if (botao?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) return@esperar true
                    val limites = Rect()
                    no?.getBoundsInScreen(limites)
                    if (!limites.isEmpty && no?.isEnabled == true) {
                        val agora = SystemClock.uptimeMillis()
                        for (acao in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                            val toque = MotionEvent.obtain(agora, agora, acao, limites.exactCenterX(), limites.exactCenterY(), 0)
                            try { instrumentacao.sendPointerSync(toque) } finally { toque.recycle() }
                        }
                        return@esperar true
                    }
                    val rolavel = elementos.firstOrNull { it.isScrollable && !it.isEditable }
                    if (rolavel != null && !rolavel.performAction(sentido)) {
                        sentido = if (sentido == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD else AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                        rolavel.performAction(sentido)
                    }
                    false
                }
            } catch (erro: AssertionError) {
                throw AssertionError("Botão '$texto' indisponível. Textos visíveis: ${visiveis.joinToString(" | ")}", erro)
            }
        }
        try {
            instrumentacao.context.assets.open("two-audio-tracks.webm").use { fonte ->
                requireNotNull(resolver.openOutputStream(uri)).use { fonte.copyTo(it) }
            }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
            val abrir = Intent(contexto, MainActivity::class.java).setAction(Intent.ACTION_VIEW)
                .setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            ActivityScenario.launch<MainActivity>(abrir).use {
                // O vídeo abre em tela cheia; sair e voltar duas vezes não pode perder o visor.
                tocar("Sair da tela cheia")
                tocar("Tela cheia")
                tocar("Sair da tela cheia")
                tocar("Tela cheia")
            }
        } finally { resolver.delete(uri, null, null) }
    }

    @Test fun gamaAgslAlteraACamadaDoVisor() {
        if (Build.VERSION.SDK_INT < 33) { assumeTrue(false); return }
        val instrumentacao = InstrumentationRegistry.getInstrumentation()
        ActivityScenario.launch(MainActivity::class.java).use { cenario ->
            lateinit var visor: FrameLayout
            cenario.onActivity { activity ->
                visor = FrameLayout(activity)
                visor.setBackgroundColor(Color.rgb(64, 64, 64))
                activity.addContentView(visor, FrameLayout.LayoutParams(160, 160))
            }
            fun intensidade(): Int {
                val local = IntArray(2)
                cenario.onActivity { visor.getLocationOnScreen(local) }
                val imagem = instrumentacao.uiAutomation.takeScreenshot() ?: return -1
                try { return Color.red(imagem.getPixel(local[0] + 80, local[1] + 80)) }
                finally { imagem.recycle() }
            }
            esperar { intensidade() in 60..68 }
            cenario.onActivity { FiltrosDeVideo().atualizar(visor, GeometriaDoVideo(gama = 2f), 160) }
            esperar { intensidade() in 112..140 }
        }
    }

    private fun esperar(condicao: () -> Boolean) {
        val fim = SystemClock.elapsedRealtime() + 15000
        while (SystemClock.elapsedRealtime() < fim) {
            if (condicao()) return
            SystemClock.sleep(40)
        }
        assertTrue(condicao())
    }
}
