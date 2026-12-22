package br.com.smellsliketech.converter.player

import android.graphics.Bitmap
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.SurfaceTexture
import android.media.MediaMetadataRetriever
import android.content.Context
import android.net.Uri
import java.io.OutputStream
import android.os.Build
import android.view.Surface
import android.view.TextureView
import android.widget.FrameLayout
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import br.com.smellsliketech.converter.traduz
import br.com.smellsliketech.converter.conversao.JpegXl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min

internal data class GeometriaDoVideo(
    val aspecto: String = "Original", val personalizado: Float = 16f / 9, val zoom: Float = 1f,
    val x: Float = 0f, val y: Float = 0f, val angulo: Int = 0, val espelho: Boolean = false,
    val recorte: Float = 0f, val barras: Color = Color.Black, val comparar: Boolean = false,
    val brilho: Float = 0f, val contraste: Float = 1f, val saturacao: Float = 1f, val temperatura: Float = 0f, val matiz: Float = 0f,
    val gama: Float = 1f, val nitidez: Float = 0f, val ruido: Float = 0f, val desentrelacar: Boolean = false,
) {
    fun proporcao(original: Float): Float = when (aspecto) {
        "4:3" -> 4f / 3
        "16:9" -> 16f / 9
        "16:10" -> 16f / 10
        "21:9" -> 21f / 9
        "1:1" -> 1f
        "9:16" -> 9f / 16
        "Proporção personalizada" -> personalizado
        else -> original
    }
}

@Composable
internal fun VisorDoPlayer(pip: Boolean, telaCheia: Boolean, proporcao: Float, altura: Int, geometria: GeometriaDoVideo,
    anexar: (Surface?) -> Unit, legendas: @Composable () -> Unit) {
    val atual = if (pip || geometria.comparar) GeometriaDoVideo() else geometria
    val enviar by rememberUpdatedState(anexar)
    // Lidos pelos ouvintes do TextureView, que vivem mais que uma composição.
    val geometriaAtual by rememberUpdatedState(atual)
    val proporcaoAtual by rememberUpdatedState(proporcao)
    var superficie by remember { mutableStateOf<Surface?>(null) }
    val filtros = remember { if (Build.VERSION.SDK_INT >= 33) FiltrosDeVideo() else null }

    fun liberar() {
        enviar(null)
        superficie?.release()
        superficie = null
    }

    DisposableEffect(Unit) { onDispose { liberar() } }
    Box((if (pip || telaCheia) Modifier.fillMaxSize() else Modifier.fillMaxWidth().aspectRatio(atual.proporcao(proporcao)))
        .clipToBounds().background(atual.barras)) {
        AndroidView(factory = { contexto -> FrameLayout(contexto).apply {
            val imagem = TextureView(contexto).apply imagem@{
            isOpaque = false
            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
                    liberar()
                    superficie = Surface(texture).also(enviar)
                    aplicarGeometria(this@imagem, atual, proporcao)
                }
                override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) =
                    aplicarGeometria(this@imagem, geometriaAtual, proporcaoAtual)
                override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
                override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
                    liberar()
                    return true
                }
            }
            }
            // A matriz depende do tamanho da vista: ao sair da tela cheia o visor encolhe sem que o
            // Compose recomponha, e a matriz da tela inteira deixava o vídeo achatado.
            imagem.addOnLayoutChangeListener { _, esquerda, topo, direita, baixo, esquerdaAntes, topoAntes, direitaAntes, baixoAntes ->
                if (direita - esquerda != direitaAntes - esquerdaAntes || baixo - topo != baixoAntes - topoAntes)
                    aplicarGeometria(imagem, geometriaAtual, proporcaoAtual)
            }
            addView(imagem, FrameLayout.LayoutParams(-1, -1))
        } }, update = { visor ->
            val view = visor.getChildAt(0) as TextureView
            fun aplicar() {
                aplicarGeometria(view, atual, proporcao)
                if (Build.VERSION.SDK_INT >= 33) filtros?.atualizar(visor, atual, altura)
            }
            aplicar()
            view.post { if (view.isAttachedToWindow) aplicar() }
            superficie?.let(enviar)
        }, modifier = Modifier.fillMaxSize())
        legendas()
    }
}

private fun aplicarGeometria(view: TextureView, geometria: GeometriaDoVideo, original: Float) {
    val w = view.width.toFloat()
    val h = view.height.toFloat()
    if (w <= 0 || h <= 0) return
    val formato = geometria.aspecto
    val giro = geometria.angulo % 180 != 0
    val largura = if (giro) h else w
    val altura = if (giro) w else h
    val alvo = largura / altura
    val razao = original / alvo
    val preencher = formato == "Preencher" || geometria.recorte > 0
    val horizontal = when {
        formato == "Esticar" -> 1f
        preencher -> max(1f, razao)
        else -> min(1f, razao)
    }
    val vertical = when {
        formato == "Esticar" -> 1f
        preencher -> max(1f, 1f / razao)
        else -> min(1f, 1f / razao)
    }
    val zoom = geometria.zoom / (1f - geometria.recorte * 2f)
    val espelho = if (geometria.espelho) -1 else 1
    view.setTransform(Matrix().apply {
        setScale(largura / w * horizontal * zoom * espelho, altura / h * vertical * zoom, w / 2, h / 2)
        postRotate(geometria.angulo.toFloat(), w / 2, h / 2)
        postTranslate(geometria.x * w, geometria.y * h)
    })
    if (geometria.saturacao == 1f && geometria.brilho == 0f && geometria.contraste == 1f && geometria.temperatura == 0f && geometria.matiz == 0f) {
        view.setLayerPaint(null)
        return
    }
    val contraste = geometria.contraste
    val ajuste = geometria.brilho * 255 + (1 - contraste) * 127.5f
    val calor = geometria.temperatura * 50
    val cor = ColorMatrix().apply {
        setSaturation(geometria.saturacao)
        if (geometria.matiz != 0f) postConcat(matrizDeMatiz(geometria.matiz))
        postConcat(ColorMatrix(floatArrayOf(contraste, 0f, 0f, 0f, ajuste + calor, 0f, contraste, 0f, 0f, ajuste,
            0f, 0f, contraste, 0f, ajuste - calor, 0f, 0f, 0f, 1f, 0f)))
    }
    view.setLayerPaint(Paint().apply { colorFilter = ColorMatrixColorFilter(cor) })
}

private fun matrizDeMatiz(graus: Float): ColorMatrix {
    val angulo = Math.toRadians(graus.toDouble())
    val c = kotlin.math.cos(angulo).toFloat()
    val s = kotlin.math.sin(angulo).toFloat()
    return ColorMatrix(floatArrayOf(
        .213f + .787f * c - .213f * s, .715f - .715f * c - .715f * s, .072f - .072f * c + .928f * s, 0f, 0f,
        .213f - .213f * c + .143f * s, .715f + .285f * c + .140f * s, .072f - .072f * c - .283f * s, 0f, 0f,
        .213f - .213f * c - .787f * s, .715f - .715f * c + .715f * s, .072f + .928f * c + .072f * s, 0f, 0f,
        0f, 0f, 0f, 1f, 0f,
    ))
}

internal suspend fun quadroDoPlayer(contexto: Context, uri: Uri, ms: Int, lado: Int): Bitmap? = withContext(Dispatchers.IO) {
    val motor = MediaMetadataRetriever()
    try {
        motor.setDataSource(contexto, uri)
        val w = motor.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: return@withContext null
        val h = motor.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: return@withContext null
        if (w <= 0 || h <= 0) return@withContext null
        val escala = min(1.0, lado.toDouble() / max(w, h))
        motor.getScaledFrameAtTime(ms * 1000L, MediaMetadataRetriever.OPTION_CLOSEST,
            max(1, (w * escala).toInt()), max(1, (h * escala).toInt()))
    } finally { motor.release() }
}

internal fun gravarQuadroDoPlayer(bitmap: Bitmap, jxl: Boolean, saida: OutputStream) {
    if (jxl) JpegXl.gravar(bitmap, 100, saida)
    else check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, saida))
}

@Composable
internal fun AjustesDeVideo(fonte: Fonte, estado: EstadoDoPlayer, valor: GeometriaDoVideo, mudar: (GeometriaDoVideo) -> Unit) {
    val contexto = LocalContext.current
    val escopo = rememberCoroutineScope()
    var aberto by remember { mutableStateOf(false) }
    var ocupado by remember { mutableStateOf(false) }
    var erro by remember { mutableStateOf(false) }
    var previsualizacao by remember { mutableStateOf<Bitmap?>(null) }
    var capturaEm by remember { mutableStateOf(0) }
    val cache = remember { linkedMapOf<Int, Bitmap>() }
    fun salvarQuadro(destino: android.net.Uri?, jxl: Boolean) {
        if (destino != null && destino != fonte.uri) escopo.launch {
            ocupado = true
            erro = false
            try {
                val bitmap = quadroDoPlayer(contexto, fonte.uri, capturaEm, 4096) ?: error("Quadro indisponível")
                withContext(Dispatchers.IO) {
                    try {
                        requireNotNull(contexto.contentResolver.openOutputStream(destino, "wt")).use {
                            gravarQuadroDoPlayer(bitmap, jxl, it)
                        }
                    } finally { bitmap.recycle() }
                }
            } catch (cancelado: CancellationException) { throw cancelado }
            catch (_: Exception) { erro = true }
            finally { ocupado = false }
        }
    }
    val salvar = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { salvarQuadro(it, false) }
    val salvarJxl = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/jxl")) { salvarQuadro(it, true) }
    OutlinedButton(onClick = { aberto = !aberto }) { Text(traduz("Ajustes de vídeo")) }
    if (!aberto) return
    val formatos = listOf("Original", "Conter", "Preencher", "Esticar", "4:3", "16:9", "16:10", "21:9", "1:1", "9:16", "Proporção personalizada")
    EscolherNoPlayer(traduz("Enquadramento") + " · " + traduz(valor.aspecto), true, formatos, { traduz(it) }) { mudar(valor.copy(aspecto = it)) }
    if (valor.aspecto == "Proporção personalizada") ReguaDoVideo("Proporção personalizada", valor.personalizado, .25f..4f) {
        mudar(valor.copy(personalizado = it))
    }
    ReguaDoVideo("Zoom", valor.zoom, 1f..4f) { mudar(valor.copy(zoom = it)) }
    ReguaDoVideo("Deslocamento horizontal", valor.x, -.5f.. .5f) { mudar(valor.copy(x = it)) }
    ReguaDoVideo("Deslocamento vertical", valor.y, -.5f.. .5f) { mudar(valor.copy(y = it)) }
    ReguaDoVideo("Recorte visual", valor.recorte, 0f.. .4f) { mudar(valor.copy(recorte = it)) }
    ReguaDoVideo("Brilho", valor.brilho, -.5f.. .5f) { mudar(valor.copy(brilho = it)) }
    ReguaDoVideo("Contraste", valor.contraste, .5f..2f) { mudar(valor.copy(contraste = it)) }
    ReguaDoVideo("Saturação", valor.saturacao, 0f..2f) { mudar(valor.copy(saturacao = it)) }
    ReguaDoVideo("Temperatura", valor.temperatura, -1f..1f) { mudar(valor.copy(temperatura = it)) }
    ReguaDoVideo("Matiz", valor.matiz, -180f..180f) { mudar(valor.copy(matiz = it)) }
    if (Build.VERSION.SDK_INT >= 33) {
        ReguaDoVideo("Gama", valor.gama, .4f..2.5f) { mudar(valor.copy(gama = it)) }
        ReguaDoVideo("Nitidez", valor.nitidez, 0f..1f) { mudar(valor.copy(nitidez = it)) }
        ReguaDoVideo("Redução de ruído", valor.ruido, 0f..1f) { mudar(valor.copy(ruido = it)) }
        OutlinedButton(onClick = { mudar(valor.copy(desentrelacar = !valor.desentrelacar)) }) {
            Text(traduz("Desentrelaçar") + if (valor.desentrelacar) " ✓" else "")
        }
    }
    EscolherNoPlayer(traduz("Cor das barras"), true, listOf("Preto" to Color.Black, "Branco" to Color.White, "Cinza" to Color.Gray),
        { traduz(it.first) }) { mudar(valor.copy(barras = it.second)) }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { mudar(valor.copy(angulo = (valor.angulo + 90) % 360)) }) { Text(traduz("Girar 90°")) }
        OutlinedButton(onClick = { mudar(valor.copy(espelho = !valor.espelho)) }) { Text(traduz("Espelhar") + if (valor.espelho) " ✓" else "") }
        OutlinedButton(onClick = { mudar(valor.copy(comparar = !valor.comparar)) }) {
            Text(traduz("Comparar com o original") + if (valor.comparar) " ✓" else "")
        }
        OutlinedButton(onClick = { mudar(GeometriaDoVideo()) }) { Text(traduz("Restaurar vídeo")) }
    }
    OutlinedButton(enabled = estado.pronto && !ocupado, onClick = {
        val posicao = estado.posicao
        val chave = posicao / 1000
        val existente = cache[chave]
        if (existente != null) previsualizacao = existente else escopo.launch {
            ocupado = true
            erro = false
            try {
                val imagem = quadroDoPlayer(contexto, fonte.uri, posicao, 160) ?: error("Quadro indisponível")
                if (cache.size >= 12) cache.remove(cache.keys.first())
                cache[chave] = imagem
                previsualizacao = imagem
            } catch (cancelado: CancellationException) { throw cancelado }
            catch (_: Exception) { erro = true }
            finally { ocupado = false }
        }
    }) { Text(traduz("Prévia da posição")) }
    previsualizacao?.let { Image(it.asImageBitmap(), traduz("Prévia da posição"), Modifier.width(160.dp)) }
    OutlinedButton(enabled = estado.pronto && !ocupado, onClick = { capturaEm = estado.posicao; salvar.launch("quadro.png") }) {
        Text(traduz("Salvar quadro em PNG"))
    }
    OutlinedButton(enabled = estado.pronto && !ocupado, onClick = { capturaEm = estado.posicao; salvarJxl.launch("quadro.jxl") }) {
        Text(traduz("Salvar quadro em JPEG XL"))
    }
    if (erro) Text(traduz("Não foi possível obter o quadro."))
}

@Composable
private fun ReguaDoVideo(nome: String, valor: Float, alcance: ClosedFloatingPointRange<Float>, mudar: (Float) -> Unit) {
    Text("${traduz(nome)} · ${"%.2f".format(valor)}")
    Slider(value = valor, onValueChange = mudar, valueRange = alcance)
}
