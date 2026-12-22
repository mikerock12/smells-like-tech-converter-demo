package br.com.smellsliketech.converter.player

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import br.com.smellsliketech.converter.traduz
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Orçamento do realce e da numeração, o mesmo da web e do Windows. */
internal const val REALCE_CARACTERES = 512 * 1024
internal const val REALCE_LINHAS = 20_000
private const val LINHAS_POR_PAGINA = 100

internal data class CoresDoEditor(val fundo: Color, val texto: Color, val apagado: Color, val trechos: List<Color>) {
    companion object {
        fun de(tema: Int) = when (tema) {
            1 -> CoresDoEditor(Color(0xFFFBFBF8), Color(0xFF1D1D22), Color(0xFF5F5F68),
                listOf(0xFF1D1D22, 0xFF9A4A00, 0xFF1D6B1D, 0xFF1452A3, 0xFF5F5F68, 0xFF7A2A9E, 0xFF0D6B66, 0xFF45454D, 0xFF7A5600).map(::Color))
            2 -> CoresDoEditor(Color.Black, Color.White, Color(0xFFD0D0D0),
                listOf(0xFFFFFFFF, 0xFFFFFF00, 0xFF00FF7F, 0xFF00E5FF, 0xFFD0D0D0, 0xFFFF9CFF, 0xFF7FFFD4, 0xFFFFFFFF, 0xFFFFD700).map(::Color))
            else -> CoresDoEditor(Color(0xFF101015), Color(0xFFF8F7FB), Color(0xFF8A8A96),
                listOf(0xFFF8F7FB, 0xFFFFAD56, 0xFF9BE59B, 0xFF8FC7FF, 0xFF9A9AA6, 0xFFE2A8FF, 0xFF7FD8D0, 0xFFB1B1BC, 0xFFFFD37A).map(::Color))
        }
    }
}

/** Tamanho da fonte (10–32) e tema do editor, guardados no aparelho. */
internal class AparenciaDoEditor(context: Context) {
    private val preferencias = context.getSharedPreferences("player-editor", Context.MODE_PRIVATE)
    var tamanho by mutableIntStateOf(preferencias.getInt("tamanho", 15).coerceIn(10, 32))
        private set
    var tema by mutableIntStateOf(preferencias.getInt("tema", 0).coerceIn(0, 2))
        private set

    /** Numeração de linhas; sem escolha guardada, começa desligada quando há leitor de tela. */
    fun numerar(leitorDeTela: Boolean) = preferencias.getBoolean("numeros", !leitorDeTela)

    fun escolherNumeracao(ligada: Boolean) = preferencias.edit().putBoolean("numeros", ligada).apply()

    fun zoom(passo: Int) {
        tamanho = if (passo == 0) 15 else (tamanho + passo).coerceIn(10, 32)
        preferencias.edit().putInt("tamanho", tamanho).apply()
    }

    fun escolherTema(novo: Int) {
        tema = novo.coerceIn(0, 2)
        preferencias.edit().putInt("tema", tema).apply()
    }
}

/**
 * Realce e numeração dentro do campo. O realce só aplica estilos (o texto e as posições não
 * mudam); a numeração acrescenta um prefixo por linha lógica, e o mapeamento de posições leva
 * o cursor tocado no prefixo para o começo da linha.
 */
internal class TransformacaoDoEditor(
    private val numerar: Boolean,
    private val trechos: List<FerramentasDeTexto.Trecho>,
    private val cores: CoresDoEditor,
) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val fonte = text.text
        val inicios = inicioDasLinhas(fonte)
        val prefixo = if (numerar) inicios.size.toString().length + 3 else 0
        val saida = buildAnnotatedString {
            var trecho = 0
            for (linha in inicios.indices) {
                val inicio = inicios[linha]
                val fim = if (linha + 1 < inicios.size) inicios[linha + 1] else fonte.length
                val deslocamento = length - inicio
                if (numerar) {
                    pushStyle(SpanStyle(color = cores.apagado))
                    append((linha + 1).toString().padStart(prefixo - 3))
                    append(" │ ")
                    pop()
                }
                append(fonte, inicio, fim)
                while (trecho < trechos.size && trechos[trecho].fim <= inicio) trecho++
                var atual = trecho
                while (atual < trechos.size && trechos[atual].inicio < fim) {
                    val item = trechos[atual]
                    val de = maxOf(item.inicio, inicio).coerceAtMost(fonte.length)
                    val ate = minOf(item.fim, fim).coerceAtMost(fonte.length)
                    if (ate > de) addStyle(estilo(item.tipo), de + deslocamento + prefixo, ate + deslocamento + prefixo)
                    atual++
                }
            }
        }
        if (!numerar) return TransformedText(saida, OffsetMapping.Identity)
        return TransformedText(saida, object : OffsetMapping {
            override fun originalToTransformed(offset: Int): Int {
                val o = offset.coerceIn(0, fonte.length)
                return o + (linhaDe(inicios, o) + 1) * prefixo
            }

            override fun transformedToOriginal(offset: Int): Int {
                var baixo = 0
                var alto = inicios.size - 1
                while (baixo < alto) {
                    val meio = (baixo + alto + 1) / 2
                    if (inicios[meio] + meio * prefixo <= offset) baixo = meio else alto = meio - 1
                }
                val inicio = inicios[baixo]
                val fim = if (baixo + 1 < inicios.size) inicios[baixo + 1] - 1 else fonte.length
                return (offset - (baixo + 1) * prefixo).coerceIn(inicio, maxOf(inicio, fim))
            }
        })
    }

    private fun estilo(tipo: Int) = SpanStyle(
        color = cores.trechos[tipo.coerceIn(0, 8)],
        fontStyle = if (tipo == FerramentasDeTexto.T_COMENTARIO) FontStyle.Italic else null,
    )

    override fun equals(other: Any?) = other is TransformacaoDoEditor && other.numerar == numerar &&
        other.trechos === trechos && other.cores == cores

    override fun hashCode() = (numerar.hashCode() * 31 + System.identityHashCode(trechos)) * 31 + cores.hashCode()

    companion object {
        /** Começo de cada linha lógica: LF, CR e CRLF encerram uma linha. */
        fun inicioDasLinhas(texto: String): IntArray {
            val inicios = ArrayList<Int>().apply { add(0) }
            var i = 0
            while (i < texto.length) {
                val c = texto[i]
                if (c == '\r' && i + 1 < texto.length && texto[i + 1] == '\n') i++
                if (c == '\r' || c == '\n') inicios.add(i + 1)
                i++
            }
            return inicios.toIntArray()
        }

        private fun linhaDe(inicios: IntArray, deslocamento: Int): Int {
            var baixo = 0
            var alto = inicios.size - 1
            while (baixo < alto) {
                val meio = (baixo + alto + 1) / 2
                if (inicios[meio] <= deslocamento) baixo = meio else alto = meio - 1
            }
            return baixo
        }
    }
}

/** Tabela paginada de um CSV/TSV. Cada célula alterada troca só os bytes dela no texto. */
@Composable
internal fun TabelaCsv(
    texto: String,
    somenteLeitura: Boolean,
    ferramentas: FerramentasDeTexto,
    aoAplicar: (String) -> Unit,
    aviso: (String) -> Unit,
) {
    var primeira by remember { mutableIntStateOf(0) }
    var separador by remember { mutableIntStateOf(0) }
    var janela by remember { mutableStateOf<FerramentasDeTexto.JanelaCsv?>(null) }
    var erro by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(texto, primeira) {
        try {
            val (estado, lida) = withContext(Dispatchers.Default) { ferramentas.csv(texto, separador, primeira, LINHAS_POR_PAGINA) }
            if (lida == null) {
                erro = if (estado == FerramentasDeTexto.LIMITE) "A tabela é grande demais para esta página." else "Não foi possível ler a tabela."
                return@LaunchedEffect
            }
            separador = lida.separador
            if (lida.total > 0 && primeira >= lida.total) primeira = (lida.total - 1) / LINHAS_POR_PAGINA * LINHAS_POR_PAGINA
            else { janela = lida; erro = null }
        } catch (cancelado: CancellationException) { throw cancelado }
        catch (_: Exception) { erro = "Não foi possível ler a tabela." }
    }
    erro?.let { Text(traduz(it)) }
    val atual = janela ?: return
    val ultima = primeira + atual.linhas.size
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(enabled = primeira > 0, onClick = { primeira = (primeira - LINHAS_POR_PAGINA).coerceAtLeast(0) }) {
            Text(traduz("Linhas anteriores"))
        }
        OutlinedButton(enabled = ultima < atual.total, onClick = { primeira += LINHAS_POR_PAGINA }) { Text(traduz("Próximas linhas")) }
    }
    Text(traduz("Linhas {0}–{1} de {2}").replace("{0}", (if (atual.linhas.isEmpty()) 0 else primeira + 1).toString())
        .replace("{1}", ultima.toString()).replace("{2}", atual.total.toString()) + " · " +
        traduz("Separador: {0}").replace("{0}", if (atual.separador == 9) "Tab" else atual.separador.toChar().toString()))
    val colunas = atual.colunas.coerceAtMost(200)
    Column(Modifier.horizontalScroll(rememberScrollState()).semantics { contentDescription = traduz("Tabela") },
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        atual.linhas.forEachIndexed { indice, celulas ->
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text((primeira + indice + 1).toString(), Modifier.width(48.dp).padding(top = 6.dp), color = LocalContentColor.current.copy(alpha = .65f))
                for (coluna in 0 until colunas) {
                    val valor = celulas.getOrElse(coluna) { "" }
                    val rotulo = traduz("Linha {0}, coluna {1}").replace("{0}", (primeira + indice + 1).toString()).replace("{1}", (coluna + 1).toString())
                    if (somenteLeitura) SelectionContainer {
                        Text(valor, Modifier.widthIn(min = 72.dp, max = 240.dp).padding(6.dp).semantics { contentDescription = rotulo })
                    } else CelulaCsv(valor, rotulo, cabecalho = primeira + indice == 0) { novo ->
                        try {
                            val (estado, alterado) = ferramentas.definirCelula(texto, atual.separador, primeira + indice, coluna, novo)
                            if (estado == FerramentasDeTexto.OK && alterado != null) aoAplicar(alterado)
                            else aviso(traduz("Não foi possível alterar a célula."))
                        } catch (_: Exception) { aviso(traduz("Não foi possível alterar a célula.")) }
                    }
                }
            }
        }
    }
}

@Composable
private fun CelulaCsv(valor: String, rotulo: String, cabecalho: Boolean, confirmar: (String) -> Unit) {
    var rascunho by remember(valor) { mutableStateOf(valor) }
    var focado by remember { mutableStateOf(false) }
    val cor = LocalContentColor.current
    BasicTextField(
        rascunho, { rascunho = it }, singleLine = true,
        textStyle = TextStyle(color = cor, fontWeight = if (cabecalho) FontWeight.SemiBold else null),
        cursorBrush = SolidColor(cor),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { if (rascunho != valor) confirmar(rascunho) }),
        modifier = Modifier.widthIn(min = 72.dp, max = 240.dp)
            .border(BorderStroke(1.dp, cor.copy(alpha = if (focado) .8f else .3f)), MaterialTheme.shapes.extraSmall)
            .padding(6.dp)
            .onFocusChanged {
                if (focado && !it.isFocused && rascunho != valor) confirmar(rascunho)
                focado = it.isFocused
            }
            .semantics { contentDescription = rotulo },
    )
}

/** Prévia Markdown inerte: HTML vira texto, links só aparecem e nenhuma imagem é baixada. */
@Composable
internal fun PreviaMarkdown(texto: String, ferramentas: FerramentasDeTexto) {
    var blocos by remember { mutableStateOf<List<FerramentasDeTexto.BlocoMarkdown>?>(null) }
    var limitado by remember { mutableStateOf(false) }
    var erro by remember { mutableStateOf(false) }
    LaunchedEffect(texto) {
        try {
            val (estado, lidos) = withContext(Dispatchers.Default) { ferramentas.markdown(texto) }
            blocos = lidos
            limitado = estado == FerramentasDeTexto.LIMITE
            erro = estado != FerramentasDeTexto.OK && estado != FerramentasDeTexto.LIMITE
        } catch (cancelado: CancellationException) { throw cancelado }
        catch (_: Exception) { erro = true }
    }
    if (erro) Text(traduz("Não foi possível montar a prévia."))
    if (limitado) Text(traduz("O documento é grande demais para a prévia completa. Mostrando o início."))
    val lista = blocos ?: return
    SelectionContainer {
        Column(Modifier.fillMaxWidth().semantics { contentDescription = traduz("Prévia") }, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            var i = 0
            while (i < lista.size) {
                val bloco = lista[i]
                if (bloco.tipo == FerramentasDeTexto.B_LINHA) {
                    val linhas = mutableListOf<FerramentasDeTexto.BlocoMarkdown>()
                    while (i < lista.size && lista[i].tipo == FerramentasDeTexto.B_LINHA) linhas += lista[i++]
                    TabelaMarkdown(linhas)
                    continue
                }
                BlocoMarkdown(bloco)
                i++
            }
        }
    }
}

@Composable
private fun BlocoMarkdown(bloco: FerramentasDeTexto.BlocoMarkdown) {
    when (bloco.tipo) {
        FerramentasDeTexto.B_REGUA -> HorizontalDivider()
        FerramentasDeTexto.B_CODIGO -> {
            val corpo = if (bloco.trechos.firstOrNull()?.let { (it.estilo and FerramentasDeTexto.E_URL) != 0 } == true) bloco.trechos.drop(1) else bloco.trechos
            Box(Modifier.fillMaxWidth().background(LocalContentColor.current.copy(alpha = .08f), MaterialTheme.shapes.small)
                .horizontalScroll(rememberScrollState()).padding(12.dp)) {
                Text(corpo.joinToString("") { it.texto }, fontFamily = FontFamily.Monospace)
            }
        }
        FerramentasDeTexto.B_TITULO -> Text(anotado(bloco.trechos), Modifier.semantics { heading() },
            fontWeight = FontWeight.SemiBold, fontSize = when (bloco.nivel) { 1 -> 26.sp; 2 -> 22.sp; 3 -> 19.sp; 4 -> 17.sp; else -> 15.sp })
        FerramentasDeTexto.B_ITEM -> Text(anotado(bloco.trechos), Modifier.padding(start = (bloco.nivel * 16).dp))
        FerramentasDeTexto.B_CITACAO -> Row(Modifier.padding(start = (bloco.nivel * 8).dp)) {
            Box(Modifier.width(3.dp).height(20.dp).background(LocalContentColor.current.copy(alpha = .4f)))
            Text(anotado(bloco.trechos), Modifier.padding(start = 10.dp))
        }
        else -> Text(anotado(bloco.trechos))
    }
}

@Composable
private fun TabelaMarkdown(linhas: List<FerramentasDeTexto.BlocoMarkdown>) {
    Column(Modifier.horizontalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for (linha in linhas) {
            val celulas = mutableListOf<MutableList<FerramentasDeTexto.TrechoMarkdown>>()
            for (trecho in linha.trechos) {
                if ((trecho.estilo and FerramentasDeTexto.E_CELULA) != 0 || celulas.isEmpty()) celulas += mutableListOf<FerramentasDeTexto.TrechoMarkdown>()
                celulas.last() += trecho
            }
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                for (celula in celulas) Text(anotado(celula), Modifier.widthIn(min = 48.dp, max = 240.dp),
                    fontWeight = if (linha.nivel == 1) FontWeight.SemiBold else null)
            }
        }
    }
}

@Composable
private fun anotado(trechos: List<FerramentasDeTexto.TrechoMarkdown>): AnnotatedString {
    val apagado = LocalContentColor.current.copy(alpha = .6f)
    return buildAnnotatedString {
        for (trecho in trechos) {
            val e = trecho.estilo
            val decoracoes = listOfNotNull(
                TextDecoration.LineThrough.takeIf { (e and FerramentasDeTexto.E_RISCADO) != 0 },
                TextDecoration.Underline.takeIf { (e and FerramentasDeTexto.E_LINK) != 0 },
            )
            pushStyle(SpanStyle(
                fontWeight = if ((e and FerramentasDeTexto.E_NEGRITO) != 0) FontWeight.SemiBold else null,
                fontStyle = if ((e and FerramentasDeTexto.E_ITALICO) != 0) FontStyle.Italic else null,
                fontFamily = if ((e and FerramentasDeTexto.E_CODIGO) != 0) FontFamily.Monospace else null,
                textDecoration = if (decoracoes.isEmpty()) null else TextDecoration.combine(decoracoes),
                color = if ((e and FerramentasDeTexto.E_URL) != 0) apagado else Color.Unspecified,
            ))
            append(trecho.texto)
            pop()
        }
    }
}
