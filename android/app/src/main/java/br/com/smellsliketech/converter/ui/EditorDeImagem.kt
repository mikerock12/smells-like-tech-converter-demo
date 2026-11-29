package br.com.smellsliketech.converter.ui

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import br.com.smellsliketech.converter.conversao.Imagem
import br.com.smellsliketech.converter.imagem.AmpliadorSlti
import br.com.smellsliketech.converter.imagem.DocumentoDeImagem
import br.com.smellsliketech.converter.imagem.FonteImagem
import br.com.smellsliketech.converter.imagem.ProjetoImagem
import br.com.smellsliketech.converter.imagem.RemoverObjeto
import br.com.smellsliketech.converter.imagem.RetoquesDaImagem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import kotlin.math.min
import kotlin.math.roundToInt

/** O maior lado da prévia na tela; a exportação desenha no tamanho do documento. */
private const val LADO_DA_PREVIA = 1600

class EditorImagemModelo(app: Application) : AndroidViewModel(app) {
    var documento by mutableStateOf<JSONObject?>(null)
        private set
    var preview by mutableStateOf<Bitmap?>(null)
        private set
    var indice by mutableIntStateOf(0)
    var ocupado by mutableStateOf(false)
        private set
    var mensagem by mutableStateOf("")
        private set
    private var fontes = mapOf<String, FonteImagem>()
    private val anteriores = mutableStateListOf<String>()
    private val posteriores = mutableStateListOf<String>()
    val podeDesfazer get() = anteriores.isNotEmpty()
    val podeRefazer get() = posteriores.isNotEmpty()
    private val resolver get() = getApplication<Application>().contentResolver

    private fun tarefa(acao: suspend () -> Unit) {
        if (ocupado) return
        ocupado = true
        mensagem = ""
        viewModelScope.launch {
            try { acao() } catch (e: CancellationException) { throw e }
            catch (e: Exception) { mensagem = e.localizedMessage ?: "Não foi possível processar a imagem." }
            finally { ocupado = false }
        }
    }

    private suspend fun mostrar(doc: JSONObject, midias: Map<String, FonteImagem>, selecionar: Int) {
        val pixels = withContext(Dispatchers.Default) { ProjetoImagem.render(doc, midias, LADO_DA_PREVIA) }
        fontes = midias
        documento = doc
        // A prévia antiga não é reciclada aqui: o Compose ainda pode desenhá-la neste quadro.
        preview = pixels
        indice = selecionar.coerceIn(0, (doc.getJSONArray("layers").length() - 1).coerceAtLeast(0))
    }

    fun abrir(uri: Uri) = tarefa {
        val nome = withContext(Dispatchers.IO) {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            } ?: "Imagem"
        }
        if (nome.endsWith(".sltimage", ignoreCase = true)) {
            val (doc, bytes) = withContext(Dispatchers.IO) {
                resolver.openInputStream(uri)!!.use { ProjetoImagem.abrir(it) }
            }
            mostrar(doc, bytes, doc.getJSONArray("layers").length() - 1)
            anteriores.clear()
            posteriores.clear()
        } else {
            val f = withContext(Dispatchers.IO) {
                resolver.openInputStream(uri)!!.use { ProjetoImagem.fonte(ProjetoImagem.ler(it, 64 * 1024 * 1024)) }
            }
            val midias = fontes + (f.id to f)
            require(midias.values.sumOf { it.bitmap.width.toLong() * it.bitmap.height } <= 32L * 1024 * 1024 &&
                midias.values.sumOf { it.bytes.size.toLong() } <= 127L * 1024 * 1024) { "Projeto acima do limite de memória." }
            val doc = documento?.let { JSONObject(it.toString()) } ?: ProjetoImagem.novo(nome.substringBeforeLast('.'), f)
            val lista = doc.getJSONArray("layers")
            require(lista.length() < 64) { "O limite é de 64 camadas." }
            lista.put(ProjetoImagem.camada("foto", nome).put("asset", f.id))
            atualizar(doc, midias, lista.length() - 1)
        }
    }

    private suspend fun atualizar(doc: JSONObject, midias: Map<String, FonteImagem>, selecionar: Int) {
        val anterior = documento?.toString()
        mostrar(doc, midias, selecionar)
        if (anterior != null) {
            if (anteriores.size >= 50) anteriores.removeAt(0)
            anteriores.add(anterior)
        }
        posteriores.clear()
    }

    /** Muda a camada selecionada numa cópia do documento; o desenho confere o resultado. */
    fun editar(acao: (JSONObject) -> Unit) = tarefa {
        val doc = JSONObject(documento!!.toString())
        acao(doc.getJSONArray("layers").getJSONObject(indice))
        atualizar(doc, fontes, indice)
    }

    fun editar(chave: String, valor: Any) = editar { it.put(chave, valor) }

    fun documentoNovo(acao: (JSONObject) -> JSONObject, selecionar: Int = indice) = tarefa {
        atualizar(acao(JSONObject(documento!!.toString())), fontes, selecionar)
    }

    fun recortar(esquerda: Int, topo: Int, direita: Int, base: Int) = documentoNovo({ ProjetoImagem.recortar(it, esquerda, topo, direita, base) })

    fun girar() = documentoNovo({ DocumentoDeImagem.girar90(it) })

    fun fundo(cor: String?) = documentoNovo({ it.apply { getJSONObject("canvas").put("fundo", cor ?: JSONObject.NULL) } })

    private fun adicionar(c: JSONObject) {
        val doc = documento ?: return
        val quadro = doc.getJSONObject("canvas")
        val forma = c.optJSONObject("forma")
        val w = forma?.getDouble("largura") ?: 160.0
        val h = forma?.getDouble("altura") ?: 40.0
        c.put("x", Math.round(quadro.getInt("width") / 2.0 - w / 2).toDouble()).put("y", Math.round(quadro.getInt("height") / 2.0 - h / 2).toDouble())
        val total = doc.getJSONArray("layers").length()
        if (total >= 64) { mensagem = "O limite é de 64 camadas."; return }
        documentoNovo({ it.apply { getJSONArray("layers").put(c) } }, total)
    }

    internal val retoques: RetoquesDaImagem by lazy { RetoquesDaImagem.carregar(getApplication()) }

    /** Põe as camadas do retoque logo acima da foto escolhida (a última fica selecionada). */
    internal fun retocar(fazer: (foto: JSONObject, canvas: JSONObject) -> List<JSONObject>) = tarefa {
        val doc = JSONObject(documento!!.toString())
        val lista = doc.getJSONArray("layers")
        val foto = lista.getJSONObject(indice)
        val novas = fazer(foto, doc.getJSONObject("canvas"))
        require(lista.length() + novas.size <= 64) { "O limite é de 64 camadas." }
        val itens = (0 until lista.length()).map { lista.get(it) }.toMutableList()
        itens.addAll(indice + 1, novas)
        doc.put("layers", JSONArray(itens))
        atualizar(doc, fontes, indice + novas.size)
        mensagem = "Pinte na prévia onde quer o efeito."
    }

    /** Troca a foto pelo recorte com fundo transparente (ML Kit); a original fica oculta logo abaixo. */
    fun removerFundo() = tarefa {
        val doc = JSONObject(documento!!.toString())
        val lista = doc.getJSONArray("layers")
        require(lista.length() < 64) { "O limite é de 64 camadas." }
        val camada = lista.getJSONObject(indice)
        require(camada.getString("tipo") == "foto") { "Escolha uma camada de foto." }
        val foto = fontes.getValue(camada.getString("asset")).bitmap
        val mascara = br.com.smellsliketech.converter.figurinhas.Fundo.mascara(foto)
        val png = withContext(Dispatchers.Default) {
            val recorte = foto.copy(Bitmap.Config.ARGB_8888, true)
            try {
                android.graphics.Canvas(recorte).drawBitmap(mascara, 0f, 0f,
                    android.graphics.Paint().apply { xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN) })
                java.io.ByteArrayOutputStream().also { recorte.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
            } finally { recorte.recycle(); mascara.recycle() }
        }
        val fonte = withContext(Dispatchers.Default) { ProjetoImagem.fonte(png) }
        val original = JSONObject(camada.toString()).put("id", UUID.randomUUID().toString())
            .put("nome", (camada.getString("nome") + " (original)").take(512)).put("visivel", false)
        camada.put("asset", fonte.id)
        val itens = (0 until lista.length()).map { lista.get(it) }.toMutableList()
        itens.add(indice, original)
        doc.put("layers", JSONArray(itens))
        atualizar(doc, fontes + (fonte.id to fonte), indice + 1)
        mensagem = "Fundo removido. A foto original ficou oculta logo abaixo."
    }

    /** "Remover objeto": preenche na foto da camada a área pintada; a foto anterior fica no desfazer. */
    fun remover(pontos: List<DoubleArray>, raio: Double) = tarefa {
        val doc = documento ?: return@tarefa
        val (novo, fonte) = withContext(Dispatchers.Default) { RemoverObjeto.naFoto(doc, indice, fontes, listOf(RemoverObjeto.Pincelada(pontos, raio))) }
        val midias = fontes + (fonte.id to fonte)
        require(midias.values.sumOf { it.bitmap.width.toLong() * it.bitmap.height } <= 64L * 1024 * 1024) { "O histórico de fotos passou do limite de memória: salve o projeto e abra de novo." }
        atualizar(novo, midias, indice)
        mensagem = "Objeto removido. Desfazer volta à foto anterior."
    }

    fun texto(valor: String) = adicionar(DocumentoDeImagem.camadaNova("texto", "Texto").put("texto", valor))

    fun forma(tipo: String) = adicionar(DocumentoDeImagem.camadaNova("forma", DocumentoDeImagem.ROTULOS_DAS_FORMAS[DocumentoDeImagem.FORMAS.indexOf(tipo)]).apply {
        getJSONObject("forma").put("tipo", tipo).put("largura", 200.0).put("altura", if (tipo == "linha" || tipo == "seta") 0.0 else 120.0)
            .put("pontos", if (tipo == "poligono") DocumentoDeImagem.poligono(5) else JSONObject.NULL)
    })

    fun duplicar() = documentoNovo({ doc ->
        val lista = doc.getJSONArray("layers")
        require(lista.length() < 64) { "O limite é de 64 camadas." }
        val c = JSONObject(lista.getJSONObject(indice).toString())
        c.put("id", UUID.randomUUID().toString()).put("nome", (c.getString("nome") + " (cópia)").take(512))
            .put("x", c.getDouble("x") + 20).put("y", c.getDouble("y") + 20)
        val itens = (0 until lista.length()).map { lista.get(it) }.toMutableList()
        itens.add(indice + 1, c)
        doc.put("layers", JSONArray(itens))
    }, indice + 1)

    fun excluir() = documentoNovo({ doc ->
        val lista = doc.getJSONArray("layers")
        lista.remove(indice)
        doc
    }, indice - 1)

    fun mover(delta: Int) = tarefa {
        val doc = JSONObject(documento!!.toString())
        val lista = doc.getJSONArray("layers")
        val alvo = indice + delta
        if (alvo !in 0 until lista.length()) return@tarefa
        val atual = lista.get(indice)
        lista.put(indice, lista.get(alvo))
        lista.put(alvo, atual)
        atualizar(doc, fontes, alvo)
    }

    fun historico(desfazer: Boolean) = tarefa {
        val origem = if (desfazer) anteriores else posteriores
        val destino = if (desfazer) posteriores else anteriores
        val anterior = origem.lastOrNull() ?: return@tarefa
        val atual = documento!!.toString()
        mostrar(JSONObject(anterior), fontes, indice)
        destino.add(atual)
        origem.removeAt(origem.lastIndex)
    }

    fun salvar(uri: Uri, formato: String, ampliar: Boolean) = tarefa {
        val doc = documento ?: return@tarefa
        withContext(Dispatchers.IO) {
            resolver.openOutputStream(uri, "wt")?.use { arquivo ->
                if (formato == "sltimage") ProjetoImagem.salvar(doc, fontes, arquivo)
                else {
                    // A prévia é reduzida: a exportação desenha o documento inteiro.
                    val img = withContext(Dispatchers.Default) { ProjetoImagem.render(doc, fontes) }
                    val saida = if (ampliar) AmpliadorSlti.ampliar(getApplication(), img) else img
                    try { Imagem.comprimir(saida, formato, if (formato == "jxl") 100 else 92, arquivo) }
                    finally { if (saida !== img) saida.recycle(); img.recycle() }
                }
            } ?: error("Não foi possível gravar o arquivo escolhido.")
        }
        mensagem = if (formato == "sltimage") "Projeto salvo." else "Imagem exportada."
    }

    override fun onCleared() {
        preview?.recycle()
        fontes.values.forEach { it.bitmap.recycle() }
    }
}

private val CURVAS = listOf<Pair<String, List<List<Double>>?>>(
    "Linear (sem curva)" to null,
    "Contraste em S" to listOf(listOf(0.0, 0.0), listOf(0.25, 0.18), listOf(0.75, 0.84), listOf(1.0, 1.0)),
    "Contraste suave" to listOf(listOf(0.0, 0.0), listOf(0.25, 0.22), listOf(0.75, 0.79), listOf(1.0, 1.0)),
    "Desbotado" to listOf(listOf(0.0, 0.12), listOf(0.5, 0.52), listOf(1.0, 0.94)),
    "Clarear meios-tons" to listOf(listOf(0.0, 0.0), listOf(0.5, 0.62), listOf(1.0, 1.0)),
    "Escurecer meios-tons" to listOf(listOf(0.0, 0.0), listOf(0.5, 0.4), listOf(1.0, 1.0)),
)
private val AJUSTES = listOf(
    Triple("exposicao", "Exposição (EV)", -4f..4f), Triple("brilho", "Brilho", -1f..1f), Triple("contraste", "Contraste", 0f..4f),
    Triple("realces", "Realces", -1f..1f), Triple("sombras", "Sombras", -1f..1f), Triple("brancos", "Brancos", -1f..1f),
    Triple("pretos", "Pretos", -1f..1f), Triple("gama", "Gama", 0.1f..10f), Triple("temperatura", "Temperatura", -1f..1f),
    Triple("matiz", "Matiz (verde ↔ magenta)", -1f..1f), Triple("saturacao", "Saturação", 0f..4f), Triple("vibrance", "Vibração", -1f..1f),
    Triple("vinheta", "Vinheta", -1f..1f), Triple("granulacao", "Granulação", 0f..1f), Triple("nitidez", "Nitidez", 0f..2f),
    Triple("desfoque", "Desfoque (px)", 0f..100f),
)
private val FAIXAS = listOf("Vermelho", "Laranja", "Amarelo", "Verde", "Aqua", "Azul", "Roxo", "Magenta")
private val COR = Regex("#[0-9a-fA-F]{6}([0-9a-fA-F]{2})?")

/** Deslizante com − e + nas pontas; aplica ao soltar (ou a cada toque nos botões). */
@Composable
private fun Ajuste(rotulo: String, inicial: Double, faixa: ClosedFloatingPointRange<Float>, livre: Boolean, aplicar: (Double) -> Unit) {
    var valor by remember(inicial) { mutableFloatStateOf(inicial.toFloat()) }
    val passo = (faixa.endInclusive - faixa.start) / 100f
    Text("$rotulo · %.2f".format(valor))
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(enabled = livre, onClick = { valor = (valor - passo).coerceIn(faixa); aplicar(valor.toDouble()) },
            modifier = Modifier.semantics { contentDescription = "Diminuir $rotulo" }) { Text("−") }
        Slider(value = valor.coerceIn(faixa), enabled = livre, valueRange = faixa, onValueChange = { valor = it },
            onValueChangeFinished = { aplicar(valor.toDouble()) }, modifier = Modifier.weight(1f))
        TextButton(enabled = livre, onClick = { valor = (valor + passo).coerceIn(faixa); aplicar(valor.toDouble()) },
            modifier = Modifier.semantics { contentDescription = "Aumentar $rotulo" }) { Text("+") }
    }
}

@Composable
private fun Interruptor(rotulo: String, ligado: Boolean, livre: Boolean, mudar: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Switch(checked = ligado, enabled = livre, onCheckedChange = mudar)
        Spacer(Modifier.width(8.dp))
        Text(rotulo)
    }
}

/** Campo de cor #rrggbb aplicado pelo botão. */
@Composable
private fun CampoDeCor(rotulo: String, inicial: String, livre: Boolean, aplicar: (String) -> Unit) {
    var valor by remember(inicial) { mutableStateOf(inicial) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(value = valor, onValueChange = { valor = it.take(9) }, label = { Text(rotulo) }, singleLine = true,
            isError = !COR.matches(valor), modifier = Modifier.weight(1f))
        TextButton(enabled = livre && COR.matches(valor) && valor != inicial, onClick = { aplicar(valor) }) { Text("Aplicar") }
    }
}

@Composable
private fun Fichas(opcoes: List<String>, selecionada: Int, livre: Boolean, escolher: (Int) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        opcoes.forEachIndexed { i, nome -> FilterChip(selected = i == selecionada, enabled = livre, onClick = { escolher(i) }, label = { Text(nome) }) }
    }
}

private fun pontos(p: List<List<Double>>?) = p?.let { JSONArray(it.map { q -> JSONArray(q) }) } ?: JSONObject.NULL

@Composable
fun EditorDeImagem(voltar: () -> Unit, podeExportar: Boolean, ampliadorPago: Boolean, abrirLicenca: () -> Unit, modelo: EditorImagemModelo = viewModel()) {
    val abrir = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(modelo::abrir) }
    var formato by rememberSaveable { mutableStateOf("jxl") }
    var destino by rememberSaveable { mutableStateOf("sltimage") }
    var ampliar by rememberSaveable { mutableStateOf(false) }
    val salvar = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        uri?.let { modelo.salvar(it, destino, ampliar && ampliadorPago && destino != "sltimage") }
    }
    var texto by rememberSaveable { mutableStateOf("") }
    var secao by rememberSaveable { mutableIntStateOf(0) }
    var pincel by rememberSaveable { mutableStateOf(false) }
    var remover by rememberSaveable { mutableStateOf(false) }
    var borracha by rememberSaveable { mutableFloatStateOf(24f) }
    var raioDoPincel by rememberSaveable { mutableFloatStateOf(40f) }
    var durezaDoPincel by rememberSaveable { mutableFloatStateOf(0.5f) }
    var apagar by rememberSaveable { mutableStateOf(true) }
    var arraste by remember { mutableStateOf("") }
    val doc = modelo.documento
    val livre = !modelo.ocupado
    val lista = doc?.getJSONArray("layers")
    val c = lista?.optJSONObject(modelo.indice)
    BackHandler(onBack = voltar)
    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = voltar) { Text("Voltar ao início") }
        Text("Estúdio de imagem", style = MaterialTheme.typography.headlineMedium)
        Text("SDR · sRGB · 8 bits")
        Button(onClick = { abrir.launch(arrayOf("*/*")) }, enabled = livre) { Text(if (doc == null) "Abrir foto ou projeto .sltimage" else "Abrir foto como camada ou outro projeto") }
        modelo.preview?.let { previa ->
            var area by remember { mutableStateOf(IntSize.Zero) }
            val quadro = doc?.getJSONObject("canvas")
            // Converte o toque (px da tela) para pixels do documento: a prévia fica centralizada e inteira.
            fun noDocumento(p: Offset): Offset? {
                if (quadro == null || area.width == 0) return null
                val (w, h) = quadro.getInt("width").toFloat() to quadro.getInt("height").toFloat()
                val escala = min(area.width / w, area.height / h)
                return Offset((p.x - (area.width - w * escala) / 2) / escala, (p.y - (area.height - h * escala) / 2) / escala)
            }
            val bloqueada = c?.optBoolean("bloqueada") ?: true
            Image(previa.asImageBitmap(), "Prévia da composição. Arraste para mover a camada ou pintar a máscara.",
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxWidth().heightIn(max = 340.dp).onSizeChanged { area = it }
                    .pointerInput(modelo.indice, pincel, remover, borracha, bloqueada, livre, raioDoPincel, durezaDoPincel, apagar) {
                        if (bloqueada || !livre) return@pointerInput
                        var inicio: Offset? = null
                        var ultimo: Offset? = null
                        val traco = mutableListOf<Offset>()
                        detectDragGestures(
                            onDragStart = { p -> inicio = noDocumento(p); ultimo = inicio; traco.clear(); inicio?.let(traco::add) },
                            onDrag = { _, mudanca ->
                                val u = ultimo ?: return@detectDragGestures
                                val escala = quadro?.let { min(area.width / it.getInt("width").toFloat(), area.height / it.getInt("height").toFloat()) } ?: 1f
                                val novo = Offset(u.x + mudanca.x / escala, u.y + mudanca.y / escala)
                                ultimo = novo
                                if (pincel || remover) { traco += novo; arraste = "Pincelada: ${traco.size} pontos" }
                                else inicio?.let { arraste = "Mover: ${(novo.x - it.x).roundToInt()}, ${(novo.y - it.y).roundToInt()} px" }
                            },
                            onDragEnd = {
                                val i = inicio
                                val u = ultimo
                                arraste = ""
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
                            onDragCancel = { arraste = "" },
                        )
                    })
            if (arraste.isNotEmpty()) Text(arraste)
        }
        if (doc != null && lista != null) {
            val quadro = doc.getJSONObject("canvas")
            Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { modelo.historico(true) }, enabled = livre && modelo.podeDesfazer) { Text("Desfazer") }
                TextButton(onClick = { modelo.historico(false) }, enabled = livre && modelo.podeRefazer) { Text("Refazer") }
                TextButton(onClick = modelo::girar, enabled = livre) { Text("Girar 90°") }
                FilterChip(selected = pincel, enabled = livre && c != null, onClick = { pincel = !pincel; if (pincel) remover = false },
                    label = { Text(if (pincel) "Pincel da máscara (ligado)" else "Pincel da máscara") })
                FilterChip(selected = remover, enabled = livre && c?.getString("tipo") == "foto", onClick = { remover = !remover; if (remover) pincel = false },
                    label = { Text(if (remover) "Remover objeto (ligado)" else "Remover objeto") })
            }
            if (remover) {
                Text("Pinte sobre o que quer tirar da foto: a área é preenchida com o que há em volta.")
                Text("Tamanho da borracha · %.0f px".format(borracha))
                Slider(value = borracha, onValueChange = { borracha = it }, valueRange = 2f..200f, enabled = livre)
            }
            var recorteAberto by remember(doc) { mutableStateOf(false) }
            TextButton(onClick = { recorteAberto = !recorteAberto }, enabled = livre) { Text("Recortar composição") }
            if (recorteAberto) {
                Text("${quadro.getInt("width")} × ${quadro.getInt("height")} px")
                val margens = remember { mutableStateListOf("0", "0", "0", "0") }
                listOf("Esquerda", "Topo", "Direita", "Base").forEachIndexed { i, nome ->
                    OutlinedTextField(value = margens[i], onValueChange = { valor ->
                        if (valor.length <= 5 && valor.all { it in '0'..'9' }) margens[i] = valor
                    }, label = { Text("$nome (px)") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                }
                TextButton(enabled = livre && margens.all { it.isNotEmpty() }, onClick = {
                    modelo.recortar(margens[0].toInt(), margens[1].toInt(), margens[2].toInt(), margens[3].toInt())
                }) { Text("Aplicar recorte") }
            }
            val fundo = if (quadro.isNull("fundo")) "" else quadro.getString("fundo")
            Interruptor("Fundo da tela", fundo.isNotEmpty(), livre) { modelo.fundo(if (it) "#ffffff" else null) }
            if (fundo.isNotEmpty()) CampoDeCor("Cor do fundo", fundo, livre) { modelo.fundo(it) }

            Text("Camadas", style = MaterialTheme.typography.titleLarge)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (i in lista.length() - 1 downTo 0) {
                    val l = lista.getJSONObject(i)
                    FilterChip(selected = i == modelo.indice, enabled = livre, onClick = { modelo.indice = i }, label = {
                        Text((if (l.optBoolean("recorte")) "↳ " else "") + l.getString("nome") + (if (l.getBoolean("visivel")) "" else " (oculta)") +
                            (if (l.optBoolean("bloqueada")) " 🔒" else ""))
                    })
                }
            }
            OutlinedTextField(value = texto, onValueChange = { texto = it.take(4096) }, label = { Text("Texto novo") })
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                TextButton(onClick = { modelo.texto(texto) }, enabled = livre && texto.isNotBlank() && lista.length() < 64) { Text("Adicionar texto") }
                DocumentoDeImagem.FORMAS.forEachIndexed { i, tipo ->
                    TextButton(onClick = { modelo.forma(tipo) }, enabled = livre && lista.length() < 64) { Text("+ " + DocumentoDeImagem.ROTULOS_DAS_FORMAS[i]) }
                }
            }
            if (c != null) {
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    TextButton(onClick = { modelo.mover(1) }, enabled = livre && modelo.indice + 1 < lista.length()) { Text("Para frente") }
                    TextButton(onClick = { modelo.mover(-1) }, enabled = livre && modelo.indice > 0) { Text("Para trás") }
                    TextButton(onClick = modelo::duplicar, enabled = livre && lista.length() < 64) { Text("Duplicar") }
                    TextButton(onClick = modelo::excluir, enabled = livre) { Text("Excluir") }
                }
                val tipo = c.getString("tipo")
                val secoes = listOf(if (tipo == "foto") "Retoques" else null, "Camada", "Posição", if (tipo == "texto") "Texto" else if (tipo == "forma") "Forma" else null, "Ajustes", "Curvas", "HSL", "Máscara")
                    .filterNotNull()
                val atual = secao.coerceIn(0, secoes.lastIndex)
                Fichas(secoes, atual, true) { secao = it }
                key(c.getString("id")) {
                    when (secoes[atual]) {
                        "Retoques" -> {
                            Button(onClick = modelo::removerFundo, enabled = livre && lista.length() < 64) { Text("Remover o fundo da foto") }
                            Text("Cada retoque vira uma camada escondida sobre a foto: pinte com o pincel onde quer o efeito. A intensidade fica na opacidade.")
                            for ((grupo, titulo) in listOf("rosto" to "Rosto", "maquiagem" to "Maquiagem")) {
                                Text(titulo, style = MaterialTheme.typography.titleMedium)
                                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    for (r in modelo.retoques.retoques.filter { it.grupo == grupo }) AssistChip(enabled = livre && lista.length() < 64, onClick = {
                                        modelo.retocar { foto, canvas -> listOf(modelo.retoques.camada(r.id, foto, canvas, UUID.randomUUID().toString())) }
                                        pincel = true; remover = false; apagar = false
                                    }, label = { Text(r.rotulo) })
                                }
                            }
                            Text("Maquiagem pronta", style = MaterialTheme.typography.titleMedium)
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                for (m in modelo.retoques.maquiagens) AssistChip(enabled = livre && lista.length() + m.itens.size <= 64, onClick = {
                                    modelo.retocar { foto, canvas -> modelo.retoques.maquiagem(m.id, foto, canvas, m.itens.map { UUID.randomUUID().toString() }) }
                                    pincel = true; remover = false; apagar = false
                                }, label = { Text(m.rotulo) })
                            }
                        }
                        "Camada" -> {
                            var nome by remember(c.getString("nome")) { mutableStateOf(c.getString("nome")) }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                OutlinedTextField(value = nome, onValueChange = { nome = it.take(512) }, label = { Text("Nome") }, singleLine = true, modifier = Modifier.weight(1f))
                                TextButton(enabled = livre && nome.isNotBlank() && nome != c.getString("nome"), onClick = { modelo.editar("nome", nome) }) { Text("Aplicar") }
                            }
                            Interruptor("Visível", c.getBoolean("visivel"), livre) { modelo.editar("visivel", it) }
                            Interruptor("Bloqueada (não move com o dedo)", c.optBoolean("bloqueada"), livre) { modelo.editar("bloqueada", it) }
                            Interruptor("Recortar na camada de baixo", c.optBoolean("recorte"), livre) { modelo.editar("recorte", it) }
                            Ajuste("Opacidade", c.getDouble("opacidade"), 0f..1f, livre) { modelo.editar("opacidade", it) }
                            Text("Mistura")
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
                            Text("Perspectiva: desloque os cantos (px)", style = MaterialTheme.typography.titleMedium)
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
                            TextButton(enabled = livre && p != null, onClick = { modelo.editar("perspectiva", JSONObject.NULL) }) { Text("Sem perspectiva") }
                        }
                        "Texto" -> {
                            var conteudo by remember(c.getString("texto")) { mutableStateOf(c.getString("texto")) }
                            OutlinedTextField(value = conteudo, onValueChange = { conteudo = it.take(4096) }, label = { Text("Texto da camada") })
                            TextButton(enabled = livre && conteudo != c.getString("texto"), onClick = { modelo.editar("texto", conteudo) }) { Text("Aplicar texto") }
                            CampoDeCor("Cor", c.getString("cor"), livre) { modelo.editar("cor", it) }
                            Ajuste("Tamanho (px)", c.getDouble("tamanho"), 1f..512f, livre) { modelo.editar("tamanho", it) }
                            Ajuste("Entrelinha", c.getDouble("entrelinha"), 0.5f..4f, livre) { modelo.editar("entrelinha", it) }
                            Text("Fonte")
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
                        "Ajustes" -> {
                            val a = c.getJSONObject("ajustes")
                            for ((k, rotulo, faixa) in AJUSTES) Ajuste(rotulo, a.getDouble(k), faixa, livre) { v -> modelo.editar { it.getJSONObject("ajustes").put(k, v) } }
                            TextButton(enabled = livre, onClick = {
                                modelo.editar { it.put("ajustes", JSONObject(br.com.smellsliketech.converter.imagem.Ajustes.NEUTROS.toString())) }
                            }) { Text("Zerar os ajustes") }
                        }
                        "Curvas" -> {
                            val a = c.getJSONObject("ajustes")
                            val curvas = a.optJSONObject("curvas")
                            for ((canal, rotulo) in listOf("rgb" to "Todos os canais", "r" to "Canal R", "g" to "Canal G", "b" to "Canal B")) {
                                val atualC = curvas?.optJSONArray(canal)?.toString()
                                val escolhida = CURVAS.indexOfFirst { pontos(it.second).toString() == (atualC ?: JSONObject.NULL.toString()) }
                                Text(rotulo + if (escolhida < 0) " · personalizada" else "")
                                Fichas(CURVAS.map { it.first }, escolhida, livre) { i ->
                                    modelo.editar { camada ->
                                        val aj = camada.getJSONObject("ajustes")
                                        val cv = aj.optJSONObject("curvas") ?: JSONObject().put("rgb", JSONObject.NULL).put("r", JSONObject.NULL).put("g", JSONObject.NULL).put("b", JSONObject.NULL)
                                        cv.put(canal, pontos(CURVAS[i].second))
                                        aj.put("curvas", if (listOf("rgb", "r", "g", "b").all { cv.isNull(it) }) JSONObject.NULL else cv)
                                    }
                                }
                            }
                        }
                        "HSL" -> {
                            val hsl = c.getJSONObject("ajustes").optJSONArray("hsl")
                            Interruptor("HSL por cor", hsl != null, livre) { v ->
                                modelo.editar { it.getJSONObject("ajustes").put("hsl", if (v) JSONArray(List(8) { JSONObject().put("h", 0.0).put("s", 0.0).put("l", 0.0) }) else JSONObject.NULL) }
                            }
                            if (hsl != null) FAIXAS.forEachIndexed { i, nome ->
                                Text(nome, style = MaterialTheme.typography.titleMedium)
                                for ((k, rotulo, faixa) in listOf(Triple("h", "Matiz", -180f..180f), Triple("s", "Saturação", -1f..1f), Triple("l", "Luminância", -1f..1f)))
                                    Ajuste("$rotulo ($nome)", hsl.getJSONObject(i).getDouble(k), faixa, livre) { v ->
                                        modelo.editar { it.getJSONObject("ajustes").getJSONArray("hsl").getJSONObject(i).put(k, v) }
                                    }
                            }
                        }
                        else -> {
                            val m = c.optJSONObject("mascara")
                            val tipoM = m?.getString("tipo")
                            val w = quadro.getInt("width").toDouble()
                            val h = quadro.getInt("height").toDouble()
                            Fichas(listOf("Nenhuma", "Gradiente linear", "Gradiente radial", "Pincel"), listOf(null, "linear", "radial", "pincel").indexOf(tipoM), livre) { i ->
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
                                    Text("Ligue o pincel na barra acima e arraste na prévia.")
                                    Interruptor(if (apagar) "Pincel esconde a camada" else "Pincel revela a camada", apagar, livre) { apagar = it }
                                    Text("Tamanho do pincel · %.0f px".format(raioDoPincel))
                                    Slider(value = raioDoPincel, onValueChange = { raioDoPincel = it }, valueRange = 1f..400f, enabled = livre)
                                    Text("Dureza · %.2f".format(durezaDoPincel))
                                    Slider(value = durezaDoPincel, onValueChange = { durezaDoPincel = it }, valueRange = 0f..1f, enabled = livre)
                                    val tracos = m.getJSONArray("tracos").length()
                                    Row {
                                        TextButton(enabled = livre && tracos > 0, onClick = { modelo.editar { it.getJSONObject("mascara").getJSONArray("tracos").remove(tracos - 1) } }) { Text("Desfazer pincelada") }
                                        TextButton(enabled = livre && tracos > 0, onClick = { modelo.editar { it.getJSONObject("mascara").put("tracos", JSONArray()) } }) { Text("Limpar pinceladas") }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            Button(onClick = { destino = "sltimage"; salvar.launch(doc.getString("title") + ".sltimage") }, enabled = livre) { Text("Salvar projeto") }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = ampliar && ampliadorPago, enabled = livre && ampliadorPago, onCheckedChange = { ampliar = it })
                Text("Ampliar 2× na exportação · criação da SLTI (licença paga)")
            }
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                for (f in listOf("jxl", "png", "webp", "jpg")) FilterChip(selected = f == formato, onClick = { formato = f }, label = { Text(f.uppercase()) })
            }
            Button(onClick = {
                if (podeExportar) { destino = formato; salvar.launch(doc.getString("title") + (if (ampliar && ampliadorPago) "-2x." else ".") + formato) } else abrirLicenca()
            }, enabled = livre) { Text("Exportar imagem") }
        }
        if (!livre) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (modelo.mensagem.isNotEmpty()) Text(modelo.mensagem)
    }
}
