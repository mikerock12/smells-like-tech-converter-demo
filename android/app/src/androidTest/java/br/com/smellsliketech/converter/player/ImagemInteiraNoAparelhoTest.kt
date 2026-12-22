package br.com.smellsliketech.converter.player

import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import br.com.smellsliketech.converter.MainActivity
import br.com.smellsliketech.converter.traduz
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** A imagem do Player abre inteira (na tela cheia e fora dela), continua inteira girada e a pinça amplia. */
@RunWith(AndroidJUnit4::class)
class ImagemInteiraNoAparelhoTest {
    private val instrumentacao = InstrumentationRegistry.getInstrumentation()

    @Test fun fotoGrandeAbreInteiraGiraEAmpliaComPinca() {
        assumeTrue(Build.VERSION.SDK_INT >= 29)
        val contexto = instrumentacao.targetContext
        val resolver = contexto.contentResolver
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "slt-retrato-grande.png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }))
        try {
            // Retrato 1500 × 2000, todo em magenta: na captura, o retângulo magenta é a foto desenhada.
            val foto = Bitmap.createBitmap(1500, 2000, Bitmap.Config.ARGB_8888)
            try {
                Canvas(foto).apply { drawColor(MAGENTA); drawCircle(750f, 1000f, 200f, Paint().apply { color = Color.WHITE }) }
                requireNotNull(resolver.openOutputStream(uri)).use { assertTrue(foto.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally { foto.recycle() }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            val abrir = Intent(contexto, MainActivity::class.java).setAction(Intent.ACTION_VIEW)
                .setDataAndType(uri, "image/png").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            ActivityScenario.launch<MainActivity>(abrir).use {
                val cheia = esperarInteira(3.0 / 4, "na tela cheia")
                tocar(traduz("Girar"))
                val girada = esperarInteira(4.0 / 3, "girada na tela cheia")
                assertTrue("girada deveria ficar deitada: $girada", girada.width() > girada.height())
                tocar(traduz("Girar")); tocar(traduz("Girar")); tocar(traduz("Girar"))
                esperarInteira(3.0 / 4, "de volta em pé")

                // Pinça afastando dois dedos a partir do centro: a foto cresce.
                val tela = captura()
                val (cx, cy) = tela.width / 2f to tela.height / 2f
                tela.recycle()
                pinca(cx, cy, 60f, 420f)
                Thread.sleep(600)
                val ampliada = magenta()
                assertTrue("a pinça deveria ampliar: $cheia → $ampliada", ampliada.height() > cheia.height() * 1.3 || ampliada.width() > cheia.width() * 1.3)

                tocar(traduz("Sair da tela cheia"))
                esperarInteira(3.0 / 4, "fora da tela cheia")
            }
        } finally { resolver.delete(uri, null, null) }
    }

    private fun captura(): Bitmap = requireNotNull(instrumentacao.uiAutomation.takeScreenshot())

    /** Retângulo dos pixels magenta da captura (a foto como aparece na tela). */
    private fun magenta(guardarComo: String? = null): Rect {
        val tela = captura()
        try {
            guardarComo?.let { nome ->
                File(requireNotNull(instrumentacao.targetContext.getExternalFilesDir(null)), nome).outputStream()
                    .use { tela.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            var esquerda = Int.MAX_VALUE; var topo = Int.MAX_VALUE; var direita = -1; var baixo = -1
            val linha = IntArray(tela.width)
            for (y in 0 until tela.height step 2) {
                tela.getPixels(linha, 0, tela.width, 0, y, tela.width, 1)
                for (x in linha.indices step 2) {
                    val p = linha[x]
                    if (Color.red(p) > 200 && Color.green(p) < 60 && Color.blue(p) > 200) {
                        if (x < esquerda) esquerda = x; if (x > direita) direita = x
                        if (y < topo) topo = y; if (y > baixo) baixo = y
                    }
                }
            }
            return if (direita < 0) Rect() else Rect(esquerda, topo, direita + 2, baixo + 2)
        } finally { tela.recycle() }
    }

    /** Espera a foto aparecer inteira: proporção certa e sem encostar fora da tela. */
    private fun esperarInteira(proporcao: Double, onde: String): Rect {
        var ultimo = Rect()
        val limite = SystemClock.uptimeMillis() + 15_000
        while (SystemClock.uptimeMillis() < limite) {
            ultimo = magenta()
            if (!ultimo.isEmpty && ultimo.height() > 100) {
                val medida = ultimo.width().toDouble() / ultimo.height()
                if (kotlin.math.abs(medida - proporcao) / proporcao < .04) {
                    magenta("imagem-inteira-${onde.replace(' ', '-')}.png")
                    return ultimo
                }
            }
            Thread.sleep(200)
        }
        magenta("falha-imagem-${onde.replace(' ', '-')}.png")
        throw AssertionError("A foto não apareceu inteira $onde (proporção esperada $proporcao): $ultimo")
    }

    private fun tocar(rotulo: String) {
        val limite = SystemClock.uptimeMillis() + 10_000
        while (SystemClock.uptimeMillis() < limite) {
            if (Build.VERSION.SDK_INT >= 34) instrumentacao.uiAutomation.clearCache()
            val raiz = instrumentacao.uiAutomation.rootInActiveWindow
            val achado = raiz?.let { nos(it) }?.firstOrNull { (it.text ?: it.contentDescription)?.toString() == rotulo }
            val botao = generateSequence(achado) { it.parent }.firstOrNull { it.isClickable }
            if (botao?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) { Thread.sleep(400); return }
            Thread.sleep(200)
        }
        throw AssertionError("Botão '$rotulo' indisponível")
    }

    private fun nos(raiz: AccessibilityNodeInfo): Sequence<AccessibilityNodeInfo> = sequence {
        yield(raiz)
        for (i in 0 until raiz.childCount) raiz.getChild(i)?.let { yieldAll(nos(it)) }
    }

    /** Dois dedos que se afastam na horizontal, de [de] a [ate] px do centro. */
    private fun pinca(cx: Float, cy: Float, de: Float, ate: Float) {
        val inicio = SystemClock.uptimeMillis()
        val propriedades = Array(2) { MotionEvent.PointerProperties().apply { id = it; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        fun coordenadas(d: Float) = arrayOf(
            MotionEvent.PointerCoords().apply { x = cx - d; y = cy; pressure = 1f; size = 1f },
            MotionEvent.PointerCoords().apply { x = cx + d; y = cy; pressure = 1f; size = 1f })
        fun enviar(acao: Int, d: Float, ponteiros: Int, tempo: Long) {
            val evento = MotionEvent.obtain(inicio, tempo, acao, ponteiros, propriedades, coordenadas(d), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
            try { instrumentacao.uiAutomation.injectInputEvent(evento, true) } finally { evento.recycle() }
        }
        enviar(MotionEvent.ACTION_DOWN, de, 1, inicio)
        enviar(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), de, 2, inicio + 10)
        val passos = 12
        for (i in 1..passos) enviar(MotionEvent.ACTION_MOVE, de + (ate - de) * i / passos, 2, inicio + 10 + i * 16L)
        enviar(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), ate, 2, inicio + 220)
        enviar(MotionEvent.ACTION_UP, ate, 1, inicio + 230)
    }

    private companion object { val MAGENTA = Color.rgb(255, 0, 255) }
}
