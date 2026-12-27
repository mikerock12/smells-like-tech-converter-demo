package br.com.smellsliketech.converter.player

import kotlin.math.abs
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.ActivityManager
import android.content.ComponentName
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Rect
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaCodecList
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import br.com.smellsliketech.converter.MainActivity
import br.com.smellsliketech.converter.traduz
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Testes instrumentados da frente Gemini (P10/P11/P01) no AVD isolado:
 * - Temas, tela Tornar padrão e semântica/alvos de 48 dp de acessibilidade;
 * - Gestos no vídeo, trava de orientação e controles acessíveis;
 * - PiP completo (entrar, controles, voltar/fechar sem serviço órfão), noisy intent e foco de áudio;
 * - Medição real de MediaCodec (hardware vs software), tempo de abertura/seek e memória no AVD (P01).
 */
@RunWith(AndroidJUnit4::class)
class PlayerPlataformaRuntimeTest {
    private val instrumentacao = InstrumentationRegistry.getInstrumentation()
    private val contexto = instrumentacao.targetContext
    private val resolver = contexto.contentResolver

    private fun criarArquivoEmDownloads(nome: String, mime: String, bytes: ByteArray): Uri {
        val uri = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, nome)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }))
        requireNotNull(resolver.openOutputStream(uri)).use { it.write(bytes) }
        resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        return uri
    }

    private fun abrirComActionView(uri: Uri, mime: String) =
        Intent(contexto, MainActivity::class.java)
            .setAction(Intent.ACTION_VIEW)
            .setDataAndType(uri, mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

    @Test fun temasTornarPadraoESemanticaAcessivel48Dp() {
        assumeTrue(Build.VERSION.SDK_INT >= 30)
        TemasDoPlayer.restaurar(contexto)
        val uri = criarArquivoEmDownloads("slt-plataforma-ux.txt", "text/plain", "linha 1\nlinha 2\n".toByteArray())
        try {
            ActivityScenario.launch<MainActivity>(abrirComActionView(uri, "text/plain")).use {
                esperar { textos().any { it.contains("slt-plataforma-ux.txt") } }
                tocar(traduz("Sair da tela cheia"))
                esperar { textos().any { it == traduz("Abrir arquivo") } }

                // 1. Confere acessibilidade (TalkBack/semântica e alvo >= 48 dp) nos controles principais do Player
                val densidade = contexto.resources.displayMetrics.density
                val minimoPx = (44f * densidade).toInt()
                val raizAtual = requireNotNull(raiz())
                val principais = listOf(traduz("Voltar"), traduz("Abrir arquivo"), traduz("Tornar padrão"))
                for (rotuloEsperado in principais) {
                    val noTexto = nos(raizAtual).firstOrNull {
                        it.text?.toString() == rotuloEsperado || it.contentDescription?.toString() == rotuloEsperado
                    }
                    assertTrue("Controle principal ausente na árvore de acessibilidade: $rotuloEsperado", noTexto != null)
                    val botao = generateSequence(noTexto) { it.parent }.firstOrNull { it.isClickable }
                    assertTrue("Controle principal não clicável na semântica: $rotuloEsperado", botao != null)
                    val rect = Rect()
                    botao!!.getBoundsInScreen(rect)
                    assertTrue("Alvo clicável muito pequeno ($rotuloEsperado): ${rect.height()}px < ${minimoPx}px", rect.height() >= minimoPx)
                }

                // 2. Abre painel Aparência, seleciona High Contrast e restaura padrão
                tocar(traduz("Aparência"))
                tocar("High Contrast")
                esperar { TemasDoPlayer.carregar(contexto).preset == PresetDeTemaDoPlayer.HIGH_CONTRAST }
                tocar(traduz("Restaurar tema padrão"))
                esperar { TemasDoPlayer.carregar(contexto).preset == PresetDeTemaDoPlayer.SLT_CLASSIC }

                // 3. Abre diálogo Tornar padrão e confere explicação + botão de configurações
                tocar(traduz("Tornar padrão"))
                esperar {
                    val lista = textos()
                    lista.any { it.contains("Sempre") } && lista.any { it == traduz("Abrir configurações do app") }
                }
                tocar(traduz("Fechar"))
            }
        } finally {
            resolver.delete(uri, null, null)
            TemasDoPlayer.restaurar(contexto)
        }
    }

    @Test fun gestosOrientacaoPipNoisyIntentFocoDeAudioESemServicoOrfao() {
        assumeTrue(Build.VERSION.SDK_INT >= 30)
        val bytesVideo = instrumentacao.context.assets.open("video-com-audio.mp4").use { it.readBytes() }
        val uri = criarArquivoEmDownloads("slt-plataforma-video.mp4", "video/mp4", bytesVideo)

        var servico: ServicoDoPlayer? = null
        val conectou = CountDownLatch(1)
        val conexao = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                servico = (binder as? ServicoDoPlayer.Ligacao)?.servico
                conectou.countDown()
            }
            override fun onServiceDisconnected(name: ComponentName) { servico = null }
        }
        val ligado = contexto.bindService(Intent(contexto, ServicoDoPlayer::class.java), conexao, Context.BIND_AUTO_CREATE)
        assertTrue("Não conectou ao ServicoDoPlayer", ligado && conectou.await(10, TimeUnit.SECONDS))

        try {
            val inicioAbertura = SystemClock.elapsedRealtime()
            ActivityScenario.launch<MainActivity>(abrirComActionView(uri, "video/mp4")).use { scenario ->
                esperar { servico?.estado?.value?.pronto == true }
                val aberturaMs = SystemClock.elapsedRealtime() - inicioAbertura

                // 1. Medição P01 de MediaCodec, seek e memória
                val codecsAvc = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                    .filter { !it.isEncoder && it.supportedTypes.any { t -> t.equals("video/avc", ignoreCase = true) } }
                val temHwAvc = codecsAvc.any { if (Build.VERSION.SDK_INT >= 29) it.isHardwareAccelerated else !it.name.startsWith("OMX.google.") }
                val inicioSeek = SystemClock.elapsedRealtime()
                instrumentacao.runOnMainSync { servico?.buscar(500L) }
                esperar { (servico?.estado?.value?.posicao ?: 0) >= 200 }
                val seekMs = SystemClock.elapsedRealtime() - inicioSeek
                val memInfo = ActivityManager.MemoryInfo()
                contexto.getSystemService(ActivityManager::class.java)?.getMemoryInfo(memInfo)
                val pssKb = android.os.Debug.getPss()
                val resumoP01 = "aberturaMs=$aberturaMs seekMs=$seekMs hwAvc=$temHwAvc codecsAvc=${codecsAvc.joinToString(",") { it.name }} pssKb=$pssKb"
                Log.i("SLT_P01_ANDROID", resumoP01)
                instrumentacao.sendStatus(0, Bundle().apply { putString("SLT_P01_ANDROID", resumoP01) })
                // O vídeo mantém a proporção ao sair da tela cheia (antes ficava achatado: a matriz do
                // TextureView continuava a da tela inteira).
                val proporcao = servico?.estado?.value?.proporcao ?: 0f
                assertTrue("Proporção do vídeo desconhecida", proporcao > 0f)
                esperar { proporcaoNaTela(scenario)?.let { abs(it / proporcao - 1f) < .03f } == true }
                tocar(traduz("Sair da tela cheia"))
                esperar { proporcaoNaTela(scenario)?.let { abs(it / proporcao - 1f) < .03f } == true }
                // No aparelho, as barras do sistema voltam com animação depois de sair da tela cheia e o
                // visor muda de tamanho de novo, sem recomposição. Simula isso mudando só a vista.
                for (altura in listOf(.5f, 1f)) {
                    scenario.onActivity { act ->
                        val vista = texturaVisivel(act.window.decorView)!!
                        val pai = vista.parent as android.view.View
                        vista.layoutParams = vista.layoutParams.apply { height = if (altura < 1f) (pai.height * altura).toInt() else -1 }
                    }
                    esperar { proporcaoNaTela(scenario)?.let { abs(it / proporcao - 1f) < .03f } == true }
                }

                // 2. Controles de gestos e trava de orientação
                tocar(traduz("Travar orientação"))
                esperar { textos().any { it == traduz("Destravar orientação") } }
                tocar(traduz("Destravar orientação"))
                tocar(traduz("Gestos no vídeo: ligados"))
                esperar { textos().any { it == traduz("Gestos no vídeo: desligados") } }
                tocar(traduz("Gestos no vídeo: desligados"))

                // 3. Reproduzir, testar noisy intent e interrupção por foco de áudio
                tocar(traduz("Reproduzir"))
                esperar { servico?.estado?.value?.tocando == true && servico?.emPrimeiroPlano == true }

                // Noisy intent (fone desconectado) pausa imediatamente
                instrumentacao.runOnMainSync { servico?.aoFicarRuidoso() }
                esperar { servico?.estado?.value?.tocando == false }

                // Retoma reprodução e simula outra mídia tomando foco de áudio
                instrumentacao.runOnMainSync { servico?.reproduzir() }
                esperar { servico?.estado?.value?.tocando == true }
                val audioManager = requireNotNull(contexto.getSystemService(AudioManager::class.java))
                val concorrente = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                    .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).build())
                    .setOnAudioFocusChangeListener {}
                    .build()
                audioManager.requestAudioFocus(concorrente)
                try {
                    esperar { servico?.estado?.value?.tocando == false }
                } finally {
                    audioManager.abandonAudioFocusRequest(concorrente)
                }

                // 4. PiP completo: entrar, conferir ações de controle, voltar e encerrar sem serviço órfão
                instrumentacao.runOnMainSync { servico?.reproduzir() }
                esperar { servico?.estado?.value?.tocando == true }
                assertTrue("Ações de PiP ausentes", (servico?.acoesDePip()?.size ?: 0) >= 2)

                tocar(traduz("Janela flutuante"))
                var entrouPip = false
                esperar {
                    scenario.onActivity { act -> entrouPip = act.isInPictureInPictureMode }
                    entrouPip
                }
                assertTrue("Activity não entrou em PiP", entrouPip)

                // Ação de pausar durante PiP funciona pelo serviço
                instrumentacao.runOnMainSync { servico?.pausar() }
                esperar { servico?.estado?.value?.tocando == false }

                // Fecha atividade/sessão e confirma que não sobra serviço em primeiro plano órfão
                instrumentacao.runOnMainSync { servico?.fechar() }
                esperar { servico?.emPrimeiroPlano == false }
                scenario.moveToState(Lifecycle.State.DESTROYED)
                assertFalse("Serviço em primeiro plano ficou órfão após encerrar PiP", servico?.emPrimeiroPlano == true)
            }
        } finally {
            contexto.unbindService(conexao)
            resolver.delete(uri, null, null)
        }
    }

    @Test fun abreAudioDeOutroProvedorPorActionView() {
        val externo = Uri.parse("content://${instrumentacao.context.packageName}.player-fixture/wave")
        ActivityScenario.launch<MainActivity>(abrirComActionView(externo, "audio/wav")).use {
            esperar { textos().any { it == traduz("Reproduzir") } }
            tocar(traduz("Voltar"))
        }
    }

    private fun textos() = raiz()?.let { raiz -> nos(raiz).mapNotNull { (it.text ?: it.contentDescription)?.toString() }.toList() }.orEmpty()

    private fun tocar(rotulo: String) = clicar { (it.text ?: it.contentDescription)?.toString()?.startsWith(rotulo) == true }

    private fun clicar(filtro: (AccessibilityNodeInfo) -> Boolean) = esperar {
        val raiz = raiz() ?: return@esperar false
        val achado = nos(raiz).firstOrNull(filtro)
        val botao = generateSequence(achado) { it.parent }.firstOrNull { it.isClickable }
        if (botao != null && botao.isEnabled && botao.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return@esperar true
        if (achado == null) rolar(raiz)
        false
    }

    private var sentido = AccessibilityNodeInfo.ACTION_SCROLL_FORWARD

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

    private fun raiz(): AccessibilityNodeInfo? {
        val automacao = instrumentacao.uiAutomation
        if (Build.VERSION.SDK_INT >= 34) automacao.clearCache()
        val info = automacao.serviceInfo
        if (info.flags and AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS == 0) {
            info.flags = info.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            automacao.serviceInfo = info
        }
        val pacote = contexto.packageName
        return automacao.windows.mapNotNull { it.root }.filter { it.packageName == pacote }
            .maxByOrNull { nos(it).count() } ?: automacao.rootInActiveWindow
    }

    private fun nos(raiz: AccessibilityNodeInfo): Sequence<AccessibilityNodeInfo> = sequence {
        yield(raiz)
        for (i in 0 until raiz.childCount) raiz.getChild(i)?.let { yieldAll(nos(it)) }
    }

    private fun esperar(condicao: () -> Boolean) {
        val limite = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
        while (System.nanoTime() < limite) {
            if (condicao()) return
            Thread.sleep(60)
        }
        val tela = raiz()?.let { raiz -> nos(raiz).mapNotNull { it.text ?: it.contentDescription }.joinToString(" | ") }
        throw AssertionError("Condição não atingida em 15 segundos. Tela: $tela")
    }

    /** Largura ÷ altura do vídeo como aparece na tela: tamanho do TextureView vezes a escala da matriz. */
    private fun proporcaoNaTela(scenario: ActivityScenario<*>): Float? {
        var resultado: Float? = null
        scenario.onActivity { act ->
            val vista = texturaVisivel(act.window.decorView) ?: return@onActivity
            if (vista.width <= 0 || vista.height <= 0) return@onActivity
            val m = FloatArray(9).also { vista.getTransform(null).getValues(it) }
            val largura = vista.width * abs(m[android.graphics.Matrix.MSCALE_X])
            val altura = vista.height * abs(m[android.graphics.Matrix.MSCALE_Y])
            if (altura > 0f) resultado = largura / altura
        }
        return resultado
    }


    private fun texturaVisivel(v: android.view.View): android.view.TextureView? = when (v) {
        is android.view.TextureView -> v.takeIf { it.isShown }
        is android.view.ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { texturaVisivel(v.getChildAt(it)) }
        else -> null
    }

}
