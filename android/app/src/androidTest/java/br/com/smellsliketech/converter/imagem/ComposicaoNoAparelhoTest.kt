package br.com.smellsliketech.converter.imagem

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import br.com.smellsliketech.converter.imagem.ComposicaoDaImagem.Area
import br.com.smellsliketech.converter.imagem.ComposicaoDaImagem.Efeito
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream

/** O recorte em forma e o fundo da própria foto, desenhados pelo compositor de verdade. */
@RunWith(AndroidJUnit4::class)
class ComposicaoNoAparelhoTest {
    private val azul = Color.rgb(30, 120, 200)

    private fun foto(): Pair<JSONDoc, Map<String, FonteImagem>> {
        val png = Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888).apply { eraseColor(azul) }
        val bytes = ByteArrayOutputStream().also { png.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        png.recycle()
        val fonte = ProjetoImagem.fonte(bytes)
        val doc = ProjetoImagem.novo("Foto", fonte)
        doc.getJSONArray("layers").put(ProjetoImagem.camada("foto", "Foto").put("asset", fonte.id))
        return doc to mapOf(fonte.id to fonte)
    }

    private fun tamanho(fontes: Map<String, FonteImagem>): (String) -> Pair<Int, Int>? = { fontes[it]?.let { f -> f.largura to f.altura } }

    private inline fun <T> render(doc: JSONDoc, fontes: Map<String, FonteImagem>, bloco: (Bitmap) -> T): T {
        val b = ProjetoImagem.render(doc, fontes)
        try { return bloco(b) } finally { b.recycle() }
    }

    @Test fun circuloDeixaOsCantosTransparentes() {
        val (doc, fontes) = foto()
        val (novo, _) = ComposicaoDaImagem.recortarElipse(doc, Area(50.0, 0.0, 150.0, 100.0), tamanho(fontes))
        render(novo, fontes) { b ->
            assertEquals(100, b.width)
            assertEquals(100, b.height)
            assertEquals(azul, b.getPixel(50, 50))
            assertEquals(azul, b.getPixel(50, 3))
            for ((x, y) in listOf(2 to 2, 97 to 2, 2 to 97, 97 to 97)) assertEquals("($x, $y)", 0, Color.alpha(b.getPixel(x, y)))
        }
    }

    @Test fun contornoLivreFicaSoComOQueFoiDesenhado() {
        val (doc, fontes) = foto()
        val triangulo = listOf(doubleArrayOf(100.0, 0.0), doubleArrayOf(200.0, 100.0), doubleArrayOf(0.0, 100.0))
        val (novo, _) = ComposicaoDaImagem.recortarLivre(doc, triangulo, tamanho(fontes))
        render(novo, fontes) { b ->
            assertEquals(200, b.width)
            // A máscara de pincel invertida deixa o interior com alfa 254 ou 255.
            for ((x, y) in listOf(100 to 80, 60 to 90)) {
                val p = b.getPixel(x, y)
                assertTrue("($x, $y) ${Integer.toHexString(p)}", Color.alpha(p) >= 250 && kotlin.math.abs(Color.blue(p) - 200) <= 2 && kotlin.math.abs(Color.red(p) - 30) <= 2)
            }
            for ((x, y) in listOf(10 to 10, 190 to 10, 40 to 30)) assertEquals("($x, $y)", 0, Color.alpha(b.getPixel(x, y)))
        }
    }

    @Test fun fundoNegativoPreencheOQueOCirculoTirouEO916() {
        val (doc, fontes) = foto()
        val t = tamanho(fontes)
        var novo = ComposicaoDaImagem.fundoDaFoto(doc, Efeito.NEGATIVA, 0.0, t)
        novo = ComposicaoDaImagem.recortarElipse(novo, Area(50.0, 0.0, 150.0, 100.0), t).first
        novo = ComposicaoDaImagem.enquadrar(novo, 90, 160, t)
        render(novo, fontes) { b ->
            assertEquals(90, b.width)
            assertEquals(160, b.height)
            // O círculo continua azul no centro; em volta e acima/abaixo, a própria foto em negativo.
            assertEquals(azul, b.getPixel(45, 80))
            val negativo = Color.rgb(255 - 30, 255 - 120, 255 - 200)
            for ((x, y) in listOf(2 to 2, 87 to 157, 2 to 38)) {
                val p = b.getPixel(x, y)
                assertEquals("($x, $y) ${Integer.toHexString(p)}", 255, Color.alpha(p))
                assertTrue("($x, $y) ${Integer.toHexString(p)}",
                    kotlin.math.abs(Color.red(p) - Color.red(negativo)) <= 3 && kotlin.math.abs(Color.blue(p) - Color.blue(negativo)) <= 3)
            }
        }
    }

    @Test fun fundoDesfocadoEGranuladoCobremATelaToda() {
        for (efeito in listOf(Efeito.DESFOCADA, Efeito.GRANULADA, Efeito.ESTOURADA, Efeito.PRETO_E_BRANCO)) {
            val (doc, fontes) = foto()
            val t = tamanho(fontes)
            val novo = ComposicaoDaImagem.enquadrar(ComposicaoDaImagem.fundoDaFoto(doc, efeito, .7, t), 200, 200, t)
            render(novo, fontes) { b ->
                for ((x, y) in listOf(1 to 1, 198 to 198, 100 to 10, 100 to 190))
                    assertEquals("$efeito ($x, $y)", 255, Color.alpha(b.getPixel(x, y)))
            }
        }
    }
}

private typealias JSONDoc = org.json.JSONObject
