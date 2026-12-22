package br.com.smellsliketech.converter.imagem

import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import br.com.smellsliketech.converter.conversao.JpegXl
import br.com.smellsliketech.converter.imagem.ComposicaoDaImagem.Area
import br.com.smellsliketech.converter.imagem.ComposicaoDaImagem.Efeito
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import androidx.test.platform.app.InstrumentationRegistry

/**
 * A exportação de uma foto grande com círculo e fundo desfocado (relato de 16/12: "Preparando
 * imagem…" por mais de 10 minutos). Mede cada etapa e confere o tempo no aparelho.
 */
@RunWith(AndroidJUnit4::class)
class ExportacaoRapidaNoAparelhoTest {
    private val tag = "SltExportacao"

    private fun fotoGrande(): Pair<org.json.JSONObject, Map<String, FonteImagem>> {
        val w = 4000
        val h = 3000
        val linha = IntArray(w)
        val png = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        for (y in 0 until h) {
            for (x in 0 until w) linha[x] = android.graphics.Color.rgb(x * 255 / w, y * 255 / h, (x * 7 + y * 13) % 256)
            png.setPixels(linha, 0, w, 0, y, w, 1)
        }
        val bytes = ByteArrayOutputStream().also { png.compress(Bitmap.CompressFormat.JPEG, 92, it) }.toByteArray()
        png.recycle()
        val fonte = ProjetoImagem.fonte(bytes)
        val doc = ProjetoImagem.novo("Foto", fonte)
        doc.getJSONArray("layers").put(ProjetoImagem.camada("foto", "Foto").put("asset", fonte.id))
        return doc to mapOf(fonte.id to fonte)
    }

    private inline fun <T> medir(etapa: String, bloco: () -> T): Pair<T, Long> {
        val inicio = SystemClock.elapsedRealtime()
        val r = bloco()
        val ms = SystemClock.elapsedRealtime() - inicio
        Log.i(tag, "$etapa: $ms ms")
        return r to ms
    }

    /** O app não lê /data/local/tmp: o shell lê por ele. */
    private fun lerPeloShell(caminho: String): ByteArray {
        val fd = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("cat $caminho")
        return android.os.ParcelFileDescriptor.AutoCloseInputStream(fd).use { it.readBytes() }
    }

    /** A conta do ampliador como era antes, linha a linha, para comparar com os blocos em paralelo. */
    private fun emSequencia(fonte: Bitmap, bytes: ByteArray): IntArray {
        val w = fonte.width
        val h = fonte.height
        val pesos = org.json.JSONObject(bytes.toString(Charsets.UTF_8)).getJSONArray("kernels")
        val filtros = Array(4) { i -> val f = pesos.getJSONArray(i); DoubleArray(25) { f.getDouble(it) } }
        val entrada = IntArray(w * h).also { fonte.getPixels(it, 0, w, 0, 0, w, h) }
        val saida = IntArray(w * h * 4)
        fun canal(v: Double) = kotlin.math.round(v).toInt().coerceIn(0, 255)
        for (y in 0 until h) for (x in 0 until w) for (fase in 0..3) {
            var a = 0.0; var r = 0.0; var g = 0.0; var b = 0.0
            var k = 0
            for (dy in -2..2) for (dx in -2..2) {
                val cor = entrada[(y + dy).coerceIn(0, h - 1) * w + (x + dx).coerceIn(0, w - 1)]
                val peso = (cor ushr 24) * filtros[fase][k++]
                a += peso; r += ((cor ushr 16) and 255) * peso; g += ((cor ushr 8) and 255) * peso; b += (cor and 255) * peso
            }
            val alfa = canal(a)
            saida[(y * 2 + fase / 2) * w * 2 + x * 2 + fase % 2] = if (alfa == 0) 0 else android.graphics.Color.argb(alfa, canal(r / a), canal(g / a), canal(b / a))
        }
        return saida
    }

    @Test fun circuloComFundoDesfocadoExportaEmSegundos() {
        val (doc, fontes) = fotoGrande()
        val t: (String) -> Pair<Int, Int>? = { fontes[it]?.let { f -> f.largura to f.altura } }
        var novo = ComposicaoDaImagem.recortarElipse(doc, Area(500.0, 0.0, 3500.0, 3000.0), t).first
        novo = ComposicaoDaImagem.enquadrar(novo, 4000, 2250, t)
        novo = ComposicaoDaImagem.fundoDaFoto(novo, Efeito.DESFOCADA, .6, t)
        val desfoque = ComposicaoDaImagem.fundoAtual(novo)!!.getJSONObject("ajustes").getDouble("desfoque")
        Log.i(tag, "desfoque do fundo: $desfoque (σ = ${desfoque / 2})")

        // O código antigo: a gaussiana exata num canal de 4000 × 256 (uma faixa), estendida à foto.
        val gauss = AjustesDaImagem::class.java.getDeclaredMethod("gauss", DoubleArray::class.java, Int::class.java, Int::class.java, Double::class.java)
            .apply { isAccessible = true }
        val faixa = DoubleArray(4000 * 256) { (it % 4000) / 4000.0 }
        val (_, msFaixa) = medir("gaussiana exata, 1 canal de 4000 × 256") { gauss.invoke(AjustesDaImagem, faixa, 4000, 256, desfoque / 2) }
        // 3 canais; a foto de 3000 linhas em faixas de 128 com 2·3σ de borda cada.
        val faixas = 3000 / 128.0
        val linhasPorFaixa = 128 + 2 * kotlin.math.ceil(desfoque * 1.5)
        Log.i(tag, "estimativa do código antigo: ${(msFaixa * 3 * faixas * linhasPorFaixa / 256 / 1000).toLong()} s")

        val (imagem, msRender) = medir("renderização da exportação (4000 × 2250)") { ProjetoImagem.render(novo, fontes, 0, previa = false) }
        try {
            assertEquals(4000, imagem.width)
            assertEquals(2250, imagem.height)
            assertTrue("renderização em $msRender ms", msRender < 60_000)
            val (jxl, msJxl) = medir("JPEG XL sem perdas") { ByteArrayOutputStream().also { JpegXl.gravar(imagem, 100, it) }.toByteArray() }
            Log.i(tag, "JPEG XL: ${jxl.size} bytes")
            assertTrue("JPEG XL em $msJxl ms", msJxl < 180_000)
        } finally { imagem.recycle() }

        // O ampliador, com os pesos postos pelo roteiro de teste (fora do Git e do APK).
        val pesos = lerPeloShell("/data/local/tmp/ampliador/ampliador-2x.json")
        if (pesos.isNotEmpty()) {
            val menor = ProjetoImagem.render(novo, fontes, 2048, previa = false)
            try {
                val (dobro, msAmpliar) = medir("ampliador 2× de ${menor.width} × ${menor.height}") { AmpliadorSlti.aplicar(menor, pesos) }
                assertEquals(menor.width * 2, dobro.width)
                // Os blocos em paralelo dão os mesmos pixels da conta em sequência.
                val amostra = Bitmap.createBitmap(menor, 900, 500, 53, 37)
                val paralelo = AmpliadorSlti.aplicar(amostra, pesos)
                val esperado = emSequencia(amostra, pesos)
                for (y in 0 until 74) for (x in 0 until 106) assertEquals("($x, $y)", esperado[y * 106 + x], paralelo.getPixel(x, y))
                paralelo.recycle()
                amostra.recycle()
                dobro.recycle()
                assertTrue("ampliador em $msAmpliar ms", msAmpliar < 120_000)
            } finally { menor.recycle() }
        } else Log.i(tag, "sem os pesos do ampliador em /data/local/tmp")
    }
}
