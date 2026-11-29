package br.com.smellsliketech.converter.imagem

import android.graphics.Color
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
    @Test fun todosOsTemasGeramColagensEditaveisQueReabrem() {
        val fotos = List(4) { i ->
            val bitmap = Bitmap.createBitmap(156 + 30 * i, 210 - 20 * i, Bitmap.Config.ARGB_8888).apply {
                eraseColor(Color.rgb(14 + 31 * i, 112, 215 - 32 * i))
            }
            val dados = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
            "Foto ${i + 1}" to ProjetoImagem.fonteDeColagem(dados.toByteArray())
        }
        try {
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
                        assertEquals(selecionadas[i].second.bitmap.getPixel(40, 40), previa.getPixel(x, y))
                    }
                } finally {
                    previa.recycle()
                    originais.values.forEach { it.bitmap.recycle() }
                }
            }
        } finally { fotos.forEach { it.second.bitmap.recycle() } }
    }

    @Test fun recortaProjetoDoChromiumEPreservaCamadas() {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val (doc, fontes) = assets.open("editor-navegador.sltimage").use { ProjetoImagem.abrir(it) }
        try {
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
        } finally { fontes.values.forEach { it.bitmap.recycle() } }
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
            fontes.values.forEach { it.bitmap.recycle() }
            originais.values.forEach { it.bitmap.recycle() }
        }
    }

    @Test fun documentoV2ComFormaMascaraMisturaEPreviaReduzida() {
        val png = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(30, 120, 200)) }
        val bytes = ByteArrayOutputStream().also { png.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        png.recycle()
        val fonte = ProjetoImagem.fonte(bytes)
        val fontes = mapOf(fonte.id to fonte)
        try {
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
            val (reaberto, originais) = arquivo.inputStream().use { ProjetoImagem.abrir(it) }
            try {
                val camadas = reaberto.getJSONArray("layers")
                assertEquals(2, reaberto.getInt("schemaVersion"))
                assertEquals("multiply", camadas.getJSONObject(1).getString("mistura"))
                assertEquals(0.5, camadas.getJSONObject(0).getJSONObject("ajustes").getDouble("exposicao"), 0.0)
                assertEquals("radial", camadas.getJSONObject(1).getJSONObject("mascara").getString("tipo"))
            } finally { originais.values.forEach { it.bitmap.recycle() } }
        } finally { fontes.values.forEach { it.bitmap.recycle() } }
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
        try {
            assertTrue(nova.id != fonte.id)
            assertEquals(nova.id, novo.getJSONArray("layers").getJSONObject(0).getString("asset"))
            val centro = nova.bitmap.getPixel(32, 24)
            assertTrue("centro ${Integer.toHexString(centro)}", Color.red(centro) < 80 && Color.blue(centro) > 150)
            assertEquals(Color.rgb(30, 120, 200), nova.bitmap.getPixel(2, 2))
        } finally { nova.bitmap.recycle(); fonte.bitmap.recycle() }
    }

    @Test fun retoqueComecaEscondidoEApareceOndeFoiPintado() {
        val png = Bitmap.createBitmap(40, 30, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(200, 150, 120)) }
        val bytes = ByteArrayOutputStream().also { png.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        png.recycle()
        val fonte = ProjetoImagem.fonte(bytes)
        val fontes = mapOf(fonte.id to fonte)
        try {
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
        } finally { fonte.bitmap.recycle() }
    }
}
