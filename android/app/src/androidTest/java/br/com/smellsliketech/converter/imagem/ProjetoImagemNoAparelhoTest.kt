package br.com.smellsliketech.converter.imagem

import android.app.Application
import android.graphics.Color
import android.net.Uri
import br.com.smellsliketech.converter.ui.EditorImagemModelo
import com.awxkee.jxlcoder.JxlCoder
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.json.JSONObject
import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class ProjetoImagemNoAparelhoTest {
    @Test fun exportaColagemJxlValidaAntesDeEscolherDestino() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val app = inst.targetContext.applicationContext as Application
        val modelo = EditorImagemModelo(app)
        val pasta = File(app.cacheDir, "teste-colagem-jxl").apply { mkdirs() }
        val fotos = List(4) { i ->
            val foto = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
            foto.eraseColor(Color.rgb(80 + 20 * i, 40, 140))
            val arquivo = File(pasta, "$i.png")
            arquivo.outputStream().use { foto.compress(Bitmap.CompressFormat.PNG, 100, it) }
            foto.recycle()
            Uri.fromFile(arquivo)
        }
        fun executar(bloco: () -> Unit) {
            inst.runOnMainSync(bloco)
            repeat(1200) {
                var terminou = false
                inst.runOnMainSync { terminou = !modelo.ocupado }
                if (terminou) return
                Thread.sleep(100)
            }
            error(modelo.operacao)
        }
        try {
            for (tema in TemaDaColagem.entries) {
                executar { modelo.criarColagem(tema, fotos.take(tema.espacos.size)) }
                assertTrue(modelo.mensagem, modelo.documento != null)
                var pronta: String? = null
                executar { modelo.prepararExportacao("jxl", false, 0) { pronta = it } }
                val nome = checkNotNull(pronta) { modelo.mensagem }
                val temporaria = File(app.cacheDir, nome)
                val bytes = temporaria.readBytes()
                assertTrue(bytes.isNotEmpty())
                val destino = File(pasta, "colagem.jxl").apply { writeBytes(byteArrayOf()) }
                executar { modelo.concluirExportacao(Uri.fromFile(destino), nome) }
                assertEquals(modelo.mensagem, Uri.fromFile(destino), modelo.ultimaExportacaoUri)
                assertTrue(!temporaria.exists())
                assertArrayEquals(bytes, destino.readBytes())
                val imagem = JxlCoder.decode(destino.readBytes())
                assertEquals(tema.largura, imagem.width)
                assertEquals(tema.altura, imagem.height)
                imagem.recycle()
            }
            executar { modelo.prepararExportacao("invalido", false, 480) { error("Abriu o seletor sem imagem") } }
            assertTrue(modelo.mensagem.isNotBlank() && modelo.ultimaExportacaoUri == null)
        } finally { pasta.deleteRecursively() }
    }

    @Test fun todosOsTemasGeramColagensEditaveisQueReabrem() {
        val cores = List(4) { i -> Color.rgb(14 + 31 * i, 112, 215 - 32 * i) }
        val fotos = List(4) { i ->
            val bitmap = Bitmap.createBitmap(156 + 30 * i, 210 - 20 * i, Bitmap.Config.ARGB_8888).apply {
                eraseColor(cores[i])
            }
            val dados = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
            "Foto ${i + 1}" to ProjetoImagem.fonteDeColagem(dados.toByteArray())
        }
        for (tema in TemaDaColagem.entries) {
            val selecionadas = fotos.take(tema.espacos.size)
            val doc = tema.documento(selecionadas)
            val fontes = selecionadas.map { it.second }.associateBy { it.id }
            val zip = ByteArrayOutputStream().also { ProjetoImagem.salvar(doc, fontes, it) }
            val (aberto, originais) = ProjetoImagem.abrir(zip.toByteArray().inputStream())
            val previa = ProjetoImagem.render(aberto, originais, 480)
            try {
                val camadas = aberto.getJSONArray("layers")
                assertEquals(2 * selecionadas.size, camadas.length())
                assertEquals(480, maxOf(previa.width, previa.height))
                for ((i, espaco) in tema.espacos.withIndex()) {
                    val foto = camadas.getJSONObject(selecionadas.size + i)
                    assertEquals(selecionadas[i].first, foto.getString("nome"))
                    assertEquals("foto", foto.getString("tipo"))
                    val x = (espaco.x + espaco.largura / 2) * previa.width / tema.largura
                    val y = (espaco.y + espaco.altura / 2) * previa.height / tema.altura
                    val original = selecionadas[i].second.decodificar()
                    val cor = try { original.getPixel(40, 40) } finally { original.recycle() }
                    assertEquals(cor, previa.getPixel(x, y))
                }
            } finally {
                previa.recycle()
            }
        }
    }

    @Test fun fotoDeVinteEQuatroMegapixelsConservaTamanhoOriginalEAjustes() {
        val base = Bitmap.createBitmap(6000, 4000, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(48, 96, 145))
        }
        val bytes = try {
            ByteArrayOutputStream().also { base.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
        } finally { base.recycle() }
        val fonte = ProjetoImagem.fonte(bytes)
        val doc = ProjetoImagem.novo("Alta resolução", fonte)
        val camada = ProjetoImagem.camada("foto", "Original").put("asset", fonte.id)
        camada.getJSONObject("ajustes").put("exposicao", 0.8)
        doc.getJSONArray("layers").put(camada)
        val fontes = mapOf(fonte.id to fonte)
        val projeto = ByteArrayOutputStream().also { ProjetoImagem.salvar(doc, fontes, it) }
        val (reaberto, originais) = ProjetoImagem.abrir(projeto.toByteArray().inputStream())
        assertArrayEquals(bytes, originais.getValue(fonte.id).bytes)
        val previa = ProjetoImagem.render(reaberto, originais, 960)
        val exportacao = ProjetoImagem.render(reaberto, originais)
        try {
            assertEquals(960, previa.width)
            assertEquals(640, previa.height)
            assertEquals(6000, exportacao.width)
            assertEquals(4000, exportacao.height)
            assertEquals(previa.getPixel(480, 320), exportacao.getPixel(3000, 2000))
            assertTrue(Color.red(exportacao.getPixel(3000, 2000)) > 48)
        } finally {
            previa.recycle()
            exportacao.recycle()
        }
    }

    @Test fun faixasDeExportacaoMantemDesfoqueNitidezETextura() {
        val w = 256
        val h = 320
        val base = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(w * h) { i -> Color.rgb((i % w), (i / w) % 256, (i / 17) % 256) }
        base.setPixels(pixels, 0, w, 0, 0, w, h)
        val bytes = try {
            ByteArrayOutputStream().also { base.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        } finally { base.recycle() }
        val fonte = ProjetoImagem.fonte(bytes)
        val ajustes = Ajustes(desfoque = 10.0, nitidez = 0.3, vinheta = 0.3, granulacao = 0.1)
        val camada = ProjetoImagem.camada("foto", "Original").put("asset", fonte.id).put("ajustes", ajustes.json())
        val doc = ProjetoImagem.novo("Faixas", fonte)
        doc.getJSONArray("layers").put(camada)
        val rgba = ByteArray(w * h * 4)
        for ((i, cor) in pixels.withIndex()) {
            rgba[i * 4] = Color.red(cor).toByte()
            rgba[i * 4 + 1] = Color.green(cor).toByte()
            rgba[i * 4 + 2] = Color.blue(cor).toByte()
            rgba[i * 4 + 3] = 255.toByte()
        }
        AjustesDaImagem.aplicar(rgba, w, h, ajustes, AjustesDaImagem.semente(camada.getString("id")))
        val render = ProjetoImagem.render(doc, mapOf(fonte.id to fonte))
        try {
            val real = IntArray(w * h)
            render.getPixels(real, 0, w, 0, 0, w, h)
            val esperado = IntArray(w * h) { i ->
                Color.rgb(rgba[i * 4].toInt() and 255, rgba[i * 4 + 1].toInt() and 255, rgba[i * 4 + 2].toInt() and 255)
            }
            assertArrayEquals(esperado, real)
        } finally { render.recycle() }
    }

    @Test fun recortaProjetoDoChromiumEPreservaCamadas() {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val (doc, fontes) = assets.open("editor-navegador.sltimage").use { ProjetoImagem.abrir(it) }
        val novo = ProjetoImagem.recortar(doc, 8, 4, 12, 10)
        assertEquals(32, doc.getJSONObject("canvas").getInt("width"))
        val camadas = novo.getJSONArray("layers")
        for (i in 0 until camadas.length()) {
            val antiga = doc.getJSONArray("layers").getJSONObject(i)
            assertEquals(antiga.getDouble("x") - 8, camadas.getJSONObject(i).getDouble("x"), 0.0)
            assertEquals(antiga.getDouble("y") - 4, camadas.getJSONObject(i).getDouble("y"), 0.0)
        }
        camadas.getJSONObject(1).put("visivel", false)
        val imagem = ProjetoImagem.render(novo, fontes)
        try {
            assertEquals(12, imagem.width)
            assertEquals(10, imagem.height)
            for (y in 0 until imagem.height) for (x in 0 until imagem.width)
                assertEquals(if (x < 8) Color.rgb(36, 156, 214) else Color.TRANSPARENT, imagem.getPixel(x, y))
        } finally { imagem.recycle() }
    }

    @Test fun abreProjetoDoChromiumEditaTextoEPreservaOriginal() {
        val instrumentacao = InstrumentationRegistry.getInstrumentation()
        val (doc, fontes) = instrumentacao.context.assets.open("editor-navegador.sltimage").use { ProjetoImagem.abrir(it) }
        val camadas = doc.getJSONArray("layers")
        assertEquals(2, camadas.length())
        val texto = camadas.getJSONObject(1)
        assertEquals("A", texto.getString("texto"))
        texto.put("visivel", false).put("texto", "Android")
        val arquivo = File(instrumentacao.targetContext.cacheDir, "editor-android.sltimage")
        arquivo.outputStream().use { ProjetoImagem.salvar(doc, fontes, it) }
        val (reaberto, originais) = arquivo.inputStream().use { ProjetoImagem.abrir(it) }
        assertEquals("Android", reaberto.getJSONArray("layers").getJSONObject(1).getString("texto"))
        val foto = camadas.getJSONObject(0).getString("asset")
        assertArrayEquals(fontes.getValue(foto).bytes, originais.getValue(foto).bytes)
        val bitmap = ProjetoImagem.render(reaberto, originais)
        try {
            assertEquals(32, bitmap.width)
            assertEquals(24, bitmap.height)
            for (y in 0 until bitmap.height) for (x in 0 until bitmap.width) {
                assertEquals(if (x < 16) Color.rgb(36, 156, 214) else Color.TRANSPARENT, bitmap.getPixel(x, y))
            }
        } finally {
            bitmap.recycle()
        }
    }

    @Test fun documentoV2ComFormaMascaraMisturaEPreviaReduzida() {
        val png = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(30, 120, 200)) }
        val bytes = ByteArrayOutputStream().also { png.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        png.recycle()
        val fonte = ProjetoImagem.fonte(bytes)
        val fontes = mapOf(fonte.id to fonte)
        val doc = ProjetoImagem.novo("Foto", fonte)
        val foto = ProjetoImagem.camada("foto", "Foto").put("asset", fonte.id)
        foto.getJSONObject("ajustes").put("exposicao", 0.5).put("vinheta", 0.4)
        val forma = DocumentoDeImagem.camadaNova("forma", "Caixa").put("x", 8.0).put("y", 8.0).put("mistura", "multiply")
        forma.getJSONObject("forma").put("largura", 20.0).put("altura", 16.0).put("preenchimento", "#ff0000")
        forma.put("mascara", JSONObject().put("tipo", "radial").put("invertida", false).put("cx", 18.0).put("cy", 16.0)
            .put("rx", 12.0).put("ry", 10.0).put("suavidade", 0.5))
        val texto = DocumentoDeImagem.camadaNova("texto", "Título").put("texto", "Oi").put("x", 30.0).put("y", 4.0).put("tamanho", 14.0)
            .put("contorno", JSONObject().put("cor", "#000000").put("largura", 1.0))
        doc.getJSONArray("layers").put(foto).put(forma).put(texto)
        val imagem = ProjetoImagem.render(doc, fontes)
        try {
            assertEquals(64, imagem.width)
            // Multiplicar vermelho sobre azul tira o azul: o centro da caixa fica com menos azul que a foto.
            val centro = imagem.getPixel(18, 16)
            val fora = imagem.getPixel(2, 44)
            assertTrue("centro ${Integer.toHexString(centro)} fora ${Integer.toHexString(fora)}", Color.blue(centro) < Color.blue(fora))
            assertEquals(255, Color.alpha(fora))
        } finally { imagem.recycle() }
        val previa = ProjetoImagem.render(doc, fontes, 32)
        try {
            assertEquals(32, previa.width)
            assertEquals(24, previa.height)
        } finally { previa.recycle() }
        val girado = DocumentoDeImagem.girar90(doc)
        val g = ProjetoImagem.render(girado, fontes)
        try { assertEquals(48, g.width); assertEquals(64, g.height) } finally { g.recycle() }
        val arquivo = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "editor-v2.sltimage")
        arquivo.outputStream().use { ProjetoImagem.salvar(doc, fontes, it) }
        val (reaberto, _) = arquivo.inputStream().use { ProjetoImagem.abrir(it) }
        val camadas = reaberto.getJSONArray("layers")
        assertEquals(2, reaberto.getInt("schemaVersion"))
        assertEquals("multiply", camadas.getJSONObject(1).getString("mistura"))
        assertEquals(0.5, camadas.getJSONObject(0).getJSONObject("ajustes").getDouble("exposicao"), 0.0)
        assertEquals("radial", camadas.getJSONObject(1).getJSONObject("mascara").getString("tipo"))
    }

    @Test fun removerObjetoPreencheAAreaPintadaPeloNucleo() {
        val png = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(30, 120, 200))
            android.graphics.Canvas(this).drawRect(26f, 18f, 38f, 30f, android.graphics.Paint().apply { color = Color.rgb(230, 20, 20) })
        }
        val bytes = ByteArrayOutputStream().also { png.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        png.recycle()
        val fonte = ProjetoImagem.fonte(bytes)
        val fontes = mapOf(fonte.id to fonte)
        val doc = ProjetoImagem.novo("Foto", fonte)
        // Foto deslocada e ampliada: a pincelada precisa voltar pela matriz da camada.
        doc.getJSONArray("layers").put(ProjetoImagem.camada("foto", "Foto").put("asset", fonte.id).put("x", 4.0).put("y", 2.0).put("escala", 1.5))
        val traco = RemoverObjeto.Pincelada(listOf(doubleArrayOf(4 + 26 * 1.5, 2 + 23 * 1.5), doubleArrayOf(4 + 38 * 1.5, 2 + 23 * 1.5)), 12.0)
        val (novo, nova) = RemoverObjeto.naFoto(doc, 0, fontes, listOf(traco))
        val render = nova.decodificar()
        try {
            assertTrue(nova.id != fonte.id)
            assertEquals(nova.id, novo.getJSONArray("layers").getJSONObject(0).getString("asset"))
            val centro = render.getPixel(32, 24)
            assertTrue("centro ${Integer.toHexString(centro)}", Color.red(centro) < 80 && Color.blue(centro) > 150)
            assertEquals(Color.rgb(30, 120, 200), render.getPixel(2, 2))
        } finally { render.recycle() }
    }

    @Test fun retoqueComecaEscondidoEApareceOndeFoiPintado() {
        val png = Bitmap.createBitmap(40, 30, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(200, 150, 120)) }
        val bytes = ByteArrayOutputStream().also { png.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        png.recycle()
        val fonte = ProjetoImagem.fonte(bytes)
        val fontes = mapOf(fonte.id to fonte)
        val retoques = RetoquesDaImagem.carregar(InstrumentationRegistry.getInstrumentation().targetContext)
        val doc = ProjetoImagem.novo("Retrato", fonte)
        val foto = ProjetoImagem.camada("foto", "Retrato").put("asset", fonte.id)
        val batom = retoques.camada("batom", foto, doc.getJSONObject("canvas"), "batom-1")
        doc.getJSONArray("layers").put(foto).put(batom)
        val antes = ProjetoImagem.render(doc, fontes)
        try { assertEquals(Color.rgb(200, 150, 120), antes.getPixel(20, 15)) } finally { antes.recycle() }
        batom.getJSONObject("mascara").getJSONArray("tracos").put(JSONObject().put("pontos", org.json.JSONArray("[[20,15]]"))
            .put("raio", 6.0).put("dureza", 1.0).put("apagar", RetoquesDaImagem.apagarNaMascara(false, true)))
        val depois = ProjetoImagem.render(doc, fontes)
        try {
            assertTrue(depois.getPixel(20, 15) != Color.rgb(200, 150, 120))
            assertEquals(Color.rgb(200, 150, 120), depois.getPixel(2, 2))
        } finally { depois.recycle() }
        assertEquals(7, retoques.maquiagens.size)
    }
}
