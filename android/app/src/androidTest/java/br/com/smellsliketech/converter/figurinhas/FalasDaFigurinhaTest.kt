package br.com.smellsliketech.converter.figurinhas

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import br.com.smellsliketech.converter.conversao.ModeloWhisper
import br.com.smellsliketech.converter.conversao.ModelosWhisper
import br.com.smellsliketech.converter.dublagem.CatalogoDaDublagem
import br.com.smellsliketech.converter.ui.TelaDasFigurinhas
import br.com.smellsliketech.converter.ui.TemaDoConverter
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Legendas automáticas e dublagem nas figurinhas, com o Whisper e os modelos de verdade em
 * /data/local/tmp/dublagem/ (avd.ps1 -Dados): ggml-base.bin, os modelos dub-*, entrada.mp4 (inglês) e fala-pt.mp4.
 */
@RunWith(AndroidJUnit4::class)
class FalasDaFigurinhaTest {
    private val i = InstrumentationRegistry.getInstrumentation()
    private val contexto = i.targetContext
    private val dados = File("/data/local/tmp/dublagem")
    private val abertos = mutableListOf<FigurinhasViewModel>()
    private fun tela(bloco: () -> Unit) = i.runOnMainSync(bloco)
    private fun esperar(segundos: Int = 120, condicao: () -> Boolean) {
        val limite = System.currentTimeMillis() + segundos * 1000L
        while (System.currentTimeMillis() < limite) {
            var ok = false
            tela { ok = condicao() }
            if (ok) return
            Thread.sleep(150)
        }
        error("tempo esgotado: ${abertos.lastOrNull()?.let { "${it.ocupado} ${it.trabalhandoNoSom} ${it.aviso}" }}")
    }
    private fun modelo(): FigurinhasViewModel {
        lateinit var modelo: FigurinhasViewModel
        tela { modelo = FigurinhasViewModel(contexto.applicationContext as Application) }
        abertos += modelo
        return modelo
    }
    private fun registrar(texto: String) { Log.i("FalasDaFigurinha", texto) }

    @After fun fechar() = abertos.forEach { m -> tela { m.fecharEditor() }; m.pacotes.listar().filter { it.nome.startsWith("Falas") }.forEach(m.pacotes::excluir) }

    private fun whisper() {
        val destino = ModelosWhisper.arquivo(contexto, ModeloWhisper.BASE)
        val origem = File(dados, "ggml-base.bin")
        assumeTrue("ggml-base.bin em $dados", origem.length() == ModeloWhisper.BASE.bytes)
        if (destino.length() != origem.length()) { destino.parentFile!!.mkdirs(); origem.copyTo(destino, true) }
    }

    private fun dublagem(idioma: String) {
        val catalogo = CatalogoDaDublagem.obter(contexto)
        assumeTrue("motor de dublagem neste processador", CatalogoDaDublagem.suportado(contexto))
        val pasta = File(contexto.filesDir, "modelos/dublagem").apply { mkdirs() }
        for (chave in catalogo.chavesDe(catalogo.modelo("rapida"), idioma)) {
            val a = catalogo.arquivos.getValue(chave)
            val origem = File(dados, a.nome)
            assumeTrue("${a.nome} em $dados", origem.length() == a.bytes)
            val destino = File(pasta, a.nome)
            if (!destino.exists()) android.system.Os.symlink(origem.path, destino.path)
        }
    }

    private fun abrir(m: FigurinhasViewModel, nome: String, de: Double, ate: Double) {
        val video = File(contexto.cacheDir, nome)
        File(dados, nome).copyTo(video, true)
        tela { m.abrir(Uri.fromFile(video)) }
        esperar { m.ocupado == null && m.previa != null }
        tela { m.mudarTrecho(de, ate) }
        Thread.sleep(400)
        esperar { m.ocupado == null }
    }

    private fun pixels(b: Bitmap) = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }
    private fun previaEm(m: FigurinhasViewModel, tempo: Double): IntArray {
        tela { m.mostrarInstante(tempo.toFloat()) }
        Thread.sleep(500)
        esperar { m.ocupado == null }
        Thread.sleep(500)
        lateinit var saida: IntArray
        tela { saida = pixels(m.previa!!) }
        return saida
    }
    private fun diferentes(a: IntArray, b: IntArray, linhas: IntRange) = linhas.sumOf { y -> (0 until 512).count { x -> a[y * 512 + x] != b[y * 512 + x] } }
    private fun guardar(nome: String, bytes: ByteArray) = File(contexto.getExternalFilesDir(null), nome).writeBytes(bytes)

    @Test fun legendaSaiNaHoraCertaEReabre() {
        whisper()
        val m = modelo()
        abrir(m, "entrada.mp4", 8.0, 16.0)
        val inicio = SystemClock.elapsedRealtime()
        tela { m.gerarLegendas(ModeloWhisper.BASE, "en") }
        esperar(300) { m.ocupado == null && (m.camadaDaLegenda != null || m.aviso != null) }
        assertNull(m.aviso)
        val falas = m.camadaDaLegenda!!.falas
        registrar("legendas em ${SystemClock.elapsedRealtime() - inicio} ms: $falas")
        assertTrue(falas.size >= 2 && falas.all { it.fim <= 8.0 + 1e-6 && it.fim > it.inicio })
        assertTrue(falas.joinToString(" ") { it.texto }.contains("robot", true))
        assertTrue("a legenda fica embaixo", m.camadaDaLegenda!!.edicao.deslocamentoY > 0.2f)

        // A legenda aparece na fala dela; sem a camada, o mesmo instante não tem o texto.
        val meio = (falas[1].inicio + falas[1].fim) / 2
        val com = previaEm(m, meio)
        tela { m.ocultarCamada(m.camadaDaLegenda!!.id) }
        val sem = previaEm(m, meio)
        assertTrue("o texto aparece embaixo", diferentes(com, sem, 380 until 512) > 2000)
        assertEquals("e só embaixo", 0, diferentes(com, sem, 0 until 250))
        tela { m.desfazer() }
        assertTrue(m.camadaDaLegenda!!.visivel)

        // Corrigir uma fala e mudar o começo do corte: a legenda acompanha a cena.
        val primeira = m.camadaDaLegenda!!.falas[1]
        tela { m.mudarFala(1, "Texto corrigido"); m.mudarTrecho(9.0, 16.0) }
        Thread.sleep(400)
        esperar { m.ocupado == null }
        assertEquals("Texto corrigido", m.camadaDaLegenda!!.falas[1].texto)
        assertEquals(primeira.inicio - 1.0, m.camadaDaLegenda!!.falas[1].inicio, 1e-6)

        tela { m.salvar(null, "Falas com legenda") }
        Thread.sleep(200)
        esperar(300) { m.ocupado == null && m.origem == null }
        val pacote = m.pacotes.listar().single { it.nome == "Falas com legenda" }
        assertTrue(pacote.animado)
        guardar("legenda.webp", m.pacotes.arquivo(pacote, pacote.figurinhas.single().arquivo).readBytes())
        tela { m.editar(pacote, pacote.figurinhas.single()) }
        esperar { m.ocupado == null && m.previa != null && m.editando != null }
        assertEquals("Texto corrigido", m.camadaDaLegenda!!.falas[1].texto)
        assertEquals(primeira.inicio - 1.0, m.camadaDaLegenda!!.falas[1].inicio, 1e-6)
    }

    private fun dublar(video: String, de: Double, ate: Double, idioma: String) {
        whisper(); dublagem(idioma)
        val m = modelo()
        abrir(m, video, de, ate)
        val inicio = SystemClock.elapsedRealtime()
        tela { m.usarAudioDoVideo() }
        esperar { m.trabalhandoNoSom == null && m.som != null }
        tela { m.dublar("""{"idioma":"$idioma","modelo":"rapida"}""", true) }
        esperar { m.dublando != null || m.aviso != null }
        assertNull(m.aviso)
        // Salvar agora perderia a dublagem: o app avisa e espera.
        tela { m.salvar(null, "Falas cedo demais") }
        assertNotNull(m.aviso)
        assertNotNull(m.origem)
        tela { m.aviso = null }
        esperar(1500) { m.dublando == null }
        registrar("$video para $idioma em ${(SystemClock.elapsedRealtime() - inicio) / 1000} s: ${m.aviso}")
        assertTrue("${m.aviso}", m.som?.dublado == true)
        tela { m.aviso = null }
        val falas = m.camadaDaLegenda!!.falas
        registrar("traduzidas: $falas")
        assertTrue(falas.isNotEmpty() && falas.all { it.inicio >= 0 && it.fim <= ate - de + 0.01 })

        tela { m.verComoFica() }
        Thread.sleep(200)
        esperar(400) { m.ocupado == null && m.previaFinal != null }
        assertNotNull(m.previaFinal!!.som)
        assertTrue(m.previaFinal!!.somEmLaco)
        guardar("dublada-$idioma.webp", m.previaFinal!!.arquivo.readBytes())
        guardar("dublada-$idioma.opus", m.previaFinal!!.som!!.readBytes())
        tela { m.exibindoPreviaFinal = false }

        tela { m.voltarAoSomOriginal() }
        assertEquals(SomDaFigurinha.Origem.VIDEO, m.som!!.origem)
        tela { m.fecharEditor() }
        assertFalse(m.temSomOriginal)
    }

    @Test fun dublaDoInglesParaOPortugues() = dublar("entrada.mp4", 8.0, 16.0, "pt")

    @Test fun dublaDoPortuguesParaOInglesEReabre() {
        dublar("fala-pt.mp4", 0.0, 9.0, "en")
        // O mesmo trecho de novo, agora guardado no pacote e reaberto, com o som dublado no lugar certo.
        val m = modelo()
        abrir(m, "fala-pt.mp4", 1.0, 7.0)
        tela { m.dublar("""{"idioma":"en","modelo":"rapida"}""", false) }
        esperar { m.dublando != null }
        // Enquanto dubla, o corte muda: o som continua na mesma cena.
        tela { m.mudarTrecho(2.0, 7.0) }
        esperar(1500) { m.dublando == null }
        assertTrue("${m.aviso}", m.som?.dublado == true)
        assertEquals(1.0, m.som!!.desde, 1e-6)
        assertNull("sem pedir legenda, ela não aparece", m.camadaDaLegenda)
        tela { m.aviso = null; m.salvar(null, "Falas dubladas") }
        Thread.sleep(200)
        esperar(400) { m.ocupado == null && m.origem == null }
        val pacote = m.pacotes.listar().single { it.nome == "Falas dubladas" }
        assertTrue(pacote.temSom)
        guardar("reaberta-en.opus", m.pacotes.arquivo(pacote, pacote.figurinhas.single().nomeDoSom!!).readBytes())
        tela { m.editar(pacote, pacote.figurinhas.single()) }
        esperar { m.ocupado == null && m.editando != null }
        assertTrue(m.som!!.dublado)
        assertEquals(0.0, m.som!!.desde, 0.0)
        assertEquals(5.0, m.brutoDoSom!!.segundos, 0.2)
    }

    // ---- Pela tela ----

    private fun todos(no: AccessibilityNodeInfo? = i.uiAutomation.rootInActiveWindow): List<AccessibilityNodeInfo> =
        if (no == null) emptyList() else listOf(no) + (0 until no.childCount).flatMap { todos(no.getChild(it)) }
    private fun no(rotulo: String): AccessibilityNodeInfo {
        val limite = SystemClock.uptimeMillis() + 120_000
        var tentativa = 0
        do {
            if (Build.VERSION.SDK_INT >= 34) i.uiAutomation.clearCache()
            val arvore = todos()
            arvore.firstOrNull { it.contentDescription?.toString() == rotulo || it.text?.toString() == rotulo }?.let { return it }
            val descer = tentativa++ / 40 % 2 == 0
            val rolaveis = arvore.filter { it.isScrollable }.map { no -> no to Rect().also { no.getBoundsInScreen(it) } }
            rolaveis.filter { it.second.height() < it.second.width() / 4 }.forEach { (fileira, _) ->
                fileira.performAction(if (descer) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
            }
            rolaveis.maxByOrNull { it.second.height() }?.second?.let { b ->
                val x = b.left + 4f
                arrastar(x, b.top + b.height() * (if (descer) .7f else .4f), b.top + b.height() * (if (descer) .4f else .7f))
            }
            i.waitForIdleSync()
            Thread.sleep(350)
        } while (SystemClock.uptimeMillis() < limite)
        fotografar("falha.png")
        error("Controle não encontrado: $rotulo")
    }
    private fun toque(inicio: Long, acao: Int, x: Float, y: Float) {
        val propriedades = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER })
        val coordenadas = arrayOf(MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 1f; size = 1f })
        MotionEvent.obtain(inicio, SystemClock.uptimeMillis(), acao, 1, propriedades, coordenadas, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0).also { i.sendPointerSync(it); it.recycle() }
    }
    private fun arrastar(x: Float, y: Float, ateY: Float = y) {
        val inicio = SystemClock.uptimeMillis()
        toque(inicio, MotionEvent.ACTION_DOWN, x, y)
        if (y != ateY) {
            repeat(8) { n -> SystemClock.sleep(16); toque(inicio, MotionEvent.ACTION_MOVE, x, y + (ateY - y) * (n + 1) / 8) }
            SystemClock.sleep(200); toque(inicio, MotionEvent.ACTION_MOVE, x, ateY)
        }
        toque(inicio, MotionEvent.ACTION_UP, x, ateY)
    }
    private fun tocar(rotulo: String) {
        val b = Rect().also { no(rotulo).getBoundsInScreen(it) }
        arrastar(b.centerX().toFloat(), b.centerY().toFloat())
        i.waitForIdleSync(); Thread.sleep(400)
    }
    private fun fotografar(nome: String) {
        i.uiAutomation.takeScreenshot()?.let { b -> File(contexto.getExternalFilesDir(null), nome).outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }
    }

    @Test fun abasDeLegendasEDublagemPelaTela() {
        whisper()
        i.uiAutomation.serviceInfo = i.uiAutomation.serviceInfo.apply { flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS }
        val m = modelo()
        val atividade = i.startActivitySync(Intent().setClassName(contexto.packageName, "br.com.smellsliketech.converter.EditorDeTesteActivity").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as ComponentActivity
        try {
            tela { atividade.setContent { TemaDoConverter { TelaDasFigurinhas(m, true, {}, {}) } } }
            abrir(m, "entrada.mp4", 8.0, 16.0)
            tocar("Legendas")
            fotografar("legendas-antes.png")
            tocar("Inglês")
            tocar("Gerar legendas automáticas")
            esperar(300) { m.ocupado == null && m.camadaDaLegenda != null }
            no("Fala 1")
            fotografar("legendas-depois.png")
            tocar("Fonte, cor e tamanho")
            no("Estas opções mudam a legenda inteira. O texto de cada fala fica na aba Legendas.")
            tocar("Dublagem")
            no("Dublar para")
            fotografar("dublagem.png")
            no("Denunciar conteúdo criado por IA")
            no("Pôr a tradução como legenda na figurinha")
            no("Dublar")
            fotografar("dublagem-fim.png")
            tocar("Legendas")
            tocar("Tirar as legendas")
            esperar { m.camadaDaLegenda == null }
        } finally { tela { atividade.finish() } }
    }
}
