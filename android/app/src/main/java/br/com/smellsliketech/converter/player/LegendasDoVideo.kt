package br.com.smellsliketech.converter.player

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import br.com.smellsliketech.converter.traduz
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Aparência das legendas no vídeo, guardada no aparelho. */
internal data class EstiloDaLegenda(
    val tamanho: Int = 18,
    val cor: Int = 0,
    val fundo: Float = 0.7f,
    val contorno: Boolean = true,
    val altura: Float = 0.06f,
) {
    val corDoTexto get() = CORES[cor.coerceIn(0, CORES.lastIndex)].second

    companion object {
        val CORES = listOf("Branco" to Color.White, "Amarelo" to Color(0xFFFFE15A), "Ciano" to Color(0xFF7FE7FF), "Verde" to Color(0xFF9CFF8A))
        private const val PREFS = "player-legendas"

        fun ler(context: Context): EstiloDaLegenda {
            val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            return EstiloDaLegenda(
                p.getInt("tamanho", 18).coerceIn(12, 40), p.getInt("cor", 0),
                p.getFloat("fundo", 0.7f).coerceIn(0f, 1f), p.getBoolean("contorno", true),
                p.getFloat("altura", 0.06f).coerceIn(0f, 0.4f),
            )
        }

        fun gravar(context: Context, estilo: EstiloDaLegenda) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putInt("tamanho", estilo.tamanho).putInt("cor", estilo.cor).putFloat("fundo", estilo.fundo)
                .putBoolean("contorno", estilo.contorno).putFloat("altura", estilo.altura).apply()
        }
    }
}

/** As duas trilhas do vídeo aberto: a 1 aparece embaixo, a 2 em cima. */
internal class SessaoDeLegendas(context: Context) {
    val trilhas = mutableStateListOf<TrilhaDeLegenda?>(null, null)
    var estilo by mutableStateOf(EstiloDaLegenda.ler(context))
}

@Composable
internal fun SobreposicaoDeLegendas(sessao: SessaoDeLegendas, tempoMs: Int, modifier: Modifier = Modifier) {
    val tempo = tempoMs.toLong() * 1000
    val estilo = sessao.estilo
    Box(modifier) {
        for (indice in 0..1) {
            val texto = Legendas.ativas(sessao.trilhas[indice], tempo).joinToString("\n") { it.texto }
            if (texto.isEmpty()) continue
            val alinhamento = if (indice == 0) Alignment.BottomCenter else Alignment.TopCenter
            Text(
                texto,
                modifier = Modifier.align(alinhamento)
                    .padding(horizontal = 16.dp)
                    .padding(top = if (indice == 1) 12.dp else 0.dp)
                    .fillMaxWidth(0.92f)
                    .padding(bottom = if (indice == 0) (estilo.altura * 400).dp else 0.dp)
                    .background(Color.Black.copy(alpha = estilo.fundo), RoundedCornerShape(6.dp))
                    .padding(horizontal = 10.dp, vertical = 4.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                style = TextStyle(
                    color = estilo.corDoTexto, fontSize = estilo.tamanho.sp, textAlign = TextAlign.Center,
                    shadow = if (estilo.contorno) Shadow(Color.Black, blurRadius = 6f) else null,
                ),
            )
        }
    }
}

/**
 * Painel de legendas do vídeo: abrir arquivo (SRT, WebVTT, ASS/SSA, TTML) numa codificação, usar uma
 * legenda de texto do próprio vídeo, editar trechos, ajustar atraso e escala, estilo e exportar.
 * O vídeo nunca é alterado; exportar grava uma cópia onde o usuário escolher.
 */
@Composable
internal fun PainelDeLegendas(fonte: Fonte, sessao: SessaoDeLegendas, tempoMs: Int, buscar: (Long) -> Unit) {
    val context = LocalContext.current
    val escopo = rememberCoroutineScope()
    val ferramentas = remember { FerramentasDeTexto() }
    var trilha by remember { mutableIntStateOf(0) }
    var codificacao by remember { mutableIntStateOf(0) }
    var aviso by remember(fonte) { mutableStateOf<String?>(null) }
    var embutidas by remember(fonte) { mutableStateOf<List<LegendaEmbutida>?>(null) }
    var trabalhando by remember(fonte) { mutableStateOf(false) }
    var formatoDeExportacao by remember { mutableIntStateOf(FerramentasDeTexto.SRT) }
    val atual = sessao.trilhas[trilha]

    fun carregar(nova: TrilhaDeLegenda) {
        sessao.trilhas[trilha] = nova
        aviso = "${nova.nome} · ${nova.falas.size} ${traduz("trechos")}"
    }

    LaunchedEffect(fonte) {
        embutidas = try { LegendasEmbutidas.listar(context, fonte.uri, fonte.nome) }
        catch (cancelado: CancellationException) { throw cancelado }
        catch (_: Exception) { emptyList() }
    }

    val abrir = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        escopo.launch {
            try {
                val nome = uri.lastPathSegment?.substringAfterLast('/') ?: "legenda"
                val nova = withContext(Dispatchers.IO) {
                    val bytes = context.contentResolver.openInputStream(uri)?.use { it.readNBytesAte(Legendas.LIMITE_BYTES + 1) }
                        ?: throw ErroDeLegenda("Não foi possível ler a legenda.")
                    Legendas.ler(ferramentas, nome, bytes, codificacao)
                }
                carregar(nova)
            } catch (cancelado: CancellationException) { throw cancelado }
            catch (erro: ErroDeLegenda) { aviso = erro.message }
            catch (_: Exception) { aviso = "Não foi possível ler a legenda." }
        }
    }

    val exportar = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri: Uri? ->
        val trilhaAtual = sessao.trilhas[trilha]
        if (uri == null || trilhaAtual == null) return@rememberLauncherForActivityResult
        escopo.launch {
            aviso = try {
                val texto = Legendas.escrever(ferramentas, trilhaAtual, formatoDeExportacao)
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(texto.toByteArray()) }
                        ?: throw ErroDeLegenda("Não foi possível exportar a legenda.")
                }
                "Legenda exportada"
            } catch (cancelado: CancellationException) { throw cancelado }
            catch (erro: ErroDeLegenda) { erro.message }
            catch (_: Exception) { "Não foi possível exportar a legenda." }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        HorizontalDivider()
        Text(traduz("Legendas"), style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (indice in 0..1) {
                val rotulo = traduz(if (indice == 0) "Legenda 1" else "Legenda 2")
                if (indice == trilha) Button(onClick = {}, modifier = Modifier.semantics { selected = true }) { Text(rotulo) }
                else OutlinedButton(onClick = { trilha = indice }) { Text(rotulo) }
            }
        }
        var menuDeCodificacao by remember { mutableStateOf(false) }
        Box {
            val nome = if (codificacao == 0) traduz("Automática (UTF-8/UTF-16)")
            else DocumentoDeTextoDoPlayer.CODIFICACOES.firstOrNull { it.first == codificacao }?.second.orEmpty()
            OutlinedButton(onClick = { menuDeCodificacao = true }) { Text("${traduz("Codificação da legenda")} · $nome") }
            DropdownMenu(expanded = menuDeCodificacao, onDismissRequest = { menuDeCodificacao = false }) {
                DropdownMenuItem(text = { Text(traduz("Automática (UTF-8/UTF-16)")) }, onClick = { codificacao = 0; menuDeCodificacao = false })
                for ((id, rotulo) in DocumentoDeTextoDoPlayer.CODIFICACOES) {
                    DropdownMenuItem(text = { Text(rotulo) }, onClick = { codificacao = id; menuDeCodificacao = false })
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { abrir.launch(arrayOf("*/*")) }) { Text(traduz("Abrir legenda")) }
            if (atual != null) OutlinedButton(onClick = { sessao.trilhas[trilha] = null; aviso = null }) { Text(traduz("Remover legenda")) }
        }
        val lista = embutidas
        when {
            lista == null -> Text(traduz("Procurando legendas…"))
            lista.isEmpty() -> Text(traduz("Sem legendas no arquivo"))
            else -> {
                Text(traduz("Legendas do arquivo"), style = MaterialTheme.typography.labelLarge)
                for (embutida in lista) {
                    val rotulo = listOfNotNull("#${embutida.ordem + 1}", embutida.idioma?.takeIf { it != "und" }, embutida.codec,
                        if (embutida.texto) null else traduz("imagem, sem OCR")).joinToString(" · ")
                    OutlinedButton(enabled = embutida.texto && !trabalhando, onClick = {
                        trabalhando = true
                        aviso = "Extraindo a legenda do arquivo…"
                        escopo.launch {
                            try { carregar(LegendasEmbutidas.extrair(context, fonte.uri, embutida, ferramentas, "${fonte.nome} · $rotulo")) }
                            catch (cancelado: CancellationException) { throw cancelado }
                            catch (erro: ErroDeLegenda) { aviso = erro.message }
                            catch (_: Exception) { aviso = "O FFmpeg não conseguiu extrair esta legenda." }
                            finally { trabalhando = false }
                        }
                    }) { Text("${traduz("Usar esta legenda")} · $rotulo") }
                }
            }
        }
        LegendaAutomaticaDoPlayer(fonte, trabalhando, { trabalhando = it }, { aviso = it }) { srt ->
            carregar(Legendas.ler(ferramentas, "${fonte.nome} · ${traduz("Legenda automática")}", srt.toByteArray()))
        }
        TraducaoDoPlayer(atual, trabalhando, { trabalhando = it }, { aviso = it }) { nova ->
            // A tradução abre na outra trilha; a original continua onde estava.
            trilha = 1 - trilha
            sessao.trilhas[trilha] = nova
        }
        aviso?.let { Text(traduz(it), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
        if (atual != null) {
            AjusteDeTempo(atual) { sessao.trilhas[trilha] = it }
            EditorDeFalas(atual, tempoMs, buscar, { sessao.trilhas[trilha] = atual.copy(falas = it) }) { aviso = it }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((formato, rotulo) in listOf(FerramentasDeTexto.SRT to "SRT", FerramentasDeTexto.VTT to "VTT", FerramentasDeTexto.ASS to "ASS")) {
                    OutlinedButton(onClick = {
                        formatoDeExportacao = formato
                        val base = atual.nome.substringBefore(" · ").substringBeforeLast('.')
                        // A legenda automática sai com nome próprio, para não se confundir com a legenda original.
                        val sufixo = when {
                            atual.nome.contains(traduz("Tradução para o português")) -> "traduzida"
                            atual.nome.endsWith(traduz("Legenda automática")) -> "legenda-automatica"
                            else -> "editada"
                        }
                        exportar.launch("$base-$sufixo.${rotulo.lowercase()}")
                    }) { Text(traduz("Exportar $rotulo")) }
                }
            }
        }
        EstiloDasLegendas(sessao.estilo) {
            sessao.estilo = it
            EstiloDaLegenda.gravar(context, it)
        }
    }
}

@Composable
private fun AjusteDeTempo(trilha: TrilhaDeLegenda, mudar: (TrilhaDeLegenda) -> Unit) {
    val ajuste = trilha.ajuste
    Text("${traduz("Atraso (ms)")} · ${ajuste.atraso / 1000}")
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (passo in listOf(-1000L, -100L, 100L, 1000L)) {
            OutlinedButton(onClick = { mudar(trilha.copy(ajuste = ajuste.copy(atraso = (ajuste.atraso + passo * 1000).coerceIn(-3_600_000_000L, 3_600_000_000L)))) }) {
                Text(if (passo > 0) "+$passo" else "$passo")
            }
        }
    }
    Text("${traduz("Escala do tempo")} · ${"%.3f".format(ajuste.escala)}")
    Slider(value = ajuste.escala.toFloat(), valueRange = 0.9f..1.1f, onValueChange = {
        mudar(trilha.copy(ajuste = ajuste.copy(escala = Math.round(it * 1000) / 1000.0)))
    })
}

@Composable
private fun EditorDeFalas(trilha: TrilhaDeLegenda, tempoMs: Int, buscar: (Long) -> Unit, mudar: (List<Fala>) -> Unit, avisar: (String?) -> Unit) {
    var consulta by remember(trilha.nome) { mutableStateOf("") }
    var selecionada by remember(trilha.nome) { mutableIntStateOf(-1) }
    var inicio by remember(trilha.nome) { mutableStateOf("") }
    var fim by remember(trilha.nome) { mutableStateOf("") }
    var texto by remember(trilha.nome) { mutableStateOf(TextFieldValue("")) }
    val falas = trilha.falas
    fun escolher(indice: Int) {
        selecionada = indice
        val fala = falas[indice]
        inicio = Legendas.relogio(fala.inicio)
        fim = Legendas.relogio(fala.fim)
        texto = TextFieldValue(fala.texto, TextRange(fala.texto.length))
    }
    fun rascunho(): Fala? {
        val a = Legendas.lerTempo(inicio)
        val b = Legendas.lerTempo(fim)
        if (a == null || b == null) { avisar("Use o tempo no formato h:mm:ss.mmm."); return null }
        return Fala(a, b, texto.text)
    }
    fun aplicar(mudanca: () -> Pair<List<Fala>, Int>) {
        try {
            val (novas, indice) = mudanca()
            mudar(novas)
            selecionada = indice
            avisar("Legenda alterada. Exporte para guardar uma cópia.")
        } catch (erro: ErroDeLegenda) { avisar(erro.message) }
    }
    OutlinedTextField(value = consulta, onValueChange = { consulta = it.take(200) }, singleLine = true,
        label = { Text(traduz("Buscar na legenda")) }, modifier = Modifier.fillMaxWidth())
    val encontrados = Legendas.buscar(falas, consulta)
    val atualNoTempo = Legendas.ativas(trilha, tempoMs.toLong() * 1000).firstOrNull()
    val primeira = if (consulta.isBlank() && atualNoTempo != null) (encontrados.indexOf(falas.indexOf(atualNoTempo)) - 3).coerceAtLeast(0) else 0
    Text("${encontrados.size} ${traduz("trechos")}", style = MaterialTheme.typography.labelMedium)
    for (indice in encontrados.drop(primeira).take(12)) {
        val fala = falas[indice]
        val marcada = indice == selecionada
        Text(
            "${Legendas.relogio(fala.inicio)} → ${Legendas.relogio(fala.fim)} · ${fala.texto.replace('\n', ' ')}",
            modifier = Modifier.fillMaxWidth()
                .selectable(selected = marcada, onClick = { escolher(indice) })
                .background(if (marcada) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
                .padding(vertical = 6.dp, horizontal = 4.dp),
            maxLines = 2,
        )
    }
    if (selecionada !in falas.indices) return
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(value = inicio, onValueChange = { inicio = it.take(16) }, singleLine = true,
            label = { Text(traduz("Início")) }, modifier = Modifier.weight(1f))
        OutlinedTextField(value = fim, onValueChange = { fim = it.take(16) }, singleLine = true,
            label = { Text(traduz("Fim")) }, modifier = Modifier.weight(1f))
    }
    OutlinedTextField(value = texto, onValueChange = { if (it.text.length <= Legendas.LIMITE_TEXTO) texto = it },
        label = { Text(traduz("Texto")) }, modifier = Modifier.fillMaxWidth(), minLines = 2)
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Button(onClick = { rascunho()?.let { fala -> aplicar { Legendas.alterar(falas, selecionada, fala) } } }) { Text(traduz("Aplicar")) }
        OutlinedButton(onClick = {
            val fala = rascunho() ?: return@OutlinedButton
            val instante = trilha.ajuste.reverter(tempoMs.toLong() * 1000)
            aplicar { Legendas.alterar(falas, selecionada, fala, instante, texto.selection.start) }
        }) { Text(traduz("Dividir no cursor")) }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedButton(onClick = { aplicar { Legendas.unir(falas, selecionada) } }) { Text(traduz("Unir com a seguinte")) }
        OutlinedButton(onClick = { buscar((trilha.ajuste.aplicar(falas[selecionada].inicio) / 1000).coerceAtLeast(0)) }) { Text(traduz("Ir ao trecho")) }
    }
}

@Composable
private fun EstiloDasLegendas(estilo: EstiloDaLegenda, mudar: (EstiloDaLegenda) -> Unit) {
    var aberto by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { aberto = !aberto }) { Text(traduz("Aparência da legenda")) }
    if (!aberto) return
    Text("${traduz("Tamanho")} · ${estilo.tamanho}")
    Slider(value = estilo.tamanho.toFloat(), valueRange = 12f..40f, steps = 27, onValueChange = { mudar(estilo.copy(tamanho = it.toInt())) })
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for ((indice, cor) in EstiloDaLegenda.CORES.withIndex()) {
            val rotulo = traduz(cor.first)
            if (indice == estilo.cor) Button(onClick = {}, modifier = Modifier.semantics { selected = true }) { Text(rotulo) }
            else OutlinedButton(onClick = { mudar(estilo.copy(cor = indice)) }) { Text(rotulo) }
        }
    }
    Text("${traduz("Opacidade do fundo")} · ${(estilo.fundo * 100).toInt()}%")
    Slider(value = estilo.fundo, valueRange = 0f..1f, onValueChange = { mudar(estilo.copy(fundo = it)) })
    Text("${traduz("Distância da borda")} · ${(estilo.altura * 100).toInt()}%")
    Slider(value = estilo.altura, valueRange = 0f..0.4f, onValueChange = { mudar(estilo.copy(altura = it)) })
    OutlinedButton(onClick = { mudar(estilo.copy(contorno = !estilo.contorno)) }) {
        Text(traduz(if (estilo.contorno) "Sem sombra no texto" else "Sombra no texto"))
    }
}

private fun java.io.InputStream.readNBytesAte(limite: Int): ByteArray {
    val saida = java.io.ByteArrayOutputStream()
    val bloco = ByteArray(1 shl 14)
    while (saida.size() < limite) {
        val lidos = read(bloco, 0, minOf(bloco.size, limite - saida.size()))
        if (lidos < 0) break
        saida.write(bloco, 0, lidos)
    }
    if (saida.size() > Legendas.LIMITE_BYTES) throw ErroDeLegenda("Legendas externas têm limite de 4 MiB por trilha.")
    return saida.toByteArray()
}

/**
 * Legenda automática: o Whisper do Converter transcreve o áudio no aparelho. Só aparecem os
 * modelos já baixados em Modelos de transcrição; uma legenda já feita para o mesmo arquivo,
 * modelo e idioma volta do cache na hora.
 */
@Composable
private fun LegendaAutomaticaDoPlayer(
    fonte: Fonte, ocupado: Boolean, mudarOcupado: (Boolean) -> Unit, avisar: (String?) -> Unit, carregar: (String) -> Unit,
) {
    val context = LocalContext.current
    val escopo = rememberCoroutineScope()
    val modelos = remember { LegendaAutomatica.modelosInstalados(context) }
    var modelo by remember { mutableStateOf(modelos.firstOrNull { it.id == "small" } ?: modelos.firstOrNull()) }
    var idioma by remember { mutableStateOf("pt") }
    var progresso by remember(fonte) { mutableStateOf<Int?>(null) }
    var restante by remember(fonte) { mutableStateOf<Int?>(null) }
    var tarefa by remember(fonte) { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    Text(traduz("Legenda automática"), style = MaterialTheme.typography.labelLarge)
    val escolhido = modelo
    if (escolhido == null) {
        Text(traduz("Baixe um modelo em Modelos de transcrição para gerar a legenda no aparelho."))
        return
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        var menuDeModelo by remember { mutableStateOf(false) }
        Box {
            OutlinedButton(onClick = { menuDeModelo = true }) { Text("${traduz("Qualidade")} · ${traduz(escolhido.rotulo)}") }
            DropdownMenu(expanded = menuDeModelo, onDismissRequest = { menuDeModelo = false }) {
                for (item in modelos) DropdownMenuItem(text = {
                    Column {
                        Text(traduz(item.rotulo))
                        Text(traduz("motor {0}", item.tecnico), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }, onClick = { modelo = item; menuDeModelo = false })
            }
        }
        var menuDeIdioma by remember { mutableStateOf(false) }
        val idiomas = listOf("pt" to "Português", "en" to "Inglês", "es" to "Espanhol", "auto" to "Detectar")
        Box {
            OutlinedButton(onClick = { menuDeIdioma = true }) { Text("${traduz("Idioma")} · ${traduz(idiomas.first { it.first == idioma }.second)}") }
            DropdownMenu(expanded = menuDeIdioma, onDismissRequest = { menuDeIdioma = false }) {
                for ((id, rotulo) in idiomas) DropdownMenuItem(text = { Text(traduz(rotulo)) }, onClick = { idioma = id; menuDeIdioma = false })
            }
        }
    }
    val emAndamento = progresso
    if (emAndamento != null) {
        val falta = restante?.let { " · ${traduz("faltam")} ${it / 60}:${"%02d".format(it % 60)}" }.orEmpty()
        Text("${traduz("Transcrevendo")} $emAndamento%$falta", modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        OutlinedButton(onClick = { tarefa?.cancel() }) { Text(traduz("Cancelar")) }
        return
    }
    Button(enabled = !ocupado, onClick = {
        mudarOcupado(true)
        tarefa = escopo.launch {
            try {
                val chave = LegendaAutomatica.chave(context, fonte.uri, escolhido, idioma)
                val pronta = LegendaAutomatica.doCache(context, chave)
                if (pronta != null) {
                    carregar(pronta)
                    avisar("Legenda automática carregada do cache")
                } else {
                    progresso = 0
                    carregar(LegendaAutomatica.transcrever(context, fonte, escolhido, idioma, chave, { progresso = it }, { restante = it }))
                    avisar("Legenda automática pronta")
                }
            } catch (cancelado: CancellationException) {
                avisar("Legenda automática cancelada")
                throw cancelado
            } catch (erro: Exception) {
                avisar(erro.message ?: "Não foi possível gerar a legenda automática.")
            } finally {
                progresso = null
                restante = null
                tarefa = null
                mudarOcupado(false)
            }
        }
    }) { Text(traduz("Gerar legenda automática")) }
}

/**
 * Tradução local da legenda para português (OPUS-MT, no aparelho). O tradutor é baixado uma vez
 * e conferido pelo SHA-256; a tradução abre na outra trilha, com os mesmos tempos.
 */
@Composable
private fun TraducaoDoPlayer(
    atual: TrilhaDeLegenda?, ocupado: Boolean, mudarOcupado: (Boolean) -> Unit,
    avisar: (String?) -> Unit, abrir: (TrilhaDeLegenda) -> Unit,
) {
    val context = LocalContext.current
    val escopo = rememberCoroutineScope()
    val traducao = remember {
        TraducaoDeLegendas(java.io.File(context.filesDir, "modelos/traducao"),
            context.assets.open(TraducaoDeLegendas.CATALOGO).use { String(it.readBytes(), Charsets.UTF_8) })
    }
    var ingles by remember { mutableStateOf(true) }
    var versao by remember { mutableIntStateOf(0) }
    val instalado = remember(ingles, versao) { traducao.instalado(ingles) }
    var andamento by remember { mutableStateOf<String?>(null) }
    var tarefa by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    Text(traduz("Traduzir a legenda"), style = MaterialTheme.typography.labelLarge)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        var menu by remember { mutableStateOf(false) }
        Box {
            OutlinedButton(enabled = tarefa == null, onClick = { menu = true }) {
                Text("${traduz("Idioma da legenda")} · ${traduz(if (ingles) "Inglês" else "Outro idioma (passa pelo inglês)")}")
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text(traduz("Inglês")) }, onClick = { ingles = true; menu = false })
                DropdownMenuItem(text = { Text(traduz("Outro idioma (passa pelo inglês)")) }, onClick = { ingles = false; menu = false })
            }
        }
    }
    andamento?.let { Text(it, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (tarefa != null) {
            OutlinedButton(onClick = { tarefa?.cancel() }) { Text(traduz("Cancelar")) }
            return@Row
        }
        Button(enabled = !ocupado && (!instalado || atual?.falas?.isNotEmpty() == true), onClick = {
            val origem = atual
            val viaIngles = ingles
            mudarOcupado(true)
            tarefa = escopo.launch {
                try {
                    if (!traducao.instalado(viaIngles)) {
                        traducao.baixar(viaIngles) { andamento = "${traduz("Baixando tradutor…")} ${(it * 100).toInt()}%" }
                        avisar(null)
                    } else if (origem != null) {
                        val falas = traducao.traduzir(origem.falas, viaIngles, andamento = {
                            val etapa = if (it.etapas > 1) "${it.etapa + 1}/${it.etapas} · " else ""
                            andamento = "${traduz("Traduzindo…")} $etapa${it.feitas}/${it.total}"
                        })
                        val base = origem.nome.substringBefore(" · ").substringBeforeLast('.')
                        val nome = "$base · ${traduz("Tradução para o português")}" + if (viaIngles) "" else " (${traduz("via inglês")})"
                        abrir(origem.copy(nome = nome, falas = falas))
                        avisar("A tradução abriu na outra trilha de legenda.")
                    }
                } catch (cancelado: CancellationException) {
                    avisar("Tradução cancelada.")
                    throw cancelado
                } catch (erro: Exception) {
                    avisar(erro.message ?: "Não foi possível traduzir a legenda.")
                } finally {
                    andamento = null
                    tarefa = null
                    versao++
                    mudarOcupado(false)
                }
            }
        }) {
            Text(if (instalado) traduz("Traduzir para português")
                else "${traduz("Baixar tradutor")} (${traducao.bytesDoDownload(ingles) / 1_000_000} MB)")
        }
        if (instalado) OutlinedButton(enabled = !ocupado, onClick = { traducao.remover(); versao++ }) { Text(traduz("Remover tradutor")) }
    }
    Text(traduz("Tradução local com OPUS-MT (CC BY 4.0), da Universidade de Helsinque. O texto não sai do aparelho."),
        style = MaterialTheme.typography.bodySmall)
}
