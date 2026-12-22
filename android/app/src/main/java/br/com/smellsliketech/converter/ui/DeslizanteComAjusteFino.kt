package br.com.smellsliketech.converter.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import br.com.smellsliketech.converter.figurinhas.AjusteFino

private val PtBr = Locale.forLanguageTag("pt-BR")

/**
 * O número que acompanha um controle deslizante, para o usuário saber quanto aplicou: escalas de 0 a 1
 * (ou −1 a 1) aparecem em porcentagem; as demais com casas decimais pela extensão da escala.
 */
internal fun textoDoValor(valor: Double, de: Double, ate: Double): String {
    val extensao = kotlin.math.abs(ate - de)
    return when {
        extensao <= 2.0 -> String.format(PtBr, "%.0f%%", valor * 100)
        extensao > 100.0 -> String.format(PtBr, "%.0f", valor)
        extensao > 10.0 -> String.format(PtBr, "%.1f", valor)
        else -> String.format(PtBr, "%.2f", valor)
    }
}

/** O valor à direita do controle, em fonte fixa para não pular enquanto arrasta. */
@Composable
internal fun ValorDoAjuste(texto: String) {
    Text(texto, Modifier.width(56.dp), fontSize = 11.sp, fontFamily = FontFamily.Monospace, textAlign = TextAlign.End,
        maxLines = 1, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Mantém a barra contínua, oferece passos pequenos nas duas extremidades e mostra o valor atual. */
@Composable
fun DeslizanteComAjusteFino(valor: Float, mudar: (Float) -> Unit,
    limites: ClosedFloatingPointRange<Float> = 0f..1f, passo: Float = .01f, descricao: String, valorTexto: String? = null) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        AcaoDoEditor(AcaoEditor.DIMINUIR, "Diminuir $descricao", habilitada = valor > limites.start) {
            mudar(AjusteFino.aplicar(valor, -1, passo, limites))
        }
        Slider(valor.coerceIn(limites.start, limites.endInclusive), mudar, valueRange = limites,
            modifier = Modifier.weight(1f).semantics { contentDescription = descricao })
        AcaoDoEditor(AcaoEditor.ADICIONAR, "Aumentar $descricao", habilitada = valor < limites.endInclusive) {
            mudar(AjusteFino.aplicar(valor, 1, passo, limites))
        }
        ValorDoAjuste(valorTexto ?: textoDoValor(valor.toDouble(), limites.start.toDouble(), limites.endInclusive.toDouble()))
    }
}
