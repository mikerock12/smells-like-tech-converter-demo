package br.com.smellsliketech.converter.player

import android.graphics.Bitmap
import android.graphics.Color
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import br.com.smellsliketech.converter.conversao.ffmpeg.Ffmpeg
import br.com.smellsliketech.converter.traduz
import com.awxkee.jxlcoder.JxlAnimatedEncoder
import com.awxkee.jxlcoder.JxlChannelsConfiguration
import com.awxkee.jxlcoder.JxlCompressionOption
import com.awxkee.jxlcoder.JxlDecodingSpeed
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private class CacheDeTiles {
    private val valores = LinkedHashMap<String, Bitmap>()

    init { br.com.smellsliketech.converter.MemoriaDoApp.registrar(this) { it.limpar() } }
    fun obter(bitmap: Bitmap, x: Int, y: Int, largura: Int, altura: Int): Bitmap {
        val chave = "$x:$y:$largura:$altura"
        valores[chave]?.let { return it }
        val tile = Bitmap.createBitmap(bitmap, x, y, largura, altura)
        valores[chave] = tile
        while (valores.size > 16) valores.remove(valores.keys.first())
        return tile
    }
    fun limpar() { valores.clear() }
}

@Composable
internal fun VisualizadorDeImagem(fonte: Fonte, aoEditar: () -> Unit, aoConverter: () -> Unit,
    aoTocarNoVisor: () -> Unit, montar: @Composable (PartesDoPlayer) -> Unit) {
    val contexto = LocalContext.current
    val densidade = LocalDensity.current.density
    val escopo = rememberCoroutineScope()
    var imagem by remember(fonte) { mutableStateOf<ImagemAberta?>(null) }
    var erro by remember(fonte) { mutableStateOf<String?>(null) }
    var pagina by remember(fonte) { mutableIntStateOf(0) }
    var tocando by remember(fonte) { mutableStateOf(false) }
    var repetir by remember(fonte) { mutableStateOf(true) }
    var velocidade by remember(fonte) { mutableStateOf(1f) }
    var zoom by remember(fonte) { mutableStateOf(1f) }
    var rotacao by remember(fonte) { mutableIntStateOf(0) }
    var espelhar by remember(fonte) { mutableStateOf(false) }
    var xadrez by remember(fonte) { mutableStateOf(true) }
    var grade by remember(fonte) { mutableStateOf(false) }
    var lupa by remember(fonte) { mutableStateOf(false) }
    var comparar by remember(fonte) { mutableStateOf(false) }
    var exposicao by remember(fonte) { mutableStateOf(0f) }
    var gama by remember(fonte) { mutableStateOf(1f) }
    var temperatura by remember(fonte) { mutableStateOf(0f) }
    var slideshow by remember(fonte) { mutableStateOf(false) }
    var duracaoSlide by remember(fonte) { mutableStateOf(3f) }
    var pan by remember(fonte) { mutableStateOf(Offset.Zero) }
    var pixel by remember(fonte) { mutableStateOf<String?>(null) }
    var tamanho by remember(fonte) { mutableStateOf(Offset.Zero) }
    var caixa by remember(fonte) { mutableStateOf(Offset.Zero) }
    var tiles by remember(fonte) { mutableStateOf<List<Pair<Triple<Int, Int, Pair<Int, Int>>, Bitmap>>>(emptyList()) }
    var removerMetadados by remember(fonte) { mutableStateOf(false) }
    val cache = remember(fonte) { CacheDeTiles() }
    var geracao by remember(fonte) { mutableIntStateOf(0) }

    LaunchedEffect(fonte) {
        geracao++
        erro = null
        imagem = null
        pagina = 0
        zoom = 1f
        pan = Offset.Zero
        try {
            val aberta = DecodificadorDeImagem.abrir(contexto, fonte)
            imagem = aberta
            tocando = aberta.animada
        } catch (cancelado: CancellationException) { throw cancelado }
        catch (falha: Exception) { erro = falha.message ?: "Não foi possível abrir a imagem." }
    }
    val atual = imagem?.quadros?.getOrNull(pagina)?.bitmap
    LaunchedEffect(tocando, pagina, imagem, slideshow, velocidade, duracaoSlide, repetir) {
        val aberta = imagem ?: return@LaunchedEffect
        if (aberta.quadros.size < 2 || (!tocando && !slideshow)) return@LaunchedEffect
        val duracao = if (slideshow) duracaoSlide * 1000 else aberta.quadros[pagina].duracaoMs.toFloat().coerceAtLeast(100f) / velocidade
        delay(duracao.toLong().coerceAtLeast(16))
        if (pagina + 1 < aberta.quadros.size) pagina++ else if (repetir || slideshow) pagina = 0 else tocando = false
    }
    LaunchedEffect(zoom, pan, atual, comparar) {
        val bitmap = atual ?: return@LaunchedEffect
        val original = imagem ?: return@LaunchedEffect
        if (zoom < 2 || comparar || original.largura.toLong() * original.altura <= 16L * 1024 * 1024) {
            tiles = emptyList()
            return@LaunchedEffect
        }
        val centroX = (bitmap.width / 2 - pan.x / zoom).toInt()
        val centroY = (bitmap.height / 2 - pan.y / zoom).toInt()
        tiles = PlanoDeTiles.gerar(bitmap.width, bitmap.height, centroX, centroY).map { tile ->
            tile to cache.obter(bitmap, tile.first * 512, tile.second * 512, tile.third.first, tile.third.second)
        }
    }

    val aberta = imagem
    val exportar = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { destino ->
        if (destino == null) return@rememberLauncherForActivityResult
        escopo.launch {
            try {
                withContext(Dispatchers.IO) { exportarCopia(contexto, fonte, imagem, destino, removerMetadados) }
            } catch (cancelado: CancellationException) { throw cancelado }
            catch (falha: Exception) { erro = falha.message }
        }
    }
    // Girada a 90° ou 270°, a imagem encaixada (ContentScale.Fit) passaria da área: reduz até caber inteira.
    val giro = atual?.let {
        val reta = ZoomDaImagem.encaixe(caixa.x.toDouble(), caixa.y.toDouble(), it.width.toDouble(), it.height.toDouble(), 0.0, ampliar = true)
        val girada = ZoomDaImagem.encaixe(caixa.x.toDouble(), caixa.y.toDouble(), it.width.toDouble(), it.height.toDouble(), rotacao.toDouble(), ampliar = true)
        (girada / reta).toFloat()
    } ?: 1f
    fun transformar(escala: Float) = Modifier.graphicsLayer {
        translationX = pan.x; translationY = pan.y; scaleX = escala * giro * if (espelhar) -1 else 1; scaleY = escala * giro; rotationZ = rotacao.toFloat()
    }
    /** Amplia ou reduz em torno de um ponto da área (dedos, cursor, toque duplo), mantendo esse ponto no lugar. */
    fun ampliarEm(ponto: Offset, fator: Double) {
        val estado = ZoomDaImagem.noPonto(zoom.toDouble(), pan.x.toDouble(), pan.y.toDouble(),
            (ponto.x - caixa.x / 2).toDouble(), (ponto.y - caixa.y / 2).toDouble(), fator, .1, 16.0)
        zoom = estado.zoom.toFloat()
        pan = Offset(estado.panX.toFloat(), estado.panY.toFloat())
    }
    montar(PartesDoPlayer(
        visor = { telaCheia ->
            // Ao entrar ou sair da tela cheia, a imagem volta a aparecer inteira.
            LaunchedEffect(telaCheia) { zoom = 1f; pan = Offset.Zero }
            Box(Modifier.fillMaxSize().clipToBounds()
                .onSizeChanged { caixa = Offset(it.width.toFloat(), it.height.toFloat()) }
                .pointerInput(fonte) { detectTapGestures(onTap = { aoTocarNoVisor() }, onDoubleTap = { ponto ->
                    if (zoom > 1.05f) { zoom = 1f; pan = Offset.Zero } else ampliarEm(ponto, 2.5 / zoom)
                }) }
                .pointerInput(fonte) {
                    // A imagem abre inteira (zoom 1). Pinça amplia no ponto entre os dedos e arrasto move;
                    // o zoom fica entre 10% e 1600% da imagem inteira.
                    detectTransformGestures { centro, deslocamento, escala, _ ->
                        if (escala != 1f) ampliarEm(centro, escala.toDouble())
                        if (zoom > 1f) pan += deslocamento
                    }
                }
                .pointerInput(fonte) {
                    // Roda do mouse (tablets, Chromebooks): amplia no ponto do cursor.
                    awaitPointerEventScope {
                        while (true) {
                            val evento = awaitPointerEvent()
                            if (evento.type != PointerEventType.Scroll) continue
                            val mudanca = evento.changes.firstOrNull() ?: continue
                            ampliarEm(mudanca.position, ZoomDaImagem.fatorDaRoda(-mudanca.scrollDelta.y.toDouble()))
                            evento.changes.forEach { it.consume() }
                        }
                    }
                }
                .semantics { contentDescription = fonte.nome }) {
                if (xadrez && !telaCheia) Canvas(Modifier.matchParentSize()) {
                    val lado = 24.dp.toPx()
                    for (y in 0 until (size.height / lado).toInt() + 1) for (x in 0 until (size.width / lado).toInt() + 1) {
                        drawRect(if ((x + y) % 2 == 0) androidx.compose.ui.graphics.Color(0xFF888888) else androidx.compose.ui.graphics.Color(0xFF666666),
                            topLeft = Offset(x * lado, y * lado), size = androidx.compose.ui.geometry.Size(lado, lado))
                    }
                }
                erro?.let { Text(traduz(it), color = MaterialTheme.colorScheme.error, modifier = Modifier.align(Alignment.Center)) }
                if (aberta == null && erro == null) Text(traduz("Decodificando imagem…"),
                    color = if (telaCheia) androidx.compose.ui.graphics.Color.White else androidx.compose.ui.graphics.Color.Unspecified,
                    modifier = Modifier.align(Alignment.Center))
                if (aberta != null && atual != null) {
                    val ajustado = if (comparar || exposicao != 0f || gama != 1f || temperatura != 0f) remember(atual, exposicao, gama, temperatura) {
                        EfeitosDaImagem.aplicar(atual, exposicao, gama, temperatura)
                    } else atual
                    if (tiles.isNotEmpty() && !comparar) Box(transformar(zoom)) {
                        for ((tile, bitmap) in tiles) Image(bitmap.asImageBitmap(), aberta.formato,
                            Modifier.absoluteOffset((tile.first * 512 / densidade).dp, (tile.second * 512 / densidade).dp).size((512 / densidade).dp))
                    } else Row(horizontalArrangement = Arrangement.Center, modifier = Modifier.fillMaxSize()) {
                        if (comparar) Image(atual.asImageBitmap(), aberta.formato, Modifier.weight(1f).fillMaxHeight().then(transformar(zoom)))
                        Image(ajustado.asImageBitmap(), aberta.formato, Modifier.weight(1f).fillMaxHeight().then(transformar(zoom))
                            .onSizeChanged { tamanho = Offset(it.width.toFloat(), it.height.toFloat()) }.pointerInput(lupa, atual) {
                            if (!lupa) return@pointerInput
                            awaitPointerEventScope {
                                while (true) {
                                    val evento = awaitPointerEvent()
                                    val posicao = evento.changes.first().position
                                    val x = (posicao.x / tamanho.x.coerceAtLeast(1f) * atual.width).toInt().coerceIn(0, atual.width - 1)
                                    val y = (posicao.y / tamanho.y.coerceAtLeast(1f) * atual.height).toInt().coerceIn(0, atual.height - 1)
                                    val cor = atual.getPixel(x, y)
                                    pixel = "x=$x, y=$y · RGB(${Color.red(cor)}, ${Color.green(cor)}, ${Color.blue(cor)}) · A=${Color.alpha(cor)} · #${"%06X".format(cor and 0xFFFFFF)}"
                                }
                            }
                        })
                    }
                }
                if (grade && zoom >= 8) Canvas(Modifier.matchParentSize()) {
                    val passo = 8.dp.toPx()
                    for (x in 0 until (size.width / passo).toInt()) drawLine(androidx.compose.ui.graphics.Color.Black, Offset(x * passo, 0f), Offset(x * passo, size.height), 1f)
                    for (y in 0 until (size.height / passo).toInt()) drawLine(androidx.compose.ui.graphics.Color.Black, Offset(0f, y * passo), Offset(size.width, y * passo), 1f)
                }
            }
        },
        sobreposicao = {
            FileiraDeBotoesRedondos {
                BotaoRedondoDeIcone(IconeDoPlayer.GIRAR, traduz("Girar")) { rotacao = (rotacao + 90) % 360; zoom = 1f; pan = Offset.Zero }
                BotaoRedondoDeIcone(IconeDoPlayer.ESPELHAR, traduz("Espelhar")) { espelhar = !espelhar }
                BotaoRedondoDeIcone(IconeDoPlayer.AJUSTAR, traduz("Ajustar")) { zoom = 1f; pan = Offset.Zero }
                BotaoRedondoDeIcone(IconeDoPlayer.COMPARAR, traduz("Antes/depois")) { comparar = !comparar }
                if ((aberta?.quadros?.size ?: 0) > 1) BotaoRedondoDeIcone(if (tocando) IconeDoPlayer.PAUSAR else IconeDoPlayer.TOCAR, traduz(if (tocando) "Pausar" else "Reproduzir")) { tocando = !tocando }
                BotaoRedondoDeIcone(IconeDoPlayer.EDITAR, traduz("Abrir no Editor de Imagem"), aoTocar = aoEditar)
            }
        },
        ajustes = ajustes@{
            if (aberta == null) return@ajustes
            AjusteNumerado(traduz("Zoom"), zoom * 100f, 10f..1600f, 10f, { "${it.toInt()}%" }) { zoom = it / 100f }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = { zoom = 1f; pan = Offset.Zero }) { Text(traduz("Ajustar")) }
                OutlinedButton(onClick = { rotacao = (rotacao + 90) % 360; zoom = 1f; pan = Offset.Zero }) { Text(traduz("Girar")) }
                OutlinedButton(onClick = { espelhar = !espelhar }) { Text(traduz("Espelhar")) }
                OutlinedButton(onClick = { xadrez = !xadrez }) { Text(traduz("Xadrez de fundo")) }
                OutlinedButton(onClick = { grade = !grade }) { Text(traduz("Grade de pixels")) }
                OutlinedButton(onClick = { lupa = !lupa; pixel = null }) { Text(traduz("Lupa e conta-gotas")) }
                OutlinedButton(onClick = { comparar = !comparar }) { Text(traduz("Antes/depois")) }
            }
            AjusteNumerado(traduz("Exposição"), exposicao, -2f..2f, .05f, { "%.2f".format(it) }) { exposicao = it }
            AjusteNumerado(traduz("Gama"), gama, .5f..2f, .05f, { "%.2f".format(it) }) { gama = it }
            AjusteNumerado(traduz("Temperatura"), temperatura, -100f..100f, 1f, { it.toInt().toString() }) { temperatura = it }
            if (aberta.quadros.size > 1) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = { tocando = !tocando }) { Text(traduz(if (tocando) "Pausar" else "Reproduzir")) }
                    OutlinedButton(enabled = pagina > 0, onClick = { tocando = false; pagina-- }) { Text(traduz("Quadro anterior")) }
                    OutlinedButton(enabled = pagina + 1 < aberta.quadros.size, onClick = { tocando = false; pagina++ }) { Text(traduz("Próximo quadro")) }
                    Text("${pagina + 1} / ${aberta.quadros.size}${aberta.quadros[pagina].duracaoMs.takeIf { it > 0 }?.let { " · $it ms" }.orEmpty()}")
                    OutlinedButton(onClick = { repetir = !repetir }) { Text(traduz("Repetir") + if (repetir) " ✓" else "") }
                    SeletorDeVelocidade(velocidade, habilitado = true, claro = false) { velocidade = it }
                    OutlinedButton(onClick = { slideshow = !slideshow }) { Text(traduz("Slideshow") + if (slideshow) " ✓" else "") }
                }
                AjusteNumerado(traduz("Tempo de cada slide"), duracaoSlide, 1f..60f, 1f, { "${it.toInt()} s" }) { duracaoSlide = it }
            }
            pixel?.let { Text(it) }
            Histograma(atual)
            var mostrarMetadados by remember(fonte) { mutableStateOf(false) }
            OutlinedButton(onClick = { mostrarMetadados = !mostrarMetadados }) { Text(traduz("Metadados e informações da imagem")) }
            if (mostrarMetadados) Column {
                Text("${aberta.formato}\n${aberta.largura} × ${aberta.altura} · ${aberta.profundidade ?: "?"} bits" +
                    (if (aberta.hdr) " · float/HDR · prévia SDR com tone mapping" else "") +
                    "\n${traduz("Alfa")}: ${aberta.alfa} · ${traduz("Tons de cinza")}: ${aberta.tonsDeCinza} · ${traduz("Quadros")}: ${aberta.quadros.size}" +
                    "\n${traduz("Espaço de cor")}: ${aberta.espacoDeCor} · ICC: ${aberta.icc ?: "—"}" +
                    (if (aberta.previaEmbutida) "\n${traduz("Prévia embutida")}: ${traduz("sim")}" else "") +
                    (aberta.exif.takeIf { it.isNotEmpty() }?.entries?.joinToString("\n", prefix = "\n") { "${it.key}: ${it.value}" } ?: "") +
                    (aberta.xmp?.let { "\nXMP: $it" } ?: "") + (aberta.iptc?.let { "\nIPTC: $it" } ?: "") +
                    (aberta.gps?.let { "\nGPS: $it" } ?: ""))
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = aoEditar) { Text(traduz("Abrir no Editor de Imagem")) }
                OutlinedButton(onClick = aoConverter) { Text(traduz("Converter imagem")) }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(removerMetadados, { removerMetadados = it })
                Text(traduz("Remover metadados na cópia"), Modifier.weight(1f))
                Button(onClick = { exportar.launch(if (removerMetadados) fonte.nome.replace(Regex("(\\.[^.]+)$"), "-sem-metadados$1") else fonte.nome) }) {
                    Text(traduz("Exportar cópia"))
                }
            }
        },
    ))
}

@Composable
private fun Histograma(bitmap: Bitmap?) {
    if (bitmap == null || bitmap.width.toLong() * bitmap.height > 32L * 1024 * 1024) return
    val bins = remember(bitmap) {
        val red = IntArray(256)
        val green = IntArray(256)
        val blue = IntArray(256)
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        for (cor in pixels) {
            red[Color.red(cor)]++
            green[Color.green(cor)]++
            blue[Color.blue(cor)]++
        }
        Triple(red, green, blue)
    }
    Canvas(Modifier.fillMaxWidth().heightIn(100.dp)) {
        val cores = listOf(androidx.compose.ui.graphics.Color.Red, androidx.compose.ui.graphics.Color.Green, androidx.compose.ui.graphics.Color.Blue)
        for ((indice, valores) in listOf(bins.first, bins.second, bins.third).withIndex()) {
            val maior = max(1, valores.max())
            for (x in 0 until 256) {
                val altura = valores[x] / maior.toFloat() * size.height
                drawRect(cores[indice], topLeft = Offset(x * 2f, size.height - altura), size = androidx.compose.ui.geometry.Size(2f, altura), alpha = .55f)
            }
        }
    }
}

private suspend fun exportarCopia(contexto: android.content.Context, fonte: Fonte, imagem: ImagemAberta?, destino: android.net.Uri, remover: Boolean) {
    if (!remover) {
        contexto.contentResolver.openInputStream(fonte.uri)!!.use { entrada ->
            contexto.contentResolver.openOutputStream(destino, "wt")!!.use { saida -> entrada.copyTo(saida) }
        }
        return
    }
    if (fonte.formato == 0x30b) {
        val original = contexto.contentResolver.openInputStream(fonte.uri)!!.use { it.readBounded(2 * 1024 * 1024 + 1) }
        require(original.size <= 2 * 1024 * 1024)
        contexto.contentResolver.openOutputStream(destino, "wt")!!.use { it.write(SvgDoPlayer.sanitizar(String(original, Charsets.UTF_8)).toByteArray()) }
        return
    }
    if (fonte.formato == 0x305 && imagem != null) {
        val primeiro = imagem.quadros.first().bitmap
        val bytes = if (imagem.quadros.size == 1) {
            com.awxkee.jxlcoder.JxlCoder.encode(primeiro, JxlChannelsConfiguration.RGBA, JxlCompressionOption.LOSSLESS,
                com.awxkee.jxlcoder.JxlEffort.LIGHTNING, 100, JxlDecodingSpeed.SLOWEST)
        } else {
            JxlAnimatedEncoder(primeiro.width, primeiro.height, 0, JxlChannelsConfiguration.RGBA,
                JxlCompressionOption.LOSSLESS, effort = 1, quality = 100, decodingSpeed = JxlDecodingSpeed.SLOWEST).use { encoder ->
                    for (quadro in imagem.quadros) encoder.addFrame(quadro.bitmap, quadro.duracaoMs)
                    encoder.encode()
                }
        }
        contexto.contentResolver.openOutputStream(destino, "wt")!!.use { it.write(bytes) }
        return
    }
    val entrada = br.com.smellsliketech.converter.conversao.Entrada(fonte.uri, fonte.nome,
        br.com.smellsliketech.converter.conversao.Tipo.IMAGEM, 0)
    val temporario = File.createTempFile("player-sem-metadados-", ".${entrada.extensao.ifBlank { "png" }}", contexto.cacheDir)
    try {
        Ffmpeg.comCopia(contexto, entrada) { copia ->
            Ffmpeg.executar(contexto, listOf("-hide_banner", "-nostdin", "-v", "error", "-y", "-i", copia.absolutePath,
                "-map_metadata", "-1", "-c", "copy", temporario.absolutePath), null)
        }
        contexto.contentResolver.openOutputStream(destino, "wt")!!.use { saida -> temporario.inputStream().use { it.copyTo(saida) } }
    } finally { temporario.delete() }
}
