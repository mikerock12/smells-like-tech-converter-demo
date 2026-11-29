package br.com.smellsliketech.converter.imagem

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import br.com.smellsliketech.converter.musica.NucleoNativo
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import kotlin.math.floor

/**
 * "Remover objeto" do editor de imagem: a área pintada na prévia (pixels do documento) volta para
 * os pixels da foto pela matriz da camada e é preenchida pelo núcleo nativo (slt_image_inpaint,
 * Telea), a mesma função do site e do Windows. A foto nova (PNG) entra no projeto; a antiga fica
 * no histórico de desfazer.
 */
internal object RemoverObjeto {
    class Pincelada(val pontos: List<DoubleArray>, val raio: Double)

    /** A camada [indice] com a foto nova e a fonte dela. Lança se a área não cobre a foto. */
    fun naFoto(doc: JSONObject, indice: Int, fontes: Map<String, FonteImagem>, pinceladas: List<Pincelada>, raio: Int = 5, folga: Int = 2): Pair<JSONObject, FonteImagem> {
        val camada = doc.getJSONArray("layers").getJSONObject(indice)
        require(camada.getString("tipo") == "foto" && pinceladas.isNotEmpty()) { "Remover objeto funciona numa camada de foto." }
        val fonte = fontes.getValue(camada.getString("asset"))
        val quadro = doc.getJSONObject("canvas")
        val w = quadro.getInt("width")
        val h = quadro.getInt("height")
        val area = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val pintado = IntArray(w * h)
        try {
            val canvas = Canvas(area)
            val pincel = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.STROKE
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }
            for (p in pinceladas) {
                if (p.pontos.size == 1) {
                    canvas.drawCircle(p.pontos[0][0].toFloat(), p.pontos[0][1].toFloat(), p.raio.toFloat(), Paint(pincel).apply { style = Paint.Style.FILL })
                    continue
                }
                pincel.strokeWidth = (2 * p.raio).toFloat()
                val caminho = Path()
                p.pontos.forEachIndexed { i, q -> if (i == 0) caminho.moveTo(q[0].toFloat(), q[1].toFloat()) else caminho.lineTo(q[0].toFloat(), q[1].toFloat()) }
                canvas.drawPath(caminho, pincel)
            }
            area.getPixels(pintado, 0, w, 0, 0, w, h)
        } finally { area.recycle() }
        val foto = fonte.bitmap
        val pw = foto.width
        val ph = foto.height
        val m = FloatArray(9)
        CompositorDeImagem.matriz(camada, pw.toDouble(), ph.toDouble(), 0.0, 0.0, 1.0, 1.0).getValues(m)
        var mascara = ByteArray(pw * ph)
        var algum = false
        for (y in 0 until ph) for (x in 0 until pw) {
            val px = x + 0.5f
            val py = y + 0.5f
            val z = m[6] * px + m[7] * py + m[8]
            val tx = floor((m[0] * px + m[1] * py + m[2]) / z).toInt()
            val ty = floor((m[3] * px + m[4] * py + m[5]) / z).toInt()
            if (tx < 0 || ty < 0 || tx >= w || ty >= h || (pintado[ty * w + tx] ushr 24) < 128) continue
            mascara[y * pw + x] = 1
            algum = true
        }
        require(algum) { "A área pintada não cobre a foto desta camada." }
        repeat(folga) {
            val proxima = mascara.copyOf()
            for (y in 0 until ph) for (x in 0 until pw) {
                val i = y * pw + x
                if (mascara[i].toInt() != 0) continue
                if ((x > 0 && mascara[i - 1].toInt() != 0) || (x + 1 < pw && mascara[i + 1].toInt() != 0) ||
                    (y > 0 && mascara[i - pw].toInt() != 0) || (y + 1 < ph && mascara[i + pw].toInt() != 0)) proxima[i] = 1
            }
            mascara = proxima
        }
        val cores = IntArray(pw * ph)
        foto.getPixels(cores, 0, pw, 0, 0, pw, ph)
        val rgba = ByteArray(pw * ph * 4)
        for (i in cores.indices) {
            val v = cores[i]
            rgba[i * 4] = (v ushr 16).toByte(); rgba[i * 4 + 1] = (v ushr 8).toByte(); rgba[i * 4 + 2] = v.toByte(); rgba[i * 4 + 3] = (v ushr 24).toByte()
        }
        NucleoNativo.preencherImagem(rgba, pw, ph, mascara, raio)
        for (i in cores.indices)
            cores[i] = ((rgba[i * 4 + 3].toInt() and 255) shl 24) or ((rgba[i * 4].toInt() and 255) shl 16) or
                ((rgba[i * 4 + 1].toInt() and 255) shl 8) or (rgba[i * 4 + 2].toInt() and 255)
        val nova = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888)
        val png = try {
            nova.setPixels(cores, 0, pw, 0, 0, pw, ph)
            ByteArrayOutputStream().also { nova.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        } finally { nova.recycle() }
        val novaFonte = ProjetoImagem.fonte(png)
        val novoDoc = JSONObject(doc.toString())
        novoDoc.getJSONArray("layers").getJSONObject(indice).put("asset", novaFonte.id)
        return novoDoc to novaFonte
    }
}
