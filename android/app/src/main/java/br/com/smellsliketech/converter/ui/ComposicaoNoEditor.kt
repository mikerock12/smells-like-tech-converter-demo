package br.com.smellsliketech.converter.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import br.com.smellsliketech.converter.imagem.ComposicaoDaImagem
import br.com.smellsliketech.converter.imagem.ComposicaoDaImagem.Area
import br.com.smellsliketech.converter.traduz
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** O recorte sendo desenhado na tela: forma, área (px do documento), contorno livre e proporção travada. */
internal class EstadoDoRecorte(val largura: Int, val altura: Int) {
    var forma by mutableStateOf("retangulo")
    var area by mutableStateOf(Area(largura * .1, altura * .1, largura * .9, altura * .9))
    var contorno by mutableStateOf(emptyList<Offset>())
    /** Largura ÷ altura travada, ou nula para livre. */
    var proporcao by mutableStateOf<Double?>(null)

    val pronto get() = forma != "livre" || contorno.size >= 3

    fun escolherForma(nova: String) {
        forma = nova
        contorno = emptyList()
        travar(if (nova == "circulo") 1.0 else null)
    }

    /** Trava a proporção e centraliza a maior área dela que cabe (com uma folga). */
    fun travar(razao: Double?) {
        proporcao = razao
        if (razao == null) return
        val (w, h) = if (largura.toDouble() / altura > razao) altura * razao to altura.toDouble() else largura.toDouble() to largura / razao
        val lw = w * .9
        val lh = h * .9
        area = Area((largura - lw) / 2, (altura - lh) / 2, (largura + lw) / 2, (altura + lh) / 2)
    }

    /** Ajuste fino: move uma borda (0 esquerda, 1 topo, 2 direita, 3 base) em [passo] px. */
    fun empurrar(borda: Int, passo: Double) {
        val a = area
        val minimo = 1.0
        area = when (borda) {
            0 -> a.copy(esquerda = (a.esquerda + passo).coerceIn(0.0, a.direita - minimo))
            1 -> a.copy(topo = (a.topo + passo).coerceIn(0.0, a.base - minimo))
            2 -> a.copy(direita = (a.direita + passo).coerceIn(a.esquerda + minimo, largura.toDouble()))
            else -> a.copy(base = (a.base + passo).coerceIn(a.topo + minimo, altura.toDouble()))
        }
        if (proporcao != null) proporcao = null
    }
}

private enum class Alca { MOVER, NO, NE, SO, SE, N, S, O, L }

/**
 * Por cima da prévia: escurece o que sai, desenha a forma com alças quadradas nos cantos e nos lados
 * e deixa arrastar (mover, esticar) ou, no modo livre, desenhar o contorno com o dedo.
 */
@Composable
internal fun SobreposicaoDoRecorte(estado: EstadoDoRecorte, modifier: Modifier = Modifier) {
    var tela by remember { mutableStateOf(IntSize.Zero) }
    val largura = estado.largura.toFloat()
    val altura = estado.altura.toFloat()
    fun escala() = min(tela.width / largura, tela.height / altura)
    fun origem(s: Float) = Offset((tela.width - largura * s) / 2, (tela.height - altura * s) / 2)
    val alcance = with(androidx.compose.ui.platform.LocalDensity.current) { 28.dp.toPx() }
    val atual by rememberUpdatedState(estado)
    Box(modifier.fillMaxSize().onSizeChanged { tela = it }
        .semantics { contentDescription = traduz("Área do recorte: arraste as alças para ajustar") }
        .pointerInput(estado.forma, tela) {
            val s0 = escala()
            if (s0 <= 0f) return@pointerInput
            var alca: Alca? = null
            var anterior = Offset.Zero
            val traco = mutableListOf<Offset>()
            fun doc(p: Offset): Offset {
                val s = escala()
                val o = origem(s)
                return Offset(((p.x - o.x) / s).coerceIn(0f, largura), ((p.y - o.y) / s).coerceIn(0f, altura))
            }
            detectDragGestures(
                onDragStart = { p ->
                    val e = atual
                    if (e.forma == "livre") {
                        traco.clear(); traco += doc(p); e.contorno = traco.toList(); return@detectDragGestures
                    }
                    val s = escala()
                    val o = origem(s)
                    val a = e.area
                    val l = o.x + a.esquerda.toFloat() * s
                    val t = o.y + a.topo.toFloat() * s
                    val r = o.x + a.direita.toFloat() * s
                    val b = o.y + a.base.toFloat() * s
                    val pontos = listOf(Alca.NO to Offset(l, t), Alca.NE to Offset(r, t), Alca.SO to Offset(l, b), Alca.SE to Offset(r, b),
                        Alca.N to Offset((l + r) / 2, t), Alca.S to Offset((l + r) / 2, b), Alca.O to Offset(l, (t + b) / 2), Alca.L to Offset(r, (t + b) / 2))
                    alca = pontos.minByOrNull { (it.second - p).getDistance() }?.takeIf { (it.second - p).getDistance() <= alcance }?.first
                        ?: if (p.x in l..r && p.y in t..b) Alca.MOVER else null
                    anterior = doc(p)
                },
                onDrag = { mudanca, _ ->
                    val e = atual
                    if (e.forma == "livre") {
                        val novo = doc(mudanca.position)
                        if ((novo - traco.last()).getDistance() >= 2f / escala().coerceAtLeast(.01f) && traco.size < 1500) {
                            traco += novo; e.contorno = traco.toList()
                        }
                        return@detectDragGestures
                    }
                    val qual = alca ?: return@detectDragGestures
                    val agora = doc(mudanca.position)
                    val d = agora - anterior
                    anterior = agora
                    e.area = arrastar(e, qual, d.x.toDouble(), d.y.toDouble())
                },
                onDragEnd = { alca = null },
                onDragCancel = { alca = null },
            )
        }) {
        Canvas(Modifier.fillMaxSize()) {
            val s = min(size.width / largura, size.height / altura)
            val o = Offset((size.width - largura * s) / 2, (size.height - altura * s) / 2)
            val a = estado.area
            val ret = Rect(o.x + a.esquerda.toFloat() * s, o.y + a.topo.toFloat() * s, o.x + a.direita.toFloat() * s, o.y + a.base.toFloat() * s)
            val fora = Path().apply {
                fillType = PathFillType.EvenOdd
                addRect(Rect(o, Size(largura * s, altura * s)))
                when (estado.forma) {
                    "circulo" -> addOval(ret)
                    "livre" -> if (estado.contorno.size >= 3) {
                        estado.contorno.forEachIndexed { i, p -> val q = o + p * s; if (i == 0) moveTo(q.x, q.y) else lineTo(q.x, q.y) }
                        close()
                    }
                    else -> addRect(ret)
                }
            }
            drawPath(fora, Color.Black.copy(alpha = .55f))
            val branco = Color.White
            val linha = 2.dp.toPx()
            if (estado.forma == "livre") {
                if (estado.contorno.size >= 2) {
                    val p = Path()
                    estado.contorno.forEachIndexed { i, q -> val t = o + q * s; if (i == 0) p.moveTo(t.x, t.y) else p.lineTo(t.x, t.y) }
                    drawPath(p, branco, style = Stroke(linha))
                }
                return@Canvas
            }
            if (estado.forma == "circulo") {
                drawOval(branco, ret.topLeft, ret.size, style = Stroke(linha))
                drawRect(branco.copy(alpha = .45f), ret.topLeft, ret.size, style = Stroke(1.dp.toPx()))
            } else {
                drawRect(branco, ret.topLeft, ret.size, style = Stroke(linha))
                // Terços, para ajudar a compor.
                for (k in 1..2) {
                    val x = ret.left + ret.width * k / 3
                    val y = ret.top + ret.height * k / 3
                    drawLine(branco.copy(alpha = .4f), Offset(x, ret.top), Offset(x, ret.bottom), 1.dp.toPx())
                    drawLine(branco.copy(alpha = .4f), Offset(ret.left, y), Offset(ret.right, y), 1.dp.toPx())
                }
            }
            val lado = 14.dp.toPx()
            listOf(ret.topLeft, ret.topRight, ret.bottomLeft, ret.bottomRight,
                Offset(ret.center.x, ret.top), Offset(ret.center.x, ret.bottom), Offset(ret.left, ret.center.y), Offset(ret.right, ret.center.y))
                .forEachIndexed { i, c ->
                    val l = if (i < 4) lado else lado * .75f
                    drawRect(Color(0xFF1C1C22), c - Offset(l / 2 + 1, l / 2 + 1), Size(l + 2, l + 2))
                    drawRect(branco, c - Offset(l / 2, l / 2), Size(l, l))
                }
        }
    }
}

/** A nova área depois de arrastar uma alça em (dx, dy) px do documento, presa à tela e à proporção. */
private fun arrastar(e: EstadoDoRecorte, alca: Alca, dx: Double, dy: Double): Area {
    val a = e.area
    val w = e.largura.toDouble()
    val h = e.altura.toDouble()
    val minimo = max(8.0, min(w, h) * .02)
    if (alca == Alca.MOVER) {
        val mx = dx.coerceIn(-a.esquerda, w - a.direita)
        val my = dy.coerceIn(-a.topo, h - a.base)
        return Area(a.esquerda + mx, a.topo + my, a.direita + mx, a.base + my)
    }
    var l = a.esquerda; var t = a.topo; var r = a.direita; var b = a.base
    if (alca in listOf(Alca.NO, Alca.SO, Alca.O)) l = (l + dx).coerceIn(0.0, r - minimo)
    if (alca in listOf(Alca.NE, Alca.SE, Alca.L)) r = (r + dx).coerceIn(l + minimo, w)
    if (alca in listOf(Alca.NO, Alca.NE, Alca.N)) t = (t + dy).coerceIn(0.0, b - minimo)
    if (alca in listOf(Alca.SO, Alca.SE, Alca.S)) b = (b + dy).coerceIn(t + minimo, h)
    val razao = e.proporcao ?: return Area(l, t, r, b)
    // Com a proporção travada, a borda que mais andou manda e a outra acompanha, ancorada no lado oposto.
    val horizontal = alca in listOf(Alca.O, Alca.L) || (alca !in listOf(Alca.N, Alca.S) && abs(dx) >= abs(dy))
    if (horizontal) {
        val nh = (r - l) / razao
        when (alca) {
            Alca.NO, Alca.NE -> t = b - nh
            Alca.SO, Alca.SE -> b = t + nh
            else -> { val c = (a.topo + a.base) / 2; t = c - nh / 2; b = c + nh / 2 }
        }
    } else {
        val nw = (b - t) * razao
        when (alca) {
            Alca.NO, Alca.SO -> l = r - nw
            Alca.NE, Alca.SE -> r = l + nw
            else -> { val c = (a.esquerda + a.direita) / 2; l = c - nw / 2; r = c + nw / 2 }
        }
    }
    // Se passou da tela, fica a área anterior (nada de esticar fora da proporção).
    return if (l < -0.5 || t < -0.5 || r > w + .5 || b > h + .5 || r - l < minimo || b - t < minimo) a
    else Area(l.coerceAtLeast(0.0), t.coerceAtLeast(0.0), r.coerceAtMost(w), b.coerceAtMost(h))
}

/** Linha de ajuste fino: rótulo, −, valor e +. */
@Composable
internal fun AjusteFinoDoEditor(rotulo: String, valor: String, livre: Boolean, menos: () -> Unit, mais: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(traduz(rotulo), modifier = Modifier.weight(1f))
        OutlinedButton(onClick = menos, enabled = livre, modifier = Modifier.semantics { contentDescription = traduz("Diminuir") + " " + traduz(rotulo) }) { Text("−") }
        Text(valor, modifier = Modifier.padding(horizontal = 10.dp).width(72.dp), style = MaterialTheme.typography.bodyMedium)
        OutlinedButton(onClick = mais, enabled = livre, modifier = Modifier.semantics { contentDescription = traduz("Aumentar") + " " + traduz(rotulo) }) { Text("+") }
    }
}

private val PROPORCOES = listOf("Livre" to null, "1:1" to 1.0, "4:5" to .8, "3:4" to .75, "9:16" to 9 / 16.0, "16:9" to 16 / 9.0, "4:3" to 4 / 3.0)

/** Os controles do recorte na tela: forma, proporção, ajuste fino e aplicar/cancelar. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ControlesDoRecorte(estado: EstadoDoRecorte, livre: Boolean, aplicar: () -> Unit, cancelar: () -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf("retangulo" to "Retângulo", "circulo" to "Círculo", "livre" to "Livre").forEach { (id, nome) ->
            FilterChip(selected = estado.forma == id, onClick = { estado.escolherForma(id) }, label = { Text(traduz(nome)) }, enabled = livre)
        }
    }
    when (estado.forma) {
        "livre" -> AjudaDoRecorte("Desenhe com o dedo em volta do que deve ficar. Solte para fechar o contorno; desenhe de novo para refazer.")
        "circulo" -> {
            AjudaDoRecorte("Arraste o círculo para mover e as alças quadradas para mudar o tamanho.")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = estado.proporcao == 1.0, onClick = { estado.travar(1.0) }, label = { Text(traduz("Círculo perfeito")) }, enabled = livre)
                FilterChip(selected = estado.proporcao == null, onClick = { estado.proporcao = null }, label = { Text(traduz("Oval")) }, enabled = livre)
            }
        }
        else -> {
            AjudaDoRecorte("Arraste o quadro para mover e as alças quadradas dos cantos e dos lados para mudar o tamanho.")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                PROPORCOES.forEach { (nome, razao) ->
                    FilterChip(selected = estado.proporcao == razao, onClick = { estado.travar(razao) }, label = { Text(traduz(nome)) }, enabled = livre)
                }
            }
        }
    }
    if (estado.forma != "livre") {
        var passo by remember { mutableIntStateOf(1) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(traduz("Ajuste fino"), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            listOf(1, 10).forEach { p -> FilterChip(selected = passo == p, onClick = { passo = p }, label = { Text("$p px") }) ; Spacer(Modifier.width(6.dp)) }
        }
        val a = estado.area
        val valores = listOf(a.esquerda, a.topo, estado.largura - a.direita, estado.altura - a.base)
        listOf("Esquerda", "Topo", "Direita", "Base").forEachIndexed { i, nome ->
            // O valor é quanto sai daquela borda; + tira mais.
            val sinal = if (i < 2) 1.0 else -1.0
            AjusteFinoDoEditor(nome, traduz("{0} px", valores[i].roundToInt().toString()), livre,
                { estado.empurrar(i, -sinal * passo) }, { estado.empurrar(i, sinal * passo) })
        }
        Text(traduz("Fica com {0} × {1} px", a.largura.roundToInt().toString(), a.altura.roundToInt().toString()),
            style = MaterialTheme.typography.bodySmall)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = aplicar, enabled = livre && estado.pronto) { Text(traduz("Aplicar recorte")) }
        TextButton(onClick = cancelar) { Text(traduz("Cancelar")) }
    }
}

@Composable
private fun AjudaDoRecorte(texto: String) =
    Text(traduz(texto), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

/** As cores do arco-íris, de 0° a 360°. */
private val ARCO_IRIS = (0..12).map { i -> Color(android.graphics.Color.parseColor(ComposicaoDaImagem.corDoArcoIris(i * 30.0, 0.0))) }

private fun corCompose(hex: String) = Color(android.graphics.Color.parseColor(hex))

/** Uma barra de cores para tocar ou arrastar; [valor] de 0 a 1. Aplica ao soltar. */
@Composable
private fun BarraDeCor(descricao: String, pincel: Brush, valor: Double, livre: Boolean, mudar: (Double) -> Unit, soltar: () -> Unit) {
    var largura by remember { mutableIntStateOf(1) }
    val mudarAgora by rememberUpdatedState(mudar)
    val soltarAgora by rememberUpdatedState(soltar)
    Box(Modifier.fillMaxWidth().height(36.dp).onSizeChanged { largura = it.width.coerceAtLeast(1) }
        .semantics { contentDescription = traduz(descricao) }
        .background(pincel, MaterialTheme.shapes.small)
        .border(1.dp, Color.White.copy(alpha = .5f), MaterialTheme.shapes.small)
        .pointerInput(livre) {
            if (!livre) return@pointerInput
            detectTapGestures { p -> mudarAgora((p.x / largura).toDouble().coerceIn(0.0, 1.0)); soltarAgora() }
        }
        .pointerInput(livre) {
            if (!livre) return@pointerInput
            detectDragGestures(onDragEnd = { soltarAgora() }) { mudanca, _ ->
                mudarAgora((mudanca.position.x / largura).toDouble().coerceIn(0.0, 1.0))
            }
        }) {
        Canvas(Modifier.fillMaxSize()) {
            val x = (valor.coerceIn(0.0, 1.0) * size.width).toFloat()
            drawRect(Color.Black, Offset(x - 3.dp.toPx(), 0f), Size(6.dp.toPx(), size.height))
            drawRect(Color.White, Offset(x - 1.5.dp.toPx(), 0f), Size(3.dp.toPx(), size.height))
        }
    }
}

/** Escolhe a cor do fundo num arco-íris (matiz) e numa barra de claro a escuro, com − e + para o ajuste fino. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SeletorDeCorArcoIris(inicial: String, livre: Boolean, aplicar: (String) -> Unit) {
    val (m0, l0) = remember(inicial) { ComposicaoDaImagem.matizELuz(inicial) }
    var matiz by remember(inicial) { mutableDoubleStateOf(m0) }
    var luz by remember(inicial) { mutableDoubleStateOf(l0) }
    val cor = ComposicaoDaImagem.corDoArcoIris(matiz, luz)
    fun enviar() { if (cor != inicial.lowercase()) aplicar(cor) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(40.dp).background(corCompose(cor), CircleShape).border(2.dp, Color.White, CircleShape)
            .semantics { contentDescription = traduz("Cor escolhida") })
        Spacer(Modifier.width(10.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("Branco" to (0.0 to 1.0), "Preto" to (0.0 to -1.0), "Cinza" to (0.0 to 0.0)).forEach { (nome, v) ->
                val hex = if (nome == "Cinza") "#808080" else ComposicaoDaImagem.corDoArcoIris(v.first, v.second)
                OutlinedButton(onClick = { aplicar(hex) }, enabled = livre) {
                    Box(Modifier.size(14.dp).background(corCompose(hex), CircleShape).border(1.dp, Color.Gray, CircleShape))
                    Spacer(Modifier.width(6.dp)); Text(traduz(nome))
                }
            }
        }
    }
    Text(traduz("Cor"), style = MaterialTheme.typography.titleSmall)
    BarraDeCor("Arco-íris: toque ou arraste para escolher a cor", Brush.horizontalGradient(ARCO_IRIS), matiz / 360, livre,
        { matiz = it * 360 }, ::enviar)
    AjusteFinoDoEditor("Tom", "${matiz.roundToInt()}°", livre,
        { matiz = (matiz - 1 + 360) % 360; enviar() }, { matiz = (matiz + 1) % 360; enviar() })
    Text(traduz("Claro ou escuro"), style = MaterialTheme.typography.titleSmall)
    BarraDeCor("Do escuro ao claro: toque ou arraste", Brush.horizontalGradient(listOf(Color.Black,
        corCompose(ComposicaoDaImagem.corDoArcoIris(matiz, 0.0)), Color.White)), (luz + 1) / 2, livre, { luz = it * 2 - 1 }, ::enviar)
    AjusteFinoDoEditor("Luz", "${(luz * 100).roundToInt()}", livre,
        { luz = (luz - .02).coerceAtLeast(-1.0); enviar() }, { luz = (luz + .02).coerceAtMost(1.0); enviar() })
}

/** Tamanho da imagem: proporções prontas, tamanhos de redes sociais e ajuste fino de largura e altura. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ControlesDoTamanho(quadro: JSONObject, livre: Boolean, mudar: (Int, Int) -> Unit) {
    val w = quadro.getInt("width")
    val h = quadro.getInt("height")
    Text(traduz("Tamanho da imagem"), style = MaterialTheme.typography.titleMedium)
    Text(traduz("Agora: {0} × {1} px. A foto fica inteira no centro e o que sobra vira fundo.", w.toString(), h.toString()),
        style = MaterialTheme.typography.bodySmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf("1:1" to 1.0, "4:5" to .8, "3:4" to .75, "9:16" to 9 / 16.0, "16:9" to 16 / 9.0, "4:3" to 4 / 3.0).forEach { (nome, razao) ->
            val alvo = ComposicaoDaImagem.tamanhoNaProporcao(w, h, razao)
            FilterChip(selected = abs(w.toDouble() / h - razao) < .005, enabled = livre, onClick = { if (alvo != w to h) mudar(alvo.first, alvo.second) },
                label = { Text(nome) })
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(1080 to 1080, 1080 to 1350, 1080 to 1920, 1920 to 1080).forEach { (lw, lh) ->
            FilterChip(selected = w == lw && h == lh, enabled = livre, onClick = { if (w != lw || h != lh) mudar(lw, lh) },
                label = { Text("$lw × $lh") })
        }
    }
    var largura by remember(w, h) { mutableIntStateOf(w) }
    var altura by remember(w, h) { mutableIntStateOf(h) }
    var passo by remember { mutableIntStateOf(10) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(traduz("Ajuste fino"), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
        listOf(1, 10, 100).forEach { p -> FilterChip(selected = passo == p, onClick = { passo = p }, label = { Text("$p px") }); Spacer(Modifier.width(6.dp)) }
    }
    AjusteFinoDoEditor("Largura", "$largura px", livre, { largura = (largura - passo).coerceAtLeast(1) }, { largura = (largura + passo).coerceAtMost(16384) })
    AjusteFinoDoEditor("Altura", "$altura px", livre, { altura = (altura - passo).coerceAtLeast(1) }, { altura = (altura + passo).coerceAtMost(16384) })
    if (largura != w || altura != h) Button(onClick = { mudar(largura, altura) }, enabled = livre) { Text(traduz("Aplicar tamanho")) }
}

/** Fundo: transparente, uma cor do arco-íris ou a própria foto com um efeito. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ControlesDoFundo(doc: JSONObject, livre: Boolean, modelo: EditorImagemModelo) {
    val quadro = doc.getJSONObject("canvas")
    val camada = ComposicaoDaImagem.fundoAtual(doc)
    val cor = if (quadro.isNull("fundo")) null else quadro.getString("fundo")
    val modo = when { camada != null -> "foto"; cor != null -> "cor"; else -> "transparente" }
    val temFoto = ComposicaoDaImagem.fotoDeBase(doc) != null
    Text(traduz("Fundo"), style = MaterialTheme.typography.titleMedium)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(selected = modo == "transparente", enabled = livre, onClick = { if (modo != "transparente") modelo.fundoSem(null) },
            label = { Text(traduz("Transparente")) })
        FilterChip(selected = modo == "cor", enabled = livre, onClick = { if (modo != "cor") modelo.fundoSem(cor ?: "#ffffff") },
            label = { Text(traduz("Cor")) })
        FilterChip(selected = modo == "foto", enabled = livre && temFoto,
            onClick = { if (modo != "foto") modelo.fundoDaFoto(ComposicaoDaImagem.Efeito.DESFOCADA, .6) }, label = { Text(traduz("A própria foto")) })
    }
    when (modo) {
        "cor" -> SeletorDeCorArcoIris(cor ?: "#ffffff", livre) { modelo.fundoSem(it) }
        "foto" -> {
            val (efeito, intensidade) = ComposicaoDaImagem.lerFundo(camada!!) ?: (ComposicaoDaImagem.Efeito.DESFOCADA to .6)
            Text(traduz("A foto preenche o fundo no formato escolhido, com um efeito."), style = MaterialTheme.typography.bodySmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ComposicaoDaImagem.Efeito.entries.forEach { e ->
                    FilterChip(selected = e == efeito, enabled = livre, onClick = { if (e != efeito) modelo.fundoDaFoto(e, intensidade) },
                        label = { Text(traduz(e.rotulo)) })
                }
            }
            var valor by remember(camada.optString("id")) { mutableDoubleStateOf(intensidade) }
            Text(traduz("Intensidade · {0}%", (valor * 100).roundToInt().toString()), style = MaterialTheme.typography.titleSmall)
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(enabled = livre, onClick = { valor = (valor - .05).coerceAtLeast(0.0); modelo.fundoDaFoto(efeito, valor) },
                    modifier = Modifier.semantics { contentDescription = traduz("Diminuir") + " " + traduz("Intensidade") }) { Text("−") }
                Slider(value = valor.toFloat(), enabled = livre, onValueChange = { valor = it.toDouble() },
                    onValueChangeFinished = { modelo.fundoDaFoto(efeito, valor) }, modifier = Modifier.weight(1f).padding(horizontal = 6.dp)
                        .semantics { contentDescription = traduz("Intensidade") })
                OutlinedButton(enabled = livre, onClick = { valor = (valor + .05).coerceAtMost(1.0); modelo.fundoDaFoto(efeito, valor) },
                    modifier = Modifier.semantics { contentDescription = traduz("Aumentar") + " " + traduz("Intensidade") }) { Text("+") }
            }
        }
    }
}
