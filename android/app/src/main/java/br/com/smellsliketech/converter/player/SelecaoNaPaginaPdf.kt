package br.com.smellsliketech.converter.player

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import br.com.smellsliketech.converter.traduz
import kotlin.math.roundToInt

/** Intervalo selecionado na página (índices dos glifos, inclusivos; a ordem pode estar invertida). */
internal data class SelecaoDaPagina(val inicio: Int, val fim: Int)

private val corDaSelecao = Color(0x553D8BFF)
private val corDaAlca = Color(0xFF3D8BFF)

/**
 * Camada sobre a imagem da página do PDF: segurar uma palavra a seleciona; arrastar depois de
 * segurar estende a seleção; as alças azuis nos cantos ajustam o começo e o fim.
 * O tamanho desta camada é o da imagem da página na tela (antes do zoom).
 */
@Composable
internal fun SelecaoNaPaginaPdf(
    glifos: List<GlifoDoPdf>,
    selecao: SelecaoDaPagina?,
    zoom: Float,
    mudar: (SelecaoDaPagina?) -> Unit,
) {
    val atual by rememberUpdatedState(selecao)
    val mudarAtual by rememberUpdatedState(mudar)
    BoxWithConstraints(Modifier.semantics { contentDescription = traduz("Texto da página: segure e arraste para selecionar") }) {
        val densidade = LocalDensity.current
        val largura = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val altura = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        fun indice(ponto: Offset) = SelecaoDoPdf.glifoNoPonto(glifos, (ponto.x / largura).toDouble(), (ponto.y / altura).toDouble())

        Box(Modifier.matchParentSize().pointerInput(glifos, largura, altura) {
            detectDragGesturesAfterLongPress(
                onDragStart = { ponto ->
                    val i = indice(ponto)
                    if (i >= 0) {
                        val (a, b) = SelecaoDoPdf.palavraEm(glifos, i)
                        mudarAtual(SelecaoDaPagina(a, b))
                    }
                },
                onDrag = { mudanca, _ ->
                    mudanca.consume()
                    val s = atual ?: return@detectDragGesturesAfterLongPress
                    val i = indice(mudanca.position)
                    if (i >= 0) mudarAtual(s.copy(fim = i))
                },
            )
        })

        val s = selecao
        if (s != null && glifos.isNotEmpty()) {
            val caixas = SelecaoDoPdf.retangulos(glifos, s.inicio, s.fim)
            Canvas(Modifier.matchParentSize()) {
                for (c in caixas) {
                    drawRect(corDaSelecao, Offset((c.x * largura).toFloat(), (c.y * altura).toFloat()),
                        Size((c.w * largura).toFloat(), (c.h * altura).toFloat()))
                }
            }
            val primeiro = caixas.first()
            val ultimo = caixas.last()
            // As alças mantêm o mesmo tamanho na tela com qualquer zoom.
            val lado = with(densidade) { (22.dp.toPx() / zoom.coerceAtLeast(1f)) }
            val ladoDp = with(densidade) { lado.toDp() }
            Alca(
                Offset((primeiro.x * largura).toFloat() - lado / 2, ((primeiro.y + primeiro.h) * altura).toFloat()),
                ladoDp, traduz("Começo da seleção"),
            ) { ponto -> indice(ponto).takeIf { it >= 0 }?.let { i -> atual?.let { mudarAtual(SelecaoDaPagina(i, maxOf(it.inicio, it.fim))) } } }
            Alca(
                Offset(((ultimo.x + ultimo.w) * largura).toFloat() - lado / 2, ((ultimo.y + ultimo.h) * altura).toFloat()),
                ladoDp, traduz("Fim da seleção"),
            ) { ponto -> indice(ponto).takeIf { it >= 0 }?.let { i -> atual?.let { mudarAtual(SelecaoDaPagina(minOf(it.inicio, it.fim), i)) } } }
        }
    }
}

/** Alça redonda: arrastar move a ponta da seleção para a letra sob o dedo. */
@Composable
private fun Alca(posicao: Offset, lado: androidx.compose.ui.unit.Dp, descricao: String, mover: (Offset) -> Unit) {
    val moverAtual by rememberUpdatedState(mover)
    val inicio by rememberUpdatedState(posicao)
    Box(
        Modifier.offset { IntOffset(posicao.x.roundToInt(), posicao.y.roundToInt()) }
            .size(lado).clip(CircleShape).background(corDaAlca)
            .semantics { contentDescription = descricao }
            .pointerInput(Unit) {
                var ponto = Offset.Zero
                detectDragGestures(
                    onDragStart = { local -> ponto = inicio + local },
                    onDrag = { mudanca, arraste ->
                        mudanca.consume()
                        ponto += arraste
                        // O centro da alça fica abaixo do texto: mira um pouco acima dela.
                        moverAtual(Offset(ponto.x, ponto.y - size.height))
                    },
                )
            },
    )
}

/** Barra com as ações da seleção, fora do zoom da página. */
@Composable
internal fun BarraDaSelecaoPdf(copiado: Boolean, copiar: () -> Unit, selecionarTudo: () -> Unit, limpar: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.padding(8.dp).clip(RoundedCornerShape(12.dp)).background(Color(0xEE1D1D24)).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(onClick = copiar) { Text(traduz(if (copiado) "Copiado" else "Copiar"), color = Color.White) }
        TextButton(onClick = selecionarTudo) { Text(traduz("Selecionar tudo"), color = Color.White) }
        TextButton(onClick = limpar) { Text(traduz("Limpar seleção"), color = Color.White) }
    }
}
