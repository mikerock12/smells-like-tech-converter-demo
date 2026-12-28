package br.com.smellsliketech.converter.ui

import br.com.smellsliketech.converter.traduzNumerada
import android.net.Uri
import br.com.smellsliketech.converter.traduz

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import br.com.smellsliketech.converter.imagem.DocumentoDeImagem
import br.com.smellsliketech.converter.imagem.RetoquesDaImagem
import br.com.smellsliketech.converter.imagem.TemaDaColagem
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import kotlin.math.min
import kotlin.math.roundToInt

private val CURVAS = listOf<Pair<String, List<List<Double>>?>>(
    "Linear (sem curva)" to null,
    "Contraste em S" to listOf(listOf(0.0, 0.0), listOf(0.25, 0.18), listOf(0.75, 0.84), listOf(1.0, 1.0)),
    "Contraste suave" to listOf(listOf(0.0, 0.0), listOf(0.25, 0.22), listOf(0.75, 0.79), listOf(1.0, 1.0)),
    "Desbotado" to listOf(listOf(0.0, 0.12), listOf(0.5, 0.52), listOf(1.0, 0.94)),
    "Clarear meios-tons" to listOf(listOf(0.0, 0.0), listOf(0.5, 0.62), listOf(1.0, 1.0)),
    "Escurecer meios-tons" to listOf(listOf(0.0, 0.0), listOf(0.5, 0.4), listOf(1.0, 1.0)),
)
private data class ControleDeImagem(val chave: String, val nome: String, val faixa: ClosedFloatingPointRange<Float>, val ajuda: String)
private val AJUSTES = listOf(
    ControleDeImagem("exposicao", "Exposição", -4f..4f, "Aumenta ou diminui a quantidade de luz na imagem inteira."),
    ControleDeImagem("brilho", "Brilho", -1f..1f, "Clareia ou escurece principalmente os tons intermediários."),
    ControleDeImagem("contraste", "Contraste", 0f..4f, "Muda a diferença entre áreas claras e escuras. O valor neutro é 1."),
    ControleDeImagem("realces", "Realces", -1f..1f, "Ajusta regiões claras, como nuvens e reflexos."),
    ControleDeImagem("sombras", "Sombras", -1f..1f, "Revela ou escurece detalhes nas áreas com pouca luz."),
    ControleDeImagem("brancos", "Brancos", -1f..1f, "Muda os pontos mais claros da foto."),
    ControleDeImagem("pretos", "Pretos", -1f..1f, "Muda os pontos mais escuros da foto."),
    ControleDeImagem("gama", "Gama", 0.1f..10f, "Equilibra os meios-tons e preserva os extremos. O valor neutro é 1."),
    ControleDeImagem("temperatura", "Temperatura", -1f..1f, "Para a esquerda a foto fica mais fria, para a direita mais quente."),
    ControleDeImagem("matiz", "Matiz geral", -1f..1f, "Corrige o tom da luz entre verde e magenta."),
    ControleDeImagem("saturacao", "Saturação", 0f..4f, "Muda a intensidade de todas as cores. Em 0, a foto fica em tons de cinza."),
    ControleDeImagem("vibrance", "Vibração", -1f..1f, "Altera principalmente as cores que já são menos intensas."),
    ControleDeImagem("vinheta", "Vinheta", -1f..1f, "Escurece ou clareia as bordas para destacar o centro."),
    ControleDeImagem("granulacao", "Granulação", 0f..1f, "Adiciona textura parecida com a do filme fotográfico."),
    ControleDeImagem("nitidez", "Nitidez", 0f..2f, "Realça bordas e detalhes. Use pouco para evitar contornos exagerados."),
    ControleDeImagem("desfoque", "Desfoque", 0f..100f, "Suaviza detalhes da camada. Um valor maior deixa a foto mais embaçada."),
)

private val PAINEIS = linkedMapOf(
    "Luz e cor" to "Corrija exposição, contraste, temperatura e intensidade das cores.",
    "Efeitos" to "Aplique vinheta, granulação, nitidez ou desfoque à camada selecionada.",
    "Camadas" to "Selecione uma foto, texto ou forma. Altere a ordem, a visibilidade e a opacidade.",
    "Curvas" to "Mude como os tons da foto passam do escuro ao claro. Comece por Todos os canais.",
    "Cor seletiva (HSL)" to "Escolha uma cor para ajustar seu tom, sua intensidade ou sua luminosidade.",
    "Correções e retoques" to "Remova o fundo ou objetos. Retoque áreas da foto e aplique maquiagem com o pincel.",
    "Pincéis e seleção" to "Use a máscara para revelar ou esconder áreas da camada sem apagar pixels.",
    "Composição" to "Recorte na foto, mude o tamanho da imagem e escolha o fundo.",
    "Adicionar" to "Inclua outra foto, um texto ou uma forma na composição.",
    "Posição" to "Arraste na prévia para mover a camada ou ajuste posição, tamanho e rotação.",
    "Texto" to "Edite o conteúdo da camada e escolha fonte, alinhamento e estilo.",
    "Forma" to "Mude o contorno, o preenchimento e o tamanho da forma.",
    "Colagem" to "Escolha um tema e monte uma composição com várias fotos.",
    "Salvar e exportar" to "Salve as camadas para continuar editando ou exporte a imagem pronta.",
)
private val FAIXAS = listOf("Vermelho", "Laranja", "Amarelo", "Verde", "Aqua", "Azul", "Roxo", "Magenta")
private val COR = Regex("#[0-9a-fA-F]{6}([0-9a-fA-F]{2})?")

/** Deslizante com − e + nas pontas; aplica ao soltar (ou a cada toque nos botões). */
@Composable
private fun Ajuste(rotulo: String, inicial: Double, faixa: ClosedFloatingPointRange<Float>, livre: Boolean, ajuda: String? = null, aplicar: (Double) -> Unit) {
    var valor by remember(inicial) { mutableFloatStateOf(inicial.toFloat()) }
    val passo = (faixa.endInclusive - faixa.start) / 100f
    Text("${traduz(rotulo)} · %.2f".format(valor), style = MaterialTheme.typography.titleSmall)
    if (ajuda != null) AjudaDaImagem(ajuda)
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(enabled = livre, onClick = { valor = (valor - passo).coerceIn(faixa); aplicar(valor.toDouble()) },
            modifier = Modifier.semantics { contentDescription = traduz("Diminuir {0}", traduz(rotulo)) }) { Text("−") }
        Slider(value = valor.coerceIn(faixa), enabled = livre, valueRange = faixa, onValueChange = { valor = it },
            onValueChangeFinished = { if (valor != inicial.toFloat()) aplicar(valor.toDouble()) },
            modifier = Modifier.weight(1f).semantics { contentDescription = traduz(rotulo) })
        TextButton(enabled = livre, onClick = { valor = (valor + passo).coerceIn(faixa); aplicar(valor.toDouble()) },
            modifier = Modifier.semantics { contentDescription = traduz("Aumentar {0}", traduz(rotulo)) }) { Text("+") }
    }
}

@Composable
private fun Interruptor(rotulo: String, ligado: Boolean, livre: Boolean, mudar: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Switch(checked = ligado, enabled = livre, onCheckedChange = mudar)
        Spacer(Modifier.width(8.dp))
        Text(traduz(rotulo))
    }
}

/** Campo de cor #rrggbb aplicado pelo botão. */
@Composable
private fun CampoDeCor(rotulo: String, inicial: String, livre: Boolean, aplicar: (String) -> Unit) {
    var valor by remember(inicial) { mutableStateOf(inicial) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(value = valor, onValueChange = { valor = it.take(9) }, label = { Text(traduz(rotulo)) }, singleLine = true,
            isError = !COR.matches(valor), modifier = Modifier.weight(1f))
        TextButton(enabled = livre && COR.matches(valor) && valor != inicial, onClick = { aplicar(valor) }) { Text(traduz("Aplicar")) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Fichas(opcoes: List<String>, selecionada: Int, livre: Boolean, escolher: (Int) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        opcoes.forEachIndexed { i, nome -> FilterChip(selected = i == selecionada, enabled = livre, onClick = { escolher(i) }, label = { Text(traduz(nome)) }) }
    }
}

private fun pontos(p: List<List<Double>>?) = p?.let { JSONArray(it.map { q -> JSONArray(q) }) } ?: JSONObject.NULL

@Composable
private fun AjudaDaImagem(texto: String) {
    Text(traduz(texto), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
}

/** Menu expandido dentro do painel. O espaço da foto permanece independente. */
@Composable
private fun OpcoesDaImagem(rotulo: String, opcoes: List<String>, selecionada: Int, livre: Boolean, escolher: (Int) -> Unit) {
    var aberto by rememberSaveable(rotulo) { mutableStateOf(false) }
    OutlinedButton(enabled = livre, onClick = { aberto = !aberto }, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(traduz(rotulo), style = MaterialTheme.typography.labelMedium)
                Text(traduz(opcoes.getOrNull(selecionada) ?: "Escolher"), maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Text(if (aberto) "▴" else "▾")
        }
    }
    if (aberto) opcoes.forEachIndexed { i, nome ->
        TextButton(enabled = livre, modifier = Modifier.fillMaxWidth(), onClick = { escolher(i); aberto = false }) {
            Text(if (i == selecionada) "✓ ${traduz(nome)}" else traduz(nome), modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun OpcoesDeColagem(tema: TemaDaColagem?, escolher: (TemaDaColagem) -> Unit) {
    for (opcao in TemaDaColagem.entries) {
        val borda = if (tema == opcao) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
        OutlinedCard(onClick = { escolher(opcao) }, border = androidx.compose.foundation.BorderStroke(1.dp, borda)) {
            Row(Modifier.fillMaxWidth().padding(9.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Canvas(Modifier.size(54.dp, 56.dp)) {
                    val s = minOf(size.width / opcao.largura, size.height / opcao.altura)
                    val origem = Offset((size.width - opcao.largura * s) / 2, (size.height - opcao.altura * s) / 2)
                    drawRect(Color(android.graphics.Color.parseColor(opcao.fundo)), origem, Size(opcao.largura * s, opcao.altura * s))
                    for (espaco in opcao.espacos) {
                        drawRect(Color(android.graphics.Color.parseColor(opcao.moldura)),
                            origem + Offset(espaco.x * s, espaco.y * s), Size(espaco.largura * s, espaco.altura * s))
                    }
                }
                Column(Modifier.weight(1f)) {
                    Text(traduz(opcao.titulo), style = MaterialTheme.typography.titleSmall)
                    AjudaDaImagem(opcao.descricao)
                }
                if (tema == opcao) Text("✓", color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EditorDeImagem(
    voltar: () -> Unit,
    podeExportar: Boolean,
    ampliadorPago: Boolean,
    abrirLicenca: () -> Unit,
    projetoInicial: String? = null,
    aoConsumirProjetoInicial: () -> Unit = {},
    modelo: EditorImagemModelo = viewModel(),
    envioDoPlayer: br.com.smellsliketech.converter.player.EnvioDoPlayer? = null,
    aoImportarDoPlayer: () -> Unit = {},
    abrirNoPlayer: ((Uri, String) -> Unit)? = null,
) {
    LaunchedEffect(projetoInicial) {
        val pid = projetoInicial
        if (!pid.isNullOrBlank()) {
            aoConsumirProjetoInicial()
            modelo.abrirDaBiblioteca(pid)
        } else {
            modelo.recarregarBiblioteca()
        }
    }
    var painel by rememberSaveable { mutableStateOf("") }
    var menuAberto by rememberSaveable { mutableStateOf(true) }
    // O recorte desenhado na tela (fica só enquanto o painel Composição está aberto).
    var recorte by remember { mutableStateOf<EstadoDoRecorte?>(null) }
    LaunchedEffect(painel) { if (painel != "Composição") recorte = null }
    var pincel by rememberSaveable { mutableStateOf(false) }
    var remover by rememberSaveable { mutableStateOf(false) }
    var borracha by rememberSaveable { mutableFloatStateOf(24f) }
    var raioDoPincel by rememberSaveable { mutableFloatStateOf(40f) }
    var durezaDoPincel by rememberSaveable { mutableFloatStateOf(0.5f) }
    var apagar by rememberSaveable { mutableStateOf(true) }
    var arraste by remember { mutableStateOf("") }
    var tema by rememberSaveable { mutableStateOf<TemaDaColagem?>(null) }
    var confirmarColagem by rememberSaveable { mutableStateOf(false) }
    var texto by rememberSaveable { mutableStateOf("") }
    var formato by rememberSaveable { mutableStateOf("jxl") }
    var imagemPronta by rememberSaveable { mutableStateOf<String?>(null) }
    var ampliar by rememberSaveable { mutableStateOf(false) }
    var resolucao by rememberSaveable { mutableIntStateOf(0) }
    var confirmarSaida by rememberSaveable { mutableStateOf(false) }
    var sairDepoisDeSalvar by rememberSaveable { mutableStateOf(false) }
    val doc = modelo.documento
    val livre = !modelo.ocupado
    val lista = doc?.getJSONArray("layers")
    val c = lista?.optJSONObject(modelo.indice)
    val tipo = c?.getString("tipo")
    val abrir = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            pincel = false
            remover = false
            modelo.abrir(uri)
        }
    }
    val fotos = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) tema?.let {
            pincel = false
            remover = false
            modelo.criarColagem(it, uris)
        }
    }
    fun sairDoEstudio() {
        confirmarSaida = false
        modelo.fechar()
        voltar()
    }
    val salvar = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val fechar = sairDepoisDeSalvar
        sairDepoisDeSalvar = false
        val pronta = imagemPronta
        imagemPronta = null
        if (pronta != null) modelo.concluirExportacao(uri, pronta)
        else if (uri != null) modelo.salvarProjeto(uri, aoSalvar = if (fechar) ::sairDoEstudio else null)
    }

    fun salvarProjeto(sair: Boolean) {
        val titulo = doc?.getString("title") ?: return
        imagemPronta = null
        sairDepoisDeSalvar = sair
        confirmarSaida = false
        salvar.launch("$titulo.sltimage")
    }

    fun pedirSaida() {
        if (!livre) return
        if (modelo.alterado) confirmarSaida = true else sairDoEstudio()
    }

    val status: @Composable () -> Unit = {
        if (modelo.ocupado || modelo.mensagem.isNotEmpty()) {
            Column(Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }) {
                if (modelo.ocupado) LinearProgressIndicator(Modifier.fillMaxWidth())
                AjudaDaImagem(if (modelo.ocupado) modelo.operacao else modelo.mensagem)
            }
        }
    }
    val colagem: @Composable () -> Unit = {
        OpcoesDeColagem(tema) { tema = it; confirmarColagem = false }
        tema?.let { escolhido ->
            AjudaDaImagem("Selecione ${escolhido.espacos.size} fotos na ordem desejada. Cada foto fica em uma camada editável.")
            if (confirmarColagem) {
                AjudaDaImagem("Esta colagem abrirá um novo projeto. Salve o atual antes de continuar.")
                TextButton(onClick = { confirmarColagem = false; painel = "Salvar e exportar" }) { Text(traduz("Voltar para salvar")) }
            }
            Button(enabled = livre, onClick = {
                if (doc != null && !confirmarColagem) confirmarColagem = true
                else {
                    confirmarColagem = false
                    fotos.launch(arrayOf("image/*", "application/octet-stream"))
                }
            }) { Text(if (confirmarColagem) traduz("Continuar e escolher fotos") else traduz("Escolher {0} fotos", escolhido.espacos.size)) }
        }
    }

    val previa: @Composable (Modifier) -> Unit = { modifier ->
        Surface(modifier.clipToBounds(), shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surface) {
            modelo.preview?.let { previa ->
                var area by remember { mutableStateOf(IntSize.Zero) }
                val quadro = doc?.getJSONObject("canvas")
                val largura = quadro?.getInt("width") ?: previa.width
                val altura = quadro?.getInt("height") ?: previa.height
                val ferramentaAtiva = pincel || remover || painel == "Posição"
                var riscos by remember { mutableStateOf(emptyList<Offset>()) }
                fun escala() = min(area.width / largura.toFloat(), area.height / altura.toFloat())
                fun origem(s: Float) = Offset((area.width - largura * s) / 2, (area.height - altura * s) / 2)
                // Converte o toque (px da tela) para pixels do documento: a prévia fica centralizada e inteira.
                fun noDocumento(p: Offset): Offset? {
                    val s = escala()
                    if (s <= 0) return null
                    val local = (p - origem(s)) / s
                    return local.takeIf { it.x in 0f..largura.toFloat() && it.y in 0f..altura.toFloat() }
                }
                val bloqueada = c?.optBoolean("bloqueada") ?: true
                Box(Modifier.fillMaxSize().clipToBounds().background(Color(0xFF24242B)).onSizeChanged { area = it }
                        .pointerInput(modelo.indice, largura, altura, ferramentaAtiva, pincel, remover, borracha, bloqueada, livre, raioDoPincel, durezaDoPincel, apagar) {
                            if (!ferramentaAtiva || bloqueada || !livre) return@pointerInput
                            var inicio: Offset? = null
                            var ultimo: Offset? = null
                            val traco = mutableListOf<Offset>()
                            detectDragGestures(
                                onDragStart = { p -> inicio = noDocumento(p); ultimo = inicio; traco.clear(); inicio?.let(traco::add) },
                                onDrag = { _, mudanca ->
                                    val u = ultimo ?: return@detectDragGestures
                                    val escala = escala().coerceAtLeast(0.001f)
                                    val novo = Offset(u.x + mudanca.x / escala, u.y + mudanca.y / escala)
                                    ultimo = novo
                                    if (pincel || remover) {
                                        if ((novo - (traco.lastOrNull() ?: novo)).getDistance() >= 1f && traco.size < 2048) traco += novo
                                        riscos = traco.toList()
                                    }
                                    else inicio?.let { arraste = "Mover: ${(novo.x - it.x).roundToInt()}, ${(novo.y - it.y).roundToInt()} px" }
                                },
                                onDragEnd = {
                                    val i = inicio
                                    val u = ultimo
                                    arraste = ""
                                    riscos = emptyList()
                                    if (i == null || u == null) return@detectDragGestures
                                    if (remover) {
                                        modelo.remover(traco.map { doubleArrayOf(it.x.toDouble(), it.y.toDouble()) }, borracha.toDouble())
                                    } else if (pincel) {
                                        val pontosDoTraco = JSONArray(traco.map { JSONArray(listOf((it.x * 10).roundToInt() / 10.0, (it.y * 10).roundToInt() / 10.0)) })
                                        modelo.editar { camada ->
                                            val m = camada.optJSONObject("mascara")?.takeIf { it.getString("tipo") == "pincel" }
                                                ?: JSONObject().put("tipo", "pincel").put("invertida", false).put("tracos", JSONArray())
                                            // Numa máscara invertida (retoques e maquiagem) o pincel pinta ao contrário.
                                            m.getJSONArray("tracos").put(JSONObject().put("pontos", pontosDoTraco).put("raio", raioDoPincel.toDouble())
                                                .put("dureza", durezaDoPincel.toDouble()).put("apagar", RetoquesDaImagem.apagarNaMascara(apagar, m.getBoolean("invertida"))))
                                            camada.put("mascara", m)
                                        }
                                    } else {
                                        val dx = (u.x - i.x).roundToInt()
                                        val dy = (u.y - i.y).roundToInt()
                                        if (dx != 0 || dy != 0) modelo.editar { camada ->
                                            camada.put("x", (camada.getDouble("x") + dx).coerceIn(-32768.0, 32768.0))
                                                .put("y", (camada.getDouble("y") + dy).coerceIn(-32768.0, 32768.0))
                                        }
                                    }
                                },
                                onDragCancel = { arraste = ""; riscos = emptyList() },
                            )
                        }) {
                Canvas(Modifier.fillMaxSize()) {
                    val s = min(size.width / largura, size.height / altura)
                    val passo = 12.dp.toPx()
                    val w = largura * s
                    val h = altura * s
                    val x = (size.width - w) / 2
                    val y = (size.height - h) / 2
                    for (linha in 0 until kotlin.math.ceil(h / passo).toInt()) {
                        for (coluna in 0 until kotlin.math.ceil(w / passo).toInt()) {
                            val cor = if ((linha + coluna) % 2 == 0) Color(0xFF53535D) else Color(0xFF3C3C46)
                            drawRect(cor, Offset(x + coluna * passo, y + linha * passo),
                                Size(min(passo, w - coluna * passo), min(passo, h - linha * passo)))
                        }
                    }
                }
                Image(previa.asImageBitmap(), traduz("Prévia da composição, {0} × {1} px", "$largura", "$altura"),
                        contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                    if (riscos.isNotEmpty()) {
                        Canvas(Modifier.fillMaxSize()) {
                            val s = escala()
                            val margem = origem(s)
                            val cor = if (remover) Color(0xBFFF8C72) else Color(0xAAFFC35D)
                            val raio = (if (remover) borracha else raioDoPincel) * s
                            val d = Path()
                            riscos.forEachIndexed { i, p ->
                                val ponto = margem + p * s
                                if (i == 0) d.moveTo(ponto.x, ponto.y) else d.lineTo(ponto.x, ponto.y)
                            }
                            if (riscos.size == 1) drawCircle(cor, raio, margem + riscos.first() * s)
                            else drawPath(d, cor, style = Stroke(2 * raio, cap = StrokeCap.Round, join = StrokeJoin.Round))
                        }
                    }
                    recorte?.takeIf { it.largura == largura && it.altura == altura }?.let { SobreposicaoDoRecorte(it) }
                    if (arraste.isNotEmpty()) {
                        Surface(Modifier.align(Alignment.BottomCenter).padding(6.dp), color = MaterialTheme.colorScheme.surface) {
                            Text(traduzNumerada(arraste), modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
                        }
                    }
                }
            }

        }
    }
    val ferramentas: @Composable (Modifier) -> Unit = { modifier ->
        if (doc != null && lista != null) {
            val quadro = doc.getJSONObject("canvas")
            val paineis = PAINEIS.filterKeys { nome ->
                when (nome) {
                    "Correções e retoques" -> tipo == "foto"
                    "Texto" -> tipo == "texto"
                    "Forma" -> tipo == "forma"
                    "Posição", "Luz e cor", "Efeitos", "Curvas", "Cor seletiva (HSL)", "Pincéis e seleção" -> c != null
                    else -> true
                }
            }
            val aberto = painel.takeIf(paineis::containsKey).orEmpty()
            Surface(modifier, shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surface) {
                Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = {
                            if (aberto.isNotEmpty()) painel = "" else menuAberto = !menuAberto
                        }) {
                            Text(when {
                                aberto.isNotEmpty() -> traduz("‹ Ferramentas")
                                menuAberto -> traduz("Ferramentas ▴")
                                else -> traduz("Ferramentas ▾")
                            })
                        }
                        Row {
                            TextButton(onClick = { modelo.historico(true) }, enabled = livre && modelo.podeDesfazer) { Text(traduz("Desfazer")) }
                            TextButton(onClick = { modelo.historico(false) }, enabled = livre && modelo.podeRefazer) { Text(traduz("Refazer")) }
                        }
                    }
                    if (menuAberto) key(aberto) {
                        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(7.dp)) {
                            if (aberto.isEmpty()) {
                                for ((nome, descricao) in paineis) {
                                    OutlinedCard(onClick = { painel = nome }, modifier = Modifier.fillMaxWidth()) {
                                        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp)) {
                                            Text(traduz(nome), style = MaterialTheme.typography.titleSmall)
                                            AjudaDaImagem(descricao)
                                        }
                                    }
                                }
                            } else {
                                Text(traduzNumerada(aberto), style = MaterialTheme.typography.titleLarge)
                                AjudaDaImagem(paineis.getValue(aberto))
                                when (aberto) {
                                    "Composição" -> {
                                        val w = quadro.getInt("width")
                                        val h = quadro.getInt("height")
                                        val emCurso = recorte?.takeIf { it.largura == w && it.altura == h }
                                        Text(traduz("Recortar"), style = MaterialTheme.typography.titleMedium)
                                        if (emCurso == null) {
                                            AjudaDaImagem("Recorte em retângulo, círculo ou à mão livre, direto na foto.")
                                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                listOf("retangulo" to "Recortar em retângulo", "circulo" to "Recortar em círculo", "livre" to "Recortar à mão livre")
                                                    .forEach { (forma, nome) ->
                                                        OutlinedButton(enabled = livre, onClick = {
                                                            recorte = EstadoDoRecorte(w, h).also { it.escolherForma(forma) }
                                                        }) { Text(traduz(nome)) }
                                                    }
                                            }
                                        } else ControlesDoRecorte(emCurso, livre, aplicar = {
                                            modelo.recortarNaTela(emCurso.forma, emCurso.area,
                                                emCurso.contorno.map { doubleArrayOf(it.x.toDouble(), it.y.toDouble()) })
                                            recorte = null
                                        }, cancelar = { recorte = null })
                                        TextButton(onClick = modelo::girar, enabled = livre) { Text(traduz("Girar 90°")) }
                                        HorizontalDivider()
                                        ControlesDoTamanho(quadro, livre, modelo::tamanho)
                                        HorizontalDivider()
                                        ControlesDoFundo(doc, livre, modelo)
                                    }
                                    "Adicionar" -> {
                                        Button(onClick = { abrir.launch(arrayOf("*/*")) }, enabled = livre) { Text(traduz("Abrir foto ou projeto")) }
                                        OutlinedTextField(value = texto, onValueChange = { texto = it.take(4096) }, label = { Text(traduz("Texto da nova camada")) })
                                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            TextButton(onClick = { modelo.texto(texto); texto = "" }, enabled = livre && texto.isNotBlank() && lista.length() < 64) { Text(traduz("Adicionar texto")) }
                                            DocumentoDeImagem.FORMAS.forEachIndexed { i, forma ->
                                                TextButton(onClick = { modelo.forma(forma) }, enabled = livre && lista.length() < 64) {
                                                    Text("+ " + traduz(DocumentoDeImagem.ROTULOS_DAS_FORMAS[i]))
                                                }
                                            }
                                        }
                                    }
                                    "Colagem" -> colagem()
                                    "Salvar e exportar" -> {
                                        Button(onClick = { salvarProjeto(false) }, enabled = livre) { Text(traduz("Salvar projeto")) }
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Checkbox(checked = ampliar && ampliadorPago, enabled = livre && ampliadorPago, onCheckedChange = { ampliar = it })
                                            Text(traduz("Ampliar 2× na exportação · criação da SLTI (licença paga)"))
                                        }
                                        val extensoes = listOf("jxl", "png", "webp", "jpg")
                                        OpcoesDaImagem("Formato da imagem", listOf("JPEG XL · sem perdas", "PNG · transparência", "WebP · leve", "JPG · compatível"), extensoes.indexOf(formato), livre) {
                                            formato = extensoes[it]
                                        }
                                        val tamanhos = listOf(0, 4096, 2048, 1280)
                                        OpcoesDaImagem("Resolução de exportação", listOf("Original", "Até 4.096 px", "Até 2.048 px", "Até 1.280 px"),
                                            tamanhos.indexOf(resolucao), livre) { resolucao = tamanhos[it] }
                                        AjudaDaImagem("As opções menores limitam o lado maior da imagem exportada e usam menos memória.")
                                        Button(onClick = {
                                            if (podeExportar) {
                                                val dobrar = ampliar && ampliadorPago
                                                val nome = doc.getString("title") + (if (dobrar) "-2x." else ".") + formato
                                                modelo.prepararExportacao(formato, dobrar, resolucao) { pronta ->
                                                    sairDepoisDeSalvar = false
                                                    imagemPronta = pronta
                                                    salvar.launch(nome)
                                                }
                                            } else abrirLicenca()
                                        }, enabled = livre) { Text(traduz("Exportar imagem")) }

                                    }
                                    else -> {
                                        if (aberto == "Camadas") {
                                            val ordem = (lista.length() - 1 downTo 0).toList()
                                            if (ordem.isEmpty()) AjudaDaImagem("Abra uma foto ou use Adicionar para criar a primeira camada.")
                                            else OpcoesDaImagem("Camada selecionada", ordem.map { i ->
                                                val camada = lista.getJSONObject(i)
                                                camada.getString("nome") + (if (camada.getBoolean("visivel")) "" else " · oculta") +
                                                    (if (camada.getBoolean("bloqueada")) " · bloqueada" else "")
                                            }, ordem.indexOf(modelo.indice), livre) {
                                                modelo.indice = ordem[it]
                                                pincel = false
                                                remover = false
                                            }
                                            if (c != null) FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                                TextButton(onClick = { modelo.mover(1) }, enabled = livre && modelo.indice + 1 < lista.length()) { Text(traduz("Para frente")) }
                                                TextButton(onClick = { modelo.mover(-1) }, enabled = livre && modelo.indice > 0) { Text(traduz("Para trás")) }
                                                TextButton(onClick = modelo::duplicar, enabled = livre && lista.length() < 64) { Text(traduz("Duplicar")) }
                                                TextButton(onClick = modelo::excluir, enabled = livre) { Text(traduz("Excluir")) }
                                            }
                                        }
                                        if (c != null) key(c.getString("id")) {
                                            when (aberto) {
                                                "Correções e retoques" -> {
                                                    FilterChip(selected = remover, enabled = livre && !c.getBoolean("bloqueada"), onClick = {
                                                        remover = !remover
                                                        pincel = false
                                                    }, label = { Text(if (remover) traduz("Remover objeto ativo") else traduz("Remover objeto")) })
                                                    if (remover) {
                                                        AjudaDaImagem("Pinte sobre o objeto na prévia. A região é preenchida com as cores e a textura ao redor.")
                                                        Text(traduz("Tamanho da marcação · {0} px", "%.0f".format(borracha)))
                                                        Slider(borracha, { borracha = it }, valueRange = 2f..200f, enabled = livre,
                                                            modifier = Modifier.semantics { contentDescription = traduz("Tamanho da marcação") })
                                                    }
                                                    AjudaDaImagem("Remover o fundo tenta separar o assunto principal e guarda a foto original em uma camada oculta.")
                                                    Button(onClick = modelo::removerFundo, enabled = livre && lista.length() < 64) { Text(traduz("Remover o fundo da foto")) }
                                                    AjudaDaImagem("Cada retoque cria uma camada. Pinte na prévia para mostrar o efeito onde quiser e regule a intensidade em Camadas → Opacidade.")
                                                    for ((grupo, titulo) in listOf("rosto" to "Rosto", "maquiagem" to "Maquiagem")) {
                                                        Text(traduz(titulo), style = MaterialTheme.typography.titleMedium)
                                                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                            for (r in modelo.retoques.retoques.filter { it.grupo == grupo }) AssistChip(enabled = livre && lista.length() < 64, onClick = {
                                                                modelo.retocar { foto, canvas -> listOf(modelo.retoques.camada(r.id, foto, canvas, UUID.randomUUID().toString())) }
                                                                pincel = true; remover = false; apagar = false; painel = "Pincéis e seleção"
                                                            }, label = { Text(traduz(r.rotulo)) })
                                                        }
                                                    }
                                                    Text(traduz("Maquiagem pronta"), style = MaterialTheme.typography.titleMedium)
                                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                        for (m in modelo.retoques.maquiagens) AssistChip(enabled = livre && lista.length() + m.itens.size <= 64, onClick = {
                                                            modelo.retocar { foto, canvas -> modelo.retoques.maquiagem(m.id, foto, canvas, m.itens.map { UUID.randomUUID().toString() }) }
                                                            pincel = true; remover = false; apagar = false; painel = "Pincéis e seleção"
                                                        }, label = { Text(traduz(m.rotulo)) })
                                                    }
                                                }
                                                "Camadas" -> {
                                                    var nome by remember(c.getString("nome")) { mutableStateOf(c.getString("nome")) }
                                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                                        OutlinedTextField(value = nome, onValueChange = { nome = it.take(512) }, label = { Text(traduz("Nome")) }, singleLine = true, modifier = Modifier.weight(1f))
                                                        TextButton(enabled = livre && nome.isNotBlank() && nome != c.getString("nome"), onClick = { modelo.editar("nome", nome) }) { Text(traduz("Aplicar")) }
                                                    }
                                                    Interruptor("Visível", c.getBoolean("visivel"), livre) { modelo.editar("visivel", it) }
                                                    Interruptor("Bloqueada (não move com o dedo)", c.optBoolean("bloqueada"), livre) { modelo.editar("bloqueada", it) }
                                                    Interruptor("Recortar na camada de baixo", c.optBoolean("recorte"), livre) { modelo.editar("recorte", it) }
                                                    Ajuste("Opacidade", c.getDouble("opacidade"), 0f..1f, livre) { modelo.editar("opacidade", it) }
                                                    Text(traduz("Modo de mistura"), style = MaterialTheme.typography.titleSmall)
                                                    AjudaDaImagem("Define como esta camada se combina com as de baixo. Multiplicar escurece e Tela clareia.")
                                                    Fichas(DocumentoDeImagem.ROTULOS_DAS_MISTURAS, DocumentoDeImagem.MISTURAS.indexOf(c.getString("mistura")), livre) {
                                                        modelo.editar("mistura", DocumentoDeImagem.MISTURAS[it])
                                                    }
                                                }
                                                "Posição" -> {
                                                    val w = quadro.getInt("width").toFloat()
                                                    val h = quadro.getInt("height").toFloat()
                                                    Ajuste("Posição horizontal", c.getDouble("x"), -w..w, livre) { modelo.editar("x", it) }
                                                    Ajuste("Posição vertical", c.getDouble("y"), -h..h, livre) { modelo.editar("y", it) }
                                                    Ajuste("Escala", c.getDouble("escala"), 0.01f..4f, livre) { modelo.editar("escala", it) }
                                                    Ajuste("Rotação (graus)", c.getDouble("angulo"), -180f..180f, livre) { modelo.editar("angulo", it) }
                                                    Text(traduz("Perspectiva: desloque os cantos (px)"), style = MaterialTheme.typography.titleMedium)
                                                    AjudaDaImagem("Mova um canto para corrigir uma foto inclinada ou criar um efeito de profundidade.")
                                                    val p = c.optJSONArray("perspectiva")
                                                    val cantos = listOf("Sup. esq.", "Sup. dir.", "Inf. dir.", "Inf. esq.")
                                                    val lado = maxOf(w, h)
                                                    for (i in 0 until 8) {
                                                        Ajuste("${cantos[i / 2]} ${if (i % 2 == 0) "X" else "Y"}", p?.getDouble(i) ?: 0.0, -lado..lado, livre) { v ->
                                                            modelo.editar { camada ->
                                                                val atualP = camada.optJSONArray("perspectiva") ?: JSONArray(List(8) { 0.0 })
                                                                atualP.put(i, v)
                                                                val nula = (0 until 8).all { atualP.getDouble(it) == 0.0 }
                                                                camada.put("perspectiva", if (nula) JSONObject.NULL else atualP)
                                                            }
                                                        }
                                                    }
                                                    TextButton(enabled = livre && p != null, onClick = { modelo.editar("perspectiva", JSONObject.NULL) }) { Text(traduz("Sem perspectiva")) }
                                                }
                                                "Texto" -> {
                                                    var conteudo by remember(c.getString("texto")) { mutableStateOf(c.getString("texto")) }
                                                    OutlinedTextField(value = conteudo, onValueChange = { conteudo = it.take(4096) }, label = { Text(traduz("Texto da camada")) })
                                                    TextButton(enabled = livre && conteudo != c.getString("texto"), onClick = { modelo.editar("texto", conteudo) }) { Text(traduz("Aplicar texto")) }
                                                    CampoDeCor("Cor", c.getString("cor"), livre) { modelo.editar("cor", it) }
                                                    Ajuste("Tamanho (px)", c.getDouble("tamanho"), 1f..512f, livre) { modelo.editar("tamanho", it) }
                                                    Ajuste("Entrelinha", c.getDouble("entrelinha"), 0.5f..4f, livre) { modelo.editar("entrelinha", it) }
                                                    Text(traduz("Fonte"))
                                                    Fichas(listOf("Sem serifa", "Com serifa", "Monoespaçada", "Título"), DocumentoDeImagem.FONTES.indexOf(c.getString("fonte")), livre) {
                                                        modelo.editar("fonte", DocumentoDeImagem.FONTES[it])
                                                    }
                                                    Fichas(listOf("Esquerda", "Centro", "Direita"), DocumentoDeImagem.ALINHAMENTOS.indexOf(c.getString("alinhamento")), livre) {
                                                        modelo.editar("alinhamento", DocumentoDeImagem.ALINHAMENTOS[it])
                                                    }
                                                    Interruptor("Negrito", c.getBoolean("negrito"), livre) { modelo.editar("negrito", it) }
                                                    Interruptor("Itálico", c.getBoolean("italico"), livre) { modelo.editar("italico", it) }
                                                    val contorno = c.optJSONObject("contorno")
                                                    Interruptor("Contorno", contorno != null, livre) {
                                                        modelo.editar("contorno", if (it) JSONObject().put("cor", "#000000").put("largura", 3.0) else JSONObject.NULL)
                                                    }
                                                    if (contorno != null) {
                                                        CampoDeCor("Cor do contorno", contorno.getString("cor"), livre) { v -> modelo.editar { it.getJSONObject("contorno").put("cor", v) } }
                                                        Ajuste("Largura do contorno", contorno.getDouble("largura"), 0f..64f, livre) { v -> modelo.editar { it.getJSONObject("contorno").put("largura", v) } }
                                                    }
                                                    val sombra = c.optJSONObject("sombra")
                                                    Interruptor("Sombra", sombra != null, livre) {
                                                        modelo.editar("sombra", if (it) JSONObject().put("cor", "#000000").put("x", 4.0).put("y", 4.0).put("desfoque", 6.0) else JSONObject.NULL)
                                                    }
                                                    if (sombra != null) {
                                                        CampoDeCor("Cor da sombra", sombra.getString("cor"), livre) { v -> modelo.editar { it.getJSONObject("sombra").put("cor", v) } }
                                                        for ((k, rotulo, faixa) in listOf(Triple("x", "Sombra X", -64f..64f), Triple("y", "Sombra Y", -64f..64f), Triple("desfoque", "Desfoque da sombra", 0f..64f)))
                                                            Ajuste(rotulo, sombra.getDouble(k), faixa, livre) { v -> modelo.editar { it.getJSONObject("sombra").put(k, v) } }
                                                    }
                                                }
                                                "Forma" -> {
                                                    val f = c.getJSONObject("forma")
                                                    Fichas(DocumentoDeImagem.ROTULOS_DAS_FORMAS, DocumentoDeImagem.FORMAS.indexOf(f.getString("tipo")), livre) { i ->
                                                        val t = DocumentoDeImagem.FORMAS[i]
                                                        modelo.editar { it.getJSONObject("forma").put("tipo", t).put("pontos", if (t == "poligono") DocumentoDeImagem.poligono(5) else JSONObject.NULL) }
                                                    }
                                                    Ajuste("Largura", f.getDouble("largura"), 1f..maxOf(quadro.getInt("width"), 2).toFloat() * 2, livre) { v -> modelo.editar { it.getJSONObject("forma").put("largura", v) } }
                                                    Ajuste("Altura", f.getDouble("altura"), 0f..maxOf(quadro.getInt("height"), 2).toFloat() * 2, livre) { v -> modelo.editar { it.getJSONObject("forma").put("altura", v) } }
                                                    if (f.getString("tipo") == "retangulo")
                                                        Ajuste("Cantos arredondados", f.optDouble("raio", 0.0), 0f..256f, livre) { v -> modelo.editar { it.getJSONObject("forma").put("raio", v) } }
                                                    if (f.getString("tipo") == "poligono") {
                                                        val lados = f.getJSONArray("pontos").length()
                                                        Ajuste("Lados", lados.toDouble(), 3f..12f, livre) { v -> modelo.editar { it.getJSONObject("forma").put("pontos", DocumentoDeImagem.poligono(v.roundToInt().coerceIn(3, 64))) } }
                                                    }
                                                    val preenchida = !f.isNull("preenchimento")
                                                    Interruptor("Preenchimento", preenchida, livre) { v -> modelo.editar { it.getJSONObject("forma").put("preenchimento", if (v) "#ff7a00" else JSONObject.NULL) } }
                                                    if (preenchida) CampoDeCor("Cor do preenchimento", f.getString("preenchimento"), livre) { v -> modelo.editar { it.getJSONObject("forma").put("preenchimento", v) } }
                                                    val traco = f.optJSONObject("traco")
                                                    Interruptor("Traço", traco != null, livre) { v ->
                                                        modelo.editar { it.getJSONObject("forma").put("traco", if (v) JSONObject().put("cor", "#ffffff").put("largura", 4.0) else JSONObject.NULL) }
                                                    }
                                                    if (traco != null) {
                                                        CampoDeCor("Cor do traço", traco.getString("cor"), livre) { v -> modelo.editar { it.getJSONObject("forma").getJSONObject("traco").put("cor", v) } }
                                                        Ajuste("Largura do traço", traco.getDouble("largura"), 0.5f..64f, livre) { v -> modelo.editar { it.getJSONObject("forma").getJSONObject("traco").put("largura", v) } }
                                                    }
                                                }
                                                "Luz e cor", "Efeitos" -> {
                                                    AjudaDaImagem("Solte o controle para atualizar a foto.")
                                                    val a = c.getJSONObject("ajustes")
                                                    val controles = if (aberto == "Efeitos") AJUSTES.takeLast(4) else AJUSTES.dropLast(4)
                                                    for ((chave, nome, faixa, ajuda) in controles) {
                                                        Ajuste(nome, a.getDouble(chave), faixa, livre, ajuda) { v ->
                                                            modelo.editar { it.getJSONObject("ajustes").put(chave, v) }
                                                        }
                                                    }
                                                    TextButton(enabled = livre, onClick = {
                                                        modelo.editar { camada ->
                                                            val ajustes = camada.getJSONObject("ajustes")
                                                            val neutros = br.com.smellsliketech.converter.imagem.Ajustes.NEUTROS
                                                            for (controle in controles) ajustes.put(controle.chave, neutros.get(controle.chave))
                                                        }
                                                    }) { Text(if (aberto == "Efeitos") traduz("Zerar efeitos") else traduz("Zerar luz e cor")) }
                                                }
                                                "Curvas" -> {
                                                    val a = c.getJSONObject("ajustes")
                                                    val curvas = a.optJSONObject("curvas")
                                                    AjudaDaImagem("Contraste em S reforça luz e sombra. Desbotado suaviza o preto. Linear restaura o tom original.")
                                                    val canais = listOf("rgb" to "Todos os canais", "r" to "Vermelho", "g" to "Verde", "b" to "Azul")
                                                    var canalAtivo by rememberSaveable { mutableIntStateOf(0) }
                                                    OpcoesDaImagem("Canal da curva", canais.map { it.second }, canalAtivo, livre) { canalAtivo = it }
                                                    val (canal, rotulo) = canais[canalAtivo]
                                                    run {
                                                        val atualC = curvas?.optJSONArray(canal)?.toString()
                                                        val escolhida = CURVAS.indexOfFirst { pontos(it.second).toString() == (atualC ?: JSONObject.NULL.toString()) }
                                                        if (escolhida < 0) AjudaDaImagem("O canal $rotulo tem uma curva personalizada do projeto.")
                                                        OpcoesDaImagem("Predefinição de curva", CURVAS.map { it.first }, escolhida, livre) { i ->
                                                            modelo.editar { camada ->
                                                                val aj = camada.getJSONObject("ajustes")
                                                                val cv = aj.optJSONObject("curvas") ?: JSONObject().put("rgb", JSONObject.NULL).put("r", JSONObject.NULL).put("g", JSONObject.NULL).put("b", JSONObject.NULL)
                                                                cv.put(canal, pontos(CURVAS[i].second))
                                                                aj.put("curvas", if (listOf("rgb", "r", "g", "b").all { cv.isNull(it) }) JSONObject.NULL else cv)
                                                            }
                                                        }
                                                    }
                                                }
                                                "Cor seletiva (HSL)" -> {
                                                    val hsl = c.getJSONObject("ajustes").optJSONArray("hsl")
                                                    Interruptor("Ativar ajustes por cor", hsl != null, livre) { v ->
                                                        modelo.editar { it.getJSONObject("ajustes").put("hsl", if (v) JSONArray(List(8) { JSONObject().put("h", 0.0).put("s", 0.0).put("l", 0.0) }) else JSONObject.NULL) }
                                                    }
                                                    if (hsl != null) {
                                                        var i by rememberSaveable { mutableIntStateOf(0) }
                                                        OpcoesDaImagem("Cor a ajustar", FAIXAS, i, livre) { i = it }
                                                        val nome = FAIXAS[i]
                                                        AjudaDaImagem("Matiz muda o tom. Saturação muda a intensidade. Luminância clareia ou escurece a cor escolhida.")
                                                        for ((k, rotulo, faixa) in listOf(Triple("h", "Matiz", -180f..180f), Triple("s", "Saturação", -1f..1f), Triple("l", "Luminância", -1f..1f)))
                                                            Ajuste("$rotulo ($nome)", hsl.getJSONObject(i).getDouble(k), faixa, livre) { v ->
                                                                modelo.editar { it.getJSONObject("ajustes").getJSONArray("hsl").getJSONObject(i).put(k, v) }
                                                            }
                                                    }
                                                }
                                                "Pincéis e seleção" -> {
                                                    val m = c.optJSONObject("mascara")
                                                    val tipoM = m?.getString("tipo")
                                                    val w = quadro.getInt("width").toDouble()
                                                    val h = quadro.getInt("height").toDouble()
                                                    AjudaDaImagem("Gradiente linear cria uma transição de um lado ao outro. O radial cria uma área oval. Use o pincel para marcar à mão.")
                                                    OpcoesDaImagem("Tipo de máscara", listOf("Nenhuma", "Gradiente linear", "Gradiente radial", "Pincel"), listOf(null, "linear", "radial", "pincel").indexOf(tipoM), livre) { i ->
                                                        pincel = i == 3
                                                        remover = false
                                                        modelo.editar("mascara", when (i) {
                                                            1 -> JSONObject().put("tipo", "linear").put("invertida", false).put("x0", 0.0).put("y0", h / 2).put("x1", w).put("y1", h / 2)
                                                            2 -> JSONObject().put("tipo", "radial").put("invertida", false).put("cx", w / 2).put("cy", h / 2).put("rx", maxOf(1.0, w / 3))
                                                                .put("ry", maxOf(1.0, h / 3)).put("suavidade", 0.5)
                                                            3 -> JSONObject().put("tipo", "pincel").put("invertida", false).put("tracos", JSONArray())
                                                            else -> JSONObject.NULL
                                                        })
                                                    }
                                                    if (m != null) {
                                                        Interruptor("Inverter a máscara", m.getBoolean("invertida"), livre) { v -> modelo.editar { it.getJSONObject("mascara").put("invertida", v) } }
                                                        val lado = 4 * maxOf(w, h).toFloat()
                                                        val campos = when (tipoM) {
                                                            "linear" -> listOf("x0" to "Início X", "y0" to "Início Y", "x1" to "Fim X", "y1" to "Fim Y")
                                                            "radial" -> listOf("cx" to "Centro X", "cy" to "Centro Y", "rx" to "Raio horizontal", "ry" to "Raio vertical")
                                                            else -> emptyList()
                                                        }
                                                        for ((k, rotulo) in campos) {
                                                            val faixa = if (k.startsWith("r")) 1f..lado else -lado..lado
                                                            Ajuste(rotulo, m.getDouble(k), faixa, livre) { v -> modelo.editar { it.getJSONObject("mascara").put(k, v) } }
                                                        }
                                                        if (tipoM == "radial") Ajuste("Suavidade", m.getDouble("suavidade"), 0f..1f, livre) { v -> modelo.editar { it.getJSONObject("mascara").put("suavidade", v) } }
                                                        if (tipoM == "pincel") {
                                                            FilterChip(selected = pincel, enabled = livre && !c.getBoolean("bloqueada"), onClick = {
                                                                pincel = !pincel
                                                                remover = false
                                                            }, label = { Text(if (pincel) traduz("Pincel ativo") else traduz("Ativar pincel")) })
                                                            AjudaDaImagem("Arraste na imagem para pintar. Use Esconder para mascarar ou Revelar para recuperar a área.")
                                                            Interruptor(if (apagar) "Pincel esconde a camada" else "Pincel revela a camada", apagar, livre) { apagar = it }
                                                            Text(traduz("Tamanho do pincel · {0} px", "%.0f".format(raioDoPincel)))
                                                            Slider(value = raioDoPincel, onValueChange = { raioDoPincel = it }, valueRange = 1f..400f, enabled = livre, modifier = Modifier.semantics { contentDescription = traduz("Tamanho do pincel") })
                                                            Text(traduz("Dureza da borda · {0}", "%.2f".format(durezaDoPincel)))
                                                            AjudaDaImagem("Valores baixos deixam a borda da pincelada mais suave.")
                                                            Slider(value = durezaDoPincel, onValueChange = { durezaDoPincel = it }, valueRange = 0f..1f, enabled = livre, modifier = Modifier.semantics { contentDescription = traduz("Dureza da borda") })
                                                            val tracos = m.getJSONArray("tracos").length()
                                                            FlowRow {
                                                                TextButton(enabled = livre && tracos > 0, onClick = { modelo.editar { it.getJSONObject("mascara").getJSONArray("tracos").remove(tracos - 1) } }) { Text(traduz("Desfazer pincelada")) }
                                                                TextButton(enabled = livre && tracos > 0, onClick = { modelo.editar { it.getJSONObject("mascara").put("tracos", JSONArray()) } }) { Text(traduz("Limpar pinceladas")) }
                                                            }
                                                        }
                                                    }
                                                }

                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    BackHandler(onBack = ::pedirSaida)
    if (confirmarSaida) {
        AlertDialog(
            onDismissRequest = { confirmarSaida = false },
            title = { Text(traduz("Salvar antes de sair?")) },
            text = {
                Column {
                    Text(traduz("Você tem alterações neste projeto. Salve para poder continuar editando depois."))
                    TextButton(onClick = { confirmarSaida = false }) { Text(traduz("Continuar editando")) }
                }
            },
            confirmButton = { TextButton(onClick = { salvarProjeto(true) }) { Text(traduz("Salvar e sair")) } },
            dismissButton = { TextButton(onClick = ::sairDoEstudio) { Text(traduz("Sair sem salvar")) } },
        )
    }
    var pesquisaDeProjetos by remember { mutableStateOf("") }
    var excluindoImagem by remember { mutableStateOf<ProjetoImagemLocal?>(null) }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onBackground) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = ::pedirSaida, enabled = livre) { Text(traduz("‹ Início")) }
                Text(traduz("Estúdio de imagem"), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                if (doc != null) TextButton(onClick = { menuAberto = true; painel = "Salvar e exportar" }) { Text(traduz("Salvar")) }
            }
            ImportarDoPlayer(envioDoPlayer, habilitado = livre) { uri ->
                br.com.smellsliketech.converter.player.CoordenadorDeHandoff.consumir("image-editor")
                aoImportarDoPlayer()
                pincel = false
                remover = false
                modelo.abrir(uri)
            }
            if (abrirNoPlayer != null) {
                modelo.ultimaExportacaoUri?.let { uriExportada ->
                    OutlinedButton(onClick = { abrirNoPlayer(uriExportada, "imagem-exportada") }) {
                        Text(traduz("Abrir no SLT Player"))
                    }
                }
            }
            if (doc == null) {
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(traduz("Comece com suas fotos"), style = MaterialTheme.typography.headlineSmall)
                    AjudaDaImagem("Abra uma imagem ou retome um projeto .sltimage para editar em camadas.")
                    Button(enabled = livre, onClick = { abrir.launch(arrayOf("*/*")) }) { Text(traduz("Abrir foto ou projeto .sltimage")) }
                    if (modelo.projetosLocais.isNotEmpty()) {
                        HorizontalDivider()
                        Text(traduz("Projetos salvos e sincronizados"), style = MaterialTheme.typography.titleMedium)
                        PesquisaDeProjetos(pesquisaDeProjetos, { pesquisaDeProjetos = it })
                        val achados = modelo.projetosLocais.filter { combinaComAPesquisa(it.titulo, pesquisaDeProjetos) }
                        if (achados.isEmpty()) Text(traduz("Nenhum projeto com esse nome."), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        achados.forEach { item ->
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                OutlinedButton(
                                    enabled = livre,
                                    onClick = { modelo.abrirDaBiblioteca(item.id) },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text(item.titulo, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                TextButton(enabled = livre, onClick = { excluindoImagem = item },
                                    modifier = Modifier.semantics { contentDescription = traduz("Excluir {0}", item.titulo) }) { Text(traduz("Excluir")) }
                            }
                        }
                        excluindoImagem?.let { alvo ->
                            val ctx = androidx.compose.ui.platform.LocalContext.current
                            DialogoDeExcluirNoEstudio(
                                projectId = alvo.id,
                                titulo = alvo.titulo,
                                apagarLocal = { modelo.apagarDaBiblioteca(alvo.id) },
                                aoConcluir = { msg -> excluindoImagem = null; modelo.recarregarBiblioteca(); android.widget.Toast.makeText(ctx, traduzNumerada(msg), android.widget.Toast.LENGTH_LONG).show() },
                                cancelar = { excluindoImagem = null },
                            )
                        }
                    }
                    HorizontalDivider()
                    Text(traduz("Criar colagem"), style = MaterialTheme.typography.titleLarge)
                    AjudaDaImagem("Escolha o tema antes de selecionar as fotos.")
                    colagem()
                }
                status()
            } else {
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                    if (menuAberto && maxWidth >= 540.dp && maxWidth > maxHeight * 1.12f) {
                        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            previa(Modifier.weight(1.2f).fillMaxHeight())
                            ferramentas(Modifier.weight(1f).fillMaxHeight())
                        }
                    } else {
                        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            previa(Modifier.weight(1.13f).fillMaxWidth())
                            ferramentas(if (menuAberto) Modifier.weight(1f).fillMaxWidth() else Modifier.height(48.dp).fillMaxWidth())
                        }
                    }
                }
                if (!modelo.ocupado && modelo.mensagem.isEmpty() && (pincel || remover)) {
                    AjudaDaImagem(if (remover) "Remover objeto ativo. Pinte na foto." else "Pincel ativo. Arraste na foto para pintar.")
                }
                status()
            }
        }
    }
}
