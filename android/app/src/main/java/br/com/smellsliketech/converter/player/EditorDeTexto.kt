package br.com.smellsliketech.converter.player

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.content.Context
import android.view.accessibility.AccessibilityManager
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.input.VisualTransformation
import br.com.smellsliketech.converter.traduz
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val extensoesJson = listOf(".json", ".geojson", ".webmanifest")

/**
 * Campo de texto com as ferramentas do núcleo: desfazer/refazer, localizar e substituir,
 * ir à linha, quebra de linha, contagem, posição do cursor e JSON. O estado do texto fica
 * em [TextoLocal]; este composable só pede trocas por callbacks.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun EditorDeTexto(
    nome: String,
    texto: String,
    selecao: TextRange,
    somenteLeitura: Boolean,
    historico: HistoricoDeTexto?,
    versao: Int,
    ferramentas: FerramentasDeTexto,
    aoDigitar: (String, TextRange) -> Unit,
    aoAplicar: (String, TextRange) -> Unit,
    aoRestaurar: (String) -> Unit,
    aoSelecionar: (TextRange) -> Unit,
    aviso: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var consulta by remember { mutableStateOf("") }
    var substituto by remember { mutableStateOf("") }
    var regex by remember { mutableStateOf(false) }
    var caixa by remember { mutableStateOf(false) }
    var palavra by remember { mutableStateOf(false) }
    var quebra by remember { mutableStateOf(true) }
    var linha by remember { mutableStateOf("") }
    var trechos by remember { mutableStateOf<List<IntRange>>(emptyList()) }
    var atual by remember { mutableIntStateOf(-1) }
    var resultado by remember { mutableStateOf("") }
    var contagem by remember { mutableStateOf("") }
    val context = LocalContext.current
    val aparencia = remember { AparenciaDoEditor(context) }
    val leitorDeTela = remember {
        (context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager)?.isTouchExplorationEnabled == true
    }
    // Com leitor de tela a numeração começa desligada: ela entra no texto lido em voz alta.
    var numerar by remember { mutableStateOf(aparencia.numerar(leitorDeTela)) }
    var visao by remember(nome) { mutableIntStateOf(0) }
    var realce by remember(nome) { mutableStateOf<List<FerramentasDeTexto.Trecho>>(emptyList()) }
    val linguagem = remember(nome) { FerramentasDeTexto.linguagemDe(nome) }
    val linhasDoTexto = remember(texto) { texto.count { it == '\n' } + 1 }
    val cabe = texto.length <= REALCE_CARACTERES && linhasDoTexto <= REALCE_LINHAS
    LaunchedEffect(texto, linguagem, cabe) {
        if (!cabe || linguagem == FerramentasDeTexto.SIMPLES) { realce = emptyList(); return@LaunchedEffect }
        delay(150)
        realce = try { withContext(Dispatchers.Default) { ferramentas.realcar(texto, linguagem).second } }
        catch (cancelado: CancellationException) { throw cancelado }
        catch (_: Exception) { emptyList() }
    }
    val cores = CoresDoEditor.de(aparencia.tema)
    val transformacao = if (cabe && (numerar || realce.isNotEmpty())) TransformacaoDoEditor(numerar && cabe, realce, cores)
    else VisualTransformation.None
    val opcoes = (if (regex) FerramentasDeTexto.REGEX else 0) or
        (if (caixa) 0 else FerramentasDeTexto.IGNORAR_CAIXA) or
        (if (palavra) FerramentasDeTexto.PALAVRA_INTEIRA else 0)
    val json = extensoesJson.any { nome.endsWith(it, ignoreCase = true) }
    val invalida = traduz("Expressão inválida. O Player aceita expressões sem retrovisores nem lookaround.")

    LaunchedEffect(texto, consulta, opcoes) {
        if (consulta.isEmpty()) {
            trechos = emptyList()
            atual = -1
            resultado = ""
            return@LaunchedEffect
        }
        delay(250)
        try {
            val busca = withContext(Dispatchers.Default) { ferramentas.buscar(texto, consulta, opcoes) }
            trechos = busca.trechos
            atual = -1
            resultado = when (busca.estado) {
                FerramentasDeTexto.PADRAO_INVALIDO -> invalida
                FerramentasDeTexto.LIMITE -> traduz("Mostrando as primeiras {0} ocorrências.").replace("{0}", busca.trechos.size.toString())
                else -> busca.trechos.size.toString()
            }
        } catch (cancelado: CancellationException) { throw cancelado }
        catch (_: Exception) { resultado = traduz("A busca falhou.") }
    }
    LaunchedEffect(texto) {
        delay(400)
        contagem = try {
            val total = withContext(Dispatchers.Default) { ferramentas.contar(texto) }
            traduz("{0} linhas · {1} palavras · {2} caracteres").replace("{0}", total.linhas.toString())
                .replace("{1}", total.palavras.toString()).replace("{2}", total.caracteres.toString())
        } catch (cancelado: CancellationException) { throw cancelado }
        catch (_: Exception) { "" }
    }

    fun ir(direcao: Int) {
        if (trechos.isEmpty()) return
        val de = selecao.min
        val proximo = if (direcao > 0) trechos.indexOfFirst { it.first > de || (it.first == de && atual < 0) }.takeIf { it >= 0 } ?: 0
        else trechos.indexOfLast { it.first < de }.takeIf { it >= 0 } ?: trechos.lastIndex
        atual = proximo
        aoSelecionar(TextRange(trechos[proximo].first, trechos[proximo].last + 1))
        resultado = "${proximo + 1} / ${trechos.size}"
    }

    fun substituir(somente: Int?) {
        if (somenteLeitura || consulta.isEmpty()) return
        val base = texto
        val alvo = consulta
        val novo = substituto
        val flags = opcoes
        val inicio = somente?.let { trechos[it].first } ?: 0
        scope.launch {
            try {
                val troca = withContext(Dispatchers.Default) { ferramentas.substituir(base, alvo, novo, flags, somente) }
                when {
                    troca.estado == FerramentasDeTexto.PADRAO_INVALIDO -> resultado = invalida
                    troca.texto == null -> aviso(traduz("O resultado passaria do limite do editor e não foi aplicado."))
                    else -> {
                        aoAplicar(troca.texto, TextRange(if (somente != null) inicio else 0))
                        aviso(traduz("{0} substituições.").replace("{0}", troca.total.toString()))
                    }
                }
            } catch (cancelado: CancellationException) { throw cancelado }
            catch (_: Exception) { aviso(traduz("A substituição falhou.")) }
        }
    }

    fun irParaLinha() {
        val numero = linha.toIntOrNull()?.takeIf { it >= 1 } ?: return
        val base = texto
        scope.launch {
            runCatching { withContext(Dispatchers.Default) { ferramentas.linha(base, numero).first } }
                .onSuccess { aoSelecionar(TextRange(it)) }
                .onFailure { if (it is CancellationException) throw it else aviso(traduz("Não foi possível ir à linha.")) }
        }
    }

    fun tratarJson(formatar: Boolean) {
        val base = texto
        scope.launch {
            try {
                val resultadoJson = withContext(Dispatchers.Default) { ferramentas.json(base, 2) }
                when {
                    resultadoJson.estado == FerramentasDeTexto.JSON_INVALIDO -> {
                        aviso(traduz("JSON inválido na linha {0}, coluna {1}.").replace("{0}", resultadoJson.linha.toString())
                            .replace("{1}", resultadoJson.coluna.toString()))
                        val posicao = withContext(Dispatchers.Default) { ferramentas.posicao(base, resultadoJson.linha, resultadoJson.coluna) }
                        aoSelecionar(TextRange(posicao))
                    }
                    resultadoJson.texto == null -> aviso(traduz("O resultado passaria do limite do editor e não foi aplicado."))
                    formatar && !somenteLeitura -> {
                        aoAplicar(resultadoJson.texto, TextRange.Zero)
                        aviso(traduz("JSON formatado."))
                    }
                    else -> aviso(traduz("JSON válido."))
                }
            } catch (cancelado: CancellationException) { throw cancelado }
            catch (_: Exception) { aviso(traduz("Não foi possível ler o JSON.")) }
        }
    }

    // `versao` muda a cada edição; lê-la aqui recompõe os botões de histórico.
    val podeDesfazer = versao >= 0 && historico?.podeDesfazer == true && !somenteLeitura
    val podeRefazer = versao >= 0 && historico?.podeRefazer == true && !somenteLeitura
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        val visoes = listOfNotNull(0 to "Texto", (1 to "Tabela").takeIf { linguagem == FerramentasDeTexto.L_CSV },
            (2 to "Prévia").takeIf { linguagem == FerramentasDeTexto.L_MARKDOWN })
        if (visoes.size > 1) for ((indice, rotulo) in visoes) {
            val escolhida = visao == indice
            val acao = { visao = indice }
            val marca = Modifier.semantics { selected = escolhida }
            if (escolhida) Button(onClick = acao, modifier = marca) { Text(traduz(rotulo)) }
            else OutlinedButton(onClick = acao, modifier = marca) { Text(traduz(rotulo)) }
        }
        OutlinedButton(onClick = { aparencia.zoom(-1) }, modifier = Modifier.semantics { contentDescription = traduz("Diminuir fonte") }) { Text("A−") }
        Text("${aparencia.tamanho * 100 / 15}%", Modifier.align(Alignment.CenterVertically)
            .semantics { contentDescription = traduz("Tamanho da fonte") + ": ${aparencia.tamanho * 100 / 15}%" })
        OutlinedButton(onClick = { aparencia.zoom(1) }, modifier = Modifier.semantics { contentDescription = traduz("Aumentar fonte") }) { Text("A+") }
        val temas = listOf("Escuro", "Claro", "Alto contraste")
        OutlinedButton(onClick = { aparencia.escolherTema((aparencia.tema + 1) % temas.size) }) {
            Text(traduz("Tema do editor") + ": " + traduz(temas[aparencia.tema]))
        }
        Opcao(traduz("Números de linha"), numerar) { numerar = it; aparencia.escolherNumeracao(it) }
    }
    if (!cabe) Text(traduz("Numeração e realce desligados em textos acima de {0} linhas ou 512 KiB.").replace("{0}", "%,d".format(REALCE_LINHAS)))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedButton(enabled = podeDesfazer, onClick = { historico?.desfazer()?.let(aoRestaurar) }) { Text(traduz("Desfazer")) }
        OutlinedButton(enabled = podeRefazer, onClick = { historico?.refazer()?.let(aoRestaurar) }) { Text(traduz("Refazer")) }
        Opcao(traduz("Quebra automática de linha"), quebra) { quebra = it }
        if (json) {
            OutlinedButton(onClick = { tratarJson(false) }) { Text(traduz("Validar JSON")) }
            OutlinedButton(enabled = !somenteLeitura, onClick = { tratarJson(true) }) { Text(traduz("Formatar JSON")) }
        }
    }
    val (linhaAtual, coluna) = HistoricoDeTexto.posicao(texto, selecao.start)
    val valor = TextFieldValue(texto, TextRange(selecao.start.coerceAtMost(texto.length), selecao.end.coerceAtMost(texto.length)))
    if (visao == 1) TabelaCsv(texto, somenteLeitura, ferramentas, { aoAplicar(it, selecao) }, aviso)
    else if (visao == 2) PreviaMarkdown(texto, ferramentas)
    else BoxWithConstraints(Modifier.fillMaxWidth()) {
        val largura = maxWidth
        val modificador = if (quebra) Modifier.fillMaxWidth() else Modifier.horizontalScroll(rememberScrollState()).widthIn(min = largura)
        Row(modificador) {
            OutlinedTextField(
                valor,
                { novo -> aoDigitar(novo.text, novo.selection) },
                readOnly = somenteLeitura,
                maxLines = 16,
                visualTransformation = transformacao,
                textStyle = androidx.compose.material3.LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = aparencia.tamanho.sp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = cores.fundo, unfocusedContainerColor = cores.fundo, disabledContainerColor = cores.fundo,
                    focusedTextColor = cores.texto, unfocusedTextColor = cores.texto, disabledTextColor = cores.texto, cursorColor = cores.texto,
                ),
                modifier = (if (quebra) Modifier.fillMaxWidth() else Modifier.widthIn(min = largura)).onPreviewKeyEvent { evento ->
                    if (evento.type != KeyEventType.KeyDown || !evento.isCtrlPressed) return@onPreviewKeyEvent false
                    when (evento.key) {
                        Key.Equals, Key.Plus, Key.NumPadAdd -> { aparencia.zoom(1); true }
                        Key.Minus, Key.NumPadSubtract -> { aparencia.zoom(-1); true }
                        Key.Zero, Key.NumPad0 -> { aparencia.zoom(0); true }
                        else -> false
                    }
                },
                label = { Text(traduz("Texto")) },
            )
        }
    }
    Text(traduz("Linha {0}, coluna {1}").replace("{0}", linhaAtual.toString()).replace("{1}", coluna.toString()),
        Modifier.semantics { contentDescription = traduz("Posição do cursor") })
    if (contagem.isNotEmpty()) Text(contagem)
    OutlinedTextField(consulta, { if (it.length <= 1000) consulta = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
        label = { Text(traduz("Localizar")) },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { ir(1) }))
    OutlinedTextField(substituto, { substituto = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
        label = { Text(traduz("Substituir por")) })
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Opcao(traduz("Expressão regular"), regex) { regex = it }
        Opcao(traduz("Diferenciar maiúsculas"), caixa) { caixa = it }
        Opcao(traduz("Palavra inteira"), palavra) { palavra = it }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedButton(onClick = { ir(-1) }) { Text(traduz("Anterior")) }
        OutlinedButton(onClick = { ir(1) }) { Text(traduz("Próxima")) }
        OutlinedButton(enabled = !somenteLeitura, onClick = {
            if (atual in trechos.indices) substituir(atual) else ir(1)
        }) { Text(traduz("Substituir")) }
        OutlinedButton(enabled = !somenteLeitura, onClick = { substituir(null) }) { Text(traduz("Substituir tudo")) }
        if (resultado.isNotEmpty()) Text(resultado, Modifier.semantics { contentDescription = traduz("Ocorrências") + ": " + resultado })
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(linha, { novo -> if (novo.length <= 9 && novo.all(Char::isDigit)) linha = novo }, singleLine = true,
            label = { Text(traduz("Ir à linha")) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { irParaLinha() }))
        OutlinedButton(onClick = { irParaLinha() }) { Text(traduz("Ir")) }
    }
}

/** Caixa de seleção e rótulo formam um só alvo de toque e de acessibilidade. */
@Composable
private fun Opcao(rotulo: String, marcada: Boolean, aoMudar: (Boolean) -> Unit) {
    Row(Modifier.toggleable(marcada, role = Role.Checkbox, onValueChange = aoMudar).padding(end = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Checkbox(marcada, null)
        Text(rotulo)
    }
}

