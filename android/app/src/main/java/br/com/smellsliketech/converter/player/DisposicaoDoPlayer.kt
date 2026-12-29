package br.com.smellsliketech.converter.player

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.composed
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import br.com.smellsliketech.converter.traduz
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * As partes de um arquivo aberto no Player, para a tela montar em tela cheia ou com o visor fixo
 * em cima e os ajustes roláveis embaixo. Quem abre o arquivo guarda o estado; a tela só decide
 * onde cada parte aparece, então sair da tela cheia não reabre nem reinicia nada.
 */
internal class PartesDoPlayer(
    /** O conteúdo: vídeo, espectro, imagem ou documento. Recebe se está em tela cheia. */
    val visor: @Composable BoxScope.(telaCheia: Boolean) -> Unit,
    /** Controles por cima do visor em tela cheia (busca, velocidade, volume…). */
    val sobreposicao: @Composable BoxScope.() -> Unit = {},
    /** Controles fixos logo abaixo do visor quando fora da tela cheia (barra de busca, tom…). */
    val fixo: (@Composable ColumnScope.() -> Unit)? = null,
    /** O restante dos ajustes, na parte que rola. */
    val ajustes: @Composable ColumnScope.() -> Unit = {},
    /** Proporção preferida do visor fora da tela cheia; nulo usa a altura máxima. */
    val proporcao: Float? = null,
    /** Fora da tela cheia, mostrar o visor fixo; o editor de texto usa a própria área rolável como documento. */
    val visorForaDaTelaCheia: Boolean = true,
)

/** As velocidades da lista de um toque, como nos tocadores comuns. */
internal val velocidadesDaLista = listOf(.25f, .5f, .75f, 1f, 1.25f, 1.5f, 2f, 3f, 4f)

internal fun formatarTempo(ms: Long): String {
    val total = (ms.coerceAtLeast(0) / 1000)
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s) else String.format(Locale.ROOT, "%d:%02d", m, s)
}

internal fun rotuloDaVelocidade(v: Float): String =
    (if (abs(v - v.roundToInt()) < .001f) v.roundToInt().toString() else String.format(Locale.ROOT, "%.2f", v).trimEnd('0').trimEnd('.'))
        .replace('.', ',') + "×"

/** "+2 semitons", "−1 semitom", "Tom original". */
internal fun rotuloDoTom(semitons: Float): String {
    val n = semitons.roundToInt()
    if (n == 0) return traduz("Tom original")
    val sinal = if (n > 0) "+" else "−"
    return "$sinal${abs(n)} " + traduz(if (abs(n) == 1) "semitom" else "semitons")
}

/** Barra de busca com o polegar, o tempo atual e a duração. */
@Composable
internal fun BarraDeBusca(posicaoMs: Long, duracaoMs: Long, habilitada: Boolean, claro: Boolean, buscar: (Long) -> Unit,
    modifier: Modifier = Modifier, antes: @Composable RowScope.() -> Unit = {}, depois: @Composable RowScope.() -> Unit = {}) {
    val cor = if (claro) Color.White else MaterialTheme.colorScheme.onBackground
    var arrastando by remember { mutableStateOf<Float?>(null) }
    val maximo = duracaoMs.coerceAtLeast(1).toFloat()
    val valor = (arrastando ?: posicaoMs.toFloat()).coerceIn(0f, maximo)
    Column(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            antes()
            Slider(
                value = valor,
                onValueChange = { arrastando = it },
                onValueChangeFinished = { arrastando?.let { buscar(it.toLong()) }; arrastando = null },
                enabled = habilitada && duracaoMs > 0,
                valueRange = 0f..maximo,
                colors = if (claro) SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = Color.White,
                    inactiveTrackColor = Color.White.copy(alpha = .35f)) else SliderDefaults.colors(),
                modifier = Modifier.weight(1f).semantics { contentDescription = traduz("Posição da reprodução") },
            )
            depois()
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
            Text(formatarTempo(valor.toLong()), color = cor, fontSize = 12.sp)
            Box(Modifier.weight(1f))
            Text(formatarTempo(duracaoMs), color = cor, fontSize = 12.sp)
        }
    }
}

/** Velocidade com um toque: abre a lista 0,25× a 4×. */
@Composable
internal fun SeletorDeVelocidade(velocidade: Float, habilitado: Boolean, claro: Boolean, aoAbrirMenu: (Boolean) -> Unit = {}, mudar: (Float) -> Unit) {
    var aberto by remember { mutableStateOf(false) }
    fun abrir(novo: Boolean) { aberto = novo; aoAbrirMenu(novo) }
    Box {
        BotaoDoPlayer(rotuloDaVelocidade(velocidade), claro, habilitado, descricao = traduz("Velocidade")) { abrir(true) }
        DropdownMenu(expanded = aberto, onDismissRequest = { abrir(false) }) {
            for (v in velocidadesDaLista) DropdownMenuItem(
                text = { Text(rotuloDaVelocidade(v), fontWeight = if (abs(v - velocidade) < .001f) FontWeight.Bold else FontWeight.Normal) },
                onClick = { abrir(false); mudar(v) },
            )
        }
    }
}

/** Botão de texto compacto; claro por cima do vídeo, contornado no restante. */
@Composable
internal fun BotaoDoPlayer(texto: String, claro: Boolean, habilitado: Boolean = true, descricao: String? = null, aoTocar: () -> Unit) {
    val mod = Modifier.heightIn(min = 40.dp).let { m -> descricao?.let { d -> m.semantics { contentDescription = d } } ?: m }
    if (claro) TextButton(onClick = aoTocar, enabled = habilitado, modifier = mod) {
        Text(texto, color = if (habilitado) Color.White else Color.White.copy(alpha = .4f), maxLines = 1)
    } else OutlinedButton(onClick = aoTocar, enabled = habilitado, modifier = mod) { Text(texto, maxLines = 1) }
}

/** Botão redondo semitransparente, por cima da imagem ou do documento em tela cheia. */
@Composable
internal fun BotaoRedondo(texto: String, descricao: String, aoTocar: () -> Unit) {
    Box(
        Modifier.size(52.dp).clip(CircleShape).background(Color.Black.copy(alpha = .45f))
            .border(1.dp, Color.White.copy(alpha = .35f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        TextButton(onClick = aoTocar, modifier = Modifier.size(52.dp).semantics { contentDescription = descricao }) {
            Text(texto, color = Color.White, fontSize = 13.sp, maxLines = 1)
        }
    }
}

/** Faixa escura com degradê para os controles por cima do vídeo ou da música. */
@Composable
internal fun BoxScope.PainelInferior(aoMedir: (Int) -> Unit = {}, conteudo: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.align(Alignment.BottomCenter).fillMaxWidth().onSizeChanged { aoMedir(it.height) }
            .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .78f))))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        content = conteudo,
    )
}

/**
 * Controle deslizante numerado com ajuste fino: o valor aparece ao lado do rótulo e os botões
 * − e + andam um passo de cada vez, sem precisar acertar o dedo no ponto exato.
 */
@Composable
internal fun AjusteNumerado(
    rotulo: String,
    valor: Float,
    faixa: ClosedFloatingPointRange<Float>,
    passo: Float,
    formatar: (Float) -> String,
    habilitado: Boolean = true,
    mudar: (Float) -> Unit,
) {
    fun limitar(v: Float) = (Math.round(v / passo) * passo).coerceIn(faixa.start, faixa.endInclusive)
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(rotulo, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Text(formatar(valor), fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { contentDescription = "$rotulo ${formatar(valor)}" })
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(enabled = habilitado && valor > faixa.start, onClick = { mudar(limitar(valor - passo)) },
                modifier = Modifier.widthIn(min = 48.dp).semantics { contentDescription = "$rotulo −" }) { Text("−") }
            Slider(valor.coerceIn(faixa.start, faixa.endInclusive), { mudar(limitar(it)) }, Modifier.weight(1f).padding(horizontal = 6.dp),
                enabled = habilitado, valueRange = faixa)
            OutlinedButton(enabled = habilitado && valor < faixa.endInclusive, onClick = { mudar(limitar(valor + passo)) },
                modifier = Modifier.widthIn(min = 48.dp).semantics { contentDescription = "$rotulo +" }) { Text("+") }
        }
    }
}

/** As duas metades seguem a mesma medição. Sem áudio medido fica só a linha central. */
@Composable
internal fun EspectroAnimado(estado: EstadoDoPlayer, modifier: Modifier, grande: Boolean) {
    val cor = MaterialTheme.colorScheme.primary
    val contexto = androidx.compose.ui.platform.LocalContext.current
    val efeitos = efeitosDoEspectro(contexto)
    val fase = if (efeitos && estado.tocando) rememberInfiniteTransition(label = "espectro")
        .animateFloat(0f, 360f, infiniteRepeatable(tween(18000, easing = LinearEasing), RepeatMode.Restart), label = "fase") else null
    val reais = estado.espectro?.takeIf { estado.tocando && it.isNotEmpty() }
    val barras = if (grande) 144 else 96
    Canvas(modifier.semantics { contentDescription = traduz("Espectro de áudio") }) {
        val passo = size.width / barras
        val meio = size.height / 2
        for (i in 0 until barras) {
            val x = (i + .5f) * passo
            val pos = i.toFloat() / (barras - 1)
            val nivel = reais?.let {
                val indice = pos * it.lastIndex
                val baixo = indice.toInt()
                it[baixo] + (it[minOf(baixo + 1, it.lastIndex)] - it[baixo]) * (indice - baixo)
            } ?: 0f
            val h = (meio * .9f * nivel.coerceIn(0f, 1f)).coerceAtLeast(1f)
            val tinta = if (efeitos) Color.hsv((545f - pos * 275f + (fase?.value ?: 0f)) % 360f, .86f, .98f) else cor
            if (efeitos && h > 3f) {
                val ponta = tinta.copy(alpha = .16f)
                val degrade = Brush.verticalGradient(listOf(ponta, tinta, ponta), meio - h, meio + h)
                drawLine(degrade, Offset(x, meio - h), Offset(x, meio + h), passo * .84f)
                drawCircle(tinta, passo * .33f, Offset(x, meio - h * 1.06f))
                drawCircle(tinta, passo * .33f, Offset(x, meio + h * 1.06f))
            } else drawLine(tinta, Offset(x, meio - h), Offset(x, meio + h), passo * .72f)
        }
    }
}

/** Uma linha de botões redondos centralizada na parte de baixo da tela cheia. */
@Composable
internal fun BoxScope.FileiraDeBotoesRedondos(conteudo: @Composable RowScope.() -> Unit) {
    Row(
        Modifier.align(Alignment.BottomCenter).padding(bottom = 20.dp, start = 12.dp, end = 12.dp)
            .background(Color.Black.copy(alpha = .2f), RoundedCornerShape(32.dp)).padding(6.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = conteudo,
    )
}

/**
 * Pinça com dois dedos sem tirar a rolagem nem a seleção de texto de um dedo só: o evento é
 * lido antes dos filhos e só é consumido quando há dois dedos na tela.
 */
internal fun Modifier.pinca(aoMudar: (Float) -> Unit): Modifier = composed {
    val atual by rememberUpdatedState(aoMudar)
    pointerInput(Unit) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            do {
                val evento = awaitPointerEvent(PointerEventPass.Initial)
                if (evento.changes.count { it.pressed } >= 2) {
                    val zoom = evento.calculateZoom()
                    if (zoom != 1f && zoom.isFinite()) {
                        atual(zoom)
                        evento.changes.forEach { it.consume() }
                    }
                }
            } while (evento.changes.any { it.pressed })
        }
    }
}

/**
 * Texto para ler: rola, amplia com pinça e deixa selecionar com o menu do sistema
 * (copiar, selecionar tudo, compartilhar).
 */
@Composable
internal fun LeituraSelecionavel(texto: String, escala: Float, mudarEscala: (Float) -> Unit, telaCheia: Boolean,
    modifier: Modifier = Modifier, monoespacada: Boolean = false, descricao: String = traduz("Documento")) {
    val fundo = MaterialTheme.colorScheme.surface
    Box(modifier.fillMaxSize().background(fundo)) {
        Column(Modifier.fillMaxSize().pinca { mudarEscala((escala * it).coerceIn(.6f, 4f)) }
            .verticalScroll(rememberScrollState())
            .padding(horizontal = if (telaCheia) 20.dp else 12.dp, vertical = if (telaCheia) 56.dp else 10.dp)) {
            SelectionContainer {
                Text(texto, fontSize = (15f * escala).sp, lineHeight = (22f * escala).sp,
                    fontFamily = if (monoespacada) FontFamily.Monospace else FontFamily.Default,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = descricao })
            }
        }
    }
}
